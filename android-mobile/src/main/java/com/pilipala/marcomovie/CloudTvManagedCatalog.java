package com.pilipala.marcomovie;

import android.content.Context;
import android.util.AtomicFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
import org.json.*;

/** Isolated cache; never writes personal config.json, WebDAV or a shareable subscription URL. */
final class CloudTvManagedCatalog {
    private final CloudTvSession session;
    private final Context app;
    CloudTvManagedCatalog(Context a){app=a.getApplicationContext();session=CloudTvSession.get(a);}
    private AtomicFile cache(String owner) throws Exception{
        if(!owner.matches("[a-f0-9]{64}"))throw new IOException("无效账号");
        File dir=new File(app.getNoBackupFilesDir(),"cloudtv/catalog");if(!dir.isDirectory()&&!dir.mkdirs()&&!dir.isDirectory())throw new IOException("缓存目录不可用");
        return new AtomicFile(new File(dir,owner+".json"));
    }
    static final class Snapshot {
        final String raw,etag,owner;final int count;final long checked,revision;
        Snapshot(String o,JSONObject obj) throws Exception{owner=o;raw=obj.getString("raw");etag=obj.optString("etag");checked=obj.optLong("checked");revision=obj.optLong("revision");
            JSONArray sites=new JSONObject(raw).getJSONArray("sites");count=sites.length();
            java.util.HashSet<String> seen=new java.util.HashSet<>();for(int i=0;i<count;i++){String k=sites.getJSONObject(i).getString("key");
                if(!k.startsWith("ct_")||!seen.add(k))throw new IOException("托管线路身份无效");}
            if(count>0)Cms.parseConfig(raw,"");}
    }
    Snapshot current() throws Exception{String owner=session.owner();AtomicFile f=cache(owner);try{return new Snapshot(owner,new JSONObject(new String(f.readFully(),StandardCharsets.UTF_8)));}catch(FileNotFoundException missing){return null;}}
    Snapshot sync() throws Exception{
        synchronized(session){String owner=session.owner();CloudTvDanmu.refresh(session,owner);Snapshot old=current();CloudTvSession.Reply r=session.call("GET","/api/v2/me/subscription/config",null,"If-None-Match",old==null?null:old.etag);
            if(r.status==304&&old!=null&&old.revision==r.revision)return old;if(r.status!=304)r.ok();JSONObject obj=new JSONObject().put("raw",r.status==304&&old!=null?old.raw:r.body).put("etag",r.etag==null?"":r.etag).put("revision",r.revision).put("checked",System.currentTimeMillis());
            Snapshot next=new Snapshot(owner,obj);if(!owner.equals(session.owner()))throw new IOException("账号已切换");AtomicFile f=cache(owner);FileOutputStream out=null;
            try{out=f.startWrite();out.write(obj.toString().getBytes(StandardCharsets.UTF_8));f.finishWrite(out);}catch(Exception e){if(out!=null)f.failWrite(out);throw e;}return next;}
    }
    void clear(String owner) throws Exception{cache(owner).delete();}
}
