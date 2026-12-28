package com.cloud.movie;

import com.cloud.movie.SearchCoordinator.Outcome;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Targeted regression suite for Android Mobile detail overhaul:
 * 1. Streaming multi-source resolution (non-changeable + >16 sites + first-hit priority +
 *    background alternative discovery) and Ceramic cascading route picker (子仓 → 片源 → 线路) with
 *    default all-routes pull.
 * 2. Borderless custom-icon rating bar (zero pill boxes) + complete detail metadata (Year,
 *    localized TMDB/Douban Country/Region suppressing "未知", Category, and Genres).
 * 3. Unified Ceramic top bar buttons (no liquid glass) + smooth Detail <-> Inline Mini-Player
 *    entrance/exit transitions.
 */
public final class MobileDetailOverhaulChecks {
    private static int passed;
    private static int failed;

    private static void check(boolean cond, String label) {
        if (cond) {
            passed++;
            System.out.println("PASS: " + label);
        } else {
            failed++;
            System.out.println("FAIL: " + label);
        }
    }

    private static String readUtf8(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        File srcRoot = new File(args[0]);
        test1_StreamingMultiSourceAndCascadingRoutePicker(srcRoot);
        test2_BorderlessRatingsAndCompleteMetadata(srcRoot);
        test3_CeramicTopBarAndSmoothInlineTransition(srcRoot);
        test4_IndependentHudSlotsToggleAndSearchResilience(srcRoot);
        test5_MpvSigabrtHardeningAndTombstoneTruncation(srcRoot);
        test6_BlurayIsoDetectionUdf250ProactiveMpvAndBdavExtractor(srcRoot);
        test7_Quark412RecoveryPuusRefreshAndCloudProxyRedirect(srcRoot);
        System.out.println(
                "MobileDetailOverhaulChecks summary: passed=" + passed + " failed=" + failed);
        if (failed > 0) System.exit(1);
    }

    private static Cms.Video makePlayable(String id, String title, String... lineNames) {
        Cms.Video v = new Cms.Video();
        v.id = id;
        v.title = title;
        for (String ln : lineNames) {
            Cms.Line line = new Cms.Line();
            line.name = ln;
            Cms.Episode ep = new Cms.Episode();
            ep.name = "第1集";
            ep.url = "https://example.invalid/" + id + "/" + ln + ".m3u8";
            line.episodes.add(ep);
            v.lines.add(line);
        }
        return v;
    }

