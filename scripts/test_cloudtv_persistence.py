"""Host checks for the two Android durability gates and the mobile storage queues.

Use the production gate in both processes. Exercise the actual mobile queue and
marker methods against a deliberately stalled preferences editor. No emulator,
account or real preferences file is used.
"""
from collections import Counter
import os
from pathlib import Path
import re
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
JDK = os.getenv('MARCOMOVIE_JDK') or os.environ['JAVA_HOME']
BIN = Path(JDK) / 'bin'


def section(source, first, last):
    start = source.index(first)
    return source[start:source.index(last, start)]


def audit(java, mobile):
    # Direct Editor.commit forwarding, legacy marker worker, crash evidence and
    # credential recovery are audited separately from the new worker boundary.
    allowed = {
        'SecureStorage': 14, 'MainActivity': 3, 'MarkerLegacyCommit': 1,
        'HomeScreen': 1, 'SourcePicker': 1, 'WorkerPreferences': 1,
        'MobileHomePage' if mobile else 'MobileShell': 1,
        'MobileScopedLibrary' if mobile else 'TvScopedLibrary': 2,
    }
    writes = Counter()
    for path in java.rglob('*.java'):
        code = path.read_text('utf8')
        # Consume Java char literals too. A lone double quote inside a char
        # literal otherwise hides real writes up to the next string delimiter.
        code = re.sub(r'(?s)/\*.*?\*/|//[^\n]*|"(?:\\.|[^"\\\n])*"|\'(?:\\.|[^\'\\\n])*\'', '', code)
        count = len(re.findall(r'\.\s*commit\s*\(\s*\)', code))
        if count > allowed.get(path.stem, 0):
            raise AssertionError(f'unreviewed direct commit: {path.name} ({count})')
        guarded = len(re.findall(r'\bWorkerPreferences\.persist\s*\(', code))
        if guarded:
            writes[path.stem] = guarded
    print(java.name, 'guarded calls:', sum(writes.values()), sorted(writes.items()))


LOOPER = """
package android.os;
public final class Looper {
    private static final Looper MAIN = new Looper();
    private final Thread thread = Thread.currentThread();
    public Thread getThread() { return thread; }
    public static Looper getMainLooper() { return MAIN; }
}
"""

PREFS = """
package android.content;
import java.util.*;
import java.util.concurrent.*;
public final class SharedPreferences {
    public volatile CountDownLatch entered, resume;
    public volatile boolean fail;
    public volatile int attempts;
    public final Map<String,String> values = new ConcurrentHashMap<>();
    public String getString(String key, String other) { return values.getOrDefault(key, other); }
    public boolean contains(String key) { return values.containsKey(key); }
    public Editor edit() { return new Editor(); }
    public final class Editor {
        final Map<String,String> delta = new HashMap<>();
        public Editor putString(String k,String v) { delta.put(k,v); return this; }
        public Editor putBoolean(String k,boolean v) { return putString(k,String.valueOf(v)); }
        public Editor remove(String k) { return putString(k,null); }
        public void apply() {commit();}
        public boolean commit() {
            attempts++;
            if (entered != null) {
                entered.countDown();
                try {
                    if (!resume.await(5, TimeUnit.SECONDS)) throw new AssertionError("blocked editor");
                } catch (InterruptedException e) { throw new AssertionError(e); }
            }
            for (Map.Entry<String,String> e : delta.entrySet()) {
                if (e.getValue() == null) values.remove(e.getKey());
                else values.put(e.getKey(),e.getValue());
            }
            // Simulate Android updating the process's map even on a failed disk write.
            boolean result = !fail;
            fail = false;
            return result;
        }
    }
}
"""

