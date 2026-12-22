#!/usr/bin/env python3
"""Permanent offline regression for Round 17 Android TV fixes (Codex device-c1616771):
1. HomeAmbient deferred terminal draw state machine (extracted verbatim from HomeAmbient.java,
   exercising real shouldAnimate + advanceDrift + shouldDeferTerminalAmbientDraw + isMorphing):
   - 33ms control immediate completion
   - 17ms deferral completing cleanly on next VSYNC (1 invalidate, prevReleased=true, waitTicks=0)
   - Consecutive deferrals completing within the 2-tick cap
   - Pause/resume (stagePaused / navigationPaused / visibility / detached / reduced / strength=0)
   - Rapid transition switch while a terminal draw is pending
2. HomeScreen HeroCoverImageView & HeroCrossfadeDrawable linear time vs visual decelerate curve:
   - Real PathInterpolator(0.05, 0.7, 0.1, 1.0) verified against MiTV-ASTP0 probe.csv
   - Android-faithful ValueAnimator where getAnimatedFraction() applies TimeInterpolator
   - Real HeroCoverImageView + HeroCrossfadeDrawable timeline, shifted phase, rapid cancel/switch,
     stale callback rejection, stopCrossfade/detach, and skipped-final-tick fallback
"""
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
HOME_AMBIENT_PATH = ROOT / "android-tv/src/main/java/com/cloud/movie/tv/HomeAmbient.java"


def extract_method(source: str, signature_prefix: str) -> str:
    start = source.index(signature_prefix)
    end = source.index("\n    }", start) + 6
    return source[start:end]


