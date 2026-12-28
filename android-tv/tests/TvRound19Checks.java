package com.pilipala.marcomovie;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Round 19 behavioral regression checks targeting Codex device-a94afb63 findings:
 * 1. Horizontal shelf viewport culling stays enabled for all populated strips (including 14-card
 *    curated shelves) so Android 9 FrameBuilder never walks/batches off-screen cards on every frame
 *    (+0.7-1.1 ms IssueDrawCommands regression in row/wide-settle).
 * 2. HomeAmbient.TvBackdropFramePacer.tryAcquireFresh() enforces minIntervalMs without the 6ms
 *    same-VSYNC coalesce window, preventing off-thread ambient commits from scheduling a
 *    back-to-back 16.7ms frame while RenderThread is still uploading the Hero backdrop.
 * 3. Production wiring of curated poster 10s focused retry (needsFocusedCuratedArt +
 *    posterNeedsFocusedLoad) while keeping visible-range backfill deduplicated via needsCuratedArt
 *    and preserving Round 17/18 fixes.
 *
 * Full source-extracted behavioral matrix for AmbientPoster 10s retry is executed in the companion
 * harness inside run_tv_round19_checks.py.
 */
public final class TvRound19Checks {
    private static int passed = 0;

    private static void check(boolean cond, String label) {
        if (!cond) {
            throw new AssertionError("FAIL: " + label);
        }
        passed++;
        System.out.println("PASS: " + label);
    }

    public static void main(String[] args) throws Exception {
        testHorizontalStripCullingEnabledForAllPopulatedShelves();
        testBackdropFramePacerTryAcquireFreshBlocksPostDrawCoalesce();
        testRound17TerminalDeferralUnaffected();
        testProductionSourceWiring();
        System.out.println("ALL ROUND 19 BYTECODE CHECKS PASSED (" + passed + " checks)");
    }

    private static void testHorizontalStripCullingEnabledForAllPopulatedShelves() {
        check(
                !HomeScreen.shouldUseHorizontalStripCulling(-1)
                        && !HomeScreen.shouldUseHorizontalStripCulling(0),
                "Horizontal strip culling disabled when childCount <= 0");
        check(
                HomeScreen.shouldUseHorizontalStripCulling(1)
                        && HomeScreen.shouldUseHorizontalStripCulling(4)
                        && HomeScreen.shouldUseHorizontalStripCulling(12)
                        && HomeScreen.shouldUseHorizontalStripCulling(14)
                        && HomeScreen.shouldUseHorizontalStripCulling(16)
                        && HomeScreen.shouldUseHorizontalStripCulling(32),
                "Horizontal strip culling enabled for 1..32 cards (including 14-card curated drama shelf)");
    }

    private static void testBackdropFramePacerTryAcquireFreshBlocksPostDrawCoalesce() {
        HomeAmbient.TvBackdropFramePacer pacer = new HomeAmbient.TvBackdropFramePacer();

        // First fresh acquisition succeeds when idle.
        check(
                pacer.tryAcquireFresh(1000L),
                "tryAcquireFresh grants immediately when pacer has no prior frame");

        // Simulate Hero f=0 draw stamping submission at t=2000ms.
        pacer.recordSubmission(2000L);

        // Inside 6ms coalesce window (where async post() previously raced Hero draw() and triggered
        // a back-to-back 16.7ms frame): tryAcquireFresh MUST reject while tryAcquire still allows
        // same-Choreographer callbacks to coalesce!
        check(
                !pacer.tryAcquireFresh(2000L)
                        && !pacer.tryAcquireFresh(2001L)
                        && !pacer.tryAcquireFresh(2003L)
                        && !pacer.tryAcquireFresh(2006L),
                "tryAcquireFresh rejects 0..6ms post-draw window so async ambient post() cannot trigger back-to-back 16.7ms frame");
        check(
                pacer.canCoalesce(2003L) && pacer.tryAcquire(2003L, false),
                "Same-VSYNC Choreographer coalesce (canCoalesce/tryAcquire within 6ms) stays intact");

        // Still blocked through 29ms (< DEFAULT_MIN_INTERVAL_MS = 30ms).
        check(
                !pacer.tryAcquireFresh(2016L) && !pacer.tryAcquireFresh(2029L),
                "tryAcquireFresh stays blocked before 30ms pacing interval");

        // Grants cleanly at >= 30ms and advances lastGrantedMs.
        check(
                pacer.tryAcquireFresh(2030L),
                "tryAcquireFresh grants cleanly once 30ms pacing interval elapses");
        check(
                !pacer.tryAcquireFresh(2035L) && !pacer.tryAcquireFresh(2059L),
                "tryAcquireFresh updates lastGrantedMs on grant so subsequent post() obeys 30ms interval");
        check(
                pacer.tryAcquireFresh(2060L),
                "tryAcquireFresh grants again after next 30ms interval");

        // Clock wrap / negative elapsed recovers cleanly.
        check(
                pacer.tryAcquireFresh(100L),
                "tryAcquireFresh handles negative elapsed (clock wrap) cleanly");

        // Reset restores immediate grant.
        pacer.reset();
        check(pacer.tryAcquireFresh(500L), "tryAcquireFresh grants immediately after pacer reset");
    }

