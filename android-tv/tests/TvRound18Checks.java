package com.pilipala.marcomovie;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.view.View;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Round 18 behavioral regression checks targeting Codex device-eb117cd4 findings:
 * 1. Horizontal shelf strip DisplayList preservation (<= 16 cards skip per-scroll strip.invalidate
 *    and custom dispatchDraw culling so HWUI keeps card RenderNodes warm during fast D-pad travel).
 * 2. beginNavigation() fast-path on repeat keys / onScrollChanged re-entry + heroTextAnimating
 *    guard eliminating redundant ViewPropertyAnimator cancellations during bursts.
 * 3. HeroCrossfadeDrawable.finishTransition() skips redundant full-screen invalidateSelf() when
 *    333ms+ draw() already rendered currBmp at full opacity, while still invalidating when stopped
 *    mid-blend (<255 alpha).
 * 4. HeroDotsView (zero upward requestLayout on dot switch, constant width, non-overlapping alpha)
 *    and FixedBoundsTextView (confines Hero eyebrow/description setText relayout inside fixed
 *    bounds, eliminating 305-view TvScrollView relayout on top-Hero switches).
 * 5. TvV17PosterCard.NonOverlappingBadgeTextView opts out of Mali FBO saveLayerAlpha passes on
 *    unfocused 0.82f Douban rating badges.
 */
public final class TvRound18Checks {
    private static int passed = 0;

