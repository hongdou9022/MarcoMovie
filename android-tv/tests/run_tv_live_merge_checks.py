#!/usr/bin/env python3
"""Run L1-L4 single-source live merge, dedup, catchup, ordering and settings checks."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, ensure_android_jar, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]

EXTRA_STUBS = {
    "android/app/Activity.java": """package android.app;
import android.content.SharedPreferences;
public class Activity extends android.view.ContextThemeWrapper {
    public boolean isFinishing() { return false; }
    public android.view.View getCurrentFocus() { return null; }
    public static java.util.function.Function<String, SharedPreferences> livePrefs;
    @Override public android.content.Context getApplicationContext() { return this; }
    @Override public SharedPreferences getSharedPreferences(String name, int mode) {
        if (livePrefs != null) return livePrefs.apply(name);
        return (SharedPreferences) java.lang.reflect.Proxy.newProxyInstance(
            getClass().getClassLoader(), new Class<?>[]{SharedPreferences.class},
            (p, m, args) -> "merge_same_name".equals(args[0]) ? "false" : args[1]);
    }
}
""",
    "android/os/Looper.java": """package android.os;
public final class Looper {
    private static final Looper MAIN = new Looper();
    public static Looper getMainLooper() { return MAIN; }
}
""",
    "android/os/Handler.java": """package android.os;
public class Handler {
    public Handler() {}
    public Handler(Looper looper) {}
    public boolean post(Runnable r) { return true; }
    public boolean postDelayed(Runnable r, long delayMillis) { return true; }
    public void removeCallbacks(Runnable r) {}
}
""",
    "android/util/Log.java": """package android.util;
public final class Log {
    public static final java.util.List<String> events = new java.util.concurrent.CopyOnWriteArrayList<>();
    public static boolean isLoggable(String tag, int level) {
        return "CloudTVLive".equals(tag) && level == 3 && Boolean.getBoolean("ct60.tv");
    }
    public static int d(String t, String m) {
        if ("CloudTVLive".equals(t)) events.add(m);
        return 0;
    }
    public static int i(String t, String m) { return 0; }
    public static int w(String t, String m) { return 0; }
    public static int w(String t, String m, Throwable tr) { return 0; }
    public static int e(String t, String m) { return 0; }
    public static int e(String t, String m, Throwable tr) { return 0; }
    public static String getStackTraceString(Throwable tr) { return tr == null ? "" : tr.toString(); }
}
""",
}


def main():
    jdk = resolve_jdk_bin()
    with tempfile.TemporaryDirectory(prefix="tv-live-merge-") as tmp:
        work = Path(tmp)
        classes = work / "classes"
        classes.mkdir()
        stub_src = work / "stub-src"
        stub_classes = work / "stub-classes"
        stub_classes.mkdir(parents=True, exist_ok=True)
        stub_files = []
        for rel, content in EXTRA_STUBS.items():
            p = stub_src / rel
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(content, encoding="utf-8")
            stub_files.append(str(p))

        android_jar = ensure_android_jar()
        subprocess.run(
            [
                str(jdk / ("javac" + SUFFIX)),
                "-encoding",
                "UTF-8",
                "-source",
                "8",
                "-target",
                "8",
                "-Xlint:-options",
                "-classpath",
                str(android_jar),
                "-d",
                str(stub_classes),
                *stub_files,
            ],
            cwd=ROOT,
            check=True,
        )

        cp = compile_real_android_sources(
            classes_dir=classes,
            work_dir=work,
            test_sources=[ROOT / "android-tv/tests/TvLiveMergeChecks.java",
                          ROOT / "android-tv/tests/TvLiveCatalogRecoveryChecks.java",
                          ROOT / "android-tv/tests/TvLiveWebsiteChecks.java"],
        )
        run_cp = os.pathsep.join([str(stub_classes)] + [str(p) for p in cp])
        java = str(jdk / ("java" + SUFFIX))
        subprocess.run(
            [java, "-Dfile.encoding=UTF-8", "-cp", run_cp,
             "com.cloud.movie.tv.TvLiveWebsiteChecks", str(work)],
            cwd=ROOT, check=True,
        )
        subprocess.run(
            [
                java,
                "-Dfile.encoding=UTF-8",
                "-cp",
                run_cp,
                "com.cloud.movie.tv.TvLiveMergeChecks",
            ],
            cwd=ROOT,
            check=True,
        )
        subprocess.run(
            [java, "-Dfile.encoding=UTF-8", "-cp", run_cp,
             "com.cloud.movie.tv.TvLiveCatalogRecoveryChecks", str(work)],
            cwd=ROOT, check=True,
        )


if __name__ == "__main__":
    main()
