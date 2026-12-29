'''CT-75 / CT-84. Exercise TV page transactions, coordinator and remote callbacks on a local JVM.'''
from pathlib import Path
import os
import subprocess
import tempfile
from java_dependencies import ensure_json_jar

project = Path(__file__).resolve().parents[1]
src = project / 'src/main/java/com/cloud/movie/tv'
shared = project.parent / 'shared/java/com/pilipala/source'
jdk = Path(os.environ.get('MARCOMOVIE_JDK') or os.environ['JAVA_HOME']) / 'bin'
screen = (src / 'GlobalSearchScreen.java').read_text('utf8')
# Retain the actual search, retry and paging lambdas through acceptance. Leave out
# rendering and resource budgets after the result has been handed off for statistics.
def section(start, end, text=screen):
    offset = text.index(start)
    return text[offset:text.index(end, offset)]


client = (src / 'TvNativeCheckClient.java').read_text('utf8')
direct = section('static Cms.Listing fetchPage(MainActivity', 'private static final class Binding', client)
service = (src / 'TvNativeCheckService.java').read_text('utf8')
request = section('data.putString("term", term);', 'long budgetMs =', client)
worker = section('RequestScope scope = new RequestScope();', '} catch (Throwable err)', service)
methods = '\n'.join([
    section('static final class SourceResult {', 'public GlobalSearchScreen('),
    section('static List<Cms.Site> pendingSources(', 'private void buildTvAppleStyleLayout('),
    section('private void recount()', 'void modeButton('),
    section('List<Cms.Video> searchSource(', 'static boolean isAllTabBudgetExhausted('),
    'void start(List<Cms.Site> sites,long effectiveSearchTimeoutMs){',
    'String query=submitted; int serial=++searchSerial, initialPerSource=12; boolean tvDevice=true;',
    'TvSearchContext context=pageContext; Map<String,Long> latency=new ConcurrentHashMap<>();',
    'TvSearchBudget.BatchHandoff batches=new TvSearchBudget.BatchHandoff();',
    section('final TvSearchStats stats = new TvSearchStats(a);', 'boolean evicted ='),
    '}),effectiveSearchTimeoutMs,6000,TvSearchPages.MAX_RESULTS);',
    'coordinator=sessionOwner[0]; coordinator.start(sites,query); }',
    section('void retrySelected() {', 'boolean evicted ='),
    '}),2500,6000,TvSearchPages.MAX_RESULTS);',
    section('retryCoordinator = retryOwner[0];', 'private boolean allSourcesFailed()'),
    'void more(SourceResult source){ int serial=searchSerial,stepCap=12,globalCap=60;',
    'TvSearchContext context=pageContext;',
    section('final java.util.concurrent.atomic.AtomicReference<TvSearchPages> completed =', 'boolean evicted ='),
    '}}),2500,6000,TvSearchPages.MAX_RESULTS);',
    section('pageRequests.bind(owner[0]);', 'void retrySelected() {'),
])
for name in ['SettingsScreen', 'TvSettingsRegistry']:
    assert 'setting-search-stats' in (src / (name + '.java')).read_text('utf8')