def run_home_ambient_state_machine_checks(jdk_bin: Path, work_dir: Path) -> None:
    src = HOME_AMBIENT_PATH.read_text(encoding="utf-8")
    extracted = [
        extract_method(src, "static final class TvBackdropFramePacer"),
        extract_method(src, "static boolean shouldDeferTerminalAmbientDraw"),
        extract_method(src, "boolean isMorphing()"),
        extract_method(src, "private boolean advanceDrift"),
        extract_method(src, "private boolean shouldAnimate"),
        extract_method(src, "private static float cubicEaseOut"),
        re.search(r"static final float MORPH_SECONDS = [^;]+;", src).group(0),
    ]

    probe_java = (
        """public class HomeAmbientTerminalStateChecks {
    static long now;
    static int passed = 0;

    static void check(boolean cond, String label) {
        if (!cond) throw new AssertionError("FAIL: " + label);
        passed++;
        System.out.println("PASS: " + label);
    }

    static class View {
        static final int VISIBLE = 0;
        static final int INVISIBLE = 4;
        static final int GONE = 8;
    }

    static class android {
        static class os {
            static class Build {
                static class VERSION {
                    static int SDK_INT = 28;
                }
            }
            static class SystemClock {
                static long uptimeMillis() {
                    return now;
                }
            }
        }
    }

    static class FakeActivity {
        boolean reduced = false;
        Object root;
        boolean isTvDevice() {
            return true;
        }
    }

    static class com {
        static class pilipala {
            static class glass {
                static class GlassworkSurface {
                    static void invalidateBackdrop(Object o) {}
                }
            }
        }
    }

    FakeActivity a = new FakeActivity();
    boolean loopRunning = true;
    boolean stagePaused = false;
    boolean navigationPaused = false;
    boolean attached = true;
    int visibility = View.VISIBLE;
    int windowVisibility = View.VISIBLE;
    boolean shadersDirty = false;
    int curLeft, curRight, curMid, startLeft, startRight, startMid, left, right, targetMid;
    int draws = 0;
    int tvTerminalWaitTicks = 0;
    float morphProgress = 0.99f;
    float frameAccum = 0f;
    float strength = 1f;
    float phase = 0f;
    Object cachedPrevBitmap = new Object();
    TvBackdropFramePacer backdropFramePacer = new TvBackdropFramePacer();

    int mix(int x, int y, float t) {
        return y;
    }

    boolean isAttachedToWindow() {
        return attached;
    }

    int getVisibility() {
        return visibility;
    }

    int getWindowVisibility() {
        return windowVisibility;
    }

    void invalidate() {
        draws++;
    }

    // EXTRACTED_METHODS

    private static HomeAmbientTerminalStateChecks freshNearEnd(long lastDrawMs) {
        HomeAmbientTerminalStateChecks p = new HomeAmbientTerminalStateChecks();
        p.backdropFramePacer.recordSubmission(lastDrawMs);
        return p;
    }

    public static void main(String[] args) {
        // 1. Control: 33ms after previous draw completes immediately once
        {
            HomeAmbientTerminalStateChecks p = freshNearEnd(100L);
            now = 133L;
            boolean keep1 = p.advanceDrift(0.017f);
            check(
                    !keep1
                            && !p.loopRunning
                            && p.morphProgress == 1f
                            && p.tvTerminalWaitTicks == 0
                            && p.draws == 1
                            && p.cachedPrevBitmap == null
                            && !p.isMorphing(),
                    "HomeAmbient lag=33ms completes terminal draw once, clears prevBitmap, and stops loop");
            now = 150L;
            boolean keep2 = p.advanceDrift(0.017f);
            check(!keep2 && p.draws == 1, "HomeAmbient extra tick after completion is a no-op");
        }

        // 2. Single 17ms deferral -> completes cleanly on next aligned VSYNC
        {
            HomeAmbientTerminalStateChecks p = freshNearEnd(100L);
            now = 117L;
            boolean keep1 = p.advanceDrift(0.017f);
            check(
                    keep1
                            && p.loopRunning
                            && p.morphProgress == 1f
                            && p.tvTerminalWaitTicks == 1
                            && p.draws == 0
                            && p.cachedPrevBitmap != null
                            && p.isMorphing()
                            && p.shouldAnimate(),
                    "HomeAmbient lag=17ms defers terminal draw and keeps shouldAnimate()=true");

            now = 134L;
            boolean keep2 = p.advanceDrift(0.017f);
            check(
                    !keep2
                            && !p.loopRunning
                            && p.morphProgress == 1f
                            && p.tvTerminalWaitTicks == 0
                            && p.draws == 1
                            && p.cachedPrevBitmap == null
                            && !p.isMorphing()
                            && !p.shouldAnimate(),
                    "HomeAmbient lag=17ms commits deferred terminal draw on tick 2, releases prevBitmap, and stops idling");

            now = 151L;
            boolean keep3 = p.advanceDrift(0.017f);
            check(!keep3 && p.draws == 1, "HomeAmbient submits deferred terminal draw exactly once");
        }

        // 3. Consecutive deferrals (2 ticks) -> bounded completion on tick 3
        {
            HomeAmbientTerminalStateChecks p = freshNearEnd(100L);
            now = 117L;
            boolean keep1 = p.advanceDrift(0.017f);
            check(keep1 && p.tvTerminalWaitTicks == 1 && p.draws == 0, "Consecutive deferral tick 1 waits");

            // Another backdrop draw resets pacer at t=120ms so t=134ms is still <30ms
            p.backdropFramePacer.recordSubmission(120L);
            now = 134L;
            boolean keep2 = p.advanceDrift(0.017f);
            check(
                    keep2 && p.tvTerminalWaitTicks == 2 && p.draws == 0 && p.cachedPrevBitmap != null,
                    "Consecutive deferral tick 2 defers again while keeping prevBitmap");

            // Even if pacer was refreshed at t=140ms, waitedTicks==2 guarantees bounded completion
            p.backdropFramePacer.recordSubmission(140L);
            now = 151L;
            boolean keep3 = p.advanceDrift(0.017f);
            check(
                    !keep3
                            && !p.loopRunning
                            && p.tvTerminalWaitTicks == 0
                            && p.draws == 1
                            && p.cachedPrevBitmap == null,
                    "Consecutive deferral tick 3 hits wait cap, commits terminal draw once, and clears prevBitmap");
        }

        // 4. Pause & resume while terminal draw is pending (must obey stagePaused/navigationPaused/visibility/detach)
        {
            HomeAmbientTerminalStateChecks p = freshNearEnd(100L);
            now = 117L;
            check(p.advanceDrift(0.017f) && p.tvTerminalWaitTicks == 1 && p.draws == 0, "Setup pending terminal draw before pause");

            p.stagePaused = true;
            check(!p.shouldAnimate(), "Paused stage disables shouldAnimate even when terminal draw is pending");
            now = 134L;
            boolean pausedKeep = p.advanceDrift(0.017f);
            check(!pausedKeep && !p.loopRunning && p.draws == 0, "Paused stage stops loop without drawing");

            p.stagePaused = false;
            p.navigationPaused = true;
            check(!p.shouldAnimate(), "navigationPaused disables shouldAnimate while terminal draw pending");
            p.navigationPaused = false;
            p.visibility = View.INVISIBLE;
            check(!p.shouldAnimate(), "Invisible view disables shouldAnimate while terminal draw pending");
            p.visibility = View.VISIBLE;
            p.attached = false;
            check(!p.shouldAnimate(), "Detached view disables shouldAnimate while terminal draw pending");
            p.attached = true;

            check(p.shouldAnimate(), "Resumed visible attached view re-enables shouldAnimate for pending terminal draw");
            p.loopRunning = true;
            now = 151L;
            boolean resumeKeep = p.advanceDrift(0.017f);
            check(
                    !resumeKeep
                            && !p.loopRunning
                            && p.tvTerminalWaitTicks == 0
                            && p.draws == 1
                            && p.cachedPrevBitmap == null,
                    "Resumed view commits pending terminal draw once, clears prevBitmap, and stops loop");
        }

        // 5. Reduced-motion / zero-strength clears pending terminal state cleanly
        {
            HomeAmbientTerminalStateChecks p = freshNearEnd(100L);
            now = 117L;
            check(p.advanceDrift(0.017f) && p.tvTerminalWaitTicks == 1, "Setup pending terminal draw before reduced motion");
            p.a.reduced = true;
            now = 134L;
            boolean keep = p.advanceDrift(0.017f);
            check(
                    !keep && p.tvTerminalWaitTicks == 0 && p.cachedPrevBitmap == null && p.draws == 0,
                    "Reduced motion clears pending terminal waitTicks and prevBitmap without drawing");
        }

        // 6. Rapid switch starts new morph while previous terminal draw was pending
        {
            HomeAmbientTerminalStateChecks p = freshNearEnd(100L);
            now = 117L;
            check(p.advanceDrift(0.017f) && p.tvTerminalWaitTicks == 1 && p.draws == 0, "Transition 1 deferred at t=117");

            // New transition starts before tick 2 (mirrors HomeAmbient.transition / async callback)
            p.tvTerminalWaitTicks = 0;
            p.morphProgress = 0f;
            p.cachedPrevBitmap = new Object();
            p.loopRunning = true;

            int ticks = 0;
            long t = 134L;
            boolean running = true;
            while (running && ticks < 40) {
                now = t;
                running = p.advanceDrift(0.017f);
                t += 17L;
                ticks++;
            }
            check(
                    !running
                            && !p.loopRunning
                            && p.morphProgress == 1f
                            && p.tvTerminalWaitTicks == 0
                            && p.cachedPrevBitmap == null
                            && p.draws >= 10,
                    "Rapid switch after deferred terminal draw morphs cleanly and commits final draw once (draws="
                            + p.draws
                            + ")");
            int finalDraws = p.draws;
            now = t + 17L;
            check(!p.advanceDrift(0.017f) && p.draws == finalDraws, "No trailing draw after rapid switch finishes");
        }

        System.out.println("ALL ROUND 17 HOMEAMBIENT STATE CHECKS PASSED (" + passed + " checks)");
    }
}
"""
        .replace("// EXTRACTED_METHODS", "\n".join(extracted))
    )

    probe_dir = work_dir / "ambient-probe"
    probe_dir.mkdir(parents=True, exist_ok=True)
    probe_file = probe_dir / "HomeAmbientTerminalStateChecks.java"
    probe_file.write_text(probe_java, encoding="utf-8")
    subprocess.run(
        [str(jdk_bin / ("javac" + SUFFIX)), "-encoding", "UTF-8", str(probe_file)],
        check=True,
    )
    subprocess.run(
        [
            str(jdk_bin / ("java" + SUFFIX)),
            "-Dfile.encoding=UTF-8",
            "-cp",
            str(probe_dir),
            "HomeAmbientTerminalStateChecks",
        ],
        check=True,
    )


