'''CT-75. Real mobile coordinator, measurements and sheet callbacks with local fixtures only.'''
from pathlib import Path
import os
import subprocess
import tempfile
from java_dependencies import ensure_json_jar

project = Path(__file__).resolve().parents[1]
src = project / 'src/main/java/com/cloud/movie'
shared = project.parent / 'shared/java/com/pilipala/source'
jdk = Path(os.environ.get('MARCOMOVIE_JDK') or os.environ['JAVA_HOME']) / 'bin'

# Keep the production cache and session gates in the chain.
search = (src / 'MobileSearchPage.java').read_text('utf8')
assert search.index('return cached.videos;') < search.index('return fetch.search(site, query);')
assert search.count('stats.measure(site,') == 1 and 'session.cachedRunner(fetch)' in search
assert search.count('stats.accept(') == 1
assert search.index('if (deliverRouteBatch(') < search.index('stats.accept(site, outcome, !batch.hits.isEmpty())')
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

class MainActivity {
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
    static class Ui { void post(Runnable r){r.run();} }
}
class CloudTvSession {
    static CloudTvSession user=new CloudTvSession();
    static CloudTvSession get(MainActivity a){return user;}
    long epoch=1;
    String owner="private-user";
    long generation(){return epoch;}
    String ownerAt(long g){return g==epoch?owner:"";}
}
class MobileLineJournal { static String network(MainActivity a){return a.net;} }
class MobileRootShell {static int activeTab=3,TAB_SETTINGS=3,settingsSubPage=1;}
class UiCompat {static boolean isAttached(View view){return view.attached;}}
class MobileSearchPage {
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
    static void run(Cms.Site s,Callable<String> call,long ms,Outcome expected)throws Exception{
        MobileSearchStats stats=new MobileSearchStats(a);
        CountDownLatch done=new CountDownLatch(1);
        AtomicReference<Outcome> result=new AtomicReference<>();
        try(SearchCoordinator c=new SearchCoordinator((source,q)->stats.measure(source,call),(source,items,out)->{
            result.set(out);stats.accept(source,out,!items.isEmpty());stats.accept(source,out,true);
            done.countDown();
        },ms,6000)){
            c.start(Collections.singletonList(s),"private-keyword");
            check(done.await(5,TimeUnit.SECONDS) && result.get()==expected,"outcome "+expected);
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
    public static void main(String[] args)throws Exception{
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
        check(late.await(4,TimeUnit.SECONDS),"late result");
        MobileSearchStats.Row row=read(x);
        check(row.total()==4 && row.hits==1 && row.empty==1 && row.failures==1 && row.timeouts==1,"2/4 + 1/4");
        check(row.responseMs>=10 && row.summary().contains("响应成功 2/4（50%）")
                && row.summary().contains("命中 1/4（25%）") && row.summary().contains(Math.round(row.responseMs/2.0)+" 毫秒"),row.summary());
        String saved=a.data.getAll().toString();
        check(!saved.contains("private-") && !saved.contains("同名"),"anonymous aggregates only");

        MobileSearchStats round=new MobileSearchStats(a);
        round.accept(x,Outcome.RESULT,true); // cached batch
        round.measure(x,Check::hit);round.accept(x,Outcome.BUSY,false);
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
        }),(s,v,o)->{callbacks.incrementAndGet();round.accept(s,o,true);})){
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
        delayed.measure(x,Check::hit);a.net="private-network-2";delayed.accept(x,Outcome.RESULT,true);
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
        exact.measure(x,Check::hit);exact.accept(x,Outcome.RESULT,false);
        check(read(x).hits==0 && read(x).empty==2,"filtered items count as empty");
        a.privateMode=true;
        check(!new MobileSearchStats(a).current(),"private scope");
        a.privateMode=false;a.net=null;
        check(!new MobileSearchStats(a).current(),"unknown connection");
        a.net="large-catalog";
        MobileSearchStats many=new MobileSearchStats(a);
        Cms.Site last=null;
        for(int i=0;i<4100;i++){
            last=site("bulk-"+i);many.measure(last,Check::empty);many.accept(last,Outcome.EMPTY,false);
        }
        check(read(last).empty==1 && a.data.getAll().size()<=4096,"bounded store retains latest source");
        System.out.println("PASS CT75 mobile ("+checks+")\n"+row.summary());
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
    (work / 'Check.java').write_text(probe, 'utf8')
    jar = ensure_json_jar()
    names = 'Cms ProxyAddress RequestScope SourceEngine HttpT4Engine LibraryWire SearchCoordinator MobileSettingsIndex MobileSearchStats MobileSearchStatsSheet'
    sources = [src / (name + '.java') for name in names.split()]
    subprocess.run([jdk / 'javac', '-encoding', 'UTF-8', '--release', '8', '-cp', jar, '-d', work,
                    shared / 'Json.java', shared / 'Warehouse.java', *sources, *work.rglob('*.java')], check=True)
    subprocess.run([jdk / 'java', '-Dfile.encoding=UTF-8', '-cp', str(work) + os.pathsep + str(jar),
                    'com.cloud.movie.Check'], check=True, timeout=30)