TEST = r"""
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import android.content.SharedPreferences;
final class Checks {
    static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }
    static void waitFor(CountDownLatch latch) {
        try { check(latch.await(4, TimeUnit.SECONDS),"timeout"); }
        catch (InterruptedException ex) { throw new AssertionError(ex); }
    }
    public static void main(String[] args) throws Exception {
        android.os.Looper.getMainLooper();
        SharedPreferences prefs = new SharedPreferences();
        try {
            WorkerPreferences.persist(prefs.edit().putString("k","unsafe"));
            throw new AssertionError("UI persist was not rejected");
        } catch (IllegalStateException expected) {
            check(prefs.attempts == 0, "main reached disk before rejection");
        }
        ExecutorService disk = Executors.newSingleThreadExecutor();
        try {
            prefs.fail = true;
            check(!disk.submit(() -> WorkerPreferences.persist(prefs.edit())).get(), "false ignored");
            check(disk.submit(() -> WorkerPreferences.persist(prefs.edit())).get(), "retry failed");
            System.out.println("PASS " + Checks.class.getPackage().getName() + " gate, failure and retry");
            MOBILE_TEST
        } finally { disk.shutdownNow(); }
    }
    MOBILE_CODE
}
"""

MOBILE = """
    static class JSONObject {}
    static final class MobileEmbyLibrary { static final String PREFIX="fixture_"; }
    static final BlockingQueue<Runnable> ui = new LinkedBlockingQueue<>();
    static class Activity {
        boolean closed;
        boolean isFinishing(){return closed;}
        boolean isDestroyed(){return closed;}
        void runOnUiThread(Runnable r){ui.add(r);}
    }
    static class MainActivity extends Activity {
        final SharedPreferences prefs = new SharedPreferences();
        boolean privateMode;
        int errors;
        void toast(String text){errors++;}
        SharedPreferences getSharedPreferences(String name,int mode){return prefs;}
        static void registerActiveSourceLoadThread(Thread t,long n,String s){}
        static void unregisterActiveSourceLoadThread(Thread t,long n){}
    }
    static class WatchHistory {
        static final String CORRUPTED_PREF = "bad";
        static final ExecutorService STORAGE_EXECUTOR=Executors.newSingleThreadExecutor();
        static String removeAll(String s,Set<String> keys){return "[]";}
        static class Entry {}
        static List<Entry> read(String s){return Arrays.asList(new Entry());}
        static boolean isCorrupted(){return false;}
        static void bumpRevision(){}
        static void setCorrupted(boolean b){}
    }
    static class Prefs {
        static final String WATCH_HISTORY="history", LOADING_SITE="loading", CONFIRMED_CRASH_SITE="confirmed",
                PREFERRED_SITE="preferred",SELECTED_SITE="selected",RECOVERED_SKIP_SITE="skip";
    }
    static class AppLog { static void w(String tag,String text,Throwable e){} }
    static class Handler { void post(Runnable r){ui.add(r);} }
    static Handler mainHandler(){return new Handler();}
    static void recordLanHistory(SharedPreferences prefs,SharedPreferences.Editor edit,
            List<WatchHistory.Entry> entries,Set<String> keys,long time){
        check(Thread.currentThread()!=android.os.Looper.getMainLooper().getThread(),"LAN history on main");
        edit.putString("marker",Long.toString(time));
    }
    static int pushes;
    static void scheduleAutoPush(MainActivity a,boolean direct){ pushes++; }
    static void deliver() throws Exception {
        Runnable task=ui.poll(4,TimeUnit.SECONDS);
        check(task!=null,"missing UI completion");
        task.run();
    }

    static void mobile(ExecutorService disk) throws Exception {
        try {
            startup(disk);
            for (boolean newer:new boolean[]{false,true}) {
                LoadingSiteGuard guard=new LoadingSiteGuard();
                CountDownLatch started=new CountDownLatch(1), resume=new CountDownLatch(1);
                AtomicReference<String> marker=new AtomicReference<>("original");
                WatchHistory.STORAGE_EXECUTOR.execute(()->waitFor(resume));
                Future<Long> load=disk.submit(()->guard.acquire(k->{
                    started.countDown();waitFor(resume);marker.set(k);
                }, "A"));
                waitFor(started);
                // Hold the storage queue while releasing the slow marker. A new load
                // must keep its marker when the deferred stop eventually runs.
                CountDownLatch delayed=new CountDownLatch(1);
                WatchHistory.STORAGE_EXECUTOR.execute(()->waitFor(delayed));
                guard.clearOnNormalStop(marker::set);
                check(!load.isDone(),"onStop waited for a disk write");
                resume.countDown();
                load.get();
                if (newer) guard.acquire(marker::set,"B");
                delayed.countDown();
                WatchHistory.STORAGE_EXECUTOR.submit(()->{}).get();
                check(marker.get().equals(newer?"B":""),"stale clear or lost stop");
            }
            System.out.println("PASS onStop returns before blocked marker, newer owner protected");

            MainActivity a=new MainActivity();
            SharedPreferences p=a.prefs;
            String old="fixture_old", key="fixture_new";
            p.values.put(old,"initial");
            p.values.put(key,"previous");
            p.fail=true;
            AtomicInteger callbacks=new AtomicInteger();
            saveConnected(a,p,key,old,"value",new JSONObject(),v->{},
                    ()->{throw new AssertionError("saved after failure");},e->callbacks.incrementAndGet());
            deliver();
            check("initial".equals(p.values.get(old))&&"previous".equals(p.values.get(key))
                    &&callbacks.get()==1,"two-key rollback");
            saveConnected(a,p,key,old,"value",new JSONObject(),v->{throw new IOException();},
                    ()->{throw new AssertionError("callback failed");},e->callbacks.incrementAndGet());
            deliver();deliver();
            check("initial".equals(p.values.get(old))&&"previous".equals(p.values.get(key))
                    &&callbacks.get()==2,"failed UI callback rollback");
            p.fail=true;
            remove(a,key,callbacks::incrementAndGet);
            deliver();
            check(callbacks.get()==2&&a.errors==1&&p.contains(key),"failed removal reported success");
            p.entered=new CountDownLatch(1);p.resume=new CountDownLatch(1);
            remove(a,key,callbacks::incrementAndGet);
            waitFor(p.entered);
            check(ui.isEmpty()&&callbacks.get()==2,"completion before commit");
            p.resume.countDown();deliver();
            check(!p.contains(key)&&callbacks.get()==3,"remove once");
            System.out.println("PASS Emby async removal, acknowledgement, two-key rollback, callback failure");

            p.fail=true;
            clearHistoryWithTombstone(a,callbacks::incrementAndGet);deliver();
            p.fail=true;
            removeHistoriesWithTombstone(a,Arrays.asList("item"),callbacks::incrementAndGet);deliver();
            check(pushes==0&&a.errors==3&&callbacks.get()==3,"failed history edit signalled success");
            clearHistoryWithTombstone(a,callbacks::incrementAndGet);deliver();
            check(pushes==1&&callbacks.get()==4,"successful history acknowledgement");
            System.out.println("PASS failed history edit emits no push or success, successful retry");
        } finally {
            STORAGE.shutdownNow();
            WatchHistory.STORAGE_EXECUTOR.shutdownNow();
        }
    }
"""


