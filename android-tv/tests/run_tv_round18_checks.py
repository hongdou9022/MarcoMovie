#!/usr/bin/env python3
"""Permanent offline regression for Round 18 Android TV fixes (Codex device-eb117cd4):
1. Horizontal shelf strip DisplayList preservation (<=16 cards avoid mid-scroll strip.invalidate()
   and custom dispatchDraw culling) + navigation-gated curated focus poster loads.
2. beginNavigation() fast-path on repeat keys / onScrollChanged re-entry + heroTextAnimating guard.
3. HeroCrossfadeDrawable.finishTransition() skips redundant full-screen invalidate when 333ms+
   draw already rendered opaque currBmp.
4. HeroDotsView (0 upward requestLayout on Hero switch, non-overlapping alpha) & FixedBoundsTextView.
5. TvV17PosterCard.NonOverlappingBadgeTextView (eliminates Mali FBO saveLayerAlpha on unfocused badges).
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
import java.util.LinkedHashMap;
public class LruCache<K, V> {
    private final LinkedHashMap<K, V> map = new LinkedHashMap<>();
    public LruCache(int maxSize) {}
    public synchronized V get(K key) { return map.get(key); }
    public synchronized V put(K key, V value) { return map.put(key, value); }
    public synchronized V remove(K key) { return map.remove(key); }
    public synchronized void evictAll() { map.clear(); }
}
""",
    "android/os/SystemClock.java": """package android.os;
public final class SystemClock {
    public static long testNowMs = 0L;
    public static long uptimeMillis() { return testNowMs; }
}
""",
    "android/content/Context.java": """package android.content;
public class Context {}
""",
    "android/graphics/PixelFormat.java": """package android.graphics;
public class PixelFormat {
    public static final int TRANSLUCENT = -3;
}
""",
    "android/graphics/Xfermode.java": """package android.graphics;
public class Xfermode {}
""",
    "android/graphics/ColorFilter.java": """package android.graphics;
public class ColorFilter {}
""",
    "android/graphics/Rect.java": """package android.graphics;
public class Rect {
    public int left, top, right, bottom;
    public Rect() {}
    public Rect(int l, int t, int r, int b) {
        this.left = l; this.top = t; this.right = r; this.bottom = b;
    }
    public int width() { return right - left; }
    public int height() { return bottom - top; }
    public boolean isEmpty() { return left >= right || top >= bottom; }
}
""",
    "android/graphics/RectF.java": """package android.graphics;
public class RectF {
    public float left, top, right, bottom;
    public void set(float l, float t, float r, float b) {
        this.left = l; this.top = t; this.right = r; this.bottom = b;
    }
}
""",
    "android/graphics/Paint.java": """package android.graphics;
public class Paint {
    public static final int ANTI_ALIAS_FLAG = 1;
    public static final int FILTER_BITMAP_FLAG = 2;
    private int alpha = 255;
    private int color = 0;
    public Paint() {}
    public Paint(int flags) {}
    public Xfermode setXfermode(Xfermode xfermode) { return xfermode; }
    public ColorFilter setColorFilter(ColorFilter filter) { return filter; }
    public void setAlpha(int a) { this.alpha = a; }
    public int getAlpha() { return alpha; }
    public void setColor(int c) { this.color = c; }
    public int getColor() { return color; }
}
""",
    "android/graphics/Bitmap.java": """package android.graphics;
public final class Bitmap {
    public enum Config { ARGB_8888, RGB_565 }
    private final int width, height;
    private boolean recycled = false;
    private Bitmap(int w, int h) { this.width = w; this.height = h; }
    public static Bitmap createBitmap(int w, int h, Config config) { return new Bitmap(w, h); }
    public int getWidth() { return width; }
    public int getHeight() { return height; }
    public boolean isRecycled() { return recycled; }
    public void recycle() { recycled = true; }
}
""",
    "android/graphics/Canvas.java": """package android.graphics;
public class Canvas {
    public int drawBitmapCalls = 0;
    public int drawRoundRectCalls = 0;
    public int save() { return 0; }
    public boolean clipRect(Rect rect) { return true; }
    public void drawBitmap(Bitmap bitmap, Rect src, RectF dst, Paint paint) { drawBitmapCalls++; }
    public void drawRoundRect(RectF rect, float rx, float ry, Paint paint) { drawRoundRectCalls++; }
    public void restore() {}
}
""",
    "android/graphics/drawable/Drawable.java": """package android.graphics.drawable;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Rect;

public abstract class Drawable {
    public interface Callback {
        void invalidateDrawable(Drawable who);
        void scheduleDrawable(Drawable who, Runnable what, long when);
        void unscheduleDrawable(Drawable who, Runnable what);
    }

    private Rect bounds = new Rect();
    private Callback callback;

    public void setCallback(Callback cb) { this.callback = cb; }
    public Callback getCallback() { return callback; }
    public void setBounds(Rect r) { this.bounds = r != null ? r : new Rect(); }
    public Rect getBounds() { return bounds; }

    public void invalidateSelf() {
        if (callback != null) callback.invalidateDrawable(this);
    }

    public abstract void draw(Canvas canvas);
    public abstract void setAlpha(int alpha);
    public abstract void setColorFilter(ColorFilter colorFilter);
    public abstract int getOpacity();
}
""",
    "android/view/View.java": """package android.view;
import android.content.Context;
import android.graphics.Canvas;

public class View {
    public static final int VISIBLE = 0;
    public static final int INVISIBLE = 4;
    public static final int GONE = 8;
    public static final int IMPORTANT_FOR_ACCESSIBILITY_NO = 2;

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
    public int measuredWidth = 0;
    public int measuredHeight = 0;

    public View(Context context) {}
    public void setImportantForAccessibility(int mode) {}
    public boolean isLaidOut() { return testLaidOut; }
    public boolean isAttachedToWindow() { return testAttached; }
    public int getWidth() { return testWidth; }
    public int getHeight() { return testHeight; }
    public int getLeft() { return 0; }
    public int getTop() { return 0; }
    public int getRight() { return testWidth; }
    public int getBottom() { return testHeight; }
    public boolean hasOverlappingRendering() { return true; }
    public void requestLayout() { testRequestLayoutCount++; }
    public void invalidate() { testInvalidateCount++; }
    public boolean post(Runnable r) { testPostCount++; return true; }
    public boolean removeCallbacks(Runnable r) { return true; }
    public void measure(int wSpec, int hSpec) { testMeasureCount++; }
    public void layout(int l, int t, int r, int b) { testLayoutCount++; }
    protected void onMeasure(int wSpec, int hSpec) {}
    protected void onDraw(Canvas canvas) {}
    protected void onDetachedFromWindow() { testAttached = false; }
    protected final void setMeasuredDimension(int w, int h) {
        this.measuredWidth = w;
        this.measuredHeight = h;
    }
    public static int resolveSize(int size, int measureSpec) { return size; }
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
    with tempfile.TemporaryDirectory(prefix="tv-round18-") as tmp:
        work = Path(tmp)
        classes = work / "classes"
        cp = compile_real_android_sources(
            classes_dir=classes,
            work_dir=work,
            test_sources=[ROOT / "android-tv/tests/TvRound18Checks.java"],
            extra_runtime_stubs=RUNTIME_STUBS,
        )
        run_cp = os.pathsep.join(str(p) for p in cp)
        subprocess.run(
            [
                str(jdk_bin / ("java" + SUFFIX)),
                "-Dfile.encoding=UTF-8",
                "-cp",
                run_cp,
                "com.cloud.movie.tv.TvRound18Checks",
            ],
            cwd=str(ROOT),
            check=True,
        )


if __name__ == "__main__":
    main()
