'''CT-75. Exercise TV page transactions, coordinator and remote callbacks on a local JVM.'''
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
assert screen.count('stats.accept(site,') == 3
assert screen.index('if (!pageRequests.finish(owner[0])) return;') < screen.index('stats.accept(site, outcome, next')
assert 'next.videos.size() > source.pages.videos.size()' in screen
for name in ['SettingsScreen', 'TvSettingsRegistry']:
    assert 'setting-search-stats' in (src / (name + '.java')).read_text('utf8')

mocks = {
    'android/content/Context': 'public class Context {public static final int MODE_PRIVATE=0;}',
    'android/content/DialogInterface': 'public interface DialogInterface {int BUTTON_NEGATIVE=-2;}',
    'android/content/SharedPreferences': '''
import java.util.*;
public class SharedPreferences {
    Map<String,String> rows=new HashMap<>();
    public Map<String,?> getAll(){return new HashMap<>(rows);}
    public String getString(String k,String d){return rows.getOrDefault(k,d);}
    public Set<String> getStringSet(String k,Set<String> d){return d;}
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
import java.util.concurrent.atomic.*;
import com.cloud.movie.tv.SearchCoordinator.Outcome;
import android.content.SharedPreferences;

class MainActivity {
    boolean privateMode,foreground=true;
    int generation;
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
    static class Ui {void post(Runnable r){r.run();}}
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
class SourceController {static boolean isDedicatedConfigSite(Cms.Site s){return false;}}
class TvRouteHistory {static String network(MainActivity a){return a.active;}}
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
        try(SearchCoordinator c=new SearchCoordinator((site,q)->journal.fetch(site,fetch).videos,
            (site,videos,outcome)->{
                actual.set(outcome);journal.accept(site,outcome,!videos.isEmpty());
                journal.accept(site,Outcome.RESULT,true);done.countDown();
            },ms,7000)){
            c.start(Collections.singletonList(s),"fixture-query");
            test(done.await(5,TimeUnit.SECONDS) && actual.get()==expected,"coordinator "+expected);
        }
    }
    static AppDialog.Pick confirm()throws Exception{
        TvSearchStatsDialog.show(a,()->true);queue(()->null);
        AppDialog.shown.select.pick(null,0);
        AppDialog.shown.next.pick(null,0);
        test(AppDialog.shown.focused==-2,"cancel focused by default");
        return AppDialog.shown.next;
    }
    public static void main(String[] args)throws Exception{
        Cms.Site x=add("x"),y=add("y");
        for(int i=0;i<10;i++)add("later-"+i);
        test(read(x).detail().contains("未采样"),"new source");
        search(x,()->{Thread.sleep(20);return page(1,"fixture-video");},2000,Outcome.RESULT);
        search(x,()->page(1,null),2000,Outcome.EMPTY);
        search(x,()->{throw new java.io.IOException();},2000,Outcome.FAILED);
        CountDownLatch finished=new CountDownLatch(1);
        search(x,()->{try{Thread.sleep(4500);}catch(InterruptedException timeout){}
            finished.countDown();return page(1,"late");},150,Outcome.TIMEOUT);
        test(finished.await(4,TimeUnit.SECONDS),"worker returned after timeout");
        TvSearchStats.Source report=read(x);
        test(report.count()==4 && report.success==2 && report.hits==1 && report.failures==1 && report.timeouts==1,"four requests");
        test(report.detail().contains("响应成功 2/4（50%）") && report.detail().contains("命中 1/4（25%）")
                && report.millis>=10 && report.detail().contains(Math.round(report.millis/2.0)+" 毫秒"),report.detail());
        String values=a.store.getAll().toString();
        test(!values.contains("fixture-") && !values.contains("同名"),"no names, accounts, addresses or terms");
        search(x,()->{throw new SearchCoordinator.VerificationRequiredException();},2000,Outcome.VERIFICATION_REQUIRED);
        search(x,()->{throw new java.io.IOException("需验证码");},2000,Outcome.FAILED);
        search(x,()->{throw new CancellationException();},2000,Outcome.FAILED);
        search(x,()->"{\"msg\":\"请输入验证码\",\"list\":[]}",2000,Outcome.EMPTY);
        search(x,()->"{\"code\":401,\"list\":[]}",2000,Outcome.EMPTY);
        TvSearchStats ignored=new TvSearchStats(a);
        ignored.accept(x,Outcome.EMPTY,false);
        ignored.fetch(x,()->page(1,"never delivered"));ignored.accept(x,Outcome.BUSY,false);
        CountDownLatch entered=new CountDownLatch(1),cancelled=new CountDownLatch(1);
        AtomicInteger callbacks=new AtomicInteger();
        try(SearchCoordinator c=new SearchCoordinator((s,q)->ignored.fetch(s,()->{
            entered.countDown();try{Thread.sleep(5000);}finally{cancelled.countDown();}return page(1,"cancelled");
        }).videos,(s,v,out)->{callbacks.incrementAndGet();ignored.accept(s,out,true);})){
            c.start(Collections.singletonList(x),"fixture-query");
            test(entered.await(3,TimeUnit.SECONDS),"runner started");
        }
        test(cancelled.await(3,TimeUnit.SECONDS) && callbacks.get()==0 && read(x).snapshot.equals(report.snapshot),"ignored/cancelled");

        TvSearchStats pages=new TvSearchStats(a);
        SearchVariants.VideoMatch matches=v->v.id.startsWith("wanted");
        TvSearchPages one=TvSearchPages.firstVideos("fixture-query",Collections.singletonList("fixture-query"),
            matches,(q,n)->pages.fetch(y,()->page(n,"wanted-1")),12,0);
        pages.accept(y,Outcome.RESULT,!one.videos.isEmpty());
        TvSearchPages three=one.nextVideos(matches,(q,n)->pages.fetch(y,()->page(n,n==2?"miss":"wanted-3")),12,20);
        pages.accept(y,Outcome.RESULT,three.videos.size()>one.videos.size());
        TvSearchPages four=three.nextVideos(matches,(q,n)->pages.fetch(y,()->page(n,null)),12,20);
        pages.accept(y,Outcome.RESULT,four.videos.size()>three.videos.size());
        test(read(y).success==4 && read(y).hits==2,"actual pagination, only new videos count");
        search(y,()->{throw new java.io.IOException(new java.net.SocketTimeoutException());},2000,Outcome.FAILED);
        test(read(y).timeouts==1,"nested timeout");

        TvSearchStatsDialog.show(a,()->true);queue(()->null);
        test(AppDialog.shown.labels.length==10 && AppDialog.shown.labels[2].contains("未知"),"bounded first page");
        AppDialog.shown.next.pick(null,0);
        test(AppDialog.shown.labels.length==2,"last page");
        AppDialog.shown.select.pick(null,1);
        test(AppDialog.shown.next==null,"no reset on unsampled source");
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
        slow.fetch(x,()->page(1,"late"));a.active="fixture-ethernet";slow.accept(x,Outcome.RESULT,true);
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
        station.id="bulk-owner";
        TvSearchStats many=new TvSearchStats(a);
        Cms.Site last=null;
        for(int i=0;i<4100;i++){
            last=add("bulk-"+i);many.fetch(last,()->page(1,null));many.accept(last,Outcome.EMPTY,false);
        }
        test(read(last).success==1 && a.store.getAll().size()<=4096,"bounded TV storage");
        System.out.println("PASS CT75 TV ("+checks+")\n"+report.detail());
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
    (work / 'TvCheck.java').write_text(test, 'utf8')
    jar = ensure_json_jar()
    classes = ('Cms RequestScope SourceEngine HttpT4Engine LibraryWire SearchCoordinator SearchVariants '
               'TvSearchContext TvSearchPages TvSourceCheck TvSearchStats TvSearchStatsDialog')
    sources = [src / (name + '.java') for name in classes.split()]
    subprocess.run([jdk / 'javac', '-encoding', 'UTF-8', '--release', '8', '-cp', jar, '-d', work,
                    shared / 'Json.java', shared / 'Warehouse.java', *sources, *work.rglob('*.java')], check=True)
    subprocess.run([jdk / 'java', '-Dfile.encoding=UTF-8', '-cp', str(work) + os.pathsep + str(jar),
                    'com.cloud.movie.tv.TvCheck'], check=True, timeout=30)
