package com.pilipala.marcomovie;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Round 15 behavioral regression checks covering Codex real-device findings from 9046f73a:
 * 1. P0 Search filter bar visibility & focusability unified across normal search, fast resume,
 *    snapshot restore, and memory-reclaimed restore without triggering re-search on source switch.
 * 2. P0 Public-content guard fixture safety while keeping DoH diagnostic sanitization intact.
 * 3. P1 Home wide-scroll shared phase-locked 30fps backdrop pacer (eliminating out-of-phase
 *    Hero + HomeAmbient 60fps interleaving) and single-shot Hero bottom-edge ambient update.
 * 4. P1 Library-grid & post-settle burst fluency (staggered backfill, FixedBoundsLinearLayout
 *    metaRow isolation, non-overlapping AmbientPoster, and concurrent poster-fade gating).
 */
public final class TvRound15Checks {
    private static int passed = 0;

    private static void check(boolean cond, String label) {
        if (!cond) {
            throw new AssertionError("FAIL: " + label);
        }
        passed++;
        System.out.println("PASS: " + label);
    }

    public static void main(String[] args) throws Exception {
        testSearchFilterBarUnifiedVisibility();
        testPublicContentFixtureAndDohSanitization();
        testSharedBackdropFramePacerBehavior();
        testHomeSettleStaggeringAndFadeGating();
        testProductionSourceWiring();
        System.out.println("ALL ROUND 15 CHECKS PASSED (" + passed + " checks)");
    }

    private static void testSearchFilterBarUnifiedVisibility() {
        // 1. Empty / blank query hides filter bar even if stale counts exist
        check(
                !GlobalSearchScreen.shouldShowTvFilterBar(true, "", 214, 161)
                        && !GlobalSearchScreen.shouldShowTvFilterBar(true, "   ", 10, 5)
                        && !GlobalSearchScreen.shouldShowTvFilterBar(true, null, 10, 5),
                "Blank or null submitted query always hides TV source filter bar");

        // 2. Non-TV never activates TV filterScrollView rule
        check(
                !GlobalSearchScreen.shouldShowTvFilterBar(false, "走马上任", 214, 161),
                "Non-TV devices do not use TV filterScrollView visibility rule");

        // 3. Zero candidate sources and zero stored results hides filter bar
        check(
                !GlobalSearchScreen.shouldShowTvFilterBar(true, "走马上任", 0, 0),
                "Zero sources and zero stored results keeps TV source filter bar hidden");

        // 4. In-progress search (before first hit arrives) shows filter bar immediately
        check(
                GlobalSearchScreen.shouldShowTvFilterBar(true, "走马上任", 214, 0),
                "In-progress search with candidate sources shows TV source filter bar");

        // 5. In-progress search restored after playback return (161/214 -> 170/214) shows filter
        // bar
        check(
                GlobalSearchScreen.shouldShowTvFilterBar(true, "走马上任", 214, 161),
                "Playback return during in-progress search restores TV source filter bar");

        // 6. Completed search with zero matching hits still keeps filter bar consistent with normal
        // search
        check(
                GlobalSearchScreen.shouldShowTvFilterBar(true, "不存在的影片", 214, 0),
                "Completed search with zero hits keeps TV source filter bar consistent");

        // 7. Completed search restored from memory-reclaimed snapshot shows filter bar
        check(
                GlobalSearchScreen.shouldShowTvFilterBar(true, "走马上任", 214, 214),
                "Completed search restored from snapshot shows TV source filter bar");

        // 8. Defensive fallback: stored results present even if sourceCount is 0
        check(
                GlobalSearchScreen.shouldShowTvFilterBar(true, "走马上任", 0, 4),
                "Stored results alone still make TV source filter bar visible");
    }

