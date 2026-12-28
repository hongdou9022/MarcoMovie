"""Pure-JVM adversarial red-team checks for Android TV custom danmaku, TMDB textless artwork, and GitHub issues."""

from pathlib import Path
import os
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
JDK = resolve_jdk_bin()

EXTRA_RUNTIME_STUBS = {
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
}
""",
    "android/os/SystemClock.java": """package android.os;

public final class SystemClock {
    private static long nowMs = 10_000L;

    public static long uptimeMillis() {
        nowMs += 50L;
        return nowMs;
    }

    public static long elapsedRealtime() {
        nowMs += 50L;
        return nowMs;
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

    protected int sizeOf(K key, V value) {
        return 1;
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

    public final synchronized void evictAll() {
        map.clear();
    }
}
""",
    "android/content/res/ColorStateList.java": """package android.content.res;

public class ColorStateList {
    private final int defaultColor;

    public ColorStateList(int[][] states, int[] colors) {
        this.defaultColor = (colors != null && colors.length > 0) ? colors[0] : 0;
    }

    public static ColorStateList valueOf(int color) {
        return new ColorStateList(new int[0][0], new int[] {color});
    }

    public int getDefaultColor() {
        return defaultColor;
    }
}
""",
    "android/graphics/Color.java": """package android.graphics;

public class Color {
    public static final int TRANSPARENT = 0;
    public static final int BLACK = 0xff000000;
    public static final int WHITE = 0xffffffff;

    public static int alpha(int color) {
        return (color >>> 24) & 0xff;
    }

    public static int red(int color) {
        return (color >>> 16) & 0xff;
    }

    public static int green(int color) {
        return (color >>> 8) & 0xff;
    }

    public static int blue(int color) {
        return color & 0xff;
    }
}
""",
    "android/graphics/ColorFilter.java": """package android.graphics;

public class ColorFilter {}
""",
    "android/graphics/PixelFormat.java": """package android.graphics;

public class PixelFormat {
    public static final int TRANSLUCENT = -3;
}
""",
    "android/graphics/Rect.java": """package android.graphics;

public class Rect {
    public int left;
    public int top;
    public int right;
    public int bottom;

    public Rect() {}

    public Rect(int l, int t, int r, int b) {
        set(l, t, r, b);
    }

    public void set(int l, int t, int r, int b) {
        this.left = l;
        this.top = t;
        this.right = r;
        this.bottom = b;
    }
}
""",
    "android/graphics/Canvas.java": """package android.graphics;

public class Canvas {}
""",
    "android/graphics/drawable/Drawable.java": """package android.graphics.drawable;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Rect;

public abstract class Drawable {
    private final Rect bounds = new Rect();

    public Rect getBounds() {
        return bounds;
    }

    public void setBounds(int l, int t, int r, int b) {
        bounds.set(l, t, r, b);
    }

    public abstract void draw(Canvas canvas);

    public abstract void setAlpha(int alpha);

    public abstract void setColorFilter(ColorFilter colorFilter);

    public abstract int getOpacity();
}
""",
    "android/graphics/drawable/ColorDrawable.java": """package android.graphics.drawable;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.PixelFormat;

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

    @Override
    public void draw(Canvas canvas) {}

    @Override
    public void setAlpha(int alpha) {}

    @Override
    public void setColorFilter(ColorFilter colorFilter) {}

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
""",
    "android/graphics/drawable/GradientDrawable.java": """package android.graphics.drawable;

import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.PixelFormat;

public class GradientDrawable extends Drawable {
    public static final int RECTANGLE = 0;
    public static final int OVAL = 1;

    public enum Orientation {
        TOP_BOTTOM, TR_BL, RIGHT_LEFT, BR_TL, BOTTOM_TOP, BL_TR, LEFT_RIGHT, TL_BR
    }

    private int shape = RECTANGLE;
    private Integer color;
    private int[] colors;
    private ColorStateList colorStateList;

    public GradientDrawable() {}

    public GradientDrawable(Orientation orientation, int[] colors) {
        this.colors = colors == null ? null : colors.clone();
    }

    public void setShape(int shape) {
        this.shape = shape;
    }

    public int getShape() {
        return shape;
    }

    public void setColor(int argb) {
        this.color = Integer.valueOf(argb);
        this.colorStateList = ColorStateList.valueOf(argb);
        this.colors = null;
    }

    public void setColor(ColorStateList colorStateList) {
        this.colorStateList = colorStateList;
        this.color = colorStateList == null ? null : Integer.valueOf(colorStateList.getDefaultColor());
        this.colors = null;
    }

    public ColorStateList getColor() {
        return colorStateList;
    }

    public void setColors(int[] colors) {
        this.colors = colors == null ? null : colors.clone();
        this.colorStateList = null;
        this.color = null;
    }

    public int[] getColors() {
        return colors == null ? null : colors.clone();
    }

    public void setCornerRadius(float radius) {}

    public void setStroke(int width, int color) {}

    @Override
    public void draw(Canvas canvas) {}

    @Override
    public void setAlpha(int alpha) {}

    @Override
    public void setColorFilter(ColorFilter colorFilter) {}

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
""",
}


def main() -> int:
    with tempfile.TemporaryDirectory(prefix="tv-adversarial-danmu-artwork-issues-") as tmp:
        work_dir = Path(tmp)
        classes_dir = work_dir / "classes"
        runtime_cp = compile_real_android_sources(
            classes_dir=classes_dir,
            work_dir=work_dir,
            test_sources=[
                ROOT / "android-tv/tests/TvAdversarialDanmuArtworkIssuesChecks.java"
            ],
            extra_runtime_stubs=EXTRA_RUNTIME_STUBS,
        )
        # Place runtime stubs ahead of android.jar so pure-JVM execution does not hit "Stub!"
        stubs_dir = work_dir / "runtime-stubs-classes"
        ordered_cp = [str(classes_dir), str(stubs_dir)] + [
            str(p) for p in runtime_cp if p not in (classes_dir, stubs_dir)
        ]
        res = subprocess.run(
            [
                str(JDK / ("java" + SUFFIX)),
                "-Dfile.encoding=UTF-8",
                "-cp",
                os.pathsep.join(ordered_cp),
                "com.pilipala.marcomovie.TvAdversarialDanmuArtworkIssuesChecks",
            ],
            cwd=ROOT,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        if res.stdout:
            print(res.stdout.strip())
        if res.stderr:
            print(res.stderr.strip(), file=sys.stderr)
        return res.returncode


if __name__ == "__main__":
    raise SystemExit(main())
