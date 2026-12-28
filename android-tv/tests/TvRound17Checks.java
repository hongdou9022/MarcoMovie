package com.pilipala.marcomovie;

import android.animation.Animator;
import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Round 17 behavioral regression checks targeting Codex device-c1616771 findings:
 * 1. HomeAmbient deferred terminal draw state management (verified against real extracted
 *    shouldAnimate + advanceDrift + shouldDeferTerminalAmbientDraw in run_tv_round17_checks.py,
 *    plus source/state wiring assertions here).
 * 2. HeroCoverImageView & HeroCrossfadeDrawable linear time progress vs visual decelerate opacity:
 *    - Real PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f) calibrated against MiTV-ASTP0 probe.csv.
 *    - Android-faithful ValueAnimator whose getAnimatedFraction() applies its TimeInterpolator.
 *    - Real HeroCoverImageView + HeroCrossfadeDrawable executed end-to-end across full 360ms
 *      crossfade, shifted VSYNC phase, rapid switch cancellation, stale callback rejection,
 *      stopCrossfade / detach, and skipped-final-tick onAnimationEnd fallback.
 */
public final class TvRound17Checks {
    private static int passed = 0;

    private static void check(boolean cond, String label) {
        if (!cond) {
            throw new AssertionError("FAIL: " + label);
        }
        passed++;
        System.out.println("PASS: " + label);
    }

    private static void setClockMs(long nowMs) throws Exception {
        Field f = android.os.SystemClock.class.getDeclaredField("testNowMs");
        f.setAccessible(true);
        f.setLong(null, nowMs);
    }

    private static void setSdkInt(int sdkInt) throws Exception {
        Field f = android.os.Build.VERSION.class.getDeclaredField("SDK_INT");
        f.setAccessible(true);
        f.setInt(null, sdkInt);
    }

    private static ValueAnimator getActiveAnimator(HomeScreen.HeroCoverImageView view)
            throws Exception {
        Field f = HomeScreen.HeroCoverImageView.class.getDeclaredField("animator");
        f.setAccessible(true);
        return (ValueAnimator) f.get(view);
    }

    private static HomeScreen.HeroCrossfadeDrawable getCrossfade(HomeScreen.HeroCoverImageView view)
            throws Exception {
        Field f = HomeScreen.HeroCoverImageView.class.getDeclaredField("crossfade");
        f.setAccessible(true);
        return (HomeScreen.HeroCrossfadeDrawable) f.get(view);
    }

    private static void driveAnimatorTick(ValueAnimator anim, long clockMs, long elapsedMs)
            throws Exception {
        setClockMs(clockMs);
        anim.setCurrentPlayTime(elapsedMs);
    }

    private static void finishAnimatorDirectly(ValueAnimator anim, long clockMs) throws Exception {
        setClockMs(clockMs);
        Method m = ValueAnimator.class.getDeclaredMethod("testFireAnimationEndWithoutUpdate");
        m.setAccessible(true);
        m.invoke(anim);
    }

    private static void fireStaleUpdate(ValueAnimator anim, long clockMs, float rawFraction)
            throws Exception {
        setClockMs(clockMs);
        Method m = ValueAnimator.class.getDeclaredMethod("testFireStaleUpdate", float.class);
        m.setAccessible(true);
        m.invoke(anim, rawFraction);
    }

    private static void fireStaleEnd(ValueAnimator anim, long clockMs) throws Exception {
        setClockMs(clockMs);
        Method m = ValueAnimator.class.getDeclaredMethod("testFireStaleEnd");
        m.setAccessible(true);
        m.invoke(anim);
    }

    private static final class InvalidateCounter implements Drawable.Callback {
        int count = 0;

        @Override
        public void invalidateDrawable(Drawable who) {
            count++;
        }

        @Override
        public void scheduleDrawable(Drawable who, Runnable what, long when) {}

        @Override
        public void unscheduleDrawable(Drawable who, Runnable what) {}
    }

