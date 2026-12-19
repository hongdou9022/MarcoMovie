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
        catch(Exception ex){String msg=ex.getMessage();String safe=msg!=null&&(msg.startsWith("CloudTV 请求失败（")||msg.startsWith("CloudTV 设置冲突"))?msg:"请检查登录状态、网络和服务配置";a.runOnUiThread(()->{if(!a.isFinishing()&&!a.isDestroyed())a.toast(safe);});}});
    }
    static void foreground(MainActivity a){if(a.privateMode||CloudTvSession.get(a).username().isEmpty())return;
        long n=android.os.SystemClock.elapsedRealtime();if(lastCheck!=0&&n-lastCheck<60000)return;lastCheck=n;
        IO.execute(()->{try{if(!a.privateMode&& !CloudTvSession.get(a).username().isEmpty()){new CloudTvManagedCatalog(a).sync();new CloudTvPortablePrefs(a).sync();}}catch(Exception ignored){/* last good snapshot remains available offline */}});
    }
    private static EditText field(MainActivity a,LinearLayout l,String hint,boolean secret){EditText e=new EditText(a);e.setSingleLine(true);e.setHint(hint);
        if(secret)e.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        l.addView(e);return e;}
    static void openLibrary(MainActivity a){
        if(a.privateMode)return;
        job(a,()->{CloudTvManagedCatalog cat=new CloudTvManagedCatalog(a);CloudTvManagedCatalog.Snapshot cached=cat.current();return cached==null?cat.sync():cached;},v->browse(a,v));
    }
    static void show(MainActivity a){
        if(a.privateMode){a.toast("请先退出隐私空间");return;}CloudTvSession s=CloudTvSession.get(a);
        if(s.username().isEmpty()){LinearLayout l=new LinearLayout(a);l.setOrientation(LinearLayout.VERTICAL);
            EditText url=field(a,l,"HTTPS 服务地址",false),name=field(a,l,"用户名",false),pass=field(a,l,"密码",true);
            new AlertDialog.Builder(a).setTitle("登录 CloudTV").setView(l).setNegativeButton("取消",null).setPositiveButton("登录",(q,i)->{
                String u=url.getText().toString(),n=name.getText().toString(),p=pass.getText().toString();pass.setText("");
                job(a,()->{s.login(u,n,p);return true;},v->{show(a);foreground(a);});}).show();return;}
        String[] choices={"浏览托管线路","刷新订阅和设置","配对电视（输入配对码）","退出此账号","处理设置冲突"};
        new AlertDialog.Builder(a).setTitle("CloudTV · "+s.username()).setItems(choices,(dialog,i)->{
            if(i==0)job(a,()->{CloudTvManagedCatalog cat=new CloudTvManagedCatalog(a);CloudTvManagedCatalog.Snapshot x=cat.current();return x==null?cat.sync():x;},v->browse(a,v));
            if(i==1)job(a,()->{CloudTvManagedCatalog.Snapshot v=new CloudTvManagedCatalog(a).sync();new CloudTvPortablePrefs(a).sync();return v.count;},n->a.toast("已同步 "+n+" 条托管线路"));
            if(i==4)new AlertDialog.Builder(a).setTitle("本机与服务器修改了相同设置").setMessage("保留本机会上传本机改动；采用服务器会替换本机尚未上传的设置。取消则不修改双方。").setNegativeButton("取消",null).setNeutralButton("采用服务器",(d,n)->job(a,()->{new CloudTvPortablePrefs(a).sync(2);return true;},v->a.toast("已采用服务器偏好"))).setPositiveButton("保留本机",(d,n)->job(a,()->{new CloudTvPortablePrefs(a).sync(1);return true;},v->a.toast("已保存本机偏好"))).show();
            if(i==2){EditText e=new EditText(a);e.setSingleLine(true);new AlertDialog.Builder(a).setTitle("电视配对码").setView(e).setNegativeButton("取消",null)
                .setPositiveButton("配对",(x,y)->{String code=e.getText().toString().trim();job(a,()->{CloudTvSession.Reply r=s.call("POST","/api/v2/pairs",new JSONObject().put("code",code),null,null);r.ok();return true;},ok->a.toast("请在电视上确认"));}).show();}
            if(i==3)job(a,()->{synchronized(s){String o=s.owner();try{new CloudTvManagedCatalog(a).clear(o);new CloudTvPortablePrefs(a).clear(o);}finally{s.logout();}return true;}},v->{a.closeEngines();a.toast("已退出，手工订阅未变");});
        }).setNegativeButton("关闭",null).show();
    }
    static void sendPlaying(MainActivity a,Cms.Site site,Cms.Video video,Cms.Line line,Cms.Episode ep,int position){
        if(a.privateMode||site==null||video==null||line==null||ep==null||!CloudTvDanmu.managed(a,site)){a.toast("仅支持当前账号的托管剧集");return;}
        CloudTvSession s=CloudTvSession.get(a);job(a,()->{CloudTvSession.Reply r=s.call("GET","/api/v2/pairs",null,null,null);r.ok();return new JSONArray(r.body);},pairs->{
            java.util.ArrayList<String> ids=new java.util.ArrayList<>(),labels=new java.util.ArrayList<>();for(int i=0;i<pairs.length();i++){JSONObject p=pairs.optJSONObject(i);if(p==null||!"active".equals(p.optString("status")))continue;
                String id=p.optString("tv_id");ids.add(id);labels.add("Android TV · "+id.substring(Math.max(0,id.length()-6)));}
            if(ids.isEmpty()){a.toast("没有已配对的电视");return;}
            new AlertDialog.Builder(a).setTitle("选择接播电视").setItems(labels.toArray(new String[0]),(x,i)->{
             String target=ids.get(i);new AlertDialog.Builder(a).setTitle(labels.get(i)).setMessage(video.title+" · "+ep.name+"\\n从 "+Math.max(0,position)/1000+" 秒开始")
             .setNegativeButton("取消",null).setPositiveButton("发送",(q,j)->job(a,()->{
                CloudTvManagedCatalog.Snapshot snap=new CloudTvManagedCatalog(a).current();if(snap==null||snap.revision<1)throw new java.io.IOException();
                boolean found=false;JSONArray sites=new JSONObject(snap.raw).getJSONArray("sites");for(int k=0;k<sites.length();k++)if(site.key.equals(sites.getJSONObject(k).getString("key")))found=true;
                if(!found)throw new java.io.IOException();String id=java.util.UUID.randomUUID().toString();
                JSONObject body=new JSONObject().put("messageId",id).put("targetDeviceId",target).put("publishedRevision",snap.revision).put("lineId",site.key.substring(3))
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
        if(v.count==0){a.toast("此账号当前没有启用的线路");return;}
        try{CloudTvSession s=CloudTvSession.get(a);if(!v.owner.equals(s.owner()))return;
            Cms.Config cfg=Cms.parseConfig(v.raw,"");String[] labels=new String[cfg.sites.size()];for(int i=0;i<labels.length;i++)labels[i]=cfg.sites.get(i).name;
            new AlertDialog.Builder(a).setTitle("托管线路").setItems(labels,(q,i)->{
                Cms.Site site=cfg.sites.get(i);CloudTvDanmu.remember(v.owner,site);if(!SourceController.available(a,cfg,site)){a.toast("当前客户端不支持此线路所需的运行时");return;}
                EditText term=new EditText(a);term.setSingleLine(true);term.setHint("节目名称");new AlertDialog.Builder(a).setTitle(site.name).setView(term)
                  .setNegativeButton("取消",null).setPositiveButton("搜索",(x,y)->{String query=term.getText().toString().trim();if(query.isEmpty())return;
                    job(a,()->{if(!v.owner.equals(s.owner()))throw new java.io.IOException();return Cms.listing(SourceController.engine(a,site).search(query,1)).videos;},rows->{
                        if(rows.isEmpty()){a.toast("没有匹配的节目");return;}String[] titles=new String[rows.size()];for(int j=0;j<titles.length;j++)titles[j]=rows.get(j).title;
                        new AlertDialog.Builder(a).setTitle("搜索结果").setItems(titles,(w,j)->{try{if(v.owner.equals(s.owner()))a.detail(site,rows.get(j));}catch(Exception ignored){}}).show();});}).show();
            }).setNegativeButton("关闭",null).show();}catch(Exception e){a.toast("托管订阅不可用");}
    }
}