STARTUP = r"""
    static class CloudTvSession {
        static CloudTvSession get(Boot b){return b.accountSession;}
        volatile long epoch=1;
        long generation(){return epoch;}
    }
    static class CloudTvManagedCatalog {
        final Boot b;
        CloudTvManagedCatalog(Boot b){this.b=b;}
        static class Snapshot {
            String owner="first",config="cached";
            Snapshot data=this;
            String cacheLabel(){return "local";}
            boolean empty(){return false;}
        }
        Snapshot current() throws IOException {
            check(Thread.currentThread()!=android.os.Looper.getMainLooper().getThread(),"UI catalogue");
            b.started.countDown();waitFor(b.resume);
            if(b.missing)throw new IOException();
            return new Snapshot();
        }
    }
    static class MobileWebsiteSources {
        static void install(Boot b,String owner,long epoch,String config,String label){
            check(Thread.currentThread()==android.os.Looper.getMainLooper().getThread(),"install off UI");
            b.config=config;
        }
    }
    static class Boot extends Activity {
        final ExecutorService worker;
        final Handler ui=new Handler();
        final CloudTvSession accountSession=new CloudTvSession();
        final CountDownLatch started=new CountDownLatch(1),resume=new CountDownLatch(1);
        SharedPreferences prefs=new SharedPreferences();
        String config,cloudCatalogLabel="";
        boolean layoutReady,privateMode,missing;
        Boot(ExecutorService disk){worker=disk;}
        int[] queryLastProcessExitInfo(){return new int[]{0,0};}
        boolean shouldTreatLoadingSiteAsCrash(String pending,String confirmed,int a,int b){
            return !confirmed.isEmpty();
        }
        String getCacheDir(){return "cache";}
        void purgeVolatileCrashCaches(String path){
            check(Thread.currentThread()!=android.os.Looper.getMainLooper().getThread(),"UI purge");
        }
        STARTUP_METHODS
    }
    static void startup(ExecutorService disk) throws Exception {
        for(String mode:Arrays.asList("ok","newer","denied","owner","closed","gone","missing","crash","stop")){
            Boot b=new Boot(disk);
            b.missing=mode.equals("missing");
            boolean crash=mode.equals("crash");
            if(crash||mode.equals("stop")){
                b.prefs.values.put("loading","a");
                b.prefs.values.put("selected","b");
                if(crash)b.prefs.values.put("confirmed","a");
            }
            b.prepareStartupSources(0,(recovered,reset)->{
                check(!b.layoutReady&&!b.closed,"unexpected boot");
                check(recovered==crash&&!reset,"healthy selection must survive");
                b.layoutReady=true;
            });
            waitFor(b.started);
            check(!b.layoutReady&&ui.isEmpty(),"joined or posted before disk completed");
            if(mode.equals("owner"))b.accountSession.epoch+=2;
            if(mode.equals("closed"))b.closed=true;
            if(mode.equals("denied"))b.cloudCatalogLabel="denied";
            if(mode.equals("newer"))b.config="fresh";
            if(mode.equals("gone"))b.prefs=new SharedPreferences();
            b.resume.countDown();deliver();
            boolean accept=mode.equals("ok")||crash||mode.equals("stop");
            check(b.layoutReady!=b.closed&&accept=="cached".equals(b.config),"stale startup: "+mode);
            if(mode.equals("newer"))check("fresh".equals(b.config),"replaced newer catalogue");
            if(crash||mode.equals("stop"))
                check("b".equals(b.prefs.values.get("selected"))&&"".equals(b.prefs.values.get("loading")),"markers");
        }
        System.out.println("PASS async startup, newer configuration, access denial, owner, lifecycle and crash recovery");
    }
"""


