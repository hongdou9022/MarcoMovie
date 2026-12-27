"""CT-90. Real TV journal, selectors and search counts with delayed Android calls."""
import argparse
import os
from pathlib import Path
import subprocess
import sys
import tempfile

from java_dependencies import ensure_json_jar

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'scripts'))
from test_playback_route_stats import ANDROID, FIXTURES

TV = Path('android-tv/src/main/java/com/cloud/movie/tv')
SHARED = ROOT / 'shared/java/com/pilipala/source'
BASE = 'd502f39c0717771936c2ff3090b2fd20c4109f78'
CALLBACK_BASE = 'e749230debd799060de0d7c3e387a86da126da49'

# Count calls by thread, independently of elapsed time. A blocked system service
# or cold preferences load must not delay the UI or the player.
mocks = dict(ANDROID)
mocks['content/Context'] = '''public class Context {
    public static final String CONNECTIVITY_SERVICE="connectivity";
    public static final int MODE_PRIVATE=0;
    public android.net.ConnectivityManager network=new android.net.ConnectivityManager();
    public SharedPreferences stats=new SharedPreferences(), search=new SharedPreferences();
    public BroadcastReceiver receiver;
    public Context getApplicationContext(){return this;}
    public Object getSystemService(String name){Probe.call("service");return network;}
    public ContentResolver getContentResolver(){Probe.call("resolver");return new ContentResolver();}
    public SharedPreferences getSharedPreferences(String name,int mode){
        Probe.call("prefs");
        return name.equals("tv.al14.route.stats")?stats:search;
    }
    public Intent registerReceiver(BroadcastReceiver r,IntentFilter f){Probe.call("receiver");network.registrations++;receiver=r;return null;}
}'''
mocks['content/BroadcastReceiver'] = '''public abstract class BroadcastReceiver {
    public abstract void onReceive(Context c, Intent i);
    public boolean isInitialStickyBroadcast(){return false;}
}'''
mocks['content/Intent'] = 'public class Intent {}'
mocks['content/IntentFilter'] = 'public class IntentFilter {public IntentFilter(String action){}}'
mocks['net/NetworkCapabilities'] = '''public class NetworkCapabilities {
    public static final int NET_CAPABILITY_NOT_METERED=11;
    public boolean hasCapability(int n){return false;}
}'''
mocks['net/ConnectivityManager'] = '''public class ConnectivityManager {
    public static final String CONNECTIVITY_ACTION="network";
    public static class NetworkCallback {
        public void onAvailable(Network n){}
        public void onLost(Network n){}
        public void onCapabilitiesChanged(Network n,NetworkCapabilities c){}
    }
    public NetworkCallback callback;
    public int registrations;
    public volatile boolean metered, offline, fail, rejectCallback;
    public volatile String connection="wifi-one";
    public volatile java.util.concurrent.CountDownLatch reads;
    public void registerDefaultNetworkCallback(NetworkCallback cb){
        android.content.Probe.call("register");
        if(rejectCallback)throw new SecurityException();
        registrations++;callback=cb;
    }
    public Network getActiveNetwork(){
        android.content.Probe.call("active");
        return offline?null:new Network(connection);
    }
    public boolean isActiveNetworkMetered(){android.content.Probe.call("metered");return metered;}
    public NetworkInfo getActiveNetworkInfo(){
        android.content.Probe.call("info");
        java.util.concurrent.CountDownLatch latch=reads;
        if(latch!=null)latch.countDown();
        if(fail)throw new SecurityException();
        return offline?null:new NetworkInfo();
    }
}'''
mocks['provider/Settings'] = ANDROID['provider/Settings'].replace(
    'return bootCount;', 'android.content.Probe.call("boot");return bootCount;')
mocks['content/SharedPreferences'] = ANDROID['content/SharedPreferences'].replace(
    'return rows.getOrDefault', 'if(this!=Probe.defaults)Probe.call("read");return rows.getOrDefault').replace(
    'return new java.util.HashMap<>(rows);', 'Probe.call("scan");return new java.util.HashMap<>(rows);')