    private static void testPublicContentFixtureAndDohSanitization() throws Exception {
        String constructed =
                new java.net.URI(
                                "https",
                                "acct:tok999",
                                "doh.review.test",
                                8443,
                                "/secret-path",
                                "name=private-vod-secret.review.test&dns=AAAA",
                                null)
                        .toASCIIString();
        String diag =
                Cms.formatDohDiagnostic(
                        constructed,
                        "",
                        0,
                        new javax.net.ssl.SSLHandshakeException(
                                "peer closed with raw secret-token"),
                        42L);
        check(
                diag.toLowerCase(java.util.Locale.ROOT).contains("tls")
                        && diag.contains("doh.review.test")
                        && !diag.contains("acct")
                        && !diag.contains("tok999")
                        && !diag.contains("secret-path")
                        && !diag.contains("private-vod-secret")
                        && !diag.contains("secret-token"),
                "URI-constructed DoH fixture preserves full sanitization assertions: " + diag);

        Path r14Path = Paths.get("android-tv/tests/TvRound14Checks.java");
        String r14Src = new String(Files.readAllBytes(r14Path), StandardCharsets.UTF_8);
        check(
                r14Src.contains("new java.net.URI(\"https\", \"acct:tok999\"")
                        && !r14Src.contains("acct:tok999" + "@"),
                "TvRound14Checks uses URI builder instead of raw userinfo URL literal");
    }

    private static void testSharedBackdropFramePacerBehavior() {
        // Simulate exact MiTV-ASTP0 60Hz VSYNC schedule where Hero starts at t=0ms and HomeAmbient
        // async bitmap arrives 1 VSYNC (17ms) out of phase, then both tick every 16.67ms.
        HomeAmbient.TvBackdropFramePacer pacer = new HomeAmbient.TvBackdropFramePacer();
        List<Long> gpuSubmitFrames = new ArrayList<>();
        int heroDraws = 0;
        int ambientDraws = 0;
        int sharedCoalescedFrames = 0;

        // Frame 0 (t=0ms): Hero draws initial crossfade frame 0
        pacer.recordSubmission(0L);
        gpuSubmitFrames.add(0L);
        heroDraws++;

        // Frame 1 (t=17ms): HomeAmbient async texture arrives 1 VSYNC later -> MUST defer, NOT
        // submit!
        boolean ambientEarlyStart = pacer.tryAcquire(17L, false);
        check(
                !ambientEarlyStart,
                "Out-of-phase HomeAmbient async arrival at +17ms defers instead of triggering 60fps submit");

        // Tick 60Hz VSYNCs from frame 1 (17ms) through frame 28 (467ms)
        for (int frame = 1; frame <= 28; frame++) {
            long vsyncMs = Math.round(frame * (1000.0 / 60.0));
            boolean heroActive = vsyncMs <= 360L;
            boolean heroTerminal = heroActive && Math.round((frame + 1) * (1000.0 / 60.0)) > 360L;
            boolean ambientActive = vsyncMs >= 17L && vsyncMs <= 467L;
            boolean ambientTerminal =
                    ambientActive && Math.round((frame + 1) * (1000.0 / 60.0)) > 467L;

            boolean heroDrew = false;
            boolean ambientDrew = false;

            if (heroActive && pacer.tryAcquire(vsyncMs, heroTerminal)) {
                heroDrew = true;
                heroDraws++;
            }
            // HomeAmbient ticks ~1ms later inside the same VSYNC frame via MotionLoop
            long ambientTickMs = vsyncMs + 1L;
            if (ambientActive) {
                boolean allow =
                        ambientTerminal
                                ? pacer.tryAcquire(ambientTickMs, true)
                                : ((pacer.canCoalesce(ambientTickMs) || (frame % 2 == 0))
                                        && pacer.tryAcquire(ambientTickMs, false));
                if (allow) {
                    ambientDrew = true;
                    ambientDraws++;
                }
            }
            if (heroDrew && ambientDrew) {
                sharedCoalescedFrames++;
            }
            if (heroDrew || ambientDrew) {
                if (!heroTerminal && !ambientTerminal) {
                    long prevMs = gpuSubmitFrames.get(gpuSubmitFrames.size() - 1);
                    check(
                            vsyncMs - prevMs >= 30L,
                            "Shared pacer prevents <30ms GPU submit interleaving at frame "
                                    + frame
                                    + " (dt="
                                    + (vsyncMs - prevMs)
                                    + "ms)");
                }
                gpuSubmitFrames.add(vsyncMs);
            }
        }

        check(
                heroDraws >= 10 && ambientDraws >= 12 && sharedCoalescedFrames >= 8,
                "Hero ("
                        + heroDraws
                        + " draws) and HomeAmbient ("
                        + ambientDraws
                        + " draws) coalesce onto "
                        + sharedCoalescedFrames
                        + " shared VSYNC frames");

        // Verify post-terminal spacing: if Hero finished at t=360ms, ambient at t=377ms skips and
        // draws cleanly at t=393ms
        HomeAmbient.TvBackdropFramePacer edge = new HomeAmbient.TvBackdropFramePacer();
        check(edge.tryAcquire(360L, true), "Terminal frame always acquires pacer");
        check(
                !edge.tryAcquire(377L, false),
                "Non-terminal draw 17ms after terminal frame is deferred");
        check(edge.tryAcquire(393L, false), "Non-terminal draw 33ms after terminal frame succeeds");

        // Backwards clock jump & reset recover cleanly
        check(
                edge.tryAcquire(100L, false),
                "Backwards clock jump recovers cleanly without wedging");
        edge.reset();
        check(!edge.canCoalesce(100L), "Reset clears coalescing window cleanly");
        check(edge.tryAcquire(100L, false), "Fresh acquisition after reset succeeds immediately");
    }