def run(mobile):
    edition = 'android-mobile' if mobile else 'android-tv'
    package = 'com.cloud.movie' + ('' if mobile else '.tv')
    java = ROOT / edition / 'src/main/java' / package.replace('.', '/')
    audit(java, mobile)
    body = ''
    if mobile:
        home = (java / 'MobileHomePage.java').read_text('utf8')
        emby = (java / 'MobileEmbyAccounts.java').read_text('utf8')
        sync = (java / 'CloudSyncDialog.java').read_text('utf8')
        body = MOBILE + section(home, '    interface LoadingMarkerStore', '    private static final LoadingSiteGuard')
        body += section(emby, '    private static final java.util.concurrent.ExecutorService STORAGE',
                        '    public interface OnOpenSite')
        body += section(emby, '    public static void remove(', '    public static String statusSummary')
        block = section(sync, '    static boolean removeHistoriesWithTombstoneSync(', '    static boolean toggleFavorite')
        body += block[:block.rindex('    /**')]
        activity = (java / 'MainActivity.java').read_text('utf8')
        startup = section(activity, '    private interface StartupReady', '    private long lastSystemPip')
        startup += section(activity, '    static void clearRecoveredCrashSite(', '        editor.commit();') + '        editor.commit();\n    }\n'
        body += STARTUP.replace('STARTUP_METHODS', startup)
    with tempfile.TemporaryDirectory() as tmp:
        base = Path(tmp)
        code = TEST.replace('MOBILE_TEST', 'mobile(disk);' if mobile else '').replace('MOBILE_CODE', body)
        for name, source in [('Looper', LOOPER), ('SharedPreferences', PREFS),
                             ('Checks', 'package ' + package + ';\n' + code)]:
            (base / (name + '.java')).write_text(source, encoding='utf8')
        args = [*base.glob('*.java'), java / 'WorkerPreferences.java']
        subprocess.run([BIN/'javac','--release','8','-encoding','UTF-8','-d',base,*args],check=True)
        subprocess.run([BIN/'java','-cp',base,package+'.Checks'],check=True,timeout=20)


if __name__ == '__main__':
    run(True)
    run(False)
