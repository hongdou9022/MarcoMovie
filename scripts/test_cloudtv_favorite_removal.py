"""Offline JVM checks for the actual phone and TV explicit favorite-removal callbacks."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
BIN = Path(os.getenv('MARCOMOVIE_JDK') or os.environ['JAVA_HOME']) / 'bin'

LOOPER = """package android.os;
public final class Looper {
    private static final Looper MAIN = new Looper();
    private final Thread thread = Thread.currentThread();
    public Thread getThread() { return thread; }
    public static Looper getMainLooper() { return MAIN; }
}
"""

HOST = r"""
import android.content.SharedPreferences;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

final class Cms {
    static class Video { String id, title, poster, doubanId, year, remarks, action, tag; }
    static class Site { String key; }
    static class Config { Site[] sites; }
}
final class Prefs {
    static final String FILE="test", FAVORITES="fav", WATCH_HISTORY="history", SELECTED_SITE="selected";
}
final class SESSION {
    static SESSION GET(MainActivity a) { return a.session; }
    long epoch;
    long generation() { return epoch; }
    String OWNER() { return "own"; }
}
final class WatchHistory {
    static long restoreEpoch() { return 0; }
    static final Queue<Runnable> jobs = new ArrayDeque<>();
    static final Executor STORAGE_EXECUTOR = jobs::add;
}
final class ViewingLibrary {
    static void record(MainActivity a, String owner, SharedPreferences.Editor edit,
                       String key, JSONArray old, JSONArray now) {
        Checks.check(owner.equals("own") && key.equals("fav"), "account or field changed");
        Checks.check(old.length()==now.length()+1, "more than one removal");
        a.staged++;
    }
}
final class MainActivity {
    final SESSION session = new SESSION();
    final Queue<Runnable> callbacks = new ArrayDeque<>();
    final class Ui { void post(Runnable task){callbacks.add(task);} }
    final Ui ui = new Ui();
    boolean privateMode, fail, closed;
    int generation, staged, writes, pushed, reloads, reads;
    String rows, toast = "";
    Object current = new Object();
    Cms.Config config;
    void toast(String msg) { toast=msg; }
    boolean isFinishing(){return closed;}
    boolean isDestroyed(){return closed;}
    SharedPreferences getSharedPreferences(String k, int mode){return raw;}
    final SharedPreferences raw = (SharedPreferences) Proxy.newProxyInstance(
        getClass().getClassLoader(), new Class<?>[]{SharedPreferences.class}, (p,m,args) -> {
            if(m.getName().equals("getString")){reads++; return rows;}
            if(!m.getName().equals("edit")) throw new AssertionError(m);
            String[] pending = new String[1];
            return Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{SharedPreferences.Editor.class},(ed,method,params) -> {
                    switch(method.getName()) {
                        case "putString": pending[0]=(String) params[1]; return ed;
                        case "commit":
                            Checks.check(Thread.holdsLock(WRITE_LOCK), "unprotected read-modify-write");
                            writes++;
                            // Android can change its in-memory map even when disk acknowledgment fails.
                            rows=pending[0];
                            return !fail;
                        default: throw new AssertionError(method);
                    }
                });
        });
    SharedPreferences prefs=SCOPED.wrap(this, raw);
}
final class TvLanRemoval {
    interface Current { boolean valid(); }
    static boolean publicKey(String site) { return com.cloud.movie.sync.LanLibrary.publicKey(site); }
    static void delete(SharedPreferences raw,boolean favorite,Collection<String> keys,long now,Current current) {
        throw new AssertionError("website favorite sent to LAN");
    }
}
final class CloudSyncDialog {
    static void onFavoriteToggled(MainActivity a,String site,String id,boolean selected) {
        Checks.check(!selected && !a.fail && a.writes==1 && a.staged==1, "push before durable removal");
        a.pushed++;
    }
    static void recordLanFavorite(SharedPreferences prefs,SharedPreferences.Editor edit,
            String site,String id,boolean selected,long time){
        Checks.check(site.startsWith("ct@") && !selected, "expected website removal");
    }
    ACTION
}
final class Checks {
    static void check(boolean ok, String label) {
        if(!ok) throw new AssertionError(label);
    }
    static final String site = "ct@own@ct_library-only";
    static final String one = "{\"site\":\"ct@own@ct_library-only\",\"id\":\"s1\",\"title\":\"Series\",\"cloudMedia\":\"s1\",\"updated\":7}";
    static final String two = one.replace("s1","s2");
    static final String other = one.replace("own","elsewhere");
    static final String data = "["+one+","+two+","+other+"]";
    static final ExecutorService worker=Executors.newSingleThreadExecutor();
    final MainActivity a=new MainActivity();
    final CloudSyncDialog.FavoriteRemoval shown;
    Checks(String rows) {
        a.rows=rows;
        shown=new CloudSyncDialog.FavoriteRemoval(a);
        check(a.reads==1 && !shown.shown.visible.contains("elsewhere"), "UI reread or foreign account visible");
    }
    void confirm() {
        CloudSyncDialog.REMOVE(shown,site,"s1",()->a.reloads++);
        check(a.reads==1 && a.writes==0,"UI performed storage work");
    }
    void work() throws Exception {
        while(!WatchHistory.jobs.isEmpty()) worker.submit(WatchHistory.jobs.remove()).get(4,TimeUnit.SECONDS);
    }
    void ui() {
        while(!a.callbacks.isEmpty()) a.callbacks.remove().run();
    }
    void drain() throws Exception {work();ui();}
    void noWrite(String label) {
        check(a.staged==0 && a.pushed==0 && a.writes==0,label);
    }
    static void exercise() throws Exception {
        android.os.Looper.getMainLooper();
        // A LAN merge can only read or replace public rows. Scoped rows survive with unknown fields.
        for (String key : new String[]{Prefs.FAVORITES, Prefs.WATCH_HISTORY}) {
            MainActivity peer = new MainActivity();
            String old = one.replace(site, "ct_unattributed");
            String local = one.replace(site, "public");
            String protectedRows = one + "," + two + "," + other + "," + old;
            peer.rows = "[" + local + "," + protectedRows + "]";
            SharedPreferences lan = SCOPED.forLan(peer, peer.raw);
            check(lan.getString(key,"[]").equals("[" + local + "]"), "LAN exported website data");
            String incoming = "[" + one.replace("7","9") + "," + other + "," + old + "]";
            check(worker.submit(() -> lan.edit().putString(key,incoming).commit()).get(4,TimeUnit.SECONDS),
                    "LAN write failed");
            check(peer.rows.equals("[" + protectedRows + "]") && peer.staged == 0,
                    "LAN replaced account rows or enqueued website edits");
        }
        Checks c=new Checks(data);
        c.confirm(); c.confirm(); c.drain();
        check(c.a.rows.equals("["+two+","+other+"]"),"same title, season, metadata or other account damaged");
        check(c.a.writes==1 && c.a.pushed==1 && c.a.staged==1,"repeated confirmation");
        // A deliberate normal toggle can add it back.
        Cms.Video v=Favorites.read(data).get(0).video();
        check(Favorites.contains(Favorites.toggle(c.a.rows,site,v),site,v.id),"ordinary toggle disabled");

        for(String latest:new String[]{"["+two+","+other+"]", new String(data),
                data.replace("7","8"), data.replace("\"cloudMedia\":\"s1\"","\"cloudMedia\":\"s3\""),
                "["+two+","+one+","+other+"]", "["+one+","+one+"]", "invalid"}) {
            c=new Checks(data); c.confirm(); c.a.rows=latest; c.drain();
            c.noWrite("removed, re-added, newer or ambiguous item");
            check(c.a.rows.equals(latest),"stale confirmation changed storage");
        }
        for(String edit:new String[]{data.replace(two,two.replace("7","9")),
                data.replace(other,other.replace("7","9")), "["+two+","+one+","+two.replace("s2","s3")+"]"}) {
            c=new Checks(data); c.confirm(); c.a.rows=edit; c.drain();
            check(c.a.writes==1 && c.a.pushed==1 && c.a.rows.equals(edit.replace(one+",","")),
                  "independent update lost or blocked");
        }
        for(int i=0;i<5;i++) {
            c=new Checks(data); c.confirm();
            switch(i) {
                case 0: c.a.current=new Object(); break;
                case 1: c.a.generation++; break;
                case 2: c.a.session.epoch+=2; break;
                case 3: c.a.closed=true; break;
                case 4: c.a.prefs=SCOPED.wrap(c.a,c.a.raw); break;
            }
            c.drain(); c.noWrite("stale page, account or preferences");
            check(c.a.reloads==0 && c.a.toast.isEmpty(),"stale callback");
        }
        c=new Checks(data); c.confirm(); c.work(); c.a.session.epoch++; c.ui();
        check(c.a.writes==1 && c.a.pushed==0 && c.a.reloads==0,"callback reached new account");
        c=new Checks(data); c.a.fail=true; c.confirm(); c.drain();
        check(c.a.writes==1 && c.a.pushed==0 && c.a.reloads==0 && c.a.toast.contains("未能保存"),
              "failed write reported success");
    }
    public static void main(String[] args) throws Exception {
        try {exercise();} finally {worker.shutdownNow();}
    }
}
"""


def run(tv):
    module = ROOT / ('android-tv' if tv else 'android-mobile')
    package = 'com.cloud.movie' + ('.tv' if tv else '')
    src = module / 'src/main/java' / package.replace('.', '/')
    scoped = 'TvScopedLibrary' if tv else 'MobileScopedLibrary'
    action = (src / ('FavoritesScreen.java' if tv else 'CloudSyncDialog.java')).read_text('utf8')
    first = action.index('    static final class FavoriteRemoval {')
    last = action.index('    void manage(' if tv else '    static void toggleFavoriteWithTombstone(', first)
    method = 'removeFavorite' if tv else 'removeFavoriteWithTombstone'
    page = (src / 'FavoritesScreen.java').read_text('utf8')
    assert 'Favorites.toggle(' not in page and method + '(action,e.site,e.id,a::refresh)' in ''.join(page.split())
    if tv:
        assert 'handler.manage(entry, action)' in (src / 'TvV17MineScreen.java').read_text('utf8')
    else:
        library = (src / 'MobileLibraryPage.java').read_text('utf8')
        assert method + '(action,f.site,f.id,reload)' in ''.join(library.split())
    host = HOST.replace('SESSION', 'CloudTvTvStation' if tv else 'CloudTvSession')
    host = host.replace('GET', 'of' if tv else 'get').replace('OWNER', 'accountScope' if tv else 'owner')
    host = host.replace('WRITE_LOCK', 'p' if tv else 'MobileScopedLibrary.writeLock((SharedPreferences) p)')
    host = host.replace('SCOPED', scoped).replace('REMOVE', method).replace('ACTION', action[first:last])
    with tempfile.TemporaryDirectory() as out:
        work = Path(out)
        (work / 'Checks.java').write_text(f'package {package};\n' + host, 'utf8')
        (work / 'Looper.java').write_text(LOOPER, 'utf8')
        # The two projects have different resolvers with the same module names.
        # Isolate their imports so TV cannot inherit the phone's SDK or JSON path.
        jars = subprocess.check_output(
            [sys.executable, '-B', '-X', 'utf8', '-c',
             'from android_compile_support import ensure_android_jar; '
             'from java_dependencies import ensure_json_jar; '
             'print(ensure_json_jar().resolve()); print(ensure_android_jar().resolve())'],
            cwd=module / 'tests', encoding='utf8',
        ).splitlines()
        json_jar, android_jar = jars
        cp = os.pathsep.join((str(work), json_jar, android_jar))
        subprocess.run([BIN / 'javac', '-encoding', 'UTF-8', '-cp', cp, '-d', work,
                        work / 'Checks.java', work / 'Looper.java', src / (scoped + '.java'),
                        ROOT / 'shared/java/com/cloud/movie/sync/LanLibrary.java',
                        src / 'Favorites.java', src / 'WorkerPreferences.java'], check=True)
        subprocess.run([BIN / 'java', '-cp', cp, package + '.Checks'], check=True)
        print('PASS', module.name, 'explicit removal, stale callbacks, seasons, scoped writes and failures')


if __name__ == '__main__':
    run(False)
    run(True)
