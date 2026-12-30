"""CT-102/104. Replay mobile favorite clicks, retained lists and watch-page reentry offline."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin
from run_api23_callback_checks import check_jar

TESTS = Path(__file__).resolve().parent
ROOT = TESTS.parents[1]
SRC = TESTS.parent / "src/main/java/com/cloud/movie"
BASE = "1348bd7f71736291e949172a86cc325a27c763b3"

STUBS = {
    "android/content/Context.java": """package android.content;
public abstract class Context {
    public Context getApplicationContext(){return this;}
    public abstract SharedPreferences getSharedPreferences(String name,int mode);
}""",
    "android/app/Activity.java": """package android.app;
public abstract class Activity extends android.content.Context {}""",
    "android/os/Looper.java": """package android.os;
public class Looper {
    static final Looper MAIN = new Looper();
    final Thread thread = Thread.currentThread();
    public static Looper getMainLooper(){return MAIN;}
    public Thread getThread(){return thread;}
}""",
    "android/os/Handler.java": """package android.os;
public class Handler {
    public static final java.util.Queue<Runnable> tasks = new java.util.concurrent.ConcurrentLinkedQueue<>();
    public boolean post(Runnable r){return tasks.add(r);}
}""",
    "android/os/Build.java": """package android.os;
public class Build { public static class VERSION { public static int SDK_INT; } }""",
}


def run(base, folder, cp):
    def source(name):
        path = SRC / (name + ".java")
        if base:
            return subprocess.check_output(["git", "show", BASE + ":" + path.relative_to(ROOT).as_posix()],
                                           cwd=ROOT, encoding="utf8")
        return path.read_text("utf8")

    host = (TESTS / "MobileFavoriteLock.java.in").read_text("utf8")
    sync = source("CloudSyncDialog")
    browser = source("PersonalNetdiskBrowser")
    detail = source("MobileDetailScreen")
    methods = sync[sync.index("    static boolean toggleFavoriteWithTombstoneSync("):
                   sync.index("    /** Records a local watch-history deletion")]
    host = host.replace("// TOGGLES", methods).replace("// LAN", sync[
        sync.index("    private static void recordLanFavorite("):sync.index("    /**\n     * Atomically removes one")])
    # Run the real listeners, replacing only the widgets and the old full directory redraw.
    start = browser.index("favBtn.setOnClickListener(")
    listener = browser[start:browser.index("LinearLayout.LayoutParams flp", start)]
    if base:
        listener = listener.replace("renderList[0].run();", "a.results.add(!isFav);")
    else:
        assert "CloudSyncDialog.togglePersonalFavorite(" in listener
        assert "renderList" not in listener and "Prefs.FAVORITES" not in listener
        assert browser.count("getString(Prefs.FAVORITES") == 1
        assert browser.index("getString(Prefs.FAVORITES") < browser.index("for (int i = 0; i < state.items.size();")
        assert "CloudSyncDialog.toggleFavoriteWithTombstone(" in source("MobileHomePage")
        assert "Favorites.toggle(" not in source("DetailScreen")
        assert 'MobileIcons.IC_STAR,"收藏",favorite::performClick' in "".join(source("MobileWatchPage").split())
        assert "a.paragraph(MobileLibraryPage.FAVORITE_GUIDE)" in source("FavoritesScreen")
        recovery = source("CatalogScreen").split('.setTitle("确认收藏来源")', 1)[1].split(".setNegativeButton(", 1)[0]
        assert "a.openListing(hit.site,readyVideo)" in "".join(recovery.split()) and "播放页" in recovery and "仅打开详情" not in recovery
        pill = source("MobileDynamicPill").split("private void openFavoritesQuickSheet()", 1)[1]
        empty = pill.split("if (favs.isEmpty())", 1)[1].split("return;", 1)[0]
        more = pill.split("moreBtn.setOnClickListener(", 1)[1].split("list.addView(moreBtn", 1)[0]
        assert "a.toast(MobileLibraryPage.FAVORITE_GUIDE)" in empty
        for action in (empty, more):
            assert action.index("MobileRootShell.librarySubTab = 1") < action.index("shell.switchTab(")
    host = host.replace("// FILE", listener)
    start = detail.index("favTopBtn.setOnClickListener(")
    host = host.replace("// VOD", detail[start:detail.index("final TvSearchContext recoverCtx", start)])
    watch = source("MobileWatchPage")
    shell = source("MobileRootShell")
    host = host.replace("// REBIND", detail[detail.index("final Runnable syncFavStyle ="):start])
    host = host.replace("// MARK", watch[watch.index("    void favorite(boolean"):watch.index("    void metadata()")])
    host = host.replace("// SHELF", shell[shell.index("    private void libraryEntered("):
                                        shell.index("    private boolean isPrimarySlotDirty(")])

    out = folder / ("base" if base else "current")
    out.mkdir()
    (out / "Host.java").write_text(host, "utf8")
    for name in ("MobileScopedLibrary", "Favorites", "WorkerPreferences", "MobileFavoriteScope"):
        (out / (name + ".java")).write_text(source(name), "utf8")
    (out / "SQLiteDatabase.java").write_text("""package android.database.sqlite;
import android.database.Cursor;
public class SQLiteDatabase implements AutoCloseable {
    public static final int OPEN_READONLY=1;
    public static String[] row;
    public static SQLiteDatabase openDatabase(String f,Object factory,int flags){return new SQLiteDatabase();}
    public Cursor rawQuery(String sql,String[] args){
        boolean[] first={true};
        return (Cursor)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class[]{Cursor.class},(p,m,a)->{
            switch(m.getName()){
                case "moveToNext": if(row==null||!first[0])return false;first[0]=false;return true;
                case "getString": return row[(int)a[0]];
                case "close": return null;
                default: throw new AssertionError(m);
            }
        });
    }
    public void close(){}
}""", "utf8")
    jdk = resolve_jdk_bin()
    classpath = os.pathsep.join(map(str, [out, *cp]))
    subprocess.run([jdk / ("javac" + SUFFIX), "--release", "8", "-encoding", "UTF-8",
                    "-cp", classpath, "-d", out, *out.glob("*.java")], check=True)
    subprocess.run([jdk / ("java" + SUFFIX), "-cp", classpath, "com.cloud.movie.Checks",
                    out.name], check=True, timeout=60)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-base", action="store_true")
    args = parser.parse_args()
    build = TESTS.parent / "build"
    build.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=build, prefix="favorite-lock-") as temp:
        work = Path(temp)
        runtime = compile_real_android_sources(work / "classes", work, [], extra_runtime_stubs=STUBS)
        jar = work / "classes.jar"
        with zipfile.ZipFile(jar, "w") as archive:
            for f in runtime[0].rglob("*.class"):
                archive.write(f, f.relative_to(runtime[0]).as_posix())
        check_jar(jar)
        if args.compare_base:
            run(True, work, runtime)
        run(False, work, runtime)