    // The fallback without an active route session passes these sites directly to find().
    private static void checkExcludedFallbackRequests(List<Cms.Site> sites) throws Exception {
        List<String> requests = Collections.synchronizedList(new ArrayList<>());
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/",
                exchange -> {
                    requests.add(exchange.getRequestURI().getPath());
                    exchange.sendResponseHeaders(204, -1);
                    exchange.close();
                });
        ExecutorService pool = Executors.newFixedThreadPool(3);
        server.start();
        try {
            String origin = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
            List<Cms.Site> candidates =
                    MobileDetailRoutePicker.collectSearchableCandidates(
                            sites, "site_1", Collections.singleton("site_1"), "site_1");
            CuratedSourceRace.find(
                    candidates,
                    pool,
                    site -> {
                        HttpURLConnection connection =
                                (HttpURLConnection)
                                        new URL(origin + site.key)
                                                .openConnection(java.net.Proxy.NO_PROXY);
                        connection.setConnectTimeout(2000);
                        connection.setReadTimeout(2000);
                        try {
                            connection.getResponseCode();
                        } finally {
                            connection.disconnect();
                        }
                        return null;
                    },
                    5000L);
            Collections.sort(requests);
            check(
                    requests.equals(Arrays.asList("/site_0", "/site_2")),
                    "#1A: fallback HTTP requests skip the failed site: " + requests);
            check(
                    MobileDetailRoutePicker.collectSearchableCandidates(
                                            sites, "site_1", Collections.emptySet(), null)
                                    .size()
                            == 3,
                    "#1A: normal lookup can still reach all sites");
        } finally {
            pool.shutdownNow();
            server.stop(0);
        }
    }

    private static void test1_StreamingMultiSourceAndCascadingRoutePicker(File srcRoot)
            throws Exception {
        // 1A. Candidate collection retains non-changeable searchable sites AND >16 sites
        List<Cms.Site> allSites = new ArrayList<>();
        for (int i = 0; i < 24; i++) {
            Cms.Site s = new Cms.Site();
            s.key = "site_" + i;
            s.name = "片源" + i;
            s.type = 1;
            s.api = "https://example.invalid/src" + i + "/api.php/provide/vod";
            s.searchable = true;
            s.quickSearch = (i % 2 == 0);
            s.changeable = (i < 4); // only 4 changeable, 20 non-changeable searchable!
            allSites.add(s);
        }
        List<Cms.Site> collected =
                MobileDetailRoutePicker.collectSearchableCandidates(
                        allSites,
                        "site_2",
                        new LinkedHashSet<>(Collections.singletonList("site_1")),
                        "site_23");
        check(
                collected.size() == 23
                        && "site_2".equals(collected.get(0).key)
                        && collected.stream().noneMatch(s -> "site_23".equals(s.key))
                        && collected.stream().anyMatch(s -> "site_20".equals(s.key)),
                "#1A: collectSearchableCandidates keeps all non-changeable sites & >16 sites (23/23) with preferred site first");
        checkExcludedFallbackRequests(allSites.subList(0, 3));

        // 1B. Title match scoring handles sequels, Roman numerals, year suffixes, and filters spam
        Cms.Video vExact = makePlayable("1", "泥面人 (2026)", "L1");
        Cms.Video vRoman = makePlayable("2", "沙丘Ⅱ", "L1");
        Cms.Video vSpam = makePlayable("3", "完全无关的热门广告", "L1");
        Cms.Video vComic = makePlayable("4", "沙丘2 动态漫", "L1");
        check(
                MobileDetailRoutePicker.computeDetailMatchScore("泥面人", vExact, "普通源") >= 80
                        && MobileDetailRoutePicker.computeDetailMatchScore("沙丘2", vRoman, "普通源")
                                >= 90
                        && MobileDetailRoutePicker.computeDetailMatchScore("沙丘2", vSpam, "普通源") == 0
                        && MobileDetailRoutePicker.computeDetailMatchScore("沙丘2", vComic, "普通源")
                                == 0,
                "#1B: computeDetailMatchScore matches year/Roman variants and rejects unrelated spam & dynamic comics");

        // 1C. CuratedSourceRace.streamFind delivers first hit immediately AND keeps streaming
        // others
        CuratedSourceRace.clearCache();
        List<Cms.Site> streamSites = allSites.subList(0, 5);
        ExecutorService coord = Executors.newSingleThreadExecutor();
        ExecutorService pool = Executors.newFixedThreadPool(5);
        try {
            final CountDownLatch firstLatch = new CountDownLatch(1);
            final CountDownLatch doneLatch = new CountDownLatch(1);
            final AtomicLong firstAtMs = new AtomicLong();
            final AtomicInteger streamedCount = new AtomicInteger();
            final List<CuratedSourceRace.Match> completedList =
                    Collections.synchronizedList(new ArrayList<>());
            final long startMs = System.currentTimeMillis();

            CuratedSourceRace.streamFind(
                    streamSites,
                    coord,
                    pool,
                    site -> {
                        if ("site_0".equals(site.key)) {
                            Thread.sleep(60);
                            return new CuratedSourceRace.Match(
                                    site, makePlayable("v0", "泥面人", "直链A", "直链B"), 100);
                        }
                        if ("site_1".equals(site.key)) {
                            Thread.sleep(240);
                            return new CuratedSourceRace.Match(
                                    site, makePlayable("v1", "泥面人", "夸克4K"), 95);
                        }
                        if ("site_2".equals(site.key)) {
                            Thread.sleep(380);
                            return new CuratedSourceRace.Match(
                                    site, makePlayable("v2", "泥面人", "高速线路"), 90);
                        }
                        Thread.sleep(100);
                        return null;
                    },
                    3000L,
                    5000L,
                    new CuratedSourceRace.StreamListener() {
                        @Override
                        public void onMatch(CuratedSourceRace.Match match, boolean isFirst) {
                            streamedCount.incrementAndGet();
                            if (isFirst) {
                                firstAtMs.set(System.currentTimeMillis() - startMs);
                                firstLatch.countDown();
                            }
                        }

                        @Override
                        public void onProgress(int completed, int total, int matchedCount) {}

                        @Override
                        public void onComplete(List<CuratedSourceRace.Match> allMatches) {
                            completedList.addAll(allMatches);
                            doneLatch.countDown();
                        }
                    });

            check(
                    firstLatch.await(2, TimeUnit.SECONDS) && firstAtMs.get() < 300,
                    "#1C: streamFind delivers first playable source immediately ("
                            + firstAtMs.get()
                            + "ms)");
            check(
                    doneLatch.await(3, TimeUnit.SECONDS)
                            && streamedCount.get() == 3
                            && completedList.size() == 3,
                    "#1C: streamFind continues discovering alternative sources without cancelling after first hit (3/3)");

            // Multi-match cache per depot
            for (CuratedSourceRace.Match m : completedList) {
                CuratedSourceRace.putMultiCached(11, "__current__", "泥面人", m);
            }
            List<CuratedSourceRace.Match> cached =
                    CuratedSourceRace.getAllCached(11, "__current__", "泥面人");
            check(
                    cached.size() == 3 && "site_0".equals(cached.get(0).site.key),
                    "#1C: multi-match cache stores & ranks all discovered playable sources per depot");
        } finally {
            coord.shutdownNow();
            pool.shutdownNow();
            CuratedSourceRace.clearCache();
        }

        // 1D. Cascading selection policy: sub-depot or source without specific line -> pull all
        // routes
        check(
                MobileDetailRoutePicker.resolveSelectionMode("depot:1", "", -1)
                                == MobileDetailRoutePicker.MODE_DEPOT_ALL_ROUTES
                        && MobileDetailRoutePicker.resolveSelectionMode("depot:1", "site_1", -1)
                                == MobileDetailRoutePicker.MODE_SOURCE_ALL_ROUTES
                        && MobileDetailRoutePicker.resolveSelectionMode("depot:1", "site_1", 2)
                                == MobileDetailRoutePicker.MODE_SPECIFIC_LINE,
                "#1D: resolveSelectionMode defaults to all-routes pull when choosing sub-depot or source without a line");

        // 1E. Static wiring checks
        String detailSrc = readUtf8(new File(srcRoot, "MobileDetailScreen.java"));
        String pickerSrc = readUtf8(new File(srcRoot, "MobileDetailRoutePicker.java"));
        check(
                detailSrc.contains("MobileDetailRoutePicker.showPopover(")
                        && detailSrc.contains("detail-inline-switch-route")
                        && !detailSrc.contains(
                                "sourceTopClickTarget.setOnClickListener(\n                            v -> a.crossSearch(")
                        && !detailSrc.contains("crossBtn.setOnClickListener(v -> a.crossSearch(")
                        && pickerSrc.contains("detail-route-popover")
                        && pickerSrc.contains("detail-route-depots")
                        && pickerSrc.contains("detail-route-sites")
                        && pickerSrc.contains("detail-route-lines")
                        && pickerSrc.contains("detail-route-pull-all"),
                "#1E wiring: Detail route switching opens Ceramic cascading popover instead of jumping to Search page");
    }

    private static void test2_BorderlessRatingsAndCompleteMetadata(File srcRoot) throws Exception {
        // 2A. Compact borderless score formatters + preserved full formatters
        check(
                "8.9".equals(MobileRatingBadges.formatCompactDoubanScore(8.9))
                        && "8.5".equals(MobileRatingBadges.formatCompactTmdbScore(8.5))
                        && "84".equals(MobileRatingBadges.formatCompactMdblistScore(84))
                        && "93%".equals(MobileRatingBadges.formatCompactRtScore(93))
                        && "7.3".equals(MobileRatingBadges.formatCompactImdbScore(7.3))
                        && "豆瓣 8.9".equals(MobileRatingBadges.formatDoubanScore(8.9)),
                "#2A: MobileRatingBadges provides compact borderless numeric scores while keeping full accessibility formatters");

        // 2B. TMDB ISO country localization
        check(
                "美国".equals(TmdbService.localizeCountryCode("US"))
                        && "中国大陆".equals(TmdbService.localizeCountryCode("CN"))
                        && "中国香港".equals(TmdbService.localizeCountryCode("HK"))
                        && "中国台湾".equals(TmdbService.localizeCountryCode("TW"))
                        && "英国".equals(TmdbService.localizeCountryCode("GB"))
                        && "日本".equals(TmdbService.localizeCountryCode("JP"))
                        && "韩国".equals(TmdbService.localizeCountryCode("KR"))
                        && "美国 / 英国".equals(TmdbService.localizeOriginCountryCsv("US,GB", 2)),
                "#2B: TmdbService localizes ISO 3166-1 country codes to Chinese names cleanly");

        // 2C. Douban Rexxar metadata extraction (arrays + card_subtitle fallback)
        JSONObject rexxarJson =
                new JSONObject()
                        .put("year", "2026")
                        .put("countries", new JSONArray().put("美国").put("英国"))
                        .put("genres", new JSONArray().put("恐怖").put("惊悚"))
                        .put("is_tv", false);
        ImmersivePoster.DoubanMeta dm1 =
                ImmersivePoster.DoubanMeta.fromRexxarJson(rexxarJson, false);
        check(
                dm1 != null
                        && "2026".equals(dm1.year)
                        && "美国 / 英国".equals(dm1.countries)
                        && "恐怖 / 惊悚".equals(dm1.genres)
                        && "电影".equals(dm1.category),
                "#2C: ImmersivePoster extracts year, countries, genres, and category from Douban Rexxar JSON");

        JSONObject cardSubJson =
                new JSONObject().put("card_subtitle", "2024 / 日本 / 动画 奇幻 / 导演").put("is_tv", true);
        ImmersivePoster.DoubanMeta dm2 =
                ImmersivePoster.DoubanMeta.fromRexxarJson(cardSubJson, true);
        check(
                dm2 != null
                        && "2024".equals(dm2.year)
                        && "日本".equals(dm2.countries)
                        && dm2.genres.contains("动画")
                        && "动漫".equals(dm2.category),
                "#2C: ImmersivePoster falls back to Douban card_subtitle for year/country/genre/anime category");

        check(
                ImmersivePoster.DoubanMeta.matchesRelease("2018", "2018-01-01")
                        && !ImmersivePoster.DoubanMeta.matchesRelease("2018", "2021")
                        && !ImmersivePoster.DoubanMeta.matchesRelease("2018", "2019")
                        && !ImmersivePoster.DoubanMeta.matchesRelease("2018", "")
                        && ImmersivePoster.DoubanMeta.matchesRelease("", "2018"),
                "A dated search requires the same release year, including for remakes a year apart");
        check(
                ImmersivePoster.DoubanMeta.searchCardYear(
                                        "<img src='2018.jpg'><span class='subject-title'>2018</span>")
                                .isEmpty()
                        && "2021"
                                .equals(
                                        ImmersivePoster.DoubanMeta.searchCardYear(
                                                "<img src='2018.jpg'><span class=\"subject-info\">2021 / 剧集</span>")),
                "An image filename or a title is not release evidence");
        Cms.Video original = new Cms.Video();
        original.title = "同名故事";
        original.id = "404";
        original.year = "2018";
        original.doubanId = "12345678";
        String originalKey = MobileDetailScreen.ratingLookupKey(original);
        ImmersivePoster.Ratings expectedRatings =
                new ImmersivePoster.Ratings(8.6, -1, 1, "2018", "中国大陆", "动画", "动漫", "12345678");
        check(
                MobileDetailScreen.acceptsRatings(original, originalKey, expectedRatings)
                        && !MobileDetailScreen.acceptsRatings(
                                original,
                                originalKey,
                                new ImmersivePoster.Ratings(
                                        6.4, -1, 1, "2021", "", "", "电影", "12345678"))
                        && !MobileDetailScreen.acceptsRatings(
                                original,
                                originalKey,
                                new ImmersivePoster.Ratings(
                                        6.4, -1, 1, "2018", "", "", "电影", "12345679")),
                "Only compatible year and external subject ID can update the mobile detail");
        MobileDetailScreen.DetailMetadata differentVersion =
                MobileDetailScreen.resolveDetailMetadata(
                        original, "", "", "", false, false, "2021", "韩国", "古装", "电影", 263);
        check(
                "2018".equals(differentVersion.year)
                        && !"韩国".equals(differentVersion.country)
                        && !differentVersion.genres.contains("古装")
                        && !"电影".equals(differentVersion.category),
                "A conflicting same-title release cannot replace the year, country, category or genres");
        original.year = "2021";
        check(
                !MobileDetailScreen.acceptsRatings(original, originalKey, expectedRatings)
                        && !MobileDetailScreen.acceptsRatings(
                                original, originalKey, new ImmersivePoster.Ratings(6.4, -1, 1)),
                "Delayed callbacks from the previous listing cannot modify the resolved detail");

        // 2D. Unified DetailMetadata suppresses "未知" and fills Country, Category, and Genres
        Cms.Video cmsUnknown = new Cms.Video();
        cmsUnknown.title = "泥面人";
        cmsUnknown.year = "2026";
        cmsUnknown.area = "未知";
        cmsUnknown.tag = "电影";
        cmsUnknown.genre = "";

        MobileDetailScreen.DetailMetadata mTmdb =
                MobileDetailScreen.resolveDetailMetadata(
                        cmsUnknown, "2026", "US,GB", "恐怖 / 惊悚", true, false, "", "", "", "", 1);
        check(
                "2026".equals(mTmdb.year)
                        && "美国 / 英国".equals(mTmdb.country)
                        && !mTmdb.country.contains("未知")
                        && "电影".equals(mTmdb.category)
                        && Arrays.asList("恐怖", "惊悚").equals(mTmdb.genres),
                "#2D: resolveDetailMetadata replaces CMS '未知' area with localized TMDB countries + category + genres");

        MobileDetailScreen.DetailMetadata mDouban =
                MobileDetailScreen.resolveDetailMetadata(
                        cmsUnknown, "", "", "", false, false, "2026", "中国大陆", "剧情 / 悬疑", "电视剧", 24);
        check(
                "中国大陆".equals(mDouban.country)
                        && "电视剧".equals(mDouban.category)
                        && "剧情 · 悬疑".equals(mDouban.genresLine())
                        && "共24集".equals(mDouban.remarks),
                "#2D: resolveDetailMetadata backfills Country, Category, Genres from Douban when TMDB key absent");

        MobileDetailScreen.DetailMetadata mOnlyUnknown =
                MobileDetailScreen.resolveDetailMetadata(
                        cmsUnknown, "", "", "", false, false, "", "", "", "", 1);
        check(
                mOnlyUnknown.country.isEmpty() && MobileDetailScreen.isPlaceholderMeta("未知"),
                "#2D: resolveDetailMetadata omits placeholder '未知' cleanly when no upstream country exists");

        // 2E. Static wiring checks for borderless ratings & original icons
        String badgesSrc = readUtf8(new File(srcRoot, "MobileRatingBadges.java"));
        String detailSrc = readUtf8(new File(srcRoot, "MobileDetailScreen.java"));
        int createStart = badgesSrc.indexOf("static LinearLayout createBadgePill(");
        int createEnd = badgesSrc.indexOf("private static int brandTintForKind(", createStart);
        String createBody =
                (createStart >= 0 && createEnd > createStart)
                        ? badgesSrc.substring(createStart, createEnd)
                        : "";
        check(
                createBody.contains("item.setBackground(null);")
                        && !createBody.contains("MobileTheme.outlinedBg(")
                        && badgesSrc.contains("drawImdbIcon")
                        && badgesSrc.contains("KIND_IMDB")
                        && detailSrc.contains("refreshHeroMeta.run()")
                        && detailSrc.contains("detail-hero-genres"),
                "#2E wiring: MobileRatingBadges renders borderless custom-icon ratings and MobileDetailScreen live-refreshes hero metadata");
    }

    private static void test3_CeramicTopBarAndSmoothInlineTransition(File srcRoot)
            throws Exception {
        MobileTheme.Palette light = MobileTheme.forState(false, 0);
        MobileTheme.Palette dark = MobileTheme.forState(true, 0);
        check(
                MobileTheme.ceramicControlInk(light) == 0xFF111827
                        && MobileTheme.ceramicControlInk(dark) == 0xFFF5F7FA
                        && MobileTheme.ceramicControlElevationDp(light) > 0f
                        && MobileTheme.ceramicControlElevationDp(dark) > 0f,
                "#3A: MobileTheme exposes Day/Night Ceramic control ink and HWUI shadow tokens");

        String detailSrc = readUtf8(new File(srcRoot, "MobileDetailScreen.java"));
        String sheetSrc = readUtf8(new File(srcRoot, "InlineDetailSheet.java"));
        String inlineSrc = readUtf8(new File(srcRoot, "MobileInlinePlayer.java"));
        String themeSrc = readUtf8(new File(srcRoot, "MobileTheme.java"));
        check(
                themeSrc.contains("class CeramicChromeDrawable")
                        && detailSrc.contains("MobileTheme.ceramicControlBg(a, 999f)")
                        && !detailSrc.contains("a.glass(backBtn, 999)")
                        && !detailSrc.contains("MobileTheme.unifiedChromeBg("),
                "#3B wiring: MobileDetailScreen top bar is fully unified to Ceramic chrome with zero liquid glass");
        check(
                sheetSrc.contains("void open(View body, boolean animateEntrance)")
                        && inlineSrc.contains("void closeWithTransition()")
                        && detailSrc.contains(
                                "final boolean enteringInline = !lastPlayingInline && playingInline;")
                        && detailSrc.contains(
                                "inlineSheetRef[0].open(lowerBody, enteringInline && !reduced);"),
                "#3C wiring: Detail <-> Inline Mini-Player uses choreographed GPU entrance & exit transitions");
    }

    private static void test4_IndependentHudSlotsToggleAndSearchResilience(File srcRoot)
            throws Exception {
        // 4A. Fixed independent HUD slot geometry: each telemetry field has its own locked box
        int allMask =
                Prefs.HUD_PROGRESS
                        | Prefs.HUD_NET_SPEED
                        | Prefs.HUD_RESOLUTION
                        | Prefs.HUD_BATTERY
                        | Prefs.HUD_CLOCK;
        MobilePlayerOverlay.TelemetrySlotBounds vodBounds =
                MobilePlayerOverlay.computeIndependentSlotBounds(
                        allMask, false, 180, 140, 80, 96, 88, 16);
        MobilePlayerOverlay.TelemetrySlotBounds vodBoundsAfterSpeedSpike =
                MobilePlayerOverlay.computeIndependentSlotBounds(
                        allMask, false, 180, 140, 80, 96, 88, 16);
        check(
                vodBounds.progressLeftPx == 0
                        && vodBounds.progressWidthPx == 180
                        && vodBounds.netSpeedLeftPx == 196
                        && vodBounds.resolutionLeftPx == 352
                        && vodBounds.batteryLeftPx == 448
                        && vodBounds.clockLeftPx == 560
                        && vodBounds.totalWidthPx == 648
                        && vodBounds.clockLeftPx == vodBoundsAfterSpeedSpike.clockLeftPx
                        && vodBounds.batteryLeftPx == vodBoundsAfterSpeedSpike.batteryLeftPx
                        && vodBounds.totalWidthPx == vodBoundsAfterSpeedSpike.totalWidthPx,
                "#4A: Independent telemetry slot bounds keep non-overlapping fixed coordinates for all 5 fields");

        MobilePlayerOverlay.TelemetrySlotBounds liveBounds =
                MobilePlayerOverlay.computeIndependentSlotBounds(
                        allMask, true, 180, 140, 80, 96, 88, 16);
        check(
                liveBounds.progressLeftPx == -1
                        && liveBounds.netSpeedLeftPx == 0
                        && liveBounds.resolutionLeftPx == 156
                        && liveBounds.batteryLeftPx == 252
                        && liveBounds.clockLeftPx == 364,
                "#4A: Live playback omits progress slot cleanly while keeping remaining slots independent");

        check(
                "4K".equals(MobilePlayerOverlay.formatCompactResolution("4K 3840 × 2160"))
                        && "2K".equals(MobilePlayerOverlay.formatCompactResolution("2560x1440"))
                        && "1080P"
                                .equals(
                                        MobilePlayerOverlay.formatCompactResolution(
                                                "1080P 1920 × 1080"))
                        && "720P".equals(MobilePlayerOverlay.formatCompactResolution("1280 × 720"))
                        && "".equals(MobilePlayerOverlay.formatCompactResolution("分辨率未知"))
                        && MobilePlayerOverlay.computeWatermarkTopOffsetForPinnedBadges(
                                        MobilePlayerOverlay.WATERMARK_POS_TOP_LEFT, true, 48, 6)
                                == 54
                        && MobilePlayerOverlay.computeWatermarkTopOffsetForPinnedBadges(
                                        MobilePlayerOverlay.WATERMARK_POS_BOTTOM_LEFT, true, 48, 6)
                                == 0,
                "#4A: Compact resolution formatter and pinned-badge watermark clearance verified");

        // 4B. Independent toggle for showing floating telemetry after HUD hides + Prefs bitmask 63
        check(
                MobilePlayerOverlay.isKeepVisibleAfterHudHide(false)
                        && !MobilePlayerOverlay.isKeepVisibleAfterHudHide(true)
                        && !MobilePlayerOverlay.shouldShowCornerHud(
                                false, allMask, false, false, false, true)
                        && !MobilePlayerOverlay.shouldShowCornerHud(
                                false, allMask, false, true, false, true)
                        && MobilePlayerOverlay.shouldShowCornerHud(
                                true, allMask, false, true, false, true)
                        && MobilePlayerOverlay.shouldShowCornerHud(
                                false, allMask, false, false, false, false)
                        && Integer.valueOf(63)
                                .equals(Prefs.sanitizeMobileSetting(Prefs.PLAYER_CORNER_HUD, 63))
                        && Integer.valueOf(63)
                                .equals(
                                        Prefs.sanitizeMobileSetting(
                                                Prefs.PLAYER_CORNER_HUD_SAVED_MASK, 63)),
                "#4B: HUD-hidden persistence switch & Prefs bitmask range [0..63] (with HUD_PROGRESS=32) verified");

        String overlaySrc = readUtf8(new File(srcRoot, "MobilePlayerOverlay.java"));
        String chromeSrc = readUtf8(new File(srcRoot, "PlayerChrome.java"));
        String controlsSrc = readUtf8(new File(srcRoot, "PlaybackControls.java"));
        String settingsSrc = readUtf8(new File(srcRoot, "MobileSettingsScreen.java"));
        String indexSrc = readUtf8(new File(srcRoot, "MobileSettingsIndex.java"));
        check(
                overlaySrc.contains("applyFixedTelemetrySlotWidths(")
                        && overlaySrc.contains("Prefs.PLAYER_CORNER_HUD_FOLLOW_CONTROLS")
                        && !overlaySrc.contains(
                                "adjustingPosition,\n                        false))")
                        && chromeSrc.contains("mobileNarrowStatusHost")
                        && chromeSrc.contains("mobileResolutionView")
                        && chromeSrc.contains("mobileBatterySlot")
                        && chromeSrc.contains("&& !followControlsHide")
                        && controlsSrc.contains("\"HUD 隐藏后保持显示\"")
                        && settingsSrc.contains("\"HUD 隐藏后保持显示\"")
                        && indexSrc.contains("hud隐藏后"),
                "#4B wiring: Fixed HUD slots, narrow-screen HUD docking, persistentClock gating, and HUD-hidden toggle wired across Player & Settings");

        // 4C. Search reliability: no negative empty-result caching, honor SEARCH_TIMEOUT, empty
        // JSON list detection, and searchFast UA/DoH resilience
        List<Cms.Video> oneHit = Collections.singletonList(makePlayable("v1", "泥面人", "高速线路"));
        check(
                !MobileSearchPage.shouldCacheSiteSearchResult(null)
                        && !MobileSearchPage.shouldCacheSiteSearchResult(Collections.emptyList())
                        && MobileSearchPage.shouldCacheSiteSearchResult(oneHit)
                        && MobileSearchPage.computePerSourceTimeoutMs(12, 80) == 12_000L
                        && MobileSearchPage.computePerSourceTimeoutMs(25, 80) == 25_000L
                        && MobileSearchPage.computePerSourceTimeoutMs(5, 80) == 10_000L,
                "#4C: MobileSearchPage skips negative empty-result caching and honors configured SEARCH_TIMEOUT");

        check(
                CspEngine.isBlankOrEmptyPayload(null)
                        && CspEngine.isBlankOrEmptyPayload("")
                        && CspEngine.isBlankOrEmptyPayload("   ")
                        && CspEngine.isBlankOrEmptyPayload("{\"list\":[]}")
                        && CspEngine.isBlankOrEmptyPayload("{\"code\":1,\"list\":[]}")
                        && !CspEngine.isBlankOrEmptyPayload(
                                "{\"list\":[{\"vod_id\":\"1\",\"vod_name\":\"泥面人\"}]}"),
                "#4C: CspEngine.isBlankOrEmptyPayload treats empty JSON list payloads as empty so !quick / 3-arg fallback executes");

        String cmsSrc = readUtf8(new File(srcRoot, "Cms.java"));
        check(
                cmsSrc.contains("new String[] {MOBILE_USER_AGENT, TVBOX_USER_AGENT}")
                        && cmsSrc.contains("RequestScope.boundedTimeoutMs(9000, 2000)"),
                "#4C wiring: Cms searchFast preserves TVBOX_USER_AGENT & 9s read budget");

        checkSiteCache("hit", oneHit, Outcome.RESULT, 25L, true);
        checkSiteCache("zero ms", oneHit, Outcome.RESULT, 0L, true);
        checkSiteCache("negative ms", oneHit, Outcome.RESULT, -1L, false);
        checkSiteCache("cache replay", oneHit, Outcome.RESULT, null, false);
        checkSiteCache("empty", Collections.emptyList(), Outcome.EMPTY, 1L, false);
        checkSiteCache("empty result", Collections.emptyList(), Outcome.RESULT, 1L, false);
        checkSiteCache(
                "no exact hit",
                Collections.singletonList(makePlayable("v2", "其他影片")),
                Outcome.RESULT,
                1L,
                false);
        // Keep items present so an empty-list guard alone cannot satisfy these cases.
        for (Outcome outcome :
                Arrays.asList(
                        Outcome.EMPTY,
                        Outcome.FAILED,
                        Outcome.TIMEOUT,
                        Outcome.VERIFICATION_REQUIRED,
                        Outcome.BUSY)) {
            checkSiteCache(outcome.name(), oneHit, outcome, 1L, false);
        }
    }

    private static void checkSiteCache(
            String label,
            List<Cms.Video> videos,
            Outcome outcome,
            Long elapsedMs,
            boolean expectHit)
            throws Exception {
        Cms.Site site = new Cms.Site();
        site.key = "4C-" + label;
        Object config = new Object();
        MainActivity.Screen owner = new MainActivity.Screen(() -> {});
        long token = MobileSearchPage.beginResolution();
        MobileSearchPage.SearchSession session =
                MobileSearchPage.startSession(token, "泥面人", false, config, 1, 1, 1, true);
        MobileSearchStats.Request request = null;
        if (elapsedMs != null) {
            request = new MobileSearchStats.Request();
            request.elapsed = elapsedMs;
        }
        MobileSearchPage.SiteBatch batch =
                new MobileSearchPage.SiteBatch(session, site, videos, outcome, request);
        boolean accepted =
                session.bind(owner, token, 1, () -> {})
                        && MobileSearchPage.deliverRouteBatch(
                                batch, owner, MobileSearchPage.Route.VISIBLE, false, config, 1, 1);

        // Also read in fuzzy mode so the exact read filter cannot mask an invalid write.
        for (boolean exact : new boolean[] {true, false}) {
            MobileSearchPage.SearchSession retry =
                    MobileSearchPage.startSession(
                            MobileSearchPage.beginResolution(),
                            session.keyword,
                            false,
                            config,
                            1,
                            1,
                            1,
                            exact);
            AtomicInteger calls = new AtomicInteger();
            List<Cms.Video> result =
                    retry.cachedRunner(
                                    (s, q) -> {
                                        calls.incrementAndGet();
                                        return Collections.emptyList();
                                    })
                            .search(site, retry.keyword);
            check(
                    accepted
                            && session.isComplete()
                            && (expectHit
                                    ? calls.get() == 0 && result.equals(videos)
                                    : calls.get() == 1 && result.isEmpty()),
                    "#4C: "
                            + label
                            + (expectHit ? " reuses the hit" : " fetches again")
                            + (exact ? " (exact)" : " (fuzzy)"));
        }
    }

    private static void writeProtoVarint(ByteArrayOutputStream out, long value) {
        long v = value;
        while ((v & ~0x7fL) != 0L) {
            out.write((int) ((v & 0x7fL) | 0x80L));
            v >>>= 7;
        }
        out.write((int) v);
    }

    private static void writeProtoTag(ByteArrayOutputStream out, int field, int wire) {
        writeProtoVarint(out, ((long) field << 3) | (wire & 0x7L));
    }

    private static void writeProtoBytes(ByteArrayOutputStream out, int field, byte[] payload) {
        writeProtoTag(out, field, 2);
        writeProtoVarint(out, payload.length);
        out.write(payload, 0, payload.length);
    }

    private static void writeProtoString(ByteArrayOutputStream out, int field, String value) {
        writeProtoBytes(out, field, value.getBytes(StandardCharsets.UTF_8));
    }

    private static void test5_MpvSigabrtHardeningAndTombstoneTruncation(File srcRoot)
            throws Exception {
        // 5A. Truncated Android 16 protobuf tombstone preserves Signal, AbortMessage, and
        // CrashingThread instead of discarding everything and emitting garbled binary tokens.
        ByteArrayOutputStream sig = new ByteArrayOutputStream();
        writeProtoString(sig, 2, "SIGABRT");
        writeProtoString(sig, 4, "SI_TKILL");

        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        writeProtoTag(frame, 1, 0);
        writeProtoVarint(frame, 0x3a20L);
        writeProtoString(frame, 4, "_Z12event_threadPv");
        writeProtoString(frame, 6, "/data/app/~~hash==/com.cloud.movie/lib/arm64/libplayer.so");

        ByteArrayOutputStream thr = new ByteArrayOutputStream();
        writeProtoTag(thr, 1, 0);
        writeProtoVarint(thr, 4242L);
        writeProtoString(thr, 2, "mpv-event");
        writeProtoBytes(thr, 4, frame.toByteArray());

        ByteArrayOutputStream mapEntry = new ByteArrayOutputStream();
        writeProtoTag(mapEntry, 1, 0);
        writeProtoVarint(mapEntry, 4242L);
        writeProtoBytes(mapEntry, 2, thr.toByteArray());

        ByteArrayOutputStream tombstone = new ByteArrayOutputStream();
        writeProtoTag(tombstone, 6, 0);
        writeProtoVarint(tombstone, 4242L);
        writeProtoBytes(tombstone, 10, sig.toByteArray());
        writeProtoString(
                tombstone,
                14,
                "JNI DETECTED ERROR IN APPLICATION: input is not valid Modified UTF-8");
        writeProtoBytes(tombstone, 16, mapEntry.toByteArray());
        // Simulate truncation inside a large trailing memory_mappings (field 17) entry:
        // declare length 4096 bytes but only write 12 bytes before EOF.
        writeProtoTag(tombstone, 17, 2);
        writeProtoVarint(tombstone, 4096L);
        tombstone.write(new byte[12], 0, 12);

        String decoded = CrashReportStore.extractSanitizedNativeTrace(tombstone.toByteArray());
        check(
                decoded.contains("Signal: SIGABRT (SI_TKILL)")
                        && decoded.contains("AbortMessage: JNI DETECTED ERROR IN APPLICATION")
                        && decoded.contains("CrashingThread: tid=4242 (mpv-event)")
                        && decoded.contains("libplayer.so")
                        && decoded.contains("_Z12event_threadPv"),
                "#5A: parseTombstoneProto preserves Signal, AbortMessage, and CrashingThread when trailing fields truncate");

        byte[] invalidProto = new byte[] {(byte) 0xff, (byte) 0xff, 0x00, 0x7f, 0x10, 0x20};
        check(
                CrashReportStore.parseTombstoneProto(invalidProto).isEmpty(),
                "#5A: parseTombstoneProto still returns empty on non-protobuf binary noise");

        // 5B. 64-bit MPV lavc thread cap & demuxer buffer cap prevent 1.3GB+ native RSS bloat
        check(
                "6".equals(MpvPlayer.resolveLavcDecodeThreads(true))
                        && "4".equals(MpvPlayer.resolveLavcDecodeThreads(false))
                        && MpvPlayer.mpvBufferBytes(256L * 1024L * 1024L, true) <= 96 * 1024 * 1024
                        && MpvPlayer.mpvBufferBytes(512L * 1024L * 1024L, true) <= 128 * 1024 * 1024
                        && MpvPlayer.mpvBufferBytes(256L * 1024L * 1024L, false)
                                <= 64 * 1024 * 1024,
                "#5B: MpvPlayer caps 64-bit lavc decode threads (6) and demuxer-max-bytes (<=96MB/128MB)");

        // 5C. Static wiring checks for MPV JNI safety, surface teardown order, and ANativeWindow
        // ownership across VideoOutput, MobileInlinePlayer, PlaybackController, and
        // CrashReportStore
        String mpvSrc = readUtf8(new File(srcRoot, "MpvPlayer.java"));
        int releaseIdx = mpvSrc.indexOf("private void releaseInternal()");
        String releaseBody = releaseIdx >= 0 ? mpvSrc.substring(releaseIdx, releaseIdx + 1200) : "";
        int detachIdx = releaseBody.indexOf("MPVLib.detachSurface()");
        int stopIdx = releaseBody.indexOf("MPVLib.command(new String[] {\"stop\"})");
        check(
                !mpvSrc.contains("MPVLib.observeProperty(\"sub-text\"")
                        && mpvSrc.contains("resolveLavcDecodeThreads(is64Bit)")
                        && mpvSrc.contains("catch (Throwable ignored)")
                        && detachIdx >= 0
                        && stopIdx > detachIdx,
                "#5C wiring: MpvPlayer removes unvalidated sub-text JNI string observer, guards callbacks, and detaches surface before stop");

        String videoOutputSrc = readUtf8(new File(srcRoot, "VideoOutput.java"));
        int ctorIdx =
                videoOutputSrc.indexOf(
                        "VideoOutput(Context context, boolean compatible, RetainedSurface adopted)");
        int detachHandoffIdx = videoOutputSrc.indexOf("RetainedSurface detachTextureForHandoff()");
        String ctorBody =
                ctorIdx >= 0 && detachHandoffIdx > ctorIdx
                        ? videoOutputSrc.substring(ctorIdx, detachHandoffIdx)
                        : "";
        String handoffBody =
                detachHandoffIdx >= 0
                        ? videoOutputSrc.substring(detachHandoffIdx, detachHandoffIdx + 800)
                        : "";
        check(
                videoOutputSrc.contains("boolean isConsumed()")
                        && !ctorBody.contains("adopted.releaseIfUnconsumed()")
                        && handoffBody.contains("Listener prevListener = listener;")
                        && handoffBody.contains("listener = prevListener;"),
                "#5C wiring: VideoOutput preserves listener on failed handoff and defers unconsumed surface release to player owner");

        String inlineSrc = readUtf8(new File(srcRoot, "MobileInlinePlayer.java"));
        String playbackCtrlSrc = readUtf8(new File(srcRoot, "PlaybackController.java"));
        String crashStoreSrc = readUtf8(new File(srcRoot, "CrashReportStore.java"));
        check(
                inlineSrc.contains(
                                "private void replaceSurfaceOutput(\n            VideoOutput replacement, boolean preserveAttachedSurface)")
                        || inlineSrc.contains(
                                "private void replaceSurfaceOutput(VideoOutput replacement, boolean preserveAttachedSurface)"),
                "#5C wiring: MobileInlinePlayer.replaceSurfaceOutput accepts preserveAttachedSurface");
        check(
                inlineSrc.contains("if (!preserveAttachedSurface && player != null)")
                        && inlineSrc.contains(
                                "closingWithTransition = false;\n        if (container != null) {\n            container.animate().cancel();")
                        && playbackCtrlSrc.contains(
                                "if (adoptedSurface != null && !adoptedSurface.isConsumed())")
                        && crashStoreSrc.contains("int limit = 512 * 1024;"),
                "#5C wiring: Inline/fullscreen surface handoff detaches player before releasing surfaces & CrashReportStore reads 512KB tombstones");
    }

    private static void writeU16LE(byte[] buf, int off, int val) {
        buf[off] = (byte) (val & 0xFF);
        buf[off + 1] = (byte) ((val >>> 8) & 0xFF);
    }

    private static void writeU32LE(byte[] buf, int off, long val) {
        buf[off] = (byte) (val & 0xFF);
        buf[off + 1] = (byte) ((val >>> 8) & 0xFF);
        buf[off + 2] = (byte) ((val >>> 16) & 0xFF);
        buf[off + 3] = (byte) ((val >>> 24) & 0xFF);
    }

    private static void writeU64LE(byte[] buf, int off, long val) {
        writeU32LE(buf, off, val & 0xFFFFFFFFL);
        writeU32LE(buf, off + 4, (val >>> 32) & 0xFFFFFFFFL);
    }

    private static byte[] buildUdf250WithBlock0MetadataAndUnusedMirror(byte[] m2tsData) {
        int sec = 2048;
        int totalSectors = 280;
        byte[] img = new byte[totalSectors * sec];
        int avdp = 256 * sec;
        writeU16LE(img, avdp, 2);
        writeU32LE(img, avdp + 16, 4 * sec);
        writeU32LE(img, avdp + 20, 260);

        int pd = 260 * sec;
        writeU16LE(img, pd, 5);
        writeU16LE(img, pd + 22, 0);
        writeU32LE(img, pd + 188, 264);
        writeU32LE(img, pd + 192, 16);

        int lvd = 261 * sec;
        writeU16LE(img, lvd, 6);
        writeU32LE(img, lvd + 212, sec);
        writeU32LE(img, lvd + 248, sec);
        writeU32LE(img, lvd + 252, 0);
        writeU16LE(img, lvd + 256, 1);
        writeU32LE(img, lvd + 264, 6 + 64);
        writeU32LE(img, lvd + 268, 2);
        img[lvd + 440] = 1;
        img[lvd + 441] = 6;
        writeU16LE(img, lvd + 444, 0);
        int pm1 = lvd + 446;
        img[pm1] = 2;
        img[pm1 + 1] = 64;
        byte[] metaId = "*UDF Metadata Partition".getBytes(StandardCharsets.ISO_8859_1);
        System.arraycopy(metaId, 0, img, pm1 + 5, metaId.length);
        writeU16LE(img, pm1 + 38, 0);
        writeU32LE(img, pm1 + 40, 0L); // block 0 inside physical partition
        writeU32LE(img, pm1 + 44, 0xFFFFFFFFL); // unused mirror sentinel

        writeU16LE(img, 262 * sec, 8);

        int metaFe = 264 * sec;
        writeU16LE(img, metaFe, 266);
        img[metaFe + 27] = (byte) 250;
        writeU16LE(img, metaFe + 34, 0);
        writeU64LE(img, metaFe + 56, 8L * sec);
        writeU32LE(img, metaFe + 208, 0);
        writeU32LE(img, metaFe + 212, 8);
        writeU32LE(img, metaFe + 216, 8L * sec);
        writeU32LE(img, metaFe + 220, 1L);

        int fsd = 265 * sec;
        writeU16LE(img, fsd, 256);
        writeU32LE(img, fsd + 404, 1L);
        writeU16LE(img, fsd + 408, 1);

        writeUdfInlineDir(img, 266 * sec, "BDMV", true, 2L, 1);
        writeUdfInlineDir(img, 267 * sec, "STREAM", true, 3L, 1);
        writeUdfInlineDir(img, 268 * sec, "00001.m2ts", false, 4L, 1);

        int fileFe = 269 * sec;
        writeU16LE(img, fileFe, 266);
        img[fileFe + 27] = 5;
        writeU16LE(img, fileFe + 34, 1);
        writeU64LE(img, fileFe + 56, m2tsData.length);
        writeU32LE(img, fileFe + 208, 0);
        writeU32LE(img, fileFe + 212, 16);
        writeU32LE(img, fileFe + 216, m2tsData.length);
        writeU32LE(img, fileFe + 220, 10L);
        writeU16LE(img, fileFe + 224, 0);

        System.arraycopy(m2tsData, 0, img, 274 * sec, m2tsData.length);
        return img;
    }

    private static void writeUdfInlineDir(
            byte[] img, int feOff, String childName, boolean isDir, long childBlock, int partRef) {
        byte[] nameBytes = childName.getBytes(StandardCharsets.ISO_8859_1);
        int lFi = 1 + nameBytes.length;
        int fidLen = ((38 + lFi + 3) / 4) * 4;
        writeU16LE(img, feOff, 266);
        img[feOff + 27] = 4;
        writeU16LE(img, feOff + 34, 3);
        writeU64LE(img, feOff + 56, fidLen);
        writeU32LE(img, feOff + 208, 0);
        writeU32LE(img, feOff + 212, fidLen);
        int fid = feOff + 216;
        writeU16LE(img, fid, 257);
        img[fid + 18] = (byte) (isDir ? 0x02 : 0x00);
        img[fid + 19] = (byte) lFi;
        writeU32LE(img, fid + 24, childBlock);
        writeU16LE(img, fid + 28, partRef);
        writeU16LE(img, fid + 36, 0);
        img[fid + 38] = 8;
        System.arraycopy(nameBytes, 0, img, fid + 39, nameBytes.length);
    }

    private static int crc32Mpeg(byte[] data, int off, int len) {
        int crc = 0xFFFFFFFF;
        for (int i = off; i < off + len; i++) {
            crc ^= (data[i] & 0xFF) << 24;
            for (int b = 0; b < 8; b++) {
                crc = (crc & 0x80000000) != 0 ? ((crc << 1) ^ 0x04C11DB7) : (crc << 1);
            }
        }
        return crc;
    }

    private static byte[] buildSyntheticBdavM2tsStream(int repeatCount) {
        byte[] pat = new byte[188];
        Arrays.fill(pat, (byte) 0xFF);
        pat[0] = 0x47;
        pat[1] = 0x40;
        pat[2] = 0x00;
        pat[3] = 0x10;
        pat[4] = 0x00;
        pat[5] = 0x00;
        pat[6] = (byte) 0xB0;
        pat[7] = 0x0D;
        pat[8] = 0x00;
        pat[9] = 0x01;
        pat[10] = (byte) 0xC1;
        pat[11] = 0x00;
        pat[12] = 0x00;
        pat[13] = 0x00;
        pat[14] = 0x01;
        pat[15] = (byte) 0xE1;
        pat[16] = 0x00;
        int patCrc = crc32Mpeg(pat, 5, 12);
        pat[17] = (byte) ((patCrc >>> 24) & 0xFF);
        pat[18] = (byte) ((patCrc >>> 16) & 0xFF);
        pat[19] = (byte) ((patCrc >>> 8) & 0xFF);
        pat[20] = (byte) (patCrc & 0xFF);

        byte[] pmt = new byte[188];
        Arrays.fill(pmt, (byte) 0xFF);
        pmt[0] = 0x47;
        pmt[1] = 0x41;
        pmt[2] = 0x00;
        pmt[3] = 0x10;
        pmt[4] = 0x00;
        pmt[5] = 0x02;
        pmt[6] = (byte) 0xB0;
        pmt[7] = 0x12;
        pmt[8] = 0x00;
        pmt[9] = 0x01;
        pmt[10] = (byte) 0xC1;
        pmt[11] = 0x00;
        pmt[12] = 0x00;
        pmt[13] = (byte) 0xF0;
        pmt[14] = 0x11;
        pmt[15] = (byte) 0xF0;
        pmt[16] = 0x00;
        pmt[17] = 0x1B;
        pmt[18] = (byte) 0xF0;
        pmt[19] = 0x11;
        pmt[20] = (byte) 0xF0;
        pmt[21] = 0x00;
        int pmtCrc = crc32Mpeg(pmt, 5, 17);
        pmt[22] = (byte) ((pmtCrc >>> 24) & 0xFF);
        pmt[23] = (byte) ((pmtCrc >>> 16) & 0xFF);
        pmt[24] = (byte) ((pmtCrc >>> 8) & 0xFF);
        pmt[25] = (byte) (pmtCrc & 0xFF);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int pktSeq = 0;
        for (int r = 0; r < repeatCount; r++) {
            out.write((pktSeq >>> 24) & 0x3F);
            out.write((pktSeq >>> 16) & 0xFF);
            out.write((pktSeq >>> 8) & 0xFF);
            out.write(pktSeq & 0xFF);
            pat[3] = (byte) (0x10 | (r & 0x0F));
            out.write(pat, 0, 188);
            pktSeq++;

            out.write((pktSeq >>> 24) & 0x3F);
            out.write((pktSeq >>> 16) & 0xFF);
            out.write((pktSeq >>> 8) & 0xFF);
            out.write(pktSeq & 0xFF);
            pmt[3] = (byte) (0x10 | (r & 0x0F));
            out.write(pmt, 0, 188);
            pktSeq++;

            byte[] vid = new byte[188];
            vid[0] = 0x47;
            vid[1] = 0x50;
            vid[2] = 0x11;
            vid[3] = (byte) (0x30 | (r & 0x0F));
            vid[4] = 0x07;
            vid[5] = 0x10;
            long pcrBase = 90000L * (r + 1);
            vid[6] = (byte) ((pcrBase >>> 25) & 0xFF);
            vid[7] = (byte) ((pcrBase >>> 17) & 0xFF);
            vid[8] = (byte) ((pcrBase >>> 9) & 0xFF);
            vid[9] = (byte) ((pcrBase >>> 1) & 0xFF);
            vid[10] = (byte) (((pcrBase & 1L) << 7) | 0x7E);
            vid[11] = 0x00;
            vid[12] = 0x00;
            vid[13] = 0x00;
            vid[14] = 0x01;
            vid[15] = (byte) 0xE0;
            vid[16] = 0x00;
            vid[17] = 0x00;
            vid[18] = (byte) 0x80;
            vid[19] = (byte) 0x80;
            vid[20] = 0x05;
            long pts = 90000L * (r + 1);
            vid[21] = (byte) (0x21 | (((pts >>> 30) & 0x07) << 1));
            vid[22] = (byte) ((pts >>> 22) & 0xFF);
            vid[23] = (byte) (0x01 | (((pts >>> 15) & 0x7F) << 1));
            vid[24] = (byte) ((pts >>> 7) & 0xFF);
            vid[25] = (byte) (0x01 | ((pts & 0x7F) << 1));
            vid[26] = 0x00;
            vid[27] = 0x00;
            vid[28] = 0x00;
            vid[29] = 0x01;
            vid[30] = 0x09;
            vid[31] = (byte) 0xF0;
            vid[32] = 0x00;
            vid[33] = 0x00;
            vid[34] = 0x00;
            vid[35] = 0x01;
            vid[36] = 0x65;

            out.write((pktSeq >>> 24) & 0x3F);
            out.write((pktSeq >>> 16) & 0xFF);
            out.write((pktSeq >>> 8) & 0xFF);
            out.write(pktSeq & 0xFF);
            out.write(vid, 0, 188);
            pktSeq++;
        }
        return out.toByteArray();
    }

    private static void test6_BlurayIsoDetectionUdf250ProactiveMpvAndBdavExtractor(File srcRoot)
            throws Exception {
        // 6A. Comprehensive ISO detection across Quark CDN query params, spider /proxy, and
        // episode names (while excluding explicit MKV/Remux files)
        Cms.Episode quarkIsoEp = new Cms.Episode();
        quarkIsoEp.name = "[63.7GB][K-POP_猎魔女团][CC标准收藏版][4K.DV.HDR10.TrueHD].iso";
        Cms.Episode quarkRawDiscEp = new Cms.Episode();
        quarkRawDiscEp.name = "[63.7GB][K-POP_猎魔女团][CC标准收藏版][4K原盘]";
        Cms.Episode mkvRemuxEp = new Cms.Episode();
        mkvRemuxEp.name = "[63.7GB][K-POP_猎魔女团][蓝光原盘Remux].mkv";
        check(
                BlurayIsoProxy.isIsoTarget(
                                "https://dl-pc.example.invalid/download/opaque-token?filename=%5B63.7GB%5D%5BK-POP%5D.iso&auth_key=abc",
                                null)
                        && BlurayIsoProxy.isIsoTarget(
                                "http://127.0.0.1:9978/proxy?do=quark&type=download&id=42",
                                quarkIsoEp)
                        && BlurayIsoProxy.isIsoTarget(
                                "https://dl-pc.example.invalid/file/opaque-hash-99", quarkRawDiscEp)
                        && !BlurayIsoProxy.isIsoTarget(
                                "https://dl-pc.example.invalid/file/opaque-hash-99", mkvRemuxEp)
                        && !BlurayIsoProxy.isIsoTarget(
                                "https://cdn.example.invalid/movie.mkv", quarkIsoEp),
                "#6A: BlurayIsoProxy.isIsoTarget detects Quark CDN query params, spider /proxy, and disc episode names while ignoring MKV/Remux");

        // 6B. UDF 2.50 mount with metadataFileLoc=0 and unused mirror sentinel 0xFFFFFFFF
        byte[] bdavPayload = buildSyntheticBdavM2tsStream(12);
        byte[] udfImg = buildUdf250WithBlock0MetadataAndUnusedMirror(bdavPayload);
        try (BlurayIsoProxy proxy = new BlurayIsoProxy()) {
            BlurayIsoProxy.Lease lease =
                    proxy.openWithReader(
                            new BlurayIsoProxy.IsoRangeReader() {
                                @Override
                                public long totalLength() {
                                    return udfImg.length;
                                }

                                @Override
                                public byte[] readAt(long offset, int length) {
                                    if (offset < 0 || offset >= udfImg.length) return new byte[0];
                                    int end = (int) Math.min(udfImg.length, offset + length);
                                    return Arrays.copyOfRange(udfImg, (int) offset, end);
                                }

                                @Override
                                public void streamRange(
                                        long isoOffset,
                                        long length,
                                        java.io.OutputStream out,
                                        java.util.concurrent.atomic.AtomicBoolean cancelled,
                                        java.util.Set<java.net.HttpURLConnection> activeConns)
                                        throws java.io.IOException {
                                    if (isoOffset < 0 || isoOffset >= udfImg.length) return;
                                    int take = (int) Math.min(length, udfImg.length - isoOffset);
                                    out.write(udfImg, (int) isoOffset, take);
                                }

                                @Override
                                public void close() {}
                            },
                            5000L);
            check(
                    lease != null
                            && "00001.m2ts".equalsIgnoreCase(lease.resolution.playlistName)
                            && lease.resolution.totalBytes == bdavPayload.length,
                    "#6B: UDF 2.50 mounts block-0 Metadata File FE when metadataMirrorLoc is 0xFFFFFFFF");
            if (lease != null) proxy.releaseLease(lease.id);
        }

        // 6C. Proactive MPV routing for mounted Blu-ray .m2ts / .vob / raw .iso even when user
        // defaults to Media3 on a native-Dolby-Vision flagship phone
        Cms.Episode mountedM2tsEp = new Cms.Episode();
        mountedM2tsEp.url = "https://dl-pc.example.invalid/file/xyz";
        mountedM2tsEp.media = new JSONObject();
        mountedM2tsEp.media.put("_blurayLeaseId", "lease123");
        boolean markedM2ts =
                PlaybackController.annotateBlurayIsoPreflight(
                        mountedM2tsEp.url,
                        "http://127.0.0.1:45123/bluray/lease123/tok/stream.m2ts",
                        mountedM2tsEp);
        PlaybackController.EnginePlan m2tsPlan =
                PlaybackController.planEngine(
                        PlaybackController.ENGINE_MEDIA3, mountedM2tsEp.media, true);
        Cms.Episode mountedMp4Ep = new Cms.Episode();
        mountedMp4Ep.url = "https://cdn.example.invalid/data.iso";
        mountedMp4Ep.media = new JSONObject();
        mountedMp4Ep.media.put("_blurayLeaseId", "lease456");
        boolean markedMp4 =
                PlaybackController.annotateBlurayIsoPreflight(
                        mountedMp4Ep.url,
                        "http://127.0.0.1:45123/bluray/lease456/tok/stream.mp4",
                        mountedMp4Ep);
        PlaybackController.EnginePlan mp4Plan =
                PlaybackController.planEngine(
                        PlaybackController.ENGINE_MEDIA3, mountedMp4Ep.media, true);
        check(
                markedM2ts
                        && m2tsPlan.engine == PlaybackController.ENGINE_MPV
                        && !markedMp4
                        && mp4Plan.engine == PlaybackController.ENGINE_MEDIA3,
                "#6C: annotateBlurayIsoPreflight proactively routes Blu-ray .m2ts to MPV while keeping data-ISO .mp4 on Media3");

        // 6D. BdavM2tsExtractor sniffing, 192->188 byte stripping, SeekMap & RESULT_SEEK 192-byte
        // alignment, and MediaContentProbe BDAV classification
        final ByteArrayOutputStream strippedPackets = new ByteArrayOutputStream();
        final boolean[] emittedSeek = new boolean[1];
        final long[] seenLogicalLength = new long[1];
        androidx.media3.extractor.Extractor mockTsDelegate =
                new androidx.media3.extractor.Extractor() {
                    private androidx.media3.extractor.ExtractorOutput out;

                    @Override
                    public boolean sniff(androidx.media3.extractor.ExtractorInput input) {
                        return false;
                    }

                    @Override
                    public void init(androidx.media3.extractor.ExtractorOutput output) {
                        this.out = output;
                    }

                    @Override
                    public int read(
                            androidx.media3.extractor.ExtractorInput input,
                            androidx.media3.extractor.PositionHolder seekPosition)
                            throws java.io.IOException {
                        seenLogicalLength[0] = input.getLength();
                        if (!emittedSeek[0]) {
                            emittedSeek[0] = true;
                            out.seekMap(
                                    new androidx.media3.extractor.SeekMap() {
                                        @Override
                                        public boolean isSeekable() {
                                            return true;
                                        }

                                        @Override
                                        public long getDurationUs() {
                                            return 12_000_000L;
                                        }

                                        @Override
                                        public SeekPoints getSeekPoints(long timeUs) {
                                            return new SeekPoints(
                                                    new androidx.media3.extractor.SeekPoint(
                                                            timeUs, 3L * 188L));
                                        }
                                    });
                            seekPosition.position = 3L * 188L;
                            return RESULT_SEEK;
                        }
                        byte[] buf = new byte[100];
                        int n = input.read(buf, 0, buf.length);
                        if (n == androidx.media3.common.C.RESULT_END_OF_INPUT) {
                            return RESULT_END_OF_INPUT;
                        }
                        strippedPackets.write(buf, 0, n);
                        return RESULT_CONTINUE;
                    }

                    @Override
                    public void seek(long position, long timeUs) {}

                    @Override
                    public void release() {}
                };

        BdavM2tsExtractor bdavExtractor = new BdavM2tsExtractor(mockTsDelegate);
        boolean bdavMatched = bdavExtractor.sniff(newMemoryExtractorInput(bdavPayload, 0));

        byte[] ts188 = new byte[188 * 6];
        for (int i = 0; i < 6; i++) ts188[i * 188] = 0x47;
        boolean bdavRejected188 = !bdavExtractor.sniff(newMemoryExtractorInput(ts188, 0));

        final androidx.media3.extractor.SeekMap[] capturedSeekMap =
                new androidx.media3.extractor.SeekMap[1];
        bdavExtractor.init(
                new androidx.media3.extractor.ExtractorOutput() {
                    @Override
                    public androidx.media3.extractor.TrackOutput track(int id, int type) {
                        return new androidx.media3.extractor.DiscardingTrackOutput();
                    }

                    @Override
                    public void endTracks() {}

                    @Override
                    public void seekMap(androidx.media3.extractor.SeekMap seekMap) {
                        capturedSeekMap[0] = seekMap;
                    }
                });
        long readPos = 0L;
        androidx.media3.extractor.PositionHolder posHolder =
                new androidx.media3.extractor.PositionHolder();
        int safety = 0;
        long firstSeekTarget = -1L;
        while (safety++ < 256 && readPos < bdavPayload.length) {
            androidx.media3.extractor.DefaultExtractorInput in =
                    newMemoryExtractorInput(bdavPayload, (int) readPos);
            int res = androidx.media3.extractor.Extractor.RESULT_CONTINUE;
            while (res == androidx.media3.extractor.Extractor.RESULT_CONTINUE && safety++ < 256) {
                res = bdavExtractor.read(in, posHolder);
            }
            if (res == androidx.media3.extractor.Extractor.RESULT_SEEK) {
                readPos = posHolder.position;
                if (firstSeekTarget < 0L) firstSeekTarget = readPos;
            } else {
                break;
            }
        }
        byte[] stripped = strippedPackets.toByteArray();
        int totalPackets = bdavPayload.length / 192;
        int expectedStrippedPackets = totalPackets - 3;
        boolean allSyncOk = stripped.length == expectedStrippedPackets * 188;
        for (int p = 0; allSyncOk && p < expectedStrippedPackets; p++) {
            if ((stripped[p * 188] & 0xFF) != 0x47) {
                allSyncOk = false;
            }
        }
        check(
                bdavMatched
                        && bdavRejected188
                        && seenLogicalLength[0] == (long) totalPackets * 188L
                        && firstSeekTarget == 3L * 192L
                        && allSyncOk
                        && capturedSeekMap[0] != null
                        && capturedSeekMap[0].getSeekPoints(500_000L).first.position == 3L * 192L
                        && "video/mp2t"
                                .equals(
                                        MediaContentProbe.classify(
                                                bdavPayload,
                                                Math.min(512, bdavPayload.length),
                                                "")),
                "#6D: BdavM2tsExtractor sniffs 192-byte BDAV (rejecting 188-byte TS), strips 4-byte headers cleanly, and aligns SeekMap & RESULT_SEEK to 192-byte boundaries");

        String moviePlayerSrc = readUtf8(new File(srcRoot, "MoviePlayer.java"));
        String playbackSrc = readUtf8(new File(srcRoot, "PlaybackController.java"));
        String inlineSrc = readUtf8(new File(srcRoot, "MobileInlinePlayer.java"));
        check(
                moviePlayerSrc.contains("appendBdavM2tsExtractor(")
                        && playbackSrc.contains("annotateBlurayIsoPreflight(")
                        && inlineSrc.contains("PlaybackController.annotateBlurayIsoPreflight("),
                "#6E wiring: BdavM2tsExtractor wired into Media3 and annotateBlurayIsoPreflight wired into both inline & fullscreen playback");
    }

    private static androidx.media3.extractor.DefaultExtractorInput newMemoryExtractorInput(
            final byte[] data, final int startPos) {
        final int[] cursor = new int[] {startPos};
        androidx.media3.common.DataReader reader =
                (buffer, offset, length) -> {
                    if (cursor[0] >= data.length) {
                        return androidx.media3.common.C.RESULT_END_OF_INPUT;
                    }
                    int take = Math.min(length, data.length - cursor[0]);
                    System.arraycopy(data, cursor[0], buffer, offset, take);
                    cursor[0] += take;
                    return take;
                };
        return new androidx.media3.extractor.DefaultExtractorInput(reader, startPos, data.length);
    }

    private static void sendJson(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int r;
        while ((r = in.read(buf)) >= 0) {
            out.write(buf, 0, r);
        }
        return out.toByteArray();
    }

    private static void test7_Quark412RecoveryPuusRefreshAndCloudProxyRedirect(File srcRoot)
            throws Exception {
        // #7A: CloudMediaProxy same-vendor HTTPS CDN redirect cookie policy
        URI qOrigin = URI.create("https://drive-pc.quark.cn/file/1");
        URI qHop = URI.create("https://drive.quark.cn/file/2");
        URI qHttp = URI.create("http://drive.quark.cn/file/2");
        URI qBadPort = URI.create("https://drive.quark.cn:8443/file/2");
        URI uOrigin = URI.create("https://drive.uc.cn/file/1");
        URI uHop = URI.create("https://su.uc.cn/file/2");
        URI evil = URI.create("https://evil.example.invalid/steal");
        URI lookalike = new URI("https", "evil" + "quark.cn", "/x", null);
        check(
                CloudMediaProxy.isSameVendorCloudRedirect(qOrigin, qHop)
                        && CloudMediaProxy.isSameVendorCloudRedirect(uOrigin, uHop)
                        && !CloudMediaProxy.isSameVendorCloudRedirect(qOrigin, uHop)
                        && !CloudMediaProxy.isSameVendorCloudRedirect(qOrigin, qHttp)
                        && !CloudMediaProxy.isSameVendorCloudRedirect(qOrigin, qBadPort)
                        && !CloudMediaProxy.isSameVendorCloudRedirect(qOrigin, evil)
                        && !CloudMediaProxy.isSameVendorCloudRedirect(qOrigin, lookalike),
                "#7A1: CloudMediaProxy allows same-vendor HTTPS *.quark.cn/*.uc.cn CDN redirects only");

        String rawCookie = "__pus=pus_val; __puus=puus_val; __pugs=pugs_val; secret=leak_me";
        String qScoped = CloudMediaProxy.filterVendorRedirectCookie(qHop, rawCookie);
        String uScoped = CloudMediaProxy.filterVendorRedirectCookie(uHop, rawCookie);
        String evilScoped = CloudMediaProxy.filterVendorRedirectCookie(evil, rawCookie);
        check(
                qScoped.contains("__pus=pus_val")
                        && qScoped.contains("__puus=puus_val")
                        && !qScoped.contains("__pugs=")
                        && !qScoped.contains("secret=")
                        && uScoped.contains("__pugs=pugs_val")
                        && !uScoped.contains("secret=")
                        && evilScoped.isEmpty(),
                "#7A2: CloudMediaProxy vendor redirect cookie filter keeps only provider session keys");

        // #7B: CspEngine local proxy / direct Quark URL classification & expanded share spec parser
        check(
                CspEngine.isFtyLocalProxyUrl("http://127.0.0.1:6677/proxy/play/quark")
                        && !CspEngine.isFtyLocalProxyUrl("http://127.0.0.1:9978/proxy?do=quark")
                        && CspEngine.isProbeableLocalQuarkProxyUrl(
                                "http://127.0.0.1:6677/proxy/play/quark")
                        && CspEngine.isProbeableLocalQuarkProxyUrl(
                                "http://127.0.0.1:9978/proxy?do=quark")
                        && !CspEngine.isProbeableLocalQuarkProxyUrl(
                                "http://127.0.0.1:9978/cloud/lease/1")
                        && !CspEngine.isProbeableLocalQuarkProxyUrl(
                                "http://127.0.0.1:9978/bluray/stream/1")
                        && CspEngine.isDirectQuarkDownloadUrl("https://drive.quark.cn/dl/ep1.iso")
                        && !CspEngine.isDirectQuarkDownloadUrl(
                                "https://pan.quark.cn/s/abc123456789")
                        && !CspEngine.isDirectQuarkDownloadUrl(
                                "https://drive-pc.quark.cn/1/clouddrive/file/download")
                        && !CspEngine.isDirectQuarkDownloadUrl("https://cdn.example.invalid/a.mkv"),
                "#7B1: CspEngine classifies FTY/LocalProxy Quark proxies and direct Quark CDN URLs accurately");

        String sid = "ab12cd34ef56";
        String fid = "0123456789abcdef0123456789abcdef";
        String ftok = "tok_file_abc123456789";
        PersonalNetdiskLibrary.QuarkShareSpec uriSpec =
                PersonalNetdiskLibrary.parseQuarkShareSpec(
                        "quark://share?pwd_id="
                                + sid
                                + "&fid="
                                + fid
                                + "&stoken=st_1&share_fid_token="
                                + ftok);
        PersonalNetdiskLibrary.QuarkShareSpec dollarSpec =
                PersonalNetdiskLibrary.parseQuarkShareSpec(fid + "$" + ftok + "$" + sid + "$st_2");
        PersonalNetdiskLibrary.QuarkShareSpec jsonAliasSpec =
                PersonalNetdiskLibrary.parseQuarkShareSpec(
                        new JSONObject()
                                .put("pwd_id", sid)
                                .put("fid", fid)
                                .put("token", ftok)
                                .toString());
        check(
                uriSpec != null
                        && sid.equals(uriSpec.shareId)
                        && fid.equals(uriSpec.fid)
                        && dollarSpec != null
                        && sid.equals(dollarSpec.shareId)
                        && fid.equals(dollarSpec.fid)
                        && jsonAliasSpec != null
                        && ftok.equals(jsonAliasSpec.fileToken),
                "#7B2: parseQuarkShareSpec parses quark:// URIs, $-delimited tuples, and JSON token alias");

        // #7C: End-to-end mock Quark HTTP 412 recovery (__puus refresh + v3 UA retry + v2/play
        // fallback)
        final byte[] mkvDisguisedIso = new byte[4096];
        mkvDisguisedIso[0] = 0x1A;
        mkvDisguisedIso[1] = 0x45;
        mkvDisguisedIso[2] = (byte) 0xDF;
        mkvDisguisedIso[3] = (byte) 0xA3;
        for (int i = 4; i < mkvDisguisedIso.length; i++) {
            mkvDisguisedIso[i] = (byte) (i & 0xFF);
        }
        final byte[] transcodedPayload =
                "TRANSCODED_FALLBACK_MEDIA_PAYLOAD".getBytes(StandardCharsets.UTF_8);

        final AtomicInteger mode =
                new AtomicInteger(0); // 0=412-then-ok, 1=cdn-412->v2play, 2=all-412
        final AtomicBoolean memberStrippedStalePuus = new AtomicBoolean(false);
        final AtomicReference<String> retryDownloadUa = new AtomicReference<>("");
        final AtomicReference<String> retryDownloadOrigin = new AtomicReference<>("");
        final AtomicReference<String> retryDownloadCookie = new AtomicReference<>("");
        final AtomicReference<String> cdnObservedUa = new AtomicReference<>("");
        final AtomicReference<String> cdnObservedCookie = new AtomicReference<>("");
        final AtomicReference<String> v2PlaySupports = new AtomicReference<>("");

        HttpServer mockQuark = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        final int port = mockQuark.getAddress().getPort();
        mockQuark.createContext(
                "/1/clouddrive/member",
                ex -> {
                    String cookie = String.valueOf(ex.getRequestHeaders().getFirst("Cookie"));
                    if (cookie.contains("__pus=pus_412") && !cookie.contains("stale_puus_old")) {
                        memberStrippedStalePuus.set(true);
                    }
                    ex.getResponseHeaders()
                            .add("Set-Cookie", "__puus=fresh_puus_412; Path=/; HttpOnly");
                    sendJson(
                            ex,
                            200,
                            "{\"status\":200,\"code\":0,\"data\":{\"member_id\":\"u412\"}}");
                });
        mockQuark.createContext(
                "/1/clouddrive/file/sort",
                ex -> {
                    String q = ex.getRequestURI().getRawQuery();
                    if (q != null && q.contains("pdir_fid=temp_dir_412")) {
                        sendJson(ex, 200, "{\"status\":200,\"code\":0,\"data\":{\"list\":[]}}");
                    } else {
                        sendJson(
                                ex,
                                200,
                                "{\"status\":200,\"code\":0,\"data\":{\"list\":[{\"fid\":\"temp_dir_412\",\"file_name\":\"marco_temp\",\"dir\":true}]}}");
                    }
                });
        mockQuark.createContext(
                "/1/clouddrive/share/sharepage/save",
                ex -> {
                    readAll(ex.getRequestBody());
                    sendJson(
                            ex,
                            200,
                            "{\"status\":200,\"code\":0,\"data\":{\"finish\":true,\"save_as\":{\"save_as_top_fids\":[\"owned_iso_412\"]}}}");
                });
        mockQuark.createContext(
                "/1/clouddrive/file/download",
                ex -> {
                    readAll(ex.getRequestBody());
                    String cookie = String.valueOf(ex.getRequestHeaders().getFirst("Cookie"));
                    String ua = String.valueOf(ex.getRequestHeaders().getFirst("User-Agent"));
                    String origin = String.valueOf(ex.getRequestHeaders().getFirst("Origin"));
                    int m = mode.get();
                    if (m == 0) {
                        if (!cookie.contains("__puus=fresh_puus_412")) {
                            sendJson(
                                    ex,
                                    412,
                                    "{\"status\":412,\"code\":41200,\"message\":\"precondition\"}");
                            return;
                        }
                        retryDownloadUa.set(ua);
                        retryDownloadOrigin.set(origin);
                        retryDownloadCookie.set(cookie);
                        sendJson(
                                ex,
                                200,
                                "{\"status\":200,\"code\":0,\"data\":[{\"fid\":\"owned_iso_412\",\"file_name\":\"ep01.iso\",\"size\":"
                                        + mkvDisguisedIso.length
                                        + ",\"download_url\":\"http://127.0.0.1:"
                                        + port
                                        + "/cdn/ep01.iso\"}]}");
                        return;
                    }
                    if (m == 1) {
                        sendJson(
                                ex,
                                200,
                                "{\"status\":200,\"code\":0,\"data\":[{\"fid\":\"owned_iso_412\",\"file_name\":\"ep01.iso\",\"size\":"
                                        + mkvDisguisedIso.length
                                        + ",\"download_url\":\"http://127.0.0.1:"
                                        + port
                                        + "/cdn/always-412.iso\"}]}");
                        return;
                    }
                    sendJson(ex, 412, "{\"status\":412,\"code\":41200,\"message\":\"blocked\"}");
                });
        mockQuark.createContext(
                "/1/clouddrive/file/v2/play",
                ex -> {
                    String body = new String(readAll(ex.getRequestBody()), StandardCharsets.UTF_8);
                    v2PlaySupports.set(body);
                    if (mode.get() == 2) {
                        sendJson(
                                ex,
                                200,
                                "{\"status\":200,\"code\":0,\"data\":{\"video_list\":[]}}");
                        return;
                    }
                    sendJson(
                            ex,
                            200,
                            "{\"status\":200,\"code\":0,\"data\":{\"video_list\":["
                                    + "{\"resolution\":\"4k\",\"available\":false,\"video_info\":{\"url\":\"http://127.0.0.1:"
                                    + port
                                    + "/cdn/unavailable.m3u8\",\"available\":false}},"
                                    + "{\"resolution\":\"super\",\"available\":true,\"video_info\":{\"url\":\"http://127.0.0.1:"
                                    + port
                                    + "/cdn/transcoded.m3u8\",\"available\":true}}"
                                    + "]}}");
                });
        mockQuark.createContext(
                "/cdn/ep01.iso",
                ex -> {
                    cdnObservedUa.set(
                            String.valueOf(ex.getRequestHeaders().getFirst("User-Agent")));
                    cdnObservedCookie.set(
                            String.valueOf(ex.getRequestHeaders().getFirst("Cookie")));
                    String range = ex.getRequestHeaders().getFirst("Range");
                    int start = 0;
                    int end = mkvDisguisedIso.length - 1;
                    if (range != null && range.startsWith("bytes=")) {
                        String[] parts = range.substring(6).split("-", -1);
                        start = Integer.parseInt(parts[0]);
                        if (parts.length > 1 && !parts[1].isEmpty()) {
                            end = Math.min(end, Integer.parseInt(parts[1]));
                        }
                    }
                    int len = Math.max(0, end - start + 1);
                    ex.getResponseHeaders()
                            .set(
                                    "Content-Range",
                                    "bytes " + start + "-" + end + "/" + mkvDisguisedIso.length);
                    ex.sendResponseHeaders(206, len);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(mkvDisguisedIso, start, len);
                    }
                });
        mockQuark.createContext(
                "/cdn/always-412.iso", ex -> sendJson(ex, 412, "{\"error\":\"cdn_412\"}"));
        mockQuark.createContext(
                "/cdn/transcoded.m3u8",
                ex -> {
                    ex.getResponseHeaders()
                            .set(
                                    "Content-Range",
                                    "bytes 0-"
                                            + (transcodedPayload.length - 1)
                                            + "/"
                                            + transcodedPayload.length);
                    ex.sendResponseHeaders(206, transcodedPayload.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(transcodedPayload);
                    }
                });
        ExecutorService mockWorkers = Executors.newCachedThreadPool();
        mockQuark.setExecutor(mockWorkers);
        mockQuark.start();

        try (CloudMediaProxy proxy = new CloudMediaProxy()) {
            NetdiskStore.MemoryStore store = new NetdiskStore.MemoryStore();
            String grant = "__pus=pus_412; __puus=stale_puus_old";
            NetdiskStore.setCredential(store, NetdiskStore.DRIVE_QUARK, grant, "quark:uid:412");

            PersonalNetdiskLibrary.Endpoints ep = new PersonalNetdiskLibrary.Endpoints();
            ep.quarkDriveBase = "http://127.0.0.1:" + port;
            PersonalNetdiskLibrary lib = new PersonalNetdiskLibrary(store, ep, proxy);
            PersonalNetdiskLibrary.QuarkShareSpec spec =
                    new PersonalNetdiskLibrary.QuarkShareSpec(
                            sid, fid, "good_stoken", ftok, "0", "", mkvDisguisedIso.length, false);

            // Scenario 1: /file/download 412 -> refresh __puus + v3 UA + Origin -> disguised .iso
            // MKV succeeds
            mode.set(0);
            CloudMediaProxy.Lease lease412Recovered = lib.openQuarkShare(spec, grant, () -> true);
            String quarkOriginHdr = lib.quarkHeaders("a=1").get("Origin");
            check(
                    lease412Recovered != null
                            && !lease412Recovered.discImageHint
                            && memberStrippedStalePuus.get()
                            && PersonalNetdiskLibrary.QUARK_UA_V3.equals(retryDownloadUa.get())
                            && "https://pan.quark.cn".equals(quarkOriginHdr)
                            && retryDownloadCookie.get().contains("__puus=fresh_puus_412")
                            && PersonalNetdiskLibrary.QUARK_UA_V3.equals(cdnObservedUa.get())
                            && cdnObservedCookie.get().contains("__puus=fresh_puus_412"),
                    "#7C1: openQuarkShare recovers HTTP 412 via __puus refresh + v3 UA + Origin and streams disguised .iso with matching CDN UA/Cookie");
            if (lease412Recovered != null) {
                HttpURLConnection c =
                        (HttpURLConnection)
                                new URL(proxy.leaseUrl(lease412Recovered)).openConnection();
                c.setRequestProperty("Range", "bytes=0-15");
                int st = c.getResponseCode();
                byte[] got = readAll(c.getInputStream());
                c.disconnect();
                check(
                        st == 206 && got.length == 16 && got[0] == 0x1A && got[1] == 0x45,
                        "#7C1b: recovered 412 lease serves exact MKV header bytes");
                proxy.releaseLease(lease412Recovered);
            }

            // Scenario 2: CDN returns 412 on .iso -> falls back cleanly to v2/play (fmp4,m3u8)
            // skipping unavailable entry
            mode.set(1);
            CloudMediaProxy.Lease fallbackLease = lib.openQuarkShare(spec, grant, () -> true);
            check(
                    fallbackLease != null
                            && !fallbackLease.discImageHint
                            && v2PlaySupports.get().contains("m3u8"),
                    "#7C2: openQuarkShare detects .iso CDN 412 and switches to available v2/play (fmp4,m3u8) fallback");
            if (fallbackLease != null) {
                HttpURLConnection c =
                        (HttpURLConnection) new URL(proxy.leaseUrl(fallbackLease)).openConnection();
                c.setRequestProperty("Range", "bytes=0-" + (transcodedPayload.length - 1));
                int st = c.getResponseCode();
                byte[] got = readAll(c.getInputStream());
                c.disconnect();
                check(
                        st == 206 && Arrays.equals(transcodedPayload, got),
                        "#7C2b: transcoded fallback lease serves exact stream bytes");
                proxy.releaseLease(fallbackLease);
            }

            // Scenario 3: Persistent 412 with no transcode raises explicit quark_download_412 error
            mode.set(2);
            boolean raised412 = false;
            try {
                lib.openQuarkShare(spec, grant, () -> true);
            } catch (PersonalNetdiskLibrary.PersonalCloudException ex) {
                raised412 =
                        "quark_download_412".equals(ex.code)
                                && !ex.requiresReauth
                                && ex.getMessage() != null
                                && ex.getMessage().contains("412");
            }
            check(
                    raised412,
                    "#7C3: persistent 412 without transcode throws actionable quark_download_412 error");

            // Scenario 4: refreshedQuarkCookie refreshes __puus without mutating NetdiskStore grant
            String refreshedCookie = lib.refreshedQuarkCookie(grant);
            check(
                    refreshedCookie.contains("__puus=fresh_puus_412")
                            && grant.equals(
                                    NetdiskStore.getCredential(store, NetdiskStore.DRIVE_QUARK)),
                    "#7C4: refreshedQuarkCookie returns fresh __puus while leaving NetdiskStore grant unchanged");

            // #7D: CspEngine.probeUrlHttpStatus detects HTTP 412 directly + static wiring checks
            int probedStatus =
                    CspEngine.probeUrlHttpStatus(
                            "http://127.0.0.1:" + port + "/cdn/always-412.iso",
                            Collections.emptyMap());
            String cspSrc = readUtf8(new File(srcRoot, "CspEngine.java"));
            String ftySrc = readUtf8(new File(srcRoot, "FtyQuarkSession.java"));
            String isoProxySrc = readUtf8(new File(srcRoot, "BlurayIsoProxy.java"));
            check(
                    probedStatus == 412
                            && cspSrc.contains("prepareQuarkCookie()")
                            && cspSrc.contains("isProbeableLocalQuarkProxyUrl(")
                            && cspSrc.contains("isDirectQuarkDownloadUrl(")
                            && ftySrc.contains("String refreshedWebCookie")
                            && isoProxySrc.contains("status == 412"),
                    "#7D: probeUrlHttpStatus detects 412 and CspEngine/FtyQuarkSession/BlurayIsoProxy wiring intact");
        } finally {
            mockQuark.stop(0);
            mockWorkers.shutdownNow();
        }
    }
}
