#!/usr/bin/env python3
"""Compile and run TvClickToPlayCrashHardeningChecks against real compiled Android TV classes."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]


# Keep the SDK on the production compile path. Only replace Android services at runtime.
STUBS = {
    "android/content/Context.java": """package android.content;
import java.io.File;
public class Context {
    private final File files = new File(System.getProperty("tv.exit.files"));
    public Context getApplicationContext() { return this; }
    public File getFilesDir() { return files; }
    public File getCacheDir() { return null; }
    public android.content.pm.PackageManager getPackageManager() { throw new UnsupportedOperationException(); }
    public SharedPreferences getSharedPreferences(String name, int mode) {
        return (SharedPreferences) java.lang.reflect.Proxy.newProxyInstance(
            getClass().getClassLoader(), new Class<?>[]{SharedPreferences.class},
            (proxy, method, args) -> {
                if (method.getName().equals("getInt") || method.getName().equals("getBoolean")) return args[1];
                throw new UnsupportedOperationException(method.getName());
            });
    }
}
""",
    "android/app/Activity.java": """package android.app;
public class Activity extends android.content.Context {
    public boolean isFinishing() { return false; }
    public boolean isDestroyed() { return false; }
    protected void onStop() {}
}
""",
    "android/os/Build.java": """package android.os;
public class Build {
    public static String MODEL = "test", MANUFACTURER = "test", BOARD = "", HARDWARE = "";
    public static String[] SUPPORTED_ABIS = {"armeabi-v7a"};
    public static class VERSION {
        public static int SDK_INT = Integer.getInteger("tv.sdk", 28);
        public static String RELEASE = "test";
    }
}
""",
    "android/os/Process.java": """package android.os;
public class Process { public static int myPid() { return 4242; } }
""",
    "android/os/Looper.java": """package android.os;
public class Looper {
    private static final Looper MAIN = new Looper();
    public static Looper getMainLooper() { return MAIN; }
}
""",
    "android/os/Handler.java": """package android.os;
public class Handler {
    public Handler(Looper looper) {}
    public void removeCallbacks(Runnable task) {}
}
""",
    "android/os/SystemClock.java": """package android.os;
public class SystemClock { public static long elapsedRealtime() { return 1000L; } }
""",
    "android/util/LruCache.java": """package android.util;
public class LruCache<K,V> { public LruCache(int maxSize) {} }
""",
    "android/text/format/DateFormat.java": """package android.text.format;
public class DateFormat {
    public static CharSequence format(CharSequence format, long time) { return "00:00"; }
}
""",
    "android/view/View.java": """package android.view;
public class View {
    public int getVisibility() { return 8; }
    public void setVisibility(int visibility) {}
    private CharSequence description;
    public CharSequence getContentDescription() { return description; }
    public void setContentDescription(CharSequence text) { description = text; }
    public void invalidate() {}
}
""",
}


def compile_stubs(work, jdk_bin, cp):
    sources = []
    for name, source in STUBS.items():
        path = work / "stubs" / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(source, encoding="utf-8")
        sources.append(str(path))
    subprocess.run(
        [str(jdk_bin / ("javac" + SUFFIX)), "-encoding", "UTF-8", "--release", "8",
         "-cp", os.pathsep.join(map(str, cp)), "-d", str(work / "runtime"), *sources],
        cwd=ROOT, check=True,
    )
    return work / "runtime"


def main() -> int:
    jdk_bin = resolve_jdk_bin()
    with tempfile.TemporaryDirectory(prefix="tv-click-play-crash-") as tmp:
        work = Path(tmp)
        classes = work / "classes"
        cp = compile_real_android_sources(
            classes_dir=classes,
            work_dir=work,
            test_sources=[ROOT / "android-tv/tests/TvClickToPlayCrashHardeningChecks.java"],
        )
        runtime = compile_stubs(work, jdk_bin, cp)
        run_cp = os.pathsep.join(map(str, [runtime, *cp]))
        for sdk in (23, 24, 28, 29):
            print(f"TV click-to-play JVM fixture, API {sdk}", flush=True)
            res = subprocess.run(
                [
                    str(jdk_bin / ("java" + SUFFIX)),
                    "-Dfile.encoding=UTF-8",
                    f"-Dtv.sdk={sdk}",
                    "-cp",
                    run_cp,
                    "com.cloud.movie.tv.TvClickToPlayCrashHardeningChecks",
                    str(ROOT),
                ],
                cwd=ROOT,
            )
            if res.returncode:
                return res.returncode
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