    private static void testHomeSettleStaggeringAndFadeGating() {
        // 1. settleNavigation offscreen backfill staggering past Hero bitmap upload on API <= 28
        check(
                HomeScreen.settleBackfillDeferMs(28, true) == 180L
                        && HomeScreen.settleBackfillDeferMs(28, false) == 0L
                        && HomeScreen.settleBackfillDeferMs(29, true) == 0L,
                "settleBackfillDeferMs staggers offscreen backfill past Hero decode/upload on API <= 28 when Hero load is pending");

        // 2. API <= 28 backfill dispatch cap & 30fps continuation pacing
        check(
                HomeScreen.maxBackfillDispatchesPerFrame(28) == 2
                        && HomeScreen.maxBackfillDispatchesPerFrame(29) == Integer.MAX_VALUE
                        && HomeScreen.backfillContinuationDelayMs(28) == 32L
                        && HomeScreen.backfillContinuationDelayMs(29) == 0L,
                "API <= 28 paces offscreen backfill at max 2 cards per 32ms tick; API 29+ stays full-speed");

        // 3. Hero backdrop hardware FBO stability during active vertical scroll on API <= 28
        check(
                !HomeScreen.shouldReleaseHeroBackdropLayer(28, true, true)
                        && !HomeScreen.shouldReleaseHeroBackdropLayer(28, false, true)
                        && !HomeScreen.shouldReleaseHeroBackdropLayer(28, true, false)
                        && HomeScreen.shouldReleaseHeroBackdropLayer(28, false, false)
                        && HomeScreen.shouldReleaseHeroBackdropLayer(29, true, false),
                "API <= 28 defers Hero offscreen FBO teardown until scroll settles while still reclaiming when idle");

        // 4. ImageLoader concurrent poster fade gating (preserves existing shouldSkipPosterFade
        // contract!)
        check(
                ImageLoader.shouldSkipPosterFade(true, 28, true)
                        && !ImageLoader.shouldSkipPosterFade(true, 28, false)
                        && !ImageLoader.shouldSkipPosterFade(false, 28, true),
                "Existing ImageLoader.shouldSkipPosterFade contract preserved verbatim");

        check(
                ImageLoader.shouldFadeCommittedPoster(true, 28, false, false, false, 0, 0),
                "Single idle TV poster arrival on API 28 still gets smooth 160ms fade");
        check(
                !ImageLoader.shouldFadeCommittedPoster(true, 28, false, true, false, 0, 0)
                        && !ImageLoader.shouldFadeCommittedPoster(
                                true, 28, false, false, true, 0, 0)
                        && !ImageLoader.shouldFadeCommittedPoster(
                                true, 28, false, false, false, 2, 0)
                        && !ImageLoader.shouldFadeCommittedPoster(
                                true, 28, false, false, false, 0, 1),
                "API <= 28 suppresses concurrent/post-settle burst poster alpha layers during nav, backdrop morph, queued burst, or active fade");
        check(
                ImageLoader.shouldFadeCommittedPoster(true, 29, false, false, true, 3, 2)
                        && !ImageLoader.shouldFadeCommittedPoster(
                                true, 29, true, false, false, 0, 0)
                        && !ImageLoader.shouldFadeCommittedPoster(
                                false, 29, false, false, false, 0, 0),
                "API 29+ preserves idle fades while honoring reducedMotion and non-TV guards");
    }

