package com.pilipala.marcomovie;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;

/**
 * Pure-JVM P1 verification checks for P0-A + P0-B TV fluency optimizations:
 *
 * <ul>
 *   <li>Unified {@link TvMemoryBudget} device-tier resolution (severe low-RAM 1152 cap preserved,
 *       constrained MiTV-ASTP0 1280 home hero cap without lowering detail/poster/logo/playback,
 *       4-core high-RAM TV stays 1920, instant rollback override).
 *   <li>{@link ImmersivePoster} wide decode slot caps and ArtworkBundle bottom-edge color JSON
 *       persistence + zero-duplicate color caching.
 *   <li>{@link HomeAmbient.AsyncRenderGate} single-in-flight / latest-pending coalescing, stale
 *       serial rejection, and cancellation semantics.
 *   <li>{@link HomeScreen} visible range caching, incremental forward/reverse backfill delta, and
 *       occluded page pause/trim hooks.
 *   <li>{@link MainActivity#trimNonActiveHomeSnapshots} retaining active site while shedding
 *       stale site snapshots under memory pressure.
 * </ul>
 */
public final class TvP0FluencyChecks {
    static int checks;

    static void check(boolean cond, String name) {
        if (!cond) throw new AssertionError("FAILED: " + name);
        checks++;
        System.out.println("PASS " + name);
    }

