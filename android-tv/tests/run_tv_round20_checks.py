#!/usr/bin/env python3
"""Permanent offline behavioral regression for Round 20 Android TV fixes (Codex device-8d4f303f):
1. Constrained TV (MiTV-ASTP0, 1280 home hero) WIDE_MEM_CACHE calibrated to 8 MiB (2 full-quality
   ARGB_8888 hero bitmaps), eliminating 1-slot cache thrashing, disk re-decodes on every switch,
   and HWUI TextureCache bloat (33.77 MB -> periodic GC/reclaim spikes in B-row-1/B-row-4).
2. ImmersivePoster.hasWideBackdropInCache recognizes |h1280 keys, and background prewarm
   (prewarmOnly=true) never evicts active Hero bitmaps from WIDE_MEM_CACHE.
3. HomeScreen Hero swipeHint uses FixedBoundsTextView with !TextUtils.equals guard in
   syncHeroLeftEdge, eliminating full-tree TvScrollView.requestLayout() on top-Hero switches.
"""
import os
from pathlib import Path
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]

RUNTIME_STUBS = {
    "android/util/LruCache.java": """package android.util;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

public class LruCache<K, V> {
    private final LinkedHashMap<K, V> map = new LinkedHashMap<>(0, 0.75f, true);
    private int size;
    private int maxSize;

    public LruCache(int maxSize) {
        if (maxSize <= 0) throw new IllegalArgumentException("maxSize <= 0");
        this.maxSize = maxSize;
    }

    public synchronized void resize(int maxSize) {
        if (maxSize <= 0) throw new IllegalArgumentException("maxSize <= 0");
        this.maxSize = maxSize;
        trimToSize(maxSize);
    }

    public final synchronized V get(K key) {
        if (key == null) return null;
        return map.get(key);
    }

    public final synchronized V put(K key, V value) {
        if (key == null || value == null) throw new NullPointerException();
        V prev = map.put(key, value);
        size += safeSizeOf(key, value);
        if (prev != null) size -= safeSizeOf(key, prev);
        trimToSize(maxSize);
        return prev;
    }

    public final synchronized void trimToSize(int limit) {
        while (size > limit && !map.isEmpty()) {
            Iterator<Map.Entry<K, V>> it = map.entrySet().iterator();
            Map.Entry<K, V> eldest = it.next();
            K k = eldest.getKey();
            V v = eldest.getValue();
            it.remove();
            size -= safeSizeOf(k, v);
        }
    }

    public final synchronized V remove(K key) {
        if (key == null) return null;
        V prev = map.remove(key);
        if (prev != null) size -= safeSizeOf(key, prev);
        return prev;
    }

    public final synchronized void evictAll() {
        map.clear();
        size = 0;
    }

    public final synchronized int size() { return size; }
    public final synchronized int maxSize() { return maxSize; }

    private int safeSizeOf(K key, V value) {
        return Math.max(0, sizeOf(key, value));
    }

    protected int sizeOf(K key, V value) { return 1; }
}
""",
    "android/os/Build.java": """package android.os;
public class Build {
    public static class VERSION {
        public static int SDK_INT = 28;
    }
}
""",
    "android/os/SystemClock.java": """package android.os;
public final class SystemClock {
    public static long testNowMs = 0L;
    public static long uptimeMillis() { return testNowMs; }
    public static long elapsedRealtime() { return testNowMs; }
}
""",
    "android/content/Context.java": """package android.content;
public class Context {}
""",
    "android/graphics/Bitmap.java": """package android.graphics;
public final class Bitmap {
    public enum Config { ARGB_8888, RGB_565 }
    private final int width, height;
    private final Config config;
    private boolean recycled = false;
    private Bitmap(int w, int h, Config c) { this.width = w; this.height = h; this.config = c; }
    public static Bitmap createBitmap(int w, int h, Config config) { return new Bitmap(w, h, config); }
    public int getWidth() { return width; }
    public int getHeight() { return height; }
    public int getByteCount() { return width * height * (config == Config.RGB_565 ? 2 : 4); }
    public boolean isRecycled() { return recycled; }
    public void recycle() { recycled = true; }
}
""",
    "android/view/View.java": """package android.view;
import android.content.Context;
public class View {
    public static final int VISIBLE = 0;
    public static final int INVISIBLE = 4;
    public static final int GONE = 8;
    public static class MeasureSpec {
        public static final int EXACTLY = 1 << 30;
        public static int makeMeasureSpec(int size, int mode) { return size | mode; }
    }
    public boolean testLaidOut = false;
    public boolean testAttached = true;
    public int testWidth = 0;
    public int testHeight = 0;
    public int testRequestLayoutCount = 0;
    public int testInvalidateCount = 0;
    public int testPostCount = 0;
    public int testMeasureCount = 0;
    public int testLayoutCount = 0;
    public View(Context context) {}
    public boolean isLaidOut() { return testLaidOut; }
    public boolean isAttachedToWindow() { return testAttached; }
    public int getWidth() { return testWidth; }
    public int getHeight() { return testHeight; }
    public int getLeft() { return 0; }
    public int getTop() { return 0; }
    public int getRight() { return testWidth; }
    public int getBottom() { return testHeight; }
    public void requestLayout() { testRequestLayoutCount++; }
    public void invalidate() { testInvalidateCount++; }
    public boolean post(Runnable r) { testPostCount++; return true; }
    public boolean removeCallbacks(Runnable r) { return true; }
    public void measure(int wSpec, int hSpec) { testMeasureCount++; }
    public void layout(int l, int t, int r, int b) { testLayoutCount++; }
    protected void onDetachedFromWindow() { testAttached = false; }
}
""",
    "android/widget/TextView.java": """package android.widget;
import android.content.Context;
import android.view.View;
public class TextView extends View {
    public TextView(Context context) { super(context); }
}
""",
}


def main() -> None:
    jdk_bin = resolve_jdk_bin()
    with tempfile.TemporaryDirectory(prefix="tv-round20-") as tmp:
        work = Path(tmp)
        classes = work / "classes"
        cp = compile_real_android_sources(
            classes_dir=classes,
            work_dir=work,
            test_sources=[ROOT / "android-tv/tests/TvRound20Checks.java"],
            extra_runtime_stubs=RUNTIME_STUBS,
        )
        run_cp = os.pathsep.join(str(p) for p in cp)
        subprocess.run(
            [
                str(jdk_bin / ("java" + SUFFIX)),
                "-Dfile.encoding=UTF-8",
                "-cp",
                run_cp,
                "com.cloud.movie.tv.TvRound20Checks",
            ],
            cwd=str(ROOT),
            check=True,
        )


if __name__ == "__main__":
    main()