    private static void testProductionSourceWiring() throws Exception {
        Path srcDir = Paths.get("android-tv/src/main/java/com/pilipala/marcomovie");
        String searchSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("GlobalSearchScreen.java")),
                        StandardCharsets.UTF_8);
        String homeSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("HomeScreen.java")),
                        StandardCharsets.UTF_8);
        String ambientSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("HomeAmbient.java")),
                        StandardCharsets.UTF_8);
        String loaderSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("ImageLoader.java")),
                        StandardCharsets.UTF_8);

        // Search filter bar unified visibility + no re-search in selectFilter
        check(
                searchSrc.contains("static boolean shouldShowTvFilterBar(")
                        && searchSrc.contains("private void syncFilterBarVisibility(boolean show)")
                        && searchSrc.contains("ViewGroup.FOCUS_AFTER_DESCENDANTS")
                        && searchSrc.contains("ViewGroup.FOCUS_BLOCK_DESCENDANTS")
                        && searchSrc.contains("filterScrollView.setClipChildren(true)"),
                "GlobalSearchScreen unifies filterScrollView visibility and descendant focusability");

        int rfStart = searchSrc.indexOf("void renderFilters()");
        int rfEnd = searchSrc.indexOf("private void showSources()", rfStart);
        check(rfStart > 0 && rfEnd > rfStart, "Located GlobalSearchScreen.renderFilters()");
        String rfBody = searchSrc.substring(rfStart, rfEnd);
        check(
                rfBody.contains(
                                "shouldShowTvFilterBar(true, submitted, sourceCount, results.size())")
                        && rfBody.contains("syncFilterBarVisibility(false)")
                        && rfBody.contains("syncFilterBarVisibility(true)")
                        && rfBody.contains("results.get(activeFilter)"),
                "renderFilters owns filterScrollView visibility/focusability and restores pinned activeFilter from searchSites or results");

        int sfStart = searchSrc.indexOf("void selectFilter(final String key)");
        int sfEnd = searchSrc.indexOf("void focusSelectedResults()", sfStart);
        check(sfStart > 0 && sfEnd > sfStart, "Located GlobalSearchScreen.selectFilter()");
        String sfBody = searchSrc.substring(sfStart, sfEnd);
        check(
                sfBody.contains("renderFilters();")
                        && sfBody.contains("renderResults();")
                        && !sfBody.contains("submit(")
                        && !sfBody.contains("submitInternal(")
                        && !sfBody.contains("launchSearchWithCandidateSites("),
                "selectFilter switches source or back to All purely from stored results without re-searching");

        // Home shared backdrop pacer, metaRow FixedBoundsLinearLayout, non-overlapping
        // AmbientPoster
        check(
                ambientSrc.contains("static final class TvBackdropFramePacer")
                        && ambientSrc.contains("final TvBackdropFramePacer backdropFramePacer")
                        && ambientSrc.contains("backdropFramePacer.canCoalesce(")
                        && ambientSrc.contains("frameAccum >= 0.032f")
                        && homeSrc.contains(
                                "cover.setBackdropFramePacer(ambient != null ? ambient.backdropFramePacer : null)")
                        && homeSrc.contains(
                                "heroArt.setBackdropFramePacer(ambient != null ? ambient.backdropFramePacer : null)"),
                "HeroCoverImageView and HomeAmbient share a single TvBackdropFramePacer instance");

        check(
                homeSrc.contains("static final class FixedBoundsLinearLayout extends LinearLayout")
                        && homeSrc.contains(
                                "final FixedBoundsLinearLayout metaRow = new FixedBoundsLinearLayout(a);")
                        && homeSrc.contains(
                                "((FixedBoundsLinearLayout) heroMetaRow).flushLocalRelayout();"),
                "Hero metaRow isolates local text relayout without bubbling requestLayout into TvScrollView");

        check(
                homeSrc.contains("public boolean hasOverlappingRendering()")
                        && homeSrc.contains("return getBackground() != null;")
                        && homeSrc.contains("boolean isBackdropAnimating()")
                        && homeSrc.contains("BOTTOM_FEATHER_POSITIONS")
                        && homeSrc.contains("PorterDuff.Mode.DST_IN"),
                "AmbientPoster avoids redundant alpha saveLayers while Hero DST_IN feather mask remains intact");

        check(
                loaderSrc.contains("static boolean shouldFadeCommittedPoster(")
                        && loaderSrc.contains("private static void applyTvPosterFadeOrSnap(")
                        && loaderSrc.contains("target.animate().setListener(null);"),
                "ImageLoader routes poster commits through concurrent-fade gating and cleans up ViewPropertyAnimator listeners");
    }
}
