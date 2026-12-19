package com.pilipala.marcomovie;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.widget.*;
import java.util.concurrent.*;
import org.json.*;

/** TV receiver only operates in the foreground, on a confirmed pair. A queued item is not a playback success. */
final class CloudTvTvReceiver {
    private static final ScheduledExecutorService io=Executors.newSingleThreadScheduledExecutor(r->{Thread t=new Thread(r,"cloudtv-tv");t.setDaemon(true);return t;});
    private static final Handler ui=new Handler(Looper.getMainLooper());
    private static volatile int epoch;
    private static volatile MainActivity active;
    private static volatile Pending pending;
    private static AlertDialog prompt;
    private static class Pending {int gen;String id,lease,journal;long expires,lastRenew;boolean started;int position;Cms.Site s;Cms.Video v;Cms.Line line;Cms.Episode ep;MoviePlayer previous;}
    private static CloudTvTvStation service(MainActivity a){return CloudTvTvStation.of(a);}
    private static boolean valid(MainActivity a,int gen){return active==a && epoch==gen && !a.privateMode && !a.isFinishing()&&!a.isDestroyed();}
    static void resume(MainActivity a){active=a;int g=++epoch;io.execute(()->{CloudTvTvStation s=service(a);if(valid(a,g)&&!s.name().isEmpty())try{s.sync();CloudTvTvPreferences.sync(a,s);}catch(Exception ignored){}});later(a,g,1000);}
    static void pause(MainActivity a){if(active!=a)return;active=null;++epoch;if(prompt!=null){prompt.dismiss();prompt=null;}
        Pending p=pending;pending=null;if(p!=null)io.execute(()->{if(p.started)terminal(a,p,"failed");else release(a,p);});}
    private static void later(MainActivity a,int gen,long delay){io.schedule(()->poll(a,gen),delay,TimeUnit.MILLISECONDS);}
    private static void poll(MainActivity a,int gen){
        if(!valid(a,gen))return;int delay=7000;CloudTvTvStation s=service(a);
        try{if(s.name().isEmpty())return;Pending p=pending;if(p!=null){
            delay=900;if(System.currentTimeMillis()>p.expires){pending=null;ui.post(()->{if(prompt!=null){prompt.dismiss();prompt=null;}});return;}
            if(System.currentTimeMillis()-p.lastRenew>9000){s.api("pushes/"+p.id+"/renew","POST",new JSONObject().put("lease",p.lease),null).ok();p.lastRenew=System.currentTimeMillis();}
            if(p.started){final Pending waiting=p;ui.post(()->checkFrame(a,waiting));}return;}
            JSONArray pairs=s.api("pairs","GET",null,null).array();boolean paired=false;for(int i=0;i<pairs.length();i++)if("active".equals(pairs.getJSONObject(i).optString("status")))paired=true;if(!paired)return;
            JSONObject msg=s.api("pushes/claim","POST",new JSONObject(),null).object().optJSONObject("message");if(msg==null)return;
            p=new Pending();p.gen=gen;p.id=msg.getString("messageId");p.lease=msg.getString("lease");p.expires=msg.getLong("expiresAt");p.lastRenew=System.currentTimeMillis();
            if(!p.id.matches("[A-Za-z0-9_-]{1,128}")){return;}p.journal="seen."+s.accountScope()+"."+p.id; pending=p;
            if(!valid(a,gen)){release(a,p);pending=null;return;}
            String recorded=a.getSharedPreferences("cloudtv_tv_receipts",0).getString(p.journal,"");if(!recorded.isEmpty()){terminal(a,p,"started".equals(recorded)?"failed":recorded);pending=null;return;}
            try{p.s=s.site(msg.getString("lineId"),msg.getLong("publishedRevision"));String vid=msg.getString("vodId");Cms.Listing result=Cms.listing(SourceController.engine(a,p.s).detail(vid));
                for(Cms.Video v:result.videos)if(vid.equals(v.id)){p.v=v;break;}if(p.v==null)throw new IllegalArgumentException();
                for(Cms.Line l:p.v.lines)if(msg.getString("groupId").equals(l.name)){if(p.line!=null)throw new IllegalArgumentException();p.line=l;}if(p.line==null)throw new IllegalArgumentException();
                for(Cms.Episode e:p.line.episodes)if(msg.getString("episodeId").equals(e.name)){if(p.ep!=null)throw new IllegalArgumentException();p.ep=e;}if(p.ep==null)throw new IllegalArgumentException();
                p.position=(int)Math.min(2147483647L,Math.max(0,msg.getLong("positionMs")));final Pending next=p;ui.post(()->offer(a,next));delay=900;
            }catch(Exception failure){terminal(a,p,"failed");pending=null;}
        }catch(Exception ignored){delay=9000;}finally{if(valid(a,gen))later(a,gen,delay);}
    }
    private static void offer(MainActivity a,Pending p){if(!valid(a,p.gen)||p!=pending)return;
        if(a.player==null){authorizeStart(a,p);return;}
        prompt=new AlertDialog.Builder(a).setTitle("收到接播请求").setMessage(p.v.title+" · "+p.ep.name+"\n从 "+p.position/1000+" 秒开始，是否替换当前影片？")
            .setNegativeButton("继续原片",(d,w)->done(a,p,"rejected")).setPositiveButton("接播",(d,w)->authorizeStart(a,p))
            .setOnCancelListener(d->done(a,p,"rejected")).create();prompt.show();}
    private static void authorizeStart(MainActivity a,Pending p){if(!valid(a,p.gen)||p!=pending)return;
        io.execute(()->{try{service(a).api("pushes/"+p.id+"/renew","POST",new JSONObject().put("lease",p.lease),null).ok();p.lastRenew=System.currentTimeMillis();ui.post(()->start(a,p));}
        catch(Exception e){ui.post(()->{if(pending==p){pending=null;a.toast("配对失效或请求已过期");}});}});}
    private static void start(MainActivity a,Pending p){if(!valid(a,p.gen)||p!=pending||p.started||System.currentTimeMillis()>=p.expires)return;
        // A process death after this point must not replay a previously started video.
        SharedPreferences prefs=a.getSharedPreferences("cloudtv_tv_receipts",0);if(!prefs.edit().putString(p.journal,"started").commit()){done(a,p,"failed");return;}
        try{p.started=true;p.previous=a.player;a.resumeAt=p.position==0?-1:p.position;a.activeLine=p.line;a.playerPage(p.s,p.v,p.ep);}
        catch(RuntimeException e){done(a,p,"failed");}}
    private static void checkFrame(MainActivity a,Pending p){if(!valid(a,p.gen)||p!=pending||!p.started)return;MoviePlayer player=a.player;
        if(player==null||player==p.previous||a.activeEpisode!=p.ep||!player.hasRenderedFirstFrameOnCurrentSurface())return;
        if(Math.abs((long)player.getCurrentPosition()-p.position)>7000){player.seekTo(p.position);return;}done(a,p,"played");}
    private static void done(MainActivity a,Pending p,String status){if(p!=pending)return;pending=null;prompt=null;io.execute(()->terminal(a,p,status));}
    private static void terminal(MainActivity a,Pending p,String status){try{if(p.journal!=null)a.getSharedPreferences("cloudtv_tv_receipts",0).edit().putString(p.journal,status).commit();service(a).api("pushes/"+p.id+"/ack","POST",new JSONObject().put("status",status).put("lease",p.lease),null).ok();
        if(p.journal!=null)a.getSharedPreferences("cloudtv_tv_receipts",0).edit().remove(p.journal).apply();}catch(Exception ignored){}}
    private static void release(MainActivity a,Pending p){try{service(a).api("pushes/"+p.id+"/release","POST",new JSONObject().put("lease",p.lease),null).ok();}catch(Exception ignored){}}
    interface Job{String run()throws Exception;}
    private static void job(MainActivity a,Job work){io.execute(()->{String msg;try{msg=work.run();}catch(Exception e){msg=e.getMessage()!=null&&e.getMessage().startsWith("CloudTV 设置冲突")?"设置有冲突，请在账号页选择处理设置冲突":"操作未完成，请检查登录、配对状态或网络";}final String text=msg;ui.post(()->{if(a.isFinishing()||a.isDestroyed()||a.privateMode)return;new AlertDialog.Builder(a).setMessage(text).setPositiveButton("确定",null).show();});});}
    private static EditText field(MainActivity a,LinearLayout l,String hint,boolean pw){EditText v=new EditText(a);v.setSingleLine(true);v.setHint(hint);if(pw)v.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);l.addView(v);return v;}
    static void openLibrary(MainActivity a){if(!a.privateMode&&!service(a).name().isEmpty())browse(a,service(a));}
    private static void browse(MainActivity a,CloudTvTvStation s){
      final int gen=epoch;io.execute(()->{try{final String owner=s.accountScope();java.util.List<Cms.Site> sites=s.available();
        ui.post(()->{if(!valid(a,gen))return;if(sites.isEmpty()){a.toast("这个账号没有启用的托管线路");return;}
        String[] names=new String[sites.size()];for(int j=0;j<sites.size();j++)names[j]=sites.get(j).name;
        new AlertDialog.Builder(a).setTitle("选择托管线路").setItems(names,(d,i)->{final Cms.Site site=sites.get(i);EditText query=new EditText(a);query.setSingleLine(true);
          new AlertDialog.Builder(a).setTitle("搜索 · "+site.name).setView(query).setNegativeButton("取消",null).setPositiveButton("搜索",(x,y)->{
            final String q=query.getText().toString().trim();if(q.isEmpty())return;io.execute(()->{try{if(!valid(a,gen)||!owner.equals(s.accountScope()))return;
              java.util.List<Cms.Video> videos=Cms.listing(SourceController.engine(a,site).search(q,1)).videos;ui.post(()->{if(!valid(a,gen))return;
                if(videos.isEmpty()){a.toast("没有找到节目");return;}String[] titles=new String[videos.size()];for(int j=0;j<titles.length;j++)titles[j]=videos.get(j).title;
                new AlertDialog.Builder(a).setTitle("搜索结果").setItems(titles,(p,k)->{try{if(valid(a,gen)&&owner.equals(s.accountScope()))a.detail(site,videos.get(k));}catch(Exception ignored){}}).show();});
            }catch(Exception e){ui.post(()->{if(valid(a,gen))a.toast("此线路暂不可用");});}});}).show();
        }).setNegativeButton("关闭",null).show();});
      }catch(Exception e){ui.post(()->{if(valid(a,gen))a.toast("暂时无法读取线路");});}});}
    private static void unpair(MainActivity a,CloudTvTvStation s){
        int g=epoch;io.execute(()->{try{JSONArray rows=s.api("pairs","GET",null,null).array();java.util.List<String> ids=new java.util.ArrayList<>(),labels=new java.util.ArrayList<>();
        for(int i=0;i<rows.length();i++){JSONObject pair=rows.getJSONObject(i);if(!"active".equals(pair.optString("status")))continue;ids.add(pair.getString("id"));String id=pair.getString("mobile_id");labels.add("移动设备 · "+id.substring(Math.max(0,id.length()-6)));}
        ui.post(()->{if(!valid(a,g))return;if(ids.isEmpty()){a.toast("没有绑定的移动设备");return;}new AlertDialog.Builder(a).setTitle("选择取消绑定的设备")
          .setItems(labels.toArray(new String[0]),(x,i)->new AlertDialog.Builder(a).setMessage("取消绑定后，这台设备不能再向电视接播。").setNegativeButton("保留",null).setPositiveButton("取消绑定",(b,k)->job(a,()->{s.api("pairs/"+ids.get(i),"DELETE",null,null).ok();return "已取消绑定";})).show()).setNegativeButton("关闭",null).show();});
        }catch(Exception e){ui.post(()->{if(valid(a,g))a.toast("未能获取设备");});}});}
    static void show(MainActivity a){if(a.privateMode)return;CloudTvTvStation s=service(a);
      if(s.name().isEmpty()){LinearLayout l=new LinearLayout(a);l.setOrientation(LinearLayout.VERTICAL);EditText url=field(a,l,"HTTPS 服务地址",false),name=field(a,l,"用户名",false),pass=field(a,l,"密码",true);
        new AlertDialog.Builder(a).setTitle("CloudTV 电视登录").setView(l).setNegativeButton("取消",null).setPositiveButton("登录",(d,w)->{
          String base=url.getText().toString(),user=name.getText().toString(),pwd=pass.getText().toString();pass.setText("");job(a,()->{s.login(base,user,pwd);CloudTvTvPreferences.sync(a,s);return "已登录，已同步 "+s.sync()+" 条线路";});}).show();return;}
      new AlertDialog.Builder(a).setTitle("CloudTV · "+s.name()).setItems(new String[]{"更新托管线路和电视偏好","显示配对码","确认或拒绝待配对设备","退出账号","浏览托管线路","取消已绑定设备","处理设置冲突"},(d,i)->{
        if(i==0)job(a,()->{CloudTvTvPreferences.sync(a,s);return "已同步电视偏好与 "+s.sync()+" 条托管线路";});
        if(i==6)new AlertDialog.Builder(a).setTitle("选择同步方向").setMessage("采用服务器会替换电视上尚未上传的偏好。").setNegativeButton("取消",null).setNeutralButton("采用服务器",(b,n)->job(a,()->{CloudTvTvPreferences.sync(a,s,2);return "已采用服务器设置";})).setPositiveButton("保留电视",(b,n)->job(a,()->{CloudTvTvPreferences.sync(a,s,1);return "已保留电视改动";})).show();if(i==4)browse(a,s);if(i==5)unpair(a,s);
        if(i==1)job(a,()->"电视配对码（两分钟有效）\n"+s.api("pair-tickets","POST",new JSONObject(),null).object().getString("code"));
        if(i==2)io.execute(()->{try{JSONArray pairs=s.api("pairs","GET",null,null).array();for(int j=0;j<pairs.length();j++){JSONObject pair=pairs.getJSONObject(j);if(!"pending".equals(pair.optString("status")))continue;
                String id=pair.getString("id");ui.post(()->{if(a.privateMode||active!=a)return;new AlertDialog.Builder(a).setTitle("允许同账号移动设备向这台电视接播？")
                    .setPositiveButton("允许",(x,y)->job(a,()->{s.api("pairs/"+id+"/confirm","POST",new JSONObject().put("accept",true),null).ok();return "配对成功";}))
                    .setNegativeButton("拒绝",(x,y)->job(a,()->{s.api("pairs/"+id+"/confirm","POST",new JSONObject().put("accept",false),null).ok();return "已拒绝";})).show();});return;}
                ui.post(()->a.toast("没有待配对设备"));}catch(Exception e){ui.post(()->a.toast("未能读取配对状态"));}});
        if(i==3){pause(a);job(a,()->{s.logout();ui.post(()->{if(!a.isFinishing()&&a.hasWindowFocus())resume(a);});return "已退出，原有订阅保留";});}}).setNegativeButton("关闭",null).show();}
}
