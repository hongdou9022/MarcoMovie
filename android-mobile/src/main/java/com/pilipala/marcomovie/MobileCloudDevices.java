package com.pilipala.marcomovie;

import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import org.json.*;
import java.text.DateFormat;
import java.util.Date;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

/** Device identifiers come only from the authenticated list; no destructive operation is queued offline. */
final class MobileCloudDevices {
    private static final ExecutorService worker=Executors.newSingleThreadExecutor();
    private static final Handler ui=new Handler(Looper.getMainLooper());
    private static boolean alive(MainActivity a, CloudTvSession s,long g){
        return g==s.generation()&&!a.privateMode&&!a.isFinishing()&&!a.isDestroyed();
    }
    static void show(MainActivity a){
        CloudTvSession s=CloudTvSession.get(a);long g=s.generation();
        worker.execute(()->{try{
            JSONArray data=s.devices(a);String self=s.deviceId();
            String[] ids=new String[data.length()],labels=new String[data.length()];boolean[] revoked=new boolean[ids.length];
            for(int i=0;i<ids.length;i++){
                JSONObject item=data.getJSONObject(i);String id=ids[i]=item.getString("id");revoked[i]=item.optInt("revoked")==1||item.optBoolean("revoked");
                long seen=item.optLong("last_seen",0);
                labels[i]=item.optString("kind")+" · "+id.substring(Math.max(0,id.length()-6))+(self.equals(id)?" · 本机":"")+
                    (revoked[i]?" · 已撤销":"")+(seen>0?"\n最近登记："+DateFormat.getDateTimeInstance().format(new Date(seen)):"");
            }
            ui.post(()->{if(!alive(a,s,g))return;
                AlertDialog list=new MobileWebsiteDialog(a).setTitle("登录设备").setItems(labels,(d,i)->{
                    if(revoked[i]){a.toast("此设备已撤销");return;}if(!alive(a,s,g))return;
                    AlertDialog confirm=new MobileWebsiteDialog(a).setTitle("撤销"+(self.equals(ids[i])?"本机":"设备")+"？")
                        .setMessage(labels[i]+"\n\n撤销后设备将退出账号并解除配对，当前网站不能直接恢复该设备授权。")
                        .setNegativeButton("取消",(q,n)->show(a)).setPositiveButton("撤销设备",(q,n)->{
                            if(!alive(a,s,g))return;
                            worker.execute(()->{try{s.revoke(ids[i],g);ui.post(()->{if(a.isDestroyed()||a.isFinishing())return;
                                if(self.equals(ids[i])){a.recreate();}else if(alive(a,s,g)){a.toast("设备已撤销");show(a);}});
                            }catch(Exception uncertain){ui.post(()->{if(alive(a,s,g)){a.toast("撤销结果待确认，正在重新读取设备状态");show(a);}});}});
                        }).create();confirm.show();confirm.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
                }).setNegativeButton("返回",(q,n)->CloudTvMobilePanel.show(a)).create();list.show();
            });
        }catch(Exception e){ui.post(()->{if(alive(a,s,g))a.toast("暂时无法读取设备列表，请检查网络后重试");});}});
    }
}