mocks = {
    'android/os/SystemClock': 'public class SystemClock {public static long elapsedRealtime(){return System.nanoTime()/1000000;}}',
    'android/content/Context': 'public class Context {public static final int MODE_PRIVATE=0; public SharedPreferences getSharedPreferences(String p,int mode){return new SharedPreferences();}}',
    'android/content/DialogInterface': 'public interface DialogInterface {int BUTTON_NEGATIVE=-2;}',
    'android/content/SharedPreferences': '''
import java.util.*;
public class SharedPreferences {
    public interface OnSharedPreferenceChangeListener {
        void onSharedPreferenceChanged(SharedPreferences store, String key);
    }
    public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {}
    Map<String,String> rows=new HashMap<>();
    public Map<String,?> getAll(){return new HashMap<>(rows);}
    public String getString(String k,String d){return rows.getOrDefault(k,d);}
    public Set<String> getStringSet(String k,Set<String> d){return d;}
    public boolean getBoolean(String k,boolean d){return d;}
    public Editor edit(){return new Editor();}
    public class Editor {
        public Editor putString(String k,String v){rows.put(k,v);return this;}
        public Editor remove(String k){rows.remove(k);return this;}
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

test = r'''
package com.cloud.movie.tv;
import java.util.*;
import java.util.concurrent.*;
import java.io.IOException;
import java.util.concurrent.atomic.*;
import com.cloud.movie.tv.SearchCoordinator.Outcome;
import android.content.SharedPreferences;

// Run the production search matcher against an empty synthetic drive profile.
class NetdiskCookieSync {
    static final String KEY_CRED_PREFIX="drive_", VAULT_PREF_NAME="drive_fixture";
    static Map<String,String> readVaultMap(android.content.Context context){return Collections.emptyMap();}
    static boolean isValidCredentialForDrive(String key,String value){return false;}
}
class TvWebsiteDrives { boolean has(String key){return false;} }
class TvWebsiteDriveAccess { static TvWebsiteDrives profile(MainActivity a){return new TvWebsiteDrives();} }
class MainActivity {
    android.content.Context getApplicationContext(){return new android.content.Context();}
    boolean privateMode,foreground=true;
    int generation, engineEpoch=1;
    boolean isTvDevice(){return true;}
    boolean isSiteEnabledInMultiSource(String key){return true;}
    SourceEngine engine(Cms.Site s){throw new AssertionError("non-TV");}
    SharedPreferences prefs=new SharedPreferences();
    TvSourceCheck tvSourceCheck=new TvSourceCheck();
    String active="fixture-wifi";
    Cms.Config config=new Cms.Config();
    SharedPreferences store=new SharedPreferences();
    SharedPreferences getSharedPreferences(String path,int mode){
        if(!path.equals("tv.search.statistics.v1") || !Thread.currentThread().getName().equals("tv-search-stats"))
            throw new AssertionError("wrong thread or file");
        return store;
    }
    boolean isFinishing(){return false;}
    boolean isDestroyed(){return false;}
    boolean available(Cms.Site s){return true;}
    void toast(String text){}
    static class Ui {
        BlockingQueue<Runnable> callbacks=new LinkedBlockingQueue<>();
        void post(Runnable r){
            if(Thread.currentThread().getName().equals("tv-search-stats"))r.run();
            else callbacks.add(r);
        }
        Runnable next()throws Exception{
            Runnable r=callbacks.poll(5,TimeUnit.SECONDS);
            if(r==null)throw new AssertionError("no result");
            return r;
        }
    }
    Ui ui=new Ui();
}
class CloudTvTvStation {
    static CloudTvTvStation station=new CloudTvTvStation();
    static CloudTvTvStation of(MainActivity a){return station;}
    String id="fixture-owner";
    long gen;
    String accountScope()throws Exception{if(id==null)throw new java.io.IOException();return id;}
    long generation(){return gen;}
}
class AccountPanel {static boolean isLikelyConfigCenterSite(Cms.Site s){return false;}}
class SourceController {
    interface Fetch { String reply(int page)throws Exception; }
    static Fetch fetch;
    static AtomicInteger calls=new AtomicInteger();
    static Map<Cms.Site,Fetch> sources=new HashMap<>();
    static boolean failEngine;
    static boolean isDedicatedConfigSite(Cms.Site s){return false;}
    static SourceEngine engine(MainActivity a,Cms.Site s,TvSearchContext context)throws Exception{
        if(failEngine)throw new IOException("construction");
        return (SourceEngine)java.lang.reflect.Proxy.newProxyInstance(SourceEngine.class.getClassLoader(),
                new Class[]{SourceEngine.class},(o,m,args)->{
                    if(!m.getName().equals("search"))throw new AssertionError(m);
                    calls.incrementAndGet();
                    return sources.getOrDefault(s,fetch).reply((int)args[1]);
                });
    }
}
class Prefs { static final String EXPERIMENTAL_CSP="disabled"; }
class TvNativeCheckClient {
    static boolean worker;
    static class Bundle {
        Map<String,Object> values=new HashMap<>();
        void putString(String k,String v){values.put(k,v);}
        void putInt(String k,int v){values.put(k,v);}
        void putBoolean(String k,boolean v){values.put(k,v);}
        String getString(String k){return (String)values.get(k);}
        int getInt(String k){return (int)values.get(k);}
        boolean getBoolean(String k){return Boolean.TRUE.equals(values.get(k));}
    }
    static boolean useWorker(MainActivity a,Cms.Config c,Cms.Site s){return worker;}
    static TvNativeCheckClient acquireSharedPageClient(MainActivity a){return new TvNativeCheckClient();}
    String searchPage(Cms.Config c,Cms.Site s,String term,int page,TvSearchStats.Page observation,Callable<Boolean> valid)throws Exception{
        Bundle data=new Bundle();
        REQUEST_FIELDS
        java.io.ByteArrayOutputStream stream=new java.io.ByteArrayOutputStream();
        long remainingMs=2000,until=android.os.SystemClock.elapsedRealtime()+remainingMs;
        // In-memory pipe. The service closes the writer on construction or search failure.
        try{
            SourceEngine source=SourceController.engine(TvCheck.a,s,null);
            WORKER_CALL
        }catch(IOException | CancellationException failed){/* pipe closed */}
        return TvNativeSearchPage.read(new java.io.ByteArrayInputStream(stream.toByteArray()),observation);
    }
    DIRECT_METHOD
}
class GlobalSearchScreen {
    MainActivity a=TvCheck.a;
    Cms.Config resultConfig=a.config;
    boolean resultPrivateMode;
    TvSearchContext pageContext=new TvSearchContext(a.config,false,a.engineEpoch);
    SearchCoordinator coordinator,retryCoordinator;
    TvSearchPageSlot pageRequests=new TvSearchPageSlot();
    TvSearchBudget.BatchHandoff activeRetryHandoff,activeBatchHandoff;
    Map<String,SourceResult> results=new HashMap<>();
    int searchSerial,finished,matched,busy,failed,timedOut,sourceCount=1;
    List<Cms.Site> searchSites;
    void startSources(List<Cms.Site> sites,String q,int serial){start(sites,2500);}
    void updateStatus(int count){}
    String submitted="sample",activeFilter="",pageFailureSource,pageFailureReason;
    Control retrySource,emptyResult;
    class Control {void setEnabled(boolean b){} void setText(String t){}}
    boolean isLowRamTv(){return true;}
    boolean current(){return true;}
    void learnSearchTitlesDeferred(List<Cms.Video> items){}
    void renderResults(){}
    void resume(){resumePendingSources();}
    void count(){recount();}
    SCREEN_METHODS
}
class TvRouteHistory {
    static class Scope {
        final String net;
        Scope(MainActivity a){net=a.privateMode?null:a.active;}
        boolean current(MainActivity a){return net!=null && net.equals(a.active);}
        boolean verified(MainActivity a){return current(a);}
    }
}
class TvDialogFocusCoordinator {static Object peekTopShowingDialog(MainActivity a,Object skip){return null;}}
class AppDialog {
    static Builder shown;
    interface Pick {void pick(Object d,int i);}
    interface Cancel {void back(Object d);}
    static class Builder {
        String[] labels;
        String message;
        Pick select,next,prev,negative;
        Cancel back;
        int focused,selected;
        Builder(MainActivity a){}
        Builder setTitle(String t){return this;}
        Builder setMessage(String s){message=s;return this;}
        Builder wrapChoices(){return this;}
        Builder setSingleChoiceItems(String[] rows,int checked,Pick p){
            labels=rows;select=p;selected=checked;return this;
        }
        Builder setOnCancelListener(Cancel c){back=c;return this;}
        Builder setDefaultFocusButton(int button){focused=button;return this;}
        Builder setNeutralButton(String label,Pick p){prev=p;return this;}
        Builder setPositiveButton(String label,Pick p){next=p;return this;}
        Builder setNegativeButton(String label,Pick p){negative=p;return this;}
        void show(){shown=this;}
    }
}

class TvCheck {
    static MainActivity a=new MainActivity();
    static CloudTvTvStation station=CloudTvTvStation.of(a);
    static int checks;
    static void test(boolean ok,String name){checks++;if(!ok)throw new AssertionError(name);}
    static Cms.Site add(String id){
        Cms.Site s=new Cms.Site();s.key="fixture-source-"+id;s.name="同名";a.config.sites.add(s);return s;
    }
    static String page(int n,String id){
        org.json.JSONArray videos=new org.json.JSONArray();
        if(id!=null)videos.put(new org.json.JSONObject().put("vod_id",id).put("vod_name",id));
        return new org.json.JSONObject().put("list",videos).put("page",n).put("pagecount",4).toString();
    }
    static <T> T queue(Callable<T> c)throws Exception{
        FutureTask<T> f=new FutureTask<>(c);TvSearchStats.background(f);return f.get(4,TimeUnit.SECONDS);
    }
    static TvSearchStats.Source read(Cms.Site site)throws Exception{
        return queue(()->new TvSearchStats(a).review(Collections.singletonList(site)).get(0));
    }
    static void search(Cms.Site s,Callable<String> fetch,long ms,Outcome expected)throws Exception{
        TvSearchStats journal=new TvSearchStats(a);
        CountDownLatch done=new CountDownLatch(1);
        AtomicReference<Outcome> actual=new AtomicReference<>();
        try(SearchCoordinator c=new SearchCoordinator((site,q)->journal.begin(site).fetch(fetch).videos,
            (site,videos,outcome)->{
                actual.set(outcome);journal.accept(site,outcome,!videos.isEmpty());
                journal.accept(site,Outcome.RESULT,true);done.countDown();
            },ms,7000)){
            c.start(Collections.singletonList(s),"fixture-query");
            test(done.await(5,TimeUnit.SECONDS) && actual.get()==expected,
                    "coordinator "+expected+" actual="+actual.get());
        }
    }
    static AppDialog.Pick confirm()throws Exception{
        TvSearchStatsDialog.show(a,()->true);queue(()->null);
        AppDialog.shown.select.pick(null,0);
        AppDialog.shown.next.pick(null,0);
        test(AppDialog.shown.focused==-2,"cancel focused by default");
        return AppDialog.shown.next;
    }
    static void integrated()throws Exception{
        Cms.Site s=add("integration");
        GlobalSearchScreen screen=new GlobalSearchScreen();
        screen.activeFilter=s.key;
        SourceController.failEngine=true;
        screen.start(Collections.singletonList(s),2500);a.ui.next().run();screen.coordinator.close();
        test(SourceController.calls.get()==0 && screen.results.get(s.key).outcome==Outcome.FAILED
                && read(s).count()==0,"construction failed before request");
        SourceController.failEngine=false;
        SourceController.fetch=n->page(n,"sample");
        screen.retrySelected();a.ui.next().run();
        GlobalSearchScreen.SourceResult first=screen.results.get(s.key);
        test(first.videos.size()==1 && read(s).hits==1 && SourceController.calls.get()==1,"retry measured once");
        SourceController.fetch=n->n==2?page(n,"unrelated"):"{\"page\":3,\"code\":401,\"list\":[]}";
        screen.more(first);a.ui.next().run();
        TvSearchStats.Source after=read(s);
        System.out.println("CT84 TV: retry + filtered + challenge calls="+SourceController.calls+
                " samples="+after.count()+" successes="+after.success+" hits="+after.hits);
        test(SourceController.calls.get()==3 && after.success==2 && after.hits==1 && after.count()==2,
                "keep page 2 when page 3 requires verification");
        SourceController.fetch=n->"{\"code\":\"drpy_verification_required\",\"list\":[]}";
        screen.retrySelected();a.ui.next().run();
        long withChallenge=read(s).count();
        TvNativeCheckClient.worker=true;
        SourceController.failEngine=true;
        screen.retrySelected();a.ui.next().run();
        System.out.println("TV after drpy / before worker dispatch = "+withChallenge+"/"+read(s).count());
        test(withChallenge==2 && read(s).count()==2,"no sample on verification or undispatched worker");
        SourceController.failEngine=false;
        worker(screen,()->{throw new IOException("验证码");});
        worker(screen,()->{throw new CancellationException();});
        test(read(s).count()==2,"worker challenge/cancel excluded after dispatch");
        worker(screen,()->{throw new java.net.SocketTimeoutException();});
        worker(screen,()->{throw new IOException();});
        worker(screen,()->page(1,"sample"));
        test(read(s).count()==5,"drain accepted worker samples before changing connection");
        a.active=null;
        worker(screen,()->page(1,"sample"));
        a.active="fixture-wifi";
        TvNativeCheckClient.worker=false;
        test(read(s).hits==2 && read(s).failures==1 && read(s).timeouts==1 && read(s).count()==5
                && screen.results.get(s.key).videos.size()==1,"worker failure, timeout and success");
        GlobalSearchScreen.SourceResult base=screen.results.get(s.key);
        SourceController.fetch=n->n==2?new org.json.JSONObject(page(n,"other")).put("code",503).toString()
                :page(n,"sample 3");
        screen.more(base);a.ui.next().run();
        test(read(s).failures==2 && read(s).hits==3 && read(s).success==4 && read(s).count()==7,
                "intermediate error not a successful empty page");
        SourceController.fetch=n->page(1,"sample");
        screen.retrySelected();a.ui.next().run();
        SourceController.fetch=n->{SourceController.failEngine=true;return page(n,"unrelated");};
        screen.more(screen.results.get(s.key));a.ui.next().run();
        SourceController.failEngine=false;
        test(read(s).success==6 && read(s).failures==2 && read(s).count()==9,
                "page 3 setup failure cannot consume page 2");
        SourceController.fetch=n->{if(n==3)throw new SearchCoordinator.VerificationRequiredException();
            return page(n,"unrelated");};
        screen.more(screen.results.get(s.key));a.ui.next().run();
        test(read(s).success==7 && read(s).count()==10,"earlier page kept on verification exception");
        SourceController.fetch=n->{throw new IOException(new CancellationException());};
        screen.retrySelected();a.ui.next().run();
        test(read(s).count()==10,"nested cancellation");
        SourceController.fetch=n->page(1,"sample");
        screen.retrySelected();Runnable old=a.ui.next();screen.searchSerial++;old.run();
        test(read(s).count()==10,"stale retry");
        screen.retrySelected();Runnable switched=a.ui.next();a.active="changed";switched.run();
        test(read(s).count()==0,"new connection remains empty");
        a.active="fixture-wifi";
        screen.retrySelected();Runnable login=a.ui.next();station.gen++;login.run();
        test(read(s).count()==10,"old network and login generation not charged");
        screen.retrySelected();a.ui.next().run();
        screen.more(screen.results.get(s.key));Runnable stalePage=a.ui.next();
        screen.pageRequests.cancel();stalePage.run();
        test(read(s).count()==11,"displaced page slot");
        int calls=SourceController.calls.get();
        screen.coordinator=null;
        screen.searchSites=Collections.singletonList(s);
        screen.resume();
        test(screen.coordinator==null && screen.finished==1 && SourceController.calls.get()==calls
                && read(s).count()==11,"resumed source already cached");
        SourceController.fetch=n->{
            if(n==2){a.active="changed";return page(n,"unrelated");}
            a.active="fixture-wifi";return page(n,"sample 3");
        };
        screen.more(screen.results.get(s.key));a.ui.next().run();
        test(read(s).count()==11 && screen.results.get(s.key).videos.size()==2,
                "a later page on another connection cannot donate a hit to the first connection");
        SourceController.fetch=n->{throw new InterruptedException();};
        screen.retrySelected();a.ui.next().run();
        test(read(s).count()==11,"engine interruption before deadline is not a timeout");
        mixed();
    }
    static void worker(GlobalSearchScreen screen,Callable<String> call)throws Exception{
        SourceController.fetch=n->call.call();
        screen.retrySelected();a.ui.next().run();
    }
    static void mixed()throws Exception{
        GlobalSearchScreen screen=new GlobalSearchScreen();
        List<Cms.Site> sites=new ArrayList<>();
        CountDownLatch release=new CountDownLatch(1),finished=new CountDownLatch(2);
        for(int i=0;i<23;i++){
            Cms.Site s=add("batch-"+i);sites.add(s);
            SourceController.Fetch fetch=n->page(n,"sample");
            if(i==17 || i==18)fetch=n->page(n,null);
            if(i==19)fetch=n->{throw new IOException();};
            if(i==20)fetch=n->"{broken";
            if(i>20)fetch=n->{
                try{release.await(5,TimeUnit.SECONDS);}catch(InterruptedException e){release.await(5,TimeUnit.SECONDS);}
                finished.countDown();return page(n,"sample");
            };
            SourceController.sources.put(s,fetch);
        }
        int before=SourceController.calls.get();
        screen.start(sites,600);
        for(Cms.Site s:sites)a.ui.next().run();
        long hits=0,failures=0,timeouts=0;
        for(Cms.Site site:sites){
            TvSearchStats.Source result=read(site);
            test(result.count()==1,"one sample per dispatch");
            hits+=result.hits;failures+=result.failures;timeouts+=result.timeouts;
        }
        int calls=SourceController.calls.get()-before;
        screen.count();
        test(screen.finished==23 && screen.matched==17 && screen.failed==2 && screen.timedOut==2
                && calls==23 && hits==17 && failures==2 && timeouts==2,
                "23 dispatched, 17 hits, 2 empty, 2 failed, 2 timeout");
        System.out.println("CT84 TV mixed: requests="+calls+" hits="+hits+" failures="+failures+" timeouts="+timeouts);
        Cms.Site blocked=sites.get(22);
        screen.activeFilter=blocked.key;
        try{
            screen.retrySelected();a.ui.next().run();
            test(screen.results.get(blocked.key).outcome==Outcome.BUSY && SourceController.calls.get()==before+23,
                    "busy retry did not dispatch");
        }finally{release.countDown();}
        test(finished.await(5,TimeUnit.SECONDS) && read(blocked).count()==1 && read(blocked).timeouts==1,
                "late worker did not change stats");
        screen.coordinator.close();
    }
    public static void main(String[] args)throws Exception{
        Cms.Site x=add("x"),y=add("y");
        for(int i=0;i<10;i++)add("later-"+i);
        test(read(x).detail().contains("未采样"),"new source");
        search(x,()->{Thread.sleep(20);return page(1,"fixture-video");},2000,Outcome.RESULT);
        search(x,()->page(1,null),2000,Outcome.EMPTY);
        search(x,()->{throw new java.io.IOException();},2000,Outcome.FAILED);
        CountDownLatch interrupted=new CountDownLatch(1),release=new CountDownLatch(1);
        long until;
        try{
            search(x,()->{
                try{release.await();}catch(InterruptedException timeout){interrupted.countDown();}
                release.await();
                return page(1,"late");
            },150,Outcome.TIMEOUT);
            until=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
            test(interrupted.await(4,TimeUnit.SECONDS),"worker received timeout interrupt");
            search(x,()->{throw new SearchCoordinator.VerificationRequiredException();},2000,Outcome.BUSY);
        }finally{release.countDown();}
        // The fetch lambda returns before response parsing and Job.run's finally.
        while(SearchCoordinator.isSiteWedged(x.key) && System.nanoTime()<until)Thread.yield();
        test(!SearchCoordinator.isSiteWedged(x.key),"worker returned after timeout");
        search(x,()->{throw new SearchCoordinator.VerificationRequiredException();},2000,Outcome.VERIFICATION_REQUIRED);
        TvSearchStats.Source report=read(x);
        test(report.count()==4 && report.success==2 && report.hits==1 && report.failures==1 && report.timeouts==1,"four requests");
        test(report.detail().contains("响应成功 2/4（50%）") && report.detail().contains("命中 1/4（25%）")
                && report.millis>=10 && report.detail().contains(Math.round(report.millis/2.0)+" 毫秒"),report.detail());
        String values=a.store.getAll().toString();
        test(!values.contains("fixture-") && !values.contains("同名"),"no names, accounts, addresses or terms");
        search(x,()->{throw new java.io.IOException("需验证码");},2000,Outcome.FAILED);
        search(x,()->{throw new CancellationException();},2000,Outcome.FAILED);
        search(x,()->"{\"msg\":\"请输入验证码\",\"list\":[]}",2000,Outcome.EMPTY);
        search(x,()->"{\"code\":401,\"list\":[]}",2000,Outcome.EMPTY);
        TvSearchStats ignored=new TvSearchStats(a);
        ignored.accept(x,Outcome.EMPTY,false);
        ignored.begin(x).fetch(()->page(1,"never delivered"));ignored.accept(x,Outcome.BUSY,false);
        CountDownLatch entered=new CountDownLatch(1),cancelled=new CountDownLatch(1);
        AtomicInteger callbacks=new AtomicInteger();
        try(SearchCoordinator c=new SearchCoordinator((s,q)->ignored.begin(s).fetch(()->{
            entered.countDown();try{Thread.sleep(5000);}finally{cancelled.countDown();}return page(1,"cancelled");
        }).videos,(s,v,out)->{callbacks.incrementAndGet();ignored.accept(s,out,true);})){
            c.start(Collections.singletonList(x),"fixture-query");
            test(entered.await(3,TimeUnit.SECONDS),"runner started");
        }
        test(cancelled.await(3,TimeUnit.SECONDS) && callbacks.get()==0 && read(x).snapshot.equals(report.snapshot),"ignored/cancelled");

        TvSearchStats pages=new TvSearchStats(a);
        SearchVariants.VideoMatch matches=v->v.id.startsWith("wanted");
        TvSearchPages one=TvSearchPages.firstVideos("fixture-query",Collections.singletonList("fixture-query"),
            matches,(q,n)->pages.begin(y).fetch(()->page(n,"wanted-1")),12,0);
        pages.accept(y,Outcome.RESULT,!one.videos.isEmpty());
        TvSearchPages three=one.nextVideos(matches,(q,n)->pages.begin(y).fetch(()->page(n,n==2?"miss":"wanted-3")),12,20);
        pages.accept(y,Outcome.RESULT,three.videos.size()>one.videos.size());
        TvSearchPages four=three.nextVideos(matches,(q,n)->pages.begin(y).fetch(()->page(n,null)),12,20);
        pages.accept(y,Outcome.RESULT,four.videos.size()>three.videos.size());
        test(read(y).success==4 && read(y).hits==2,"actual pagination, only new videos count");
        search(y,()->{throw new java.io.IOException(new java.net.SocketTimeoutException());},2000,Outcome.FAILED);
        test(read(y).timeouts==1,"nested timeout");

        TvSearchStatsDialog.show(a,()->true);queue(()->null);
        test(AppDialog.shown.labels.length==10 && AppDialog.shown.labels[2].contains("未知"),"bounded first page");
        AppDialog.shown.next.pick(null,0);
        test(AppDialog.shown.labels.length==2,"last page");
        AppDialog.shown.select.pick(null,1);
        test(AppDialog.shown.next==null && AppDialog.shown.message.contains("未发起")
                && AppDialog.shown.message.contains("需验证"),"unsampled explanation without reset");
        AppDialog.shown.back.back(null);
        test(AppDialog.shown.selected==1,"back restores same source");
        AppDialog.shown.prev.pick(null,0);
        test(AppDialog.shown.labels.length==10,"previous page");

        AppDialog.Pick old=confirm();
        a.active="fixture-ethernet";
        test(read(x).count()==0,"new connection");
        search(x,()->page(1,null),2000,Outcome.EMPTY);old.pick(null,0);
        test(read(x).count()==1,"new connection safe");
        a.active="fixture-wifi";
        test(read(x).snapshot.equals(report.snapshot),"original connection safe");
        old=confirm();station.id="fixture-other";station.gen++;
        test(read(x).count()==0,"new owner");
        search(x,()->page(1,"new"),2000,Outcome.RESULT);old.pick(null,0);
        test(read(x).count()==1,"new owner's data retained");
        station.id="fixture-owner";station.gen++;old.pick(null,0);
        test(read(x).count()==4,"old generation rejected");
        old=confirm();search(x,()->page(1,null),2000,Outcome.EMPTY);old.pick(null,0);
        test(read(x).count()==5,"stale revision rejected");
        confirm().pick(null,0);
        test(read(x).count()==0 && read(y).count()==5,"single source reset");
        search(x,()->page(1,null),2000,Outcome.EMPTY);
        old=confirm();confirm().pick(null,0);queue(()->null);
        search(x,()->page(1,null),2000,Outcome.EMPTY);old.pick(null,0);
        test(read(x).count()==1,"identical replacement protected");
        TvSearchStats slow=new TvSearchStats(a);
        slow.begin(x).fetch(()->page(1,"late"));a.active="fixture-ethernet";slow.accept(x,Outcome.RESULT,true);
        test(read(x).count()==1,"late result not moved");
        a.active="fixture-wifi";test(read(x).count()==1,"late result skipped on original network");
        AppDialog.Pick refresh=confirm();
        Cms.Config original=a.config;
        a.config=new Cms.Config();a.config.sites.addAll(original.sites);
        refresh.pick(null,0);test(read(x).count()==1,"catalog replaced");
        search(y,()->"{\"code\":500,\"list\":[]}",2000,Outcome.EMPTY);
        search(y,()->"<html>Bad Gateway</html>",2000,Outcome.EMPTY);
        test(read(y).failures==2,"bad responses with no matching items");
        a.privateMode=true;test(!new TvSearchStats(a).current(),"private mode");
        a.privateMode=false;station.id=null;test(!new TvSearchStats(a).current(),"signed out");
        station.id="fixture-owner";integrated();
        station.id="bulk-owner";
        TvSearchStats many=new TvSearchStats(a);
        Cms.Site last=null;
        for(int i=0;i<4100;i++){
            last=add("bulk-"+i);many.begin(last).fetch(()->page(1,null));many.accept(last,Outcome.EMPTY,false);
        }
        test(read(last).success==1 && a.store.getAll().size()<=4096,"bounded TV storage");
        System.out.println("PASS CT75/84 TV ("+checks+")\n"+report.detail());
    }
}
'''
build = project / 'build'
build.mkdir(exist_ok=True)
with tempfile.TemporaryDirectory(dir=build, prefix='ct75-') as tmp:
    work = Path(tmp)
    for name, code in mocks.items():
        path = work / (name + '.java')
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text('package ' + name.rsplit('/', 1)[0].replace('/', '.') + ';\n' + code, 'utf8')
    harness = (test.replace('DIRECT_METHOD', direct).replace('SCREEN_METHODS', methods)
               .replace('REQUEST_FIELDS', request).replace('WORKER_CALL', worker))
    (work / 'TvCheck.java').write_text(harness, 'utf8')
    jar = ensure_json_jar()
    classes = ('Cms RequestScope SourceEngine HttpT4Engine LibraryWire SearchCoordinator SearchVariants '
               'TvDriveSearch TvSearchContext TvSearchPages TvSearchMatcher TvTitleNormalizer TvNativeSearchPage TvSearchBudget TvSearchPageSlot TvSourceCheck TvSearchStats TvSearchStatsDialog')
    sources = [src / (name + '.java') for name in classes.split()]
    subprocess.run([jdk / 'javac', '-encoding', 'UTF-8', '--release', '8', '-cp', jar, '-d', work,
                    shared / 'Json.java', shared / 'Warehouse.java', *sources, *work.rglob('*.java')], check=True)
    subprocess.run([jdk / 'java', '-Dfile.encoding=UTF-8', '-cp', str(work) + os.pathsep + str(jar),
                    'com.cloud.movie.tv.TvCheck'], check=True, timeout=30)
