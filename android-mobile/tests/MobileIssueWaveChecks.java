package com.pilipala.marcomovie;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pure-JVM regression suite covering the Android Mobile issue wave:
 * - Video aspect ratio bounded geometry & engine dispatch (VideoAspectPolicy)
 * - Subscription source danmaku parsing, preservation, proxy ABI & template expansion
 * - Search speed (isConstrainedHeapMetrics, SearchCoordinator timeout cap, #214 route, #251/#293)
 * - #240 deferred intro skip & IntroSkipEvaluator resume/restart guard
 * - #266/#274 cross-device WebDAV history dedup + TV-scoped key resolution
 * - #270 ConfigLibrary in-place URL + name editing
 * - #250 hero clipping/ink & #291 SystemPlayer async release / memory trim guards
 */
public final class MobileIssueWaveChecks {
    private static int checks;

    private static void check(boolean pass, String label) {
        if (!pass) throw new AssertionError("FAIL: " + label);
        checks++;
        System.out.println("PASS " + label);
    }

    private static String readUtf8(Path root, String rel) throws Exception {
        return new String(Files.readAllBytes(root.resolve(rel)), StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        Path root = Paths.get(args[0]);

        // 1. Video Aspect Ratio Policy (all 5 modes x MPV / Media3 SurfaceView / Media3
        // TextureView)
        for (int mode = 0; mode <= 4; mode++) {
            for (boolean isMpv : new boolean[] {false, true}) {
                for (boolean surfaceView : new boolean[] {false, true}) {
                    VideoAspectPolicy.LayoutPlan r =
                            VideoAspectPolicy.compute(
                                    2400, 1080, 1920, 1080, mode, isMpv, surfaceView);
                    check(
                            r.viewWidth > 0
                                    && r.viewHeight > 0
                                    && r.viewWidth <= 2400
                                    && r.viewHeight <= 1080,
                            "Aspect bounded inside stage (mode="
                                    + mode
                                    + ", mpv="
                                    + isMpv
                                    + ", sv="
                                    + surfaceView
                                    + ")");
                }
            }
        }
        // FIT on 2400x1080 for 16:9 video -> 1920x1080 centered
        VideoAspectPolicy.LayoutPlan fit =
                VideoAspectPolicy.compute(
                        2400, 1080, 1920, 1080, VideoAspectPolicy.MODE_FIT, false, true);
        check(
                fit.viewWidth == 1920 && fit.viewHeight == 1080,
                "FIT letterboxes 16:9 inside 20:9 stage");
        // FILL -> exact stage 2400x1080
        VideoAspectPolicy.LayoutPlan fill =
                VideoAspectPolicy.compute(
                        2400, 1080, 1920, 1080, VideoAspectPolicy.MODE_FILL_STRETCH, false, true);
        check(
                fill.viewWidth == 2400 && fill.viewHeight == 1080,
                "FILL stretches to exact stage bounds");
        // CROP on SurfaceView -> full stage with native crop scaling (never > stage!)
        VideoAspectPolicy.LayoutPlan cropSv =
                VideoAspectPolicy.compute(
                        2400, 1080, 1920, 1080, VideoAspectPolicy.MODE_CROP, false, true);
        check(
                cropSv.viewWidth == 2400
                        && cropSv.viewHeight == 1080
                        && cropSv.useNativeCropScaling
                        && Math.abs(cropSv.textureScaleX - 1f) < 0.001f
                        && Math.abs(cropSv.textureScaleY - 1f) < 0.001f,
                "CROP on SurfaceView stays bounded and enables native scaling crop");
        // CROP on TextureView -> full stage with centered matrix textureScaleY > 1
        VideoAspectPolicy.LayoutPlan cropTv =
                VideoAspectPolicy.compute(
                        2400, 1080, 1920, 1080, VideoAspectPolicy.MODE_CROP, false, false);
        check(
                cropTv.viewWidth == 2400
                        && cropTv.viewHeight == 1080
                        && Math.abs(cropTv.textureScaleX - 1f) < 0.001f
                        && cropTv.textureScaleY > 1.24f,
                "CROP on TextureView stays bounded and computes overscan textureScaleY");
        // 4:3 on 2400x1080 -> 1440x1080
        VideoAspectPolicy.LayoutPlan r43 =
                VideoAspectPolicy.compute(
                        2400, 1080, 1920, 1080, VideoAspectPolicy.MODE_4_3, false, true);
        check(
                r43.viewWidth == 1440 && r43.viewHeight == 1080,
                "MODE_4_3 computes 1440x1080 on 1080p height");
        // MPV always renders inside full stage with native mpv properties
        VideoAspectPolicy.LayoutPlan mpvCrop =
                VideoAspectPolicy.compute(
                        2400, 1080, 1920, 1080, VideoAspectPolicy.MODE_CROP, true, false);
        VideoAspectPolicy.MpvProps mpvCropProps =
                VideoAspectPolicy.mpvPropsForMode(VideoAspectPolicy.MODE_CROP);
        check(
                mpvCrop.viewWidth == 2400
                        && mpvCrop.viewHeight == 1080
                        && "yes".equals(mpvCropProps.keepAspect)
                        && Math.abs(mpvCropProps.panscan - 1.0d) < 0.001d,
                "MPV CROP uses full stage with panscan=1.0");
        VideoAspectPolicy.MpvProps mpvFill =
                VideoAspectPolicy.mpvPropsForMode(VideoAspectPolicy.MODE_FILL_STRETCH);
        VideoAspectPolicy.MpvProps mpv169 =
                VideoAspectPolicy.mpvPropsForMode(VideoAspectPolicy.MODE_16_9);
        VideoAspectPolicy.MpvProps mpv43 =
                VideoAspectPolicy.mpvPropsForMode(VideoAspectPolicy.MODE_4_3);
        check(
                "no".equals(mpvFill.keepAspect)
                        && "16:9".equals(mpv169.videoAspectOverride)
                        && "4:3".equals(mpv43.videoAspectOverride),
                "MPV props accurately map FILL / 16:9 / 4:3");
        int[] rot = VideoAspectPolicy.effectiveDisplaySize(1920, 1080, 1.0f, 90);
        check(
                rot[0] == 1080 && rot[1] == 1920,
                "effectiveDisplaySize swaps width/height on 90deg rotation");
        int[] par = VideoAspectPolicy.effectiveDisplaySize(720, 480, 1.185f, 0);
        check(par[0] > 840 && par[1] == 480, "effectiveDisplaySize applies non-square PAR");

        // 2. Subscription Source Danmaku
        // 5-element dmku/DPlayer JSON array (previously dropped index 4!)
        String dmkuJson =
                "{\"code\":23,\"danmuku\":["
                        + "[12.5,\"right\",\"#ff8800\",\"uid1\",\"第一条弹幕\"],"
                        + "[15.0,\"top\",\"rgb(255,0,128)\",\"uid2\",\"顶部弹幕\"],"
                        + "[20.0,2,16777215,\"\",\"底部弹幕\"]"
                        + "]}";
        List<DanmakuData.Comment> dmkuComments = DanmakuData.parse(dmkuJson);
        check(
                dmkuComments.size() == 3
                        && "第一条弹幕".equals(dmkuComments.get(0).text)
                        && dmkuComments.get(0).time == 12500L
                        && dmkuComments.get(0).color == 0xFF8800
                        && dmkuComments.get(0).mode == 1
                        && "顶部弹幕".equals(dmkuComments.get(1).text)
                        && dmkuComments.get(1).mode == 5
                        && dmkuComments.get(1).color == 0xFF0080
                        && "底部弹幕".equals(dmkuComments.get(2).text)
                        && dmkuComments.get(2).mode == 4,
                "DanmakuData.parse decodes 5-element dmku/DPlayer JSON arrays, string modes, hex & rgb colors");

        // 3-field XML <d p> + 8-field XML
        String xml3 =
                "<i><d p=\"5.5,1,16711680\">三段XML弹幕</d><d p=\"10.0,5,25,65280,0,0,0,1\">八段XML弹幕</d></i>";
        List<DanmakuData.Comment> xmlComments = DanmakuData.parse(xml3);
        check(
                xmlComments.size() == 2
                        && "三段XML弹幕".equals(xmlComments.get(0).text)
                        && xmlComments.get(0).color == 0xFF0000
                        && "八段XML弹幕".equals(xmlComments.get(1).text)
                        && xmlComments.get(1).mode == 5
                        && xmlComments.get(1).color == 0x00FF00,
                "DanmakuData.parse decodes both 3-field and 8-field XML danmaku");

        // JSON object aliases
        String objJson =
                "{\"data\":[{\"timepoint\":8.2,\"type\":\"bottom\",\"color\":\"#00ccff\",\"txt\":\"对象弹幕\"}]}";
        List<DanmakuData.Comment> objComments = DanmakuData.parse(objJson);
        check(
                objComments.size() == 1
                        && "对象弹幕".equals(objComments.get(0).text)
                        && objComments.get(0).mode == 4
                        && objComments.get(0).color == 0x00CCFF,
                "DanmakuData.parse decodes JSON object aliases (timepoint/type/txt)");

        // MediaOptions.episode preserves original danmaku across external parser
        Cms.Site dmSite = new Cms.Site();
        dmSite.key = "dm_site";
        dmSite.api = "https://site.example.test/api";
        Cms.Episode origEp = new Cms.Episode();
        origEp.name = "第1集";
        origEp.url = "https://play.example.test/ep1.m3u8";
        origEp.media =
                new JSONObject()
                        .put("danmaku", "https://dm.example.test/ep1.xml")
                        .put("danmakuList", new JSONArray().put("https://dm.example.test/ep1.xml"));
        JSONObject parserResult =
                new JSONObject().put("url", "https://cdn.example.test/stream.m3u8");
        Cms.Episode mergedEp = MediaOptions.episode(dmSite, origEp, parserResult);
        check(
                "https://dm.example.test/ep1.xml".equals(mergedEp.media.optString("danmaku"))
                        && mergedEp.media.optJSONArray("danmakuList") != null
                        && mergedEp.media.optJSONArray("danmakuList").length() == 1,
                "MediaOptions.episode preserves original danmaku when external parser omits it");

        // Subscription template danmaku URL expansion & Dandanplay server merge
        String expanded =
                PlaybackControls.resolveSubscriptionDanmakuUrl(
                        "https://dm.example.test/api?url={url}&title={title}",
                        "https://cdn.example.test/v.mp4",
                        "庆余年");
        check(
                expanded.contains("url=https%3A%2F%2Fcdn.example.test%2Fv.mp4")
                        && expanded.contains("title="),
                "resolveSubscriptionDanmakuUrl expands {url}/{title} placeholders");
        String bareQuery =
                PlaybackControls.resolveSubscriptionDanmakuUrl(
                        "https://dm.example.test/dmku/?url=",
                        "https://cdn.example.test/v.mp4",
                        "庆余年");
        check(
                bareQuery.startsWith("https://dm.example.test/dmku/?url=https%3A%2F%2F"),
                "resolveSubscriptionDanmakuUrl appends encoded play URL to bare ?url= endpoint");
        String mergedServers =
                PlaybackControls.mergeSubscriptionDanmuServerUrls(
                        "https://user-dm.example.test",
                        Arrays.asList(
                                "https://sub-dm.example.test/api/v2",
                                "https://dm.example.test/api?url={url}",
                                "https://user-dm.example.test/"));
        check(
                mergedServers.equals("https://user-dm.example.test\nhttps://sub-dm.example.test"),
                "mergeSubscriptionDanmuServerUrls deduplicates and strips /api/v2 while ignoring template URLs");

        // com.github.catvod.Proxy host ABI
        com.github.catvod.Proxy.set(19978);
        check(
                com.github.catvod.Proxy.getPort() == 19978
                        && com.github.catvod.Proxy.getUrl().equals("http://127.0.0.1:19978/proxy"),
                "com.github.catvod.Proxy host ABI returns synced loopback proxy URL");

        // 3. Search Speed + #214 + #251 + #293
        check(
                !SourceController.isConstrainedHeapMetrics(false, 512, 12288L)
                        && !SourceController.isConstrainedHeapMetrics(false, 512, 8192L)
                        && SourceController.isConstrainedHeapMetrics(true, 512, 8192L)
                        && SourceController.isConstrainedHeapMetrics(false, 512, 3072L)
                        && SourceController.isConstrainedHeapMetrics(false, 256, 8192L),
                "SourceController.isConstrainedHeapMetrics unthrottles modern 8-16GB flagships while protecting low-RAM devices");
        check(
                SearchCoordinator.effectiveRequestTimeoutMs(8000L, 30) == 8000L
                        && SearchCoordinator.effectiveRequestTimeoutMs(8000L, 5) == 5000L
                        && SearchCoordinator.effectiveRequestTimeoutMs(8000L, 1) == 3000L
                        && SearchCoordinator.computeExhaustionGraceMs(8000L, 90000L) <= 6000L,
                "SearchCoordinator clamps site.timeout <= requestMs and bounds exhaustion grace");

        // #214 Route state machine
        MainActivity.Screen searchScreen = new MainActivity.Screen(() -> {});
        MainActivity.Screen detailScreen = new MainActivity.Screen(() -> {});
        detailScreen.mobileDetail = true;
        MainActivity.Screen playerScreen = new MainActivity.Screen(() -> {});
        ArrayDeque<MainActivity.Screen> back = new ArrayDeque<>();
        back.push(searchScreen);
        check(
                MobileSearchPage.route(
                                        searchScreen,
                                        searchScreen,
                                        new ArrayDeque<>(),
                                        MobileRootShell.TAB_SEARCH)
                                == MobileSearchPage.Route.VISIBLE
                        && MobileSearchPage.route(
                                        searchScreen,
                                        detailScreen,
                                        back,
                                        MobileRootShell.TAB_SEARCH)
                                == MobileSearchPage.Route.UNDER_DETAIL
                        && MobileSearchPage.route(
                                        searchScreen, detailScreen, back, MobileRootShell.TAB_HOME)
                                == MobileSearchPage.Route.EXIT,
                "Issue #214: MobileSearchPage.route keeps search alive behind detail and exits on tab switch");
        back.push(detailScreen);
        check(
                MobileSearchPage.route(searchScreen, playerScreen, back, MobileRootShell.TAB_SEARCH)
                        == MobileSearchPage.Route.UNDER_DETAIL,
                "Issue #214: MobileSearchPage.route keeps search alive through nested playback over detail");

        // 4. Issue #240 Deferred Intro Skip + IntroSkipEvaluator resume/restart guard
        check(
                PlaybackControls.initialSeekTarget(false, 0, 90_000) == 90_000
                        && PlaybackControls.initialSeekTarget(false, 45_000, 90_000) == 45_000
                        && PlaybackControls.initialSeekTarget(false, -1, 90_000) == 0
                        && PlaybackControls.initialSeekTarget(true, 0, 90_000) == 0,
                "Issue #240: PlaybackControls.initialSeekTarget handles live, restart, resume, and intro");
        check(
                PlaybackControls.deferredIntro(90_000, 0, 0, false)
                                == PlaybackControls.DeferredIntro.WAIT
                        && PlaybackControls.deferredIntro(90_000, 2_400_000, 12_000, false)
                                == PlaybackControls.DeferredIntro.SEEK
                        && PlaybackControls.deferredIntro(90_000, 2_400_000, 12_000, true)
                                == PlaybackControls.DeferredIntro.COUNTDOWN
                        && PlaybackControls.deferredIntro(90_000, 2_400_000, 90_000, false)
                                == PlaybackControls.DeferredIntro.DROP
                        && PlaybackControls.deferredIntro(90_000, 60_000, 0, false)
                                == PlaybackControls.DeferredIntro.DROP,
                "Issue #240: PlaybackControls.deferredIntro defers until duration arrives without 5s drop");
        IntroSkipEvaluator ev = new IntroSkipEvaluator();
        ev.resetForEpisode(1L, 90, 60);
        ev.suppressManualIntro();
        IntroSkipEvaluator.Decision dIntro = ev.evaluate(10_000L, 1_800_000L, true, true);
        IntroSkipEvaluator.Decision dOutro = ev.evaluate(1_750_000L, 1_800_000L, true, true);
        check(
                dIntro.action == IntroSkipEvaluator.ACTION_NONE
                        && dOutro.action == IntroSkipEvaluator.ACTION_NEXT_EPISODE,
                "Issue #240: IntroSkipEvaluator.suppressManualIntro skips intro only while preserving outro");

        // 5. Issue #266 & #274: Cross-device WebDAV history dedup & TV-scoped key verification
        String subOrigin = "https://sub.example.test/tv.json";
        String shortId = ConfigLibrary.identity(subOrigin, "").substring(0, 8);
        Cms.Site phoneSite = new Cms.Site();
        phoneSite.key = "wogg";
        phoneSite.name = "玩偶";
        phoneSite.sourceOrigin = subOrigin;
        List<Cms.Site> sites = Collections.singletonList(phoneSite);

        String tvScopedKey = "wogg::" + shortId;
        check(
                CatalogScreen.findSiteForHistory(sites, tvScopedKey) == phoneSite,
                "Issue #266: findSiteForHistory resolves verified TV-scoped key directly");
        check(
                CatalogScreen.findSiteForHistory(sites, "wogg::deadbeef") == null,
                "Issue #266: findSiteForHistory rejects mismatched subscription shortId");

        WatchHistory.Entry mobileOld = new WatchHistory.Entry();
        mobileOld.site = "wogg";
        mobileOld.id = "vod_999";
        mobileOld.title = "三体";
        mobileOld.poster = "https://img.example.test/p.jpg";
        mobileOld.episode = "第2集";
        mobileOld.position = 120_000;
        mobileOld.updated = 1000L;

        WatchHistory.Entry tvNew = new WatchHistory.Entry();
        tvNew.site = tvScopedKey;
        tvNew.id = "vod_999";
        tvNew.title = "三体";
        tvNew.poster = "";
        tvNew.episode = "第5集";
        tvNew.position = 300_000;
        tvNew.updated = 2000L;

        check(
                CatalogScreen.preferNewerTvBookmark(sites, phoneSite, mobileOld, tvNew) == tvNew,
                "Issue #266: preferNewerTvBookmark selects newer TV bookmark over older local row");

        List<WatchHistory.Entry> rawHist = Arrays.asList(tvNew, mobileOld);
        List<WatchHistory.Entry> collapsed =
                WatchHistory.collapseCrossDeviceDuplicates(rawHist, sites);
        check(
                collapsed.size() == 1
                        && "第5集".equals(collapsed.get(0).episode)
                        && "https://img.example.test/p.jpg".equals(collapsed.get(0).poster),
                "Issue #274: collapseCrossDeviceDuplicates merges TV + Mobile rows into 1 newest row and backfills poster");
        List<String> dupKeys = WatchHistory.matchingDuplicateKeys(rawHist, collapsed.get(0), sites);
        check(
                dupKeys.size() == 2
                        && dupKeys.contains(mobileOld.key())
                        && dupKeys.contains(tvNew.key()),
                "Issue #274: matchingDuplicateKeys collects both TV and Mobile keys for clean deletion + tombstones");

        // 6. Issue #270: ConfigLibrary in-place URL + name update
        Path tmpLibDir = Files.createTempDirectory("mm-config-lib-edit-");
        try {
            ConfigLibrary lib = new ConfigLibrary(tmpLibDir.toFile());
            ConfigLibrary.Entry e1 =
                    lib.remember("{\"sites\":[]}", "https://a.example.test/1.json", "源A", "", 100L);
            ConfigLibrary.Entry e2 =
                    lib.remember("{\"sites\":[]}", "https://b.example.test/2.json", "源B", "", 200L);
            ConfigLibrary.Entry updated =
                    lib.updateEntry(
                            e1.id,
                            "https://a-new.example.test/v2.json",
                            "{\"sites\":[{\"key\":\"k1\",\"name\":\"N1\"}]}",
                            "源A新名");
            List<ConfigLibrary.Entry> after = lib.entries();
            check(
                    updated != null
                            && after.size() == 2
                            && "源A新名".equals(after.get(0).name)
                            && "https://a-new.example.test/v2.json".equals(after.get(0).origin)
                            && e2.id.equals(after.get(1).id),
                    "Issue #270: ConfigLibrary.updateEntry edits both name and URL in-place preserving order");
        } finally {
            try {
                Files.walk(tmpLibDir)
                        .sorted(java.util.Comparator.reverseOrder())
                        .forEach(
                                p -> {
                                    try {
                                        Files.deleteIfExists(p);
                                    } catch (Exception ignored) {
                                    }
                                });
            } catch (Exception ignored) {
            }
        }

        // 7. Source wiring guards (#250, #251, #291, #293, LocalProxy danmu fetch guard)
        String searchSrc =
                readUtf8(
                        root,
                        "android-mobile/src/main/java/com/pilipala/marcomovie/MobileSearchPage.java");
        check(
                searchSrc.contains("TruncateAt.MARQUEE")
                        && searchSrc.contains("c.danmakuUrl = src.danmakuUrl;")
                        && searchSrc.contains("deliverReady, 7000L"),
                "Issues #251 & #293: MobileSearchPage wires marquee titles, danmakuUrl clone, and 7s multi-depot deadline");

        String homeSrc =
                readUtf8(
                        root,
                        "android-mobile/src/main/java/com/pilipala/marcomovie/MobileHomePage.java");
        String mainSrc =
                readUtf8(
                        root,
                        "android-mobile/src/main/java/com/pilipala/marcomovie/MainActivity.java");
        check(
                homeSrc.contains("heroHolder.setClipChildren(true);")
                        && homeSrc.contains("billboard.setClipChildren(true);")
                        && (homeSrc.contains("WatchHistory.collapseCrossDeviceDuplicates(")
                                || (homeSrc.contains("a.collapsedWatchHistory(")
                                        && mainSrc.contains(
                                                "WatchHistory.collapseCrossDeviceDuplicates("))),
                "Issues #250 & #274: MobileHomePage clips hero slides cleanly and collapses duplicate continue-watching rows");

        String sysPlayerSrc =
                readUtf8(
                        root,
                        "android-mobile/src/main/java/com/pilipala/marcomovie/SystemPlayer.java");
        check(
                sysPlayerSrc.contains("sys-player-release")
                        && mainSrc.contains("SourceController.trimIdleSearchEngines(this);"),
                "Issue #291: SystemPlayer offloads MediaPlayer.release() off main thread and MainActivity trims idle engines on memory pressure");

        String proxySrc =
                readUtf8(
                        root,
                        "android-mobile/src/main/java/com/pilipala/marcomovie/LocalProxy.java");
        check(
                proxySrc.contains("com.github.catvod.Proxy.set(ProxyAddress.port);")
                        && proxySrc.contains("!isProxyRoute"),
                "Danmaku proxy guard: LocalProxy syncs catvod.Proxy port and never hijacks /proxy?do=danmu fetches");

        System.out.println("PASS MobileIssueWaveChecks: " + checks + " checks");
    }
}
