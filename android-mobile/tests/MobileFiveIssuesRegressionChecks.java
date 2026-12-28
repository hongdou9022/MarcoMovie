package com.pilipala.marcomovie;

import com.pilipala.marcomovie.MobilePostureLayout.Posture;
import com.pilipala.marcomovie.MobilePostureLayout.Spec;
import com.pilipala.marcomovie.MobileWindowState.FoldFeatureInfo;
import com.pilipala.marcomovie.MobileWindowState.InsetsPx;
import com.pilipala.marcomovie.MobileWindowState.WindowSnapshot;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure-JVM regression suite covering the Android Mobile user feedback batch:
 * 1. Tablet landscape detail page left-right two-column layout (top-left mini-player/preview +
 *    title/synopsis/cast below; right column routes, episodes & download).
 * 2. High-FPS accelerated playback smoothness across Media3 and MPV.
 * 3. Tab switching (发现/我的), post-PiP/back transitions, and 7-8 multi-repo (500 sites) scaling.
 * 4. Playlist / catalog ("片单") site empty detail fallback to cross-source playable matching.
 */
public final class MobileFiveIssuesRegressionChecks {
    private static int passed;
    private static int failed;

    private static void check(boolean cond, String label) {
        if (cond) {
            passed++;
            System.out.println("PASS: " + label);
        } else {
            failed++;
            System.err.println("FAIL: " + label);
        }
    }