    static String readTvSrc(String fileName) throws Exception {
        Path p = Paths.get("android-tv/src/main/java/com/pilipala/marcomovie/" + fileName);
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        // 1. TvMemoryBudget tiers & separate per-task budgets
        TvMemoryBudget.Profile severeFlag =
                TvMemoryBudget.resolve(true, 256, 384L * 1024 * 1024, 2048L * 1024 * 1024, 0);
        check(
                severeFlag.tier == TvMemoryBudget.TIER_SEVERE_LOW_RAM
                        && severeFlag.homeWideMaxWidth == 1152
                        && severeFlag.detailWideMaxWidth == 1152
                        && severeFlag.artworkPoolCap == 8
                        && severeFlag.wideMemCacheBytes == 3 * 1024 * 1024
                        && severeFlag.portraitMemCacheBytes == 2 * 1024 * 1024,
                "Severe amLowRam preserves 1152 wide cap, 3MB/2MB caches, and 8-thread artwork pool");

        TvMemoryBudget.Profile severe128 =
                TvMemoryBudget.resolve(false, 128, 256L * 1024 * 1024, 1500L * 1024 * 1024, 1920);
        check(
                severe128.tier == TvMemoryBudget.TIER_SEVERE_LOW_RAM
                        && severe128.homeWideMaxWidth == 1152
                        && severe128.detailWideMaxWidth == 1152,
                "Severe 128MB tier never raises 1152 wide cap even if override is requested");

        // Real Xiaomi MiTV-ASTP0 profile: API 28, MemTotal 1,537,844 KiB (~1502MB), heap 256m/384m
        TvMemoryBudget.Profile xiaomiTv =
                TvMemoryBudget.resolve(false, 256, 384L * 1024 * 1024, 1537844L * 1024L, 0);
        check(
                xiaomiTv.tier == TvMemoryBudget.TIER_CONSTRAINED
                        && xiaomiTv.isLowRamTv()
                        && !xiaomiTv.isSevereLowRam()
                        && xiaomiTv.artworkPoolCap == 8
                        && xiaomiTv.homeWideMaxWidth == 1280
                        && xiaomiTv.detailWideMaxWidth == 1920
                        && xiaomiTv.wideMemCacheBytes == 8 * 1024 * 1024
                        && xiaomiTv.portraitMemCacheBytes == 4 * 1024 * 1024,
                "Xiaomi MiTV-ASTP0 constrained profile uses 1280 home hero cap while keeping 1920 detail and 8-thread pool");

        TvMemoryBudget.Profile xiaomiRollback =
                TvMemoryBudget.resolve(false, 256, 384L * 1024 * 1024, 1537844L * 1024L, 1920);
        check(
                xiaomiRollback.homeWideMaxWidth == 1920
                        && xiaomiRollback.detailWideMaxWidth == 1920,
                "Constrained TV supports instant 1920 home hero rollback via override");

        // 4-core high-RAM TV must NEVER be downgraded (CPU core count never triggers downgrade)
        TvMemoryBudget.Profile standardTv =
                TvMemoryBudget.resolve(false, 512, 512L * 1024 * 1024, 3072L * 1024 * 1024, 0);
        check(
                standardTv.tier == TvMemoryBudget.TIER_STANDARD
                        && !standardTv.isLowRamTv()
                        && standardTv.artworkPoolCap == 12
                        && standardTv.homeWideMaxWidth == 1920
                        && standardTv.detailWideMaxWidth == 1920
                        && standardTv.wideMemCacheBytes == ImmersivePoster.WIDE_MEM_CACHE_MAX_BYTES,
                "Standard 3GB+ TV keeps full 1920 home/detail decode and 12-thread pool");

        // 2. ImmersivePoster wide decode slot width calculations
        check(
                ImmersivePoster.wideDecodeWidthForCap(3840, 2160, 1152) == 1152
                        && ImmersivePoster.wideDecodeWidthForCap(3840, 2160, 1280) == 1280
                        && ImmersivePoster.wideDecodeWidthForCap(3840, 2160, 1920) == 1920,
                "ImmersivePoster.wideDecodeWidthForCap scales 4K stills to exact 1152 / 1280 / 1920 ceilings");
        check(
                ImmersivePoster.wideDecodeWidth(3840, 2160, true) == 1152
                        && ImmersivePoster.wideDecodeWidth(3840, 2160, false) == 1920,
                "Legacy ImmersivePoster.wideDecodeWidth contract remains intact");

        // 2b. Behavioral check (Item 7): Home Hero candidate decode decodes ONCE directly at
        // constrained 1280px slot cap (never 1920 -> 1280 double decode), while keeping raw
        // network bytes intact for Detail's full 1920px decode.
        ImmersivePoster.applyMemoryBudget(xiaomiTv);
        byte[] fake4kPayload = new byte[16384];
        android.graphics.BitmapFactory.class.getMethod("resetCounters").invoke(null);
        ImmersivePoster.CandidateWideHit heroHit =
                ImmersivePoster.decodeCandidateWide(
                        1, "https://img.example.test/4k-hero.jpg", "", fake4kPayload, true);
        int heroDecodeCalls =
                android.graphics.BitmapFactory.class.getField("decodeCalls").getInt(null);
        int heroDecodedW = heroHit == null || heroHit.wide == null ? 0 : heroHit.wide.getWidth();
        check(
                heroHit != null
                        && heroHit.wide != null
                        && heroHit.bytes == fake4kPayload
                        && heroDecodeCalls == 1
                        && heroDecodedW == 1280,
                "Home Hero network candidate decodes exactly once directly at 1280px cap and preserves raw bytes");

        android.graphics.BitmapFactory.class.getMethod("resetCounters").invoke(null);
        android.graphics.Bitmap detailDecoded =
                ImmersivePoster.decodeWideBytes(heroHit.bytes, false);
        int detailDecodeCalls =
                android.graphics.BitmapFactory.class.getField("decodeCalls").getInt(null);
        check(
                detailDecoded != null && detailDecodeCalls == 1 && detailDecoded.getWidth() == 1920,
                "Detail slot still decodes full 1920px bitmap from persisted raw bytes");
        ImmersivePoster.applyMemoryBudget(standardTv);

        String posterSrc = readTvSrc("ImmersivePoster.java");
        int resolveIdx =
                posterSrc.indexOf("private static ResolvedWideResult resolveWideUncached(");
        int resolveEnd = posterSrc.indexOf("static final class CandidateWideHit", resolveIdx);
        String resolveSlice =
                (resolveIdx >= 0 && resolveEnd > resolveIdx)
                        ? posterSrc.substring(resolveIdx, resolveEnd)
                        : "";
        check(
                !resolveSlice.isEmpty()
                        && !resolveSlice.contains("decodeWideBytes(data)")
                        && !resolveSlice.contains("decodeWideBytes(bestWideHit.bytes, true)")
                        && resolveSlice.contains("decodeCandidateWide("),
                "All network candidate decode paths in resolveWideUncached / downloadFirstValidWideParallel pass homeHeroSlot with no post-race re-decode");

        // 3. ArtworkBundle bottom-edge color round-trip persistence + zero-duplicate color cache
        Map<String, ImmersivePoster.ArtworkBundle> map = new LinkedHashMap<>();
        map.put(
                "hero-key",
                new ImmersivePoster.ArtworkBundle(
                        "https://img.example.test/bd.jpg",
                        "https://img.example.test/logo.png",
                        0xff112233,
                        0xff445566,
                        0xff778899,
                        0xffaabbcc,
                        System.currentTimeMillis()));
        String encoded = ImmersivePoster.encodeArtworkBundlesJson(map);
        Map<String, ImmersivePoster.ArtworkBundle> decoded =
                ImmersivePoster.parseArtworkBundlesJson(encoded, System.currentTimeMillis());
        ImmersivePoster.ArtworkBundle rb = decoded.get("hero-key");
        check(
                rb != null
                        && rb.leftColor == 0xff112233
                        && rb.rightColor == 0xff445566
                        && rb.bottomLeftColor == 0xff778899
                        && rb.bottomRightColor == 0xffaabbcc,
                "ArtworkBundle persists and restores separate normal and bottom-edge color pairs");

        android.graphics.Bitmap sampleBmp =
                android.graphics.Bitmap.createBitmap(
                        128, 72, android.graphics.Bitmap.Config.ARGB_8888);
        java.lang.reflect.Field callsField =
                android.graphics.Bitmap.class.getField("getPixelsCalls");
        check(
                ImmersivePoster.peekNormalColors(sampleBmp) == null
                        && ImmersivePoster.peekBottomEdgeColors(sampleBmp) == null,
                "Fresh bitmap starts with empty normal and bottom-edge color caches");
        int[] normalFirst = ImmersivePoster.sampleOrGetNormalColors(sampleBmp);
        int callsAfterNormal = callsField.getInt(sampleBmp);
        int[] normalSecond = ImmersivePoster.sampleOrGetNormalColors(sampleBmp);
        int callsAfterNormalHit = callsField.getInt(sampleBmp);
        check(
                normalFirst != null
                        && normalFirst.length == 2
                        && normalSecond != null
                        && normalFirst[0] == normalSecond[0]
                        && normalFirst[1] == normalSecond[1]
                        && callsAfterNormal > 0
                        && callsAfterNormalHit == callsAfterNormal
                        && ImmersivePoster.peekBottomEdgeColors(sampleBmp) == null,
                "Normal color sampling caches per bitmap without repeating pixel reads or conflating bottom-edge cache");
        int[] bottomFirst = ImmersivePoster.sampleOrGetBottomEdgeColors(sampleBmp);
        int callsAfterBottom = callsField.getInt(sampleBmp);
        int[] bottomSecond = ImmersivePoster.sampleOrGetBottomEdgeColors(sampleBmp);
        int callsAfterBottomHit = callsField.getInt(sampleBmp);
        check(
                bottomFirst != null
                        && bottomFirst.length == 2
                        && bottomSecond != null
                        && bottomFirst[0] == bottomSecond[0]
                        && bottomFirst[1] == bottomSecond[1]
                        && callsAfterBottom > callsAfterNormalHit
                        && callsAfterBottomHit == callsAfterBottom
                        && ImmersivePoster.peekBottomEdgeColors(sampleBmp) != null,
                "Bottom-edge color sampling caches separately per bitmap with zero duplicate sampling on repeat hit");

        // 3b. HomeScreen visible range computation & incremental scroll delta
        int[] lefts = new int[] {0, 200, 400, 600, 800, 1000, 1200, 1400};
        int[] rights = new int[] {180, 380, 580, 780, 980, 1180, 1380, 1580};
        int[] vis0 = HomeScreen.computeVisibleIndexRange(lefts, rights, 0, 500);
        int[] vis1 = HomeScreen.computeVisibleIndexRange(lefts, rights, 450, 950);
        int[] deltaForward = HomeScreen.newlyVisibleIndices(vis0[0], vis0[1], vis1[0], vis1[1]);
        int[] deltaBack = HomeScreen.newlyVisibleIndices(vis1[0], vis1[1], vis0[0], vis0[1]);
        int[] deltaSame = HomeScreen.newlyVisibleIndices(vis1[0], vis1[1], vis1[0], vis1[1]);
        check(
                vis0[0] == 0
                        && vis0[1] == 2
                        && vis1[0] == 2
                        && vis1[1] == 4
                        && java.util.Arrays.equals(deltaForward, new int[] {3, 4})
                        && java.util.Arrays.equals(deltaBack, new int[] {0, 1})
                        && deltaSame.length == 0,
                "HomeScreen visible index range & newlyVisibleIndices emit only incremental delta on forward/reverse scroll");

        // 3c. Behavioral check (Item 10): PosterBackfillState preserves pending rescan when
        // continuous keys or occluded navigation interrupt an unfinished backfill even if the
        // visible range does not change afterwards.
        HomeScreen.PosterBackfillState bf = new HomeScreen.PosterBackfillState();
        // Completed backfill interrupted with no visible change -> no unnecessary rescan.
        bf.onBackfillCancelled(true, false);
        check(
                !bf.consumeForSettle(),
                "Completed poster backfill does not trigger redundant rescan when range is unchanged");
        // Unfinished backfill interrupted by DPAD key without range change -> MUST rescan on
        // settle.
        bf.onBackfillCancelled(true, true);
        check(
                bf.viewportDeferred && bf.consumeForSettle() && !bf.viewportDeferred,
                "Interrupted unfinished poster backfill marks viewportDeferred so settle rescans even when visible range is unchanged");
        // Unfinished backfill interrupted by occluded page navigation -> MUST rescan on resume.
        bf.onBackfillCancelled(true, true);
        check(
                bf.consumeForResume() && !bf.viewportDeferred,
                "Occluded page pause during unfinished backfill preserves rescan flag until Home resumes");

        // 4. HomeAmbient.AsyncRenderGate + TvTextureSyncState (Item 9): cancelled async render
        // must NOT leave stale background stuck when same target colors or resume arrive later.
        HomeAmbient.AsyncRenderGate gate = new HomeAmbient.AsyncRenderGate();
        HomeAmbient.TvTextureSyncState texState = new HomeAmbient.TvTextureSyncState();
        texState.markCommitted(0xff111111, 0xff222222, 0.75f);
        int s1 = gate.request(0xff333333, 0xff444444, 0.75f);
        check(
                s1 > 0
                        && gate.isCurrent(s1)
                        && gate.isTargetScheduled(0xff333333, 0xff444444, 0.75f)
                        && texState.shouldSkipTransition(
                                0xff333333, 0xff444444, 0xff333333, 0xff444444, 0.75f, false, gate),
                "Active uncancelled async render deduplicates identical in-flight target transition");
        int s2 = gate.request(0xff555555, 0xff666666, 0.75f);
        int s3 = gate.request(0xff777777, 0xff888888, 0.75f);
        check(
                s2 < 0
                        && s3 < 0
                        && !gate.isCurrent(s1)
                        && !gate.isCurrent(-s2)
                        && gate.isCurrent(-s3)
                        && gate.isTargetScheduled(0xff777777, 0xff888888, 0.75f),
                "Burst requests coalesce into single pending slot and invalidate superseded serials");
        int[] next = gate.finishAndTakePending();
        check(
                next != null
                        && next[0] == -s3
                        && next[1] == 0xff777777
                        && next[2] == 0xff888888
                        && gate.isCurrent(next[0]),
                "Completing first render dispatches only the latest coalesced target");
        gate.cancelAll();
        check(
                !gate.isCurrent(next[0])
                        && gate.finishAndTakePending() == null
                        && !gate.isTargetScheduled(0xff777777, 0xff888888, 0.75f)
                        && texState.needsRender(0xff777777, 0xff888888, 0.75f, false)
                        && !texState.shouldSkipTransition(
                                0xff777777, 0xff888888, 0xff777777, 0xff888888, 0.75f, false, gate),
                "After cancelAll before commit, TvTextureSyncState keeps needsRender=true and refuses to skip re-rendering target colors");
        texState.markCommitted(0xff777777, 0xff888888, 0.75f);
        check(
                !texState.needsRender(0xff777777, 0xff888888, 0.75f, false)
                        && texState.shouldSkipTransition(
                                0xff777777, 0xff888888, 0xff777777, 0xff888888, 0.75f, false, gate)
                        && texState.needsRender(0xff777777, 0xff888888, 0.50f, false),
                "After actual bitmap commit, identical colors+strength skip while strength change triggers re-render");

        // 5. MainActivity.trimNonActiveHomeSnapshots keeps active site, evicts stale sites
        Map<String, HomeScreen.Snapshot> homeData = new LinkedHashMap<>();
        HomeScreen.Snapshot activeSnap =
                new HomeScreen.Snapshot(Collections.emptyList(), Collections.emptyList(), "", 1);
        HomeScreen.Snapshot staleSnap1 =
                new HomeScreen.Snapshot(Collections.emptyList(), Collections.emptyList(), "", 1);
        HomeScreen.Snapshot staleSnap2 =
                new HomeScreen.Snapshot(Collections.emptyList(), Collections.emptyList(), "", 1);
        homeData.put("siteA", activeSnap);
        homeData.put("siteB", staleSnap1);
        homeData.put("siteC", staleSnap2);
        MainActivity.trimNonActiveHomeSnapshots(homeData, "siteA");
        check(
                homeData.size() == 1 && homeData.get("siteA") == activeSnap,
                "trimNonActiveHomeSnapshots retains active site snapshot and sheds stale sites");

        // 6. Round 4 vertical scroll fluency, Round-1 spike guards, and focus symmetry checks
        ImageLoader.TvBitmapCommitPacer<String> pacer = new ImageLoader.TvBitmapCommitPacer<>();
        pacer.enqueue("stale", false);
        pacer.enqueue("n1", false);
        pacer.enqueue("n2", false);
        pacer.enqueue("focused", true);
        pacer.enqueue("n3", false);
        pacer.enqueue("n4", false);
        List<String> frame1 = new ArrayList<>();
        int c1 =
                pacer.drainFrame(
                        true,
                        item -> {
                            if ("stale".equals(item)) return false; // stale does not consume budget
                            frame1.add(item);
                            return true;
                        });
        List<String> frame2 = new ArrayList<>();
        int c2 =
                pacer.drainFrame(
                        false,
                        item -> {
                            if ("stale".equals(item)) return false;
                            frame2.add(item);
                            return true;
                        });
        check(
                c1 == ImageLoader.TvBitmapCommitPacer.MAX_COMMITS_NAVIGATING
                        && frame1.equals(Arrays.asList("focused", "n1"))
                        && c2 == ImageLoader.TvBitmapCommitPacer.MAX_COMMITS_IDLE
                        && frame2.equals(Arrays.asList("n2", "n3", "n4"))
                        && pacer.isEmpty()
                        && ImageLoader.shouldSkipPosterFade(true, 28, true)
                        && !ImageLoader.shouldSkipPosterFade(true, 28, false)
                        && !ImageLoader.shouldSkipPosterFade(false, 28, true),
                "Round4 TvBitmapCommitPacer paces 2/frame navigating & 3/frame idle, prioritizes focused card, skips stale free, and skips alpha fade only mid-scroll on TV API<=28");

        check(
                HomeScreen.canSuppressImageRelayout(
                                true,
                                240,
                                360,
                                240,
                                360,
                                android.widget.ImageView.ScaleType.CENTER_CROP)
                        && HomeScreen.canSuppressImageRelayout(
                                true,
                                240,
                                360,
                                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                                android.widget.ImageView.ScaleType.CENTER_CROP)
                        && !HomeScreen.canSuppressImageRelayout(
                                false,
                                240,
                                360,
                                240,
                                360,
                                android.widget.ImageView.ScaleType.CENTER_CROP)
                        && !HomeScreen.canSuppressImageRelayout(
                                true,
                                240,
                                360,
                                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                                360,
                                android.widget.ImageView.ScaleType.CENTER_CROP)
                        && !HomeScreen.canSuppressImageRelayout(
                                true,
                                240,
                                360,
                                240,
                                360,
                                android.widget.ImageView.ScaleType.FIT_CENTER),
                "Round4 AmbientPoster suppresses full-tree requestLayout only when laid out with fixed/MATCH_PARENT CENTER_CROP bounds");

        check(
                !HomeScreen.shouldDeferGridCardPosterLoad(true, 0, false)
                        && !HomeScreen.shouldDeferGridCardPosterLoad(true, 3, false)
                        && HomeScreen.shouldDeferGridCardPosterLoad(true, 4, false)
                        && HomeScreen.shouldDeferGridCardPosterLoad(true, 3, true)
                        && !HomeScreen.shouldDeferGridCardPosterLoad(false, 10, true)
                        && !HomeScreen.shouldPauseIncrementalGridAppend(true, true, 1, 4, 5)
                        && HomeScreen.shouldPauseIncrementalGridAppend(true, true, 1, 5, 5)
                        && !HomeScreen.shouldPauseIncrementalGridAppend(true, true, 3, 5, 5)
                        && !HomeScreen.shouldPauseIncrementalGridAppend(true, false, 1, 8, 5)
                        && HomeScreen.NAVIGATION_QUIET_MS >= 280L
                        && TvScrollView.ViewportLinearLayout.VIEWPORT_OVERSCAN_DP == 48
                        && !TvScrollView.ViewportLinearLayout.shouldUseViewportCulling(8)
                        && !TvScrollView.ViewportLinearLayout.shouldUseViewportCulling(
                                TvScrollView.ViewportLinearLayout.CULL_CHILD_THRESHOLD)
                        && TvScrollView.ViewportLinearLayout.shouldUseViewportCulling(
                                TvScrollView.ViewportLinearLayout.CULL_CHILD_THRESHOLD + 1)
                        && TvV17PosterCard.shouldClearPlaceholderBackground(
                                true, android.widget.ImageView.ScaleType.CENTER_CROP)
                        && !TvV17PosterCard.shouldClearPlaceholderBackground(
                                false, android.widget.ImageView.ScaleType.CENTER_CROP)
                        && !TvV17PosterCard.shouldClearPlaceholderBackground(
                                true, android.widget.ImageView.ScaleType.FIT_CENTER),
                "Round5 HomeScreen defers offscreen row decodes, pauses incremental grid builds, keeps small grids on native HWUI RenderNodes without invalidate churn, activates 48dp culling on tall grids, and clears placeholder overdraw only behind opaque CENTER_CROP bitmaps");

        // 7. Source contract checks for non-blocking UI & rollback preservation
        String homeSrc = readTvSrc("HomeScreen.java");
        String ambientSrc = readTvSrc("HomeAmbient.java");
        String mainSrc = readTvSrc("MainActivity.java");
        String searchSrc = readTvSrc("GlobalSearchScreen.java");
        String cardSrc = readTvSrc("TvV17PosterCard.java");
        String doubanSrc = readTvSrc("DoubanScoreRepository.java");
        String loaderSrc = readTvSrc("ImageLoader.java");
        String dockSrc = readTvSrc("HomeDock.java");
        String scrollSrc = readTvSrc("TvScrollView.java");
        String soundSrc = readTvSrc("TvFocusSound.java");
        check(
                homeSrc.contains("POSTER_BACKFILL_FRAME_BUDGET_NS")
                        && homeSrc.contains("pauseForOccludedPage()")
                        && homeSrc.contains("trimOccludedCaches(")
                        && homeSrc.contains("ImmersivePoster.peekBottomEdgeColors(")
                        && homeSrc.contains("HeroBackdropStageView")
                        && homeSrc.contains("PorterDuff.Mode.DST_IN")
                        && homeSrc.contains("flushNextGridRowForFocus()")
                        && homeSrc.contains("enqueuePostNavigationUi(")
                        && homeSrc.contains("MarcoHomePerf")
                        && homeSrc.contains("OnDrawListener")
                        && homeSrc.contains("draw_us=")
                        && homeSrc.contains("grid_batch t_ms=")
                        && homeSrc.contains("backfill_pump t_ms=")
                        && mainSrc.contains("perfKeyEntryNs = System.nanoTime()"),
                "HomeScreen batches visible backfill, deduplicates Hero colors, flushes grid row on DOWN, pauses occluded work, preserves Hero mask, and logs true key-entry-to-OnDrawListener MarcoHomePerf timeline");
        check(
                ambientSrc.contains("asyncTvTextureEnabled")
                        && ambientSrc.contains("Bitmap.Config.ARGB_8888")
                        && ambientSrc.contains("TV_FIELD_POOL")
                        && ambientSrc.contains("trimMemory(int level)")
                        && ambientSrc.contains("public boolean isOpaque()"),
                "HomeAmbient supports async ARGB_8888 exclusive rendering, opaque TV overdraw elimination, sync fallback, and memory trimming");
        check(
                cardSrc.contains("innerArt.setClipToOutline(false)")
                        && cardSrc.contains("onPosterBitmapBound(")
                        && cardSrc.contains("onPosterBitmapCleared(")
                        && doubanSrc.contains("HomeScreen.isHomeNavigating(host)")
                        && loaderSrc.contains("TvBitmapCommitPacer")
                        && loaderSrc.contains("poster_commit t_ms=")
                        && loaderSrc.contains("onPosterBitmapBound(")
                        && dockSrc.contains("nextCompact == topCompactTarget")
                        && dockSrc.contains("if (!newInDock && !oldInDock) return;")
                        && scrollSrc.contains("setVerticalScrollBarEnabled(false)")
                        && scrollSrc.contains("setClipChildren(true)")
                        && !scrollSrc.contains("if (focusFrame != null) focusFrame.draw(canvas)")
                        && soundSrc.contains("playAsync(")
                        && soundSrc.contains("OnSharedPreferenceChangeListener"),
                "Round5 eliminates double poster outline clips, placeholder background overdraw behind opaque bitmaps, TvScrollView dispatchDraw DisplayList re-record, synchronous AudioFlinger Binder IPC in TvFocusSound, redundant HomeDock focus/scroll work, and mid-scroll Douban relayouts");
        check(
                mainSrc.contains("TvMemoryBudget.current(this)")
                        && mainSrc.contains("pauseForOccludedPage()")
                        && mainSrc.contains("trimOccludedCaches(")
                        && searchSrc.contains("trimOccludedMemory("),
                "MainActivity and GlobalSearchScreen wire unified memory budget and occluded-page hygiene");

        // 8. Round 6 cold-launch first-scroll & diagnostics behavioral tests
        check(
                MainActivity.shouldDeferColdStartupTask(
                                false, false, false, 10_000L, 0L, 4000L, 0, 8)
                        && MainActivity.shouldDeferColdStartupTask(
                                true, true, false, 10_000L, 0L, 4000L, 0, 8)
                        && MainActivity.shouldDeferColdStartupTask(
                                true, false, true, 10_000L, 0L, 4000L, 0, 8)
                        && MainActivity.shouldDeferColdStartupTask(
                                true, false, false, 10_000L, 8_000L, 4000L, 0, 8)
                        && !MainActivity.shouldDeferColdStartupTask(
                                true, false, false, 15_000L, 8_000L, 4000L, 0, 8)
                        && !MainActivity.shouldDeferColdStartupTask(
                                true, false, true, 10_000L, 9_500L, 4000L, 8, 8)
                        && MainActivity.TV_BG_SERVICES_INITIAL_DELAY_MS >= 8000L
                        && MainActivity.TV_MAINTENANCE_INITIAL_DELAY_MS >= 12000L
                        && MainActivity.TV_PHONETIC_INITIAL_DELAY_MS >= 15000L,
                "Round6 shouldDeferColdStartupTask gates TV cold-start jobs while layout/modal/navigating/interacting and caps retries");

        check(
                MainActivity.computePerfElapsedMs(2_500_000_000L, 1_000_000_000L, 500_000_000L)
                                == 1500L
                        && MainActivity.computePerfElapsedMs(2_500_000_000L, 0L, 500_000_000L)
                                == 2000L
                        && MainActivity.computePerfElapsedMs(500_000_000L, 1_000_000_000L, 0L) == 0L
                        && HomeScreen.isTargetRectInViewport(200, 700, 1080)
                        && HomeScreen.isTargetRectInViewport(-100, 50, 1080)
                        && !HomeScreen.isTargetRectInViewport(1080, 1400, 1080)
                        && !HomeScreen.isTargetRectInViewport(-400, 0, 1080),
                "Round6 perfHomeElapsedMs never returns -1 and isTargetRectInViewport classifies visible vs offscreen cards");

        String hexSample = ImageLoader.diskCacheKeyName("https://example.invalid/poster.jpg");
        byte[] refHash =
                java.security.MessageDigest.getInstance("SHA-256")
                        .digest(
                                "https://example.invalid/poster.jpg"
                                        .getBytes(StandardCharsets.UTF_8));
        StringBuilder expectedKey = new StringBuilder(36);
        for (int i = 0; i < 16; i++) {
            expectedKey.append(String.format(java.util.Locale.ROOT, "%02x", refHash[i] & 255));
        }
        expectedKey.append(".img");
        check(
                expectedKey.toString().equals(hexSample)
                        && !ImageLoader.shouldAllowSyncDiskStatOnLookup(false, true)
                        && ImageLoader.shouldAllowSyncDiskStatOnLookup(false, false)
                        && !ImageLoader.shouldAllowSyncDiskStatOnLookup(true, false)
                        && DoubanScoreRepository.shouldDeferDiskSave(5000L, 2000L, false)
                        && !DoubanScoreRepository.shouldDeferDiskSave(8000L, 2000L, false)
                        && DoubanScoreRepository.shouldDeferDiskSave(9000L, 2000L, true),
                "Round6 ImageLoader fast hex matches SHA-256 reference, blocks UI-thread disk stat before index ready, and DoubanScoreRepository debounces burst disk writes");

        check(
                homeSrc.contains("Api24FrameMetricsHook")
                        && homeSrc.contains("_present#%d")
                        && homeSrc.contains("scroll_settle t_ms=")
                        && homeSrc.contains("in_viewport=")
                        && homeSrc.contains("setOffscreenLayerActive(")
                        && homeSrc.contains("triggerFocusedPosterOnFocus(")
                        && homeSrc.contains("scheduleSilentHomeRefresh()")
                        && doubanSrc.contains("DISK_LOAD_LATCH")
                        && doubanSrc.contains("prewarmDiskCacheAsync(")
                        && scrollSrc.contains("onMotionSettled"),
                "Round6 wires FrameMetrics presentation & scroll_settle traces, releases offscreen Hero hardware FBO, avoids focus-path sync poster decode, and prewarms Douban disk cache before cold fetches");

        // 9. Round 7 Home background refresh serialization, non-disruptive sync, and mid-scroll
        // deferral
        check(
                MainActivity.shouldDeferColdStartupTaskWithGap(
                                true, false, false, 30_000L, 10_000L, 4000L, 28_000L, 4500L, 0, 24)
                        && !MainActivity.shouldDeferColdStartupTaskWithGap(
                                true, false, false, 33_000L, 10_000L, 4000L, 28_000L, 4500L, 0, 24)
                        && !MainActivity.shouldDeferColdStartupTaskWithGap(
                                true, false, false, 30_000L, 10_000L, 4000L, 0L, 4500L, 0, 24)
                        && !MainActivity.shouldDeferColdStartupTaskWithGap(
                                true, false, false, 30_000L, 10_000L, 4000L, 29_000L, 4500L, 24, 24)
                        && MainActivity.TV_BG_TASK_GAP_MS >= 4000L
                        && MainActivity.TV_STARTUP_MAX_DEFERS >= 20,
                "Round7 shouldDeferColdStartupTaskWithGap enforces global inter-task cooldown to prevent post-scroll thundering herd while bounding retries");

        check(
                MainActivity.shouldDeferBackgroundHomeReload(
                                true, true, true, false, 20_000L, 10_000L, 4000L)
                        && MainActivity.shouldDeferBackgroundHomeReload(
                                true, true, false, true, 20_000L, 10_000L, 4000L)
                        && MainActivity.shouldDeferBackgroundHomeReload(
                                true, true, false, false, 13_000L, 10_000L, 4000L)
                        && !MainActivity.shouldDeferBackgroundHomeReload(
                                true, true, false, false, 15_000L, 10_000L, 4000L)
                        && !MainActivity.shouldDeferBackgroundHomeReload(
                                true, false, true, false, 11_000L, 10_000L, 4000L)
                        && !MainActivity.shouldDeferBackgroundHomeReload(
                                false, true, true, false, 11_000L, 10_000L, 4000L),
                "Round7 shouldDeferBackgroundHomeReload defers passive TV Home reloads while scrolling, modal open, or recently interacting");

        String cloudSrc = readTvSrc("CloudSyncDialog.java");
        String sourceCtrlSrc = readTvSrc("SourceController.java");
        String sourcePickerSrc = readTvSrc("SourcePicker.java");
        String catalogSrc = readTvSrc("CatalogScreen.java");
        check(
                cloudSrc.contains("act.applyBackgroundHomeDataSync(\"cloud_sync\", false)")
                        && cloudSrc.contains("a.deferBackgroundHomeAction(")
                        && sourceCtrlSrc.contains("a.deferBackgroundHomeAction(")
                        && sourceCtrlSrc.contains("a.applyBackgroundHomeDataSync(")
                        && sourcePickerSrc.contains("a.tryClaimColdStartupTaskSlot(")
                        && catalogSrc.contains("a.tryClaimColdStartupTaskSlot(")
                        && homeSrc.contains("a.tryClaimColdStartupTaskSlot(")
                        && homeSrc.contains("void refreshCuratedHistoryInPlaceIfIdle()")
                        && homeSrc.contains("boolean hasPendingVideoFocus(")
                        && homeSrc.contains("pendingLoadedPageTask = applyLoadedPage;")
                        && mainSrc.contains("void applyBackgroundHomeDataSync(")
                        && mainSrc.contains("s.retainedHome.hasPendingVideoFocus(s.focus)"),
                "Round7 serializes all TV startup background jobs, prevents mid-scroll Home teardown/focus-drop from passive syncs, and defers mid-scroll background pagination");

        // 10. Round 8 Home continuous-scroll contention elimination:
        // active startup task serialization, never bypassing homeNavigating/quietWindow at
        // maxDefers,
        // constrained-TV offscreen prewarm gating, phantom settle pagination guard, and background
        // priority update / FrameMetrics isolation.
        check(
                MainActivity.shouldDeferColdStartupTaskWithActivity(
                                true, false, true, 0, 90_000L, 10_000L, 4000L, 0L, 4500L, 99, 24)
                        && MainActivity.shouldDeferColdStartupTaskWithActivity(
                                true, false, false, 1, 90_000L, 10_000L, 4000L, 0L, 4500L, 99, 24)
                        && MainActivity.shouldDeferColdStartupTaskWithActivity(
                                true, false, false, 0, 12_000L, 10_000L, 4000L, 0L, 4500L, 99, 24)
                        && !MainActivity.shouldDeferColdStartupTaskWithActivity(
                                true, false, false, 0, 20_000L, 10_000L, 4000L, 19_000L, 4500L, 24,
                                24)
                        && MainActivity.shouldDeferColdStartupTaskWithActivity(
                                true, false, false, 0, 20_000L, 10_000L, 4000L, 19_000L, 4500L, 2,
                                24),
                "Round8 shouldDeferColdStartupTaskWithActivity never bypasses active scroll, recent keypress, or running startup task even after maxDefers while preventing idle cooldown starvation");

        check(
                !SourcePicker.shouldPrewarmOffscreenDialogViews(true, true)
                        && SourcePicker.shouldPrewarmOffscreenDialogViews(true, false)
                        && !SourcePicker.shouldPrewarmOffscreenDialogViews(false, false)
                        && !CatalogScreen.shouldAttachOffscreenHistoryHost(true, true)
                        && CatalogScreen.shouldAttachOffscreenHistoryHost(true, false)
                        && !CatalogScreen.shouldAttachOffscreenHistoryHost(false, false),
                "Round8 constrained-TV offscreen Dialog/History host prewarm guards skip heavy UI inflation during Home idle while preserving unconstrained TV behavior");

        check(
                !HomeScreen.shouldTriggerAutoLoadMoreOnSettle(0, 4, 800, 320)
                        && !HomeScreen.shouldTriggerAutoLoadMoreOnSettle(1, 4, 500, 320)
                        && HomeScreen.shouldTriggerAutoLoadMoreOnSettle(2, 4, 500, 320)
                        && HomeScreen.shouldTriggerAutoLoadMoreOnSettle(3, 4, 500, 320)
                        && HomeScreen.shouldTriggerAutoLoadMoreOnSettle(0, 4, 200, 320)
                        && !HomeScreen.shouldTriggerAutoLoadMoreOnSettle(0, 0, 0, 320),
                "Round8 shouldTriggerAutoLoadMoreOnSettle prevents phantom page-2 pagination when focus has returned to row 0 after a quick downward burst");

        String updateSrc = readTvSrc("UpdateManager.java");
        check(
                updateSrc.contains("THREAD_PRIORITY_BACKGROUND")
                        && updateSrc.contains("tv-update-check")
                        && updateSrc.contains("boolean automatic(Runnable onFinished)")
                        && mainSrc.contains("beginColdStartupTask(")
                        && mainSrc.contains("endColdStartupTask(")
                        && mainSrc.contains("ui_us=")
                        && homeSrc.contains("marco-frame-metrics")
                        && homeSrc.contains("shouldTriggerAutoLoadMoreOnSettle(")
                        && homeSrc.contains("a.logHomePerfBg(\"load_more\", \"start\""),
                "Round8 moves UpdateManager and FrameMetrics logging to background priority threads and logs start/end/ui_us for all Home background jobs");

        // 11. Library focus spring smoothness (normal taps animate on API <= 28; only rapid
        // hold/mash
        // bursts snap) and settled poster ambient follow in library grid.
        int navStreak0 = HomeScreen.nextRapidNavKeyStreak(0, 600L, 0);
        int navStreak1 = HomeScreen.nextRapidNavKeyStreak(0, 90L, navStreak0);
        int navStreak2 = HomeScreen.nextRapidNavKeyStreak(0, 90L, navStreak1);
        int navStreakReset = HomeScreen.nextRapidNavKeyStreak(0, 220L, navStreak2);
        int navStreakRepeat = HomeScreen.nextRapidNavKeyStreak(1, 500L, 0);
        check(
                navStreak0 == 0
                        && !HomeScreen.isRapidNavKeyBurst(0, navStreak0)
                        && navStreak1 == 1
                        && !HomeScreen.isRapidNavKeyBurst(0, navStreak1)
                        && navStreak2 == HomeScreen.RAPID_NAV_KEY_STREAK_THRESHOLD
                        && HomeScreen.isRapidNavKeyBurst(0, navStreak2)
                        && navStreakReset == 0
                        && !HomeScreen.isRapidNavKeyBurst(0, navStreakReset)
                        && HomeScreen.isRapidNavKeyBurst(1, navStreakRepeat),
                "HomeScreen rapid-key detector preserves spring animation for single/double/normal taps and only enters burst mode on key repeat or sustained <=125ms mashing");

        check(
                !TvV17PosterCard.shouldSnapPosterLift(28, false, false)
                        && TvV17PosterCard.shouldSnapPosterLift(28, false, true)
                        && !TvV17PosterCard.shouldSnapPosterLift(29, false, true)
                        && TvV17PosterCard.shouldSnapPosterLift(33, true, false),
                "TvV17PosterCard keeps smooth MotionSpring lift for normal library moves on API <= 28 and snaps only during rapid bursts or reduced motion");

        check(
                !HomeScreen.shouldSyncFocusedPosterAmbientOnSettle(true, 0, 988, true)
                        && !HomeScreen.shouldSyncFocusedPosterAmbientOnSettle(true, 600, 988, true)
                        && HomeScreen.shouldSyncFocusedPosterAmbientOnSettle(true, 800, 988, true)
                        && !HomeScreen.shouldSyncFocusedPosterAmbientOnSettle(true, 800, 988, false)
                        && HomeScreen.shouldSyncFocusedPosterAmbientOnSettle(false, 0, 988, true),
                "HomeScreen settleNavigation syncs focused library poster ambient once scrolled past hero zone while preserving hero single-source color truth");

        check(
                homeSrc.contains("home.recordNavKeyDown(event.getRepeatCount());")
                        && homeSrc.contains("shouldSyncFocusedPosterAmbientOnSettle(")
                        && homeSrc.contains("ambient.follow(focusedPoster);")
                        && cardSrc.contains("shouldSnapPosterLift(Build.VERSION.SDK_INT,")
                        && cardSrc.contains("isRapidKeyNavigating()"),
                "HomeScreen and TvV17PosterCard wire rapid-key lift snapping and settled poster ambient follow");

        // 12. Library continuous auto-pagination without swallowing items, detail title software
        // bitmap rasterization + finite scroll-cue hint, and VOD highest-bitrate preservation.
        check(
                HomeScreen.computeNextWindowStart(0, 360, 116, 136, false) == 0
                        && HomeScreen.computeNextWindowStart(0, 360, 350, 370, true) == 0
                        && HomeScreen.computeNextWindowStart(0, 360, 360, 380, false) == 0
                        && HomeScreen.computeNextWindowStart(0, 360, 360, 380, true) == 360
                        && HomeScreen.computeNextWindowStart(0, 360, 380, 400, true) == 360
                        && HomeScreen.computeNextWindowStart(360, 360, 720, 720, true) == 360,
                "HomeScreen.computeNextWindowStart never auto-wipes an in-progress window or skips buffered items across page boundaries");

        check(
                !HomeScreen.shouldProactivelyPrefetchNextPage(true, 0, 4, 200, 260)
                        && !HomeScreen.shouldProactivelyPrefetchNextPage(true, -1, 4, 200, 260)
                        && HomeScreen.shouldProactivelyPrefetchNextPage(true, 1, 4, -1, 260)
                        && !HomeScreen.shouldProactivelyPrefetchNextPage(true, 7, 12, -1, 260)
                        && HomeScreen.shouldProactivelyPrefetchNextPage(true, 8, 12, -1, 260)
                        && HomeScreen.shouldProactivelyPrefetchNextPage(false, -1, 12, 200, 260)
                        && !HomeScreen.shouldProactivelyPrefetchNextPage(false, -1, 12, 400, 260)
                        && !HomeScreen.shouldProactivelyPrefetchNextPage(true, 0, 0, 0, 260),
                "HomeScreen.shouldProactivelyPrefetchNextPage starts background fetch 4 rows ahead on TV only when focused inside library rows >= 1 (never on category tab / shelf / row 0)");

        Cms.Listing omittedPc =
                Cms.listing("{\"page\":1,\"list\":[{\"vod_id\":\"1\",\"vod_name\":\"A\"}]}");
        Cms.Listing explicitPc =
                Cms.listing(
                        "{\"page\":1,\"pagecount\":1,\"list\":[{\"vod_id\":\"1\",\"vod_name\":\"A\"}]}");
        check(
                !omittedPc.pageCountExplicit
                        && explicitPc.pageCountExplicit
                        && HomeScreen.MIN_IMPLICIT_PAGE_PROBE_ITEMS == 8
                        && HomeScreen.resolveEffectivePageCount(
                                        1, 1, false, 12, HomeScreen.MIN_IMPLICIT_PAGE_PROBE_ITEMS)
                                == 2
                        && HomeScreen.resolveEffectivePageCount(
                                        1, 1, true, 20, HomeScreen.MIN_IMPLICIT_PAGE_PROBE_ITEMS)
                                == 1
                        && HomeScreen.resolveEffectivePageCount(
                                        1, 1, false, 3, HomeScreen.MIN_IMPLICIT_PAGE_PROBE_ITEMS)
                                == 1
                        && HomeScreen.resolveEffectivePageCount(
                                        2, 5, true, 0, HomeScreen.MIN_IMPLICIT_PAGE_PROBE_ITEMS)
                                == 2,
                "Cms.listing pageCountExplicit and HomeScreen.resolveEffectivePageCount use column-independent threshold so 10/12/15-item spiders paginate on 6-8 column TV grids");

        check(
                HomeScreen.resolveWindowCap(true, true) == HomeScreen.LOW_RAM_TV_RETAINED_CARDS
                        && HomeScreen.resolveWindowCap(true, false) == HomeScreen.MAX_RETAINED_CARDS
                        && HomeScreen.resolveWindowCap(false, true) == HomeScreen.MAX_RETAINED_CARDS
                        && homeSrc.contains(
                                "resolveWindowCap(a != null && a.isTvDevice(), a != null && a.isLowRamTv())")
                        && homeSrc.contains("int column = (index - state.windowStart) % COLUMNS;")
                        && homeSrc.contains("wireNavigation(wireStartRow);")
                        && homeSrc.contains("pendingLoadedPageTask")
                        && homeSrc.contains("cancelPendingLoadedPageTask(true);")
                        && homeSrc.contains("flushPendingLoadedPageTask();")
                        && homeSrc.contains("|| pendingGrid != null")
                        && homeSrc.contains("maybePrefetchNextPage();"),
                "HomeScreen enforces low-RAM window cap, offscreen poster unbinding, single-slot pendingLoadedPageTask lifecycle safety, rendered-window gate, window-relative columns, and full previous-row focus re-wiring");

        String keyA =
                TvArtisticTitleView.buildCalligraphyRasterKey(
                        "功夫",
                        "2004",
                        400,
                        90,
                        TvArtisticTitleView.STYLE_GILDED,
                        false,
                        false,
                        0,
                        42f,
                        2.0f,
                        2.0f);
        String keyB =
                TvArtisticTitleView.buildCalligraphyRasterKey(
                        "功夫",
                        "2004",
                        400,
                        90,
                        TvArtisticTitleView.STYLE_WARM_JADE,
                        false,
                        false,
                        0,
                        42f,
                        2.0f,
                        2.0f);
        String keyCol1 =
                TvArtisticTitleView.buildCalligraphyRasterKey(
                        "A|B",
                        "C",
                        400,
                        90,
                        TvArtisticTitleView.STYLE_GILDED,
                        false,
                        false,
                        0,
                        42f,
                        2.0f,
                        2.0f);
        String keyCol2 =
                TvArtisticTitleView.buildCalligraphyRasterKey(
                        "A",
                        "B|C",
                        400,
                        90,
                        TvArtisticTitleView.STYLE_GILDED,
                        false,
                        false,
                        0,
                        42f,
                        2.0f,
                        2.0f);
        String keyScale =
                TvArtisticTitleView.buildCalligraphyRasterKey(
                        "功夫",
                        "2004",
                        400,
                        90,
                        TvArtisticTitleView.STYLE_GILDED,
                        false,
                        false,
                        0,
                        42f,
                        2.0f,
                        2.4f);
        String titleSrc = readTvSrc("TvArtisticTitleView.java");
        String detailSrc = readTvSrc("TvV17DetailScreen.java");
        check(
                TvArtisticTitleView.canRasterizeCalligraphyToBitmap(400, 90)
                        && TvArtisticTitleView.canRasterizeCalligraphyToBitmap(1600, 220)
                        && !TvArtisticTitleView.canRasterizeCalligraphyToBitmap(0, 90)
                        && !TvArtisticTitleView.canRasterizeCalligraphyToBitmap(2000, 90)
                        && !TvArtisticTitleView.canRasterizeCalligraphyToBitmap(1920, 400)
                        && !keyA.equals(keyB)
                        && !keyCol1.equals(keyCol2)
                        && !keyA.equals(keyScale)
                        && titleSrc.contains(
                                "Bitmap.createBitmap(rasterW, rasterH, Bitmap.Config.ARGB_8888)")
                        && !titleSrc.contains("rasterBitmap.recycle()")
                        && !titleSrc.contains("rasterBitmap.eraseColor(")
                        && titleSrc.contains("releaseRasterBitmap()")
                        && TvV17DetailScreen.SCROLL_CUE_BOB_REPEAT_COUNT > 0
                        && TvV17DetailScreen.SCROLL_CUE_BOB_REPEAT_COUNT <= 6
                        && !detailSrc.contains("ValueAnimator.INFINITE"),
                "TvArtisticTitleView uses tight bleed-padded immutable ARGB_8888 bitmaps (no sync recycle/in-place mutation, collision-free scaledDensity key) and TvV17DetailScreen stops idle 60fps infinite bobbing");

        String playerSrc = readTvSrc("MoviePlayer.java");
        String controlsSrc = readTvSrc("PlaybackControls.java");
        String switcherSrc = readTvSrc("TvInPlayerSourceSwitcher.java");
        String cloudSrc2 = readTvSrc("TvCloudShareResolver.java");
        check(
                MoviePlayer.shouldForceHighestSupportedBitrate(false, false, true)
                        && !MoviePlayer.shouldForceHighestSupportedBitrate(false, true, false)
                        && MoviePlayer.shouldForceHighestSupportedBitrate(true, true, false)
                        && !MoviePlayer.shouldForceHighestSupportedBitrate(true, false, true)
                        && MoviePlayer.TRACK_ADAPTIVE_ABR == -3
                        && TvCloudShareResolver.LOCAL_PROXY_PROBE_CONNECT_TIMEOUT_MS == 1500
                        && TvCloudShareResolver.LOCAL_PROXY_PROBE_READ_TIMEOUT_MS == 6500
                        && TvCloudShareResolver.LOCAL_PROXY_PROBE_DEADLINE_MS == 6500
                        && playerSrc.contains("shouldForceHighestSupportedBitrate(")
                        && playerSrc.contains("hasManualVideoTrackOverride()")
                        && controlsSrc.contains("TRACK_ADAPTIVE_ABR")
                        && controlsSrc.contains("hasManualVideoTrackOverride()")
                        && switcherSrc.contains("TRACK_ADAPTIVE_ABR")
                        && switcherSrc.contains("hasManualVideoTrackOverride()")
                        && cloudSrc2.contains("LOCAL_PROXY_PROBE_CLIENT")
                        && cloudSrc2.contains("callTimeout(remMs")
                        && cloudSrc2.contains("ProxyAddress.isLoopbackHost(host)")
                        && homeSrc.contains(
                                "if ((curatedHost != null || a.isTvDevice()) && scrolling)"),
                "MoviePlayer defaults VOD multi-variant streams to highest supported bitrate with explicit ABR menu escape hatch and accurate manual-override checkmarks, and TvCloudShareResolver uses OkHttp callTimeout + IPv6-safe loopback check");

        check(
                HomeAmbient.tvPosterFollowDelayMs(true, false, false) == 0L
                        && HomeAmbient.tvPosterFollowDelayMs(false, true, false) == 0L
                        && HomeAmbient.tvPosterFollowDelayMs(false, false, true) == 0L
                        && HomeAmbient.tvPosterFollowDelayMs(false, false, false) == 24L
                        && "https://img.example/a.jpg"
                                .equals(
                                        HomeAmbient.resolvePosterColorCacheKey(
                                                " https://img.example/a.jpg ", 123))
                        && "bmp:123".equals(HomeAmbient.resolvePosterColorCacheKey(null, 123))
                        && "bmp:456".equals(HomeAmbient.resolvePosterColorCacheKey("   ", 456))
                        && !HomeScreen.shouldPauseAmbientForNavigation(true, false, true, 800, 988)
                        && HomeScreen.shouldPauseAmbientForNavigation(true, true, true, 800, 988)
                        && HomeScreen.shouldPauseAmbientForNavigation(true, false, true, 200, 988)
                        && !HomeScreen.shouldPauseAmbientForNavigation(true, false, false, 0, 0)
                        && !HomeScreen.shouldPauseAmbientForNavigation(false, true, true, 0, 988)
                        && ambientSrc.contains("a.isTvDevice() ? TV_FIELD_POOL : a.artwork")
                        && !ambientSrc.contains("oldPrev.recycle()")
                        && ambientSrc.contains("tvSampleSerial.get() == sampleToken")
                        && ambientSrc.contains("void clearDeferredColors()")
                        && homeSrc.contains("shouldPauseAmbientForNavigation(")
                        && homeSrc.contains("ambient.clearDeferredColors();"),
                "HomeAmbient responds immediately on normal library focus moves (0ms cached/settled, 24ms uncached on dedicated TV_FIELD_POOL) without RenderThread recycle races, Hero saveLayer FBOs, stale Hero flashes, or burst-to-steady freezes");

        System.out.println("OK " + checks + " TV P0 fluency checks passed");
    }
}
