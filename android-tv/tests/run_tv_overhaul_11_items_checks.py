#!/usr/bin/env python3
"""Compile and run TvOverhaul11ItemsChecks against real compiled Android TV classes."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]


EXTRA_RUNTIME_STUBS = {
    "android/util/LruCache.java": """package android.util;

import java.util.LinkedHashMap;
import java.util.Map;

public class LruCache<K, V> {
    private final int maxSize;
    private final LinkedHashMap<K, V> map = new LinkedHashMap<>(16, 0.75f, true);

    public LruCache(int maxSize) {
        this.maxSize = Math.max(1, maxSize);
    }

    public synchronized V get(K key) {
        return map.get(key);
    }

    public synchronized V put(K key, V value) {
        V prev = map.put(key, value);
        while (map.size() > maxSize) {
            K eldest = map.keySet().iterator().next();
            map.remove(eldest);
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

    public static int alpha(int color) {
        return color >>> 24;
    }

    public static int red(int color) {
        return (color >> 16) & 0xFF;
    }

    public static int green(int color) {
        return (color >> 8) & 0xFF;
    }

    public static int blue(int color) {
        return color & 0xFF;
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

    public ColorDrawable(int color) {
        this.color = color;
    }

    public int getColor() {
        return color;
    }

    public void setColor(int color) {
        this.color = color;
    }
}
""",
}


def main() -> int:
    jdk_bin = resolve_jdk_bin()
    with tempfile.TemporaryDirectory(prefix="tv-overhaul-11-") as tmp:
        work = Path(tmp)
        classes = work / "classes"
        cp = compile_real_android_sources(
            classes_dir=classes,
            work_dir=work,
            test_sources=[ROOT / "android-tv/tests/TvOverhaul11ItemsChecks.java"],
            extra_runtime_stubs=EXTRA_RUNTIME_STUBS,
        )
        run_cp = os.pathsep.join(str(p) for p in cp)
        res = subprocess.run(
            [
                str(jdk_bin / ("java" + SUFFIX)),
                "-Dfile.encoding=UTF-8",
                "-Dsun.net.http.allowRestrictedHeaders=true",
                "-cp",
                run_cp,
                "com.pilipala.marcomovie.TvOverhaul11ItemsChecks",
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
