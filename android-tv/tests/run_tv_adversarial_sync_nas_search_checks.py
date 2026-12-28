#!/usr/bin/env python3
"""Offline Pure-JVM adversarial security & boundary suite for Android TV:
1. Cross-source Netdisk Cookie Sync isolation, Cloud-drive injection gating, and
   rotateExistingCredentialInPlace account-hijack resistance.
2. fnOS (飞牛影视) FN ID extraction, SSRF/scheme/userinfo rejection, cross-tenant relay token
   scoping, 302 redirect Authx re-signing, and ServiceBusinessException preservation.
3. Search Group (分组搜索) strict isolation, stable-key fallback disambiguation, empty-group
   non-leakage, deleted-group auto-healing, and 7-entry-point wiring verification.
"""
import os
from pathlib import Path
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import (
    SUFFIX,
    compile_real_android_sources,
    ensure_android_jar,
    resolve_jdk_bin,
)

ROOT = Path(__file__).resolve().parents[2]

RUNTIME_OVERRIDES = {
    "android/os/Environment.java": """package android.os;

import java.io.File;

public class Environment {
    public static File getExternalStorageDirectory() {
        String tmp = System.getProperty("java.io.tmpdir");
        File dir = new File(tmp, "ext-storage");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }
}
""",
    "android/os/Build.java": """package android.os;

public class Build {
    public static class VERSION {
        public static int SDK_INT = 23;
    }
}
""",
    "android/os/Looper.java": """package android.os;

public final class Looper {
    private static final Looper MAIN = new Looper();

    public static Looper getMainLooper() {
        return MAIN;
    }

    public static Looper myLooper() {
        return MAIN;
    }
}
""",
    "android/os/Handler.java": """package android.os;

public class Handler {
    public Handler() {}

    public Handler(Looper looper) {}

    public boolean post(Runnable r) {
        return true;
    }

    public boolean postDelayed(Runnable r, long delayMillis) {
        return true;
    }

    public void removeCallbacks(Runnable r) {}
}
""",
    "android/os/SystemClock.java": """package android.os;

public final class SystemClock {
    public static long nowMs = 50_000L;

    public static long uptimeMillis() {
        return nowMs;
    }

    public static long elapsedRealtime() {
        return nowMs;
    }
}
""",
    "android/text/TextUtils.java": """package android.text;

public class TextUtils {
    public enum TruncateAt {
        START, MIDDLE, END, MARQUEE
    }

    public static boolean isEmpty(CharSequence str) {
        return str == null || str.length() == 0;
    }

    public static boolean equals(CharSequence a, CharSequence b) {
        if (a == b) return true;
        if (a != null && b != null && a.length() == b.length()) {
            if (a instanceof String && b instanceof String) {
                return a.equals(b);
            }
            for (int i = 0; i < a.length(); i++) {
                if (a.charAt(i) != b.charAt(i)) return false;
            }
            return true;
        }
        return false;
    }
}
""",
    "android/util/Log.java": """package android.util;

public final class Log {
    public static int d(String t, String m) { return 0; }
    public static int i(String t, String m) { return 0; }
    public static int w(String t, String m) { return 0; }
    public static int w(String t, String m, Throwable tr) { return 0; }
    public static int e(String t, String m) { return 0; }
    public static int e(String t, String m, Throwable tr) { return 0; }
    public static String getStackTraceString(Throwable tr) {
        return tr == null ? "" : tr.toString();
    }
}
""",
    "android/util/LruCache.java": """package android.util;

import java.util.LinkedHashMap;
import java.util.Map;

public class LruCache<K, V> {
    private final int maxSize;
    private final LinkedHashMap<K, V> map = new LinkedHashMap<K, V>(16, 0.75f, true);

    public LruCache(int maxSize) {
        this.maxSize = Math.max(1, maxSize);
    }

    public synchronized V get(K key) {
        return map.get(key);
    }

    public synchronized V put(K key, V value) {
        V prev = map.put(key, value);
        while (map.size() > maxSize) {
            Map.Entry<K, V> eldest = map.entrySet().iterator().next();
            map.remove(eldest.getKey());
        }
        return prev;
    }

    public synchronized void evictAll() {
        map.clear();
    }
}
""",
    "android/graphics/Color.java": """package android.graphics;

public class Color {
    public static final int TRANSPARENT = 0;
    public static final int BLACK = 0xFF000000;
    public static final int WHITE = 0xFFFFFFFF;

    public static int alpha(int color) { return color >>> 24; }
    public static int red(int color) { return (color >> 16) & 0xFF; }
    public static int green(int color) { return (color >> 8) & 0xFF; }
    public static int blue(int color) { return color & 0xFF; }
    public static int argb(int a, int r, int g, int b) {
        return ((a & 0xFF) << 24) | ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
    }
}
""",
    "android/graphics/drawable/Drawable.java": """package android.graphics.drawable;

public class Drawable {}
""",
    "android/graphics/drawable/ColorDrawable.java": """package android.graphics.drawable;

public class ColorDrawable extends Drawable {
    private int color;
    public ColorDrawable() {}
    public ColorDrawable(int color) { this.color = color; }
    public int getColor() { return color; }
    public void setColor(int color) { this.color = color; }
}
""",
    "android/content/Context.java": """package android.content;

import java.io.File;

public abstract class Context {
    public static final int MODE_PRIVATE = 0;
    public static final String ACTIVITY_SERVICE = "activity";

    public Context() {}

    public Context getApplicationContext() {
        return this;
    }

    public SharedPreferences getSharedPreferences(String name, int mode) {
        return null;
    }

    public File getFilesDir() {
        return null;
    }

    public File getCacheDir() {
        return null;
    }

    public File getExternalFilesDir(String type) {
        return null;
    }

    public File getExternalCacheDir() {
        return null;
    }

    public Object getSystemService(String name) {
        return null;
    }
}
""",
    "android/content/ContextWrapper.java": """package android.content;

import java.io.File;

public class ContextWrapper extends Context {
    Context mBase;

    public ContextWrapper(Context base) {
        mBase = base;
    }

    protected void attachBaseContext(Context base) {
        mBase = base;
    }

    public Context getBaseContext() {
        return mBase;
    }

    @Override
    public Context getApplicationContext() {
        return mBase != null ? mBase.getApplicationContext() : this;
    }

    @Override
    public SharedPreferences getSharedPreferences(String name, int mode) {
        return mBase != null ? mBase.getSharedPreferences(name, mode) : null;
    }

    @Override
    public File getFilesDir() {
        return mBase != null ? mBase.getFilesDir() : null;
    }

    @Override
    public File getCacheDir() {
        return mBase != null ? mBase.getCacheDir() : null;
    }

    @Override
    public File getExternalFilesDir(String type) {
        return mBase != null ? mBase.getExternalFilesDir(type) : null;
    }

    @Override
    public File getExternalCacheDir() {
        return mBase != null ? mBase.getExternalCacheDir() : null;
    }
}
""",
    "android/view/ContextThemeWrapper.java": """package android.view;

import android.content.Context;
import android.content.ContextWrapper;

public class ContextThemeWrapper extends ContextWrapper {
    public ContextThemeWrapper() {
        super(null);
    }

    public ContextThemeWrapper(Context base, int themeResId) {
        super(base);
    }
}
""",
    "android/app/Activity.java": """package android.app;

import android.view.ContextThemeWrapper;

public class Activity extends ContextThemeWrapper {
    public Activity() {
        super();
    }

    public boolean isFinishing() {
        return false;
    }

    public boolean isDestroyed() {
        return false;
    }
}
""",
}