    public static void main(String[] args) throws Exception {
        setSdkInt(28);
        testDecelerateCurveMatchesDeviceProbeCsv();
        testAndroidFaithfulValueAnimatorReproducesOldTrap();
        testHeroCrossfadeDrawableSeparatesVisualAlphaFromTerminal();
        testRealHeroCoverImageViewFullTimelineAndSingleTerminalCommit();
        testRealHeroCoverImageViewShiftedPhaseDoesNotForceAt333ms();
        testRealHeroCoverImageViewCancelAndRapidSwitchRejectsStaleCallbacks();
        testRealHeroCoverImageViewStopDetachAndDirectEndFallback();
        testProductionSourceWiring();
        System.out.println("ALL ROUND 17 HERO CHECKS PASSED (" + passed + " checks)");
    }

    private static void testDecelerateCurveMatchesDeviceProbeCsv() {
        TimeInterpolator decel = MotionTokens.createDecelerateInterpolator();
        float at180 = decel.getInterpolation(180f / 360f);
        float at300 = decel.getInterpolation(300f / 360f);
        float at316 = decel.getInterpolation(316f / 360f);
        float at333 = decel.getInterpolation(333f / 360f);
        float at350 = decel.getInterpolation(350f / 360f);
        float at360 = decel.getInterpolation(1.0f);

        check(
                Math.abs(at180 - 0.9498909f) < 0.002f,
                "PathInterpolator(0.05,0.7,0.1,1.0) at 180ms matches device probe (~0.9499, got "
                        + at180
                        + ")");
        check(
                Math.abs(at300 - 0.99598837f) < 0.002f,
                "PathInterpolator at 300ms matches device probe (~0.9960, got " + at300 + ")");
        check(
                Math.abs(at316 - 0.997728f) < 0.002f,
                "PathInterpolator at 316ms matches device probe (~0.9977, got " + at316 + ")");
        check(
                at333 >= 0.999f && Math.abs(at333 - 0.9991924f) < 0.001f,
                "PathInterpolator at 333ms (linear=0.925) already exceeds 0.999f (~0.9992, got "
                        + at333
                        + ")");
        check(
                at350 >= 0.999f && Math.abs(at350 - 0.9997009f) < 0.001f,
                "PathInterpolator at 350ms (linear=0.972) matches device probe (~0.9997, got "
                        + at350
                        + ")");
        check(at360 == 1.0f, "PathInterpolator at 360ms reaches 1.0f exactly");
    }

    private static void testAndroidFaithfulValueAnimatorReproducesOldTrap() {
        // Verify our ValueAnimator runtime matches real Android: getAnimatedFraction() returns
        // the INTERPOLATED fraction, so attaching decelerate directly yields >=0.999f at 333ms.
        ValueAnimator buggyStyle = ValueAnimator.ofFloat(0f, 1f);
        buggyStyle.setDuration(HomeScreen.HERO_CROSSFADE_DURATION_MS);
        buggyStyle.setInterpolator(MotionTokens.createDecelerateInterpolator());
        buggyStyle.start();
        buggyStyle.setCurrentPlayTime(333L);
        check(
                buggyStyle.getAnimatedFraction() >= 0.999f,
                "Android-faithful ValueAnimator with decelerate interpolator returns interpolated getAnimatedFraction()>=0.999 at 333ms");

        ValueAnimator linearStyle = ValueAnimator.ofFloat(0f, 1f);
        linearStyle.setDuration(HomeScreen.HERO_CROSSFADE_DURATION_MS);
        linearStyle.setInterpolator(MotionTokens.createLinearInterpolator());
        linearStyle.start();
        linearStyle.setCurrentPlayTime(333L);
        float linearVal = (Float) linearStyle.getAnimatedValue();
        check(
                Math.abs(linearVal - (333f / 360f)) < 0.0005f && linearVal < 0.999f,
                "ValueAnimator with LinearInterpolator preserves true linear time 0.925 at 333ms");
    }