    private static void testRound17TerminalDeferralUnaffected() {
        HomeAmbient.TvBackdropFramePacer pacer = new HomeAmbient.TvBackdropFramePacer();
        pacer.recordSubmission(5000L);
        check(
                HomeAmbient.shouldDeferTerminalAmbientDraw(pacer, 5017L, 0),
                "Round 17 deferred terminal ambient draw still defers on 17ms busy tick");
        check(
                !HomeAmbient.shouldDeferTerminalAmbientDraw(pacer, 5034L, 1),
                "Round 17 deferred terminal ambient draw commits at 34ms tick");
        pacer.recordSubmission(6000L);
        check(
                !HomeAmbient.shouldDeferTerminalAmbientDraw(pacer, 6017L, 2),
                "Round 17 deferred terminal ambient draw commits unconditionally after 2 waited ticks");
    }

    private static void testProductionSourceWiring() throws Exception {
        Path srcDir = Paths.get("android-tv/src/main/java/com/pilipala/marcomovie");
        String homeSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("HomeScreen.java")),
                        StandardCharsets.UTF_8);
        String ambientSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("HomeAmbient.java")),
                        StandardCharsets.UTF_8);

        check(
                homeSrc.contains("boolean needsFocusedCuratedArt()")
                        && homeSrc.contains(
                                "private boolean posterNeedsFocusedLoad(ImageView image)")
                        && homeSrc.contains(
                                "if (card == null || art == null || !art.needsFocusedCuratedArt()) return;")
                        && homeSrc.contains(
                                "if (focusedPoster != null && posterNeedsFocusedLoad(focusedPoster))")
                        && homeSrc.contains("if (art.needsCuratedArt()) {"),
                "HomeScreen routes focused curated poster checks through needsFocusedCuratedArt/posterNeedsFocusedLoad while keeping visible backfill gated on needsCuratedArt");

        check(
                homeSrc.contains("private boolean posterNeedsLoad(ImageView image)")
                        && homeSrc.contains("return ((AmbientPoster) image).needsCuratedArt();"),
                "HomeScreen visible-range posterNeedsLoad continues deduplicating non-focused failed cards via needsCuratedArt()");

        check(
                ambientSrc.contains("boolean tryAcquireFresh(long nowMs)")
                        && ambientSrc.contains("backdropFramePacer.tryAcquireFresh(")
                        && ambientSrc.contains(
                                "return morphProgress < 1f || tvTerminalWaitTicks > 0;")
                        && ambientSrc.contains("backdropFramePacer.tryAcquire(nowMs, false)"),
                "HomeAmbient uses tryAcquireFresh() on async field commit while keeping Choreographer advanceDrift pacing and Round 17 terminal draw intact");
    }
}