def main() -> int:
    jdk_bin = resolve_jdk_bin()
    android_jar = ensure_android_jar()
    with tempfile.TemporaryDirectory(prefix="tv-adv-sync-nas-search-") as tmp:
        work = Path(tmp)
        isolated_tmpdir = work / "isolated-java-tmp"
        isolated_tmpdir.mkdir(parents=True, exist_ok=True)

        override_src_dir = work / "override-src"
        override_classes_dir = work / "override-classes"
        override_classes_dir.mkdir(parents=True, exist_ok=True)
        override_files = []
        for rel_path, source_text in RUNTIME_OVERRIDES.items():
            target = override_src_dir / rel_path
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(source_text, encoding="utf-8")
            override_files.append(str(target))

        subprocess.run(
            [
                str(jdk_bin / ("javac" + SUFFIX)),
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
                str(override_classes_dir),
                *override_files,
            ],
            cwd=str(ROOT),
            check=True,
        )

        classes_dir = work / "classes"
        cp = compile_real_android_sources(
            classes_dir=classes_dir,
            work_dir=work,
            test_sources=[ROOT / "android-tv/tests/TvAdversarialSyncNasSearchChecks.java"],
        )
        run_cp = os.pathsep.join([str(override_classes_dir)] + [str(p) for p in cp])
        proc = subprocess.run(
            [
                str(jdk_bin / ("java" + SUFFIX)),
                "-Dfile.encoding=UTF-8",
                f"-Djava.io.tmpdir={isolated_tmpdir}",
                "-Dsun.net.http.allowRestrictedHeaders=true",
                "-cp",
                run_cp,
                "com.pilipala.marcomovie.TvAdversarialSyncNasSearchChecks",
                str(ROOT),
            ],
            cwd=str(ROOT),
        )
        return proc.returncode


if __name__ == "__main__":
    raise SystemExit(main())
