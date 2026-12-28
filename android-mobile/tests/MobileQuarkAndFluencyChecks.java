package com.pilipala.marcomovie;

import android.app.Activity;
import android.view.View;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.json.JSONObject;

/**
 * End-to-end JVM regression checks for:
 * 1) Eliminating unsolicited "去配置夸克" background plugin prompts on non-netdisk resources
 * 2) Dead TV class/resource slimming while preserving CatVod/FongMi third-party plugin ABI
 * 3) WeakHashMap strong-cycle leak elimination, MainActivity lock decoupling, and cache invariants
 */
public final class MobileQuarkAndFluencyChecks {
    private static int passed = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("CHECK FAILED: " + msg);
        }
        passed++;
    }

    private static Cms.Site makeSite(String key, String name, String api, boolean searchable) {
        Cms.Site s = new Cms.Site();
        s.key = key;
        s.name = name;
        s.api = api;
        s.type = api != null && api.startsWith("csp_") ? 3 : 1;
        s.searchable = searchable;
        return s;
    }

    private static Cms.Line makeLine(String name, String epName, String epUrl) {
        Cms.Line line = new Cms.Line();
        line.name = name;
        Cms.Episode ep = new Cms.Episode();
        ep.name = epName;
        ep.url = epUrl;
        line.episodes.add(ep);
        return line;
    }

    public static void main(String[] args) throws Exception {
        Path mobileSrc = Paths.get(args[0]);
        Path mobileRoot =
                mobileSrc.getParent().getParent().getParent().getParent().getParent().getParent();

        testPluginUiLeaseQuarantine();
        testUtilityAndNetdiskSiteClassification();
        testDirectVodLineNeverMisclassifiedAsQuark();
        testDeadCodeRemovedAndPluginAbiPreserved(mobileSrc, mobileRoot);
        testNoStrongViewOrActivityRefsInWeakCaches();
        testSourceControllerNoMainActivityMonitorLock(mobileSrc);
        testDetailAndToastGuardSourceInvariants(mobileSrc);
        testFavoritesAndNetdiskCacheInvariants();
        testPrecompiledRegexParity();
        testRound2HardeningInvariants(mobileSrc);

        System.out.println("MOBILE QUARK & FLUENCY CHECKS PASSED: passed=" + passed);
    }

    private static void testPluginUiLeaseQuarantine() {
        // Unsolicited background spider calls must NEVER be allowed to show interactive UI
        check(
                !PluginDialogStyler.isInteractivePluginUiAllowedNow(5000L, 0L, false, false, 0),
                "background detail/search without lease must block plugin UI");
        check(
                !PluginDialogStyler.isInteractivePluginUiAllowedNow(5000L, 4999L, false, false, 0),
                "expired plugin UI lease must block plugin UI");
        check(
                !PluginDialogStyler.isInteractivePluginUiAllowedNow(5000L, 0L, false, true, 1),
                "active background race must block plugin UI even on config site");
        check(
                PluginDialogStyler.isInteractivePluginUiAllowedNow(5000L, 6000L, false, false, 2),
                "explicit user interactive lease must allow plugin UI");
        check(
                PluginDialogStyler.isInteractivePluginUiAllowedNow(5000L, 0L, true, false, 0),
                "explicit drive login forward must allow plugin UI");
    }

    private static void testUtilityAndNetdiskSiteClassification() {
        Cms.Site wexCfg = makeSite("wexconfig", "玩偶配置中心", "csp_wexconfig", true);
        Cms.Site panCfg = makeSite("panconfig", "网盘配置", "csp_panconfig", true);
        Cms.Site myDrive = makeSite("mydrive", "我的云盘", "csp_MyDrive", true);
        Cms.Site vodDirect =
                makeSite("liangzi", "量子资源", "https://cj.lziapi.com/api.php/provide/vod/", true);
        Cms.Site wogg = makeSite("wogg", "玩偶哥哥", "csp_WoGGGuard", true);
        Cms.Site fastDirect = makeSite("miaobo", "极速秒播直连", "csp_AppYsV2", true);

        check(MobileSearchPage.isNonMediaUtilitySite(wexCfg), "csp_wexconfig is utility site");
        check(MobileSearchPage.isNonMediaUtilitySite(panCfg), "csp_panconfig is utility site");
        check(MobileSearchPage.isNonMediaUtilitySite(myDrive), "我的云盘 is utility site");
        check(!MobileSearchPage.isNonMediaUtilitySite(vodDirect), "normal VOD is not utility site");

        check(MobileDetailRoutePicker.isLikelyNetdiskSource(wogg), "WoGGGuard is netdisk source");
        check(
                !MobileDetailRoutePicker.isLikelyNetdiskSource(vodDirect),
                "VOD CMS is not netdisk source");
        check(
                !MobileDetailRoutePicker.isLikelyNetdiskSource(fastDirect),
                "秒播直连 is not netdisk source");

        List<Cms.Site> allSites = Arrays.asList(wexCfg, panCfg, myDrive, vodDirect, wogg);
        List<Cms.Site> candidates =
                MobileDetailRoutePicker.collectSearchableCandidates(
                        allSites, "", Collections.<String>emptySet(), "");
        for (Cms.Site c : candidates) {
            check(
                    !"wexconfig".equals(c.key)
                            && !"panconfig".equals(c.key)
                            && !"mydrive".equals(c.key),
                    "RoutePicker candidates must exclude utility/config site: " + c.key);
        }
        // When skipUtilitySites=true and ONLY utility/config sites exist, orderSitesForFastSearch
        // must return empty instead of falling back to searching config centers
        List<Cms.Site> onlyUtility =
                MobileSearchPage.orderSitesForFastSearch(
                        Arrays.asList(wexCfg, panCfg, myDrive),
                        "",
                        Collections.<String>emptySet(),
                        true);
        check(
                onlyUtility.isEmpty(),
                "orderSitesForFastSearch(skipUtilitySites=true) never falls back to utility sites");
    }

    private static void testDirectVodLineNeverMisclassifiedAsQuark() {
        // Non-netdisk VOD site whose name happens to contain a misleading token
        Cms.Site vodWithQuarkWord =
                makeSite("vod_qk", "夸克影视采集", "https://cms.example/api.php/provide/vod/", true);
        Cms.Line m3u8Line = makeLine("量子m3u8", "第01集", "https://cdn.example/play/ep1.m3u8");

        check(
                PlaybackController.isExplicitDirectLineLabel(m3u8Line),
                "m3u8 line recognized as explicit direct line label");
        check(
                ""
                        .equals(
                                PlaybackController.detectNetdiskDriveFromLine(
                                        vodWithQuarkWord,
                                        m3u8Line,
                                        "https://cdn.example/play/ep1.m3u8")),
                "direct m3u8 URL on VOD site must never be classified as quark");

        Cms.Line genericLine = makeLine("HD线路1", "第01集", "vod-ep-10086");
        check(
                ""
                        .equals(
                                PlaybackController.detectNetdiskDriveFromLine(
                                        vodWithQuarkWord, genericLine, "vod-ep-10086")),
                "opaque VOD episode id on non-netdisk site must not inherit site-name quark label");

        // Genuine Quark share URL and Quark line MUST still be detected
        Cms.Line quarkLine = makeLine("夸克4K原画", "第01集", "https://pan.quark.cn/s/123456abcdef");
        // Extended netdisk lines (115 / 189 / 139 / 123 / thunder / pikpak) resolve their exact
        // drive key
        Cms.Line line115 = makeLine("115原画4K", "第01集", "https://115.com/s/sw12345");
        Cms.Line line189 = makeLine("天翼云盘", "第01集", "share-189-ep1");
        check(
                "115".equals(NetdiskStore.detectExtendedLineDriveKey(line115))
                        && "115"
                                .equals(
                                        PlaybackController.detectNetdiskDriveFromLine(
                                                vodWithQuarkWord,
                                                line115,
                                                "https://115.com/s/sw12345"))
                        && "115网盘".equals(NetdiskStore.displayName("115")),
                "115 extended netdisk line resolves drive key '115' and display name");
        check(
                "189".equals(NetdiskStore.detectExtendedLineDriveKey(line189))
                        && "天翼云盘".equals(NetdiskStore.displayName("189")),
                "189 extended netdisk line resolves drive key '189' and display name");
    }

    private static void testDeadCodeRemovedAndPluginAbiPreserved(Path mobileSrc, Path mobileRoot)
            throws Exception {
        String[] removedClasses = {
            "RemoteInputServer.java",
            "CastScreen.java",
            "TvV17WelcomeHomeScreen.java",
            "TvV17MineScreen.java",
            "TvMineActionMetrics.java",
            "TvV17LiveScreen.java",
            "LivePreferences.java",
            "TvMenuAction.java",
            "WallpaperUploadDialog.java"
        };
        for (String dead : removedClasses) {
            check(!Files.exists(mobileSrc.resolve(dead)), "dead TV class removed: " + dead);
        }
        Path resDir = mobileRoot.resolve("src/main/res");
        check(
                !Files.exists(resDir.resolve("values/mm_tv_colors.xml")),
                "unused mm_tv_colors.xml removed");
        check(
                !Files.exists(resDir.resolve("mipmap-xxxhdpi/mm_tv_banner.png")),
                "unused mm_tv_banner.png removed");
        check(
                !Files.exists(resDir.resolve("mipmap-anydpi-v26/mm_tv_launcher.xml")),
                "unused mm_tv_launcher.xml removed");

        // Mandatory third-party spider.jar runtime ABIs must remain loadable
        Class<?> spiderDebug = Class.forName("com.github.catvod.crawler.SpiderDebug");
        Class<?> refreshEvent = Class.forName("com.fongmi.android.tv.event.RefreshEvent");
        check(spiderDebug != null && refreshEvent != null, "CatVod/FongMi plugin ABIs preserved");
    }

    private static void assertNoStrongViewOrActivityFields(
            Class<?> clazz, boolean forbidRunnableCallbacks) {
        for (Field f : clazz.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            Class<?> t = f.getType();
            check(
                    !View.class.isAssignableFrom(t),
                    clazz.getSimpleName() + "." + f.getName() + " must not strongly retain View");
            check(
                    !Activity.class.isAssignableFrom(t),
                    clazz.getSimpleName()
                            + "."
                            + f.getName()
                            + " must not strongly retain Activity");
            if (forbidRunnableCallbacks) {
                check(
                        !Runnable.class.isAssignableFrom(t),
                        clazz.getSimpleName()
                                + "."
                                + f.getName()
                                + " must not retain Runnable closure that can capture Activity/View");
            }
        }
    }

    private static void testNoStrongViewOrActivityRefsInWeakCaches() throws Exception {
        assertNoStrongViewOrActivityFields(
                Class.forName("com.pilipala.marcomovie.MobileMotion$PressController"), false);
        assertNoStrongViewOrActivityFields(
                Class.forName("com.pilipala.marcomovie.MobileDetailScreen$EpisodeCardHolder"),
                true);
        assertNoStrongViewOrActivityFields(
                Class.forName("com.pilipala.marcomovie.MobileDetailScreen$EpisodeSelectionState"),
                true);
        assertNoStrongViewOrActivityFields(
                Class.forName("com.pilipala.marcomovie.ImageLoader$TitlePosterWaiter"), true);
    }

    private static void testSourceControllerNoMainActivityMonitorLock(Path mobileSrc)
            throws Exception {
        String sc =
                new String(
                        Files.readAllBytes(mobileSrc.resolve("SourceController.java")),
                        StandardCharsets.UTF_8);
        check(
                !sc.contains("synchronized (a)"),
                "SourceController must not lock on MainActivity monitor synchronized (a)");
        String sp =
                new String(
                        Files.readAllBytes(mobileSrc.resolve("SourcePicker.java")),
                        StandardCharsets.UTF_8);
        check(
                !sp.contains("synchronized (a)"),
                "SourcePicker must use SourceController.evictSiteEngine instead of synchronized (a)");
    }

    private static void testDetailAndToastGuardSourceInvariants(Path mobileSrc) throws Exception {
        String detail =
                new String(
                        Files.readAllBytes(mobileSrc.resolve("MobileDetailScreen.java")),
                        StandardCharsets.UTF_8);
        check(
                detail.contains("bgSession.hydrateCachedOnly(bgSession.activeDepotId())"),
                "MobileDetailScreen uses O(1) hydrateCachedOnly instead of eager background spider crawl");
        check(
                detail.contains("updateSeasonControlsInPlace("),
                "MobileDetailScreen updates multi-season controls in place without rebuilding 50 episode cards");

        String csp =
                new String(
                        Files.readAllBytes(mobileSrc.resolve("CspEngine.java")),
                        StandardCharsets.UTF_8);
        check(
                csp.contains("installBackgroundPluginToastGuard()"),
                "CspEngine installs background plugin Toast quarantine guard");
        check(
                csp.contains("boolean looksQuarkContext ="),
                "CspEngine recoverQuarkShare guards local proxy errors by looksQuarkContext");
    }

    private static void testFavoritesAndNetdiskCacheInvariants() {
        Cms.Video v1 = new Cms.Video();
        v1.id = "101";
        v1.title = "凡人修仙传";
        v1.poster = "https://img.example/101.jpg";

        String favJson = Favorites.toggle("[]", "liangzi", v1);
        check(Favorites.contains(favJson, "liangzi", "101"), "Favorites.contains hits O(1) cache");
        check(!Favorites.contains(favJson, "liangzi", "999"), "Favorites.contains miss accurate");

        // Mutating returned list/entries must never corrupt cached Favorites snapshot
        List<Favorites.Entry> read1 = Favorites.read(favJson);
        read1.get(0).id = "mutated";
        read1.clear();
        check(
                Favorites.contains(favJson, "liangzi", "101")
                        && "101".equals(Favorites.read(favJson).get(0).id),
                "Favorites cache is mutation-isolated");

        String afterRemove = Favorites.remove(favJson, "liangzi", "101");
        check(!Favorites.contains(afterRemove, "liangzi", "101"), "Favorites.remove updates state");

        // NetdiskStore login state cache self-invalidates on both setCredential and direct mutation
        NetdiskStore.MemoryStore store = new NetdiskStore.MemoryStore();
        check(!NetdiskStore.isLoggedIn(store, "quark"), "empty store is not logged in");
        NetdiskStore.setCredential(
                store,
                "quark",
                "__puus=valid_session_token_value_1234567890; __pus=abc123456789",
                "");
        check(NetdiskStore.isLoggedIn(store, "quark"), "saved credential detected as logged in");
        check(NetdiskStore.isLoggedIn(store, "quark"), "cached login state remains logged in");
        store.remove("netdisk_cred_enc_quark");
        store.remove("netdisk_cred_quark");
        check(
                !NetdiskStore.isLoggedIn(store, "quark"),
                "direct store removal immediately self-invalidates login cache");

        // Transient KeyStore failure must NOT permanently poison ENC_LOGIN_CACHE with false,
        // and key rotation / backend swap must invalidate cached true via SecureStorage.keyEpoch()
        try {
            final javax.crypto.SecretKey testKey =
                    new javax.crypto.spec.SecretKeySpec(new byte[32], "AES");
            final boolean[] failDecrypt = {false};
            SecureStorage.CryptoBackend mockBackend =
                    new SecureStorage.CryptoBackend() {
                        @Override
                        public javax.crypto.SecretKey getOrCreateKey() {
                            return testKey;
                        }

                        @Override
                        public void deleteKey() {}

                        @Override
                        public SecureStorage.CipherAdapter createCipher() throws Exception {
                            final javax.crypto.Cipher c =
                                    javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
                            return new SecureStorage.CipherAdapter() {
                                @Override
                                public void init(int opmode, java.security.Key key)
                                        throws Exception {
                                    c.init(opmode, key);
                                }

                                @Override
                                public void init(
                                        int opmode,
                                        java.security.Key key,
                                        java.security.spec.AlgorithmParameterSpec params)
                                        throws Exception {
                                    if (failDecrypt[0]
                                            && opmode == javax.crypto.Cipher.DECRYPT_MODE) {
                                        throw new java.security.GeneralSecurityException(
                                                "transient keystore binder busy");
                                    }
                                    c.init(opmode, key, params);
                                }

                                @Override
                                public byte[] getIV() {
                                    return c.getIV();
                                }

                                @Override
                                public byte[] doFinal(byte[] input) throws Exception {
                                    return c.doFinal(input);
                                }
                            };
                        }
                    };
            SecureStorage.setBackendForTest(mockBackend);
            NetdiskStore.MemoryStore encStore = new NetdiskStore.MemoryStore();
            NetdiskStore.setCredential(
                    encStore,
                    "quark",
                    "__puus=encrypted_valid_session_token_value_1234567890; __pus=xyz987654",
                    "");
            // Simulate transient KeyStore failure on first uncached check after clear
            NetdiskStore.MemoryStore freshView = new NetdiskStore.MemoryStore();
            freshView.putString(
                    "netdisk_cred_enc_quark", encStore.getString("netdisk_cred_enc_quark", ""));
            SecureStorage.setBackendForTest(mockBackend); // bumps keyEpoch so cache misses
            failDecrypt[0] = true;
            check(
                    !NetdiskStore.isLoggedIn(freshView, "quark"),
                    "transient KeyStore error returns false without crashing");
            failDecrypt[0] = false;
            check(
                    NetdiskStore.isLoggedIn(freshView, "quark"),
                    "transient KeyStore error did NOT poison ENC_LOGIN_CACHE once KeyStore recovers");

            // Rotating to a different key invalidates cached true via keyEpoch()
            final javax.crypto.SecretKey rotatedKey =
                    new javax.crypto.spec.SecretKeySpec(
                            new byte[] {
                                1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16,
                                1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16
                            },
                            "AES");
            SecureStorage.setBackendForTest(
                    new SecureStorage.CryptoBackend() {
                        @Override
                        public javax.crypto.SecretKey getOrCreateKey() {
                            return rotatedKey;
                        }

                        @Override
                        public void deleteKey() {}

                        @Override
                        public SecureStorage.CipherAdapter createCipher() throws Exception {
                            final javax.crypto.Cipher c =
                                    javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
                            return new SecureStorage.CipherAdapter() {
                                @Override
                                public void init(int opmode, java.security.Key key)
                                        throws Exception {
                                    c.init(opmode, key);
                                }

                                @Override
                                public void init(
                                        int opmode,
                                        java.security.Key key,
                                        java.security.spec.AlgorithmParameterSpec params)
                                        throws Exception {
                                    c.init(opmode, key, params);
                                }

                                @Override
                                public byte[] getIV() {
                                    return c.getIV();
                                }

                                @Override
                                public byte[] doFinal(byte[] input) throws Exception {
                                    return c.doFinal(input);
                                }
                            };
                        }
                    });
            check(
                    !NetdiskStore.isLoggedIn(freshView, "quark"),
                    "KeyStore key rotation invalidates stale cached true via SecureStorage.keyEpoch");
        } finally {
            SecureStorage.setBackendForTest(null);
        }
    }

    private static void testPrecompiledRegexParity() throws Exception {
        MobileDetailScreen.SeasonMeta sm = MobileDetailScreen.parseSeasonMeta("庆余年 第二季 [4K国语完结]");
        check(
                sm.explicit && sm.seasonNumber == 2 && "庆余年".equals(sm.baseTitle),
                "parseSeasonMeta parses Chinese season + strips quality tail");
        check(
                "庆余年".equals(SeasonParser.stripSeriesEditionSuffix("庆余年 第二季（精编版）")),
                "stripSeriesEditionSuffix strips edition + season");

        EpisodeNameCleaner.CleanedEpisode ep =
                EpisodeNameCleaner.clean(
                        "[3.5GB] 庆%余%年.S02E08.2160p.WEB-DL.H265.HDR.mkv", "庆余年", 1);
        check(
                ep.seasonNumber == 2 && ep.episodeNumber == 8 && "S02E08".equals(ep.shortLabel),
                "EpisodeNameCleaner precompiled patterns preserve S02E08 extraction");

        String syn =
                MobileDetailScreen.sanitizeSynopsisText(
                        "<p>第一段&nbsp;内容<br/>第二行</p><div><b>第三段</b></div>\n\n\n\n尾部");
        check(
                "第一段 内容\n第二行\n第三段\n\n尾部".equals(syn),
                "sanitizeSynopsisText precompiled HTML cleanup matches exact output: " + syn);

        JSONObject binding =
                new JSONObject()
                        .put("kind", "tv")
                        .put("title", "庆余年 第二季")
                        .put("offset", 0)
                        .put("episodes", new JSONObject().put("8", "朝堂激辩"));
        check(
                "朝堂激辩".equals(MobileSeriesScrape.episodeTitle(binding, "庆余年 第二季", "第08集")),
                "MobileSeriesScrape precompiled lookup resolves episode title");
        check(
                "".equals(MobileSeriesScrape.episodeTitle(binding, "庆余年 第二季", "第08集预告花絮")),
                "MobileSeriesScrape precompiled special filter skips trailers");
    }

    private static void testRound2HardeningInvariants(Path mobileSrc) throws Exception {
        // 1. Strict URL host parsing for all 13 extended share hosts (no query/path spoofing)
        check(
                !NetdiskStore.isExtendedNetdiskShareHost(
                        "https://cdn.direct-stream.example/play.m3u8?ref=115.com&mirror=mypikpak.com"),
                "extended share host check must reject query-string domain spoofing");
        check(
                !NetdiskStore.isExtendedNetdiskShareHost(
                        "https://cdn.direct-stream.example/123pan.com/index.m3u8"),
                "extended share host check must reject path-segment domain spoofing");
        check(
                "115"
                                .equals(
                                        NetdiskStore.detectExtendedDriveKeyFromUrl(
                                                "https://115cdn.com/s/sw123"))
                        && "115"
                                .equals(
                                        NetdiskStore.detectExtendedDriveKeyFromUrl(
                                                "https://anxia.com/s/ab123"))
                        && "189"
                                .equals(
                                        NetdiskStore.detectExtendedDriveKeyFromUrl(
                                                "https://cloud.189.cn/t/xyz"))
                        && "139"
                                .equals(
                                        NetdiskStore.detectExtendedDriveKeyFromUrl(
                                                "https://caiyun.139.com/m/i?123"))
                        && "123"
                                .equals(
                                        NetdiskStore.detectExtendedDriveKeyFromUrl(
                                                "https://www.123684.com/s/abcd"))
                        && "thunder"
                                .equals(
                                        NetdiskStore.detectExtendedDriveKeyFromUrl(
                                                "https://pan.xunlei.com/s/VOxyz"))
                        && "guangya"
                                .equals(
                                        NetdiskStore.detectExtendedDriveKeyFromUrl(
                                                "https://www.guangyapan.com/s/g123"))
                        && "pikpak"
                                .equals(
                                        NetdiskStore.detectExtendedDriveKeyFromUrl(
                                                "https://mypikpak.com/s/P123")),
                "detectExtendedDriveKeyFromUrl resolves all extended netdisk host families strictly");

        // 2. Mixed-line video [夸克4K (unconfigured), 量子m3u8] filters out unconfigured Quark
        // for automatic failover / cross-source match
        Cms.Site mixedSite = makeSite("mixed", "混合影视", "csp_Mixed", true);
        Cms.Video mixedVideo = new Cms.Video();
        mixedVideo.id = "mv-1";
        mixedVideo.title = "庆余年 第二季";
        mixedVideo.lines.add(makeLine("夸克4K", "第01集", "https://pan.quark.cn/s/abcdef123456"));
        mixedVideo.lines.add(
                makeLine("量子m3u8", "第01集", "https://cdn.stream.example/2026/ep01/index.m3u8"));
        Cms.Video filteredPlayable =
                MobileDetailRoutePicker.filterPlayableLinesView(null, mixedSite, mixedVideo);
        check(
                filteredPlayable != null
                        && filteredPlayable.lines.size() == 1
                        && "量子m3u8".equals(filteredPlayable.lines.get(0).name),
                "filterPlayableLinesView excludes unconfigured Quark line and preserves direct m3u8 line");
        WatchHistory.Entry bm = new WatchHistory.Entry();
        bm.site = "old_site";
        bm.id = "old_1";
        bm.title = "庆余年 第二季";
        bm.episode = "第01集";
        bm.index = 0;
        bm.position = 180_000;
        HistoryResumeMatcher.EpisodeMatch fm =
                HistoryResumeMatcher.matchEpisodeForFailover(filteredPlayable, bm);
        check(
                fm != null && fm.line != null && "量子m3u8".equals(fm.line.name),
                "failover episode matcher on filteredPlayable selects direct m3u8 line, never unconfigured Quark");

        // 3. wasLineExplicitlyChosenByUser honors historyFallbackInFlight on player screen
        MobileDetailScreen.resetDetailSelectionState();
        check(
                !MobileDetailScreen.wasLineExplicitlyChosenByUser(
                        true, true, false, mixedVideo.lines.get(0)),
                "automatic history failover in flight on player screen must NOT be treated as explicit user line choice");
        check(
                MobileDetailScreen.wasLineExplicitlyChosenByUser(
                        true, false, false, mixedVideo.lines.get(0)),
                "direct user playback on player screen is treated as explicit user line choice");
        check(
                !MobileDetailScreen.wasLineExplicitlyChosenByUser(
                        false, false, true, mixedVideo.lines.get(0)),
                "default line on mobile detail without explicit switch must NOT be treated as explicit user line choice");

        // 4. Source invariants across Round-2 files
        String detailSrc =
                new String(
                        Files.readAllBytes(mobileSrc.resolve("MobileDetailScreen.java")),
                        StandardCharsets.UTF_8);
        check(
                detailSrc.contains("final int explicitSwitchIdx = resolvedSwitchIdx;")
                        && detailSrc.contains("userExplicitlySwitchedLine = true;")
                        && detailSrc.contains(
                                "PluginDialogStyler.clearInteractivePluginUiLeaseIfNoVisibleDialog(a);"),
                "MobileDetailScreen preserves explicit line switch index across present() and clears stale plugin lease");

        String catalogSrc =
                new String(
                        Files.readAllBytes(mobileSrc.resolve("CatalogScreen.java")),
                        StandardCharsets.UTF_8);
        check(
                catalogSrc.contains("MobileDetailRoutePicker.filterPlayableLinesView")
                        && catalogSrc.contains("a.historyFallbackInFlight = false;"),
                "CatalogScreen filters playable lines during automatic failover and resets historyFallbackInFlight");

        String homeSrc =
                new String(
                        Files.readAllBytes(mobileSrc.resolve("HomeScreen.java")),
                        StandardCharsets.UTF_8);
        check(
                homeSrc.contains("currentSnapshotScope(MainActivity a)")
                        && homeSrc.contains("!expectedScope.equals(activeScope)"),
                "HomeScreen disk snapshot writer guards against cross-subscription/generation races");

        String stylerSrc =
                new String(
                        Files.readAllBytes(mobileSrc.resolve("PluginDialogStyler.java")),
                        StandardCharsets.UTF_8);
        check(
                stylerSrc.contains("private static volatile String pendingForwardDriveKey;")
                        && stylerSrc.contains("onViewDetachedFromWindow")
                        && stylerSrc.contains("removeOnWindowFocusChangeListener"),
                "PluginDialogStyler uses volatile forward state, removes focus listener, and renews detach grace window");

        // 5. Round-3 hardening: push:// share URL host extraction, guangya vs pikpak drive key,
        //    cross-source mixed-line play action, and DepotState idempotent race cleanup
        check(
                "quark"
                                .equals(
                                        NetdiskStore.detectDriveKeyFromEpisodeUrl(
                                                "push://https://pan.quark.cn/s/abcdef123"))
                        && "115"
                                .equals(
                                        NetdiskStore.detectExtendedDriveKeyFromUrl(
                                                "push://https://115.com/s/sw12345")),
                "push:// prefixed netdisk share URLs are recognized by strict host detectors");

        check(
                "guangya".equals(PluginDialogStyler.detectDriveKeyFromLabel("光鸭盘扫码登录"))
                        && "guangya"
                                .equals(PluginDialogStyler.detectDriveKeyFromLabel("GuangYa 配置"))
                        && "pikpak".equals(PluginDialogStyler.detectDriveKeyFromLabel("PikPak 账号"))
                        && PluginDialogStyler.isDirectDriveLoginTarget("guangya", "光鸭盘登录"),
                "PluginDialogStyler separates guangya and pikpak drive login targets");

        Cms.Video mixedMultiEp = new Cms.Video();
        mixedMultiEp.id = "mv-multi";
        mixedMultiEp.title = "庆余年 第二季";
        Cms.Line unauthQuarkLine = new Cms.Line();
        unauthQuarkLine.name = "夸克4K";
        for (int i = 1; i <= 3; i++) {
            Cms.Episode e = new Cms.Episode();
            e.name = "第0" + i + "集";
            e.url = "push://https://pan.quark.cn/s/qk_ep" + i;
            unauthQuarkLine.episodes.add(e);
        }
        Cms.Line directM3u8Line = new Cms.Line();
        directM3u8Line.name = "量子m3u8";
        for (int i = 1; i <= 3; i++) {
            Cms.Episode e = new Cms.Episode();
            e.name = "第0" + i + "集";
            e.url = "https://cdn.stream.example/2026/ep0" + i + "/index.m3u8";
            directM3u8Line.episodes.add(e);
        }
        mixedMultiEp.lines.add(unauthQuarkLine);
        mixedMultiEp.lines.add(directM3u8Line);

        for (String prevDrive : new String[] {"quark", "ali", ""}) {
            WatchHistory.Entry crossBm = new WatchHistory.Entry();
            crossBm.site = "other_site";
            crossBm.id = "other_id";
            crossBm.title = "庆余年 第二季";
            crossBm.episode = "第02集";
            crossBm.index = 1;
            crossBm.driveKey = prevDrive;
            crossBm.position = 145_000;
            crossBm.duration = 2_700_000;
            MobileDetailScreen.PrimaryPlayAction crossAct =
                    MobileDetailScreen.resolveCrossSourcePlayAction(
                            null,
                            mixedSite,
                            mixedMultiEp,
                            1,
                            crossBm,
                            false,
                            null,
                            -1,
                            false,
                            false,
                            0);
            check(
                    !crossAct.requiresReselection
                            && crossAct.line == directM3u8Line
                            && crossAct.episodeIndex == 1
                            && crossAct.resumePositionMs == 145_000,
                    "resolveCrossSourcePlayAction picks direct m3u8 EP2 @ 145s over unconfigured push:// Quark for driveKey="
                            + prevDrive);
        }

        final int[] cleanupRuns = {0};
        MobileDetailRoutePicker.DepotState ds =
                new MobileDetailRoutePicker.DepotState(
                        new MobileDetailRoutePicker.DepotOption("cur", "当前仓库", "", true, null));
        ds.activeRaceCleanup = () -> cleanupRuns[0]++;
        ds.cancelActiveWave();
        ds.cancelActiveWave();
        check(
                cleanupRuns[0] == 1,
                "DepotState.cancelActiveWave runs activeRaceCleanup at most once");

        String pbSrc =
                new String(
                        Files.readAllBytes(mobileSrc.resolve("PlaybackController.java")),
                        StandardCharsets.UTF_8);
        check(
                pbSrc.contains("final boolean explicitUserLineChoice =")
                        && pbSrc.contains("!a.historyFallbackInFlight"),
                "PlaybackController snapshots explicitUserLineChoice on UI thread before async PLAYER_RESOLVE");

        // 6. Pagination helper on >50-episode line switch lands on matched episode page
        Cms.Line longLine = new Cms.Line();
        longLine.name = "量子m3u8";
        for (int i = 1; i <= 80; i++) {
            Cms.Episode e = new Cms.Episode();
            e.name = "第" + i + "集";
            e.url = "https://cdn.stream.example/ep" + i + ".m3u8";
            longLine.episodes.add(e);
        }
        Cms.Video longVid = new Cms.Video();
        longVid.id = "lv-1";
        longVid.title = "长篇剧集";
        longVid.lines.add(longLine);
        WatchHistory.Entry ep65Bm = new WatchHistory.Entry();
        ep65Bm.site = "other_site";
        ep65Bm.id = "other_lv";
        ep65Bm.title = "长篇剧集";
        ep65Bm.episode = "第65集";
        ep65Bm.index = 64;
        ep65Bm.position = 120_000;
        check(
                MobileDetailScreen.resolveInitialPageForLineSwitch(
                                null, mixedSite, longVid, longLine, ep65Bm, false)
                        == 1,
                "resolveInitialPageForLineSwitch lands on page 1 (51-80) for Episode 65 ascending");
        check(
                MobileDetailScreen.resolveInitialPageForLineSwitch(
                                null, mixedSite, longVid, longLine, ep65Bm, true)
                        == 0,
                "resolveInitialPageForLineSwitch lands on page 0 (80-31) for Episode 65 descending");
    }
}
