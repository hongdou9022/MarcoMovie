package com.cloud.movie;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure-JVM regression checks for the 4 Android Mobile user feedback enhancements:
 * 1. Editable show title input in online subtitle search
 * 2. Deduplicated, reorganized Mobile Settings entries (single canonical entry per target)
 * 3. Persistent multi-select fixed search sources with instant filtering
 * 4. Cross-source watch history merging & auto-resume (TMDB / Douban / safe title+season)
 */
public final class MobileFeedback4FeaturesChecks {
    private static int passed;

    private static void check(boolean cond, String label) {
        if (!cond) {
            throw new AssertionError("FAILED: " + label);
        }
        passed++;
        System.out.println("PASS: " + label);
    }

    private static String readUtf8(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    private static Cms.Site site(String key, String name, boolean searchable) {
        Cms.Site s = new Cms.Site();
        s.key = key;
        s.name = name;
        s.api = "https://example.invalid/api/" + key;
        s.searchable = searchable;
        s.quickSearch = true;
        return s;
    }

    private static Cms.Episode ep(String name, String url) {
        Cms.Episode e = new Cms.Episode();
        e.name = name;
        e.url = url;
        return e;
    }

    private static Cms.Line line(String name, Cms.Episode... eps) {
        Cms.Line l = new Cms.Line();
        l.name = name;
        if (eps != null) {
            Collections.addAll(l.episodes, eps);
        }
        return l;
    }

    private static Cms.Video video(String id, String title, String year, Cms.Line... lines) {
        Cms.Video v = new Cms.Video();
        v.id = id;
        v.title = title;
        v.year = year;
        if (lines != null) {
            Collections.addAll(v.lines, lines);
        }
        return v;
    }

    private static WatchHistory.Entry historyEntry(
            String siteKey,
            String vodId,
            String title,
            String lineName,
            String epName,
            int idx,
            int posMs,
            int durMs,
            long updatedMs,
            String tmdbKey,
            String doubanId,
            String mediaYear) {
        WatchHistory.Entry e = new WatchHistory.Entry();
        e.site = siteKey;
        e.id = vodId;
        e.title = title;
        e.poster = "";
        e.line = lineName;
        e.episode = epName;
        e.index = idx;
        e.position = posMs;
        e.duration = durMs;
        e.updated = updatedMs;
        e.tmdbKey = tmdbKey;
        e.doubanId = doubanId;
        e.mediaYear = mediaYear;
        return e;
    }

    public static void main(String[] args) throws Exception {
        File srcRoot = new File(args[0]);

        test1_OnlineSubtitleEditableQuery(srcRoot);
        test2_SettingsReorgAndDeduplication(srcRoot);
        test3_FixedMultiSelectSearchSources(srcRoot);
        test4_CrossSourceHistoryMergingAndResume(srcRoot);

        System.out.println("ALL " + passed + " MobileFeedback4FeaturesChecks PASSED");
    }

    private static void test1_OnlineSubtitleEditableQuery(File srcRoot) throws Exception {
        String clean1 =
                OnlineSubtitleDanmakuService.defaultOnlineSubtitleQuery(
                        "[4K臻彩] 庆余年 第二季 【国语中字】 蓝光原盘");
        check(
                "庆余年 第二季".equals(clean1),
                "F1: defaultOnlineSubtitleQuery strips quality/edition modifiers (got="
                        + clean1
                        + ")");

        String clean2 =
                OnlineSubtitleDanmakuService.defaultOnlineSubtitleQuery("沙丘2 (2024) [HDR] 未删减版");
        check(
                clean2.contains("沙丘2") && !clean2.contains("HDR") && !clean2.contains("未删减"),
                "F1: defaultOnlineSubtitleQuery strips trailing HDR/uncut modifiers (got="
                        + clean2
                        + ")");

        String manual =
                OnlineSubtitleDanmakuService.normalizeManualSubtitleQuery(
                        "  Breaking   Bad\tS01E01\n");
        check(
                "Breaking Bad S01E01".equals(manual),
                "F1: normalizeManualSubtitleQuery preserves intentional season/episode tokens (got="
                        + manual
                        + ")");

        String resolvedManual =
                OnlineSubtitleDanmakuService.resolveOnlineSubtitleQuery("Dune 2021 HDR", true);
        check(
                "Dune 2021 HDR".equals(resolvedManual),
                "F1: resolveOnlineSubtitleQuery(..., true) honors manual edits verbatim");

        StringBuilder longInput = new StringBuilder();
        for (int i = 0; i < 200; i++) longInput.append('a');
        check(
                OnlineSubtitleDanmakuService.normalizeManualSubtitleQuery(longInput.toString())
                                .length()
                        == 120,
                "F1: normalizeManualSubtitleQuery caps query length at 120 chars");

        String controlsSrc = readUtf8(new File(srcRoot, "PlaybackControls.java"));
        String subSvcSrc = readUtf8(new File(srcRoot, "OnlineSubtitleDanmakuService.java"));
        check(
                controlsSrc.contains("\"mobile-online-sub-query-input\"")
                        && controlsSrc.contains("\"mobile-online-sub-search-btn\"")
                        && controlsSrc.contains("REMEMBERED_SUBTITLE_QUERIES")
                        && controlsSrc.contains("void showMobileSubtitleSheet(int initialTab)")
                        && controlsSrc.contains("showMobileSubtitleSheet(0);")
                        && controlsSrc.contains("showMobileSubtitleSheet(1);")
                        && controlsSrc.contains(
                                "searchOnlineSubtitlesAsync(\n                            a,\n                            typed,\n                            true,")
                        && subSvcSrc.contains("defaultOnlineSubtitleQuery(")
                        && subSvcSrc.contains("normalizeManualSubtitleQuery("),
                "F1 wiring: PlaybackControls exposes editable title input, manual search trigger, session memory, and unified HUD routing");
    }

    private static void test2_SettingsReorgAndDeduplication(File srcRoot) throws Exception {
        check(Prefs.KEYS.length == 46, "F2: Prefs.KEYS remains strictly 46");
        List<String> mobileKeys = Arrays.asList(Prefs.MOBILE_KEYS);
        check(
                mobileKeys.contains(Prefs.MOBILE_SEARCH_PINNED_SITES)
                        && mobileKeys.contains(Prefs.HISTORY_CROSS_SOURCE_MERGE),
                "F2: new mobile prefs reside exclusively in Prefs.MOBILE_KEYS");
        check(
                Boolean.TRUE.equals(
                                Prefs.sanitizeMobileSetting(
                                        Prefs.HISTORY_CROSS_SOURCE_MERGE, Boolean.TRUE))
                        && Boolean.FALSE.equals(
                                Prefs.sanitizeMobileSetting(
                                        Prefs.HISTORY_CROSS_SOURCE_MERGE, Boolean.FALSE))
                        && Prefs.sanitizeMobileSetting(Prefs.HISTORY_CROSS_SOURCE_MERGE, "yes")
                                == null
                        && "{\"o:abc\":[\"s1\"]}"
                                .equals(
                                        Prefs.sanitizeMobileSetting(
                                                Prefs.MOBILE_SEARCH_PINNED_SITES,
                                                "{\"o:abc\":[\"s1\"]}"))
                        && Prefs.sanitizeMobileSetting(Prefs.MOBILE_SEARCH_PINNED_SITES, "not-json")
                                == null,
                "F2: Prefs.sanitizeMobileSetting validates HISTORY_CROSS_SOURCE_MERGE and MOBILE_SEARCH_PINNED_SITES");

        // Verify root overview clusters cover all 8 sub-pages with zero duplicates.
        List<MobileSettingsScreen.RootClusterSpec> clusters =
                MobileSettingsScreen.rootOverviewClusters();
        Set<Integer> seenSubs = new HashSet<>();
        int totalEntries = 0;
        for (MobileSettingsScreen.RootClusterSpec c : clusters) {
            for (int sub : c.subPages) {
                totalEntries++;
                seenSubs.add(sub);
            }
        }
        check(
                clusters.size() == 4
                        && totalEntries == 8
                        && seenSubs.size() == 8
                        && seenSubs.contains(MobileSettingsIndex.SUB_ACCOUNT),
                "F2: MobileSettingsScreen root overview has 4 clusters covering all 8 sub-pages with zero duplication");
        check(
                MobileSettingsIndex.hasUniqueKeys(),
                "F2: MobileSettingsIndex has globally unique setting keys");
        for (String term : Arrays.asList("网站线路", "登录设备", "刷新订阅", "退出登录")) {
            List<MobileSettingsIndex.Entry> hits = MobileSettingsIndex.search(term, false);
            check(
                    hits.size() == 1 && hits.get(0).subPage == MobileSettingsIndex.SUB_ACCOUNT,
                    "F2: account search routes to the one account page: " + term);
        }
        for (String term : Arrays.asList("ai缓存", "崩溃", "日志", "多仓")) {
            check(
                    MobileSettingsIndex.search(term, true).isEmpty(),
                    "F2: removed tools do not match unrelated settings: " + term);
        }
        for (String term : Arrays.asList("搜索历史", "观看历史", "观看记录", "清理缓存")) {
            List<MobileSettingsIndex.Entry> hits = MobileSettingsIndex.search(term, true);
            String key =
                    term.equals("清理缓存")
                            ? "ms-clear-caches"
                            : term.equals("搜索历史") ? "ms-clear-search" : "ms-watch-history";
            check(
                    hits.size() == 1 && key.equals(hits.get(0).key),
                    "F2: separate destination for " + term);
        }
        check(
                "1 B".equals(MobileSettingsScreen.cacheSizeLabel(1))
                        && "100 KB".equals(MobileSettingsScreen.cacheSizeLabel(102400))
                        && "1.5 MB".equals(MobileSettingsScreen.cacheSizeLabel(1572864)),
                "F2: non-empty caches smaller than one MB do not appear empty");

        java.nio.file.Path folder = Files.createTempDirectory("settings-cache-");
        String[] files = {
            "curated_discovery_v1.json",
            "curated_discovery_v2.json",
            "studio_posters_v1.json",
            "untouched.json"
        };
        try {
            for (String file : files) Files.write(folder.resolve(file), new byte[31]);
            check(
                    MobileCuratedDiscovery.cacheBytes(folder.toFile()) == 93,
                    "F2: counts curated snapshots only");
            MobileCuratedDiscovery.clearCache(folder.toFile());
            check(
                    MobileCuratedDiscovery.cacheBytes(folder.toFile()) == 0
                            && Files.size(folder.resolve("untouched.json")) == 31,
                    "F2: clearing cached posters and charts preserves unrelated app data");
        } finally {
            for (String file : files) Files.deleteIfExists(folder.resolve(file));
            Files.deleteIfExists(folder);
        }

        boolean foundCrossSource = false;
        for (MobileSettingsIndex.Entry e : MobileSettingsIndex.search("跨源")) {
            if ("ms-history-cross-source".equals(e.key)
                    && e.subPage == MobileSettingsIndex.SUB_PLAYBACK) {
                foundCrossSource = true;
            }
        }
        boolean foundWebsiteMetadata = false;
        for (MobileSettingsIndex.Entry e : MobileSettingsIndex.search("网站影视元数据")) {
            if ("ms-web-metadata".equals(e.key) && e.subPage == MobileSettingsIndex.SUB_SERVICES) {
                foundWebsiteMetadata = true;
            }
        }
        check(
                foundCrossSource && foundWebsiteMetadata,
                "F2: MobileSettingsIndex indexes ms-history-cross-source and ms-web-metadata");

        String settingsSrc = readUtf8(new File(srcRoot, "MobileSettingsScreen.java"));
        check(
                settingsSrc.split("revealSheetSetting\\(a, container, highlightKey\\);", -1).length
                                == 3
                        && settingsSrc.contains("row.requestRectangleOnScreen(")
                        && settingsSrc.contains("row.getOverlay().remove(tint)"),
                "F2: both settings sheets scroll to offscreen search targets and retain row backgrounds");
        String ratingsSrc = readUtf8(new File(srcRoot, "MobileRatingBadges.java"));
        int rootStart = settingsSrc.indexOf("private static void renderRootOverview(");
        int rootEnd = settingsSrc.indexOf("private static View buildRootSubPageEntryRow(");
        String rootBlock =
                (rootStart >= 0 && rootEnd > rootStart)
                        ? settingsSrc.substring(rootStart, rootEnd)
                        : "";
        check(
                !rootBlock.contains("tmdbPersonalApiRow(")
                        && !rootBlock.contains("detailRatingsRow(")
                        && !rootBlock.contains("mediaBadgesRow(")
                        && !rootBlock.contains("ms-grp-contact")
                        && !settingsSrc.contains("\"ms-grp-contact\"")
                        && settingsSrc.contains("MobileAccountPage.openMedia(a)")
                        && !settingsSrc.contains("showTmdbPersonalApiSheet(")
                        && !settingsSrc.contains("showRatingSettingsSheet(")
                        && !ratingsSrc.contains("SECRET_MDBLIST_API_KEY")
                        && ratingsSrc.contains("MobileAccountPage.openMedia(a, onSettingsChanged)"),
                "F2 wiring: root overview and settings sub-sheets eliminate duplicate entries to the same pages");
    }

    private static void test3_FixedMultiSelectSearchSources(File srcRoot) throws Exception {
        Cms.Site s1 = site("quark_4k", "夸克 4K 影院", true);
        Cms.Site s2 = site("cms_fast", "极速直连", true);
        Cms.Site s3 = site("baidu_hd", "百度高清库", true);
        Cms.Site s4 = site("hidden_nonsearch", "不可搜索源", false);
        List<Cms.Site> available = Arrays.asList(s1, s2, s3);

        Cms.Config cfg = new Cms.Config();
        cfg.sites.addAll(Arrays.asList(s1, s2, s3, s4));
        String scopeA = MobileSearchPage.configScopeKey("https://sub.example/a.json", cfg);
        String scopeB = MobileSearchPage.configScopeKey("https://sub.example/b.json", cfg);
        check(
                !scopeA.equals(scopeB),
                "F3: distinct subscriptions produce distinct pinned-source scopes");

        Set<String> pinnedA = new LinkedHashSet<>(Arrays.asList("quark_4k", "baidu_hd"));
        Set<String> pinnedB = new LinkedHashSet<>(Collections.singletonList("cms_fast"));
        String encoded1 = MobileSearchPage.encodePinnedSiteKeysForScope("", scopeA, pinnedA);
        String encoded2 = MobileSearchPage.encodePinnedSiteKeysForScope(encoded1, scopeB, pinnedB);
        check(
                MobileSearchPage.decodePinnedSiteKeysForScope(encoded2, scopeA).equals(pinnedA)
                        && MobileSearchPage.decodePinnedSiteKeysForScope(encoded2, scopeB)
                                .equals(pinnedB),
                "F3: pinned site multi-selection persists and isolates per subscription scope");

        String clearedA =
                MobileSearchPage.encodePinnedSiteKeysForScope(
                        encoded2, scopeA, Collections.<String>emptySet());
        check(
                MobileSearchPage.decodePinnedSiteKeysForScope(clearedA, scopeA).isEmpty()
                        && MobileSearchPage.decodePinnedSiteKeysForScope(clearedA, scopeB)
                                .equals(pinnedB),
                "F3: clearing one scope preserves other scopes");

        Set<String> withStale =
                new LinkedHashSet<>(
                        Arrays.asList("quark_4k", "deleted_old_site", "hidden_nonsearch"));
        Set<String> eff = MobileSearchPage.resolveEffectiveSelectedSiteKeys(withStale, cfg.sites);
        check(
                eff.size() == 1 && eff.contains("quark_4k"),
                "F3: resolveEffectiveSelectedSiteKeys strips stale and non-searchable site keys");

        List<Cms.Site> onlyPinned =
                MobileSearchPage.filterSitesByPinnedSelection(available, pinnedA);
        check(
                onlyPinned.size() == 2
                        && "quark_4k".equals(onlyPinned.get(0).key)
                        && "baidu_hd".equals(onlyPinned.get(1).key),
                "F3: filterSitesByPinnedSelection strictly searches ONLY pinned multi-selected sources");

        List<Cms.Site> allDefault =
                MobileSearchPage.filterSitesByPinnedSelection(
                        available, Collections.<String>emptySet());
        check(
                allDefault.size() == 3,
                "F3: filterSitesByPinnedSelection returns all searchable sources when none pinned");

        List<Cms.Site> qFiltered =
                MobileSearchPage.filterScopeSitesByQuery(available, "夸克", pinnedA, false);
        List<Cms.Site> onlySelFiltered =
                MobileSearchPage.filterScopeSitesByQuery(available, "", pinnedA, true);
        check(
                qFiltered.size() == 1
                        && "quark_4k".equals(qFiltered.get(0).key)
                        && onlySelFiltered.size() == 2,
                "F3: filterScopeSitesByQuery filters by keyword and selected-only toggle");

        String searchSrc = readUtf8(new File(srcRoot, "MobileSearchPage.java"));
        check(
                !searchSrc.contains("\"search-pinned-chips-strip\"")
                        && !searchSrc.contains("\"search-multi-source-btn\"")
                        && searchSrc.contains("collectAvailableSearchableSites(a, activeConfig)")
                        && MobileSearchPage.resolveTargetSitesForSearch(available, null, pinnedA)
                                .equals(available)
                        && MobileSearchPage.resolveTargetSitesForSearch(available, null, withStale)
                                .equals(available),
                "F3 wiring: old pins remain decodable but cannot narrow the current website catalog");
    }

    private static void test4_CrossSourceHistoryMergingAndResume(File srcRoot) throws Exception {
        // 4A: WatchHistory canonical ID sanitization & round-trip
        check(
                "tv:197067".equals(WatchHistory.sanitizeTmdbKey("tmdb:TV:197067"))
                        && "movie:157336".equals(WatchHistory.sanitizeTmdbKey("movie:157336"))
                        && WatchHistory.sanitizeTmdbKey("https://evil.test/?token=123").isEmpty()
                        && "26647087".equals(WatchHistory.sanitizeDoubanId("douban:26647087"))
                        && WatchHistory.sanitizeDoubanId("123").isEmpty()
                        && "2023".equals(WatchHistory.sanitizeMediaYear("2023-01-15")),
                "F4: WatchHistory strictly sanitizes tmdbKey, doubanId, and mediaYear");

        WatchHistory.Entry seeded =
                WatchHistory.buildPlaybackEntry(
                        "low_res_site",
                        "vid_100",
                        "三体",
                        "https://img.example/poster.jpg",
                        "极速直连",
                        "line_fast",
                        "",
                        "第5集",
                        "https://cdn.example/ep5.m3u8",
                        4,
                        1_455_000,
                        2_700_000,
                        10_000L,
                        null,
                        "tv:197067",
                        "26647087",
                        "2023");
        String storedJson = WatchHistory.upsert("[]", seeded);
        List<WatchHistory.Entry> roundTripped = WatchHistory.read(storedJson);
        check(
                roundTripped.size() == 1
                        && "tv:197067".equals(roundTripped.get(0).tmdbKey)
                        && "26647087".equals(roundTripped.get(0).doubanId)
                        && "2023".equals(roundTripped.get(0).mediaYear),
                "F4: WatchHistory persists and restores tmdbKey, doubanId, and mediaYear");

        // Backfill canonical identity without modifying position or updated timestamp
        WatchHistory.Entry bare =
                historyEntry(
                        "quark_site",
                        "q_200",
                        "三体 4K",
                        "夸克原画",
                        "第5集",
                        4,
                        900_000,
                        2_700_000,
                        20_000L,
                        "",
                        "",
                        "");
        String bareJson = WatchHistory.upsert("[]", bare);
        String enrichedJson =
                WatchHistory.enrichIdentity(
                        bareJson, "quark_site", "q_200", "tv:197067", "26647087", "2023");
        WatchHistory.Entry enriched = WatchHistory.read(enrichedJson).get(0);
        check(
                "tv:197067".equals(enriched.tmdbKey)
                        && "26647087".equals(enriched.doubanId)
                        && enriched.position == 900_000
                        && enriched.updated == 20_000L,
                "F4: WatchHistory.enrichIdentity backfills TMDB/Douban IDs without mutating position or timestamp");

        // 4B: Matching rules (TMDB alias, Douban subject, title+season fallback, and conflict
        // guards)
        WatchHistory.Entry enInterstellar =
                historyEntry(
                        "site_en",
                        "1",
                        "Interstellar",
                        "线路1",
                        "正片",
                        0,
                        2_400_000,
                        9_000_000,
                        50_000L,
                        "movie:157336",
                        "",
                        "2014");
        WatchHistory.Entry zhInterstellar =
                historyEntry(
                        "site_quark",
                        "q1",
                        "星际穿越 [4K HDR]",
                        "夸克原画",
                        "蓝光正片",
                        0,
                        3_600_000,
                        9_000_000,
                        60_000L,
                        "movie:157336",
                        "1889243",
                        "2014");
        check(
                CrossSourceHistoryMerger.matchKind(
                                CrossSourceHistoryMerger.extractIdentity(enInterstellar),
                                CrossSourceHistoryMerger.extractIdentity(zhInterstellar))
                        == CrossSourceHistoryMerger.MATCH_TMDB,
                "F4: TMDB movie ID links cross-language aliases (Interstellar <-> 星际穿越)");

        WatchHistory.Entry doubanA =
                historyEntry(
                        "site_a",
                        "a1",
                        "漫长的季节 [1080P]",
                        "直连",
                        "第3集",
                        2,
                        600_000,
                        3_600_000,
                        30_000L,
                        "",
                        "35588177",
                        "2023");
        WatchHistory.Entry doubanB =
                historyEntry(
                        "site_b",
                        "b2",
                        "漫长的季节·网盘高码",
                        "夸克",
                        "第3集",
                        2,
                        1_200_000,
                        3_600_000,
                        40_000L,
                        "",
                        "35588177",
                        "2023");
        check(
                CrossSourceHistoryMerger.matchKind(
                                CrossSourceHistoryMerger.extractIdentity(doubanA),
                                CrossSourceHistoryMerger.extractIdentity(doubanB))
                        == CrossSourceHistoryMerger.MATCH_DOUBAN,
                "F4: Douban subject ID links noisy source variants");

        WatchHistory.Entry s1Entry =
                historyEntry(
                        "site_a",
                        "s1",
                        "庆余年 第一季",
                        "直连",
                        "第5集",
                        4,
                        500_000,
                        2_700_000,
                        10_000L,
                        "tv:95932",
                        "25853071",
                        "2019");
        WatchHistory.Entry s2Entry =
                historyEntry(
                        "site_b",
                        "s2",
                        "庆余年 第二季",
                        "夸克",
                        "第5集",
                        4,
                        800_000,
                        2_700_000,
                        20_000L,
                        "tv:95932",
                        "34937650",
                        "2024");
        WatchHistory.Entry s2Alias =
                historyEntry(
                        "site_c",
                        "s2c",
                        "庆余年2 [4K HDR]",
                        "百度",
                        "第5集",
                        4,
                        1_100_000,
                        2_700_000,
                        30_000L,
                        "",
                        "",
                        "");
        check(
                CrossSourceHistoryMerger.matchKind(
                                CrossSourceHistoryMerger.extractIdentity(s1Entry),
                                CrossSourceHistoryMerger.extractIdentity(s2Entry))
                        == CrossSourceHistoryMerger.MATCH_NONE,
                "F4: TV Season 1 and Season 2 never falsely merge even under shared TMDB TV ID");
        check(
                CrossSourceHistoryMerger.matchKind(
                                CrossSourceHistoryMerger.extractIdentity(s2Entry),
                                CrossSourceHistoryMerger.extractIdentity(s2Alias))
                        == CrossSourceHistoryMerger.MATCH_TITLE,
                "F4: 庆余年 第二季 matches 庆余年2 [4K HDR] via normalized title + explicit season");

        // Remake year conflict guard
        WatchHistory.Entry remake1983 =
                historyEntry(
                        "site_a", "r1", "射雕英雄传", "直连", "第1集", 0, 100_000, 2_700_000, 10_000L, "",
                        "", "1983");
        WatchHistory.Entry remake2017 =
                historyEntry(
                        "site_b", "r2", "射雕英雄传", "夸克", "第1集", 0, 200_000, 2_700_000, 20_000L, "",
                        "", "2017");
        check(
                CrossSourceHistoryMerger.matchKind(
                                CrossSourceHistoryMerger.extractIdentity(remake1983),
                                CrossSourceHistoryMerger.extractIdentity(remake2017))
                        == CrossSourceHistoryMerger.MATCH_NONE,
                "F4: different-year remakes never falsely merge by title");

        // 4C: Unified display collapse & removal keys
        List<WatchHistory.Entry> rawList =
                Arrays.asList(enInterstellar, zhInterstellar, s1Entry, s2Entry, s2Alias);
        List<WatchHistory.Entry> mergedDisplay =
                CrossSourceHistoryMerger.collapseForDisplay(rawList, null, true);
        check(
                mergedDisplay.size() == 3
                        && "site_quark".equals(mergedDisplay.get(0).site)
                        && mergedDisplay.get(0).position == 3_600_000
                        && "site_c".equals(mergedDisplay.get(1).site)
                        && "tv:95932".equals(mergedDisplay.get(1).tmdbKey)
                        && "34937650".equals(mergedDisplay.get(1).doubanId),
                "F4: collapseForDisplay collapses cross-source entries into 1 newest entry per work and backfills TMDB/Douban IDs");

        List<WatchHistory.Entry> unmergedDisplay =
                CrossSourceHistoryMerger.collapseForDisplay(rawList, null, false);
        check(
                unmergedDisplay.size() == 5,
                "F4: collapseForDisplay leaves cross-source rows separate when merge toggle is off");

        List<String> removeKeys =
                CrossSourceHistoryMerger.matchingKeysForRemoval(rawList, s2Alias, null, true);
        check(
                removeKeys.size() == 2
                        && removeKeys.contains(s2Entry.key())
                        && removeKeys.contains(s2Alias.key())
                        && !removeKeys.contains(s1Entry.key()),
                "F4: matchingKeysForRemoval collects all merged cross-source sibling keys without touching other seasons");

        // 4D: Scenario 1 & 2 cross-source playback resume (low-res mobile <-> Quark 4K)
        Cms.Site lowSite = site("mobile_low", "省流直连源", true);
        Cms.Site quarkSite = site("quark_4k", "夸克原画源", true);
        Cms.Episode qTrailer = ep("先导预告", "quark://share/t0");
        Cms.Episode qEp5 = ep("第5集", "quark://share/e5");
        Cms.Episode qEp6 = ep("第6集", "quark://share/e6");
        Cms.Line quarkLine = line("夸克 4K 原画", qTrailer, qEp5, qEp6);
        Cms.Video quarkVideo = video("qv_500", "三体 [4K HDR]", "2023", quarkLine);

        List<WatchHistory.Entry> historyAfterSubway = Collections.singletonList(seeded);
        CrossSourceHistoryMerger.BookmarkMatchResult detailMatch =
                CrossSourceHistoryMerger.findBestBookmarkForVideo(
                        historyAfterSubway,
                        quarkSite,
                        quarkVideo,
                        "tv:197067",
                        "26647087",
                        "2023",
                        true);
        check(
                detailMatch != null
                        && detailMatch.fromCrossSource
                        && detailMatch.matchKind == CrossSourceHistoryMerger.MATCH_TMDB
                        && detailMatch.bookmark.position == 1_455_000,
                "F4 Scenario 2: opening Quark 4K source finds newer subway low-res progress via TMDB");

        CrossSourceHistoryMerger.EpisodeResumeMatch ep5Resume =
                CrossSourceHistoryMerger.findBestBookmarkForEpisode(
                        historyAfterSubway,
                        quarkSite,
                        quarkVideo,
                        quarkLine,
                        qEp5,
                        1,
                        "tv:197067",
                        "26647087",
                        "2023",
                        true);
        CrossSourceHistoryMerger.EpisodeResumeMatch ep6Resume =
                CrossSourceHistoryMerger.findBestBookmarkForEpisode(
                        historyAfterSubway,
                        quarkSite,
                        quarkVideo,
                        quarkLine,
                        qEp6,
                        2,
                        "tv:197067",
                        "26647087",
                        "2023",
                        true);
        check(
                ep5Resume != null
                        && ep5Resume.fromCrossSource
                        && ep5Resume.resumePositionMs == 1_455_000
                        && ep6Resume == null,
                "F4: cross-source episode resume transfers 24:15 strictly onto E05 and never onto E06");

        // Switch back from Quark 4K (watched further to 35:00) to mobile low-res source
        WatchHistory.Entry quarkNewer =
                WatchHistory.buildPlaybackEntry(
                        quarkSite.key,
                        quarkVideo.id,
                        quarkVideo.title,
                        "",
                        quarkLine.name,
                        quarkLine.lineId(),
                        "quark",
                        qEp5.name,
                        qEp5.url,
                        1,
                        2_100_000,
                        2_700_000,
                        50_000L,
                        ep5Resume.bookmark);
        Cms.Episode lowEp5 = ep("第5集", "https://cdn.example/ep5.m3u8");
        Cms.Line lowLine =
                line(
                        "极速直连",
                        ep("第1集", "u1"),
                        ep("第2集", "u2"),
                        ep("第3集", "u3"),
                        ep("第4集", "u4"),
                        lowEp5);
        Cms.Video lowVideo = video("vid_100", "三体", "2023", lowLine);
        List<WatchHistory.Entry> bothHistory = Arrays.asList(quarkNewer, seeded);
        CrossSourceHistoryMerger.EpisodeResumeMatch backToMobile =
                CrossSourceHistoryMerger.findBestBookmarkForEpisode(
                        bothHistory, lowSite, lowVideo, lowLine, lowEp5, 4, "", "", "2023", true);
        check(
                backToMobile != null
                        && backToMobile.fromCrossSource
                        && backToMobile.resumePositionMs == 2_100_000,
                "F4 Scenario 2 reverse: returning to low-res mobile source inherits newer 35:00 Quark progress");

        // Mid-playback line switch skips trailer offset and matches exact episode
        Cms.Episode switched =
                HistoryResumeMatcher.findMatchingEpisodeForLineSwitch(
                        quarkVideo, lowLine, lowEp5, quarkLine);
        check(
                switched == qEp5,
                "F4 Scenario 1: findMatchingEpisodeForLineSwitch maps 第5集 accurately across lines with trailer offset");

        // Static wiring checks
        String detailSrc = readUtf8(new File(srcRoot, "MobileDetailScreen.java"));
        String inlineSrc = readUtf8(new File(srcRoot, "MobileInlinePlayer.java"));
        String ctrlSrc = readUtf8(new File(srcRoot, "PlaybackController.java"));
        String controlsSrc = readUtf8(new File(srcRoot, "PlaybackControls.java"));
        String homeSrc = readUtf8(new File(srcRoot, "MobileHomePage.java"));
        String libSrc = readUtf8(new File(srcRoot, "MobileLibraryPage.java"));
        String posterSrc = readUtf8(new File(srcRoot, "ImmersivePoster.java"));
        String syncSrc = readUtf8(new File(srcRoot, "CloudSync.java"));
        check(
                detailSrc.contains("CrossSourceHistoryMerger.findBestBookmarkForVideo(")
                        && detailSrc.contains("backfillCanonicalIdentity(")
                        && detailSrc.contains("onCanonicalIdentityResolvedRef[0]")
                        && detailSrc.contains("snapshotCurrentBookmark()")
                        && inlineSrc.contains("lookupSavedBookmarkResult(")
                        && inlineSrc.contains("已同步跨源进度")
                        && ctrlSrc.contains("lookupSavedBookmarkResult(")
                        && controlsSrc.contains("findMatchingEpisodeForLineSwitch(")
                        && homeSrc.contains("CrossSourceHistoryMerger.collapseForDisplay(")
                        && libSrc.contains("CrossSourceHistoryMerger.collapseForDisplay(")
                        && posterSrc.contains("DOUBAN_SUBJECT_ID_CACHE")
                        && syncSrc.contains("\"tmdbKey\""),
                "F4 wiring: Detail, InlinePlayer, PlaybackController, PlaybackControls, Home, Library, ImmersivePoster, and CloudSync are all connected");
    }
}
