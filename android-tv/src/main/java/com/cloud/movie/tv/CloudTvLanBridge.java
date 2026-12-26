package com.cloud.movie.tv;

import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Binds an explicitly paired LAN client to the current TV account without sharing credentials. */
final class CloudTvLanBridge {
    private static final ExecutorService io=Executors.newSingleThreadExecutor();
    private static final Object flushLock=new Object();
    private static SharedPreferences prefs(MainActivity a) {return a.getSharedPreferences("cloudtv_tv_lan_links",0);}
    private static boolean clientId(String id) {return MarcoRemoteCodec.isValidUuid(id);}

    static JSONObject issue(MainActivity a,String client,String requestedServer) throws Exception {
        if (!clientId(client) || a.privateMode || !a.foreground) throw new IllegalArgumentException();
        CloudTvTvStation s=CloudTvTvStation.of(a);
        long gen=s.generation();
        String origin=CloudTvTvStation.checkedOrigin(requestedServer);
        if (!origin.equals(s.service())) throw new IllegalArgumentException();
        if (!flush(a,gen)) throw new IllegalStateException();
        String scope=s.accountScope();
        JSONObject reply=s.api(gen,"lan-pair-tickets","POST",new JSONObject().put("clientId",client),null).object();
        s.assertGeneration(gen);
        // Keep only the opaque LAN ID and the owner scope for later revocation.
        synchronized (CloudTvLanBridge.class) {
            prefs(a).edit().putBoolean("link."+scope+"."+client,true).apply();
        }
        // Wait for the already-published journal on the remote worker, outside the
        // lock used by UI revocation. A failed write must not expose a ticket.
        if (!WorkerPreferences.persist(prefs(a).edit()))
            throw new java.io.IOException("无法保存配对信息");
        synchronized (CloudTvLanBridge.class) {
            if (!prefs(a).getBoolean("link."+scope+"."+client,false))
                throw new java.io.IOException("配对已撤销");
        }
        return new JSONObject().put("code",reply.getString("code"))
                .put("expiresAt",reply.getLong("expiresAt")).put("tvId",reply.getString("tvId"));
    }

    /** Local revocation is immediate. Offline cloud revocation is retained for the same account. */
    static void revoke(MainActivity a,String client) {
        if (!clientId(client)) return;
        boolean queued=false;
        synchronized (CloudTvLanBridge.class) {
            SharedPreferences p=prefs(a);
            SharedPreferences.Editor edit=p.edit();
            for (String key:p.getAll().keySet()) if (key.startsWith("link.") && key.endsWith("."+client)) {
                String scope=key.substring(5,key.length()-client.length()-1);
                edit.remove(key).putBoolean("revoke."+scope+"."+client,true);
                queued=true;
            }
            if (queued) edit.apply();
        }
        if (queued) {
            CloudTvTvReceiver.cancelForPairRevocation(a);
            a.runOnUiThread(()->a.toast("本地配对已撤销，云授权将在联网后解除"));
            retry(a);
        }
    }

    static boolean hasPending(MainActivity a,long gen) throws Exception {
        CloudTvTvStation s=CloudTvTvStation.of(a);
        s.assertGeneration(gen);
        String prefix="revoke."+s.accountScope()+".";
        for (String key:prefs(a).getAll().keySet()) if (key.startsWith(prefix)) return true;
        return false;
    }

    static boolean flush(MainActivity a,long gen) throws Exception {
        synchronized (flushLock) {
            CloudTvTvStation s=CloudTvTvStation.of(a);
            s.assertGeneration(gen);
            // A UI revocation updates memory immediately. Finish its disk write
            // before contacting the server or accepting a new push.
            if (!WorkerPreferences.persist(prefs(a).edit()))
                throw new java.io.IOException("无法保存配对状态");
            String prefix="revoke."+s.accountScope()+".";
            for (String key:new ArrayList<>(prefs(a).getAll().keySet())) {
                if (!key.startsWith(prefix)) continue;
                String client=key.substring(prefix.length());
                if (!clientId(client)) continue;
                s.api(gen,"lan-pairs/"+client,"DELETE",null,null).ok();
                synchronized (CloudTvLanBridge.class) {prefs(a).edit().remove(key).apply();}
            }
            return !hasPending(a,gen);
        }
    }

    static void retry(MainActivity a) {
        io.execute(()->{
            try {
                CloudTvTvStation s=CloudTvTvStation.of(a);
                flush(a,s.generation());
            } catch (Exception offlineOrSignedOut) { /* retry after an account connection */ }
        });
    }

    static void show(MainActivity a) {
        CloudTvTvStation s=CloudTvTvStation.of(a);
        long gen=s.generation();
        io.execute(()->{
            try {
                if (!flush(a,gen)) throw new IllegalStateException();
                JSONArray rows=s.api(gen,"lan-pairs","GET",null,null).array();
                a.runOnUiThread(()->{
                    if (a.isDestroyed() || a.isFinishing() || a.privateMode || gen!=s.generation()) return;
                    ArrayList<String> ids=new ArrayList<>(),labels=new ArrayList<>();
                    for(int i=0;i<rows.length();i++) {
                        JSONObject row=rows.optJSONObject(i);
                        String id=row==null?"":row.optString("clientId");
                        if (!clientId(id)) continue;
                        ids.add(id);labels.add("手机 · "+id.substring(id.length()-6));
                    }
                    if (ids.isEmpty()) {a.toast("暂无云配对设备");return;}
                    new TvWebsiteDialog(a).setTitle("云配对设备").setItems(labels.toArray(new String[0]),(d,i)->{
                        String id=ids.get(i);
                        new TvWebsiteDialog(a).setTitle("解除云配对").setMessage("解除后手机无法远程推送，局域网遥控仍可使用。")
                            .setNegativeButton("取消",null).setPositiveButton("解除",(q,j)->io.execute(()->{
                                try {
                                    s.api(gen,"lan-pairs/"+id,"DELETE",null,null).ok();
                                    synchronized (CloudTvLanBridge.class) {
                                        prefs(a).edit().remove("link."+s.accountScope()+"."+id).apply();
                                    }
                                    a.runOnUiThread(()->a.toast("已解除云配对"));
                                } catch(Exception failed) {a.runOnUiThread(()->a.toast("解除失败，请联网后重试"));}
                            })).show();
                    }).show();
                });
            } catch(Exception failed) {a.runOnUiThread(()->a.toast("无法获取云配对设备"));}
        });
    }
}
