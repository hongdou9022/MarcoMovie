package com.pilipala.marcomovie;
import android.app.AlertDialog;
import android.text.InputType;
import android.widget.*;
import java.util.List;
import java.util.concurrent.*;
import org.json.*;

/** CloudTV account and managed library. Never imports the account URL into the manual source library. */
final class CloudTvMobilePanel {
    private static final ExecutorService IO=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"cloudtv-account");t.setDaemon(true);return t;});
    private static long lastCheck;
    interface Work<T>{T get() throws Exception;}interface Done<T>{void accept(T t);}
    private static <T> void job(MainActivity a,Work<T> w,Done<T> done){
        IO.execute(()->{try{T v=w.get();a.runOnUiThread(()->{if(!a.isFinishing()&&!a.isDestroyed()&&!a.privateMode)done.accept(v);});}
        catch(Exception ex){String msg=ex.getMessage();String safe=ex instanceof CloudTvSnapshot.Unavailable || ex instanceof CloudTvSnapshot.AccessDenied ? msg : msg!=null&&(msg.equals("账号或密码错误，或账号不可用")||msg.equals("此设备已被撤销或类型不匹配")||msg.equals("请输入有效的 HTTPS 网站根地址")||msg.startsWith("CloudTV 请求失败（")||msg.startsWith("CloudTV 设置冲突"))?msg:"请检查登录状态、网络和服务配置";a.runOnUiThread(()->{if(!a.isFinishing()&&!a.isDestroyed())a.toast(safe);});}});
    }
    private static final ExecutorService PREFS=Executors.newSingleThreadExecutor();
    private static final java.util.concurrent.atomic.AtomicLong refreshOrder=new java.util.concurrent.atomic.AtomicLong();
    static void foreground(MainActivity a){refresh(a,false);}
    static void reconnected(MainActivity a){lastCheck=0;refresh(a,false);}
    static void refresh(MainActivity a,boolean force){
        CloudTvSession s=CloudTvSession.get(a);if(a.privateMode||s.username().isEmpty())return;
        long now=android.os.SystemClock.elapsedRealtime();if(!force&&lastCheck!=0&&now-lastCheck<30000)return;lastCheck=now;
        long gen=s.generation(),order=refreshOrder.incrementAndGet();
        PREFS.execute(()->{try{s.assertGeneration(gen);if(!a.privateMode){try{if(s.deviceId().isEmpty())s.verifyIdentity(a);}catch(Exception retry){}s.assertGeneration(gen);new CloudTvPortablePrefs(a).sync();}}catch(Exception ignored){/* independently retried */}});
        IO.execute(()->{try{
            s.assertGeneration(gen);if(a.privateMode)return;CloudTvManagedCatalog.Snapshot snap=new CloudTvManagedCatalog(a).available();
            Cms.Config cfg=snap.count==0?null:Cms.parseConfig(snap.raw,"");String label=snap.fromCache?(snap.count==0?"此账号暂无已启用线路 · ":"")+snap.data.cacheLabel():(snap.count==0?"此账号暂无启用线路":"已更新");
            a.runOnUiThread(()->{if(a.isDestroyed()||a.isFinishing()||a.privateMode||s.generation()!=gen||refreshOrder.get()!=order)return;
                boolean same=(cfg==null&&a.config==null)||(cfg!=null&&a.config!=null&&cfg.raw.equals(a.config.raw));
                if(!same||a.cloudCatalogLabel.isEmpty())MobileWebsiteSources.install(a,snap.owner,gen,cfg,label);else a.cloudCatalogLabel=label;
                if(!same&&a.current!=null&&a.current.home)a.refresh();if(force)a.toast(label);
            });
        }catch(Exception failed){a.runOnUiThread(()->{if(a.isFinishing()||a.isDestroyed()||a.privateMode)return;
            boolean denied=failed instanceof CloudTvSnapshot.AccessDenied;
            if(s.username().isEmpty()){new MobileAccountSettings(a).detach();a.recreate();return;}if(s.generation()==gen&&denied){a.cloudCatalogLabel="网站未授权读取订阅";if(a.player!=null&&a.cloudPlayingManaged)a.releasePlayer();a.config=null;a.closeEngines();a.back.clear();if(a.current!=null)a.open(new MainActivity.Screen(a::home),false);}
            if(failed instanceof CloudTvSnapshot.Unavailable)a.cloudCatalogLabel=failed.getMessage();if(force)a.toast(denied?"网站未授权读取订阅":failed instanceof CloudTvSnapshot.Unavailable?failed.getMessage():"暂时无法获取订阅，请稍后重试");});}});
    }
    private static EditText field(MainActivity a,LinearLayout l,String hint,boolean secret){EditText e=new EditText(a);e.setSingleLine(true);e.setHint(hint);
        if(secret)e.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        l.addView(e);return e;}
    static void openLibrary(MainActivity a){
        MobileWebsiteSources.choose(a);
    }
    static void show(MainActivity a){
        if(a.privateMode){a.toast("请先退出隐私空间");return;}CloudTvSession s=CloudTvSession.get(a);
        if(s.username().isEmpty()){LinearLayout l=new LinearLayout(a);l.setOrientation(LinearLayout.VERTICAL);
            EditText url=field(a,l,"HTTPS 服务地址",false),name=field(a,l,"用户名",false),pass=field(a,l,"密码",true);
            new MobileWebsiteDialog(a).setTitle("登录 CloudTV").setView(l).setNegativeButton("取消",null).setPositiveButton("登录",(q,i)->{
                String u=url.getText().toString(),n=name.getText().toString(),p=pass.getText().toString();pass.setText("");
                job(a,()->{s.login(u,n,p);return true;},v->{lastCheck=0;a.recreate();});}).show();return;}
        String[] choices={"浏览托管线路","刷新订阅和设置","配对电视（输入配对码）","退出此账号","处理设置冲突","登录设备","观影同步"};
        new MobileWebsiteDialog(a).setTitle("CloudTV · "+s.username()+(s.persisted()?"":"（仅本次登录，重启需重登）")).setItems(choices,(dialog,i)->{
            if(i==6)ViewingLibrary.show(a,null);
            if(i==5)MobileCloudDevices.show(a);
            if(i==0)MobileWebsiteSources.choose(a);
            if(i==1)refresh(a,true);
            if(i==4)MobileSettingsActions.conflicts(a);
            if(i==2){EditText e=new EditText(a);e.setSingleLine(true);new MobileWebsiteDialog(a).setTitle("电视配对码").setView(e).setNegativeButton("取消",null)
                .setPositiveButton("配对",(x,y)->{String code=e.getText().toString().trim();job(a,()->{CloudTvSession.Reply r=s.call("POST","/api/v2/pairs",new JSONObject().put("code",code),null,null);r.ok();return true;},ok->a.toast("请在电视上确认"));}).show();}
            if(i==3)MobileSettingsActions.logout(a);
        }).setNegativeButton("关闭",null).show();
    }
    static void sendPlaying(MainActivity a,Cms.Site site,Cms.Video video,Cms.Line line,Cms.Episode ep,int position){
        if(a.privateMode||site==null||video==null||line==null||ep==null||!CloudTvManagedSites.managed(a,site)){a.toast("仅支持当前账号的托管剧集");return;}
        CloudTvSession s=CloudTvSession.get(a);job(a,()->{CloudTvSession.Reply r=s.call("GET","/api/v2/pairs",null,null,null);r.ok();return new JSONArray(r.body);},pairs->{
            java.util.ArrayList<String> ids=new java.util.ArrayList<>(),labels=new java.util.ArrayList<>();for(int i=0;i<pairs.length();i++){JSONObject p=pairs.optJSONObject(i);if(p==null||!"active".equals(p.optString("status")))continue;
                String id=p.optString("tv_id");ids.add(id);labels.add("Android TV · "+id.substring(Math.max(0,id.length()-6)));}
            if(ids.isEmpty()){a.toast("没有已配对的电视");return;}
            new MobileWebsiteDialog(a).setTitle("选择接播电视").setItems(labels.toArray(new String[0]),(x,i)->{
             String target=ids.get(i);new MobileWebsiteDialog(a).setTitle(labels.get(i)).setMessage(video.title+" · "+ep.name+"\n从 "+Math.max(0,position)/1000+" 秒开始")
             .setNegativeButton("取消",null).setPositiveButton("发送",(q,j)->job(a,()->{
                CloudTvManagedCatalog.Snapshot snap=new CloudTvManagedCatalog(a).current();if(snap==null||snap.revision<1)throw new java.io.IOException();
                boolean found=false;JSONArray sites=new JSONObject(snap.raw).getJSONArray("sites");for(int k=0;k<sites.length();k++)if(CloudTvManagedSites.wireKey(site).equals(sites.getJSONObject(k).getString("key")))found=true;
                if(!found)throw new java.io.IOException();String id=java.util.UUID.randomUUID().toString();
                JSONObject body=new JSONObject().put("messageId",id).put("targetDeviceId",target).put("publishedRevision",snap.revision).put("lineId",CloudTvManagedSites.wireKey(site).substring(3))
                  .put("vodId",video.id).put("groupId",line.name).put("episodeId",ep.name).put("positionMs",Math.max(0,position));
                s.call("POST","/api/v2/pushes",body,null,null).ok();return id;},id->{a.toast("已排队，等待电视接播");watch(a,s,id,0);})).show();
            }).show();});
    }
    private static void watch(MainActivity a,CloudTvSession s,String id,int attempt){
        if(attempt>=40||a.isFinishing()||a.isDestroyed()||a.privateMode)return;
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(()->{
            if(a.isFinishing()||a.isDestroyed()||a.privateMode||s.username().isEmpty())return;job(a,()->{CloudTvSession.Reply r=s.call("GET","/api/v2/pushes/"+id,null,null,null);r.ok();return r.json().getString("status");},state->{
                if("queued".equals(state)||"claimed".equals(state)){if(attempt==0&&"claimed".equals(state))a.toast("电视已领取");watch(a,s,id,attempt+1);}
                else a.toast("played".equals(state)?"电视已开始播放":"rejected".equals(state)?"电视选择继续原片":"expired".equals(state)?"接播请求已过期":"电视无法播放此集");
            });},attempt<5?2000:8000);
    }
    private static void browse(MainActivity a,CloudTvManagedCatalog.Snapshot v){
        String suffix=v.fromCache?" · "+v.data.cacheLabel():"";
        try{CloudTvSession s=CloudTvSession.get(a);if(!v.owner.equals(s.owner()))return;
            if(v.count==0){a.toast("此账号当前没有启用的线路"+suffix);return;}
            Cms.Config cfg=Cms.parseConfig(v.raw,"");String[] labels=new String[cfg.sites.size()];for(int i=0;i<labels.length;i++)labels[i]=cfg.sites.get(i).name;
            new MobileWebsiteDialog(a).setTitle("托管线路"+suffix).setItems(labels,(q,i)->{
                Cms.Site site=cfg.sites.get(i);CloudTvManagedSites.remember(v.owner,site,s.generation());if(!SourceController.available(a,cfg,site)){a.toast("当前客户端不支持此线路所需的运行时");return;}
                EditText term=new EditText(a);term.setSingleLine(true);term.setHint("节目名称");new MobileWebsiteDialog(a).setTitle(site.name).setView(term)
                  .setNegativeButton("取消",null).setPositiveButton("搜索",(x,y)->{String query=term.getText().toString().trim();if(query.isEmpty())return;
                    job(a,()->{if(!v.owner.equals(s.owner()))throw new java.io.IOException();return Cms.listing(SourceController.engine(a,site).search(query,1)).videos;},rows->{
                        if(rows.isEmpty()){a.toast("没有匹配的节目");return;}String[] titles=new String[rows.size()];for(int j=0;j<titles.length;j++)titles[j]=rows.get(j).title;
                        new MobileWebsiteDialog(a).setTitle("搜索结果").setItems(titles,(w,j)->{try{if(v.owner.equals(s.owner()))a.detail(site,rows.get(j));}catch(Exception ignored){}}).show();});}).show();
            }).setNegativeButton("关闭",null).show();}catch(Exception e){a.toast("托管订阅不可用");}
    }
}
