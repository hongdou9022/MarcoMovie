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
    private static final Object lifecycle = new Object();
    private static ScheduledFuture<?> scheduled;
    private static final PollPolicy policy = new PollPolicy();
    /** Accessed only on the serial IO executor. */
    static final class PollPolicy {
        private int empty, errors;
        void reset() { empty=0; errors=0; }
        int emptyDelay() {
            errors=0;
            int[] delays={3000,3000,7000,15000,30000,45000};
            int delay=delays[Math.min(empty,delays.length-1)];
            if(empty<delays.length-1) empty++;
            return delay;
        }
        int errorDelay() {
            int[] delays={9000,15000,30000,45000,60000};
            int delay=delays[Math.min(errors,delays.length-1)];
            if(errors<delays.length-1) errors++;
            return delay;
        }
    }
    private static volatile int epoch;
    private static volatile MainActivity active;
    private static volatile Pending pending;
    private static AlertDialog prompt;
    private static class Pending {int gen;long ownerGen;String id,lease,journal;long expires,lastRenew;boolean started;int position;Cms.Site s;Cms.Video v;Cms.Line line;Cms.Episode ep;MoviePlayer previous;}
    private static CloudTvTvStation service(MainActivity a){return CloudTvTvStation.of(a);}
    private static boolean valid(MainActivity a,int gen){return active==a && epoch==gen && !a.privateMode && !a.isFinishing()&&!a.isDestroyed();}
    private static final ExecutorService prefsIo=Executors.newSingleThreadExecutor();
    private static final ExecutorService catalogIo=Executors.newSingleThreadExecutor();
    private static final java.util.concurrent.atomic.AtomicLong catalogOrder=new java.util.concurrent.atomic.AtomicLong();
    static void resume(MainActivity a){
        synchronized(lifecycle){
            if(active==a)return;
            if(scheduled!=null)scheduled.cancel(false);
            active=a;int g=++epoch;
            // Reset on the serial executor after any older in-flight poll.
            io.execute(()->{if(valid(a,g))policy.reset();});
            later(a,g,1000);
        }
        refresh(a,false);
    }
    static void refresh(MainActivity a,boolean manual){
        CloudTvTvStation s=service(a);if(a.privateMode||s.name().isEmpty())return;
        final int g=epoch;long gen=s.generation(),order=catalogOrder.incrementAndGet();
        prefsIo.execute(()->{try{if(valid(a,g)&&gen==s.generation()){try{if(s.deviceId().isEmpty())s.verifyIdentity(a);}catch(Exception retry){}s.assertGeneration(gen);CloudTvTvPreferences.sync(a,s);}}catch(Exception ignored){}});
        catalogIo.execute(()->{try{
            if(!valid(a,g)||gen!=s.generation())return;String scope=s.accountScope();CloudTvTvStation.Library results=s.available();Cms.Config cfg=s.cachedConfig();
            String label=results.suffix.isEmpty()?(cfg==null?"此账号暂无启用线路":"已更新"):s.cacheLabel();
            ui.post(()->{if(!valid(a,g)||gen!=s.generation()||order!=catalogOrder.get())return;
              boolean same=(cfg==null&&a.config==null)||(cfg!=null&&a.config!=null&&cfg.raw.equals(a.config.raw));
              if(!same||a.cloudCatalogLabel.isEmpty())TvWebsiteSources.install(a,scope,gen,cfg,label);else a.cloudCatalogLabel=label;
              if(!same&&a.current!=null&&a.current.home)a.refresh();if(manual)a.toast(label);});
        }catch(Exception e){ui.post(()->{if(!valid(a,g))return;
          if(s.name().isEmpty()){new TvAccountSettings(a).detach();a.recreate();return;}if(s.generation()==gen&&e instanceof CloudTvSnapshot.AccessDenied){a.cloudCatalogLabel="网站未授权读取订阅";if(a.player!=null&&a.cloudPlayingManaged)a.releasePlayer();a.config=null;a.closeEngines();a.back.clear();if(a.current!=null)a.open(new MainActivity.Screen(a::home),false);}
          if(e instanceof CloudTvSnapshot.Unavailable)a.cloudCatalogLabel=e.getMessage();if(manual)a.toast(e instanceof CloudTvSnapshot.Unavailable?e.getMessage():"暂时无法获取网站线路");});}});
    }
    static void pause(MainActivity a){
        Pending p;
        synchronized(lifecycle){
            if(active!=a)return;
            active=null;++epoch;
            if(scheduled!=null){scheduled.cancel(false);scheduled=null;}
            p=pending;pending=null;
        }
        if(prompt!=null){prompt.dismiss();prompt=null;}
        if(p!=null)io.execute(()->{if(p.started)terminal(a,p,"failed");else release(a,p);});
    }
    private static void later(MainActivity a,int gen,long delay){
        synchronized(lifecycle){
            if(!valid(a,gen))return;
            if(scheduled!=null)scheduled.cancel(false);
            scheduled=io.schedule(()->poll(a,gen),delay,TimeUnit.MILLISECONDS);
        }
    }
    /** Called after a confirmed pair; serialize with the current poll before rescheduling. */
    private static void wake(MainActivity a){
        final int g=epoch;
        io.execute(()->{if(valid(a,g)){policy.reset();later(a,g,1000);}});
    }
    private static void clearPending(Pending expected){
        synchronized(lifecycle){if(pending==expected)pending=null;}
    }
    private static void poll(MainActivity a,int gen){
        if(!valid(a,gen))return;int delay=45000;CloudTvTvStation s=service(a);
        try{if(s.name().isEmpty())return;long ownerGen=s.generation();Pending p=pending;if(p!=null){
            if(p.ownerGen!=ownerGen){clearPending(p);return;}delay=900;if(System.currentTimeMillis()>p.expires){clearPending(p);ui.post(()->{if(prompt!=null){prompt.dismiss();prompt=null;}});return;}
            if(System.currentTimeMillis()-p.lastRenew>9000){s.api(p.ownerGen,"pushes/"+p.id+"/renew","POST",new JSONObject().put("lease",p.lease),null).ok();p.lastRenew=System.currentTimeMillis();}
            if(p.started){final Pending waiting=p;ui.post(()->checkFrame(a,waiting));}return;}
            JSONObject msg=s.api(ownerGen,"pushes/claim","POST",new JSONObject(),null).object().optJSONObject("message");
            if(msg==null){delay=policy.emptyDelay();return;}
            policy.reset();
            s.assertGeneration(ownerGen);p=new Pending();p.gen=gen;p.ownerGen=ownerGen;p.id=msg.getString("messageId");p.lease=msg.getString("lease");p.expires=msg.getLong("expiresAt");p.lastRenew=System.currentTimeMillis();
            if(!p.id.matches("[A-Za-z0-9_-]{1,128}")){return;}p.journal="seen."+s.accountScope()+"."+p.id;
            synchronized(lifecycle){if(valid(a,gen))pending=p;}
            if(!valid(a,gen)){release(a,p);return;}
            String recorded=a.getSharedPreferences("cloudtv_tv_receipts",0).getString(p.journal,"");if(!recorded.isEmpty()){terminal(a,p,"started".equals(recorded)?"failed":recorded);clearPending(p);return;}
            try{p.s=s.site(msg.getString("lineId"),msg.getLong("publishedRevision"),p.ownerGen);String vid=msg.getString("vodId");Cms.Listing result=Cms.listing(SourceController.engine(a,p.s).detail(vid));
                for(Cms.Video v:result.videos)if(vid.equals(v.id)){p.v=v;break;}if(p.v==null)throw new IllegalArgumentException();
                for(Cms.Line l:p.v.lines)if(msg.getString("groupId").equals(l.name)){if(p.line!=null)throw new IllegalArgumentException();p.line=l;}if(p.line==null)throw new IllegalArgumentException();
                for(Cms.Episode e:p.line.episodes)if(msg.getString("episodeId").equals(e.name)){if(p.ep!=null)throw new IllegalArgumentException();p.ep=e;}if(p.ep==null)throw new IllegalArgumentException();
                p.position=(int)Math.min(2147483647L,Math.max(0,msg.getLong("positionMs")));final Pending next=p;ui.post(()->offer(a,next));delay=900;
            }catch(Exception failure){if(valid(a,gen))terminal(a,p,"failed");clearPending(p);}
        }catch(Exception ignored){delay=pending!=null?9000:policy.errorDelay();}finally{if(valid(a,gen))later(a,gen,delay);}
    }
    private static void offer(MainActivity a,Pending p){if(!valid(a,p.gen)||p.ownerGen!=service(a).generation()||p!=pending)return;
        if(a.player==null){authorizeStart(a,p);return;}
        prompt=new TvWebsiteDialog(a).setTitle("收到接播请求").setMessage(p.v.title+" · "+p.ep.name+"\n从 "+p.position/1000+" 秒开始，是否替换当前影片？")
            .setNegativeButton("继续原片",(d,w)->done(a,p,"rejected")).setPositiveButton("接播",(d,w)->authorizeStart(a,p))
            .setOnCancelListener(d->done(a,p,"rejected")).create();prompt.show();}
    private static void authorizeStart(MainActivity a,Pending p){if(!valid(a,p.gen)||p.ownerGen!=service(a).generation()||p!=pending)return;
        io.execute(()->{try{service(a).api(p.ownerGen,"pushes/"+p.id+"/renew","POST",new JSONObject().put("lease",p.lease),null).ok();p.lastRenew=System.currentTimeMillis();ui.post(()->start(a,p));}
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
    private static void terminal(MainActivity a,Pending p,String status){try{if(p.journal!=null)a.getSharedPreferences("cloudtv_tv_receipts",0).edit().putString(p.journal,status).commit();service(a).api(p.ownerGen,"pushes/"+p.id+"/ack","POST",new JSONObject().put("status",status).put("lease",p.lease),null).ok();
        if(p.journal!=null)a.getSharedPreferences("cloudtv_tv_receipts",0).edit().remove(p.journal).apply();}catch(Exception ignored){}}
    private static void release(MainActivity a,Pending p){try{service(a).api(p.ownerGen,"pushes/"+p.id+"/release","POST",new JSONObject().put("lease",p.lease),null).ok();}catch(Exception ignored){}}
    interface Job{String run()throws Exception;}
    private static void job(MainActivity a,Job work){io.execute(()->{String msg;try{msg=work.run();}catch(Exception e){msg=e instanceof CloudTvSnapshot.Unavailable || e instanceof CloudTvSnapshot.AccessDenied ? e.getMessage() : e.getMessage()!=null&&e.getMessage().startsWith("CloudTV 设置冲突")?"设置有冲突，请在账号页选择处理设置冲突":("账号或密码错误，或账号不可用".equals(e.getMessage())||"此设备已被撤销或类型不匹配".equals(e.getMessage())||"请输入有效的 HTTPS 网站根地址".equals(e.getMessage())?e.getMessage():"操作未完成，请检查登录、配对状态或网络");}final String text=msg;ui.post(()->{if(a.isFinishing()||a.isDestroyed()||a.privateMode)return;new TvWebsiteDialog(a).setMessage(text).setPositiveButton("确定",null).show();});});}
    private static EditText field(MainActivity a,LinearLayout l,String hint,boolean pw){EditText v=new EditText(a);v.setSingleLine(true);v.setHint(hint);if(pw)v.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);l.addView(v);return v;}
    static void openLibrary(MainActivity a){TvWebsiteSources.choose(a);}
    private static void browse(MainActivity a,CloudTvTvStation s){
      final int gen=epoch;io.execute(()->{try{final String owner=s.accountScope();CloudTvTvStation.Library library=s.available();java.util.List<Cms.Site> sites=library.sites;
        ui.post(()->{if(!valid(a,gen))return;if(sites.isEmpty()){a.toast("这个账号没有启用的托管线路"+library.suffix);return;}
        String[] names=new String[sites.size()];for(int j=0;j<sites.size();j++)names[j]=sites.get(j).name;
        new TvWebsiteDialog(a).setTitle("选择托管线路"+library.suffix).setItems(names,(d,i)->{final Cms.Site site=sites.get(i);EditText query=new EditText(a);query.setSingleLine(true);
          new TvWebsiteDialog(a).setTitle("搜索 · "+site.name).setView(query).setNegativeButton("取消",null).setPositiveButton("搜索",(x,y)->{
            final String q=query.getText().toString().trim();if(q.isEmpty())return;io.execute(()->{try{if(!valid(a,gen)||!owner.equals(s.accountScope()))return;
              java.util.List<Cms.Video> videos=Cms.listing(SourceController.engine(a,site).search(q,1)).videos;ui.post(()->{if(!valid(a,gen))return;
                if(videos.isEmpty()){a.toast("没有找到节目");return;}String[] titles=new String[videos.size()];for(int j=0;j<titles.length;j++)titles[j]=videos.get(j).title;
                new TvWebsiteDialog(a).setTitle("搜索结果").setItems(titles,(p,k)->{try{if(valid(a,gen)&&owner.equals(s.accountScope()))a.detail(site,videos.get(k));}catch(Exception ignored){}}).show();});
            }catch(Exception e){ui.post(()->{if(valid(a,gen))a.toast("此线路暂不可用");});}});}).show();
        }).setNegativeButton("关闭",null).show();});
      }catch(Exception e){ui.post(()->{if(valid(a,gen))a.toast(e instanceof CloudTvSnapshot.Unavailable || e instanceof CloudTvSnapshot.AccessDenied ? e.getMessage() : "暂时无法读取线路");});}});}
    private static void unpair(MainActivity a,CloudTvTvStation s){
        int g=epoch;long ownerGen=s.generation();io.execute(()->{try{JSONArray rows=s.api(ownerGen,"pairs","GET",null,null).array();java.util.List<String> ids=new java.util.ArrayList<>(),labels=new java.util.ArrayList<>();
        for(int i=0;i<rows.length();i++){JSONObject pair=rows.getJSONObject(i);if(!"active".equals(pair.optString("status")))continue;ids.add(pair.getString("id"));String id=pair.getString("mobile_id");labels.add("移动设备 · "+id.substring(Math.max(0,id.length()-6)));}
        ui.post(()->{if(!valid(a,g))return;if(ids.isEmpty()){a.toast("没有绑定的移动设备");return;}new TvWebsiteDialog(a).setTitle("选择取消绑定的设备")
          .setItems(labels.toArray(new String[0]),(x,i)->new TvWebsiteDialog(a).setMessage("取消绑定后，这台设备不能再向电视接播。").setNegativeButton("保留",null).setPositiveButton("取消绑定",(b,k)->job(a,()->{s.api(ownerGen,"pairs/"+ids.get(i),"DELETE",null,null).ok();return "已取消绑定";})).show()).setNegativeButton("关闭",null).show();});
        }catch(Exception e){ui.post(()->{if(valid(a,g))a.toast("未能获取设备");});}});}
    static void show(MainActivity a){if(a.privateMode)return;CloudTvTvStation s=service(a);
      if(s.name().isEmpty()){LinearLayout l=new LinearLayout(a);l.setOrientation(LinearLayout.VERTICAL);EditText url=field(a,l,"HTTPS 服务地址",false),name=field(a,l,"用户名",false),pass=field(a,l,"密码",true);
        new TvWebsiteDialog(a).setTitle("CloudTV 电视登录").setView(l).setNegativeButton("取消",null).setPositiveButton("登录",(d,w)->{
          String base=url.getText().toString(),user=name.getText().toString(),pwd=pass.getText().toString();pass.setText("");job(a,()->{s.login(base,user,pwd);ui.post(()->{if(!a.isFinishing()&&!a.isDestroyed())a.recreate();});return "已登录";});}).show();return;}
      final long ownerGen=s.generation();new TvWebsiteDialog(a).setTitle("CloudTV · "+s.name()+(s.persisted()?"":"（仅本次登录，重启需重登）")).setItems(new String[]{"更新托管线路和电视偏好","显示配对码","确认或拒绝待配对设备","退出账号","浏览托管线路","取消已绑定设备","处理设置冲突","登录设备","观影同步"},(d,i)->{
        if(i==8)ViewingLibrary.show(a,null);
        if(i==7)TvCloudDevices.show(a);
        if(i==0)refresh(a,true);
        if(i==6)TvSettingsActions.conflicts(a);if(i==4)TvWebsiteSources.choose(a);if(i==5)unpair(a,s);
        if(i==1)job(a,()->"电视配对码（两分钟有效）\n"+s.api(ownerGen,"pair-tickets","POST",new JSONObject(),null).object().getString("code"));
        if(i==2)io.execute(()->{try{JSONArray pairs=s.api(ownerGen,"pairs","GET",null,null).array();for(int j=0;j<pairs.length();j++){JSONObject pair=pairs.getJSONObject(j);if(!"pending".equals(pair.optString("status")))continue;
                String id=pair.getString("id");ui.post(()->{if(a.privateMode||active!=a||ownerGen!=s.generation())return;new TvWebsiteDialog(a).setTitle("允许同账号移动设备向这台电视接播？")
                    .setPositiveButton("允许",(x,y)->job(a,()->{s.api(ownerGen,"pairs/"+id+"/confirm","POST",new JSONObject().put("accept",true),null).ok();wake(a);return "配对成功";}))
                    .setNegativeButton("拒绝",(x,y)->job(a,()->{s.api(ownerGen,"pairs/"+id+"/confirm","POST",new JSONObject().put("accept",false),null).ok();return "已拒绝";})).show();});return;}
                ui.post(()->a.toast("没有待配对设备"));}catch(Exception e){ui.post(()->a.toast("未能读取配对状态"));}});
        if(i==3)TvSettingsActions.logout(a);}).setNegativeButton("关闭",null).show();}
}