    private static void testHeroCrossfadeDrawableSeparatesVisualAlphaFromTerminal() {
        HomeScreen.HeroCrossfadeDrawable drawable = new HomeScreen.HeroCrossfadeDrawable();
        InvalidateCounter invalidates = new InvalidateCounter();
        drawable.setCallback(invalidates);

        Bitmap bmpA = Bitmap.createBitmap(128, 72, Bitmap.Config.ARGB_8888);
        Bitmap bmpB = Bitmap.createBitmap(128, 72, Bitmap.Config.ARGB_8888);

        drawable.snap(bmpA);
        check(
                drawable.isFinished() && drawable.prevBmp == null && drawable.currBmp == bmpA,
                "HeroCrossfadeDrawable.snap enters steady finished state");

        int beforeTransition = invalidates.count;
        drawable.transitionTo(bmpB);
        check(
                !drawable.isFinished()
                        && drawable.prevBmp == bmpA
                        && drawable.currBmp == bmpB
                        && drawable.progress == 0f
                        && invalidates.count == beforeTransition + 1,
                "HeroCrossfadeDrawable.transitionTo starts unfinished crossfade keeping prevBmp");

        // Mid-animation at 333ms: visualAlpha=0.9991924 >= 0.999f, terminal=false
        int before333 = invalidates.count;
        drawable.setProgress(0.9991924f, false);
        check(
                !drawable.isFinished()
                        && drawable.prevBmp == bmpA
                        && Math.abs(drawable.progress - 0.9991924f) < 0.0001f
                        && invalidates.count == before333 + 1,
                "Non-terminal setProgress(0.9991924, false) updates visual alpha without prematurely finishing or clearing prevBmp");

        // Another non-terminal tick at 350ms (same 255-byte alpha, delta < 0.002): no redundant
        // redraw, still unfinished
        int before350 = invalidates.count;
        drawable.setProgress(0.9997009f, false);
        check(
                !drawable.isFinished()
                        && drawable.prevBmp == bmpA
                        && invalidates.count == before350,
                "Non-terminal setProgress(0.9997009, false) does not finish early or emit redundant invalidate");

        // Terminal tick at 360ms: finishes ONCE and releases prevBmp
        int before360 = invalidates.count;
        drawable.setProgress(1.0f, true);
        check(
                drawable.isFinished()
                        && drawable.prevBmp == null
                        && drawable.progress == 1.0f
                        && invalidates.count == before360 + 1,
                "Terminal setProgress(1.0, true) commits once, marks finished, and clears prevBmp");

        // Repeated terminal / finishTransition / stale mid-progress calls must all be no-ops
        int afterFinish = invalidates.count;
        drawable.setProgress(1.0f, true);
        drawable.finishTransition();
        drawable.setProgress(0.5f, false);
        check(
                drawable.isFinished()
                        && drawable.prevBmp == null
                        && drawable.progress == 1.0f
                        && invalidates.count == afterFinish,
                "Finished HeroCrossfadeDrawable ignores duplicate terminal, finishTransition, and stale mid-progress updates");
    }