HERO_RUNTIME_STUBS = {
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
    "android/animation/TimeInterpolator.java": """package android.animation;
public interface TimeInterpolator {
    float getInterpolation(float input);
}
""",
    "android/view/animation/Interpolator.java": """package android.view.animation;
import android.animation.TimeInterpolator;
public interface Interpolator extends TimeInterpolator {}
""",
    "android/view/animation/LinearInterpolator.java": """package android.view.animation;
public class LinearInterpolator implements Interpolator {
    @Override
    public float getInterpolation(float input) {
        return input;
    }
}
""",
    "android/view/animation/PathInterpolator.java": """package android.view.animation;
public class PathInterpolator implements Interpolator {
    private final float x1, y1, x2, y2;

    public PathInterpolator(float controlX1, float controlY1, float controlX2, float controlY2) {
        this.x1 = controlX1;
        this.y1 = controlY1;
        this.x2 = controlX2;
        this.y2 = controlY2;
    }

    @Override
    public float getInterpolation(float t) {
        if (t <= 0f) return 0f;
        if (t >= 1f) return 1f;
        double lo = 0.0;
        double hi = 1.0;
        for (int i = 0; i < 40; i++) {
            double mid = 0.5 * (lo + hi);
            double inv = 1.0 - mid;
            double x = 3.0 * inv * inv * mid * x1 + 3.0 * inv * mid * mid * x2 + mid * mid * mid;
            if (x < t) lo = mid;
            else hi = mid;
        }
        double u = 0.5 * (lo + hi);
        double inv = 1.0 - u;
        return (float) (3.0 * inv * inv * u * y1 + 3.0 * inv * u * u * y2 + u * u * u);
    }
}
""",
    "android/animation/Animator.java": """package android.animation;
import java.util.ArrayList;
import java.util.List;
public abstract class Animator {
    public interface AnimatorListener {
        void onAnimationStart(Animator animation);
        void onAnimationEnd(Animator animation);
        void onAnimationCancel(Animator animation);
        void onAnimationRepeat(Animator animation);
    }

    protected final List<AnimatorListener> listeners = new ArrayList<>();
    protected boolean running = false;

    public void addListener(AnimatorListener listener) {
        if (listener != null) listeners.add(listener);
    }

    public boolean isRunning() { return running; }
    public abstract void start();
    public abstract void cancel();
}
""",
    "android/animation/AnimatorListenerAdapter.java": """package android.animation;
public abstract class AnimatorListenerAdapter implements Animator.AnimatorListener {
    @Override public void onAnimationStart(Animator animation) {}
    @Override public void onAnimationEnd(Animator animation) {}
    @Override public void onAnimationCancel(Animator animation) {}
    @Override public void onAnimationRepeat(Animator animation) {}
}
""",
    "android/animation/ValueAnimator.java": """package android.animation;
import android.view.animation.LinearInterpolator;
import java.util.ArrayList;
import java.util.List;

/**
 * Android-faithful ValueAnimator stub: getAnimatedFraction() returns the INTERPOLATED fraction
 * produced by the attached TimeInterpolator, matching Android framework behavior.
 */
public class ValueAnimator extends Animator {
    public interface AnimatorUpdateListener {
        void onAnimationUpdate(ValueAnimator animation);
    }

    private final List<AnimatorUpdateListener> updateListeners = new ArrayList<>();
    private final float startVal;
    private final float endVal;
    private long durationMs = 300L;
    private TimeInterpolator interpolator = new LinearInterpolator();
    private float animatedFraction = 0f;
    private float animatedValue = 0f;

    private ValueAnimator(float startVal, float endVal) {
        this.startVal = startVal;
        this.endVal = endVal;
        this.animatedValue = startVal;
    }

    public static ValueAnimator ofFloat(float... values) {
        float s = values.length > 0 ? values[0] : 0f;
        float e = values.length > 1 ? values[values.length - 1] : s;
        return new ValueAnimator(s, e);
    }

    public ValueAnimator setDuration(long duration) {
        this.durationMs = Math.max(0L, duration);
        return this;
    }

    public void setInterpolator(TimeInterpolator value) {
        this.interpolator = value != null ? value : new LinearInterpolator();
    }

    public void addUpdateListener(AnimatorUpdateListener listener) {
        if (listener != null) updateListeners.add(listener);
    }

    public Object getAnimatedValue() {
        return animatedValue;
    }

    public float getAnimatedFraction() {
        return animatedFraction;
    }

    @Override
    public void start() {
        running = true;
        for (AnimatorListener l : new ArrayList<>(listeners)) {
            l.onAnimationStart(this);
        }
    }

    @Override
    public void cancel() {
        if (!running) return;
        running = false;
        for (AnimatorListener l : new ArrayList<>(listeners)) {
            l.onAnimationCancel(this);
        }
        for (AnimatorListener l : new ArrayList<>(listeners)) {
            l.onAnimationEnd(this);
        }
    }

    public void setCurrentPlayTime(long playTime) {
        float raw = durationMs <= 0L ? 1f : Math.max(0f, Math.min(1f, playTime / (float) durationMs));
        animatedFraction = interpolator.getInterpolation(raw);
        animatedValue = startVal + (endVal - startVal) * animatedFraction;
        for (AnimatorUpdateListener u : new ArrayList<>(updateListeners)) {
            u.onAnimationUpdate(this);
        }
        if (running && playTime >= durationMs) {
            running = false;
            for (AnimatorListener l : new ArrayList<>(listeners)) {
                l.onAnimationEnd(this);
            }
        }
    }

    public void testFireAnimationEndWithoutUpdate() {
        running = false;
        for (AnimatorListener l : new ArrayList<>(listeners)) {
            l.onAnimationEnd(this);
        }
    }

    public void testFireStaleUpdate(float rawFraction) {
        animatedFraction = interpolator.getInterpolation(rawFraction);
        animatedValue = startVal + (endVal - startVal) * animatedFraction;
        for (AnimatorUpdateListener u : new ArrayList<>(updateListeners)) {
            u.onAnimationUpdate(this);
        }
    }

    public void testFireStaleEnd() {
        for (AnimatorListener l : new ArrayList<>(listeners)) {
            l.onAnimationEnd(this);
        }
    }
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
    public Paint() {}
    public Paint(int flags) {}
    public Xfermode setXfermode(Xfermode xfermode) { return xfermode; }
    public ColorFilter setColorFilter(ColorFilter filter) { return filter; }
    public void setAlpha(int a) { this.alpha = a; }
    public int getAlpha() { return alpha; }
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
    public int save() { return 0; }
    public boolean clipRect(Rect rect) { return true; }
    public void drawBitmap(Bitmap bitmap, Rect src, RectF dst, Paint paint) { drawBitmapCalls++; }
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
    "android/view/ViewPropertyAnimator.java": """package android.view;
public class ViewPropertyAnimator {
    public void cancel() {}
    public ViewPropertyAnimator alpha(float value) { return this; }
    public ViewPropertyAnimator setDuration(long duration) { return this; }
    public void start() {}
}
""",
    "android/view/View.java": """package android.view;
import android.content.Context;
import android.graphics.drawable.Drawable;

public class View {
    public static final int VISIBLE = 0;
    public static final int INVISIBLE = 4;
    public static final int GONE = 8;
    private float alpha = 1f;
    private boolean shown = true;
    private boolean attached = true;
    private final ViewPropertyAnimator propAnim = new ViewPropertyAnimator();

    public View(Context context) {}
    public void setBackground(Drawable background) {}
    public float getAlpha() { return alpha; }
    public void setAlpha(float a) { this.alpha = a; }
    public boolean isShown() { return shown; }
    public boolean isAttachedToWindow() { return attached; }
    public ViewPropertyAnimator animate() { return propAnim; }
    protected void onDetachedFromWindow() { attached = false; }
}
""",
    "android/widget/ImageView.java": """package android.widget;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.view.View;

public class ImageView extends View {
    public enum ScaleType { CENTER_CROP, FIT_CENTER }
    private Drawable drawable;

    public ImageView(Context context) { super(context); }
    public void setScaleType(ScaleType scaleType) {}
    public void setImageDrawable(Drawable d) { this.drawable = d; }
    public Drawable getDrawable() { return drawable; }
    public void setImageBitmap(Bitmap bm) {}
}
""",
}


def main() -> None:
    jdk_bin = resolve_jdk_bin()
    with tempfile.TemporaryDirectory(prefix="tv-round17-") as tmp:
        work = Path(tmp)
        run_home_ambient_state_machine_checks(jdk_bin, work)

        classes = work / "classes"
        cp = compile_real_android_sources(
            classes_dir=classes,
            work_dir=work,
            test_sources=[ROOT / "android-tv/tests/TvRound17Checks.java"],
            extra_runtime_stubs=HERO_RUNTIME_STUBS,
        )
        run_cp = os.pathsep.join(str(p) for p in cp)
        subprocess.run(
            [
                str(jdk_bin / ("java" + SUFFIX)),
                "-Dfile.encoding=UTF-8",
                "-cp",
                run_cp,
                "com.cloud.movie.tv.TvRound17Checks",
            ],
            cwd=str(ROOT),
            check=True,
        )


if __name__ == "__main__":
    main()
