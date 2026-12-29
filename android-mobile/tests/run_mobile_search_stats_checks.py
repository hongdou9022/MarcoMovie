'''CT-75 / CT-84. Real mobile coordinator, measurements and sheet callbacks with local fixtures only.'''
from pathlib import Path
import os
import subprocess
import tempfile
from java_dependencies import ensure_json_jar

project = Path(__file__).resolve().parents[1]
src = project / 'src/main/java/com/cloud/movie'
shared = project.parent / 'shared/java/com/pilipala/source'
jdk = Path(os.environ.get('MARCOMOVIE_JDK') or os.environ['JAVA_HOME']) / 'bin'

# Compile the production session, cache, delivery gate and full search lambda together.
search = (src / 'MobileSearchPage.java').read_text('utf8')


def section(start, end):
    offset = search.index(start)
    return search[offset:search.index(end, offset)]


page = '\n'.join([
    section('static final class Hit {', 'static List<Hit> groupConfirmedHits'),
    section('static final class SearchSession {', '/**\n     * Pure incremental'),
    section('private static final long SITE_SEARCH_CACHE_TTL_MS', 'static boolean isNonMediaUtilitySite'),
    section('static boolean shouldCacheSiteSearchResult', 'static long computePerSourceTimeoutMs'),
    section('static List<Hit> prepareIncomingSiteBatch', 'private static final Object SESSION_LOCK'),
    section('private static final Object SESSION_LOCK', 'private MobileSearchPage()'),
    section('static long beginPage()', 'static SearchSession cachedSessionFor'),
])
launch = section('final TvSearchContext searchCtx =', 'session.coordinator = coordinator;')
for name in ['MobileSettingsIndex', 'MobileSettingsScreen']:
    assert 'ms-search-stats' in (src / (name + '.java')).read_text('utf8')

fixtures = {
    'android/content/Context': 'public class Context { public static final int MODE_PRIVATE=0; }',
    'android/view/View': 'public class View { public boolean attached=true; }',
    'android/content/SharedPreferences': '''
public class SharedPreferences {
    final java.util.Map<String,String> data = new java.util.HashMap<>();
    public String getString(String k,String def){return data.getOrDefault(k,def);}
    public java.util.Map<String,?> getAll(){return new java.util.HashMap<>(data);}
    public Editor edit(){return new Editor();}
    public class Editor {
        public Editor putString(String k,String v){data.put(k,v);return this;}
        public Editor remove(String k){data.remove(k);return this;}
        public void apply(){}
    }
}''',
    'com/pilipala/catpaw/CatPawHost': '''
public class CatPawHost {
    public static class DrpySourceException extends java.io.IOException {
        public String code="drpy_verification_required";
    }
}''',
}