    private static void testRealHeroCoverImageViewFullTimelineAndSingleTerminalCommit()
            throws Exception {
        setClockMs(1000L);
        HomeAmbient.TvBackdropFramePacer pacer = new HomeAmbient.TvBackdropFramePacer();
        HomeScreen.HeroCoverImageView view =
                new HomeScreen.HeroCoverImageView((Context) null, false);
        view.setBackdropFramePacer(pacer);
        HomeScreen.HeroCrossfadeDrawable drawable = getCrossfade(view);
        InvalidateCounter invalidates = new InvalidateCounter();
        drawable.setCallback(invalidates);
        drawable.setBounds(new Rect(0, 0, 1280, 720));

        Bitmap bmp1 = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888);
        Bitmap bmp2 = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888);

        view.setImageBitmap(bmp1);
        check(drawable.isFinished() && drawable.currBmp == bmp1, "First Hero bitmap snaps cleanly");

        setClockMs(2000L);
        invalidates.count = 0;
        view.setImageBitmap(bmp2);
        ValueAnimator anim = getActiveAnimator(view);
        check(
                anim != null && anim.isRunning(),
                "Second Hero bitmap starts live crossfade animator");
        check(
                !drawable.isFinished() && drawable.prevBmp == bmp1 && drawable.currBmp == bmp2,
                "Crossfade starts with prevBmp=bmp1, currBmp=bmp2, unfinished");

        // Frame 0 draw stamps VSYNC pacer at t=2000ms
        Canvas canvas = new Canvas();
        drawable.draw(canvas);

        List<Long> drawTimes = new ArrayList<>();
        drawTimes.add(2000L);
        int invalidatesBefore333 = -1;
        int invalidatesAfter333 = -1;
        int invalidatesAfter350 = -1;
        int invalidatesAtTerminal = -1;

        for (int frame = 1; frame <= 22; frame++) {
            long elapsed = Math.round(frame * (1000.0 / 60.0));
            long now = 2000L + elapsed;
            int before = invalidates.count;
            if (frame == 20) invalidatesBefore333 = before;
            driveAnimatorTick(anim, now, Math.min(elapsed, HomeScreen.HERO_CROSSFADE_DURATION_MS));
            boolean drew = invalidates.count > before;
            if (drew) {
                long prevDraw = drawTimes.get(drawTimes.size() - 1);
                check(
                        now - prevDraw >= 30L,
                        "HeroCoverImageView frame "
                                + frame
                                + " (elapsed="
                                + elapsed
                                + "ms) obeys 30fps cadence (dt="
                                + (now - prevDraw)
                                + "ms)");
                drawTimes.add(now);
                drawable.draw(canvas);
            }
            if (frame == 20) {
                invalidatesAfter333 = invalidates.count;
                check(
                        drew
                                && drawable.progress >= 0.999f
                                && !drawable.isFinished()
                                && drawable.prevBmp == bmp1,
                        "At 333ms (linear=0.925), HeroCoverImageView applies decelerate alpha>=0.999 while keeping prevBmp and unfinished state");
            } else if (frame == 21) {
                invalidatesAfter350 = invalidates.count;
                check(
                        !drew && !drawable.isFinished() && drawable.prevBmp == bmp1,
                        "At 350ms (+17ms after 333ms), HeroCoverImageView does NOT force early terminal redraw");
            } else if (frame == 22) {
                invalidatesAtTerminal = invalidates.count;
                check(
                        drew
                                && drawable.isFinished()
                                && drawable.prevBmp == null
                                && drawable.progress == 1.0f
                                && !view.isCrossfading(),
                        "At 367ms (linear=1.0), HeroCoverImageView commits terminal frame ONCE, clears prevBmp, and stops animator");
            }
        }

        check(
                invalidatesAfter333 == invalidatesBefore333 + 1
                        && invalidatesAfter350 == invalidatesAfter333
                        && invalidatesAtTerminal == invalidatesAfter350 + 1,
                "Exact invalidate sequence across 333ms -> 350ms(skip) -> 367ms(single terminal commit)");

        // Extra stale tick/end after completion must do nothing
        int finalInvalidates = invalidates.count;
        fireStaleUpdate(anim, 2400L, 1.0f);
        fireStaleEnd(anim, 2400L);
        check(
                invalidates.count == finalInvalidates && drawable.isFinished(),
                "No duplicate terminal invalidate after animator completion");
    }

    private static void testRealHeroCoverImageViewShiftedPhaseDoesNotForceAt333ms()
            throws Exception {
        setClockMs(5000L);
        HomeAmbient.TvBackdropFramePacer pacer = new HomeAmbient.TvBackdropFramePacer();
        HomeScreen.HeroCoverImageView view =
                new HomeScreen.HeroCoverImageView((Context) null, false);
        view.setBackdropFramePacer(pacer);
        HomeScreen.HeroCrossfadeDrawable drawable = getCrossfade(view);
        InvalidateCounter invalidates = new InvalidateCounter();
        drawable.setCallback(invalidates);

        Bitmap bmp1 = Bitmap.createBitmap(128, 72, Bitmap.Config.ARGB_8888);
        Bitmap bmp2 = Bitmap.createBitmap(128, 72, Bitmap.Config.ARGB_8888);
        view.setImageBitmap(bmp1);

        setClockMs(6000L);
        view.setImageBitmap(bmp2);
        ValueAnimator anim = getActiveAnimator(view);

        // Suppose pacer drew at t=6316ms (316ms elapsed)
        pacer.recordSubmission(6316L);
        int before333 = invalidates.count;
        // At t=6333ms (+17ms, elapsed=333ms), decelerate visualAlpha~=0.9991924 >= 0.999f,
        // but linearProgress=0.925 < 0.999f -> MUST be blocked by 30ms pacer!
        driveAnimatorTick(anim, 6333L, 333L);
        check(
                invalidates.count == before333
                        && !drawable.isFinished()
                        && drawable.prevBmp == bmp1,
                "Shifted phase: 333ms (+17ms after 316ms) does NOT bypass pacer even though visualAlpha>=0.999");

        // At t=6350ms (+34ms after 316ms, elapsed=350ms), allowed by pacer as mid-animation draw
        // (still NOT terminal!)
        driveAnimatorTick(anim, 6350L, 350L);
        check(
                invalidates.count == before333 + 1
                        && drawable.progress >= 0.999f
                        && !drawable.isFinished()
                        && drawable.prevBmp == bmp1,
                "Shifted phase: 350ms updates visual alpha without prematurely finishing or releasing prevBmp");

        // At t=6360ms (elapsed=360ms, linear=1.0), terminal commits once and clears prevBmp
        int beforeEnd = invalidates.count;
        driveAnimatorTick(anim, 6360L, 360L);
        check(
                invalidates.count == beforeEnd + 1
                        && drawable.isFinished()
                        && drawable.prevBmp == null,
                "Shifted phase: 360ms linear end finishes once and clears prevBmp");
    }

    private static void testRealHeroCoverImageViewCancelAndRapidSwitchRejectsStaleCallbacks()
            throws Exception {
        setClockMs(9000L);
        HomeAmbient.TvBackdropFramePacer pacer = new HomeAmbient.TvBackdropFramePacer();
        HomeScreen.HeroCoverImageView view =
                new HomeScreen.HeroCoverImageView((Context) null, false);
        view.setBackdropFramePacer(pacer);
        HomeScreen.HeroCrossfadeDrawable drawable = getCrossfade(view);
        InvalidateCounter invalidates = new InvalidateCounter();
        drawable.setCallback(invalidates);

        Bitmap bmp1 = Bitmap.createBitmap(128, 72, Bitmap.Config.ARGB_8888);
        Bitmap bmp2 = Bitmap.createBitmap(128, 72, Bitmap.Config.ARGB_8888);
        Bitmap bmp3 = Bitmap.createBitmap(128, 72, Bitmap.Config.ARGB_8888);

        view.setImageBitmap(bmp1);
        setClockMs(10000L);
        view.setImageBitmap(bmp2);
        ValueAnimator anim1 = getActiveAnimator(view);
        driveAnimatorTick(anim1, 10180L, 180L);
        check(
                !drawable.isFinished() && drawable.currBmp == bmp2 && drawable.prevBmp == bmp1,
                "First crossfade bmp1->bmp2 active at 180ms");

        // Rapid switch to bmp3 cancels anim1 and starts anim2
        setClockMs(10200L);
        view.setImageBitmap(bmp3);
        ValueAnimator anim2 = getActiveAnimator(view);
        check(
                anim2 != null && anim2 != anim1 && !anim1.isRunning() && anim2.isRunning(),
                "Rapid switch cancels anim1 and starts fresh anim2");
        check(
                drawable.currBmp == bmp3
                        && drawable.prevBmp == bmp2
                        && !drawable.isFinished()
                        && drawable.progress == 0f,
                "Rapid switch transitions cleanly from bmp2 to bmp3 at progress=0");

        int afterSwitchInvalidates = invalidates.count;
        // Inject stale callbacks from cancelled anim1 (both mid-progress and terminal/end)
        fireStaleUpdate(anim1, 10250L, 0.75f);
        fireStaleUpdate(anim1, 10260L, 1.0f);
        fireStaleEnd(anim1, 10260L);
        check(
                invalidates.count == afterSwitchInvalidates
                        && drawable.currBmp == bmp3
                        && drawable.prevBmp == bmp2
                        && !drawable.isFinished()
                        && drawable.progress == 0f
                        && getActiveAnimator(view) == anim2,
                "Cancelled anim1 stale update/end callbacks NEVER overwrite or finish anim2");

        // Complete anim2 cleanly
        driveAnimatorTick(anim2, 10560L, 360L);
        check(
                drawable.isFinished()
                        && drawable.currBmp == bmp3
                        && drawable.prevBmp == null
                        && getActiveAnimator(view) == null,
                "anim2 completes cleanly with currBmp=bmp3 and prevBmp released");
    }

    private static void testRealHeroCoverImageViewStopDetachAndDirectEndFallback()
            throws Exception {
        setClockMs(20000L);
        HomeAmbient.TvBackdropFramePacer pacer = new HomeAmbient.TvBackdropFramePacer();
        HomeScreen.HeroCoverImageView view =
                new HomeScreen.HeroCoverImageView((Context) null, false);
        view.setBackdropFramePacer(pacer);
        HomeScreen.HeroCrossfadeDrawable drawable = getCrossfade(view);
        InvalidateCounter invalidates = new InvalidateCounter();
        drawable.setCallback(invalidates);

        Bitmap bmp1 = Bitmap.createBitmap(128, 72, Bitmap.Config.ARGB_8888);
        Bitmap bmp2 = Bitmap.createBitmap(128, 72, Bitmap.Config.ARGB_8888);
        Bitmap bmp3 = Bitmap.createBitmap(128, 72, Bitmap.Config.ARGB_8888);

        // 1. stopCrossfade() cancels animator, finishes once, ignores stale callbacks
        view.setImageBitmap(bmp1);
        setClockMs(21000L);
        view.setImageBitmap(bmp2);
        ValueAnimator anim = getActiveAnimator(view);
        int beforeStop = invalidates.count;
        view.stopCrossfade();
        check(
                drawable.isFinished()
                        && drawable.prevBmp == null
                        && getActiveAnimator(view) == null
                        && invalidates.count == beforeStop + 1,
                "stopCrossfade cancels animator and finishes drawable cleanly once");
        fireStaleUpdate(anim, 21100L, 0.5f);
        fireStaleEnd(anim, 21100L);
        check(
                invalidates.count == beforeStop + 1 && drawable.isFinished(),
                "Stale callbacks after stopCrossfade are ignored");

        // 2. Direct onAnimationEnd without 1.0f update tick (e.g. skipped final frame)
        setClockMs(22000L);
        view.setImageBitmap(bmp3);
        ValueAnimator anim2 = getActiveAnimator(view);
        driveAnimatorTick(anim2, 22180L, 180L);
        int beforeDirectEnd = invalidates.count;
        finishAnimatorDirectly(anim2, 22360L);
        check(
                drawable.isFinished()
                        && drawable.prevBmp == null
                        && getActiveAnimator(view) == null
                        && invalidates.count == beforeDirectEnd + 1,
                "onAnimationEnd fallback completes drawable once when final update tick is skipped");

        // 3. onDetachedFromWindow cancels active animator and finishes cleanly
        setClockMs(23000L);
        view.setImageBitmap(bmp1);
        ValueAnimator anim3 = getActiveAnimator(view);
        int beforeDetach = invalidates.count;
        view.onDetachedFromWindow();
        check(
                drawable.isFinished()
                        && drawable.prevBmp == null
                        && getActiveAnimator(view) == null
                        && invalidates.count == beforeDetach + 1,
                "onDetachedFromWindow cancels animator and finishes drawable cleanly");
        fireStaleUpdate(anim3, 23100L, 0.4f);
        check(
                invalidates.count == beforeDetach + 1 && drawable.isFinished(),
                "Stale callbacks after onDetachedFromWindow are ignored");
    }

    private static void testProductionSourceWiring() throws Exception {
        Path srcDir = Paths.get("android-tv/src/main/java/com/pilipala/marcomovie");
        String ambientSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("HomeAmbient.java")),
                        StandardCharsets.UTF_8);
        String homeSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("HomeScreen.java")),
                        StandardCharsets.UTF_8);

        check(
                ambientSrc.contains("return morphProgress < 1f || tvTerminalWaitTicks > 0;")
                        && ambientSrc.contains("stageNeedsFinalInvalidate")
                        && ambientSrc.contains("if (tvTerminalWaitTicks > 0)")
                        && ambientSrc.contains(
                                "if (morphProgress < 1f || tvTerminalWaitTicks > 0 || cachedPrevBitmap != null)"),
                "HomeAmbient wires pending-terminal continuation across shouldAnimate, pause/resume, trimMemory, and onDraw");

        check(
                homeSrc.contains("anim.setInterpolator(MotionTokens.createLinearInterpolator());")
                        && homeSrc.contains("MotionTokens.createDecelerateInterpolator()")
                        && homeSrc.contains("if (animCancelled[0] || animator != a) return;")
                        && homeSrc.contains("void setProgress(float visualAlpha, boolean terminal)")
                        && !homeSrc.contains("a.getAnimatedFraction()"),
                "HomeScreen separates LinearInterpolator time progress from decelerate visual alpha and removes interpolated getAnimatedFraction()");
    }
}
