"""Adversarial pure-JVM & live loopback torture suite for the 9 Android Mobile bugfixes."""

from pathlib import Path
import os
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
MOBILE_SRC = ROOT / "android-mobile/src/main/java/com/pilipala/marcomovie"
JDK = resolve_jdk_bin()

EXTRA_STUBS = {
    "android/util/Log.java": """package android.util;
public final class Log {
    public static int d(String t, String m) { return 0; }
    public static int i(String t, String m) { return 0; }
    public static int w(String t, String m) { return 0; }
    public static int w(String t, String m, Throwable tr) { return 0; }
    public static int e(String t, String m) { return 0; }
    public static int e(String t, String m, Throwable tr) { return 0; }
    public static String getStackTraceString(Throwable tr) { return tr == null ? "" : tr.toString(); }
}
""",
    "android/text/TextUtils.java": """package android.text;
public final class TextUtils {
    public enum TruncateAt { START, MIDDLE, END, MARQUEE }
    public static boolean isEmpty(CharSequence s) { return s == null || s.length() == 0; }
    public static boolean equals(CharSequence a, CharSequence b) {
        if (a == b) return true;
        if (a == null || b == null || a.length() != b.length()) return false;
        return a.toString().equals(b.toString());
    }
}
""",
    "android/net/Uri.java": """package android.net;
import java.net.URI;
public final class Uri {
    public static final Uri EMPTY = new Uri("");
    private final String raw;
    private final URI parsed;
    private Uri(String s) {
        this.raw = s == null ? "" : s;
        URI u = null;
        try { u = new URI(this.raw); } catch (Exception ignored) {}
        this.parsed = u;
    }
    public static Uri parse(String s) { return new Uri(s); }
    public String getScheme() { return parsed != null ? parsed.getScheme() : null; }
    public String getHost() { return parsed != null ? parsed.getHost() : null; }
    public int getPort() { return parsed != null ? parsed.getPort() : -1; }
    public String getPath() { return parsed != null ? parsed.getPath() : null; }
    public String getQuery() { return parsed != null ? parsed.getQuery() : null; }
    public String getLastPathSegment() {
        String p = getPath();
        if (p == null || p.isEmpty()) return null;
        int idx = p.lastIndexOf('/');
        return idx >= 0 ? p.substring(idx + 1) : p;
    }
    @Override public String toString() { return raw; }
    @Override public boolean equals(Object o) {
        return o instanceof Uri && raw.equals(((Uri) o).raw);
    }
    @Override public int hashCode() { return raw.hashCode(); }
}
""",
    "android/os/Build.java": """package android.os;
public class Build {
    public static final String HARDWARE = "qcom";
    public static final String BOARD = "sun";
    public static final String SOC_MODEL = "SM8750";
    public static class VERSION {
        public static final int SDK_INT = 35;
    }
}
""",
    "android/os/Looper.java": """package android.os;
public final class Looper {
    private static final Looper MAIN = new Looper();
    public static Looper getMainLooper() { return MAIN; }
    public static Looper myLooper() { return MAIN; }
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
    "android/os/SystemClock.java": """package android.os;
public final class SystemClock {
    public static long elapsedRealtime() { return System.nanoTime() / 1_000_000L; }
    public static long uptimeMillis() { return System.nanoTime() / 1_000_000L; }
}
""",
    "android/util/LruCache.java": """package android.util;
import java.util.LinkedHashMap;
import java.util.Map;
public class LruCache<K, V> {
    private final int maxSize;
    private final LinkedHashMap<K, V> map = new LinkedHashMap<>(16, 0.75f, true);
    public LruCache(int maxSize) { this.maxSize = Math.max(1, maxSize); }
    public final synchronized V get(K key) { return map.get(key); }
    public final synchronized V put(K key, V value) {
        V prev = map.put(key, value);
        while (map.size() > maxSize) {
            Map.Entry<K, V> eldest = map.entrySet().iterator().next();
            map.remove(eldest.getKey());
        }
        return prev;
    }
    public final synchronized void evictAll() { map.clear(); }
}
""",
    "android/content/Context.java": """package android.content;
import java.io.File;
public abstract class Context {
    public static final int MODE_PRIVATE = 0;
    public Context getApplicationContext() { return this; }
    public SharedPreferences getSharedPreferences(String name, int mode) { return null; }
    public File getFilesDir() { return null; }
    public File getCacheDir() { return null; }
    public File getExternalFilesDir(String type) { return null; }
    public File getExternalCacheDir() { return null; }
    public String getPackageName() { return "com.pilipala.marcomovie"; }
}
""",
    "android/content/ContextWrapper.java": """package android.content;
import java.io.File;
public class ContextWrapper extends Context {
    private final Context base;
    public ContextWrapper(Context base) { this.base = base; }
    @Override public Context getApplicationContext() {
        return base != null ? base.getApplicationContext() : this;
    }
    @Override public SharedPreferences getSharedPreferences(String name, int mode) {
        return base != null ? base.getSharedPreferences(name, mode) : null;
    }
    @Override public File getFilesDir() { return base != null ? base.getFilesDir() : null; }
    @Override public File getCacheDir() { return base != null ? base.getCacheDir() : null; }
}
""",
}

with tempfile.TemporaryDirectory(prefix="mobile-nine-adversarial-") as tmp:
    work_dir = Path(tmp)
    classes_dir = work_dir / "classes"
    runtime_cp = compile_real_android_sources(
        classes_dir=classes_dir,
        work_dir=work_dir,
        test_sources=[ROOT / "android-mobile/tests/MobileNineAdversarialChecks.java"],
        extra_runtime_stubs=EXTRA_STUBS,
    )
    subprocess.run(
        [
            str(JDK / ("java" + SUFFIX)),
            "-Djava.awt.headless=true",
            "-Dfile.encoding=UTF-8",
            "-cp",
            os.pathsep.join(str(p) for p in runtime_cp),
            "com.pilipala.marcomovie.MobileNineAdversarialChecks",
            str(MOBILE_SRC),
            *sys.argv[1:],
        ],
        cwd=ROOT,
        check=True,
    )
