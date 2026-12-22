#!/usr/bin/env python3
"""Run P0-A + P0-B TV fluency verification checks (TvP0FluencyChecks)."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, ensure_android_jar, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]

EXTRA_STUBS = {
    "android/text/TextUtils.java": """package android.text;

public class TextUtils {
    public static boolean isEmpty(CharSequence str) {
        return str == null || str.length() == 0;
    }

    public static boolean equals(CharSequence a, CharSequence b) {
        if (a == b) return true;
        if (a != null && b != null && a.length() == b.length()) {
            if (a instanceof String && b instanceof String) return a.equals(b);
            for (int i = 0; i < a.length(); i++) {
                if (a.charAt(i) != b.charAt(i)) return false;
            }
            return true;
        }
        return false;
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

    protected int sizeOf(K key, V value) {
        return 1;
    }

    public synchronized void trimToSize(int targetSize) {
        while (map.size() > targetSize && !map.isEmpty()) {
            Map.Entry<K, V> eldest = map.entrySet().iterator().next();
            map.remove(eldest.getKey());
        }
    }

    public final synchronized void evictAll() {
        map.clear();
    }
}
""",
    "android/graphics/Bitmap.java": """package android.graphics;

public final class Bitmap {
    public enum Config {
        ALPHA_8,
        RGB_565,
        ARGB_4444,
        ARGB_8888,
        RGBA_F16,
        HARDWARE
    }

    public static final int DENSITY_NONE = 0;

    private final int width;
    private final int height;
    private final Config config;
    private final int[] pixels;
    private boolean recycled;
    public int getPixelsCalls;
    private int density;

    private Bitmap(int width, int height, Config config, int fillColor) {
        this.width = width;
        this.height = height;
        this.config = config == null ? Config.ARGB_8888 : config;
        this.pixels = new int[Math.max(1, width * height)];
        java.util.Arrays.fill(this.pixels, fillColor);
    }

    public static Bitmap createBitmap(int width, int height, Config config) {
        return new Bitmap(width, height, config, 0xff224466);
    }

    public static Bitmap createScaledBitmap(Bitmap src, int dstWidth, int dstHeight, boolean filter) {
        int fill = (src != null && src.pixels.length > 0) ? src.pixels[0] : 0xff224466;
        if (src != null) src.getPixelsCalls++;
        return new Bitmap(dstWidth, dstHeight, src == null ? Config.ARGB_8888 : src.config, fill);
    }

    public int getPixel(int x, int y) {
        getPixelsCalls++;
        return pixels[0];
    }

    public void getPixels(int[] dst, int offset, int stride, int x, int y, int w, int h) {
        getPixelsCalls++;
        for (int row = 0; row < h; row++) {
            for (int col = 0; col < w; col++) {
                int idx = offset + row * stride + col;
                if (idx >= 0 && idx < dst.length) {
                    dst[idx] = pixels[0];
                }
            }
        }
    }

    public int getWidth() { return width; }
    public int getHeight() { return height; }
    public Config getConfig() { return config; }
    public boolean isRecycled() { return recycled; }
    public void recycle() { recycled = true; }
    public void setDensity(int d) { density = d; }
    public int getDensity() { return density; }
}
""",
    "android/graphics/BitmapFactory.java": """package android.graphics;

public class BitmapFactory {
    public static int decodeCalls;
    public static int lastDecodedWidth;
    public static int lastDecodedHeight;
    public static int mockSourceWidth = 3840;
    public static int mockSourceHeight = 2160;

    public static void resetCounters() {
        decodeCalls = 0;
        lastDecodedWidth = 0;
        lastDecodedHeight = 0;
    }

    public static class Options {
        public boolean inJustDecodeBounds;
        public int outWidth;
        public int outHeight;
        public int inSampleSize = 1;
        public boolean inScaled;
        public int inDensity;
        public int inTargetDensity;
        public Bitmap.Config inPreferredConfig;
    }