mocks['content/Probe'] = r'''
import java.util.concurrent.*;
public class Probe {
    public static Thread ui;
    public static SharedPreferences defaults;
    public static final java.util.Map<String,Integer> calls=new java.util.TreeMap<>();
    public static volatile String block;
    public static volatile CountDownLatch entered,release;
    public static void hold(String name){
        entered=new CountDownLatch(1);release=new CountDownLatch(1);block=name;
    }
    public static void call(String name){
        if(Thread.currentThread()==ui){
            synchronized(calls){calls.merge(name,1,Integer::sum);}
            if(name.equals("info")||name.equals("boot")) {
                try{Thread.sleep(100);}catch(InterruptedException e){throw new AssertionError(e);}
            }
        }
        if(name.equals(block)){
            entered.countDown();
            try{if(!release.await(5,TimeUnit.SECONDS))throw new AssertionError("UI waited for "+name);}
            catch(InterruptedException e){throw new AssertionError(e);}
        }
    }
}'''

fixture = FIXTURES.replace('class MainActivity {', 'class MainActivity extends android.content.Context {')
fixture = fixture[:fixture.index('prefs = new SharedPreferences(),')] + 'prefs = new SharedPreferences();\n' + fixture[fixture.index('    boolean available'):]
fixture = fixture.replace('class Cms {', '''class Cms {
    static class Listing {}
    static Listing listing(String body){return new Listing();}
    static Listing jsonListing(JSONObject json){return new Listing();}''').replace(
    'class RequestScope {', 'class RequestScope {boolean cancelled;static RequestScope current(){return null;}')
fixture = fixture.replace('long getRouteSessionId(){', '''void playerThread(){
        if(Thread.currentThread()!=android.content.Probe.ui)throw new AssertionError("off-thread player");
    }
    long getRouteSessionId(){playerThread();''')
for sig in ['boolean isPlaying', 'int getCurrentPosition', 'long getFirstFrameMs', 'double getSpeed',
            'int getVideoWidth', 'int getVideoHeight', 'JSONObject playbackTelemetry']:
    fixture = fixture.replace(sig+'(){', sig+'(){playerThread();')
fixture = fixture.replace('void post(Runnable action){action.run();}', """
        java.util.Queue<Runnable> calls=new ConcurrentLinkedQueue<>();
        void post(Runnable action){calls.add(action);}
        void drain(){Runnable r;while((r=calls.poll())!=null)r.run();}""")
fixture = fixture.replace('class AppDialog {', """class AppDialog {
    static java.util.function.BiConsumer<Object,Integer> select,positive,neutral;""")
for name, field in [('setItems','select'), ('setPositiveButton','positive'), ('setNeutralButton','neutral')]:
    start = fixture.index('return this;', fixture.index('Builder '+name))
    fixture = fixture[:start] + field+'=fn;' + fixture[start:]
fixture += '''
class CloudTvTvStation {
    static CloudTvTvStation station=new CloudTvTvStation();
    static CloudTvTvStation of(android.content.Context c){return station;}
    volatile long epoch;
    long generation(){return epoch;}
    String name(){return signedIn?"fixture":"";}
    volatile boolean signedIn=true;
    String accountScope(){return name();}
}
class TvSourceCheck {
    enum State {AUTH,TIMEOUT,FAILED}
    static State error(Throwable t){return State.FAILED;}
    static void checkText(String s)throws java.io.IOException{}
    static void checkStatus(JSONObject s)throws java.io.IOException{}
}
class SearchCoordinator {enum Outcome {BUSY,TIMEOUT,VERIFICATION_REQUIRED,FAILED,RESULT}}
'''

