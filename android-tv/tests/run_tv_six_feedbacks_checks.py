#!/usr/bin/env python3
"""Compile and run TvSixFeedbacksChecks against real compiled Android TV classes."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, ensure_android_jar, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]

EXTRA_STUBS = {
    "android/os/Looper.java": """package android.os;

public final class Looper {
    private static final Looper MAIN = new Looper();
    public static Looper getMainLooper() { return MAIN; }
    public static Looper myLooper() { return null; }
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
    public static int d(String t, String m) { return 0; }
    public static int i(String t, String m) { return 0; }
    public static int w(String t, String m) { return 0; }
    public static int w(String t, String m, Throwable tr) { return 0; }
    public static int e(String t, String m) { return 0; }
    public static int e(String t, String m, Throwable tr) { return 0; }
    public static String getStackTraceString(Throwable tr) { return tr == null ? "" : tr.toString(); }
}
""",
    "android/util/LruCache.java": """package android.util;

import java.util.LinkedHashMap;
import java.util.Map;

public class LruCache<K, V> {
    private final int maxSize;
    private final LinkedHashMap<K, V> map = new LinkedHashMap<>(16, 0.75f, true);

    public LruCache(int maxSize) {
        this.maxSize = Math.max(1, maxSize);
    }

    public final synchronized V get(K key) {
        return map.get(key);
    }

    public final synchronized V put(K key, V value) {
        V prev = map.put(key, value);
        while (map.size() > maxSize) {
            Map.Entry<K, V> eldest = map.entrySet().iterator().next();
            map.remove(eldest.getKey());
        }
        return prev;
    }

    public final synchronized V remove(K key) {
        return map.remove(key);
    }

    public final synchronized void evictAll() {
        map.clear();
    }

    protected int sizeOf(K key, V value) {
        return 1;
    }
}
""",
}


def main() -> int:
    jdk_bin = resolve_jdk_bin()
    android_jar = ensure_android_jar()
    with tempfile.TemporaryDirectory(prefix="tv-six-feedbacks-") as tmp:
        work = Path(tmp)
        stub_src = work / "stubs-src"
        stub_cls = work / "stubs-cls"
        stub_cls.mkdir(parents=True, exist_ok=True)
        stub_files = []
        for rel, content in EXTRA_STUBS.items():
            f = stub_src / rel
            f.parent.mkdir(parents=True, exist_ok=True)
            f.write_text(content, encoding="utf-8")
            stub_files.append(str(f))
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
                str(stub_cls),
                *stub_files,
            ],
            cwd=str(ROOT),
            check=True,
        )
        classes = work / "classes"
        cp = compile_real_android_sources(
            classes_dir=classes,
            work_dir=work,
            test_sources=[ROOT / "android-tv/tests/TvSixFeedbacksChecks.java"],
        )
        run_cp = os.pathsep.join([str(stub_cls)] + [str(p) for p in cp])
        res = subprocess.run(
            [
                str(jdk_bin / ("java" + SUFFIX)),
                "-Dfile.encoding=UTF-8",
                "-cp",
                run_cp,
                "com.pilipala.marcomovie.TvSixFeedbacksChecks",
                str(ROOT),
            ],
            cwd=str(ROOT),
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        return res.returncode


if __name__ == "__main__":
    raise SystemExit(main())