probe = r'''
package com.cloud.movie;
import android.content.SharedPreferences;
import android.view.View;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import com.cloud.movie.SearchCoordinator.Outcome;
import java.lang.ref.WeakReference;
import org.json.JSONObject;

// Other fixtures exercise actual credential resolution. Model a revoked drive before counting.
class NetdiskStore {
    static long current;
    static long revision(){return current;}
}
class MobileDriveSearch {
    static List<Cms.Video> results(MainActivity ignored, Cms.Site site, List<Cms.Video> videos) {
        List<Cms.Video> filtered=new ArrayList<>(videos);
        filtered.removeIf(video -> "disabled-drive".equals(video.id));
        return filtered;
    }
}
class MainActivity {
    static class Screen { boolean mobileDetail; }
    static final ThreadLocal<String> ACTIVE_EXTENSION_SITE_KEY = new ThreadLocal<>();
    Screen current=new Screen();
    ArrayDeque<Screen> back=new ArrayDeque<>();
    int engineEpoch=1, generation=1;
    SharedPreferences cooldown=new SharedPreferences();
    SharedPreferences mobilePrefs(){return cooldown;}
    void beginBackgroundRace(){}
    void endBackgroundRace(){}
    boolean privateMode, switchingPrivacy, foreground=true;
    Cms.Config config=new Cms.Config();
    String net="private-network";
    SharedPreferences data=new SharedPreferences();
    SharedPreferences getSharedPreferences(String name,int mode) {
        if(!"mobile.search.stats.v1".equals(name) || !Thread.currentThread().getName().equals("mobile-search-stats"))
            throw new AssertionError("unexpected store/thread");
        return data;
    }
    boolean isDestroyed(){return false;}
    boolean isFinishing(){return false;}
    void toast(String message){}
    Ui ui=new Ui();
    static class Ui {
        BlockingQueue<Runnable> queue=new LinkedBlockingQueue<>();
        void post(Runnable r){
            if(Thread.currentThread().getName().equals("mobile-search-stats")) r.run();
            else queue.add(r);
        }
        Runnable next()throws Exception{
            Runnable r=queue.poll(5,TimeUnit.SECONDS);
            if(r==null)throw new AssertionError("missing search callback");
            return r;
        }
    }
}
class CloudTvSession {
    static CloudTvSession user=new CloudTvSession();
    static CloudTvSession get(MainActivity a){return user;}
    long epoch=1;
    String owner="private-user";
    long generation(){return epoch;}
    String ownerAt(long g){return g==epoch?owner:"";}
}
class MobileLineJournal {
    static String network(MainActivity a){return a.net;}
    static boolean verify(MainActivity a,String net){return net.equals(a.net);}
    static String bucket(String net){return net;}
}
class MobileRootShell {static int activeTab=3,TAB_SEARCH=1,TAB_SETTINGS=3,settingsSubPage=1;}
class UiCompat {static boolean isAttached(View view){return view.attached;}}
class SourceController {
    static AtomicInteger calls=new AtomicInteger();
    static Map<Cms.Site,Callable<String>> sources=new HashMap<>();
    static Callable<String> reply;
    static boolean failEngine;
    static SourceEngine engine(MainActivity a,Cms.Site site,TvSearchContext context)throws Exception{
        Callable<String> fetch=sources.containsKey(site)?sources.get(site):reply;
        if(failEngine || fetch==null)throw new java.io.IOException("construction");
        return (SourceEngine)java.lang.reflect.Proxy.newProxyInstance(SourceEngine.class.getClassLoader(),
                new Class[]{SourceEngine.class},(o,m,args)->{
                    if(!m.getName().equals("search"))throw new AssertionError(m);
                    calls.incrementAndGet();
                    return fetch.call();
                });
    }
}
class MobileSearchPage {
    PAGE_METHODS
    static SearchSession start(MainActivity a,List<Cms.Site> sites,String q,long perSourceTimeoutMs){
        return start(a,sites,q,perSourceTimeoutMs,true);
    }
    static SearchSession start(MainActivity a,List<Cms.Site> sites,String q,long perSourceTimeoutMs,boolean exact){
        MainActivity.Screen owner=a.current;
        long token=beginResolution();
        SearchSession session=startSession(token,q,false,a.config,a.engineEpoch,a.generation,sites.size(),exact);
        session.bind(owner,token,a.generation,()->{});
        long sessionTimeoutMs=6000;
        int poolCap=4;
        LAUNCH
        session.coordinator=coordinator;
        coordinator.start(sites,q);
        return session;
    }
    static List<Cms.Site> collectAvailableSearchableSites(MainActivity a,Cms.Config config){return config.sites;}
}
class MobileWebsiteDialog {
    interface Click {void run(Object d,int which);}
    static MobileWebsiteDialog shown;
    String text;
    String[] items;
    Click pick,reset;
    MobileWebsiteDialog(MainActivity a){}
    MobileWebsiteDialog setItems(String[] labels,Click action){items=labels;pick=action;return this;}
    MobileWebsiteDialog setTitle(String title){return this;}
    MobileWebsiteDialog setMessage(String message){text=message;return this;}
    MobileWebsiteDialog setPositiveButton(String name,Click action){return this;}
    MobileWebsiteDialog setNeutralButton(String name,Click action){reset=action;return this;}
    void show(){shown=this;}
}
class MobileBottomSheet {
    static Runnable confirm;
    static boolean hasActiveDialog(MainActivity a){return false;}
    static void showConfirm(MainActivity a,String t,String m,String label,boolean danger,Runnable action){confirm=action;}
}
class Check {
    static MainActivity a=new MainActivity();
    static CloudTvSession user=CloudTvSession.get(a);
    static int checks;
    static void check(boolean pass,String label){checks++;if(!pass)throw new AssertionError(label);}
    static Cms.Site site(String id){
        Cms.Site s=new Cms.Site();s.key="private-source-"+id;s.name="同名";a.config.sites.add(s);return s;
    }
    static <T> T io(Callable<T> c)throws Exception{
        FutureTask<T> task=new FutureTask<>(c);MobileSearchStats.background(task);return task.get(5,TimeUnit.SECONDS);
    }
    static MobileSearchStats.Row read(Cms.Site s)throws Exception{
        return io(()->new MobileSearchStats(a).review(Collections.singletonList(s)).get(0));
    }
    static String hit(){return "{\"list\":[{\"vod_id\":\"private-video\",\"vod_name\":\"验证码影片\"}]}";}
    static String empty(){return "{\"list\":[]}";}
    static void accept(MobileSearchStats stats,Cms.Site s,Outcome outcome,boolean hits){
        MobileSearchStats.Request req=stats.take(s);
        if(req!=null)stats.accept(s,req.counted(outcome),req.elapsed,hits);
    }
    static void run(Cms.Site s,Callable<String> call,long ms,Outcome expected)throws Exception{
        MobileSearchStats stats=new MobileSearchStats(a);
        CountDownLatch done=new CountDownLatch(1);
        AtomicReference<Outcome> result=new AtomicReference<>();
        try(SearchCoordinator c=new SearchCoordinator((source,q)->stats.measure(source,call),(source,items,out)->{
            result.set(out);accept(stats,source,out,!items.isEmpty());accept(stats,source,out,true);
            done.countDown();
        },ms,6000)){
            c.start(Collections.singletonList(s),"private-keyword");
            check(done.await(5,TimeUnit.SECONDS) && result.get()==expected,"outcome "+expected);
        }
    }
    // Hold the exact point after the runner signals completion but before Job.run's finally.
    // In the second ordering the worker owns the registry monitor when the timer tries to
    // register. The worker can therefore leave before the timer acquires that monitor.
    static void exitOrder(boolean exitFirst)throws Exception{
        Cms.Site source=new Cms.Site();source.key="exit-order-"+exitFirst;
        CountDownLatch entered=new CountDownLatch(1),returning=new CountDownLatch(1);
        CountDownLatch signal=new CountDownLatch(1),leave=new CountDownLatch(1);
        AtomicReference<Outcome> result=new AtomicReference<>();
        AtomicInteger calls=new AtomicInteger();
        try(SearchCoordinator c=new SearchCoordinator((s,q)->{
            entered.countDown();signal.await();returning.countDown();leave.await();
            return Collections.emptyList();
        },(s,items,out)->{
            if(Thread.holdsLock(SearchCoordinator.class))throw new AssertionError("listener inside registry lock");
            calls.incrementAndGet();result.set(out);
        })){
            SearchCoordinator.Job job=c.new Job(source,"cancelled");
            Thread worker=new Thread(()->{
                if(exitFirst){synchronized(SearchCoordinator.class){job.run();}}
                else job.run();
            });
            Thread timer=new Thread(()->job.finish(Collections.emptyList(),Outcome.TIMEOUT));
            worker.setDaemon(true);timer.setDaemon(true);worker.start();
            try{
                check(entered.await(2,TimeUnit.SECONDS),"runner entered");
                timer.start();
                if(exitFirst){
                    long limit=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
                    while(timer.getState()!=Thread.State.BLOCKED && timer.isAlive() && System.nanoTime()<limit)
                        Thread.yield();
                    check(job.done.get() && timer.getState()==Thread.State.BLOCKED,"timer waiting to register");
                }else{
                    timer.join(2000);
                    check(!timer.isAlive() && result.get()==Outcome.TIMEOUT,"timeout delivered while runner held");
                    signal.countDown();
                    check(returning.await(2,TimeUnit.SECONDS) && !job.exited.get()
                            && SearchCoordinator.isSiteWedged(source.key),"completion signal precedes worker cleanup");
                    run(source,Check::empty,2500,Outcome.BUSY);
                    Cms.Site other=new Cms.Site();other.key="exit-order-independent";
                    run(other,Check::empty,2500,Outcome.EMPTY);
                }
            }finally{
                signal.countDown();leave.countDown();worker.join(2000);timer.join(2000);
            }
            check(!worker.isAlive() && !timer.isAlive() && result.get()==Outcome.TIMEOUT
                    && calls.get()==1,"one timeout and no late result");
            check(!SearchCoordinator.isSiteWedged(source.key),"stale registration after exit, exitFirst="+exitFirst);
            run(source,()->{throw new SearchCoordinator.VerificationRequiredException();},2500,Outcome.VERIFICATION_REQUIRED);
            System.out.println("PASS search exit order exitFirst="+exitFirst);
        }
    }
    static Runnable prompt(Cms.Site s)throws Exception{
        MobileSearchStatsSheet.show(a,new View());io(()->null);
        MobileWebsiteDialog list=MobileWebsiteDialog.shown;
        check(list.items.length==a.config.sites.size(),"all current sites");
        list.pick.run(null,a.config.sites.indexOf(s));
        MobileWebsiteDialog.shown.reset.run(null,0);
        return MobileBottomSheet.confirm;
    }
    static int failures(Cms.Site site){
        JSONObject data=new JSONObject(a.cooldown.getString("mobile_site_search_stats_v1","{}"));
        return data.has(site.key)?data.getJSONObject(site.key).optInt("f"):0;
    }
    static MobileSearchPage.SearchSession dispatch(Cms.Site s,String q,Callable<String> reply)throws Exception{
        return dispatch(s,q,reply,true);
    }
    static MobileSearchPage.SearchSession dispatch(Cms.Site s,String q,Callable<String> reply,boolean exact)throws Exception{
        SourceController.reply=reply;
        MobileSearchPage.SearchSession session=MobileSearchPage.start(a,Collections.singletonList(s),q,2500,exact);
        a.ui.next().run();
        check(session.isComplete(),"accepted");
        return session;
    }
    static void integrated()throws Exception{
        MobileRootShell.activeTab=MobileRootShell.TAB_SEARCH;
        Cms.Site x=site("integration");
        SourceController.failEngine=true;
        MobileSearchPage.SearchSession noEngine=dispatch(x,"no engine",Check::hit);
        SourceController.failEngine=false;
        int construction=failures(x);
        check(noEngine.unavailableCount()==1 && SourceController.calls.get()==0 && read(x).total()==0,"no request");
        dispatch(x,"exception",()->{throw new java.io.IOException();});
        int exception=failures(x);
        dispatch(x,"bad",()->"{\"code\":503,\"list\":[]}");
        int bad=failures(x);
        dispatch(x,"auth",()->"{\"msg\":\"需要验证码\",\"list\":[]}");
        int auth=failures(x);
        dispatch(x,"cancel",()->{throw new CancellationException();});
        int cancelled=failures(x);
        System.out.println("CT84 mobile: construction/io/503/auth/cancel cooldown="+construction+"/"+exception+
                "/"+bad+"/"+auth+"/"+cancelled+" calls="+SourceController.calls+" samples="+read(x).total());
        check(construction==0 && exception==1 && bad==2 && auth==2 && cancelled==2 && read(x).failures==2,
                "only two dispatched failures; challenge and cancellation preserve cooldown");
        dispatch(x,"login",()->"{\"message\":\"请先登录\",\"list\":[]}");
        dispatch(x,"challenge",()->"{\"code\":\"drpy_verification_required\",\"list\":[]}");
        System.out.println("login/token samples="+read(x).total()+" cooldown="+failures(x));
        check(read(x).total()==2 && failures(x)==2,"explicit verification envelopes excluded");

        dispatch(x,"broken",()->"{bad");
        dispatch(x,"socket",()->{throw new java.net.SocketTimeoutException();});
        check(failures(x)==4 && read(x).timeouts==1 && read(x).failures==3,"parser and timeout");
        dispatch(x,"empty",Check::empty);
        check(failures(x)==0 && read(x).empty==1,"real empty recovers cooldown");
        dispatch(x,"not the title",Check::hit);
        check(read(x).empty==2 && read(x).hits==0,"exact filter before counting");
        check(dispatch(x,"验证码影片",Check::hit).hasHits() && read(x).hits==1,"title is not an envelope");
        int before=SourceController.calls.get();
        check(dispatch(x,"验证码影片",Check::empty).hasHits() && SourceController.calls.get()==before
                && read(x).total()==7,"cache preserves hits without sampling");
        check(dispatch(x,"partial",()->"{\"success\":false,\"list\":[{\"vod_id\":\"v\",\"vod_name\":\"partial\"}]}")
                .hasHits() && read(x).failures==4 && failures(x)==1,"retain items on explicit error");
        List<Cms.Site> one=Collections.singletonList(x);
        SourceController.reply=Check::empty;
        MobileSearchPage.start(a,one,"old",2500);
        Runnable old=a.ui.next();
        dispatch(x,"new",()->{throw new java.io.IOException();});
        old.run();
        check(read(x).total()==9 && failures(x)==2,"old queued success cannot overwrite new failure");
        MobileSearchPage.SearchSession stopped=MobileSearchPage.start(a,one,"stopped",2500);
        Runnable done=a.ui.next();
        stopped.stop();done.run();
        check(read(x).total()==9 && failures(x)==2,"cancelled while queued");
        dispatch(x,"network",()->{a.net="another";return empty();});
        check(read(x).total()==0,"no new connection sample");
        a.net="private-network";
        dispatch(x,"generation",()->{user.epoch++;return empty();});
        check(read(x).total()==9 && failures(x)==2,"scope changed before result");
        SourceController.reply=Check::empty;
        MobileSearchPage.start(a,one,"held",2500);
        Runnable held=a.ui.next();a.net="other";held.run();
        check(read(x).total()==0,"held result cannot move connections");
        a.net="private-network";
        check(read(x).total()==9 && failures(x)==2,"connection changed before UI acceptance");
        CountDownLatch release=new CountDownLatch(1),returned=new CountDownLatch(1);
        SourceController.reply=()->{
            try{release.await(5,TimeUnit.SECONDS);}catch(InterruptedException ignored){release.await(5,TimeUnit.SECONDS);}
            returned.countDown();return hit();
        };
        MobileSearchPage.start(a,one,"late",300);
        a.ui.next().run();
        int sent=SourceController.calls.get();
        try{
            check(dispatch(x,"busy",Check::empty).unavailableCount()==1 && SourceController.calls.get()==sent,
                    "busy retry did not call search");
        }finally{release.countDown();}
        check(returned.await(5,TimeUnit.SECONDS) && read(x).timeouts==2 && failures(x)==3,
                "late result and busy retry did not double charge");
        Cms.Site intr=site("intr");
        dispatch(intr,"interrupted",()->{Thread.currentThread().interrupt();throw new InterruptedException();});
        check(read(intr).total()==0 && failures(intr)==0,"interrupted engine is not a deadline");
        mixed();
        MobileRootShell.activeTab=MobileRootShell.TAB_SETTINGS;
        MobileSearchStatsSheet.show(a,new View());io(()->null);
        MobileWebsiteDialog.shown.pick.run(null,a.config.sites.size()-1);
        check(MobileWebsiteDialog.shown.reset==null && MobileWebsiteDialog.shown.text.contains("未发起")
                && MobileWebsiteDialog.shown.text.contains("需验证"),"unsampled detail explains exclusions");
    }
    // A coordinator RESULT can contain cards even when the response was rejected.
    static void retryWithCards(String label,Callable<String> first,long failures,boolean reuse)throws Exception{
        Cms.Site s=site(label);
        String query="验证码影片";
        check(dispatch(s,query,first).hasHits(),label+" keeps the first cards");
        a.net="private-network";
        MobileSearchStats.Row row=read(s);
        check(row.total()==failures && row.failures==failures,label+" samples");
        int before=SourceController.calls.get();
        boolean hit=dispatch(s,query,Check::empty).hasHits();
        check(hit==reuse && SourceController.calls.get()-before==(reuse?0:1),label+" cache retry");
    }
    static void cacheChecks()throws Exception{
        MobileRootShell.activeTab=MobileRootShell.TAB_SEARCH;
        retryWithCards("partial",()->new JSONObject(hit()).put("success",false).toString(),1,false);
        retryWithCards("unavailable",()->new JSONObject(hit()).put("code",503).toString(),1,false);
        retryWithCards("login",()->new JSONObject(hit()).put("code",401).toString(),0,false);
        retryWithCards("challenge",()->new JSONObject(hit()).put("code","drpy_verification_required").toString(),0,false);
        retryWithCards("captcha",()->new JSONObject(hit()).put("msg","请输入验证码").toString(),0,false);
        retryWithCards("interrupted-hit",()->{Thread.currentThread().interrupt();return hit();},0,false);
        retryWithCards("changed",()->{a.net="another";return hit();},0,false);
        // A missing network snapshot disables sampling, not successful searches.
        a.net=null;
        retryWithCards("unknown-error",()->new JSONObject(hit()).put("code",503).toString(),0,false);
        a.net=null;
        retryWithCards("unknown-ok",Check::hit,0,true);
    }
    static void modeChecks()throws Exception{
        String q="验证码影片";
        String sequel="{\"list\":[{\"vod_id\":\"sequel\",\"vod_name\":\"验证码影片2\"}]}";
        Cms.Site s=site("fuzzy-only");
        int before=SourceController.calls.get();
        check(dispatch(s,q,()->sequel,false).hasHits(),"fuzzy search keeps sequel");
        check(!dispatch(s,q,()->sequel).hasHits() && SourceController.calls.get()==before+2,
                "exact search fetches when only a sequel is cached");
        check(dispatch(s,q,Check::hit).hasHits() && SourceController.calls.get()==before+3,
                "second exact search finds a newly available title");
        check(dispatch(s,q,Check::empty).hasHits() && SourceController.calls.get()==before+3,
                "exact hit replaces fuzzy-only cache");
        MobileSearchStats.Row row=read(s);
        check(row.hits==2 && row.empty==1 && row.total()==3,"only real mode-switch requests count");

        Cms.Site kept=site("keep-fuzzy");
        before=SourceController.calls.get();
        check(dispatch(kept,q,()->sequel,false).hasHits(),"seed fuzzy-only list");
        check(!dispatch(kept,q,Check::empty).hasHits(),"exact refresh is empty");
        check(dispatch(kept,q,Check::empty,false).hasHits() && SourceController.calls.get()==before+2
                && read(kept).empty==1,"empty exact refresh leaves useful fuzzy results intact");

        Cms.Site both=site("mixed-titles");
        JSONObject mixed=new JSONObject(sequel);
        mixed.getJSONArray("list").put(new JSONObject(hit()).getJSONArray("list").get(0));
        before=SourceController.calls.get();
        check(dispatch(both,q,mixed::toString,false).snapshotHits().size()==2,"fuzzy has both titles");
        check(dispatch(both,q,Check::empty).snapshotHits().size()==1,"exact keeps only matching card");
        check(dispatch(both,q,Check::empty,false).snapshotHits().size()==2
                && SourceController.calls.get()==before+1 && read(both).total()==1,
                "switching modes reuses the complete list when an exact hit is present");
    }
    static void mixed()throws Exception{
        List<Cms.Site> sites=new ArrayList<>();
        org.json.JSONArray items=new org.json.JSONArray();
        for(int i=0;i<7;i++)items.put(new JSONObject().put("vod_id","v"+i).put("vod_name","sample"));
        String raw=new JSONObject().put("list",items).toString();
        for(int i=0;i<23;i++){
            Cms.Site s=site("mixed-"+i);sites.add(s);
            Callable<String> fetch=()->raw;
            if(i==17)fetch=Check::empty;
            if(i==18)fetch=()->{throw new java.io.IOException();};
            if(i==19)fetch=()->"{}";
            if(i==20)fetch=()->{throw new java.net.SocketTimeoutException();};
            if(i==21)fetch=()->{throw new com.pilipala.catpaw.CatPawHost.DrpySourceException();};
            if(i==22)fetch=null;
            SourceController.sources.put(s,fetch);
        }
        int before=SourceController.calls.get();
        MobileSearchPage.SearchSession round=MobileSearchPage.start(a,sites,"sample",2500);
        for(Cms.Site s:sites)a.ui.next().run();
        long samples=0;
        for(int i=0;i<sites.size();i++){
            MobileSearchStats.Row row=read(sites.get(i));
            samples+=row.total();
            check(row.total()==(i<21?1:0) && row.hits==(i<17?1:0),"mixed source "+i);
        }
        int calls=SourceController.calls.get()-before;
        check(round.isComplete() && round.unavailableCount()==5 && round.snapshotHits().size()==119
                && calls==22 && samples==21,"23 callbacks, 22 requests, 21 samples");
        System.out.println("CT84 mobile mixed: "+round.status()+" requests="+calls+" samples="+samples);
    }
    public static void main(String[] args)throws Exception{
        exitOrder(false);
        exitOrder(true);
        check(MobileSettingsIndex.hasUniqueKeys(),"settings key uniqueness");
        for(boolean tablet:new boolean[]{false,true}) {
            List<MobileSettingsIndex.Entry> found=MobileSettingsIndex.search("搜索源统计",tablet);
            check(found.size()==1 && "ms-search-stats".equals(found.get(0).key)
                    && found.get(0).subPage==MobileSettingsIndex.SUB_SOURCES,"searchable settings row");
        }
        Cms.Site x=site("A"), y=site("B");
        check(read(x).summary().contains("未知"),"unobserved");
        run(x,()->{Thread.sleep(20);return hit();},2500,Outcome.RESULT);
        run(x,Check::empty,2500,Outcome.EMPTY);
        run(x,()->{throw new java.io.IOException();},2500,Outcome.FAILED);
        CountDownLatch late=new CountDownLatch(1);
        run(x,()->{try{Thread.sleep(4000);}catch(InterruptedException timer){}
            late.countDown();return hit();},120,Outcome.TIMEOUT);
        long exitDeadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
        check(late.await(4,TimeUnit.SECONDS),"late result");
        // The result signal is inside the runner. Wait for the real finally cleanup
        // within the same budget before expecting a same-source verification attempt.
        while(SearchCoordinator.isSiteWedged(x.key) && System.nanoTime()<exitDeadline)
            java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        check(!SearchCoordinator.isSiteWedged(x.key),"timeout worker released the source");
        MobileSearchStats.Row row=read(x);
        check(row.total()==4 && row.hits==1 && row.empty==1 && row.failures==1 && row.timeouts==1,"2/4 + 1/4");
        check(row.responseMs>=10 && row.summary().contains("响应成功 2/4（50%）")
                && row.summary().contains("命中 1/4（25%）") && row.summary().contains(Math.round(row.responseMs/2.0)+" 毫秒"),row.summary());
        String saved=a.data.getAll().toString();
        check(!saved.contains("private-") && !saved.contains("同名"),"anonymous aggregates only");

        MobileSearchStats round=new MobileSearchStats(a);
        accept(round,x,Outcome.RESULT,true); // cached batch
        round.measure(x,Check::hit);accept(round,x,Outcome.BUSY,false);
        round.measure(x,Check::hit); // session rejected the batch
        run(x,()->{throw new SearchCoordinator.VerificationRequiredException();},2500,Outcome.VERIFICATION_REQUIRED);
        run(x,()->{throw new com.pilipala.catpaw.CatPawHost.DrpySourceException();},2500,Outcome.FAILED);
        run(x,()->{throw new CancellationException();},2500,Outcome.FAILED);
        run(x,()->"{\"code\":401,\"list\":[]}",2500,Outcome.EMPTY);
        run(x,()->"{\"msg\":\"请输入验证码\",\"list\":[]}",2500,Outcome.EMPTY);
        CountDownLatch started=new CountDownLatch(1),exit=new CountDownLatch(1);
        AtomicInteger callbacks=new AtomicInteger();
        try(SearchCoordinator c=new SearchCoordinator((s,q)->round.measure(s,()->{
            started.countDown();try{Thread.sleep(5000);}finally{exit.countDown();}return hit();
        }),(s,v,o)->{callbacks.incrementAndGet();accept(round,s,o,true);})){
            c.start(Collections.singletonList(x),"private-keyword");
            check(started.await(3,TimeUnit.SECONDS),"started");
        }
        check(exit.await(3,TimeUnit.SECONDS)&&callbacks.get()==0&&read(x).raw.equals(row.raw),"close, ignored outcomes");
        run(y,()->{throw new java.net.SocketTimeoutException();},2500,Outcome.FAILED);
        check(read(y).timeouts==1 && read(y).summary().contains("耗时 未知"),"socket timeout with no responses");
        Runnable old=prompt(x);
        a.net="private-network-2";
        check(read(x).total()==0,"new connection");
        run(x,Check::hit,2500,Outcome.RESULT);old.run();
        check(read(x).total()==1,"old sheet cannot clear second connection");
        a.net="private-network";check(read(x).raw.equals(row.raw),"old connection retained");
        old=prompt(x);user.owner="private-user-2";user.epoch++;
        check(read(x).total()==0,"different owner, same site key");
        run(x,Check::empty,2500,Outcome.EMPTY);old.run();
        check(read(x).empty==1,"old sheet cannot clear second account");
        user.owner="private-user";user.epoch++;old.run();
        check(read(x).raw.equals(row.raw),"login generation");
        Runnable stale=prompt(x);
        run(x,Check::hit,2500,Outcome.RESULT);stale.run();
        check(read(x).total()==5,"newer sample retained");
        Runnable clear=prompt(x);clear.run();
        check(read(x).total()==0 && read(y).timeouts==1,"reset one same-name site");
        run(x,Check::empty,2500,Outcome.EMPTY);
        Runnable first=prompt(x);prompt(x).run();io(()->null);
        run(x,Check::empty,2500,Outcome.EMPTY);first.run();
        check(read(x).empty==1,"old confirmation after identical replacement");
        MobileSearchStats delayed=new MobileSearchStats(a);
        delayed.measure(x,Check::hit);a.net="private-network-2";accept(delayed,x,Outcome.RESULT,true);
        check(read(x).total()==1,"late result cannot move networks");
        a.net="private-network";
        check(read(x).total()==1,"late result cannot write after switching connections");
        Runnable beforeRefresh=prompt(x);
        Cms.Config oldConfig=a.config;
        a.config=new Cms.Config();a.config.sites.addAll(oldConfig.sites);
        beforeRefresh.run();check(read(x).total()==1,"catalog replaced");
        run(y,()->"{\"code\":503,\"list\":[]}",2500,Outcome.EMPTY);
        run(y,()->"<html>Bad Gateway</html>",2500,Outcome.EMPTY);
        check(read(y).failures==2,"invalid responses do not inflate successes");
        MobileSearchStats exact=new MobileSearchStats(a);
        exact.measure(x,Check::hit);accept(exact,x,Outcome.RESULT,false);
        check(read(x).hits==0 && read(x).empty==2,"filtered items count as empty");
        a.privateMode=true;
        check(!new MobileSearchStats(a).current(),"private scope");
        a.privateMode=false;a.net=null;
        check(!new MobileSearchStats(a).current(),"unknown connection");
        a.net="private-network";integrated();cacheChecks();modeChecks();
        a.net="large-catalog";
        MobileSearchStats many=new MobileSearchStats(a);
        Cms.Site last=null;
        for(int i=0;i<4100;i++){
            last=site("bulk-"+i);many.measure(last,Check::empty);accept(many,last,Outcome.EMPTY,false);
        }
        check(read(last).empty==1 && a.data.getAll().size()<=4096,"bounded store retains latest source");
        MobileRootShell.activeTab=MobileRootShell.TAB_SEARCH;
        Cms.Site guarded=site("configured");
        String cloudOnly="{\"list\":[{\"vod_id\":\"disabled-drive\",\"vod_name\":\"星球\"}]}";
        MobileSearchPage.SearchSession hidden=dispatch(guarded,"星球",()->cloudOnly);
        check(!hidden.hasHits() && read(guarded).empty==1,"filter before site stats and batch");
        MobileSearchPage.SearchSession visible=dispatch(guarded,"星球",
                ()->cloudOnly.replace("disabled-drive","visible"));
        check(visible.hasHits(),"filtered response is not a cached success");
        NetdiskStore.current++;
        check(!visible.canRenderResults(false,a.config,a.engineEpoch),"stale tab rejected");
        check(!dispatch(guarded,"星球",()->cloudOnly).hasHits(),"credential removal invalidates warm cache");
        System.out.println("PASS CT75/84 mobile ("+checks+")\n"+row.summary());
    }
}
'''
build = project / 'build'
build.mkdir(exist_ok=True)
with tempfile.TemporaryDirectory(dir=build, prefix='ct75-') as d:
    work = Path(d)
    for name, code in fixtures.items():
        path = work / (name + '.java')
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text('package ' + name.rsplit('/', 1)[0].replace('/', '.') + ';\n' + code, 'utf8')
    (work / 'Check.java').write_text(probe.replace('PAGE_METHODS',page).replace('LAUNCH',launch), 'utf8')
    jar = ensure_json_jar()
    names = 'Cms ProxyAddress RequestScope SourceEngine HttpT4Engine LibraryWire SearchCoordinator SearchRanking EpisodeNameCleaner SearchVariants TvSearchContext MobileSettingsIndex MobileSearchStats MobileSearchStatsSheet'
    sources = [src / (name + '.java') for name in names.split()]
    subprocess.run([jdk / 'javac', '-encoding', 'UTF-8', '--release', '8', '-cp', jar, '-d', work,
                    shared / 'Json.java', shared / 'Warehouse.java', *sources, *work.rglob('*.java')], check=True)
    subprocess.run([jdk / 'java', '-Dfile.encoding=UTF-8', '-cp', str(work) + os.pathsep + str(jar),
                    'com.cloud.movie.Check'], check=True, timeout=30)