baseline = '''
class TvRouteIoChecks {
    public static void main(String[] args)throws Exception{
        android.content.Probe.ui=Thread.currentThread();
        MainActivity a=new MainActivity();
        Cms.Site s=new Cms.Site("ct@fixture@ct_test");
        android.content.Probe.defaults=a.prefs;
        a.config=new Cms.Config();a.config.sites.add(s);
        Cms.Video v=new Cms.Video();
        Cms.Line line=new Cms.Line("HD");
        v.lines.add(new Cms.Line("SD"));v.lines.add(line);
        MoviePlayer p=new MoviePlayer(300,1080);
        long time=System.nanoTime();
        TvRouteHistory.sample(a,p,s.key,v.id,line,"one",1);
        long elapsed=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-time);
        TvRouteHistory.background(()->{}).get();
        System.out.println("baseline first success "+elapsed+"ms "+android.content.Probe.calls);
        if(elapsed<290 || android.content.Probe.calls.get("info")!=2
                || android.content.Probe.calls.get("boot")!=1)throw new AssertionError();
        android.content.Probe.calls.clear();
        SourcePreferences.lineIndex(a,s,v);
        new TvRouteHistory.Sites(a).priority(s);
        TvRouteScores.show(a);
        TvSearchStats stats=new TvSearchStats(a);
        stats.current();
        TvRouteHistory.background(()->{}).get();
        System.out.println("baseline selectors, dialogs and search "+android.content.Probe.calls);
        if(!android.content.Probe.calls.containsKey("read"))throw new AssertionError();
        String wifi=TvRouteHistory.network(a);
        android.content.Probe.hold("prefs");
        TvRouteHistory.sample(a,p,s.key,v.id,line,"one",2);
        if(!android.content.Probe.entered.await(3,TimeUnit.SECONDS))throw new AssertionError();
        a.network.connection="wifi-two";
        android.content.Probe.release.countDown();
        TvRouteHistory.background(()->{}).get();
        int previous=TvRouteHistory.review(a,s,wifi).length();
        int next=TvRouteHistory.review(a,s,TvRouteHistory.network(a)).length();
        System.out.println("baseline queued stall after switch, old/new rows="+previous+"/"+next);
        if(previous!=2 || next!=0)throw new AssertionError();
    }
}'''


def run(before, callback_before):
    jar = ensure_json_jar()
    with tempfile.TemporaryDirectory(dir=ROOT) as tmp:
        folder = Path(tmp)
        for key, code in mocks.items():
            path = folder / 'android' / (key + '.java')
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text('package android.' + path.parent.name + ';\n' + code, encoding='utf8')
        body = 'package com.cloud.movie.tv;\n' + fixture + (baseline if before else '')
        (folder / 'Fixtures.java').write_text(body, encoding='utf8')
        files = [SHARED / 'PlaybackRouteStats.java']
        source_names = ['TvRouteHistory', 'TvRouteScores', 'SourcePreferences', 'PlaybackLineSelection', 'TvSearchStats']
        if not before:
            source_names.append('TvRouteNetwork')
            files.append(Path(__file__).with_name('TvRouteIoChecks.java'))
        for name in source_names:
            src = TV / (name + '.java')
            if before or callback_before:
                ref = BASE if before else CALLBACK_BASE
                raw = subprocess.check_output(['git', 'show', f'{ref}:{src.as_posix()}'], cwd=ROOT)
                (folder / src.name).write_bytes(raw)
            else:
                files.append(ROOT / src)
        subprocess.run(['javac', '-encoding', 'UTF-8', '--release', '8', '-d', tmp, '-cp', str(jar),
                        *files, *folder.rglob('*.java')], check=True, cwd=ROOT)
        for sdk in (['24'] if before or callback_before else ['23', '24', '35', '26']):
            subprocess.run(['java', '-cp', tmp + os.pathsep + str(jar), 'com.cloud.movie.tv.TvRouteIoChecks',
                            sdk, 'before' if callback_before else 'after'], check=True, cwd=ROOT, timeout=30)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group()
    group.add_argument('--baseline', action='store_true', help='reproduce synchronous reads at CT-90 base')
    group.add_argument('--callback-baseline', action='store_true', help='reproduce early notification at e749230d')
    args = parser.parse_args()
    run(args.baseline, args.callback_baseline)