    private static String readUtf8(Path root, String rel) throws Exception {
        return new String(Files.readAllBytes(root.resolve(rel)), StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        Path root = Paths.get(args.length > 0 ? args[0] : ".").toAbsolutePath().normalize();
        test1_TabletLandscapeTwoColumnDetail(root);
        test2_HighFpsSpeedPlaybackPolicies(root);
        test3_MultiRepoHistoryAndTabPerf(root);
        test4_PlaylistSiteEmptyDetailFallback(root);
        System.out.println(
                "MobileFiveIssuesRegressionChecks summary: passed=" + passed + " failed=" + failed);
        if (failed > 0) System.exit(1);
    }

    private static void test1_TabletLandscapeTwoColumnDetail(Path root) throws Exception {
        float d = 2f;
        InsetsPx bars = new InsetsPx(0, Math.round(24 * d), 0, Math.round(24 * d));
        int[][] viewports = {{1024, 768}, {1280, 800}, {1440, 900}};
        for (int[] vp : viewports) {
            WindowSnapshot snap =
                    new WindowSnapshot(
                            Math.round(vp[0] * d),
                            Math.round(vp[1] * d),
                            d,
                            1f,
                            bars,
                            InsetsPx.EMPTY,
                            Collections.emptyList(),
                            FoldFeatureInfo.NONE,
                            false,
                            false);
            Spec spec = MobilePostureLayout.compute(snap, 0, 0, 0, 0);
            check(
                    spec.posture == Posture.TABLET_LANDSCAPE
                            && spec.detailIsTwoPane
                            && !spec.primaryPanePx.intersects(spec.secondaryPanePx)
                            && spec.primaryPanePx.width() > 0
                            && spec.secondaryPanePx.width() >= spec.primaryPanePx.width()
                            && spec.detailMediaSlotPx.left == spec.primaryPanePx.left
                            && spec.detailMediaSlotPx.right == spec.primaryPanePx.right
                            && Math.abs(
                                            spec.detailMediaSlotPx.height()
                                                    - Math.round(
                                                            spec.primaryPanePx.width() * 9f / 16f))
                                    <= 2,
                    "#1 Tablet landscape "
                            + vp[0]
                            + "x"
                            + vp[1]
                            + " activates non-overlapping two-pane detail with 16:9 left media slot");
        }

        String detailSrc =
                readUtf8(
                        root,
                        "android-mobile/src/main/java/com/pilipala/marcomovie/MobileDetailScreen.java");
        check(
                detailSrc.contains("static boolean isTabletLandscapeTwoPane(")
                        && detailSrc.contains(
                                "kind == DETAIL_KIND_TWO_PANE\n                    && prevLayoutKind == DETAIL_KIND_TWO_PANE")
                        && detailSrc.contains("detail-cast-text")
                        && detailSrc.contains("tabletLandCastVisible ? View.VISIBLE : View.GONE")
                        && detailSrc.contains(
                                "(playingInline || tabletLandTwoPane) ? View.VISIBLE : View.GONE")
                        && detailSrc.contains("applyHeroPillsTheme("),
                "#1 wiring: Tablet landscape two-pane preserves inline player in-place, shows cast & right-column download, and adapts Day/Night title/pill ink");
    }

    private static void test2_HighFpsSpeedPlaybackPolicies(Path root) throws Exception {
        // Media3 operating rate policy
        float rate60x2 = DecoderRenderersFactory.resolveCodecOperatingRate(2.0f, 60f, 240f, false);
        float rate60x3 = DecoderRenderersFactory.resolveCodecOperatingRate(3.0f, 60f, 240f, false);
        float rate120x3Clamped =
                DecoderRenderersFactory.resolveCodecOperatingRate(3.0f, 120f, 180f, false);
        float rateUnknown2x =
                DecoderRenderersFactory.resolveCodecOperatingRate(2.0f, -1f, -1f, false);
        float rateUnknown1x =
                DecoderRenderersFactory.resolveCodecOperatingRate(1.0f, -1f, -1f, false);
        float rateSw2x = DecoderRenderersFactory.resolveCodecOperatingRate(2.0f, 60f, 240f, true);
        check(
                rate60x2 >= 120f
                        && rate60x2 <= 130f
                        && rate60x3 >= 180f
                        && rate60x3 <= 195f
                        && rate120x3Clamped == 180f
                        && rateUnknown2x >= 120f
                        && rateUnknown1x == -1f
                        && rateSw2x == -1f,
                "#2A Media3 operating rate boosts HLS unknown-fps at 2x, clamps to HW ceiling, and stays unset for SW/1x");

        // Media3 high-FPS frame thinning on 60Hz display
        // 60fps stream (16_667us PTS step) at 2.0x on 60Hz display -> effective 120fps (>64.8Hz)
        // minPtsStepUs = (1_000_000 * 2 / 60) * 0.85 = 28_333us -> skip 16_667us, keep 33_334us
        check(
                DecoderRenderersFactory.shouldThinHighFpsOutputFrame(
                                2.0f, 60f, 60f, 116_667L, 100_000L, false, false)
                        && !DecoderRenderersFactory.shouldThinHighFpsOutputFrame(
                                2.0f, 60f, 60f, 133_334L, 100_000L, false, false)
                        && !DecoderRenderersFactory.shouldThinHighFpsOutputFrame(
                                1.0f, 60f, 60f, 116_667L, 100_000L, false, false)
                        && !DecoderRenderersFactory.shouldThinHighFpsOutputFrame(
                                2.0f, 24f, 60f, 141_667L, 100_000L, false, false)
                        && !DecoderRenderersFactory.shouldThinHighFpsOutputFrame(
                                2.0f, 60f, 60f, 116_667L, 100_000L, true, false),
                "#2B Media3 high-FPS output thinning drops redundant >displayHz frames smoothly without affecting 1x, 24fps, or last frame");

        check(
                DecoderRenderersFactory.resolveKeyframeDropThresholdUs(2.0f, 60f) == -1_250_000L
                        && DecoderRenderersFactory.resolveKeyframeDropThresholdUs(1.0f, 60f)
                                == -500_000L
                        && DecoderRenderersFactory.resolveKeyframeDropThresholdUs(1.0f, 24f)
                                == -500_000L,
                "#2C Media3 widens keyframe-flush threshold to -1.25s during high-FPS speed-up");

        // MPV high-FPS speed tuning
        MpvPlayer.HighFpsSpeedTuning mpvNormal =
                MpvPlayer.resolveHighFpsSpeedTuning(1.0f, 60.0, "mediacodec-copy");
        MpvPlayer.HighFpsSpeedTuning mpv60x15Hw =
                MpvPlayer.resolveHighFpsSpeedTuning(1.5f, 60.0, "mediacodec");
        MpvPlayer.HighFpsSpeedTuning mpv60x20Hw =
                MpvPlayer.resolveHighFpsSpeedTuning(2.0f, 60.0, "mediacodec");
        MpvPlayer.HighFpsSpeedTuning mpv60x20Copy =
                MpvPlayer.resolveHighFpsSpeedTuning(2.0f, 60.0, "mediacodec-copy");
        MpvPlayer.HighFpsSpeedTuning mpv120x15Hw =
                MpvPlayer.resolveHighFpsSpeedTuning(1.5f, 120.0, "mediacodec");
        check(
                "vo".equals(mpvNormal.framedrop)
                        && "default".equals(mpvNormal.lavcFramedrop)
                        && "decoder+vo".equals(mpv60x15Hw.framedrop)
                        && "decoder+vo".equals(mpv60x20Hw.framedrop)
                        && "nonref".equals(mpv60x20Hw.lavcFramedrop)
                        && "nonref".equals(mpv60x20Copy.lavcFramedrop)
                        && "nonref".equals(mpv60x20Copy.skipLoopFilter)
                        && "nonref".equals(mpv120x15Hw.lavcFramedrop),
                "#2D MPV speed tuning switches to decoder+vo & nonref B-frame drop for high-FPS speed-up and restores at 1x");

        // MPV VideoFreezeWatchdog must not false-trigger VO recycle during accelerated
        // framedropping
        MpvPlayer.VideoFreezeWatchdog wd = new MpvPlayer.VideoFreezeWatchdog();
        int a0 =
                wd.evaluate(
                        1000L, true, true, false, 10.0, 58.0, true, 0L, false, false, false, 0L, 0L,
                        false, true, 2.0f);
        int a1 =
                wd.evaluate(
                        3000L, true, true, false, 14.0, 55.0, true, 40L, false, false, false, 0L,
                        45L, false, true, 2.0f);
        int a2 =
                wd.evaluate(
                        9000L, true, true, false, 26.0, 52.0, true, 120L, false, false, false, 0L,
                        180L, false, true, 2.0f);
        // Now simulate a genuine freeze (estimatedVfFps = 0.0 for >5s) at 2x
        int f1 =
                wd.evaluate(
                        11000L, true, true, false, 30.0, 0.0, true, 120L, false, false, false, 0L,
                        180L, false, true, 2.0f);
        int f2 =
                wd.evaluate(
                        17000L, true, true, false, 36.0, 0.0, true, 120L, false, false, false, 0L,
                        180L, false, true, 2.0f);
        check(
                a0 == MpvPlayer.VideoFreezeWatchdog.ACTION_NONE
                        && a1 == MpvPlayer.VideoFreezeWatchdog.ACTION_NONE
                        && a2 == MpvPlayer.VideoFreezeWatchdog.ACTION_NONE
                        && f1 == MpvPlayer.VideoFreezeWatchdog.ACTION_NONE
                        && f2 == MpvPlayer.VideoFreezeWatchdog.ACTION_RECYCLE_VO,
                "#2E MPV VideoFreezeWatchdog ignores expected framedrops at 2x while still catching true 0fps freezes");

        String mpvSrc =
                readUtf8(
                        root,
                        "android-mobile/src/main/java/com/pilipala/marcomovie/MpvPlayer.java");
        String drfSrc =
                readUtf8(
                        root,
                        "android-mobile/src/main/java/com/pilipala/marcomovie/DecoderRenderersFactory.java");
        check(
                mpvSrc.contains("syncHighFpsSpeedTuning()")
                        && drfSrc.contains("resolveCodecOperatingRate(")
                        && drfSrc.contains("shouldThinHighFpsOutputFrame(")
                        && drfSrc.contains("MediaFormat.KEY_PRIORITY"),
                "#2F wiring: Both Media3 and MPV wire high-FPS speed policies cleanly");
    }

    private static void test3_MultiRepoHistoryAndTabPerf(Path root) throws Exception {
        // Simulate 8 merged multi-repo sources (~500 sites) + 60 history entries including
        // unmatched old keys, namespaced keys, and TV-scoped keys
        List<Cms.Site> sites = new ArrayList<>(500);
        for (int i = 0; i < 500; i++) {
            Cms.Site s = new Cms.Site();
            s.key = "repo" + (i / 65) + "::site_" + i;
            s.name = "极速影视" + i + " 4K 秒播";
            s.api = "https://demo.example/repo" + (i / 65) + "/api/" + i;
            s.sourceOrigin = "https://demo.example/repo" + (i / 65) + "/tv.json";
            sites.add(s);
        }
        List<WatchHistory.Entry> history = new ArrayList<>(60);
        for (int i = 0; i < 60; i++) {
            WatchHistory.Entry e = new WatchHistory.Entry();
            if (i % 3 == 0) {
                e.site = "old_deleted_repo::ghost_" + i;
            } else if (i % 3 == 1) {
                e.site = "site_" + (i * 5) + "::deadbeef";
            } else {
                e.site = "repo" + (i % 7) + "::site_" + (i * 5);
            }
            e.id = "vid_" + i;
            e.title = "测试剧集 " + (i % 30) + " (国语版)";
            e.episode = "第" + ((i % 20) + 1) + "集";
            e.position = 120_000 + i * 1000;
            e.duration = 2_700_000;
            e.updated = 1_760_000_000_000L + i * 60_000L;
            history.add(e);
        }

        // Warm once then time 10 full collapses across 500 sites x 60 history entries
        List<WatchHistory.Entry> first =
                CrossSourceHistoryMerger.collapseForDisplay(history, sites, true);
        long t0 = System.nanoTime();
        for (int r = 0; r < 10; r++) {
            CrossSourceHistoryMerger.collapseForDisplay(history, sites, true);
        }
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
        check(
                first.size() == 30 && elapsedMs < 500L,
                "#3A 10x CrossSourceHistoryMerger.collapseForDisplay on 500 multi-repo sites x 60 history items finished in "
                        + elapsedMs
                        + "ms (expected <500ms, collapsed="
                        + first.size()
                        + ")");

        // Verify SiteLookupIndex resolves exact, stripped namespace, API, and normalized name
        // accurately
        Cms.Site byExact = CatalogScreen.findSiteForHistory(sites, "repo2::site_135");
        Cms.Site byStripped = CatalogScreen.findSiteForHistory(sites, "site_135");
        Cms.Site byApi =
                CatalogScreen.findSiteForHistory(sites, "https://demo.example/repo2/api/135");
        Cms.Site byName = CatalogScreen.findSiteForHistory(sites, "极速影视135");
        Cms.Site missing = CatalogScreen.findSiteForHistory(sites, "nonexistent_source_xyz");
        check(
                byExact != null
                        && "repo2::site_135".equals(byExact.key)
                        && byStripped == byExact
                        && byApi == byExact
                        && byName == byExact
                        && missing == null,
                "#3B CatalogScreen.findSiteForHistory O(1) index matches exact, stripped, api, normalized name, and returns null for missing"
                        + " [exact="
                        + (byExact == null ? "null" : byExact.key)
                        + ", stripped="
                        + (byStripped == null ? "null" : byStripped.key)
                        + ", api="
                        + (byApi == null ? "null" : byApi.key)
                        + ", name="
                        + (byName == null ? "null" : byName.key)
                        + ", missing="
                        + (missing == null ? "null" : missing.key)
                        + "]");

        // Verify ConfigLibrary entries() memory cache & write invalidation
        File tmpDir = Files.createTempDirectory("cfg-lib-cache-check-").toFile();
        try {
            ConfigLibrary lib = new ConfigLibrary(tmpDir);
            String rawA =
                    "{\"sites\":[{\"key\":\"a\",\"name\":\"A\",\"type\":1,\"api\":\"https://a.example\"}]}";
            ConfigLibrary.Entry savedA = lib.remember(rawA, "https://a.example/cfg.json", "源A", "");
            List<ConfigLibrary.Entry> e1 = lib.entries();
            List<ConfigLibrary.Entry> cachedPeek = lib.peekCachedEntries();
            lib.rename(savedA.id, "源A-改名");
            List<ConfigLibrary.Entry> e2 = lib.entries();
            lib.remove(savedA.id);
            List<ConfigLibrary.Entry> e3 = lib.entries();
            check(
                    e1.size() == 1
                            && cachedPeek != null
                            && cachedPeek.size() == 1
                            && e2.size() == 1
                            && "源A-改名".equals(e2.get(0).name)
                            && e3.isEmpty(),
                    "#3C ConfigLibrary entries() caches warmly in memory and invalidates immediately on rename/remove");
        } finally {
            deleteRecursively(tmpDir);
        }

        // Static wiring checks eliminating full Home/Library rebuilds and UI-thread stalls
        String shellSrc =
                readUtf8(
                        root,
                        "android-mobile/src/main/java/com/pilipala/marcomovie/MobileRootShell.java");
        String homeSrc =
                readUtf8(
                        root,
                        "android-mobile/src/main/java/com/pilipala/marcomovie/MobileHomePage.java");
        String libSrc =
                readUtf8(
                        root,
                        "android-mobile/src/main/java/com/pilipala/marcomovie/MobileLibraryPage.java");
        String pickerSrc =
                readUtf8(
                        root,
                        "android-mobile/src/main/java/com/pilipala/marcomovie/MobileDetailRoutePicker.java");
        check(
                shellSrc.contains("refreshTabHistoryInPlace(")
                        && shellSrc.contains("classicTabSlots")
                        && !shellSrc.contains(
                                "cachedHomeHistoryRev != WatchHistory.revision();\n        }")
                        && homeSrc.contains("refreshHistoryStripIfAttached(")
                        && homeSrc.contains("a.collapsedWatchHistory(")
                        && libSrc.contains("refreshContentIfAttached(")
                        && libSrc.contains("a.collapsedWatchHistory(")
                        && libSrc.contains("HISTORY_INITIAL_BATCH")
                        && !libSrc.contains("MobileHomePage.formatCleanHistorySubtitle(a, e)")
                        && pickerSrc.contains("peekCachedEntries()")
                        && pickerSrc.contains("pendingAsyncDepots")
                        && !pickerSrc.contains("ConfigLibrary.hash(a.config.raw)"),
                "#3D wiring: Incremental history refresh, Classic tab slot caching, chunked Library list, single Ed25519 snapshot, and async ConfigLibrary depots");
    }

    private static void test4_PlaylistSiteEmptyDetailFallback(Path root) throws Exception {
        Cms.Site doubanSite = new Cms.Site();
        doubanSite.key = "douban_list";
        doubanSite.name = "豆瓣片单";
        doubanSite.api = "csp_Douban";
        doubanSite.searchable = false;

        Cms.Site hotChartSite = new Cms.Site();
        hotChartSite.key = "hot_rank";
        hotChartSite.name = "近期热播榜单";
        hotChartSite.api = "https://example.invalid/hot.js";
        hotChartSite.searchable = false;

        Cms.Site normalSite = new Cms.Site();
        normalSite.key = "vod_main";
        normalSite.name = "极速影视";
        normalSite.api = "https://example.invalid/api.php/provide/vod";
        normalSite.searchable = true;

        Cms.Site configSite = new Cms.Site();
        configSite.key = "ConfigCenter";
        configSite.name = "配置中心";
        configSite.api = "csp_Config";
        configSite.searchable = false;

        Cms.Video listing = new Cms.Video();
        listing.id = "35267208";
        listing.title = "庆余年 第二季";

        Cms.Video placeholderListing = new Cms.Video();
        placeholderListing.id = "no_data";
        placeholderListing.title = "繁花";

        IOException emptyDetailErr = new IOException("来源没有返回影片详情");
        IOException emptyJsonListErr = new IOException("来源没有返回 JSON list");
        IOException networkTimeoutErr = new IOException("连接超时");

        check(
                MobileDetailScreen.isPlaylistOrCatalogSite(doubanSite)
                        && MobileDetailScreen.isPlaylistOrCatalogSite(hotChartSite)
                        && !MobileDetailScreen.isPlaylistOrCatalogSite(normalSite)
                        && !MobileDetailScreen.isPlaylistOrCatalogSite(configSite),
                "#4A isPlaylistOrCatalogSite classifies 豆瓣/片单/榜单 sites without touching normal VOD or config sites");

        check(
                MobileDetailScreen.shouldAutoResolveAlternateSourcesForEmptyDetail(
                                doubanSite, listing, null)
                        && MobileDetailScreen.shouldAutoResolveAlternateSourcesForEmptyDetail(
                                normalSite, listing, emptyDetailErr)
                        && MobileDetailScreen.shouldAutoResolveAlternateSourcesForEmptyDetail(
                                normalSite, listing, emptyJsonListErr)
                        && MobileDetailScreen.shouldAutoResolveAlternateSourcesForEmptyDetail(
                                normalSite, placeholderListing, null)
                        && !MobileDetailScreen.shouldAutoResolveAlternateSourcesForEmptyDetail(
                                normalSite, listing, networkTimeoutErr)
                        && !MobileDetailScreen.shouldAutoResolveAlternateSourcesForEmptyDetail(
                                configSite, listing, emptyDetailErr),
                "#4B shouldAutoResolveAlternateSourcesForEmptyDetail triggers on 片单 sites, placeholder vod_id, and '来源没有返回影片详情' while preserving config/network-timeout behavior");

        Cms.Video dummyLinesVideo = new Cms.Video();
        dummyLinesVideo.id = "123";
        dummyLinesVideo.title = "庆余年";
        Cms.Line dummyLine = new Cms.Line();
        dummyLine.name = "提示";
        Cms.Episode dummyEp = new Cms.Episode();
        dummyEp.name = "请切换其他源搜索";
        dummyEp.url = "no_data";
        dummyLine.episodes.add(dummyEp);
        dummyLinesVideo.lines.add(dummyLine);

        Cms.Video realVideo = new Cms.Video();
        realVideo.id = "456";
        realVideo.title = "庆余年";
        Cms.Line realLine = new Cms.Line();
        realLine.name = "直连";
        Cms.Episode realEp = new Cms.Episode();
        realEp.name = "第1集";
        realEp.url = "https://cdn.example/1.m3u8";
        realLine.episodes.add(realEp);
        realVideo.lines.add(realLine);

        check(
                !MobileDetailScreen.hasPlayableLines(dummyLinesVideo)
                        && MobileDetailScreen.hasPlayableLines(realVideo),
                "#4C hasPlayableLines rejects dummy 'no_data' placeholder episodes and accepts real streams");

        String detailSrc =
                readUtf8(
                        root,
                        "android-mobile/src/main/java/com/pilipala/marcomovie/MobileDetailScreen.java");
        check(
                detailSrc.contains("autoCrossSourceTriggered[0] = true;")
                        && detailSrc.contains("shouldAutoResolveAlternateSourcesForEmptyDetail(")
                        && detailSrc.contains("isPlaceholderEpisodeUrl("),
                "#4D wiring: MobileDetailScreen hooks empty-detail error, placeholder ID, and metadata-only empty-lines into resolveCuratedFromUserSources");
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursively(c);
            }
        }
        f.delete();
    }
}