    public static Bitmap decodeByteArray(byte[] data, int offset, int length, Options opts) {
        if (data == null || length <= 0) return null;
        if (opts != null && opts.inJustDecodeBounds) {
            opts.outWidth = mockSourceWidth;
            opts.outHeight = mockSourceHeight;
            return null;
        }
        decodeCalls++;
        int sample = (opts == null || opts.inSampleSize < 1) ? 1 : opts.inSampleSize;
        int w = Math.max(1, 1 + (mockSourceWidth - 1) / sample);
        int h = Math.max(1, 1 + (mockSourceHeight - 1) / sample);
        if (opts != null && opts.inScaled && opts.inDensity > 0 && opts.inTargetDensity > 0) {
            w = Math.max(1, Math.round(w * (opts.inTargetDensity / (float) opts.inDensity)));
            h = Math.max(1, Math.round(h * (opts.inTargetDensity / (float) opts.inDensity)));
        }
        lastDecodedWidth = w;
        lastDecodedHeight = h;
        return Bitmap.createBitmap(
                w,
                h,
                opts != null && opts.inPreferredConfig != null
                        ? opts.inPreferredConfig
                        : Bitmap.Config.ARGB_8888);
    }
}
""",
    "android/graphics/Color.java": """package android.graphics;

public class Color {
    public static int red(int color) { return (color >> 16) & 0xff; }
    public static int green(int color) { return (color >> 8) & 0xff; }
    public static int blue(int color) { return color & 0xff; }
    public static int alpha(int color) { return (color >>> 24) & 0xff; }
    public static int rgb(int r, int g, int b) {
        return (0xff << 24) | ((r & 0xff) << 16) | ((g & 0xff) << 8) | (b & 0xff);
    }
    public static int argb(int a, int r, int g, int b) {
        return ((a & 0xff) << 24) | ((r & 0xff) << 16) | ((g & 0xff) << 8) | (b & 0xff);
    }
    public static void colorToHSV(int color, float[] hsv) {
        float r = red(color) / 255f;
        float g = green(color) / 255f;
        float b = blue(color) / 255f;
        float max = Math.max(r, Math.max(g, b));
        float min = Math.min(r, Math.min(g, b));
        float delta = max - min;
        float h = 0f;
        if (delta > 0f) {
            if (max == r) h = 60f * (((g - b) / delta) % 6f);
            else if (max == g) h = 60f * (((b - r) / delta) + 2f);
            else h = 60f * (((r - g) / delta) + 4f);
            if (h < 0f) h += 360f;
        }
        hsv[0] = h;
        hsv[1] = max == 0f ? 0f : delta / max;
        hsv[2] = max;
    }
    public static int HSVToColor(float[] hsv) {
        float h = hsv[0];
        float s = hsv[1];
        float v = hsv[2];
        float c = v * s;
        float x = c * (1f - Math.abs((h / 60f) % 2f - 1f));
        float m = v - c;
        float r = 0, g = 0, b = 0;
        if (h < 60f) { r = c; g = x; }
        else if (h < 120f) { r = x; g = c; }
        else if (h < 180f) { g = c; b = x; }
        else if (h < 240f) { g = x; b = c; }
        else if (h < 300f) { r = x; b = c; }
        else { r = c; b = x; }
        return rgb(Math.round((r + m) * 255f), Math.round((g + m) * 255f), Math.round((b + m) * 255f));
    }
}
""",
}


def main():
    jdk = resolve_jdk_bin()
    with tempfile.TemporaryDirectory(prefix="tv-p0-fluency-") as tmp:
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
            test_sources=[ROOT / "android-tv/tests/TvP0FluencyChecks.java"],
        )
        run_cp = os.pathsep.join([str(stub_classes)] + [str(p) for p in cp])
        java = str(jdk / ("java" + SUFFIX))
        subprocess.run(
            [
                java,
                "-Dfile.encoding=UTF-8",
                "-cp",
                run_cp,
                "com.cloud.movie.tv.TvP0FluencyChecks",
            ],
            cwd=ROOT,
            check=True,
        )


if __name__ == "__main__":
    main()