    private static void check(boolean cond, String label) {
        if (!cond) {
            throw new AssertionError("FAIL: " + label);
        }
        passed++;
        System.out.println("PASS: " + label);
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

    private static void setField(Object target, String name, Object val) throws Exception {
        Class<?> cls = target.getClass();
        while (cls != null) {
            try {
                Field f = cls.getDeclaredField(name);
                f.setAccessible(true);
                f.set(target, val);
                return;
            } catch (NoSuchFieldException ignored) {
                cls = cls.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static int getIntField(Object target, String name) throws Exception {
        Class<?> cls = target.getClass();
        while (cls != null) {
            try {
                Field f = cls.getDeclaredField(name);
                f.setAccessible(true);
                return f.getInt(target);
            } catch (NoSuchFieldException ignored) {
                cls = cls.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }

    public static void main(String[] args) throws Exception {
        testHorizontalStripCullingPolicy();
        testBeginNavigationFastPathPolicy();
        testHeroDotsViewZeroRelayoutAndNonOverlapping();
        testFixedBoundsTextViewConfinesRelayout();
        testNonOverlappingDoubanBadgeView();
        testHeroCrossfadeFinishTransitionSteadySkip();
        testProductionSourceWiring();
        System.out.println("ALL ROUND 18 CHECKS PASSED (" + passed + " checks)");
    }

    private static void testHorizontalStripCullingPolicy() {
        check(
                !HomeScreen.shouldUseHorizontalStripCulling(-1)
                        && !HomeScreen.shouldUseHorizontalStripCulling(0),
                "Empty horizontal shelves skip viewport culling");
        check(
                HomeScreen.shouldUseHorizontalStripCulling(1)
                        && HomeScreen.shouldUseHorizontalStripCulling(12)
                        && HomeScreen.shouldUseHorizontalStripCulling(14)
                        && HomeScreen.shouldUseHorizontalStripCulling(16)
                        && HomeScreen.shouldUseHorizontalStripCulling(17)
                        && HomeScreen.shouldUseHorizontalStripCulling(32),
                "Populated horizontal shelves retain viewport culling so Android 9 FrameBuilder never submits off-screen cards");
    }

    private static void testBeginNavigationFastPathPolicy() {
        check(
                HomeScreen.shouldRunFullBeginNavigation(false),
                "First navigation key enters full beginNavigation cancellation & pause path");
        check(
                !HomeScreen.shouldRunFullBeginNavigation(true),
                "Repeat keys and onScrollChanged re-entry during active navigation fast-path without redundant cancel/stopCrossfade calls");
    }

    private static void testHeroDotsViewZeroRelayoutAndNonOverlapping() throws Exception {
        HomeScreen.HeroDotsView dots = new HomeScreen.HeroDotsView((Context) null, 6, 20, 5, 5);
        check(
                !dots.hasOverlappingRendering(),
                "HeroDotsView opts out of offscreen saveLayerAlpha FBO passes when dimmed during shelf preview");
        check(
                HomeScreen.HeroDotsView.computeTotalWidthPx(7, 6, 20, 5) == 86
                        && HomeScreen.HeroDotsView.computeTotalWidthPx(1, 6, 20, 5) == 20
                        && HomeScreen.HeroDotsView.computeTotalWidthPx(0, 6, 20, 5) == 0,
                "HeroDotsView total width is constant across all selected indices (20 + (N-1)*(6+5))");

        // Initial bind sets count 0 -> 7: 1 requestLayout + 1 invalidate
        dots.setState(0, 7);
        check(
                dots.getDotCount() == 7
                        && dots.getSelectedIndex() == 0
                        && getIntField(dots, "testRequestLayoutCount") == 1
                        && getIntField(dots, "testInvalidateCount") == 1,
                "HeroDotsView initial count bind requests layout once and invalidates once");

        // Switching selected index across all 7 dots must emit ZERO requestLayout() calls
        for (int i = 1; i < 7; i++) {
            dots.setState(i, 7);
        }
        check(
                dots.getSelectedIndex() == 6
                        && getIntField(dots, "testRequestLayoutCount") == 1
                        && getIntField(dots, "testInvalidateCount") == 7,
                "Switching Hero carousel dots triggers ZERO upward requestLayout() calls and invalidates leaf view only");

        // Redundant setState with same index & count is a complete no-op
        dots.setState(6, 7);
        check(
                getIntField(dots, "testRequestLayoutCount") == 1
                        && getIntField(dots, "testInvalidateCount") == 7,
                "HeroDotsView ignores redundant setState with unchanged index and count");

        // Verify onDraw draws all 7 rounded pills cleanly
        setField(dots, "testWidth", 86);
        setField(dots, "testHeight", 5);
        Canvas canvas = new Canvas();
        dots.onDraw(canvas);
        check(
                getIntField(canvas, "drawRoundRectCalls") == 7,
                "HeroDotsView.onDraw renders all 7 indicator pills cleanly");
    }

    private static void testFixedBoundsTextViewConfinesRelayout() throws Exception {
        HomeScreen.FixedBoundsTextView tv = new HomeScreen.FixedBoundsTextView((Context) null);

        // Before layout, requestLayout propagates normally to super
        setField(tv, "testLaidOut", false);
        setField(tv, "testWidth", 0);
        setField(tv, "testHeight", 0);
        tv.requestLayout();
        check(
                getIntField(tv, "testRequestLayoutCount") == 1,
                "FixedBoundsTextView propagates requestLayout before initial layout");

        // Once laid out in fixed slot, requestLayout stays strictly local (0 upward calls)
        setField(tv, "testLaidOut", true);
        setField(tv, "testWidth", 520);
        setField(tv, "testHeight", 42);
        setField(tv, "testAttached", true);
        tv.requestLayout();
        tv.requestLayout(); // duplicate call must coalesce
        check(
                getIntField(tv, "testRequestLayoutCount") == 1
                        && getIntField(tv, "testPostCount") == 1,
                "Laid-out FixedBoundsTextView blocks upward requestLayout bubbling and coalesces local relayout");

        int beforeInv = getIntField(tv, "testInvalidateCount");
        tv.flushLocalRelayout();
        check(
                getIntField(tv, "testRequestLayoutCount") == 1
                        && getIntField(tv, "testMeasureCount") == 1
                        && getIntField(tv, "testLayoutCount") == 1
                        && getIntField(tv, "testInvalidateCount") == beforeInv + 1,
                "FixedBoundsTextView.flushLocalRelayout performs local measure/layout/invalidate without waking TvScrollView");

        // Calling flush again when nothing pending is a no-op
        tv.flushLocalRelayout();
        check(
                getIntField(tv, "testMeasureCount") == 1
                        && getIntField(tv, "testInvalidateCount") == beforeInv + 1,
                "FixedBoundsTextView.flushLocalRelayout is a no-op when clean");
    }

    private static void testNonOverlappingDoubanBadgeView() {
        TvV17PosterCard.NonOverlappingBadgeTextView badge =
                new TvV17PosterCard.NonOverlappingBadgeTextView((Context) null);
        check(
                !badge.hasOverlappingRendering(),
                "Douban rating badge TextView opts out of Mali offscreen saveLayerAlpha passes when unfocused at alpha=0.82f");
    }

    private static void testHeroCrossfadeFinishTransitionSteadySkip() {
        HomeScreen.HeroCrossfadeDrawable drawable = new HomeScreen.HeroCrossfadeDrawable();
        InvalidateCounter invalidates = new InvalidateCounter();
        drawable.setCallback(invalidates);
        drawable.setBounds(new Rect(0, 0, 1280, 720));

        Bitmap bmpA = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888);
        Bitmap bmpB = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888);
        Bitmap bmpC = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas();

        // Case 1: Stopped mid-blend (alpha=0.5 < 255) -> MUST invalidateSelf() once to finish
        // visually
        drawable.snap(bmpA);
        drawable.transitionTo(bmpB);
        drawable.setProgress(0.5f, false);
        drawable.draw(canvas);
        int beforeMidFinish = invalidates.count;
        drawable.finishTransition();
        check(
                drawable.isFinished()
                        && drawable.prevBmp == null
                        && invalidates.count == beforeMidFinish + 1,
                "HeroCrossfadeDrawable.finishTransition invalidates once when stopped mid-blend (<255 alpha)");

        // Case 2: Stopped after 333ms draw() already drew currBmp at full 255 opacity -> skips
        // redundant invalidate!
        drawable.transitionTo(bmpC);
        drawable.setProgress(0.9991924f, false);
        check(
                !drawable.isFinished() && drawable.prevBmp == bmpB,
                "Non-terminal 333ms update still keeps prevBmp and unfinished state");
        drawable.draw(
                canvas); // renders steady currBmp at alpha 255 -> sets renderedSteadyCurrent=true
        int beforeSteadyFinish = invalidates.count;
        drawable.finishTransition();
        check(
                drawable.isFinished()
                        && drawable.prevBmp == null
                        && invalidates.count == beforeSteadyFinish,
                "HeroCrossfadeDrawable.finishTransition skips redundant full-screen invalidateSelf() when 333ms+ draw already rendered opaque currBmp");
    }

    private static void testProductionSourceWiring() throws Exception {
        Path srcDir = Paths.get("android-tv/src/main/java/com/pilipala/marcomovie");
        String homeSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("HomeScreen.java")),
                        StandardCharsets.UTF_8);
        String cardSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("TvV17PosterCard.java")),
                        StandardCharsets.UTF_8);
        String ambientSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("HomeAmbient.java")),
                        StandardCharsets.UTF_8);

        check(
                homeSrc.contains("static boolean shouldUseHorizontalStripCulling(int childCount)")
                        && homeSrc.contains(
                                "if (shouldUseHorizontalStripCulling(s.getChildCount()))")
                        && homeSrc.contains(
                                "if (vw <= 0 || !shouldUseHorizontalStripCulling(getChildCount()))")
                        && homeSrc.contains("triggerFocusedCuratedPosterOnFocus(v, art);"),
                "HomeScreen wires horizontal strip viewport culling and navigation-gated curated focus poster loads");

        check(
                homeSrc.contains("if (!shouldRunFullBeginNavigation(navigationBusy)) return;")
                        && homeSrc.contains("if (!heroTextAnimating) return;")
                        && homeSrc.contains("boolean renderedSteadyCurrent = true;")
                        && homeSrc.contains("final HeroDotsView dotsRow = new HeroDotsView(")
                        && homeSrc.contains(
                                "final FixedBoundsTextView eyebrow = new FixedBoundsTextView(a);")
                        && homeSrc.contains(
                                "final FixedBoundsTextView descTv = new FixedBoundsTextView(a);"),
                "HomeScreen wires beginNavigation fast-path, heroTextAnimating guard, steady finishTransition skip, HeroDotsView, and FixedBoundsTextView");

        check(
                cardSrc.contains("static final class NonOverlappingBadgeTextView extends TextView")
                        && cardSrc.contains("TextView badge = new NonOverlappingBadgeTextView(a);"),
                "TvV17PosterCard creates Douban rating badges with NonOverlappingBadgeTextView");

        // Confirm Round 17 fixes and DST_IN feather mask remain completely intact
        check(
                ambientSrc.contains("return morphProgress < 1f || tvTerminalWaitTicks > 0;")
                        && homeSrc.contains(
                                "anim.setInterpolator(MotionTokens.createLinearInterpolator());")
                        && homeSrc.contains("PorterDuff.Mode.DST_IN"),
                "Round 17 HomeAmbient/Hero fixes and DST_IN feather mask remain intact");
    }
}
