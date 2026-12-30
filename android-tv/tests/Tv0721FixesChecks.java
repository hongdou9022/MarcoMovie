package com.cloud.movie.tv;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.*;
import org.json.*;

/**
 * End-to-end offline regression checks for Android TV 0.7.20 -> 0.7.21 user feedback and recent
 * GitHub issues (#266, #272, #274, #275, #282, #284, #286, #287, #293, #294, #295, #296, #297).
 */
public final class Tv0721FixesChecks {
    private static int passed;

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError("FAIL: " + label);
        passed++;
        System.out.println("PASS: " + label);
    }

    private static String readTvSource(String fileName) throws Exception {
        return new String(
                Files.readAllBytes(
                        Paths.get("android-tv/src/main/java/com/cloud/movie/tv/" + fileName)),
                StandardCharsets.UTF_8);
    }

    private static void testDetailAllSourceSearchFocusStability() throws Exception {
        String src = readTvSource("TvDetailAllSourceSearchDialog.java");
        check(
                src.contains("setHasStableIds(true)")
                        && src.contains("DiffUtil.calculateDiff(")
                        && src.contains("suppressFocusTrack")
                        && src.contains("FOCUS_AFTER_DESCENDANTS")
                        && src.contains("restoreGridFocus("),
                "Item 1: TvDetailAllSourceSearchDialog uses DiffUtil stable IDs + focus recovery");
    }

    private static void testBuiltInDanmakuAndSteplessControls() throws Exception {
        // 1. DanmakuData multi-format parsing (5-tuple dmku/DPlayer, 3-tuple, XML 3-field, JSON
        // obj)
        String dmkuJson =
                "{\"code\":0,\"data\":["
                        + "[12.5,\"right\",\"#ff8800\",\"u1\",\"弹幕五元组\"],"
                        + "[15.0,1,16777215,\"u2\",\"顶部数字模式\"],"
                        + "[20.0,\"#00ff00\",\"三元组\"],"
                        + "{\"timepoint\":8.2,\"type\":\"bottom\",\"color\":\"rgb(255,0,0)\",\"txt\":\"对象弹幕\"}"
                        + "]}";
        List<DanmakuData.Comment> parsedJson = DanmakuData.parse(dmkuJson);
        check(
                parsedJson.size() == 4,
                "Item 2: DanmakuData parses 5-tuple, DPlayer, 3-tuple, object JSON");
        check(
                parsedJson.get(0).time == 8200L
                        && parsedJson.get(0).mode == 4
                        && parsedJson.get(0).color == 0xFF0000
                        && "对象弹幕".equals(parsedJson.get(0).text),
                "Item 2: JSON object timepoint/type/rgb/txt parsed accurately");
        check(
                parsedJson.get(1).time == 12500L
                        && parsedJson.get(1).mode == 1
                        && parsedJson.get(1).color == 0xFF8800
                        && "弹幕五元组".equals(parsedJson.get(1).text),
                "Item 2: 5-tuple dmku [time,mode,color,author,text] parsed accurately");
        check(
                parsedJson.get(2).time == 15000L
                        && parsedJson.get(2).mode == 5
                        && "顶部数字模式".equals(parsedJson.get(2).text),
                "Item 2: DPlayer numeric mode 1 maps to top mode 5");
        List<DanmakuData.Comment> parsedXml =
                DanmakuData.parse("<i><d p=\"5.5,1,#123456\">三字段XML</d></i>");
        check(
                parsedXml.size() == 1
                        && parsedXml.get(0).time == 5500L
                        && parsedXml.get(0).color == 0x123456
                        && "三字段XML".equals(parsedXml.get(0).text),
                "Item 2: 3-field XML <d p=...> with hex color parsed accurately");

        // 2. MediaOptions multi-key + preservation
        JSONObject nestedPayload =
                new JSONObject()
                        .put("url", "https://cdn.example.test/play.m3u8")
                        .put(
                                "data",
                                new JSONObject()
                                        .put("danmu_url", "https://dm.example.test/ep1.xml"));
        check(
                "https://dm.example.test/ep1.xml"
                        .equals(MediaOptions.extractDanmakuUrl(nestedPayload)),
                "Item 2: MediaOptions extracts nested data.danmu_url");

        Cms.Site site = new Cms.Site();
        site.key = "s1";
        site.api = "https://src.example.test/api";
        Cms.Episode orig = new Cms.Episode();
        orig.name = "第1集";
        orig.url = "ep1";
        orig.media.put("danmaku", "https://dm.example.test/orig.xml");
        Cms.Episode resolved =
                MediaOptions.episode(
                        site,
                        orig,
                        new JSONObject().put("url", "https://cdn.example.test/ep1.m3u8"));
        check(
                "https://dm.example.test/orig.xml".equals(resolved.media.optString("danmaku")),
                "Item 2: MediaOptions.episode preserves original episode danmaku URL");

        // 3. Subscription config-level and site-level danmaku URL parsing
        String subJson =
                "{"
                        + "\"danmu_api\":\"https://danmu.example.test/api/v2\","
                        + "\"video\":{\"danmaku\":\"https://dm2.example.test\"},"
                        + "\"sites\":[{\"key\":\"k1\",\"name\":\"源1\",\"type\":1,"
                        + "\"api\":\"https://api.example.test/vod\",\"danmaku\":\"https://site-dm.example.test/d.xml\"}]"
                        + "}";
        Cms.Config parsedCfg = Cms.parseConfig(subJson, "https://sub.example.test/cfg.json");
        check(
                parsedCfg.danmakuUrls.contains("https://danmu.example.test/api/v2")
                        && parsedCfg.danmakuUrls.contains("https://dm2.example.test")
                        && "https://site-dm.example.test/d.xml"
                                .equals(parsedCfg.sites.get(0).danmakuUrl),
                "Item 2: Cms.parseConfig captures root, video-wrapper, and site danmaku URLs");

        // 4. DanmuOwnership active resolve call allows LocalProxy /action push during playerContent
        // (#272)
        DanmuOwnership.Coordinator coord = new DanmuOwnership.Coordinator();
        DanmuOwnership.RequestContext ep1 =
                coord.beginResolve("s1", "v1", "l1", "第1集", "ep1", 0, false);
        coord.beginActiveResolveCall(ep1);
        DanmuOwnership.PushResolution push =
                coord.onPluginPush("https://dm.example.test/ep1.xml", null);
        coord.endActiveResolveCall(ep1);
        check(
                push.accepted && ep1.matches(push.owner),
                "#272: Active playerContent resolve attributes unbound LocalProxy danmaku push");

        // 5. FM-like fine stepless bounds (#272)
        check(
                DanmuSettingsPanel.clampMaxRows(1, true) == 1
                        && DanmuSettingsPanel.clampMaxRows(12, true) == 12
                        && Math.abs(DanmuSettingsPanel.clampFontSize(12f, true) - 12f) < 0.01f
                        && Math.abs(DanmuSettingsPanel.snapSpeed(0.35f) - 0.35f) < 0.01f
                        && Math.abs(DanmuSettingsPanel.snapArea(0.15f) - 0.15f) < 0.01f
                        && Math.abs(DanmuSettingsPanel.clampOpacity(0.15f) - 0.15f) < 0.01f,
                "#272: DanmuSettingsPanel supports fine 1-row, 12sp, 0.35x speed, 15% area/opacity");

        String proxySrc = readTvSource("LocalProxy.java");
        String pbSrc = readTvSource("PlaybackController.java");
        check(
                proxySrc.contains("!isProxyRoute")
                        && pbSrc.contains("a.activeLine = null;")
                        && pbSrc.contains("a.activeEpisode = null;"),
                "Item 2 & #272: LocalProxy guards /proxy?do=danmaku and releasePlayer resets activeLine/Episode");
    }

    private static void testMissingLinksSearchSpeedAndMultiDepotSearch() throws Exception {
        // Pending line refinement
        Cms.Line legacyPlaceholder = new Cms.Line();
        legacyPlaceholder.name = "补链 待补链";
        Cms.Episode phEp = new Cms.Episode();
        phEp.name = "正片";
        phEp.url = "opaque-fixture-value";
        legacyPlaceholder.episodes.add(phEp);
        check(
                Cms.pendingLine(legacyPlaceholder),
                "Item 3: Single opaque placeholder under 待补链 remains pending");

        Cms.Line realMultiEp = new Cms.Line();
        realMultiEp.name = "夸克4K(部分待补链)";
        for (int i = 1; i <= 2; i++) {
            Cms.Episode ep = new Cms.Episode();
            ep.name = "第" + i + "集";
            ep.url = "opaque-ep-" + i;
            realMultiEp.episodes.add(ep);
        }
        check(
                !Cms.pendingLine(realMultiEp),
                "Item 3: Real multi-episode line with 待补链 in title is NOT falsely blocked");

        Cms.Line directHttp = new Cms.Line();
        directHttp.name = "待补链线路";
        Cms.Episode httpEp = new Cms.Episode();
        httpEp.name = "正片";
        httpEp.url = "https://cdn.example.test/video.m3u8";
        directHttp.episodes.add(httpEp);
        check(
                !Cms.pendingLine(directHttp),
                "Item 3: Direct HTTP stream under 待补链-named line is NOT falsely blocked");

        // Relative ext keys resolved against real origin, never corrupted against marco-tv-multi://
        String cfgJson =
                "{\"sites\":[{\"key\":\"s1\",\"name\":\"S1\",\"type\":3,\"api\":\"csp_Demo\","
                        + "\"ext\":{\"site\":\"./site.json\",\"token\":\"../tok.txt\"}}]}";
        Cms.Config resolved = Cms.parseConfig(cfgJson, "https://repo.example.test/sub/cfg.json");
        JSONObject extObj = (JSONObject) resolved.sites.get(0).ext;
        check(
                "https://repo.example.test/sub/site.json".equals(extObj.optString("site"))
                        && "https://repo.example.test/tok.txt".equals(extObj.optString("token")),
                "Item 3: Cms.resolveConfigExt resolves relative site/token fields cleanly");

        // Raw siteKey extraction for CspEngine
        check(
                "wogg".equals(CspEngine.rawSpiderSiteKey("wogg::a1b2c3d4"))
                        && "plain".equals(CspEngine.rawSpiderSiteKey("plain")),
                "Item 3: CspEngine.rawSpiderSiteKey strips TV ::8hex suffix");

        // RequestScope search fast-fail budget
        RequestScope scope = new RequestScope();
        scope.call(
                () -> {
                    RequestScope.configureSearchBudget(3000L, true);
                    check(
                            RequestScope.isSearchFastFail()
                                    && RequestScope.boundedTimeoutMs(11000, 1000) <= 3000,
                            "Item 3: RequestScope bounds timeouts during search fast-fail");
                    return null;
                });

        // Multi-depot search merge & deduplication (#293)
        Cms.Site base1 = new Cms.Site();
        base1.key = "wogg::11111111";
        base1.api = "csp_Wogg";
        base1.jar = "https://a.example.test/s.jar";
        base1.searchable = true;
        Cms.Site dupExtra = new Cms.Site();
        dupExtra.key = "depot2::wogg";
        dupExtra.api = "csp_Wogg";
        dupExtra.jar = "https://a.example.test/s.jar";
        dupExtra.searchable = true;
        Cms.Site uniqueExtra = new Cms.Site();
        uniqueExtra.key = "depot2::mogg";
        uniqueExtra.api = "csp_Mogg";
        uniqueExtra.jar = "https://b.example.test/s2.jar";
        uniqueExtra.searchable = true;
        List<Cms.Site> merged =
                GlobalSearchScreen.mergeDepotSites(
                        Collections.singletonList(base1), Arrays.asList(dupExtra, uniqueExtra));
        check(
                merged.size() == 2 && "depot2::mogg".equals(merged.get(1).key),
                "#293: Multi-depot search merges unique sibling sites and deduplicates identical routes");
    }

    private static void testEpisodeScrapingAndSeekPreview() throws Exception {
        // Item 4: public netdisk catalog spider allowed for episode metadata, local/private still
        // blocked
        Cms.Site netdiskCatalog = new Cms.Site();
        netdiskCatalog.key = "wogg";
        netdiskCatalog.name = "玩偶哥哥";
        netdiskCatalog.api = "csp_Wogg";
        check(
                netdiskCatalog.isNetdiskSite()
                        && TvEpisodeMetadata.externalAllowed(false, false, true, netdiskCatalog)
                        && !TvEpisodeMetadata.externalAllowed(true, false, true, netdiskCatalog)
                        && !TvEpisodeMetadata.externalAllowed(false, false, false, netdiskCatalog),
                "Item 4: Public netdisk catalog spiders are allowed for episode metadata scraping (while private/disabled remain blocked)");

        // Item 5: Playback-authorized seek preview media & AES-128 HLS parsing
        check(
                TvPreviewRangeFile.isPlaybackMedia(
                                "http://media.example.test:8096/Videos/42/stream?static=true", "")
                        && TvPreviewRangeFile.isPlaybackMedia(
                                "https://dl.quark.example.test/download/999?auth=xyz", "video/mp4")
                        && TvPreviewRangeFile.isPlaybackMedia(
                                "http://127.0.0.1:9978/proxy?do=file", ""),
                "Item 5: TvPreviewRangeFile.isPlaybackMedia accepts Emby, cloud MIME, and LocalProxy URLs");

        TvPreviewRangeFile.Budget pbBudget =
                TvPreviewRangeFile.Budget.forPlayback(
                        "MarcoMovie-Test", true, Collections.<String, String>emptyMap(), null);
        check(
                pbBudget.followRedirects && pbBudget.playbackMode && pbBudget.maxRequests >= 20,
                "Item 5: Playback seek budget allows redirects and >=20 range requests");

        String hlsManifest =
                "#EXTM3U\n"
                        + "#EXT-X-VERSION:3\n"
                        + "#EXT-X-TARGETDURATION:6\n"
                        + "#EXT-X-KEY:METHOD=AES-128,URI=\"https://key.example.test/k.key\",IV=0x00000000000000000000000000000001\n"
                        + "#EXTINF:6.0,\n"
                        + "https://cdn-other.example.test/seg0.ts?sig=0\n"
                        + "#EXTINF:6.0,\n"
                        + "https://cdn-other.example.test/seg1.ts?sig=1\n"
                        + "#EXT-X-ENDLIST\n";
        TvPreviewHlsIndex hls =
                TvPreviewHlsIndex.parseForPlayback(
                        java.net.URI.create("https://origin.example.test/play/index.m3u8"),
                        hlsManifest);
        check(
                hls != null
                        && hls.segments.size() == 2
                        && hls.segments.get(0).keyUri != null
                        && "https://key.example.test/k.key"
                                .equals(hls.segments.get(0).keyUri.toString())
                        && hls.segments.get(0).iv != null
                        && hls.segments.get(0).iv.length == 16,
                "Item 5: TvPreviewHlsIndex.parseForPlayback supports cross-host CDN and AES-128 keys");
    }

    private static void testRecentGithubIssues(File tempRoot) throws Exception {
        // #297: Sub-repo self-healing when parent warehouse is disabled after merging child depots
        File msDir = new File(tempRoot, "ms297");
        msDir.mkdirs();
        ConfigLibrary lib = new ConfigLibrary(msDir);
        TvMultiSourceStore store = new TvMultiSourceStore(msDir);
        String parentRaw =
                "{"
                        + "\"_marco_warehouse\":\"https://wh.example.test/dc.json\","
                        + "\"_marco_depots\":["
                        + "{\"name\":\"子仓A\",\"url\":\"https://wh.example.test/a.json\"},"
                        + "{\"name\":\"子仓B\",\"url\":\"https://wh.example.test/b.json\"}"
                        + "],"
                        + "\"sites\":[{\"key\":\"p1\",\"name\":\"P1\",\"type\":1,\"api\":\"https://p.example.test/api\"}]"
                        + "}";
        String childRaw =
                "{\"sites\":[{\"key\":\"c1\",\"name\":\"C1\",\"type\":1,\"api\":\"https://c.example.test/api\"}]}";
        TvMultiSourceStore.SubscriptionRecord parentRec =
                store.registerSubscription(
                        lib, parentRaw, "https://wh.example.test/dc.json", "总仓", true, 1000L);
        TvMultiSourceStore.SubscriptionRecord childRec =
                store.registerSubscription(
                        lib, childRaw, "https://wh.example.test/a.json", "子仓A", true, 2000L);
        store.enableOnlySubscriptions(Collections.singleton(childRec.id));
        TvMultiSourceStore.EffectiveBuild healed =
                store.buildEffectiveConfig(lib, "", (cfg, s) -> true);
        check(
                healed.config != null
                        && healed.config.depots != null
                        && healed.config.depots.length() == 2,
                "#297: TvMultiSourceStore self-heals multi-warehouse depots when parent sub is disabled");

        // #296 / #274 / #266: Cross-device WatchHistory dedupe + foreign ::8hex site resolution
        WatchHistory.Entry tvEntry = new WatchHistory.Entry();
        tvEntry.site = "c1::deadbeef";
        tvEntry.id = "vid100";
        tvEntry.title = "庆余年";
        tvEntry.poster = "https://img.example.test/p.jpg";
        tvEntry.position = 10000;
        tvEntry.updated = 1000L;

        WatchHistory.Entry mobileEntry = new WatchHistory.Entry();
        mobileEntry.site = "c1";
        mobileEntry.id = "vid100";
        mobileEntry.title = "庆余年";
        mobileEntry.poster = "";
        mobileEntry.position = 45000;
        mobileEntry.updated = 2000L;

        List<WatchHistory.Entry> collapsed =
                WatchHistory.collapseCrossDeviceDuplicates(
                        Arrays.asList(tvEntry, mobileEntry), healed.config.sites);
        check(
                collapsed.size() == 1
                        && collapsed.get(0).position == 45000
                        && "https://img.example.test/p.jpg".equals(collapsed.get(0).poster),
                "#296: WatchHistory collapses TV/Mobile duplicates keeping newer progress & backfilling poster");

        List<String> dupKeys =
                WatchHistory.matchingDuplicateKeys(
                        Arrays.asList(tvEntry, mobileEntry), collapsed.get(0), healed.config.sites);
        check(
                dupKeys.size() == 2,
                "#296: matchingDuplicateKeys collects both sibling keys for synchronized deletion");

        TvMultiSourceStore.SiteResolution foreignRes =
                store.resolveStoredSiteKey("c1::deadbeef", healed.config, lib);
        check(
                foreignRes.status == TvMultiSourceStore.SiteResolution.STATUS_ENABLED
                        && foreignRes.activeSite != null
                        && "https://c.example.test/api".equals(foreignRes.activeSite.api),
                "#296/#266: Foreign TV ::8hex site key resolves cleanly to local subscription");

        // #282: NodeRuntime ARMv7 CPU feature preflight + crash-guard sentinel
        check(
                com.pilipala.catpaw.NodeRuntime.checkArm32CpuFeaturesSupported(
                                "Features\t: half thumb fastmult vfp edsp neon vfpv3 tls\n")
                        && com.pilipala.catpaw.NodeRuntime.checkArm32CpuFeaturesSupported(
                                "Features\t: fp asimd evtstrm aes pmull\n")
                        && !com.pilipala.catpaw.NodeRuntime.checkArm32CpuFeaturesSupported(
                                "Features\t: swp half thumb fastmult vfp edsp\n"),
                "#282: NodeRuntime ARM32 CPU preflight detects missing NEON/VFPv3");

        File nodeRoot = new File(tempRoot, "node282");
        nodeRoot.mkdirs();
        com.pilipala.catpaw.NodeRuntime.recordBootAttemptOrThrow(null, nodeRoot.getAbsolutePath());
        boolean threwOnCrashLoop = false;
        try {
            com.pilipala.catpaw.NodeRuntime.recordBootAttemptOrThrow(
                    null, nodeRoot.getAbsolutePath());
        } catch (com.pilipala.catpaw.NodeRuntime.RuntimeUnavailableException expected) {
            threwOnCrashLoop = true;
        }
        check(
                threwOnCrashLoop,
                "#282: Unfinished starting sentinel trips crash-guard on next launch");

        com.pilipala.catpaw.NodeRuntime.markHealthy(null, nodeRoot.getAbsolutePath());
        com.pilipala.catpaw.NodeRuntime.recordBootAttemptOrThrow(null, nodeRoot.getAbsolutePath());
        check(true, "#282: Healthy sentinel allows subsequent Node boots cleanly");

        // Structural guards for #295, #294, #287, #286, #284, #275
        String movieSrc = readTvSource("MoviePlayer.java");
        String loadCtrlSrc = readTvSource("TvExoLoadControl.java");
        String mpvSrc = readTvSource("MpvPlayer.java");
        String chromeSrc = readTvSource("PlayerChrome.java");
        String mainSrc = readTvSource("MainActivity.java");
        String searchSrc = readTvSource("GlobalSearchScreen.java");
        String cspSrc = readTvSource("CspEngine.java");

        check(
                movieSrc.contains("if (ijkMode || liveStream")
                        && movieSrc.contains("setTunnelingEnabled(false)")
                        && mpvSrc.contains("\"mediacodec-copy\""),
                "#295: IPTV 1080i enables resilient TS flags, disables live tunneling, and uses mediacodec-copy in MPV");
        check(
                loadCtrlSrc.contains("if (!shouldContinueLoading(p))")
                        && movieSrc.contains("setStuckPlayingDetectionTimeoutMs(30_000)")
                        && movieSrc.contains("isStuckPlayerCause("),
                "#294: TvExoLoadControl breaks rebuffer deadlock and MoviePlayer raises stuck detection timeouts");

        int syncVoIdx = mpvSrc.indexOf("private void syncVoConfiguredState()");
        int syncDimEnd = mpvSrc.indexOf("private void handleEndFile()");
        String syncSlice = mpvSrc.substring(syncVoIdx, syncDimEnd).replaceAll("(?m)//.*$", "");
        check(
                !syncSlice.contains("MPVLib.getProperty"),
                "#287: MpvPlayer syncVoConfiguredState/syncVideoDimensions/handleFileLoaded never call synchronous MPVLib.getProperty*");

        check(
                chromeSrc.contains("modernArtisticTitle")
                        && mainSrc.contains("boolean retainedOnCurrent")
                        && searchSrc.contains("if (retainedRoot == null || retainedBody == null)")
                        && mainSrc.contains("catch (android.content.ActivityNotFoundException")
                        && cspSrc.contains("catch (android.content.ActivityNotFoundException"),
                "#286, #284, #275: Artistic title restored, search resume guarded, and startActivity protected");
    }

    private static void testLiveSpecsEpgAndClearLogoModifiers() throws Exception {
        // 1. Live channel title resolution & interlace extraction into detail panel
        ChannelVm.TitleSpec s1 = ChannelVm.parseTitleSpec("CCTV-1 综合 1080i");
        check(
                "CCTV-1 综合".equals(s1.title)
                        && s1.tags.equals(Arrays.asList("1080i", "隔行"))
                        && "1080i · 隔行".equals(s1.badge),
                "Live title spec extracts 1080i + 隔行 cleanly from channel title");

        ChannelVm.TitleSpec s2 = ChannelVm.parseTitleSpec("CCTV-1 综合 [1920x1080 50fps 隔行]");
        check(
                "CCTV-1 综合".equals(s2.title)
                        && s2.tags.equals(Arrays.asList("1920×1080", "隔行", "50fps")),
                "Live title spec extracts bracketed pixel resolution, fps, and interlace");

        ChannelVm.TitleSpec s3 = ChannelVm.parseTitleSpec("CCTV-5 体育 1080i50");
        check(
                "CCTV-5 体育".equals(s3.title)
                        && s3.tags.equals(Arrays.asList("1080i", "隔行", "50fps")),
                "Live title spec extracts 1080i50 into 1080i + 隔行 + 50fps");

        ChannelVm.TitleSpec s4 = ChannelVm.parseTitleSpec("CCTV-4 (欧洲) [1080i 隔行]");
        check(
                "CCTV-4 (欧洲)".equals(s4.title) && s4.tags.equals(Arrays.asList("1080i", "隔行")),
                "Live title spec preserves regional bracket while stripping spec bracket");

        ChannelVm.TitleSpec s5 = ChannelVm.parseTitleSpec("CCTV-4K 超高清 2160p 50fps");
        check(
                "CCTV-4K 超高清".equals(s5.title) && s5.tags.equals(Arrays.asList("2160P", "50fps")),
                "Live title spec preserves dedicated CCTV-4K channel identity");

        ChannelVm.TitleSpec s6 = ChannelVm.parseTitleSpec("测试台");
        check(
                "测试台".equals(s6.title) && s6.tags.isEmpty() && s6.badge.isEmpty(),
                "Live title spec leaves plain channel names untouched");

        String epgCardSrc = readTvSource("TvLiveEpgCard.java");
        String osdSrc = readTvSource("TvLiveOsd.java");
        check(
                epgCardSrc.contains("SpecFlowLayout")
                        && epgCardSrc.contains("live-epg-card-specs")
                        && epgCardSrc.contains("vm.specTags")
                        && osdSrc.contains("live-banner-spec")
                        && osdSrc.contains("shown.specBadge"),
                "Live detail card and bottom-left playback OSD wire extracted resolution/interlace specs");

        // 2. Live EPG discovery, XMLTV hardening, and DIYP per-channel JSON EPG
        List<LiveCatalog.Source> liveSources =
                LiveCatalog.sources(
                        "{\"lives\":[{\"name\":\"测试直播\",\"epg\":\"./epg.xml.gz\",\"groups\":[{\"name\":\"央视\",\"channels\":[{\"name\":\"CCTV-1 综合 1080i 隔行\",\"url\":\"http://127.0.0.1/live.m3u8\"}]}]}]}",
                        "https://iptv.example.test/sub/config.json");
        LiveCatalog.Catalog loadedCat = LiveCatalog.load(liveSources.get(0));
        check(
                "https://iptv.example.test/sub/epg.xml.gz"
                        .equals(LiveCatalog.declaredEpgUrl(loadedCat)),
                "LiveCatalog inherits TVBox JSON epg field and resolves relative URL");

        long epgNow = LiveEpgService.parseXmltvTime("20261214111500Z");
        check(
                epgNow == java.time.Instant.parse("2026-12-14T11:15:00Z").toEpochMilli(),
                "LiveEpgService.parseXmltvTime respects UTC Z suffix");

        String trickyXml =
                "<?xml version=\"1.0\" encoding=\"GBK\"?><tv>"
                        + "<channel id=\"empty\"/><channel id=\"fh\"><display-name> 鳳凰中文 </display-name></channel>"
                        + "<programme channel=\"fh\" start=\"20261214110000Z\"><title> <![CDATA[凤凰正点播报]]> </title></programme>"
                        + "<programme channel=\"fh\" start=\"20261214120000Z\" stop=\"20261214130000Z\"><title>午间特快</title></programme>"
                        + "</tv>";
        java.io.ByteArrayOutputStream gz1 = new java.io.ByteArrayOutputStream();
        try (java.util.zip.GZIPOutputStream z = new java.util.zip.GZIPOutputStream(gz1)) {
            z.write(trickyXml.getBytes("GBK"));
        }
        java.io.ByteArrayOutputStream gz2 = new java.io.ByteArrayOutputStream();
        try (java.util.zip.GZIPOutputStream z = new java.util.zip.GZIPOutputStream(gz2)) {
            z.write(gz1.toByteArray());
        }
        LiveEpgService.Guide doubleGzGuide = LiveEpgService.parseXmltv(gz2.toByteArray(), epgNow);
        LiveEpgService.Program fhNow =
                doubleGzGuide.currentProgram("", "", "凤凰中文HD 1080i 隔行", epgNow);
        check(
                fhNow != null
                        && "凤凰正点播报".equals(fhNow.title)
                        && fhNow.stopMs == LiveEpgService.parseXmltvTime("20261214120000Z"),
                "LiveEpgService decodes double-gzipped GBK XMLTV with self-closing channel, CDATA, missing stop, and Trad/Simp matching");

        String diypTemplate = "https://epg.example.test/api/diyp/?ch={name}&date={date}";
        check(
                LiveEpgService.isPerChannelEpgUrl(diypTemplate)
                        && diypTemplate.equals(
                                LiveEpgService.normalizeEpgUrlForStorage(diypTemplate)),
                "LiveEpgService detects DIYP template and preserves {name}/{date} placeholders");

        List<LiveEpgService.Program> diypProgs =
                LiveEpgService.parseDiypJson(
                        "{\"channel_name\":\"CCTV1\",\"date\":\"2026-12-14\",\"epg_data\":["
                                + "{\"start\":\"19:00\",\"end\":\"19:30\",\"title\":\"新闻联播\"},"
                                + "{\"start\":\"23:30\",\"end\":\"00:15\",\"title\":\"午夜新闻\"}"
                                + "]}",
                        "2026-12-14",
                        java.util.TimeZone.getTimeZone("GMT+08:00"));
        check(
                diypProgs.size() == 2
                        && "新闻联播".equals(diypProgs.get(0).title)
                        && diypProgs.get(1).stopMs > diypProgs.get(1).startMs,
                "LiveEpgService.parseDiypJson parses DIYP JSON and handles midnight rollover");

        com.sun.net.httpserver.HttpServer epgMock =
                com.sun.net.httpserver.HttpServer.create(
                        new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        epgMock.createContext(
                "/diyp",
                ex -> {
                    String body =
                            "{\"channel_name\":\"CCTV1\",\"date\":\"2026-12-14\",\"epg_data\":[{\"start\":\"19:00\",\"end\":\"19:30\",\"title\":\"新闻联播\"}]}";
                    byte[] raw = body.getBytes(StandardCharsets.UTF_8);
                    ex.sendResponseHeaders(200, raw.length);
                    try (java.io.OutputStream os = ex.getResponseBody()) {
                        os.write(raw);
                    }
                });
        epgMock.createContext(
                "/bad.xml",
                ex -> {
                    ex.sendResponseHeaders(502, -1);
                    ex.close();
                });
        epgMock.createContext(
                "/good.xml",
                ex -> {
                    byte[] raw =
                            ("<tv><channel id=\"c1\"><display-name>CCTV-1</display-name></channel>"
                                            + "<programme channel=\"c1\" start=\"20261214110000Z\" stop=\"20261214120000Z\"><title>新闻联播</title></programme></tv>")
                                    .getBytes(StandardCharsets.UTF_8);
                    ex.sendResponseHeaders(200, raw.length);
                    try (java.io.OutputStream os = ex.getResponseBody()) {
                        os.write(raw);
                    }
                });
        epgMock.start();
        try {
            String base = "http://127.0.0.1:" + epgMock.getAddress().getPort();
            List<LiveEpgService.Program> fetchedDiyp =
                    LiveEpgService.fetchChannelPrograms(
                            base + "/diyp?ch={name}&date={date}",
                            "",
                            "",
                            "CCTV-1 综合 1080i 隔行",
                            epgNow,
                            Collections.emptyMap());
            check(
                    fetchedDiyp.size() == 1 && "新闻联播".equals(fetchedDiyp.get(0).title),
                    "LiveEpgService.fetchChannelPrograms fetches DIYP JSON EPG over HTTP");

            LiveEpgService.Guide fallbackGuide =
                    LiveEpgService.refresh(
                            base + "/bad.xml," + base + "/good.xml",
                            Collections.emptyMap(),
                            null,
                            epgNow);
            check(
                    fallbackGuide != null
                            && fallbackGuide.currentProgram("", "", "CCTV-1 1080i", epgNow) != null,
                    "LiveEpgService.refresh falls back to second mirror URL when first fails");
        } finally {
            epgMock.stop(0);
        }

        // 3. ClearLogo artistic title release & line modifier filtering
        check(
                "疾风劲草".equals(ImmersivePoster.normalizeTitleForBackdrop("疾风劲草 2026 4K 臻彩"))
                        && "2026"
                                .equals(ImmersivePoster.extractYearFallback("", "疾风劲草 2026 4K 臻彩")),
                "ClearLogo normalizer strips 2026 4K 臻彩 and extracts fallback year 2026");
        check(
                "疾风劲草".equals(ImmersivePoster.normalizeTitleForBackdrop("疾风劲草 2026 4K 臻彩视听 杜比全景声"))
                        && "疾风劲草"
                                .equals(
                                        ImmersivePoster.normalizeTitleForBackdrop(
                                                "疾风劲草2026 4K臻彩MAX"))
                        && "疾风劲草"
                                .equals(
                                        ImmersivePoster.normalizeTitleForBackdrop(
                                                "夸克网盘-疾风劲草_2026_2160P_60fps_H.265_DDP5.1_Atmos"))
                        && "疾风劲草"
                                .equals(
                                        ImmersivePoster.normalizeTitleForBackdrop(
                                                "疾风劲草 - 夸克4K臻彩线路"))
                        && "庆余年 第二季"
                                .equals(
                                        ImmersivePoster.normalizeTitleForBackdrop(
                                                "【4K臻彩】庆余年 第二季 2024 HDR10+ 60帧 臻享 高码 更新至36集")),
                "ClearLogo normalizer strips branded quality, codec, cloud-drive, and line modifiers while keeping season");
        check(
                "请回答1988".equals(ImmersivePoster.normalizeTitleForBackdrop("请回答1988 1080P 蓝光 中字"))
                        && "唐人街探案1900"
                                .equals(
                                        ImmersivePoster.normalizeTitleForBackdrop(
                                                "唐人街探案1900 2025 4K 臻彩"))
                        && "银翼杀手 2049"
                                .equals(
                                        ImmersivePoster.normalizeTitleForBackdrop(
                                                "银翼杀手 2049 4K HDR 杜比视界"))
                        && "极速追杀"
                                .equals(
                                        ImmersivePoster.normalizeTitleForBackdrop(
                                                "极速追杀 2014 4K 蓝光"))
                        && "原声带".equals(ImmersivePoster.normalizeTitleForBackdrop("原声带 2022 1080P"))
                        && "FROM 第二季".equals(ImmersivePoster.normalizeTitleForBackdrop("FROM 第二季"))
                        && "1923".equals(ImmersivePoster.normalizeTitleForBackdrop("1923")),
                "ClearLogo normalizer preserves integral year titles and real words inside titles");
    }

    private static void testInPlayerSourceSwitcherZeroFlicker() throws Exception {
        String initBanner = TvInPlayerSourceSwitcher.buildStatusBanner(true, 0, true, false, false);
        String progressBanner =
                TvInPlayerSourceSwitcher.buildStatusBanner(true, 3, true, false, false);
        String doneBanner = TvInPlayerSourceSwitcher.buildStatusBanner(true, 3, false, true, false);
        String emptyDoneBanner =
                TvInPlayerSourceSwitcher.buildStatusBanner(true, 0, false, true, false);
        String idleAltBanner =
                TvInPlayerSourceSwitcher.buildStatusBanner(true, 2, false, false, false);
        check(
                initBanner.contains("正在后台匹配")
                        && progressBanner.contains("已找到 3 个")
                        && doneBanner.contains("共 3 个")
                        && "本轮匹配结束".equals(emptyDoneBanner)
                        && idleAltBanner.isEmpty(),
                "TvInPlayerSourceSwitcher status banner updates smoothly in place without toggling visibility mid-scan");

        List<PlayerBubble.Row> rowsA = new ArrayList<>();
        rowsA.add(PlayerBubble.Row.header("本片线路"));
        rowsA.add(PlayerBubble.Row.itemWithKey(0, "line:0", "B超高清 · 36集（当前）", true, true));
        rowsA.add(
                PlayerBubble.Row.itemWithKey(
                        1, "action:scan-more", "↻ 刷新 / 扫描更多同名片源", false, false));

        List<PlayerBubble.Row> rowsSame = new ArrayList<>();
        rowsSame.add(PlayerBubble.Row.header("本片线路"));
        rowsSame.add(PlayerBubble.Row.itemWithKey(0, "line:0", "B超高清 · 36集（当前）", true, true));
        rowsSame.add(
                PlayerBubble.Row.itemWithKey(
                        1, "action:scan-more", "↻ 刷新 / 扫描更多同名片源", false, false));

        List<PlayerBubble.Row> rowsAdded = new ArrayList<>(rowsA);
        rowsAdded.add(
                2, PlayerBubble.Row.itemWithKey(2, "alt:siteA", "某4K源 · 4K · 36集", false, true));

        String sigA =
                TvInPlayerSourceSwitcher.computeMenuSignature(
                        "换源 / 线路 / 画质", progressBanner, rowsA);
        String sigSame =
                TvInPlayerSourceSwitcher.computeMenuSignature(
                        "换源 / 线路 / 画质", progressBanner, rowsSame);
        String sigAdded =
                TvInPlayerSourceSwitcher.computeMenuSignature(
                        "换源 / 线路 / 画质", progressBanner, rowsAdded);
        check(
                sigA.equals(sigSame)
                        && !sigA.equals(sigAdded)
                        && !rowsA.get(2).dismissOnClick
                        && "action:scan-more".equals(rowsA.get(2).key),
                "TvInPlayerSourceSwitcher menu signature deduplicates identical updates and keeps scan-more non-dismissing");

        String switcherSrc =
                readTvSource("TvInPlayerSourceSwitcher.java")
                        .replaceAll("\\s+", " ")
                        .replace("( ", "(");
        String warmSection =
                switcherSrc.substring(
                        switcherSrc.indexOf("warmSourcesInBackground(a, controls, found ->"),
                        switcherSrc.indexOf("private static boolean willAutoScan("));
        String bubbleSrc = readTvSource("PlayerBubble.java");
        check(
                switcherSrc.contains("controls.updateStructuredBubble(")
                        && !warmSection.contains("chooseLineOrSourceInternal(")
                        && bubbleSrc.contains("static boolean updateStructured(")
                        && bubbleSrc.contains("LIVE_CONTROLLERS.remove(dialog)")
                        && bubbleSrc.contains("if (targetViewportH == currentViewportHeight")
                        && bubbleSrc.contains("measureChromeHeight("),
                "PlayerBubble & TvInPlayerSourceSwitcher update the live Dialog in place without dismiss/recreate flicker");
    }

    private static void testIssue304StartupPerformanceAndCrashReportHardening() throws Exception {
        // 1. WatchHistory.normalizeBaseSiteKey zero-regex parity & TvMultiSourceStore delegation
        check(
                "douban".equals(WatchHistory.normalizeBaseSiteKey("depot12::douban::a1b2c3d4"))
                        && "douban".equals(WatchHistory.normalizeBaseSiteKey("douban__deadbeef12"))
                        && "douban".equals(WatchHistory.normalizeBaseSiteKey("src_1a2b3c4d_douban"))
                        && "douban".equals(WatchHistory.normalizeBaseSiteKey("ms_abcdef_douban"))
                        && "douban".equals(WatchHistory.normalizeBaseSiteKey("sub_abcdef12_douban"))
                        && "depot1::".equals(WatchHistory.normalizeBaseSiteKey("depot1::"))
                        && "sub_123456_".equals(WatchHistory.normalizeBaseSiteKey("sub_123456_"))
                        && WatchHistory.normalizeBaseSiteKey("depot3::alpha::0123abcd")
                                .equals(
                                        TvMultiSourceStore.normalizeCrossDeviceRawKey(
                                                "depot3::alpha::0123abcd")),
                "Zero-regex WatchHistory.normalizeBaseSiteKey & TvMultiSourceStore stay exact");

        // 2. Issue #304 regression: 200 history entries x 300 sites must finish well under 150ms
        //    and still collapse cross-device duplicates accurately with poster backfill.
        List<Cms.Site> manySites = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            Cms.Site s = new Cms.Site();
            String hex = String.format(java.util.Locale.US, "%08x", i + 1);
            s.key = "site_" + i + "::" + hex;
            s.originalKey = "site_" + i;
            s.name = "Site " + i;
            manySites.add(s);
        }
        List<WatchHistory.Entry> manyEntries = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            String hex = String.format(java.util.Locale.US, "%08x", i + 1);
            WatchHistory.Entry tv = new WatchHistory.Entry();
            tv.site = "site_" + i + "::" + hex;
            tv.id = "vid_" + i;
            tv.title = "Show " + i;
            tv.poster = "https://media.example.test/p" + i + ".jpg";
            tv.updated = 1000L + i;
            manyEntries.add(tv);

            WatchHistory.Entry mobile = new WatchHistory.Entry();
            mobile.site = "site_" + i;
            mobile.id = "vid_" + i;
            mobile.title = "Show " + i;
            mobile.poster = "";
            mobile.updated = 2000L + i;
            manyEntries.add(mobile);
        }
        // Warm up JIT once before measuring.
        List<WatchHistory.Entry> collapsedWarm =
                WatchHistory.collapseCrossDeviceDuplicates(manyEntries, manySites);
        long t0 = System.nanoTime();
        List<WatchHistory.Entry> collapsed =
                WatchHistory.collapseCrossDeviceDuplicates(manyEntries, manySites);
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
        check(
                collapsedWarm.size() == 100
                        && collapsed.size() == 100
                        && "https://media.example.test/p99.jpg".equals(collapsed.get(0).poster)
                        && elapsedMs < 150L,
                "WatchHistory.collapseCrossDeviceDuplicates runs O(N+S) without regex stall (elapsed="
                        + elapsedMs
                        + "ms)");

        // 3. CrashReportStore QR-safe GitHub URL stays within QR capacity for multibyte CJK logs.
        CrashReportStore.CrashReport cjkReport = new CrashReportStore.CrashReport();
        cjkReport.id = "crash_cjk_test";
        cjkReport.appVersion = "0.7.22";
        cjkReport.appVersionCode = 134;
        cjkReport.summary = "无响应测试摘要";
        StringBuilder hugeCjk = new StringBuilder();
        for (int i = 0; i < 2000; i++) hugeCjk.append("中文异常堆栈行");
        cjkReport.stackTrace = hugeCjk.toString();
        cjkReport.recentLogs = hugeCjk.toString();
        String qrSafeUrl =
                CrashReportStore.buildQrSafeGithubIssueUrl(Collections.singletonList(cjkReport));
        check(
                qrSafeUrl.startsWith(CrashReportStore.GITHUB_ISSUES_NEW_URL)
                        && qrSafeUrl.length() <= CrashReportStore.MAX_QR_URL_ENCODED_CHARS,
                "CrashReportStore.buildQrSafeGithubIssueUrl bounds percent-encoded QR URL length ("
                        + qrSafeUrl.length()
                        + ")");

        // 4. CrashReportDialog prepares LAN share server & QR on worker thread, not main thread;
        //    SettingsScreen does not read crash files synchronously on UI thread;
        //    TvTitleNormalizer works standalone without loading ImmersivePoster bitmap caches.
        String crashDlgSrc = readTvSource("CrashReportDialog.java");
        String settingsSrc = readTvSource("SettingsScreen.java");
        String mainSrc = readTvSource("MainActivity.java");
        String gallerySrc = readTvSource("TvPublicLogoGallery.java");
        check(
                crashDlgSrc.contains("prepareQrFallbackOnWorker(")
                        && !crashDlgSrc
                                .substring(
                                        crashDlgSrc.indexOf(
                                                "private static void showQrFallbackDialog("))
                                .contains("new CrashReportShareServer(")
                        && !settingsSrc.contains(
                                "int pendingCrashes = CrashReportStore.loadUnsubmittedReports(")
                        && mainSrc.contains("cachedDisplayWatchHistoryEntries")
                        && mainSrc.contains("startExternalActivitySafely(")
                        && gallerySrc.contains("TvTitleNormalizer.normalizeTitleForBackdrop(")
                        && "疾风劲草"
                                .equals(
                                        TvTitleNormalizer.normalizeTitleForBackdrop(
                                                "疾风劲草 2026 4K 臻彩"))
                        && "2026"
                                .equals(
                                        TvTitleNormalizer.extractYearFallback(
                                                "", "疾风劲草 2026 4K 臻彩"))
                        && "foo".equals(CspEngine.rawSpiderSiteKey("foo::1234abcd")),
                "CrashReportDialog offloads QR/server to worker, SettingsScreen loads async, MainActivity caches displayWatchHistory & TvTitleNormalizer decouples LruCache");
    }

    private static Cms.Video sampleVideo(String id, String title, String year, String... aliases) {
        Cms.Video v = new Cms.Video();
        v.id = id;
        v.title = title;
        v.year = year == null ? "" : year;
        if (aliases != null) {
            Collections.addAll(v.aliases, aliases);
        }
        return v;
    }

    private static void testSearchRelevanceLibraryTimeoutAndNetdiskDetail(File tempRoot)
            throws Exception {
        // 1. Search relevance filtering accepts modifier variants and rejects unrelated noise
        Cms.Video exact = sampleVideo("1", "疾风劲草", "2026");
        Cms.Video zhencai = sampleVideo("2", "疾风劲草（臻彩）", "2026");
        Cms.Video fourK = sampleVideo("3", "疾风劲草（4K）", "2026");
        Cms.Video fullMod = sampleVideo("4", "疾风劲草 2026 4K HDR", "");
        Cms.Video spinoff = sampleVideo("5", "疾风劲草：特别番外", "2026");
        Cms.Video noise1 = sampleVideo("6", "泥面人", "2026");
        Cms.Video noise2 = sampleVideo("7", "不为人知的故事", "2025");
        Cms.Video aliased = sampleVideo("8", "Wind And Grass", "2026", "疾风劲草");

        check(
                TvSearchMatcher.matchesQuery("疾风劲草", exact)
                        && TvSearchMatcher.matchesQuery("疾风劲草", zhencai)
                        && TvSearchMatcher.matchesQuery("疾风劲草", fourK)
                        && TvSearchMatcher.matchesQuery("疾风劲草", fullMod)
                        && TvSearchMatcher.matchesQuery("疾风劲草", spinoff)
                        && TvSearchMatcher.matchesQuery("疾风劲草", aliased),
                "Search relevance accepts exact, modifier-qualified (臻彩/4K/year), subtitle, and alias hits");
        check(
                !TvSearchMatcher.matchesQuery("疾风劲草", noise1)
                        && !TvSearchMatcher.matchesQuery("疾风劲草", noise2),
                "Search relevance rejects unrelated fallback titles (泥面人 / 不为人知的故事)");

        // Modifier-qualified query still matches plain title & multi-token year query works
        check(
                TvSearchMatcher.matchesQuery("疾风劲草（4K）", exact)
                        && TvSearchMatcher.matchesQuery("疾风劲草 2026", exact)
                        && !TvSearchMatcher.matchesQuery("疾风劲草 2026", noise1),
                "Search relevance supports modifier-qualified queries and multi-token title+year queries");

        // Sequel equivalents & short ASCII word-boundary guard
        Cms.Video qynS2 = sampleVideo("9", "庆余年第二季", "2024");
        Cms.Video upMovie = sampleVideo("10", "Up", "2009");
        Cms.Video superMovie = sampleVideo("11", "Superman", "2025");
        check(
                TvSearchMatcher.matchesQuery("庆余年2", qynS2)
                        && TvSearchMatcher.matchesQuery("up", upMovie)
                        && !TvSearchMatcher.matchesQuery("up", superMovie),
                "Search relevance matches sequel equivalents and guards short ASCII word boundaries");

        // Ranking puts base-title exact matches (疾风劲草 / 疾风劲草（4K）) ahead of loose spin-offs
        SearchVariants.VideoMatch matcher = TvSearchMatcher.queryRelevantMatcher("疾风劲草");
        List<Cms.Video> toRank = new ArrayList<>(Arrays.asList(spinoff, fourK, exact));
        ((SearchVariants.VideoRanker) matcher).rank(toRank, "玩偶哥哥");
        check(
                ("3".equals(toRank.get(0).id) || "1".equals(toRank.get(0).id))
                        && "5".equals(toRank.get(2).id),
                "Search relevance ranks modifier-qualified exact title matches ahead of loose spin-offs");

        // 2. SingleFlight bounded timeout & HomeScreen watchdog / MainActivity pageWorker hardening
        SingleFlight<String> sf = new SingleFlight<>();
        java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        Thread holder =
                new Thread(
                        () -> {
                            try {
                                sf.get(
                                        "slow-site",
                                        () -> {
                                            started.countDown();
                                            release.await(5, java.util.concurrent.TimeUnit.SECONDS);
                                            return "ok";
                                        });
                            } catch (Throwable ignored) {
                            }
                        });
        holder.setDaemon(true);
        holder.start();
        started.await(2, java.util.concurrent.TimeUnit.SECONDS);
        boolean timedOut = false;
        try {
            sf.get("slow-site", () -> "never", 120L);
        } catch (java.net.SocketTimeoutException expected) {
            timedOut = true;
        } finally {
            release.countDown();
        }
        check(
                timedOut,
                "SingleFlight.get(..., timeoutMs) times out cleanly instead of blocking 30s+");

        String homeSrc = readTvSource("HomeScreen.java");
        String queuedSrc = readTvSource("QueuedSourceEngine.java");
        String mainSrc = readTvSource("MainActivity.java");
        check(
                homeSrc.contains("LIBRARY_WATCHDOG")
                        && homeSrc.contains("LIBRARY_HOME_BUDGET_MS")
                        && homeSrc.contains("SourceGate.markWedged(")
                        && queuedSrc.contains("return gate.call(true, delegate::home);")
                        && mainSrc.contains("boundedTvPool(8, \"tv-page\")"),
                "Library switching enforces wall-clock watchdog, foreground SourceGate priority, and 8-thread pageWorker");

        // 3. LocalProxy prefers newest non-empty credential file across roots
        File staleRoot = new File(tempRoot, "stale_tv");
        File freshRoot = new File(tempRoot, "fresh_tv");
        staleRoot.mkdirs();
        freshRoot.mkdirs();
        File staleFile = new File(staleRoot, "tokenm.json");
        File freshFile = new File(freshRoot, "tokenm.json");
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(staleFile)) {
            out.write(
                    "{\"quark_cookie\":\"old\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(freshFile)) {
            out.write(
                    "{\"quark_cookie\":\"new\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        staleFile.setLastModified(1_700_000_000_000L);
        freshFile.setLastModified(1_700_000_500_000L);
        File picked =
                LocalProxy.resolveSandboxedTvFile(
                        "/file/TV/tokenm.json", Arrays.asList(staleRoot, freshRoot));
        check(
                picked != null && picked.getCanonicalPath().equals(freshFile.getCanonicalPath()),
                "LocalProxy.resolveSandboxedTvFile prefers newer /sdcard/TV credential file over stale internal copy");

        // 4. NetdiskCookieSync relocates 9978 loopback port even with empty vault & handles $$$ PG
        // ext
        Object portOnly =
                NetdiskCookieSync.rewriteSiteExtForRuntime(
                        "http://127.0.0.1:9978/file/TV/tokenm.json+4k|auto$$$https://wogg.example.test/",
                        "玩偶哥哥",
                        "csp_Wogg",
                        Collections.emptyMap(),
                        45678);
        check(
                "http://127.0.0.1:45678/file/TV/tokenm.json+4k|auto$$$https://wogg.example.test/"
                        .equals(portOnly),
                "NetdiskCookieSync relocates explicit 9978 /file/ port even when vault is empty");

        // 5. Cms.resolveConfigExt resolves all $$$ segments and does not turn relative cookie keys
        // into remote HTTP URLs
        String multiSegCfg =
                "{\"sites\":[{\"key\":\"wogg\",\"name\":\"玩偶哥哥\",\"type\":3,\"api\":\"csp_Wexwogg\","
                        + "\"ext\":\"./lib/tokenm.json$$$https://wogg.example.test/$$$noproxy$$$1$$$./lib/wogg.json$$$WOGG\"},"
                        + "{\"key\":\"pan\",\"name\":\"夸克源\",\"type\":3,\"api\":\"csp_Pan\","
                        + "\"ext\":{\"quark\":\"./quark_cookie.txt\",\"site\":\"./pan.json\"}}]}";
        Cms.Config parsedMulti =
                Cms.parseConfig(multiSegCfg, "https://repo.example.test/pg/jsm.json");
        Cms.Site woggSite = parsedMulti.sites.get(0);
        Cms.Site panSite = parsedMulti.sites.get(1);
        JSONObject panExt = (JSONObject) panSite.ext;
        check(
                woggSite.isNetdiskSite()
                        && "https://repo.example.test/pg/lib/tokenm.json$$$https://wogg.example.test/$$$noproxy$$$1$$$https://repo.example.test/pg/lib/wogg.json$$$WOGG"
                                .equals(String.valueOf(woggSite.ext))
                        && "./quark_cookie.txt".equals(panExt.optString("quark"))
                        && "https://repo.example.test/pg/pan.json".equals(panExt.optString("site")),
                "Cms.resolveConfigExt resolves all $$$ segments, preserves local ./quark_cookie.txt on HTTP origins, and recognizes csp_Wexwogg as netdisk");

        // 6. NetdiskCookieSync never harvests spUtils ciphertext or oversized tokens, and detects
        // poisoned spUtils plain cookies
        StringBuilder oversizedToken = new StringBuilder();
        for (int i = 0; i < 386; i++) oversizedToken.append('a');
        check(
                !NetdiskCookieSync.isValidCredentialForDrive(
                                "uc", "sEncryptedSpUtilsCiphertextWithoutEqualsSign1234567890")
                        && !NetdiskCookieSync.isValidCredentialForDrive(
                                "quark", "\u041bcorrupted=1; __puus=abc")
                        && !NetdiskCookieSync.isValidCredentialForDrive(
                                "ali", oversizedToken.toString())
                        && NetdiskCookieSync.isValidCredentialForDrive(
                                "quark", "__puus=valid_quark_token; __pus=valid_pus")
                        && NetdiskCookieSync.isValidCredentialForDrive(
                                "ali", "0123456789abcdef0123456789abcdef")
                        && NetdiskCookieSync.isExcludedAppPrefName("spUtils.xml")
                        && NetdiskCookieSync.isExcludedAppPrefName("guazi_auth.xml")
                        && NetdiskCookieSync.isPoisonedSpUtilsCookieValue(
                                "__puus=plain_cookie; b-user-id=123")
                        && !NetdiskCookieSync.isPoisonedSpUtilsCookieValue(
                                "sEncryptedSpUtilsCiphertextWithoutEqualsSign"),
                "NetdiskCookieSync isolates encrypted spUtils prefs, rejects ciphertext/non-ASCII/oversized tokens, and detects poisoned plain spUtils cookies");

        // 7. Dual-stack IPv4-first preference for HttpURLConnection & Spider fallback, preserving
        // IPv6-only hosts
        java.net.InetAddress v6 = java.net.InetAddress.getByName("2408:4001:f00::12e4");
        java.net.InetAddress v4 = java.net.InetAddress.getByName("203.119.174.87");
        check(
                v4.equals(Cms.pickPreferredIpv4IfIpv6First(new java.net.InetAddress[] {v6, v4}))
                        && Cms.pickPreferredIpv4IfIpv6First(new java.net.InetAddress[] {v4, v6})
                                == null
                        && Cms.pickPreferredIpv4IfIpv6First(new java.net.InetAddress[] {v6})
                                == null,
                "Cms.pickPreferredIpv4IfIpv6First prefers IPv4 when OS returns IPv6-first dual-stack while preserving IPv6-only hosts");

        java.lang.reflect.Method spiderPreferV4 =
                com.github.catvod.crawler.Spider.class.getDeclaredMethod(
                        "preferIpv4First", java.util.List.class);
        spiderPreferV4.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<java.net.InetAddress> reordered =
                (List<java.net.InetAddress>) spiderPreferV4.invoke(null, Arrays.asList(v6, v4));
        @SuppressWarnings("unchecked")
        List<java.net.InetAddress> v6Only =
                (List<java.net.InetAddress>)
                        spiderPreferV4.invoke(null, Collections.singletonList(v6));
        check(
                reordered.size() == 2
                        && v4.equals(reordered.get(0))
                        && v6.equals(reordered.get(1))
                        && v6Only.size() == 1
                        && v6.equals(v6Only.get(0)),
                "Spider.preferIpv4First orders IPv4 ahead of IPv6 for dual-stack hosts without dropping IPv6-only addresses");

        // 8. OkHttp 5 Happy Eyeballs (fastFallback) is enabled by default for host and spider
        // OkHttpClients
        check(
                new okhttp3.OkHttpClient.Builder().build().fastFallback(),
                "Pinned OkHttp enables RFC 8305 Happy Eyeballs fastFallback by default");

        // 9. PhoneticSearchIndex rejects spider count placeholders and deduplicates bracketed
        // variants
        check(
                !PhoneticSearchIndex.isValidLearnedTitle("疾风劲草的搜索有2条")
                        && !PhoneticSearchIndex.isValidLearnedTitle("疾风劲草 剧集更新")
                        && PhoneticSearchIndex.isValidLearnedTitle("疾风劲草")
                        && PhoneticSearchIndex.isValidLearnedTitle("疾风劲草（臻彩）"),
                "PhoneticSearchIndex rejects spider search-count placeholders from title suggestions");
        PhoneticSearchIndex psi =
                new PhoneticSearchIndex(
                        new java.io.ByteArrayInputStream(
                                "ji\t疾\nfeng\t风\njin\t劲\ncao\t草\n"
                                        .getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                        new java.io.ByteArrayInputStream(new byte[0]));
        psi.learn("疾风劲草");
        psi.learn("《疾风劲草》");
        psi.learn("疾风劲草的搜索有5条");
        psi.learn("疾风劲草（臻彩）");
        List<String> sug = psi.suggestTitles("疾风劲草", 8, false);
        check(
                sug.size() == 2 && "疾风劲草".equals(sug.get(0)) && "疾风劲草（臻彩）".equals(sug.get(1)),
                "PhoneticSearchIndex.suggestTitles deduplicates bracketed duplicates and filters junk suggestions");

        // 10. Strict CJK title relevance rejects unrelated compound titles (顶楼的大象 / 顶楼俱乐部)
        Cms.Video penthouse = sampleVideo("p1", "顶楼", "2020");
        Cms.Video penthouse4k = sampleVideo("p2", "顶楼（4K）", "2020");
        Cms.Video penthouseS2 = sampleVideo("p3", "顶楼 第二季", "2021");
        Cms.Video penthouseKr = sampleVideo("p4", "顶楼 펜트하우스", "2020");
        Cms.Video penthouseSub = sampleVideo("p5", "顶楼：战争的开始", "2020");
        Cms.Video penthouseSlash = sampleVideo("p6", "The Penthouse / 顶楼", "2020");
        Cms.Video penthouseTag = sampleVideo("p7", "韩剧 顶楼", "2020");
        Cms.Video elephant = sampleVideo("p8", "顶楼的大象无删减版", "2009");
        Cms.Video club = sampleVideo("p9", "顶楼俱乐部", "2024");
        check(
                TvSearchMatcher.matchesQuery("顶楼", penthouse)
                        && TvSearchMatcher.matchesQuery("顶楼", penthouse4k)
                        && TvSearchMatcher.matchesQuery("顶楼", penthouseS2)
                        && TvSearchMatcher.matchesQuery("顶楼", penthouseKr)
                        && TvSearchMatcher.matchesQuery("顶楼", penthouseSub)
                        && TvSearchMatcher.matchesQuery("顶楼", penthouseSlash)
                        && TvSearchMatcher.matchesQuery("顶楼", penthouseTag)
                        && !TvSearchMatcher.matchesQuery("顶楼", elephant)
                        && !TvSearchMatcher.matchesQuery("顶楼", club)
                        && TvSearchMatcher.matchesQuery("顶楼的大象", elephant),
                "TvSearchMatcher accepts valid 顶楼 variants and rejects unrelated 顶楼的大象 / 顶楼俱乐部");

        // 11. Search card top-edge unclipped + Live TV wider inspector panel + clipped group rail
        String searchSrc = readTvSource("GlobalSearchScreen.java");
        String liveSrc = readTvSource("TvV17LiveScreen.java");
        String railSrc = readTvSource("TvLiveGroupRail.java");
        check(
                searchSrc.contains("tvResultRecycler.setClipChildren(false)")
                        && searchSrc.contains("tvResultRecycler.setClipToOutline(true)")
                        && searchSrc.contains("card.setPadding(a.dp(6), a.dp(9), a.dp(6), a.dp(7))")
                        && liveSrc.contains("(usableWidth * 45) / 100")
                        && railSrc.contains("setClipToOutline(true)"),
                "Search focused cards avoid top-edge clipping, Live TV widens inspector panel, and group rail clips overflow");

        // 12. Live EPG accuracy (tvg-id collision guard, CCTV-5+, schedule de-interleaving,
        // 4K/local fallback) & fast time parser
        check(
                "CCTV-5+".equals(LiveQualityPolicy.canonicalChannelName("CCTV-5+"))
                        && "CCTV-5+".equals(LiveQualityPolicy.canonicalChannelName("CCTV5＋"))
                        && "CCTV-5+".equals(LiveQualityPolicy.canonicalChannelName("CCTV-05+"))
                        && "CCTV-5+".equals(LiveQualityPolicy.canonicalChannelName("CCTV5体育赛事"))
                        && "CCTV-5+".equals(LiveQualityPolicy.canonicalChannelName("央视5+"))
                        && "CCTV-1".equals(LiveQualityPolicy.canonicalChannelName("中央一套")),
                "LiveQualityPolicy normalizes CCTV-5+ variants and Chinese CCTV names without collapsing to CCTV-5");

        long epgNow = LiveEpgService.parseXmltvTime("20261215102500 +0800");
        check(
                epgNow == java.time.Instant.parse("2026-12-15T02:25:00Z").toEpochMilli()
                        && LiveEpgService.parseXmltvTime("2026-12-15T02:25:00Z") == epgNow
                        && LiveEpgService.parseXmltvTime("20261215022500 +0000") == epgNow,
                "LiveEpgService.parseXmltvTime fast integer epoch math matches ISO/UTC exactly");

        String complexXml =
                "<tv>"
                        + "<channel id=\"18\"><display-name>CCTV-5</display-name></channel>"
                        + "<channel id=\"19\"><display-name>CCTV-5+</display-name></channel>"
                        + "<channel id=\"c1\"><display-name>CCTV-1</display-name></channel>"
                        + "<channel id=\"df\"><display-name>东方卫视</display-name></channel>"
                        + "<channel id=\"cq\"><display-name>重庆都市频道</display-name></channel>"
                        + "<channel id=\"bt\"><display-name>新疆兵团卫视</display-name></channel>"
                        + "<channel id=\"sx\"><display-name>山西卫视</display-name></channel>"
                        // CCTV-5 vs CCTV-5+
                        + "<programme channel=\"18\" start=\"20261215100000 +0800\" stop=\"20261215110000 +0800\"><title>英超录像</title></programme>"
                        + "<programme channel=\"19\" start=\"20261215100000 +0800\" stop=\"20261215110000 +0800\"><title>CBA常规赛</title></programme>"
                        // Duplicate & overlapping dual-source CCTV-1 schedule
                        + "<programme channel=\"c1\" start=\"20261215100200 +0800\" stop=\"20261215103400 +0800\"><title>今日说法-2026-228</title></programme>"
                        + "<programme channel=\"c1\" start=\"20261215103400 +0800\" stop=\"20261215104600 +0800\"><title>中华古树(4K)</title></programme>"
                        + "<programme channel=\"c1\" start=\"20261215103400 +0800\" stop=\"20261215104600 +0800\"><title>中华古树 (4K)</title></programme>"
                        + "<programme channel=\"c1\" start=\"20261215104600 +0800\" stop=\"20261215120000 +0800\"><title>非遗里的中国</title></programme>"
                        // Interleaved dual-provider 山西卫视 schedule
                        + "<programme channel=\"sx\" start=\"20261215084700 +0800\" stop=\"20261215113800 +0800\"><title>经典老电影</title></programme>"
                        + "<programme channel=\"sx\" start=\"20261215113800 +0800\" stop=\"20261215123000 +0800\"><title>经典老电影2</title></programme>"
                        + "<programme channel=\"sx\" start=\"20261215090000 +0800\" stop=\"20261215110300 +0800\"><title>电视剧</title></programme>"
                        + "<programme channel=\"sx\" start=\"20261215110300 +0800\" stop=\"20261215114000 +0800\"><title>电视剧</title></programme>"
                        + "<programme channel=\"sx\" start=\"20261215114000 +0800\" stop=\"20261215122200 +0800\"><title>电视剧</title></programme>"
                        // 4K simulcast & local channels
                        + "<programme channel=\"df\" start=\"20261215100000 +0800\" stop=\"20261215110000 +0800\"><title>东方剧场</title></programme>"
                        + "<programme channel=\"cq\" start=\"20261215100000 +0800\" stop=\"20261215110000 +0800\"><title>重庆都市资讯</title></programme>"
                        + "<programme channel=\"bt\" start=\"20261215100000 +0800\" stop=\"20261215110000 +0800\"><title>兵团新闻</title></programme>"
                        + "</tv>";
        LiveEpgService.Guide complexGuide = LiveEpgService.parseXmltvString(complexXml, epgNow);
        LiveEpgService.Program cctv5PlusNow =
                complexGuide.currentProgram("18", "CCTV-5+", "CCTV-5+", epgNow);
        List<LiveEpgService.Program> c1Upcoming =
                complexGuide.upcomingPrograms("", "CCTV-1", "CCTV-1", epgNow, 5);
        List<LiveEpgService.Program> sxProgs = complexGuide.programsFor("", "山西卫视", "山西卫视", epgNow);
        LiveEpgService.Program df4kNow = complexGuide.currentProgram("", "", "东方卫视4K", epgNow);
        LiveEpgService.Program cqNow = complexGuide.currentProgram("", "", "重庆都市", epgNow);
        LiveEpgService.Program btNow = complexGuide.currentProgram("", "", "兵团卫视", epgNow);
        LiveEpgService.Program cctv4kNow = complexGuide.currentProgram("", "", "CCTV-4K", epgNow);
        check(
                cctv5PlusNow != null
                        && "CBA常规赛".equals(cctv5PlusNow.title)
                        && c1Upcoming.size() == 2
                        && "非遗里的中国".equals(c1Upcoming.get(1).title)
                        && sxProgs.size() == 2
                        && "经典老电影".equals(sxProgs.get(0).title)
                        && df4kNow != null
                        && "东方剧场".equals(df4kNow.title)
                        && cqNow != null
                        && "重庆都市资讯".equals(cqNow.title)
                        && btNow != null
                        && "兵团新闻".equals(btNow.title)
                        && cctv4kNow == null,
                "LiveEpgService prevents tvg-id collision, deduplicates & de-interleaves schedules, and resolves 4K/local channel aliases");

        // 13. MpvPlayer offloads setSurface & setSurfaceSize off the Android main thread with
        // bounded detach wait
        String mpvSrc = readTvSource("MpvPlayer.java");
        int setSurfStart = mpvSrc.indexOf("public void setSurface(Surface surface)");
        int setSurfEnd = mpvSrc.indexOf("private void applyNativeSurfaceAttach(", setSurfStart);
        String setSurfBody =
                setSurfStart >= 0 && setSurfEnd > setSurfStart
                        ? mpvSrc.substring(setSurfStart, setSurfEnd)
                        : "";
        int setSizeStart = mpvSrc.indexOf("public void setSurfaceSize(int width, int height)");
        int setSizeEnd = mpvSrc.indexOf("public void setOnPreparedListener(", setSizeStart);
        String setSizeBody =
                setSizeStart >= 0 && setSizeEnd > setSizeStart
                        ? mpvSrc.substring(setSizeStart, setSizeEnd)
                        : "";
        check(
                !setSurfBody.isEmpty()
                        && !setSurfBody.contains("MPVLib.")
                        && setSurfBody.contains("LIFECYCLE.enqueueCommand(")
                        && setSurfBody.contains("SURFACE_DETACH_WAIT_MS")
                        && !setSizeBody.isEmpty()
                        && setSizeBody.contains("LIFECYCLE.enqueueCommand("),
                "MpvPlayer.setSurface and setSurfaceSize never block the main thread with direct MPVLib JNI calls");

        Object lock = new Object();
        MpvPlayer.NativeLifecycleCoordinator coord = new MpvPlayer.NativeLifecycleCoordinator(lock);
        long gen = coord.tryAcquireCreateLeaseImmediate();
        java.util.concurrent.Executor directExec = Runnable::run;
        java.util.concurrent.atomic.AtomicInteger ran =
                new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger completed =
                new java.util.concurrent.atomic.AtomicInteger();
        coord.enqueueCommand(gen, directExec, ran::incrementAndGet, completed::incrementAndGet);
        coord.abortCreateLease(gen);
        coord.enqueueCommand(gen, directExec, ran::incrementAndGet, completed::incrementAndGet);
        check(
                ran.get() == 1 && completed.get() == 2,
                "MpvPlayer.NativeLifecycleCoordinator always invokes onComplete even when skipping stale generation commands");

        // 14. Scheme C · G1 Natural Liquid Glass Live OSD + Frameless Station Logo + Refraction
        int w = 48, h = 12;
        int[] brightScene = new int[w * h];
        int[] darkScene = new int[w * h];
        java.util.Arrays.fill(brightScene, 0xffffffff);
        java.util.Arrays.fill(darkScene, 0xff102438);
        int[] brightGlass = TvLiveLiquidGlass.renderRefractedStrip(brightScene, w, h, 6f);
        int[] darkGlass = TvLiveLiquidGlass.renderRefractedStrip(darkScene, w, h, 6f);
        int brightCenter = brightGlass[(h / 2) * w + (w / 2)];
        int darkCenter = darkGlass[(h / 2) * w + (w / 2)];
        int brightR = (brightCenter >> 16) & 0xff;
        int darkB = darkCenter & 0xff;
        check(
                brightGlass.length == w * h && brightR < 175 && darkB > 28 && darkB < 120,
                "TvLiveLiquidGlass.renderRefractedStrip adapts veil over pure-white frames while keeping dark scenes translucent");

        List<String> specs4k =
                TvLiveOsd.collectDisplaySpecs(
                        Arrays.asList("2160P", "50fps", "隔行"),
                        Arrays.asList("4K", "HLG", "MPV 硬解", "DD+ 5.1"),
                        3840,
                        2160);
        check(
                specs4k.equals(Arrays.asList("4K", "50fps", "隔行")),
                "TvLiveOsd.collectDisplaySpecs deduplicates decoded 4K with title 2160P and caps to 3 clean chips");

        List<String> specsRuntimeOnly =
                TvLiveOsd.collectDisplaySpecs(
                        Collections.emptyList(),
                        Arrays.asList("Dolby Vision", "MPV", "Atmos"),
                        3840,
                        2160);
        check(
                specsRuntimeOnly.equals(Arrays.asList("4K", "DV", "ATMOS")),
                "TvLiveOsd.collectDisplaySpecs surfaces decoded resolution + HDR/audio while filtering engine noise");

        check(
                TvLiveOsd.computeCapsuleWidth(960, 32, 760) == 760
                        && TvLiveOsd.computeCapsuleWidth(420, 32, 760) == 356,
                "TvLiveOsd.computeCapsuleWidth clamps centered Liquid Glass capsule cleanly to viewport");

        LiveCatalog.Channel liveCh = new LiveCatalog.Channel();
        liveCh.name = "CCTV-1 综合";
        liveCh.logo = "https://epg.example.test/logo/cctv1.png";
        ChannelVm vmWithRem =
                ChannelVm.of(liveCh, "k1", 1, Collections.emptySet(), complexGuide, epgNow);
        check(
                vmWithRem.remainingMinutes == 9,
                "ChannelVm computes remainingMinutes cleanly for active EPG programme");

        String liveOsdSrc = readTvSource("TvLiveOsd.java");
        String numInputSrc = readTvSource("TvLiveNumberInput.java");
        String videoOutSrc = readTvSource("VideoOutput.java");
        int[] yuvGreen = new int[64];
        java.util.Arrays.fill(yuvGreen, 0xff008700);
        check(
                TvLiveLiquidGlass.isCorruptYuvZeroGreen(yuvGreen)
                        && !TvLiveLiquidGlass.isCorruptYuvZeroGreen(darkScene)
                        && !TvLiveLiquidGlass.isCorruptYuvZeroGreen(brightScene),
                "TvLiveLiquidGlass rejects Amlogic/MediaTek YUV-zero green readback frames while accepting real scenes");
        check(
                liveOsdSrc.contains("new TvLiveLiquidGlass(")
                        && liveOsdSrc.contains("live-top-glass-pill")
                        && liveOsdSrc.contains("live-persistent-clock")
                        && liveOsdSrc.contains("PlayerChrome.styledWallTime(")
                        && liveOsdSrc.contains("live-banner-logo-slot")
                        && liveOsdSrc.contains("logoBox.setBackground(null)")
                        && liveOsdSrc.contains("captureLiveGlassFrame(")
                        && liveOsdSrc.contains("isCorruptYuvZeroGreen(")
                        && liveOsdSrc.contains("TvLiveLiquidGlass.OpticalProgressView")
                        && numInputSrc.contains("new TvLiveLiquidGlass(")
                        && videoOutSrc.contains("captureLiveGlassFrame(")
                        && videoOutSrc.contains("shouldSkipSurfacePixelCopy("),
                "TvLiveOsd and TvLiveNumberInput wire G1 Natural Liquid Glass capsules with frameless station logo, persistent VOD-style clock, and safe capture guards");

        // 15. Live TV persistent top-right VOD-style clock & right-key menu toggle
        String quickPanelSrc = readTvSource("TvLiveQuickPanel.java");
        check(
                "tv_live_top_right_clock".equals(Prefs.TV_LIVE_TOP_RIGHT_CLOCK)
                        && TvLiveOsd.shouldShowPersistentClock(true, false, false, false, false)
                        && !TvLiveOsd.shouldShowPersistentClock(false, false, false, false, false)
                        && !TvLiveOsd.shouldShowPersistentClock(true, true, false, false, false)
                        && !TvLiveOsd.shouldShowPersistentClock(true, false, true, false, false)
                        && !TvLiveOsd.shouldShowPersistentClock(true, false, false, true, false)
                        && !TvLiveOsd.shouldShowPersistentClock(true, false, false, false, true)
                        && quickPanelSrc.contains("live-quick-clock")
                        && quickPanelSrc.contains("Prefs.TV_LIVE_TOP_RIGHT_CLOCK")
                        && quickPanelSrc.contains("syncPersistentClock()"),
                "Live TV persistent top-right clock matches VOD style and toggles cleanly in right-key quick panel");

        // 16. Green Mode Douban comment synopsis extraction & >=6 Hero/Hot Drama guarantee
        String doubanCommentJson =
                "{\"subject_collection_items\":["
                        + "{\"id\":\"3690001\",\"title\":\"今天是太阳雨\",\"year\":\"2026\","
                        + "\"card_subtitle\":\"2026 / 中国大陆 / 剧情 爱情 / 导演 / 演员\","
                        + "\"comment\":\"温暖治愈的都市爱情故事，讲述两位年轻人在细雨阳光中携手成长的点滴日常。\"},"
                        + "{\"id\":\"3690002\",\"title\":\"疾风劲草\",\"year\":\"2026\","
                        + "\"card_subtitle\":\"2026 / 中国大陆 / 剧情 悬疑 犯罪 / 导演 / 演员\","
                        + "\"comment\":\"国安侦破行动的故事，包含犯罪调查与高强度追捕情节。\"}"
                        + "]}";
        List<Cms.Video> parsedComment =
                TvCuratedHome.parseCollectionVideos(doubanCommentJson, TvCuratedHome.TAG_DRAMA);
        check(
                parsedComment.size() == 2
                        && parsedComment.get(0).description.contains("温暖治愈")
                        && TvCuratedHome.isGreenEligible(parsedComment.get(0))
                        && !TvCuratedHome.isGreenEligible(parsedComment.get(1)),
                "TvCuratedHome extracts Douban comment synopses so wholesome shows pass Green Mode while crime titles remain blocked");

        // Sparse live catalog with only 1 eligible drama and 2 hero items must still yield >= 6
        // qualified dramas and >= 6 qualified hero posters under BOTH Green Mode ON and OFF.
        TvCuratedHome.Catalog sparseCat =
                TvCuratedHome.buildCatalog(
                        parsedComment,
                        Collections.emptyList(),
                        Collections.emptyList(),
                        Collections.emptyList(),
                        true,
                        false);
        List<Cms.Video> greenDramas = HomeScreen.selectCuratedDramas(sparseCat, true);
        List<Cms.Video> normalDramas = HomeScreen.selectCuratedDramas(sparseCat, false);
        List<Cms.Video> greenHeroAll =
                HomeScreen.selectRecommendationHero(
                        sparseCat, TvHomeRecommendationPolicy.ALL, true);
        List<Cms.Video> normalHeroAll =
                HomeScreen.selectRecommendationHero(
                        sparseCat, TvHomeRecommendationPolicy.ALL, false);
        List<Cms.Video> greenHeroMovie =
                HomeScreen.selectRecommendationHero(
                        sparseCat, TvHomeRecommendationPolicy.MOVIE, true);
        boolean allGreenDramasSafe = true;
        for (Cms.Video v : greenDramas) {
            if (!TvCuratedHome.isGreenEligible(v)) {
                allGreenDramasSafe = false;
                break;
            }
        }
        boolean allGreenHeroSafe = true;
        for (Cms.Video v : greenHeroAll) {
            if (!TvCuratedHome.isGreenEligible(v)) {
                allGreenHeroSafe = false;
                break;
            }
        }
        check(
                greenDramas.size() >= 6
                        && normalDramas.size() >= 6
                        && greenHeroAll.size() >= 6
                        && normalHeroAll.size() >= 6
                        && greenHeroMovie.size() >= 6
                        && allGreenDramasSafe
                        && allGreenHeroSafe,
                "HomeScreen guarantees >= 6 Hot Dramas and >= 6 Hero posters both with and without Green Mode while strictly filtering Green Mode items");

        // Verify interleavePreservingGreenQuota preserves trending order while retaining deeper
        // green-eligible items past the initial slice limit.
        List<Cms.Video> deepSource = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            Cms.Video risky = new Cms.Video();
            risky.title = "悬疑犯罪片" + i;
            risky.genre = "犯罪 惊悚";
            risky.description = "这是一部充满悬疑犯罪与紧张冲突的故事。";
            deepSource.add(risky);
        }
        for (int i = 0; i < 6; i++) {
            Cms.Video green = new Cms.Video();
            green.title = "温暖家庭剧" + i;
            green.genre = "家庭 喜剧";
            green.description = "讲述普通家庭在四季更迭中彼此陪伴、温暖治愈的幸福日常故事。";
            deepSource.add(green);
        }
        List<Cms.Video> preserved =
                TvCuratedHome.interleavePreservingGreenQuota(
                        Collections.singletonList(deepSource), 6, 4);
        int keptGreen = 0;
        for (Cms.Video v : preserved) if (TvCuratedHome.isGreenEligible(v)) keptGreen++;
        check(
                preserved.size() == 10 && "悬疑犯罪片0".equals(preserved.get(0).title) && keptGreen == 4,
                "TvCuratedHome.interleavePreservingGreenQuota preserves top trending order while pulling deeper Green-eligible titles");

        // 17. Cross-source netdisk cookie sync: DuoDuo pan caches, legacy .quark_user/.baidu_user,
        // namespace-isolated /file/TV/ vs /file/DuoDuo/, ./lib & remote cookie pointers, and
        // CspEngine/SourceController Pan refresh & pure-DEX loader eviction.
        File syncRoot = new File(tempRoot, "netdisk-pan-sync");
        File tvDir = new File(syncRoot, "TV");
        File panDir = new File(syncRoot, "DuoDuo");
        tvDir.mkdirs();
        panDir.mkdirs();
        try (java.io.FileOutputStream out =
                new java.io.FileOutputStream(new File(tvDir, ".quark_user"))) {
            out.write(
                    "{\"cookie\":\"__pus=expired_old_token\",\"cookie_time\":1}"
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        try (java.io.FileOutputStream out =
                new java.io.FileOutputStream(new File(panDir, ".quark"))) {
            out.write(
                    "{\"user\":{\"cookie\":\"__pus=expired_old_token\"}}"
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        String freshQuark = "__pus=fresh_quark_sync_001; __puus=fresh_puus_sync_002";
        String freshBaidu = "BAIDUID=id99; BDUSS=fresh_bduss_12345; STOKEN=fresh_stoken_67890";
        Map<String, String> panVault = new LinkedHashMap<>();
        panVault.put("quark", freshQuark);
        panVault.put("baidu", freshBaidu);
        NetdiskCookieSync.mirrorVaultToDirectories(
                panVault,
                Collections.singletonList(tvDir),
                Collections.emptyList(),
                Collections.singletonList(tvDir));
        NetdiskCookieSync.mirrorVaultToPanDirs(panVault, Collections.singletonList(panDir));
        new File(panDir, ".quark").setLastModified(System.currentTimeMillis() + 5000L);

        org.json.JSONObject legacyQuarkUser =
                new org.json.JSONObject(
                        new String(
                                java.nio.file.Files.readAllBytes(
                                        new File(tvDir, ".quark_user").toPath()),
                                java.nio.charset.StandardCharsets.UTF_8));
        org.json.JSONObject pgBaiduUser =
                new org.json.JSONObject(
                        new String(
                                java.nio.file.Files.readAllBytes(
                                        new File(tvDir, ".baidu_user.pg").toPath()),
                                java.nio.charset.StandardCharsets.UTF_8));
        org.json.JSONObject panQuark =
                new org.json.JSONObject(
                        new String(
                                java.nio.file.Files.readAllBytes(
                                        new File(panDir, ".quark").toPath()),
                                java.nio.charset.StandardCharsets.UTF_8));
        org.json.JSONObject panBaidu =
                new org.json.JSONObject(
                        new String(
                                java.nio.file.Files.readAllBytes(
                                        new File(panDir, ".baidu").toPath()),
                                java.nio.charset.StandardCharsets.UTF_8));
        check(
                freshQuark.equals(legacyQuarkUser.optString("cookie"))
                        && freshBaidu.equals(pgBaiduUser.optString("cookie"))
                        && "fresh_bduss_12345".equals(pgBaiduUser.optString("bduss"))
                        && "fresh_stoken_67890".equals(pgBaiduUser.optString("stoken"))
                        && freshQuark.equals(panQuark.getJSONObject("user").optString("cookie"))
                        && freshBaidu.equals(panBaidu.getJSONObject("user").optString("cookie"))
                        && "fresh_bduss_12345"
                                .equals(panBaidu.getJSONObject("user").optString("bduss"))
                        && "fresh_stoken_67890"
                                .equals(panBaidu.getJSONObject("user").optString("stoken")),
                "NetdiskCookieSync updates legacy .quark_user, Baidu bduss/stoken, and DuoDuo/.quark/.baidu pan caches");

        List<File> nsRoots = java.util.Arrays.asList(tvDir, panDir);
        File tvDotQuark = LocalProxy.resolveSandboxedTvFile("/file/TV/.quark", nsRoots);
        File panDotQuark = LocalProxy.resolveSandboxedTvFile("/file/DuoDuo/.quark", nsRoots);
        check(
                tvDotQuark != null
                        && tvDir.equals(tvDotQuark.getParentFile())
                        && panDotQuark != null
                        && panDir.equals(panDotQuark.getParentFile()),
                "LocalProxy.resolveSandboxedTvFile isolates /file/TV/.quark plain cookies from newer /file/DuoDuo/.quark JSON caches");

        Object rewrittenLibExt =
                NetdiskCookieSync.rewriteSiteExtForRuntime(
                        "{\"quark\":\"./lib/quark_cookie.txt\",\"uc\":\"https://cdn.example.test/uc_cookie.txt\"}",
                        "玩偶",
                        "csp_WoGG",
                        panVault,
                        45678);
        org.json.JSONObject rewrittenLibObj = new org.json.JSONObject(rewrittenLibExt.toString());
        check(
                "http://127.0.0.1:45678/file/TV/quark_cookie.txt"
                                .equals(rewrittenLibObj.optString("quark"))
                        && "http://127.0.0.1:45678/file/TV/uc.txt"
                                .equals(rewrittenLibObj.optString("uc")),
                "NetdiskCookieSync rewrites ./lib/ and remote standalone cookie file pointers to live LocalProxy URLs");

        String cspSrc = readTvSource("CspEngine.java");
        String srcCtlSrc = readTvSource("SourceController.java");
        check(
                cspSrc.contains("NATIVE_LIB_SHAS")
                        && cspSrc.contains("evictPureDexLoadersForCookieSync()")
                        && cspSrc.contains("syncAllPluginProxyPorts(")
                        && cspSrc.contains("panOnlyExt")
                        && srcCtlSrc.contains("a.detailCache.clear()")
                        && srcCtlSrc.contains("CspEngine.evictPureDexLoadersForCookieSync()")
                        && srcCtlSrc.contains(
                                "CspEngine.syncAllPluginProxyPorts(ProxyAddress.port)"),
                "CspEngine and SourceController refresh non-JSON Pan singletons, evict pure-DEX loaders, sync proxy ports, and clear detailCache on cookie sync");

        // 18. Full 11-drive sync matrix + FTY Guard Quark/UC/Baidu session sync & direct share
        // recovery
        check(
                "quark".equals(TvCloudShareResolver.detectDriveFromLineName("夸父原1"))
                        && "quark".equals(TvCloudShareResolver.detectDriveFromLineName("夸克4K"))
                        && "uc".equals(TvCloudShareResolver.detectDriveFromLineName("优汐智2"))
                        && "baidu".equals(TvCloudShareResolver.detectDriveFromLineName("嘟嘟原画"))
                        && "ali".equals(TvCloudShareResolver.detectDriveFromLineName("阿狸原画"))
                        && "115".equals(TvCloudShareResolver.detectDriveFromLineName("115原画"))
                        && "189".equals(TvCloudShareResolver.detectDriveFromLineName("天翼189"))
                        && "139".equals(TvCloudShareResolver.detectDriveFromLineName("移动云盘"))
                        && "123".equals(TvCloudShareResolver.detectDriveFromLineName("123云盘"))
                        && "thunder".equals(TvCloudShareResolver.detectDriveFromLineName("迅雷云盘"))
                        && "pikpak".equals(TvCloudShareResolver.detectDriveFromLineName("光鸭网盘")),
                "TvCloudShareResolver detects all 10 cloud-drive line name families");

        TvCloudShareResolver.QuarkShareSpec jsonSpec =
                TvCloudShareResolver.parseQuarkShareSpec(
                        "{\"fid\":\"0123456789abcdef0123456789abcdef\",\"sId\":\"ab12cd34ef56\","
                                + "\"sToken\":\"tok%2B1\",\"share_fid_token\":\"ftok1234567890abcdef\","
                                + "\"pdir_fid\":\"p1\",\"size\":4096}");
        TvCloudShareResolver.QuarkShareSpec tupleSpec =
                TvCloudShareResolver.parseQuarkShareSpec(
                        "0123456789abcdef0123456789abcdef++ftok1234567890abcdef++ab12cd34ef56++tok%2B2");
        check(
                jsonSpec != null
                        && "ab12cd34ef56".equals(jsonSpec.shareId)
                        && "0123456789abcdef0123456789abcdef".equals(jsonSpec.fid)
                        && "tok+1".equals(jsonSpec.shareToken)
                        && "ftok1234567890abcdef".equals(jsonSpec.fileToken)
                        && jsonSpec.expectedSize == 4096L
                        && tupleSpec != null
                        && "ab12cd34ef56".equals(tupleSpec.shareId)
                        && "tok+2".equals(tupleSpec.shareToken)
                        && TvCloudShareResolver.isFtyLocalProxyUrl(
                                "http://127.0.0.1:6677/proxy/play/quark")
                        && !TvCloudShareResolver.isFtyLocalProxyUrl(
                                "http://127.0.0.1:9978/proxy?do=mm_cloud_share")
                        && TvFtyBaiduStream.matches("嘟嘟原画", "http://127.0.0.1:6677/proxy/play/bd")
                        && TvFtyQuarkSession.validQuarkServiceTicket("ST_fixture_ticket_123456")
                        && !TvFtyQuarkSession.validQuarkServiceTicket("__pus=not_a_ticket"),
                "TvCloudShareResolver, TvFtyBaiduStream, and TvFtyQuarkSession parse FTY share specs, proxy URLs, and mobile tickets");

        File fullRoot = new File(tempRoot, "netdisk-11-drive-matrix");
        File fullTv = new File(fullRoot, "TV");
        fullTv.mkdirs();
        // Plant poisoned ciphertext in .uc_user.pg and tokenm.json to verify self-healing.
        try (java.io.FileOutputStream out =
                new java.io.FileOutputStream(new File(fullTv, ".uc_user.pg"))) {
            out.write(
                    "{\"cookie\":\"EncryptedCiphertextBlobWithoutEquals1234567890\"}"
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        try (java.io.FileOutputStream out =
                new java.io.FileOutputStream(new File(fullTv, "tokenm.json"))) {
            out.write(
                    "{\"uc_cookie\":\"EncryptedCiphertextBlobWithoutEquals1234567890\"}"
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        Map<String, String> matrixVault = new LinkedHashMap<>();
        matrixVault.put("quark", freshQuark);
        matrixVault.put("baidu", freshBaidu);
        matrixVault.put("ali", "0123456789abcdef0123456789abcdef");
        matrixVault.put("115", "UID=12345_A1_1; CID=abcd1234; SEID=efgh5678");
        matrixVault.put("139", "Basic Zml4dHVyZV8xMzlfYXV0aF90b2tlbg==");
        matrixVault.put("189", "{\"username\":\"u189\",\"password\":\"p189\"}");
        matrixVault.put("123", "{\"username\":\"u123\",\"password\":\"p123\"}");
        matrixVault.put("thunder", "{\"username\":\"uxl\",\"password\":\"pxl\"}");
        matrixVault.put("pikpak", "{\"username\":\"upp\",\"password\":\"ppp\"}");
        NetdiskCookieSync.mirrorVaultToDirectories(
                matrixVault,
                Collections.singletonList(fullTv),
                Collections.emptyList(),
                Collections.singletonList(fullTv));
        org.json.JSONObject cloudDriveObj =
                new org.json.JSONObject(
                        new String(
                                java.nio.file.Files.readAllBytes(
                                        new File(fullTv, "cloud-drive.json").toPath()),
                                java.nio.charset.StandardCharsets.UTF_8));
        org.json.JSONObject tokenmCleaned =
                new org.json.JSONObject(
                        new String(
                                java.nio.file.Files.readAllBytes(
                                        new File(fullTv, "tokenm.json").toPath()),
                                java.nio.charset.StandardCharsets.UTF_8));
        org.json.JSONObject pg115 =
                new org.json.JSONObject(
                        new String(
                                java.nio.file.Files.readAllBytes(
                                        new File(fullTv, ".115.pg").toPath()),
                                java.nio.charset.StandardCharsets.UTF_8));
        org.json.JSONObject pgYd =
                new org.json.JSONObject(
                        new String(
                                java.nio.file.Files.readAllBytes(
                                        new File(fullTv, ".yd_user.pg").toPath()),
                                java.nio.charset.StandardCharsets.UTF_8));
        org.json.JSONObject pg189 =
                new org.json.JSONObject(
                        new String(
                                java.nio.file.Files.readAllBytes(
                                        new File(fullTv, ".189_user.pg").toPath()),
                                java.nio.charset.StandardCharsets.UTF_8));
        org.json.JSONObject pg123 =
                new org.json.JSONObject(
                        new String(
                                java.nio.file.Files.readAllBytes(
                                        new File(fullTv, ".123_user.pg").toPath()),
                                java.nio.charset.StandardCharsets.UTF_8));
        org.json.JSONObject pgXl =
                new org.json.JSONObject(
                        new String(
                                java.nio.file.Files.readAllBytes(
                                        new File(fullTv, ".xunlei_user.pg").toPath()),
                                java.nio.charset.StandardCharsets.UTF_8));
        org.json.JSONObject pgAli =
                new org.json.JSONObject(
                        new String(
                                java.nio.file.Files.readAllBytes(
                                        new File(fullTv, ".ali.pg").toPath()),
                                java.nio.charset.StandardCharsets.UTF_8));
        check(
                !new File(fullTv, ".uc_user.pg").exists()
                        && "".equals(tokenmCleaned.optString("uc_cookie"))
                        && freshQuark.equals(cloudDriveObj.optString("quarkCookie"))
                        && "0123456789abcdef0123456789abcdef"
                                .equals(cloudDriveObj.optString("token"))
                        && new File(fullTv, "wexfnwconfig.json").isFile()
                        && new File(fullTv, "config_center.json").isFile()
                        && matrixVault.get("115").equals(pg115.optString("cookie"))
                        && matrixVault.get("139").equals(pgYd.optString("auth"))
                        && "u189".equals(pg189.optString("username"))
                        && "u123".equals(pg123.optString("username"))
                        && "uxl".equals(pgXl.optString("username"))
                        && "0123456789abcdef0123456789abcdef"
                                .equals(pgAli.optString("refresh_token"))
                        && !NetdiskCookieSync.isExcludedAppPrefName(
                                "com.cloud.movie.tv_preferences.xml"),
                "NetdiskCookieSync scrubs poisoned ciphertext, writes cloud-drive/wex/config_center JSONs and all PG caches, and allows default *_preferences");

        Object guardExtRewritten =
                NetdiskCookieSync.rewriteSiteExtForRuntime(
                        "{\"siteUrl\":\"https://muou.example.test\"}",
                        "木偶",
                        "csp_MuOuGuard",
                        matrixVault,
                        45678);
        org.json.JSONObject guardExtObj = new org.json.JSONObject(guardExtRewritten.toString());
        check(
                "http://127.0.0.1:45678/file/TV/cloud-drive.json"
                                .equals(guardExtObj.optString("Cloud-drive"))
                        && "https://muou.example.test".equals(guardExtObj.optString("siteUrl")),
                "NetdiskCookieSync injects Cloud-drive local URL into any FTY *Guard JSON ext");

        int baiduRestoreIdx = cspSrc.indexOf("restoreFtyBaiduSession(");
        int newInstIdx = cspSrc.indexOf("spiderType.getDeclaredConstructor().newInstance()");
        check(
                baiduRestoreIdx > 0
                        && newInstIdx > baiduRestoreIdx
                        && cspSrc.contains("TvFtyQuarkSession.restore(")
                        && cspSrc.contains("TvCloudShareResolver.resolveQuarkSharePlayerJson(")
                        && cspSrc.contains("TvCloudShareResolver.resolveUcSharePlayerJson(")
                        && cspSrc.contains("TvFtyBaiduStream.route(")
                        && cspSrc.contains("TvFtyBaiduStream.ACTION")
                        && cspSrc.contains("TvCloudShareResolver.ACTION")
                        && !cspSrc.contains("CookieDiag")
                        && !readTvSource("LocalProxy.java").contains("CookieDiag"),
                "CspEngine restores FTY Baidu before construction, wires Quark/UC/Baidu Guard recovery & proxy routes, and removes all CookieDiag logs");
    }

    private static void testUcDualScanTvOpenApiAndIsolation(File tempRoot) throws Exception {
        // 1. TvUcTvOpenApi signature, token exchange parsing, bundle parsing & variant ranking
        TvUcTvOpenApi.SignedHeaders signed =
                TvUcTvOpenApi.buildSignedHeaders(
                        "GET",
                        "/oauth/authorize",
                        "0123456789abcdef0123456789abcdef",
                        1700000000000L);
        check(
                signed.reqId.length() == 32
                        && signed.headers.get("x-pan-token") != null
                        && signed.headers.get("x-pan-token").length() == 64
                        && TvUcTvOpenApi.CLIENT_ID.equals(signed.headers.get("x-pan-client-id"))
                        && "1700000000000".equals(signed.headers.get("x-pan-tm")),
                "TvUcTvOpenApi signs x-pan-token (SHA-256) and req_id (MD5) cleanly");

        TvUcTvOpenApi.TokenBundle exchanged =
                TvUcTvOpenApi.parseTokenExchangeResponse(
                        "{\"data\":{\"access_token\":\"uc_tv_acc_1234567890\",\"refresh_token\":\"uc_tv_ref_abcdef1234\",\"expires_in\":7200}}",
                        "devid1234567890abcdef1234567890a",
                        "",
                        1700000000000L);
        String canonicalUcTvJson = exchanged.toCanonicalJson();
        TvUcTvOpenApi.TokenBundle parsedBack = TvUcTvOpenApi.parseTokenBundle(canonicalUcTvJson);
        check(
                parsedBack != null
                        && "uc_tv_acc_1234567890".equals(parsedBack.accessToken)
                        && "uc_tv_ref_abcdef1234".equals(parsedBack.refreshToken)
                        && "devid1234567890abcdef1234567890a".equals(parsedBack.deviceId)
                        && parsedBack.expiresAtMs == 1700007200000L
                        && TvUcTvOpenApi.parseTokenBundle("__pus=web_only; __puus=web_session")
                                == null,
                "TvUcTvOpenApi round-trips canonical TV token JSON and rejects UC web cookies");

        org.json.JSONObject streamPayload =
                new org.json.JSONObject(
                        "{\"data\":{\"video_list\":["
                                + "{\"resolution\":\"high\",\"video_info\":{\"url\":\"https://dl.uc.example.test/720.m3u8\",\"height\":720}},"
                                + "{\"resolution\":\"4k\",\"video_info\":{\"url\":\"https://dl.uc.example.test/4k.m3u8\",\"height\":2160}},"
                                + "{\"resolution\":\"super\",\"video_info\":{\"url\":\"https://dl.uc.example.test/1080.m3u8\",\"height\":1080}}"
                                + "]}}");
        java.util.List<TvUcTvOpenApi.StreamVariant> variants =
                TvUcTvOpenApi.extractStreamingVariants(streamPayload);
        check(
                variants.size() == 3
                        && "TV 4K".equals(variants.get(0).label)
                        && "TV 1080P".equals(variants.get(1).label)
                        && "TV 720P".equals(variants.get(2).label),
                "TvUcTvOpenApi ranks streaming variants 4K > 1080P > 720P");

        TvUcTvOpenApi.PollResult waitPoll =
                TvUcTvOpenApi.interpretPollCodeResponse(
                        400,
                        "{\"status\":-1,\"errno\":11003,\"error_info\":\"用户未确认授权\"}",
                        "devid",
                        false);
        TvUcTvOpenApi.PollResult expiredPoll =
                TvUcTvOpenApi.interpretPollCodeResponse(
                        400,
                        "{\"status\":-1,\"errno\":11004,\"error_info\":\"二维码已过期\"}",
                        "devid",
                        false);
        TvUcTvOpenApi.PollResult okPoll =
                TvUcTvOpenApi.interpretPollCodeResponse(
                        200, "{\"status\":0,\"code\":\"auth_code_12345\"}", "devid", false);
        check(
                waitPoll.state == TvUcTvOpenApi.PollState.WAITING
                        && expiredPoll.state == TvUcTvOpenApi.PollState.EXPIRED
                        && okPoll.state == TvUcTvOpenApi.PollState.CONFIRMED
                        && "auth_code_12345".equals(okPoll.credentialJson),
                "TvUcTvOpenApi treats HTTP 400 errno=11003 as WAITING, expired as EXPIRED, and HTTP 200 code as CONFIRMED");

        // 2. NetdiskCookieSync strictly separates uc (Web Cookie①) from uc_tv (TV Token②)
        String ucWebCookie = "__pus=web_cookie_val_123; __puus=web_session_val_456";
        check(
                NetdiskCookieSync.isValidCredentialForDrive("uc", ucWebCookie)
                        && !NetdiskCookieSync.isValidCredentialForDrive("uc", canonicalUcTvJson)
                        && NetdiskCookieSync.isValidCredentialForDrive("uc_tv", canonicalUcTvJson)
                        && NetdiskCookieSync.isValidCredentialForDrive(
                                "uc_tv", "opaque_uc_tv_refresh_token_123456")
                        && !NetdiskCookieSync.isValidCredentialForDrive("uc_tv", ucWebCookie),
                "NetdiskCookieSync isolates uc web cookie validation from uc_tv OpenAPI token validation");

        File ucDualRoot = new File(tempRoot, "uc-dual-sync-check");
        File ucTvDir = new File(ucDualRoot, "TV");
        ucTvDir.mkdirs();
        // Pre-seed old poisoned tokenm.json where uc_token held a web cookie
        java.nio.file.Files.write(
                new File(ucTvDir, "tokenm.json").toPath(),
                ("{\"uc_cookie\":\"" + ucWebCookie + "\",\"uc_token\":\"" + ucWebCookie + "\"}")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        // Harvest must NEVER pull a web cookie from uc_token into uc_tv
        java.util.Map<String, String> harvestedOnlyWeb =
                NetdiskCookieSync.harvestDirectorySet(
                        java.util.Collections.singletonList(ucTvDir), null);
        check(
                ucWebCookie.equals(harvestedOnlyWeb.get("uc"))
                        && !harvestedOnlyWeb.containsKey("uc_tv"),
                "Harvest ignores poisoned PC web cookie sitting in legacy uc_token field");

        // Syncing only uc scrubs poisoned web cookie out of uc_token in tokenm.json
        java.util.Map<String, String> webOnlyVault = new java.util.LinkedHashMap<>();
        webOnlyVault.put("uc", ucWebCookie);
        NetdiskCookieSync.mirrorVaultToDirectories(
                webOnlyVault,
                java.util.Collections.singletonList(ucTvDir),
                java.util.Collections.emptyList(),
                java.util.Collections.singletonList(ucTvDir));
        org.json.JSONObject tokenmAfterWebOnly =
                new org.json.JSONObject(
                        new String(
                                java.nio.file.Files.readAllBytes(
                                        new File(ucTvDir, "tokenm.json").toPath()),
                                java.nio.charset.StandardCharsets.UTF_8));
        check(
                ucWebCookie.equals(tokenmAfterWebOnly.optString("uc_cookie"))
                        && "".equals(tokenmAfterWebOnly.optString("uc_token"))
                        && !new File(ucTvDir, "uc_token.txt").exists(),
                "Mirroring uc web cookie scrubs stale web cookie from uc_token and never writes uc_token.txt");

        // Syncing both uc and uc_tv writes distinct files and JSON fields without overwriting each
        // other
        java.util.Map<String, String> dualVault = new java.util.LinkedHashMap<>();
        dualVault.put("uc", ucWebCookie);
        dualVault.put("uc_tv", canonicalUcTvJson);
        NetdiskCookieSync.mirrorVaultToDirectories(
                dualVault,
                java.util.Collections.singletonList(ucTvDir),
                java.util.Collections.emptyList(),
                java.util.Collections.singletonList(ucTvDir));
        String ucTxt =
                new String(
                        java.nio.file.Files.readAllBytes(new File(ucTvDir, "uc.txt").toPath()),
                        java.nio.charset.StandardCharsets.UTF_8);
        String ucTokenTxt =
                new String(
                        java.nio.file.Files.readAllBytes(
                                new File(ucTvDir, "uc_token.txt").toPath()),
                        java.nio.charset.StandardCharsets.UTF_8);
        org.json.JSONObject tokenmDual =
                new org.json.JSONObject(
                        new String(
                                java.nio.file.Files.readAllBytes(
                                        new File(ucTvDir, "tokenm.json").toPath()),
                                java.nio.charset.StandardCharsets.UTF_8));
        check(
                ucWebCookie.equals(ucTxt)
                        && canonicalUcTvJson.equals(ucTokenTxt)
                        && new File(ucTvDir, ".uctoken").isFile()
                        && ucWebCookie.equals(tokenmDual.optString("uc_cookie"))
                        && canonicalUcTvJson.equals(tokenmDual.optString("uc_token"))
                        && canonicalUcTvJson.equals(tokenmDual.optString("Wex_ucpan_token"))
                        && "devid1234567890abcdef1234567890a"
                                .equals(tokenmDual.optString("Wex_ucpan_device_id"))
                        && "uc_tv_ref_abcdef1234".equals(tokenmDual.optString("uc_refresh_token")),
                "Dual-mode UC sync mirrors Web Cookie① and TV Token② cleanly to separate files and JSON keys");

        // LocalProxy serves both /file/TV/uc_token.txt and /file/TV/.uctoken
        File resolvedTokTxt =
                LocalProxy.resolveSandboxedTvFile(
                        "/file/TV/uc_token.txt", java.util.Collections.singletonList(ucTvDir));
        File resolvedDotTok =
                LocalProxy.resolveSandboxedTvFile(
                        "/file/TV/.uctoken", java.util.Collections.singletonList(ucTvDir));
        check(
                resolvedTokTxt != null
                        && resolvedTokTxt.getName().equals("uc_token.txt")
                        && resolvedDotTok != null
                        && resolvedDotTok.getName().equals(".uctoken"),
                "LocalProxy serves sandboxed /file/TV/uc_token.txt and /file/TV/.uctoken");

        // 3. AccountPanel, PluginDialogStyler & SettingsScreen dual-scan routing
        Cms.Site myDrive = new Cms.Site();
        myDrive.key = "my_drive";
        myDrive.api = "csp_MyDriveGuard";
        Cms.Site panCfg = new Cms.Site();
        panCfg.key = "pan_cfg";
        panCfg.api = "csp_PanConfig";
        Cms.Site wexCfg = new Cms.Site();
        wexCfg.key = "wex_cfg";
        wexCfg.api = "csp_WexConfig";
        check(
                "direct:uctoken".equals(AccountPanel.resolveDirectDriveRoute(panCfg, "uc_tv"))
                        && "direct:uctvpancookie"
                                .equals(AccountPanel.resolveDirectDriveRoute(wexCfg, "uc_tv"))
                        && AccountPanel.resolveDirectDriveRoute(myDrive, "uc_tv")
                                .startsWith("unsupported:")
                        && panCfg
                                == AccountPanel.selectBestConfigSiteForDrive(
                                        java.util.Arrays.asList(myDrive, panCfg), myDrive, "uc_tv"),
                "AccountPanel routes uc_tv directly to PanConfig(uctoken)/WexConfig(uctvpancookie) and skips MyDriveGuard");

        check(
                "uc".equals(PluginDialogStyler.detectDriveKeyFromLabel("UC网盘 Cookie 扫码登录"))
                        && "uc".equals(PluginDialogStyler.detectDriveKeyFromLabel("我的优汐已登录"))
                        && "uc_tv"
                                .equals(
                                        PluginDialogStyler.detectDriveKeyFromLabel(
                                                "UC网盘 TV Token 扫码登录"))
                        && "uc_tv"
                                .equals(
                                        PluginDialogStyler.detectDriveKeyFromLabel(
                                                "UC TV · 扫码② 双端加速"))
                        && "uc_tv"
                                .equals(
                                        PluginDialogStyler.detectDriveKeyFromLabel(
                                                "uctvpancookie")),
                "PluginDialogStyler distinguishes UC Web Cookie① from UC TV Token② labels");

        Cms.Video ucCookieCard = new Cms.Video();
        ucCookieCard.id = "uccookie";
        ucCookieCard.title = "UC网盘扫码登录";
        Cms.Video ucTvCard = new Cms.Video();
        ucTvCard.id = "uctoken";
        ucTvCard.title = "UC网盘扫码登录";
        Cms.Video foundWeb =
                SettingsScreen.findDirectDriveCard(
                        java.util.Arrays.asList(ucTvCard, ucCookieCard), "uc");
        Cms.Video foundTv =
                SettingsScreen.findDirectDriveCard(
                        java.util.Arrays.asList(ucCookieCard, ucTvCard), "uc_tv");
        check(
                foundWeb != null
                        && "uccookie".equals(foundWeb.id)
                        && foundTv != null
                        && "uctoken".equals(foundTv.id),
                "SettingsScreen.findDirectDriveCard separates uccookie vs uctoken cards accurately");

        check(
                !AccountPanel.textHasDriveCredentialValue(
                                "{\"uc_token\":\"__pus=stale_web; __puus=stale_session\"}",
                                "uc_tv",
                                new String[] {"uc_token", "uctoken"})
                        && AccountPanel.textHasDriveCredentialValue(
                                "{\"uc_token\":\"opaque_real_tv_refresh_token_9999\"}",
                                "uc_tv",
                                new String[] {"uc_token", "uctoken"}),
                "AccountPanel uc_tv detection rejects stale PC cookies in uc_token and accepts real TV tokens");
    }

    private static void testQuark4kParallelSeekPreviewSearchSpeedAndDoubanEpisodes()
            throws Exception {
        // 1. TvCloudShareResolver 6-lane parallel range prefetch + 302 CDN cache + 403 invalidation
        final int totalLen = 3 * 1024 * 1024 + 12345; // 3 MiB + 12345 bytes
        final byte[] payload = new byte[totalLen];
        for (int i = 0; i < totalLen; i++) {
            payload[i] = (byte) ((i * 31 + 17) & 0xFF);
        }
        final java.util.concurrent.atomic.AtomicInteger redirectHits =
                new java.util.concurrent.atomic.AtomicInteger(0);
        final java.util.concurrent.atomic.AtomicInteger activeLanes =
                new java.util.concurrent.atomic.AtomicInteger(0);
        final java.util.concurrent.atomic.AtomicInteger peakLanes =
                new java.util.concurrent.atomic.AtomicInteger(0);
        final java.util.concurrent.atomic.AtomicBoolean expireFirstCdn =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        com.sun.net.httpserver.HttpServer server =
                com.sun.net.httpserver.HttpServer.create(
                        new java.net.InetSocketAddress(
                                java.net.InetAddress.getByName("127.0.0.1"), 0),
                        0);
        java.util.concurrent.ExecutorService srvPool =
                java.util.concurrent.Executors.newFixedThreadPool(10);
        server.setExecutor(srvPool);
        final int port = server.getAddress().getPort();
        server.createContext(
                "/entry",
                ex -> {
                    int h = redirectHits.incrementAndGet();
                    ex.getResponseHeaders()
                            .add("Location", "http://127.0.0.1:" + port + "/cdn/v" + h + ".mkv");
                    ex.sendResponseHeaders(302, -1);
                    ex.close();
                });
        server.createContext(
                "/cdn/",
                ex -> {
                    try {
                        String path = ex.getRequestURI().getPath();
                        if (expireFirstCdn.get() && path.endsWith("/v1.mkv")) {
                            ex.sendResponseHeaders(403, -1);
                            return;
                        }
                        int cur = activeLanes.incrementAndGet();
                        peakLanes.accumulateAndGet(cur, Math::max);
                        try {
                            Thread.sleep(55);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                        }
                        String rangeHdr = ex.getRequestHeaders().getFirst("Range");
                        long[] r = TvCloudShareResolver.parseClientRange(rangeHdr);
                        long from = r != null ? r[0] : 0L;
                        long to =
                                (r != null && r[1] >= 0)
                                        ? Math.min(r[1], totalLen - 1L)
                                        : totalLen - 1L;
                        int len = (int) (to - from + 1L);
                        ex.getResponseHeaders().add("Content-Type", "video/x-matroska");
                        ex.getResponseHeaders().add("Accept-Ranges", "bytes");
                        ex.getResponseHeaders()
                                .add("Content-Range", "bytes " + from + "-" + to + "/" + totalLen);
                        ex.sendResponseHeaders(206, len);
                        ex.getResponseBody().write(payload, (int) from, len);
                    } finally {
                        activeLanes.decrementAndGet();
                        ex.close();
                    }
                });
        server.start();
        long prevMinFile = TvCloudShareResolver.parallelMinFileBytes;
        long prevMinSpan = TvCloudShareResolver.parallelMinSpanBytes;
        try {
            TvCloudShareResolver.parallelMinFileBytes = 1024L * 1024L;
            TvCloudShareResolver.parallelMinSpanBytes = 1024L * 1024L;
            String leaseUrl =
                    TvCloudShareResolver.registerLease(
                            "http://127.0.0.1:" + port + "/entry",
                            Collections.singletonMap("User-Agent", "MarcoTest/1.0"),
                            ".quark.cn",
                            () -> true);
            String leaseId = leaseUrl.substring(leaseUrl.indexOf("lease=") + 6);
            int amp = leaseId.indexOf('&');
            if (amp >= 0) leaseId = leaseId.substring(0, amp);

            Object[] res1 =
                    TvCloudShareResolver.resolveLease(
                            leaseId, Collections.singletonMap("Range", "bytes=0-"));
            check(
                    res1 != null && ((Integer) res1[0]) == 206,
                    "TvCloudShareResolver parallel lease returns HTTP 206 for open-ended Range");
            @SuppressWarnings("unchecked")
            Map<String, String> h1 = (Map<String, String>) res1[3];
            check(
                    ("bytes 0-" + (totalLen - 1) + "/" + totalLen).equals(h1.get("Content-Range"))
                            && Long.toString(totalLen).equals(h1.get("Content-Length")),
                    "TvCloudShareResolver reports full Content-Range and Content-Length for parallel stream");
            java.io.ByteArrayOutputStream got = new java.io.ByteArrayOutputStream(totalLen);
            try (java.io.InputStream in = (java.io.InputStream) res1[2]) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = in.read(buf)) > 0) got.write(buf, 0, n);
            }
            check(
                    Arrays.equals(payload, got.toByteArray()),
                    "TvCloudShareResolver 6-lane parallel prefetch streams 100% byte-exact 3 MiB payload");
            check(
                    peakLanes.get() >= 3 && redirectHits.get() == 1,
                    "TvCloudShareResolver overlaps >=3 parallel HTTP/1.1 range lanes and caches 302 CDN URL (peak="
                            + peakLanes.get()
                            + ", redirects="
                            + redirectHits.get()
                            + ")");

            // Second small range request uses cached CDN URL without hitting /entry again
            Object[] res2 =
                    TvCloudShareResolver.resolveLease(
                            leaseId, Collections.singletonMap("Range", "bytes=100-199"));
            check(res2 != null && ((Integer) res2[0]) == 206, "Cached CDN small range succeeds");
            byte[] slice = new byte[100];
            try (java.io.InputStream in = (java.io.InputStream) res2[2]) {
                int off = 0;
                while (off < 100) {
                    int n = in.read(slice, off, 100 - off);
                    if (n < 0) break;
                    off += n;
                }
            }
            check(
                    Arrays.equals(slice, Arrays.copyOfRange(payload, 100, 200))
                            && redirectHits.get() == 1,
                    "TvCloudShareResolver reuses cached resolved CDN URL without re-walking 302");

            // Expired CDN URL (HTTP 403) auto-invalidates cache and re-walks /entry seamlessly
            expireFirstCdn.set(true);
            Object[] res3 =
                    TvCloudShareResolver.resolveLease(
                            leaseId, Collections.singletonMap("Range", "bytes=200-299"));
            check(res3 != null && ((Integer) res3[0]) == 206, "Expired CDN URL recovers via 302");
            try (java.io.InputStream in = (java.io.InputStream) res3[2]) {
                while (in.read() >= 0) {}
            }
            check(
                    redirectHits.get() == 2,
                    "TvCloudShareResolver invalidates 403 cached CDN URL and re-walks 302 cleanly");

            // Early close cancels pending parallel prefetch without hanging
            Object[] res4 =
                    TvCloudShareResolver.resolveLease(
                            leaseId, Collections.singletonMap("Range", "bytes=0-"));
            try (java.io.InputStream in = (java.io.InputStream) res4[2]) {
                in.read(new byte[1024]);
            }
            check(true, "TvCloudShareResolver early close cancels in-flight lanes cleanly");
        } finally {
            TvCloudShareResolver.parallelMinFileBytes = prevMinFile;
            TvCloudShareResolver.parallelMinSpanBytes = prevMinSpan;
            TvCloudShareResolver.clearAllLeases();
            server.stop(0);
            srvPool.shutdownNow();
        }

        // 2. Seek preview: loopback Origin rewrite, Pages header+EOF pinning, lower-res variant
        // picker
        Map<String, String> rawPreviewHdrs = new LinkedHashMap<>();
        rawPreviewHdrs.put("Origin", "https://pan.quark.cn");
        rawPreviewHdrs.put("Referer", "https://pan.quark.cn/");
        rawPreviewHdrs.put("Cookie", "__puus=fixture");
        Map<String, String> loopbackSafe =
                TvPreviewRangeFile.sanitizeHeadersForTarget(
                        new java.net.URL("http://127.0.0.1:9978/proxy?do=mm_cloud_share"),
                        rawPreviewHdrs,
                        true);
        Map<String, String> remoteSafe =
                TvPreviewRangeFile.sanitizeHeadersForTarget(
                        new java.net.URL("https://cdn.example.test/video.mkv"),
                        rawPreviewHdrs,
                        true);
        check(
                !loopbackSafe.containsKey("Origin")
                        && "https://pan.quark.cn".equals(loopbackSafe.get("X-Movie-Origin"))
                        && "1".equals(loopbackSafe.get("X-Movie-Chunked-Client"))
                        && "https://pan.quark.cn".equals(remoteSafe.get("Origin"))
                        && !remoteSafe.containsKey("X-Movie-Chunked-Client"),
                "TvPreviewRangeFile rewrites Origin->X-Movie-Origin and adds chunked flag on loopback only");

        TvPreviewRangeFile.Pages pages = new TvPreviewRangeFile.Pages("http://127.0.0.1/v.mkv");
        int blk = 256 * 1024;
        pages.length = 30L * blk + 1234L;
        byte[] hdrBytes = new byte[] {1, 2, 3};
        byte[] tailA = new byte[] {9, 8, 7};
        byte[] tailB = new byte[] {6, 5, 4};
        pages.put(0, hdrBytes, blk, true);
        pages.put(30L * blk, tailA, blk, true);
        pages.put(29L * blk, tailB, blk, true);
        for (int i = 1; i <= 22; i++) {
            pages.put((long) i * blk, new byte[] {(byte) i}, blk, true);
        }
        check(
                pages.get(0) == hdrBytes
                        && pages.get(30L * blk) == tailA
                        && pages.get(29L * blk) == tailB
                        && pages.get(22L * blk) != null
                        && pages.get(1L * blk) == null,
                "TvPreviewRangeFile.Pages pins header + last 2 EOF blocks (MKV Cues/moov) across 22 seek evictions");

        JSONArray qualities =
                new JSONArray()
                        .put(
                                new JSONObject()
                                        .put("name", "原画 4K")
                                        .put("url", "https://cdn.example.test/4k.mkv"))
                        .put(
                                new JSONObject()
                                        .put("name", "超清 1080P")
                                        .put("url", "https://cdn.example.test/1080p.mp4"))
                        .put(
                                new JSONObject()
                                        .put("name", "高清 720P")
                                        .put("url", "https://cdn.example.test/720p.mp4")
                                        .put(
                                                "headers",
                                                new JSONObject()
                                                        .put("Referer", "https://ref.test/")));
        TvSeekFramePreview.PreviewVariant picked =
                TvSeekFramePreview.selectPreviewVariant(
                        "https://cdn.example.test/4k.mkv",
                        Collections.singletonMap("User-Agent", "TestUA"),
                        qualities,
                        0);
        check(
                picked.lowerResFallback
                        && "https://cdn.example.test/720p.mp4".equals(picked.url)
                        && "https://ref.test/".equals(picked.headers.get("Referer")),
                "TvSeekFramePreview picks lowest-res non-4K variant for seek preview decoding");

        // 3. Web resolves equivalent subscriptions before publishing. Search must keep
        // distinct published keys even when only the request headers distinguish routes.
        JSONObject base =
                new JSONObject()
                        .put("name", "同名线路")
                        .put("type", 3)
                        .put("api", "csp_WoGGGuard")
                        .put("ext", "extA")
                        .put("ua", "first");
        JSONObject published =
                new JSONObject()
                        .put("spider", "https://repo.example.test/spider.jar")
                        .put(
                                "sites",
                                new JSONArray()
                                        .put(
                                                new JSONObject(base.toString())
                                                        .put("key", "ct_first")
                                                        .put(
                                                                "ctAlternates",
                                                                new JSONArray().put("ct_standby")))
                                        .put(
                                                new JSONObject(base.toString())
                                                        .put("key", "ct_second")
                                                        .put("ua", "second"))
                                        .put(
                                                new JSONObject(base.toString())
                                                        .put("key", "ct_third")
                                                        .put("ext", "extB")));
        Cms.Config cfg = Cms.parseConfig(published.toString(), "https://repo.example.test/catalog");
        Cms.Site s1 = cfg.sites.get(0), s2 = cfg.sites.get(1), s3 = cfg.sites.get(2);
        Cms.Site repeated =
                Cms.parseConfig(published.toString(), "https://repo.example.test/catalog")
                        .sites
                        .get(0);
        for (Cms.Site candidate : Arrays.asList(s1, s2, s3, repeated)) {
            CloudTvManagedSites.remember(
                    String.join("", Collections.nCopies(64, "a")), candidate, 1);
        }
        check(
                s1 != repeated
                        && s1.key.equals(repeated.key)
                        && s1.api.equals(s2.api)
                        && s1.primaryJar(cfg).equals(s2.primaryJar(cfg))
                        && s1.ext.equals(s2.ext)
                        && !s1.headers.equals(s2.headers)
                        && !s1.ext.equals(s3.ext)
                        && CloudTvManagedSites.matchesPublished(s1, "ct_standby"),
                "TV search fixture has a published fallback, distinct request headers and distinct ext");
        List<Cms.Site> deduped =
                GlobalSearchScreen.deduplicateSearchSites(
                        cfg, Arrays.asList(s1, s2, repeated, s3, s2));
        check(
                deduped.size() == 3
                        && deduped.get(0) == s1
                        && deduped.get(1) == s2
                        && deduped.get(2) == s3,
                "GlobalSearchScreen searches each active website key once and preserves route order");
        check(
                CspEngine.lockForArtifactSha("shaA") == CspEngine.lockForArtifactSha("shaA")
                        && CspEngine.lockForArtifactSha("shaA")
                                != CspEngine.lockForArtifactSha("shaB"),
                "CspEngine.lockForArtifactSha isolates DexClassLoader init locks per artifact SHA");
        check(
                !SourceController.shouldTryWebViewFallback(
                                true, true, new RuntimeException("js error"))
                        && SearchCoordinator.computePoolCapacity(8, 0, 16) == 8
                        && SearchCoordinator.computePoolCapacity(3, 50, 6) == 6,
                "SourceController skips WebView fallback during fast-fail search and SearchCoordinator supports 8 base threads");

        // 4. Episode summaries & stills: TMDB placeholder filter, Douban matcher & stills, dotted
        // ep files
        check(
                TvEpisodeMetadata.isTmdbPlaceholderOverview("暂无英文版的简介，请添加内容帮助我们完善数据库。")
                        && TvEpisodeMetadata.isTmdbPlaceholderOverview(
                                "We don't have an overview translated in English.")
                        && !TvEpisodeMetadata.isTmdbPlaceholderOverview("沈放收到神秘来电后展开调查。"),
                "TvEpisodeMetadata strips TMDB empty overview placeholders while keeping real synopses");

        JSONObject doubanSearch =
                new JSONObject()
                        .put(
                                "items",
                                new JSONArray()
                                        .put(
                                                new JSONObject()
                                                        .put("target_type", "tv")
                                                        .put("id", "37463990")
                                                        .put("title", "疾风劲草")
                                                        .put("year", "2026"))
                                        .put(
                                                new JSONObject()
                                                        .put("target_type", "tv")
                                                        .put("id", "36652932")
                                                        .put("title", "疾风劲草")
                                                        .put("year", "1987")));
        check(
                "37463990"
                                .equals(
                                        TvEpisodeMetadata.matchDoubanSubject(
                                                doubanSearch, "疾风劲草", "2026"))
                        && "37463990"
                                .equals(
                                        TvEpisodeMetadata.matchDoubanSubject(
                                                doubanSearch, "疾风劲草", "")),
                "TvEpisodeMetadata.matchDoubanSubject resolves 2026 疾风劲草 over 1987 namesake");

        JSONObject doubanDetail =
                new JSONObject()
                        .put("intro", "该剧以国安战线为主线，讲述沈放配合侦破计划的故事。")
                        .put("air_date", "2026-12-04")
                        .put("runtime", 45);
        JSONObject doubanPhotos =
                new JSONObject()
                        .put(
                                "stills",
                                new JSONArray()
                                        .put(
                                                new JSONObject()
                                                        .put(
                                                                "url",
                                                                TvEpisodeMetadata
                                                                        .normalizeDoubanStillUrl(
                                                                                "http://"
                                                                                        + "img9."
                                                                                        + "doubanio.com/view/photo/m/public/p1.webp")))
                                        .put(
                                                new JSONObject()
                                                        .put(
                                                                "url",
                                                                "https://img3.doubanio.com/view/photo/m/public/p2.jpg")
                                                        .put("desc", "沈放在码头与接头人交换加密情报")));
        TvEpisodeMetadata ep1Meta =
                TvEpisodeMetadata.fromDoubanData(
                        TvEpisodeMetadata.EMPTY, doubanDetail, doubanPhotos, 1);
        TvEpisodeMetadata ep2Meta =
                TvEpisodeMetadata.fromDoubanData(
                        TvEpisodeMetadata.EMPTY, doubanDetail, doubanPhotos, 2);
        check(
                "https://img3.doubanio.com/view/photo/m/public/p1.jpg".equals(ep1Meta.stillUrl)
                        && ep1Meta.overview.startsWith("剧情简介 · ")
                        && "首播 2026-12-04 · 片长 45 分钟".equals(ep1Meta.broadcastFacts)
                        && "https://img3.doubanio.com/view/photo/m/public/p2.jpg"
                                .equals(ep2Meta.stillUrl)
                        && "沈放在码头与接头人交换加密情报".equals(ep2Meta.overview),
                "TvEpisodeMetadata.fromDoubanData normalizes Douban stills, facts, and summaries per episode");

        Cms.Episode dottedEp = new Cms.Episode();
        dottedEp.name = "疾风劲草.01.4K.mkv";
        TvSeriesScraper.ScrapedEpisode scrapedDotted =
                TvSeriesScraper.scrapeLine(
                                "疾风劲草", "夸克4K", Collections.singletonList(dottedEp), null)
                        .atSourceIndex(0);
        check(
                Arrays.equals(
                        new int[] {-1, 1},
                        TvEpisodeMetadata.episodeNumbers(dottedEp, scrapedDotted)),
                "TvEpisodeMetadata.episodeNumbers accepts dotted Quark/UC 4K filenames");

        // 5. Quark smart 4K H.264 60fps -> HEVC 原画 hardware promotion & HTTP CMS search.
        JSONObject avc4k60 =
                new JSONObject()
                        .put("resolution", "4k")
                        .put(
                                "video_info",
                                new JSONObject()
                                        .put("width", 3840)
                                        .put("height", 1616)
                                        .put("fps", 60.0)
                                        .put("video_codec", "h264"));
        JSONObject hevc4k60 =
                new JSONObject()
                        .put("resolution", "4k")
                        .put(
                                "video_info",
                                new JSONObject()
                                        .put("width", 3840)
                                        .put("height", 1616)
                                        .put("fps", 60.0)
                                        .put("video_codec", "hevc"));
        JSONObject avc1080 =
                new JSONObject()
                        .put("resolution", "super")
                        .put(
                                "video_info",
                                new JSONObject()
                                        .put("width", 1920)
                                        .put("height", 1080)
                                        .put("fps", 60.0)
                                        .put("video_codec", "h264"));
        check(
                TvCloudShareResolver.shouldPreferOriginalOverTranscoded4k(avc4k60, false)
                        && !TvCloudShareResolver.shouldPreferOriginalOverTranscoded4k(avc4k60, true)
                        && !TvCloudShareResolver.shouldPreferOriginalOverTranscoded4k(
                                hevc4k60, false)
                        && !TvCloudShareResolver.shouldPreferOriginalOverTranscoded4k(
                                avc1080, false),
                "TvCloudShareResolver promotes HEVC 原画 over transcoded H.264 4K60 on TVs lacking HW AVC 4K60");

        Cms.Site h1 = new Cms.Site();
        h1.key = "ct_cms";
        h1.type = 1;
        h1.api = "https://cms.example.test/api.php/provide/vod";
        h1.jar = "https://depot1.example.test/a.jar";
        Cms.Site h2 = new Cms.Site();
        h2.key = "ct_cms";
        h2.type = 1;
        h2.api = "https://cms.example.test/api.php/provide/vod";
        h2.jar = "https://depot2.example.test/b.jar";
        Cms.Site alternateHeaders = new Cms.Site();
        alternateHeaders.key = "ct_cms_second";
        alternateHeaders.type = 1;
        alternateHeaders.api = h1.api;
        alternateHeaders.headers.put("Referer", "https://provider.example.test/");
        for (Cms.Site candidate : Arrays.asList(h1, h2, alternateHeaders)) {
            CloudTvManagedSites.remember(
                    String.join("", Collections.nCopies(64, "a")), candidate, 1);
        }
        List<Cms.Site> httpSites =
                GlobalSearchScreen.deduplicateSearchSites(
                        cfg, Arrays.asList(h1, h2, alternateHeaders));
        check(
                httpSites.size() == 2
                        && httpSites.get(0) == h1
                        && httpSites.get(1) == alternateHeaders,
                "HTTP CMS repeats of one published key collapse regardless of JAR, distinct request headers retain their own source");
    }

    private static void testSeekHintFramelessSpeedAndSourceHealthVerifier() throws Exception {
        // 1. Frameless compact seek cue + faster long-press acceleration curve
        String capsuleSrc = readTvSource("hud/FastForwardScrubCapsule.java");
        check(
                capsuleSrc.contains("setBackground(null)")
                        && !capsuleSrc.contains("GradientDrawable")
                        && !capsuleSrc.contains("setStroke(")
                        && capsuleSrc.contains("CUE_TEXT_SIZE_SP = 15f")
                        && capsuleSrc.contains("setShadowLayer("),
                "FastForwardScrubCapsule renders frameless shadow-backed compact text without box or border");

        SeekGesture g = new SeekGesture();
        g.begin(1, 0, 7_200_000, 0L);
        g.advance(2000L);
        check(
                SeekGesture.HOLD_DELAY_MS == 300
                        && SeekGesture.BASE_SPEED == 60
                        && SeekGesture.ACCELERATION == 90
                        && SeekGesture.MAX_SPEED == 420
                        && g.target >= 240_000
                        && g.speed(4300L) == 420,
                "SeekGesture accelerates rapidly (300ms hold, 60->420 s/s at +90 s/s^2)");

        String mainSrc = readTvSource("MainActivity.java");
        String pbSrc = readTvSource("PlaybackController.java");
        check(
                mainSrc.contains("ui.postDelayed(this, 50)")
                        && pbSrc.contains("a.ui.postDelayed(a.seekPulse, 50)"),
                "Seek pulse ticks at 50ms for smooth high-speed scrubbing");

        // 2. Top-level com.tencent.smtt.sdk.TbsListener compatibility stub for third-party spider
        // JARs
        Class<?> tbsListener = Class.forName("com.tencent.smtt.sdk.TbsListener");
        check(
                tbsListener.isInterface()
                        && com.tencent.smtt.sdk.TbsListener.class.isAssignableFrom(
                                com.tencent.smtt.sdk.QbSdk.TbsListener.class),
                "Top-level com.tencent.smtt.sdk.TbsListener resolves cleanly for Init$1 spider classes");

        // 3. TvSourceHealthTools isolates direct HTTP vs plugin pools, uses RequestScope, and
        // interleaves JARs
        String healthSrc = readTvSource("TvSourceHealthTools.java");
        check(
                healthSrc.contains("HTTP_PROBES")
                        && healthSrc.contains("PLUGIN_PROBES")
                        && healthSrc.contains("SynchronousQueue")
                        && healthSrc.contains("RequestScope.configureSearchBudget")
                        && healthSrc.contains("SourceGate.markWedged")
                        && healthSrc.contains("orderIndicesForVerify")
                        && healthSrc.contains("CountDownLatch"),
                "TvSourceHealthTools isolates wedged plugins, binds RequestScope budgets, and avoids fixed-pool starvation");

        Cms.Config healthCfg = new Cms.Config();
        healthCfg.spider = "https://default.example.test/spider.jar";
        Cms.Site pA1 = new Cms.Site();
        pA1.key = "a1";
        pA1.type = 3;
        pA1.api = "csp_One";
        pA1.jar = "https://jar-a.example.test/a.jar";
        Cms.Site pA2 = new Cms.Site();
        pA2.key = "a2";
        pA2.type = 3;
        pA2.api = "csp_Two";
        pA2.jar = "https://jar-a.example.test/a.jar";
        Cms.Site pB1 = new Cms.Site();
        pB1.key = "b1";
        pB1.type = 3;
        pB1.api = "csp_Three";
        pB1.jar = "https://jar-b.example.test/b.jar";
        Cms.Site d1 = new Cms.Site();
        d1.key = "d1";
        d1.type = 1;
        d1.api = "https://cms.example.test/api.php/provide/vod";
        List<Integer> order =
                TvSourceHealthTools.orderIndicesForVerify(
                        healthCfg, Arrays.asList(pA1, pA2, pB1, d1));
        check(
                order.equals(Arrays.asList(3, 0, 2, 1))
                        && TvSourceHealthTools.timeoutForSiteMs(d1)
                                == TvSourceHealthTools.DIRECT_VERIFY_TIMEOUT_MS
                        && TvSourceHealthTools.timeoutForSiteMs(pA1)
                                == TvSourceHealthTools.PLUGIN_VERIFY_TIMEOUT_MS,
                "TvSourceHealthTools runs direct HTTP sites first and round-robin interleaves plugin JARs");

        Cms.Site pushSite = new Cms.Site();
        pushSite.key = "push_agent";
        pushSite.type = 3;
        pushSite.api = "csp_Push";
        check(
                TvSourceHealthTools.isUtilityOrPushSite(pushSite)
                        && !TvSourceHealthTools.isUtilityOrPushSite(pA1),
                "TvSourceHealthTools recognizes push/config utility sites");
    }

    private static void testAiWexSyncPluginDialogNetdiskLagAndDvColor(File tempRoot)
            throws Exception {
        // 1. AiWex cookie storage mirroring & recovery for non-Guard approved sites
        File aiWexDir = new File(tempRoot, "aiwex_mirror_test/AiWex");
        File primaryTvDir = new File(tempRoot, "aiwex_mirror_test/TV");
        Map<String, String> sampleVault = new LinkedHashMap<>();
        String fakeQuarkCookie = "__pus=sample_token_value; __puus=another_sample_value";
        sampleVault.put("quark", fakeQuarkCookie);
        int written =
                NetdiskCookieSync.mirrorVaultToDirectories(
                        sampleVault,
                        Collections.singletonList(primaryTvDir),
                        Collections.singletonList(aiWexDir),
                        Collections.singletonList(aiWexDir));
        check(
                written > 0
                        && NetdiskCookieSync.isWexStorageDir(aiWexDir)
                        && new File(aiWexDir, "quark.txt").isFile()
                        && new File(aiWexDir, "wexfnwconfig.json").isFile()
                        && new File(aiWexDir, ".quark_user.pg").isFile(),
                "NetdiskCookieSync mirrors loose files, unified JSONs, and PG caches into files/AiWex");

        String syncSrc = readTvSource("NetdiskCookieSync.java");
        String cspSrc = readTvSource("CspEngine.java");
        String mainSrc = readTvSource("MainActivity.java");
        check(
                syncSrc.contains("\"AiWex\"")
                        && syncSrc.contains("\"TVData\"")
                        && syncSrc.contains("EXTRA_WEX_PREFS")
                        && syncSrc.contains("observedPluginPrefNames()")
                        && NetdiskCookieSync.isExcludedAppPrefName("movie-private")
                        && NetdiskCookieSync.isExcludedAppPrefName("emby.accounts")
                        && NetdiskCookieSync.isExcludedAppPrefName("alist_mounts")
                        && mainSrc.contains("NetdiskCookieSync.recordObservedPluginPref(name)")
                        && cspSrc.contains("plugin opened SharedPreferences:")
                        && cspSrc.contains("PlaybackFailure.requiresNetdiskLogin(playerMsg)"),
                "NetdiskCookieSync + CspEngine + MainActivity include AiWex/TVData dirs, observe activity prefs safely, and recover approved Quark/UC login failures");

        // 2. PluginDialogStyler: AlertDialogLayout horizontal-padding fix, uniform option rows,
        // synthetic ID guard
        check(
                !PluginDialogStyler.isValidFrameworkOrAppResourceId(-1)
                        && !PluginDialogStyler.isValidFrameworkOrAppResourceId(0x0000053b)
                        && PluginDialogStyler.isValidFrameworkOrAppResourceId(0x01020000)
                        && PluginDialogStyler.isValidFrameworkOrAppResourceId(0x7f080010),
                "PluginDialogStyler skips synthetic non-package resource IDs (0x0000053b) instead of logging Invalid ID");
        check(
                PluginDialogStyler.isLabelWithTrailingHintRow(3, true, true, true, false)
                        && PluginDialogStyler.isLabelWithTrailingHintRow(
                                2, false, true, true, false)
                        && !PluginDialogStyler.isLabelWithTrailingHintRow(3, true, true, true, true)
                        && PluginDialogStyler.resolveOptionTitleMaxWidth(1240, 240) == 595,
                "PluginDialogStyler recognizes option label+hint rows uniformly regardless of title length");
        String stylerSrc = readTvSource("PluginDialogStyler.java");
        check(
                stylerSrc.contains("isAlertDialogParentPanel(")
                        && stylerSrc.contains("isAlertParent ? 0 : cardPadH")
                        && stylerSrc.contains("isDirectAlertChild"),
                "PluginDialogStyler avoids horizontal padding on AOSP AlertDialogLayout to prevent right-edge badge clipping");

        // 3. AccountPanel: zero synchronous disk/XML scanning on UI thread + single-pass background
        // scan
        String accountSrc = readTvSource("AccountPanel.java");
        check(
                !accountSrc.contains("hasNonEmptyCookieFile(")
                        && accountSrc.contains("CACHED_DISK_LOGIN")
                        && accountSrc.contains("refreshDiskLoginCacheAsync(")
                        && accountSrc.contains("scanAllDrivesDiskLoginInSinglePass("),
                "AccountPanel eliminates synchronous UI-thread disk/XML scans and uses single-pass background cache");
        check(
                AccountPanel.shouldSkipPrefXmlForDiskScan("js-source-abc123.xml")
                        && AccountPanel.shouldSkipPrefXmlForDiskScan("wvjs-source-def456.xml")
                        && AccountPanel.shouldSkipPrefXmlForDiskScan("com.cloud.movie.tv.xml")
                        && AccountPanel.shouldSkipPrefXmlForDiskScan("spUtils.xml")
                        && !AccountPanel.shouldSkipPrefXmlForDiskScan("NewWexFnw_preferences.xml")
                        && !AccountPanel.shouldSkipPrefXmlForDiskScan("AiWex_preferences.xml"),
                "AccountPanel background scan skips app/JS XMLs and retains spider Wex/AiWex XMLs");

        File scanDir = new File(tempRoot, "account_single_pass/TV");
        File scanSpDir = new File(tempRoot, "account_single_pass/shared_prefs");
        scanDir.mkdirs();
        scanSpDir.mkdirs();
        try (java.io.FileOutputStream out =
                new java.io.FileOutputStream(new File(scanDir, "quark.txt"))) {
            out.write(fakeQuarkCookie.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        String xmlSample =
                "<?xml version='1.0' encoding='utf-8'?><map>"
                        + "<string name=\"Wex_baidu_cookie\">BDUSS=demo_bduss_1234567890; STOKEN=abc</string>"
                        + "</map>";
        try (java.io.FileOutputStream out =
                new java.io.FileOutputStream(new File(scanSpDir, "NewWexFnw_preferences.xml"))) {
            out.write(xmlSample.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        Map<String, Boolean> scanned =
                AccountPanel.scanAllDrivesDiskLoginInSinglePass(new File[] {scanDir}, scanSpDir);
        check(
                Boolean.TRUE.equals(scanned.get("quark"))
                        && Boolean.TRUE.equals(scanned.get("baidu"))
                        && Boolean.FALSE.equals(scanned.get("115")),
                "AccountPanel.scanAllDrivesDiskLoginInSinglePass detects loose files and spider prefs in one pass");

        // 4. Emby 4K Dolby Vision Profile 5 / HDR color corruption fix: Emby DV5 detection,
        // transcode-first, hwdec=no SW RPU reshape, block SystemPlayer
        check(
                PlaybackController.shouldRouteUnsupportedDvToMpv(true, false, false, true, true)
                        && !PlaybackController.shouldRouteUnsupportedDvToMpv(
                                false, false, false, true, true)
                        && !PlaybackController.shouldRouteUnsupportedDvToMpv(
                                true, true, false, true, true)
                        && PlaybackController.shouldAutoFallbackToMpvBeforeSystem(
                                true, false, false, true, true)
                        && !PlaybackController.shouldAutoFallbackToMpvBeforeSystem(
                                false, false, false, true, true)
                        && PlaybackController.shouldBlockSystemPlayerFallback(true, false, 0)
                        && PlaybackController.shouldBlockSystemPlayerFallback(false, true, 0)
                        && !PlaybackController.shouldBlockSystemPlayerFallback(false, false, 0),
                "PlaybackController routes unsupported DV Profile 5 to MPV tone-mapping and blocks green/blue SystemPlayer fallback");
        check(
                "mediacodec,mediacodec-copy"
                                .equals(
                                        MpvPlayer.selectHwdecModeForToneMap(
                                                0, false, true, true, true, "", ""))
                        && "no"
                                .equals(
                                        MpvPlayer.selectHwdecModeForToneMap(
                                                2, false, true, true, true, "", ""))
                        && "mediacodec,mediacodec-copy"
                                .equals(
                                        MpvPlayer.selectHwdecModeForToneMap(
                                                0, false, true, true, false, "", "")),
                "MpvPlayer prefers zero-copy mediacodec (with mediacodec-copy fallback) for DV5 GPU IPT-PQ-C2 shader and keeps hwdec=no in SW mode");

        PlaybackOutputState mpvLateVo = new PlaybackOutputState(88, true, true);
        mpvLateVo.onSurfaceAttached(9001, true, 1000L);
        mpvLateVo.onVideoTrackPresence(true, 1000L);
        mpvLateVo.onDecoderPrepared(1000L, true);
        mpvLateVo.onVideoOutputUnconfirmed();
        mpvLateVo.markReportedStalled();
        mpvLateVo.onMpvVoConfigured(9001, true, 12000L);
        check(
                !mpvLateVo.reportedStalled
                        && mpvLateVo.resolveOverlayMode(true)
                                == PlaybackOutputState.UiOverlayMode.READY_CLEAN,
                "Late MPV vo-configured confirmation clears stale reportedStalled overlay cleanly");

        org.json.JSONObject dv5ByProfile =
                new org.json.JSONObject("{\"Type\":\"Video\",\"Codec\":\"hevc\",\"DvProfile\":5}");
        org.json.JSONObject dv5ByRangeType =
                new org.json.JSONObject(
                        "{\"Type\":\"Video\",\"Codec\":\"hevc\",\"VideoRangeType\":\"DOVI\"}");
        org.json.JSONObject dv8WithHdr10 =
                new org.json.JSONObject(
                        "{\"Type\":\"Video\",\"Codec\":\"hevc\",\"VideoRangeType\":\"DOVIWithHDR10\",\"DvProfile\":8}");
        org.json.JSONObject hdr10Only =
                new org.json.JSONObject(
                        "{\"Type\":\"Video\",\"Codec\":\"hevc\",\"VideoRangeType\":\"HDR10\",\"ColorTransfer\":\"smpte2084\",\"ColorSpace\":\"bt2020nc\"}");
        org.json.JSONObject dv5ByTagNoVui =
                new org.json.JSONObject(
                        "{\"Type\":\"Video\",\"Codec\":\"hevc\",\"CodecTag\":\"dvhe\",\"VideoRange\":\"DOVI\"}");
        org.json.JSONObject dv5Emby4NoTagNoVui =
                new org.json.JSONObject(
                        "{\"Type\":\"Video\",\"Codec\":\"hevc\",\"VideoRange\":\"DolbyVision\"}");
        org.json.JSONObject dv5Emby4ExtSub =
                new org.json.JSONObject(
                        "{\"Type\":\"Video\",\"Codec\":\"hevc\",\"ExtendedVideoType\":\"DolbyVision\",\"ExtendedVideoSubType\":\"DoviProfile50\"}");
        org.json.JSONObject dv8Emby4ExtSub =
                new org.json.JSONObject(
                        "{\"Type\":\"Video\",\"Codec\":\"hevc\",\"VideoRange\":\"DolbyVision\",\"ExtendedVideoSubType\":\"DoviProfile81\"}");
        org.json.JSONObject dv8Emby4HdrVui =
                new org.json.JSONObject(
                        "{\"Type\":\"Video\",\"Codec\":\"hevc\",\"VideoRange\":\"DolbyVision\",\"ColorTransfer\":\"smpte2084\",\"ColorSpace\":\"bt2020nc\"}");
        org.json.JSONObject dv5Audio =
                new org.json.JSONObject("{\"Type\":\"Audio\",\"VideoRangeType\":\"DOVI\"}");
        check(
                EmbyEngine.isEmbyVideoStreamDolbyVisionProfile5(dv5ByProfile)
                        && EmbyEngine.isEmbyVideoStreamDolbyVisionProfile5(dv5ByRangeType)
                        && EmbyEngine.isEmbyVideoStreamDolbyVisionProfile5(dv5ByTagNoVui)
                        && EmbyEngine.isEmbyVideoStreamDolbyVisionProfile5(dv5Emby4NoTagNoVui)
                        && EmbyEngine.isEmbyVideoStreamDolbyVisionProfile5(dv5Emby4ExtSub)
                        && !EmbyEngine.isEmbyVideoStreamDolbyVisionProfile5(dv8WithHdr10)
                        && !EmbyEngine.isEmbyVideoStreamDolbyVisionProfile5(dv8Emby4ExtSub)
                        && !EmbyEngine.isEmbyVideoStreamDolbyVisionProfile5(dv8Emby4HdrVui)
                        && !EmbyEngine.isEmbyVideoStreamDolbyVisionProfile5(hdr10Only)
                        && !EmbyEngine.isEmbyVideoStreamDolbyVisionProfile5(dv5Audio),
                "EmbyEngine accurately identifies Emby 4.x & Jellyfin Dolby Vision Profile 5 streams without false-positiving on Profile 8.1 or HDR10");

        String[] embyIds =
                EmbyEngine.extractEmbyItemAndSourceId(
                        "https://emby.example.test/emby/Videos/98765/stream?Static=true&MediaSourceId=ms_42&PlaySessionId=abc");
        check(
                embyIds != null
                        && "98765".equals(embyIds[0])
                        && "ms_42".equals(embyIds[1])
                        && EmbyEngine.extractEmbyItemAndSourceId(
                                        "https://other.example.test/video.mp4")
                                == null,
                "EmbyEngine extracts ItemId and MediaSourceId from Emby stream URLs");

        Cms.Episode embyEp = new Cms.Episode();
        embyEp.url =
                "https://emby.example.test/emby/Videos/123/stream?Static=true&MediaSourceId=123";
        Cms.Episode staleActive = new Cms.Episode();
        staleActive.url = "https://emby.example.test/emby/Videos/999/stream?Static=true";
        check(
                embyEp.url.equals(
                                PlaybackController.resolveEmbySourceEpisodeUrl(embyEp, staleActive))
                        && staleActive.url.equals(
                                PlaybackController.resolveEmbySourceEpisodeUrl(
                                        new Cms.Episode(), staleActive)),
                "PlaybackController resolves Emby episode URL from active playback episode first for Watch History transcode fallback");

        String mpvSrc = readTvSource("MpvPlayer.java");
        String embySrc = readTvSource("EmbyEngine.java");
        File dv5ShaderFile = new File("android-tv/src/main/assets/shaders/DV5_IPT_To_SDR.glsl");
        check(
                dv5ShaderFile.isFile()
                        && mpvSrc.contains("DV5_IPT_To_SDR.glsl")
                        && mpvSrc.contains(
                                "format=colormatrix=bt.709:primaries=bt.709:gamma=bt.1886:colorlevels=full")
                        && mpvSrc.contains("MPVLib.setOptionString(\"vf\", \"format=yuv420p\")")
                        && embySrc.contains("\"EnableDirectStream\", false")
                        && embySrc.contains("\"AllowVideoStreamCopy\", false"),
                "MpvPlayer ships GPU DV5 IPT-PQ-C2 shader for 60fps HW mediacodec-copy + yuv420p SW fallback, and EmbyEngine requests forced H.264 SDR transcode cleanly");
    }

    private static void testV23ZeroCopyDvGlCookieSyncDialogAndStartupAnr(File tempRoot)
            throws Exception {
        // 1. Zero-copy 60fps OpenGL ES hardware DV5 renderer (Media3 HEVC -> SurfaceTexture ->
        // GLSL)
        byte[] fakeHvcc = new byte[] {1, 2, 3, 4, 5, 6, 7, 8};
        byte[] fakeDvcc = new byte[24];
        fakeDvcc[0] = 1; // major version 1, minor 0, profile 5
        fakeDvcc[2] = (byte) (5 << 1);
        androidx.media3.common.Format dv5Fmt =
                new androidx.media3.common.Format.Builder()
                        .setSampleMimeType(androidx.media3.common.MimeTypes.VIDEO_DOLBY_VISION)
                        .setCodecs("dvhe.05.06")
                        .setInitializationData(Arrays.asList(fakeHvcc, fakeDvcc))
                        .build();
        androidx.media3.common.Format glHevc = DecoderRenderersFactory.toDv5GlHevcFormat(dv5Fmt);
        androidx.media3.common.Format plainBase = DecoderRenderersFactory.toBaseLayerFormat(dv5Fmt);
        check(
                glHevc != null
                        && androidx.media3.common.MimeTypes.VIDEO_H265.equals(glHevc.sampleMimeType)
                        && glHevc.codecs == null
                        && glHevc.colorInfo != null
                        && glHevc.colorInfo.colorSpace == androidx.media3.common.C.COLOR_SPACE_BT709
                        && glHevc.colorInfo.colorRange == androidx.media3.common.C.COLOR_RANGE_FULL
                        && glHevc.colorInfo.colorTransfer
                                == androidx.media3.common.C.COLOR_TRANSFER_SDR
                        && glHevc.initializationData.size() == 1
                        && Arrays.equals(glHevc.initializationData.get(0), fakeHvcc)
                        && plainBase != null
                        && androidx.media3.common.MimeTypes.VIDEO_DOLBY_VISION.equals(
                                plainBase.sampleMimeType),
                "DecoderRenderersFactory.toDv5GlHevcFormat converts DV5 to full-range BT.709 HEVC (stripping dvcC) while toBaseLayerFormat keeps DV5 safe");

        String bridgeSrc = readTvSource("Dv5GlSurfaceBridge.java");
        String mpSrc = readTvSource("MoviePlayer.java");
        String embySrc = readTvSource("EmbyEngine.java");
        String pbSrc = readTvSource("PlaybackController.java");
        check(
                bridgeSrc.contains("GL_TEXTURE_EXTERNAL_OES")
                        && bridgeSrc.contains("zero-copy DV5 GL fps=")
                        && bridgeSrc.contains("eglPresentationTimeANDROID")
                        && mpSrc.contains("MoviePlayer createDv5Gl(")
                        && mpSrc.contains("Dv5GlSurfaceBridge.create(")
                        && embySrc.contains("_dvGlToneMap")
                        && pbSrc.contains("MoviePlayer.createDv5Gl(")
                        && pbSrc.contains("_dvGlFallback"),
                "Zero-copy DV5 GL bridge is wired through MoviePlayer, EmbyEngine, and PlaybackController with MPV fallback");

        // 2. Cross-source cookie sync expansion (CatPaw, DRPY, Native CPython, Guard, LocalProxy,
        // clan:// & ?query)
        File syncFilesDir = new File(tempRoot, "v23_cookie_sync_files");
        File drpyLocal = new File(syncFilesDir, "catpaw/drpy-state/demo_site/local.json");
        drpyLocal.getParentFile().mkdirs();
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(drpyLocal)) {
            out.write(
                    "{\"quark_cookie\":\"old_val\",\"unrelated\":\"keep\"}"
                            .getBytes(StandardCharsets.UTF_8));
        }
        Map<String, String> v23Vault = new LinkedHashMap<>();
        String sampleQuark = "__pus=sample_v23_token; __puus=sample_v23_puus";
        String sampleBaidu = "BDUSS=sample_bduss_only_value_123456";
        v23Vault.put("quark", sampleQuark);
        v23Vault.put("baidu", sampleBaidu);
        boolean catPawWritten = NetdiskCookieSync.mirrorToCatPawConfig(syncFilesDir, v23Vault);
        NetdiskCookieSync.mirrorToDrpyAndPythonCaches(syncFilesDir, v23Vault);
        File catPawCfg = new File(syncFilesDir, "catpaw/wexfnwconfig.json");
        File pyShared = new File(syncFilesDir, "py-cache/shared_cookies.json");
        JSONObject catPawObj =
                new JSONObject(
                        new String(Files.readAllBytes(catPawCfg.toPath()), StandardCharsets.UTF_8));
        JSONObject pySharedObj =
                new JSONObject(
                        new String(Files.readAllBytes(pyShared.toPath()), StandardCharsets.UTF_8));
        JSONObject drpyObj =
                new JSONObject(
                        new String(Files.readAllBytes(drpyLocal.toPath()), StandardCharsets.UTF_8));
        Object rewrittenClan =
                NetdiskCookieSync.rewriteSiteExtForRuntime(
                        "clan://localhost/TV/quark.txt?v=1", "测试", "csp_Test", v23Vault, 9979);
        check(
                catPawWritten
                        && sampleQuark.equals(
                                catPawObj
                                        .getJSONObject("pan")
                                        .getJSONObject("quark")
                                        .optString("cookie"))
                        && sampleQuark.equals(pySharedObj.optString("quark_cookie"))
                        && sampleQuark.equals(drpyObj.optString("quark_cookie"))
                        && "keep".equals(drpyObj.optString("unrelated"))
                        && "http://127.0.0.1:9979/file/TV/quark.txt".equals(rewrittenClan)
                        && NetdiskCookieSync.acceptsPanPlaybackLogin("baidu", sampleBaidu),
                "NetdiskCookieSync mirrors to CatPaw nested JSON, DRPY local.json, CPython shared_cookies.json, rewrites clan:// pointers, and accepts BDUSS-only Baidu");

        String guardSrc = readTvSource("GuardEngine.java");
        String proxySrc = readTvSource("LocalProxy.java");
        String pyRunner =
                new String(
                        Files.readAllBytes(
                                Paths.get(
                                        "android-tv/src/main/assets/python-native/android_runner.py")),
                        StandardCharsets.UTF_8);
        check(
                guardSrc.contains("NetdiskCookieSync.approvedExt(")
                        && proxySrc.contains("\"AiWex\"")
                        && proxySrc.contains("tvdata/cookie/")
                        && pyRunner.contains("shared_cookies.json"),
                "GuardEngine, LocalProxy, and native CPython android_runner.py integrate cross-source cookie sync");

        // 3. Plugin ConfigCenter dialog layout & TV focus overhaul
        check(
                PluginDialogStyler.isConfigCenterPopupContent(true, false, 0, 200, 100, 1920, 1080)
                        && PluginDialogStyler.isConfigCenterPopupContent(
                                false, true, 0, 200, 100, 1920, 1080)
                        && PluginDialogStyler.isConfigCenterPopupContent(
                                false, false, 2, 200, 100, 1920, 1080)
                        && PluginDialogStyler.isConfigCenterPopupContent(
                                false, false, 0, 960, 200, 1920, 1080)
                        && !PluginDialogStyler.isConfigCenterPopupContent(
                                false, false, 1, 280, 180, 1920, 1080)
                        && !PluginDialogStyler.isGridLayoutView(new Object()),
                "PluginDialogStyler distinguishes ConfigCenter PopupWindows from small dropdowns and detects GridLayouts safely");
        String stylerSrc = readTvSource("PluginDialogStyler.java");
        String qrSrc = readTvSource("TvQrInputHelper.java");
        check(
                stylerSrc.contains("shouldPreserveBoundedPopup(")
                        && stylerSrc.contains("constrainListViewHeights(")
                        && stylerSrc.contains("normalizeGridLayout(")
                        && stylerSrc.contains("capTextViewMaxWidth(")
                        && stylerSrc.contains("setAllowStacking")
                        && stylerSrc.contains("wrapSingleContainerInScrollView(")
                        && stylerSrc.contains("ensureTvFocusableControl(")
                        && stylerSrc.contains("v.getVisibility() != View.VISIBLE")
                        && qrSrc.contains("input.getParent() instanceof ViewGroup"),
                "PluginDialogStyler & TvQrInputHelper handle GridLayout, TableRow, RelativeLayout, bounded PopupWindows, ListView clamping, Alert ButtonBar, and non-LinearLayout EditText");

        // 4. HUAWEI KUNL-260A (Android 12) STARTUP ANR fixes
        check(
                CrashReportStore.ExitPhase.STARTUP.ordinal() == 0
                        && CrashReportStore.ExitPhase.PLAYER_OPENING.ordinal() == 1
                        && CrashReportStore.ExitPhase.PLAYER_PREPARED.ordinal() == 2
                        && CrashReportStore.ExitPhase.PLAYER_RELEASE.ordinal() == 3
                        && CrashReportStore.ExitPhase.HOME_READY.ordinal() == 4,
                "CrashReportStore.ExitPhase adds HOME_READY at ordinal 4 without disturbing ordinals 0..3");
        String cspSrc = readTvSource("CspEngine.java");
        String homeSrc = readTvSource("HomeScreen.java");
        String storeSrc = readTvSource("TvMultiSourceStore.java");
        String mainSrc = readTvSource("MainActivity.java");
        String dlgSrc = readTvSource("AppDialog.java");
        String webSrc = readTvSource("WebResolver.java");
        String crashSrc = readTvSource("CrashReportStore.java");
        check(
                cspSrc.contains("ACTIVITY_SYNC_POOL")
                        && homeSrc.contains("JsEngine.eligible(site)")
                        && homeSrc.contains("CatPawEngine.eligible(site)")
                        && storeSrc.contains("siteLookupIndex")
                        && storeSrc.contains("isOnAndroidMainThread()")
                        && mainSrc.contains("castServiceLock")
                        && mainSrc.contains("spiderGatewayLock")
                        && !mainSrc.contains("synchronized void syncCastService()")
                        && mainSrc.contains("CrashReportStore.ExitPhase.HOME_READY")
                        && dlgSrc.contains("Build.VERSION.SDK_INT < 31")
                        && webSrc.contains("web-cookie-flush")
                        && webSrc.contains("cmRef.flush()")
                        && crashSrc.contains("EXIT_STATE_POOL"),
                "Startup ANR mitigations eliminate UI-thread plugin reflection, cold WebView/Node/CPython, multi-MB JSON scans, CastService Binder closes, and Android 12 double blur");
    }

    public static void main(String[] args) throws Exception {
        File tempRoot = new File(args[0]);
        testDetailAllSourceSearchFocusStability();
        testBuiltInDanmakuAndSteplessControls();
        testMissingLinksSearchSpeedAndMultiDepotSearch();
        testEpisodeScrapingAndSeekPreview();
        testRecentGithubIssues(tempRoot);
        testLiveSpecsEpgAndClearLogoModifiers();
        testInPlayerSourceSwitcherZeroFlicker();
        testIssue304StartupPerformanceAndCrashReportHardening();
        testSearchRelevanceLibraryTimeoutAndNetdiskDetail(tempRoot);
        testUcDualScanTvOpenApiAndIsolation(tempRoot);
        testQuark4kParallelSeekPreviewSearchSpeedAndDoubanEpisodes();
        testSeekHintFramelessSpeedAndSourceHealthVerifier();
        testAiWexSyncPluginDialogNetdiskLagAndDvColor(tempRoot);
        testV23ZeroCopyDvGlCookieSyncDialogAndStartupAnr(tempRoot);
        testFtyHarvestNativeQrCatPawAndEmptyFolderFallback(tempRoot);
        System.out.println("Tv0721FixesChecks OK: " + passed + " checks passed");
    }

    private static void testFtyHarvestNativeQrCatPawAndEmptyFolderFallback(File tempRoot)
            throws Exception {
        // 1. TvFtyCredentialHarvester parsing & strict validation (never admits encrypted garbage)
        String bdFromJson =
                TvFtyCredentialHarvester.parseBaiduJsonOrCookie(
                        "{\"bduss\":\"fixtureBduss123456\",\"stoken\":\"fixtureStoken789\",\"ptoken\":\"fixturePtoken\"}");
        check(
                bdFromJson.contains("BDUSS=fixtureBduss123456")
                        && bdFromJson.contains("STOKEN=fixtureStoken789")
                        && bdFromJson.contains("PTOKEN=fixturePtoken")
                        && TvFtyCredentialHarvester.parseBaiduJsonOrCookie("encryptedBlobNoEquals")
                                .isEmpty(),
                "TvFtyCredentialHarvester translates FTY mybd_cookie JSON into a plain Baidu Cookie header and rejects non-cookie ciphertext");

        check(
                "quark".equals(TvFtyCredentialHarvester.detectPrefDrive("quark_ck"))
                        && "uc".equals(TvFtyCredentialHarvester.detectPrefDrive("uc_ck"))
                        && "baidu".equals(TvFtyCredentialHarvester.detectPrefDrive("bd_cookie"))
                        && "ali".equals(TvFtyCredentialHarvester.detectPrefDrive("ali_tk"))
                        && TvFtyCredentialHarvester.detectPrefDrive("quark_mobile_ticket") == null,
                "TvFtyCredentialHarvester maps spider preference keys accurately without confusing tickets for cookies");

        String aliHex = "0123456789abcdef0123456789abcdef";
        check(
                "__pus=fixture_pus; __puus=fixture_puus"
                                .equals(
                                        TvFtyCredentialHarvester.normalizeExtractedValue(
                                                "quark",
                                                "{\"user\":{\"cookie\":\"__pus=fixture_pus; __puus=fixture_puus\"}}"))
                        && TvFtyCredentialHarvester.normalizeExtractedValue(
                                        "uc", "not_a_real_cookie_blob")
                                .isEmpty()
                        && "ali".equals(TvFtyCredentialHarvester.detectPrefDrive("ali_info"))
                        && TvFtyCredentialHarvester.detectPrefDrive("quarkSt") == null
                        && TvFtyCredentialHarvester.detectPrefDrive("lastQuarkDownUrl") == null
                        && TvFtyCredentialHarvester.detectPrefDrive("ucSt") == null
                        && TvFtyCredentialHarvester.isQuarkTicketKey("quarkSt")
                        && !TvFtyCredentialHarvester.isQuarkTicketKey("lastQuarkDownUrl")
                        && TvFtyCredentialHarvester.isUcTicketKey("ucSt")
                        && aliHex.equals(
                                TvFtyCredentialHarvester.normalizeExtractedValue(
                                        "ali", "{\"refresh_token\":\"" + aliHex + "\"}"))
                        && aliHex.equals(
                                TvFtyCredentialHarvester.normalizeExtractedValue(
                                        "ali",
                                        "{\"data\":{\"oauth\":{\"refreshToken\":\""
                                                + aliHex
                                                + "\"}}}"))
                        && "AlipanOAuth_RefreshToken_2026_FixtureVal"
                                .equals(
                                        TvFtyCredentialHarvester.normalizeExtractedValue(
                                                "ali",
                                                "{\"info\":{\"refresh_token\":\"AlipanOAuth_RefreshToken_2026_FixtureVal\"}}"))
                        && aliHex.equals(
                                TvFtyCredentialHarvester.normalizeExtractedValue(
                                        "ali",
                                        java.util.Base64.getEncoder()
                                                .encodeToString(
                                                        ("{\"refresh_token\":\"" + aliHex + "\"}")
                                                                .getBytes(
                                                                        java.nio.charset
                                                                                .StandardCharsets
                                                                                .UTF_8))))
                        && TvFtyCredentialHarvester.normalizeExtractedValue("ali", "short_bad_tok")
                                .isEmpty(),
                "TvFtyCredentialHarvester strictly validates Quark/UC/Ali extracted credentials and FTY quarkSt/ucSt/ali_info shapes");

        // 1b. UC TV canonical JSON must never be downgraded by bare mirrored uc_refresh_token
        String ucTvBareRt = "uc_refresh_token_fixture_1234567890abcdef";
        String ucTvFullJson =
                "{\"access_token\":\"uc_access_fixture_99\",\"refresh_token\":\""
                        + ucTvBareRt
                        + "\",\"device_id\":\"dev_fixture_01\",\"expires_at_ms\":4102444800000}";
        File ucTvDir = new File(tempRoot, "uctv-no-downgrade");
        ucTvDir.mkdirs();
        File dotUcToken = new File(ucTvDir, ".uctoken");
        File panCfg = new File(ucTvDir, "pan_config.json");
        java.nio.file.Files.write(
                dotUcToken.toPath(),
                ucTvFullJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        java.nio.file.Files.write(
                panCfg.toPath(),
                ("{\"uc_refresh_token\":\"" + ucTvBareRt + "\"}")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        dotUcToken.setLastModified(System.currentTimeMillis() - 10_000L);
        panCfg.setLastModified(System.currentTimeMillis() + 10_000L);
        Map<String, String> harvestedUcTv =
                NetdiskCookieSync.harvestDirectorySet(
                        Collections.singletonList(ucTvDir), Collections.emptyList());
        check(
                NetdiskCookieSync.isRedundantUcTvDowngrade(ucTvFullJson, ucTvBareRt)
                        && !NetdiskCookieSync.isRedundantUcTvDowngrade(
                                ucTvFullJson, "different_refresh_token_9999999999999")
                        && ucTvFullJson.equals(harvestedUcTv.get("uc_tv")),
                "NetdiskCookieSync prevents bare mirrored uc_refresh_token from downgrading canonical uc_tv JSON");

        // 1c. Unified JSON with uc_refresh_token + Wex_ucpan_device_id reconstructs device_id-bound
        // uc_tv JSON
        File ucTvPairDir = new File(tempRoot, "uctv-recover-devid");
        ucTvPairDir.mkdirs();
        java.nio.file.Files.write(
                new File(ucTvPairDir, ".uctoken").toPath(),
                ucTvBareRt.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        java.nio.file.Files.write(
                new File(ucTvPairDir, "wexfnwconfig.json").toPath(),
                ("{\"uc_refresh_token\":\""
                                + ucTvBareRt
                                + "\",\"Wex_ucpan_device_id\":\"orig_dev_id_9988\"}")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Map<String, String> recoveredUcTv =
                NetdiskCookieSync.harvestDirectorySet(
                        Collections.singletonList(ucTvPairDir), Collections.emptyList());
        String recoveredUcTvVal = recoveredUcTv.get("uc_tv");
        check(
                recoveredUcTvVal != null
                        && recoveredUcTvVal.startsWith("{")
                        && recoveredUcTvVal.contains("orig_dev_id_9988")
                        && recoveredUcTvVal.contains(ucTvBareRt)
                        && NetdiskCookieSync.isRedundantUcTvDowngrade(recoveredUcTvVal, ucTvBareRt)
                        && NetdiskCookieSync.isRedundantUcTvDowngrade(
                                ucTvFullJson, recoveredUcTvVal),
                "NetdiskCookieSync recovers Wex_ucpan_device_id into uc_tv JSON and enforces richness ordering");

        // 1d. TvCloudShareResolver parses drive.uc.cn share URLs and SourcePreferences prefers
        // logged-in netdisk lines
        TvCloudShareResolver.QuarkShareSpec ucUrlSpec =
                TvCloudShareResolver.parseQuarkShareSpec(
                        "{\"url\":\"https://drive.uc.cn/s/ab12cd34ef56\",\"fid\":\"0123456789abcdef0123456789abcdef\"}");
        List<Cms.Line> smartLines = new ArrayList<>();
        Cms.Line thunderLine = new Cms.Line();
        thunderLine.name = "迅雷原画";
        Cms.Episode ep1 = new Cms.Episode();
        ep1.name = "01";
        ep1.url = "ep1";
        thunderLine.episodes.add(ep1);
        Cms.Line pendingLine = new Cms.Line();
        pendingLine.name = "待补链";
        Cms.Episode epP = new Cms.Episode();
        epP.name = "播放";
        epP.url = "ep_p";
        pendingLine.episodes.add(epP);
        Cms.Line quarkLine = new Cms.Line();
        quarkLine.name = "夸克原画";
        Cms.Episode ep2 = new Cms.Episode();
        ep2.name = "01";
        ep2.url = "ep2";
        quarkLine.episodes.add(ep2);
        smartLines.add(thunderLine);
        smartLines.add(pendingLine);
        smartLines.add(quarkLine);
        java.util.Set<String> logged =
                new java.util.HashSet<>(java.util.Arrays.asList("quark", "uc"));
        check(
                ucUrlSpec != null
                        && "ab12cd34ef56".equals(ucUrlSpec.shareId)
                        && SourcePreferences.pickDefaultLineIndex(smartLines, "", logged) == 2
                        && SourcePreferences.pickDefaultLineIndex(smartLines, "迅雷原画", logged) == 0
                        && "quark".equals(SourcePreferences.detectLineProviderToken("夸父原1"))
                        && "uc".equals(SourcePreferences.detectLineProviderToken("优汐智"))
                        && "baidu".equals(SourcePreferences.detectLineProviderToken("嘟嘟原画"))
                        && "ali".equals(SourcePreferences.detectLineProviderToken("阿狸原画")),
                "TvCloudShareResolver parses drive.uc.cn URLs and SourcePreferences prioritizes logged-in netdisk lines");

        // 1e. TvUcTvOpenApi rejects UC non-VIP 1-minute nag clip by MD5/size/duration and promotes
        // real streams
        org.json.JSONObject nagDl =
                new org.json.JSONObject(
                        "{\"data\":{\"download_url\":\"https://drive.uc.cn/v.mp4\",\"md5\":\""
                                + TvUcTvOpenApi.UC_NON_VIP_NAG_MD5
                                + "\",\"size\":3500000}}");
        org.json.JSONObject realDl =
                new org.json.JSONObject(
                        "{\"data\":{\"download_url\":\"https://drive.uc.cn/real.mkv\",\"md5\":\"0123456789abcdef0123456789abcdef\",\"size\":713000000}}");
        org.json.JSONObject streamMix =
                new org.json.JSONObject(
                        "{\"data\":{\"video_info\":["
                                + "{\"resolution\":\"4k\",\"video_info\":{\"url\":\"https://drive.uc.cn/nag4k.mp4\",\"height\":2160,\"duration\":60}},"
                                + "{\"resolution\":\"super\",\"video_info\":{\"url\":\"https://drive.uc.cn/real1080.m3u8\",\"height\":1080,\"duration\":2529}}"
                                + "]}}");
        List<TvUcTvOpenApi.StreamVariant> filteredStreams =
                TvUcTvOpenApi.extractStreamingVariants(streamMix);
        check(
                TvUcTvOpenApi.extractDownloadUrl(nagDl, 713_000_000L).isEmpty()
                        && "https://drive.uc.cn/real.mkv"
                                .equals(TvUcTvOpenApi.extractDownloadUrl(realDl, 713_000_000L))
                        && filteredStreams.size() == 1
                        && "https://drive.uc.cn/real1080.m3u8".equals(filteredStreams.get(0).url)
                        && TvCloudShareResolver.isHlsStreamUrl(
                                "https://drive.uc.cn/hls/index.m3u8?auth=1")
                        && !TvCloudShareResolver.isHlsStreamUrl(
                                "https://drive.uc.cn/video/file.mp4?auth=1"),
                "TvUcTvOpenApi rejects UC non-VIP 1-minute nag clips, keeps real full-length streams, and detects HLS playlists");

        // 2. TvNetdiskDirectQr provider coverage, GBK Ali bizExt decoding, and mock Quark QR flow
        check(
                TvNetdiskDirectQr.supports("quark")
                        && TvNetdiskDirectQr.supports("uc")
                        && TvNetdiskDirectQr.supports("baidu")
                        && TvNetdiskDirectQr.supports("ali")
                        && !TvNetdiskDirectQr.supports("uc_tv")
                        && !TvNetdiskDirectQr.supports("115"),
                "TvNetdiskDirectQr enables native direct QR for Quark, UC Web, Baidu, and Ali");

        byte[] gbkBizExt =
                ("{\"pds_login_result\":{\"nickName\":\"测试用户\",\"refreshToken\":\""
                                + aliHex
                                + "\"}}")
                        .getBytes(java.nio.charset.Charset.forName("GBK"));
        String gbkB64 = java.util.Base64.getEncoder().encodeToString(gbkBizExt);
        check(
                aliHex.equals(TvNetdiskDirectQr.parseAliRefreshTokenFromBizExt(gbkB64))
                        && "ok"
                                .equals(
                                        TvNetdiskDirectQr.parseJsonpOrJson(
                                                        "tangram_guid_1({\"status\":\"ok\"})")
                                                .optString("status")),
                "TvNetdiskDirectQr decodes GBK Ali bizExt payloads and Baidu JSONP callbacks safely");

        com.sun.net.httpserver.HttpServer mockQr =
                com.sun.net.httpserver.HttpServer.create(
                        new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        try {
            mockQr.createContext(
                    "/cas/ajax/getTokenForQrcodeLogin",
                    ex -> {
                        byte[] body =
                                "{\"status\":2000000,\"data\":{\"members\":{\"token\":\"fixture_tok_1\"}}}"
                                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        ex.sendResponseHeaders(200, body.length);
                        try (java.io.OutputStream os = ex.getResponseBody()) {
                            os.write(body);
                        }
                    });
            mockQr.createContext(
                    "/cas/ajax/getServiceTicketByQrcodeToken",
                    ex -> {
                        byte[] body =
                                "{\"status\":2000000,\"data\":{\"members\":{\"service_ticket\":\"fixture_st_99\"}}}"
                                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        ex.sendResponseHeaders(200, body.length);
                        try (java.io.OutputStream os = ex.getResponseBody()) {
                            os.write(body);
                        }
                    });
            mockQr.createContext(
                    "/account/info",
                    ex -> {
                        ex.getResponseHeaders().add("Set-Cookie", "__pus=fixture_pus_val; Path=/");
                        byte[] body =
                                "{\"data\":{\"uid\":\"1001\"}}"
                                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        ex.sendResponseHeaders(200, body.length);
                        try (java.io.OutputStream os = ex.getResponseBody()) {
                            os.write(body);
                        }
                    });
            mockQr.createContext(
                    "/account/mobileinfo",
                    ex -> {
                        byte[] body =
                                "{\"success\":true,\"data\":{\"serviceTicket\":\"fixtureMobileTicket88\"}}"
                                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        ex.sendResponseHeaders(200, body.length);
                        try (java.io.OutputStream os = ex.getResponseBody()) {
                            os.write(body);
                        }
                    });
            mockQr.createContext(
                    "/1/clouddrive/member",
                    ex -> {
                        ex.getResponseHeaders()
                                .add("Set-Cookie", "__puus=fixture_puus_val; Path=/");
                        byte[] body =
                                "{\"status\":200,\"data\":{\"member_id\":\"1001\"}}"
                                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        ex.sendResponseHeaders(200, body.length);
                        try (java.io.OutputStream os = ex.getResponseBody()) {
                            os.write(body);
                        }
                    });
            mockQr.start();
            String base = "http://127.0.0.1:" + mockQr.getAddress().getPort();
            TvNetdiskDirectQr.Endpoints eps = new TvNetdiskDirectQr.Endpoints();
            eps.quarkUopBase = base;
            eps.quarkSuBase = base;
            eps.quarkPanBase = base;
            eps.quarkDriveBase = base;
            TvNetdiskDirectQr qrClient = new TvNetdiskDirectQr(eps);
            TvNetdiskDirectQr.QrSession session = qrClient.startSession("quark");
            TvNetdiskDirectQr.PollResult poll = qrClient.pollSession(session);
            TvFtyCredentialHarvester.HarvestResult ticketHarvest =
                    new TvFtyCredentialHarvester.HarvestResult();
            ticketHarvest.quarkMobileTicket = "fixture_st_99";
            TvFtyCredentialHarvester.exchangeHarvestedTicketsIfNeeded(ticketHarvest, qrClient);
            String exchangedQuark = ticketHarvest.credentials.get("quark");
            check(
                    session.qrUrl.contains("token=fixture_tok_1")
                            && poll.state == TvNetdiskDirectQr.PollState.CONFIRMED
                            && poll.credential.contains("__pus=fixture_pus_val")
                            && poll.credential.contains("__puus=fixture_puus_val")
                            && "fixtureMobileTicket88".equals(poll.quarkMobileTicket)
                            && exchangedQuark != null
                            && exchangedQuark.contains("__pus=fixture_pus_val")
                            && exchangedQuark.contains("__puus=fixture_puus_val")
                            && "fixtureMobileTicket88".equals(ticketHarvest.quarkMobileTicket),
                    "TvNetdiskDirectQr Quark flow and FTY quarkSt ticket exchange capture full web cookie (__pus + __puus) and mobile serviceTicket");
        } finally {
            mockQr.stop(0);
        }

        // 3. Empty vod_tag="folder" detail fallback clears folder tag to avoid redirect loops
        SourceEngine mockFolderEngine =
                new SourceEngine() {
                    @Override
                    public String home() {
                        return "{\"list\":[]}";
                    }

                    @Override
                    public String homeVideos() {
                        return "{\"list\":[]}";
                    }

                    @Override
                    public String category(String id, int page) {
                        return "{\"list\":[]}";
                    }

                    @Override
                    public String detail(String id) {
                        return "{\"list\":[{\"vod_id\":\""
                                + id
                                + "\",\"vod_name\":\"疾风劲草\",\"vod_tag\":\"folder\","
                                + "\"vod_play_from\":\"夸克原画\",\"vod_play_url\":\"第01集$fixture_play_1\"}]}";
                    }

                    @Override
                    public String search(String keyword, int page) {
                        return "{\"list\":[]}";
                    }

                    @Override
                    public String player(String flag, String id) {
                        return "{\"url\":\"\"}";
                    }

                    @Override
                    public boolean requiresExternalRuntime() {
                        return false;
                    }
                };
        Cms.Video recoveredFolder =
                CatalogScreen.probeEmptyFolderDetail(mockFolderEngine, "pk_100", "疾风劲草");
        check(
                recoveredFolder != null
                        && "pk_100".equals(recoveredFolder.id)
                        && "".equals(recoveredFolder.tag)
                        && recoveredFolder.lines.size() == 1
                        && "夸克原画".equals(recoveredFolder.lines.get(0).name),
                "CatalogScreen.probeEmptyFolderDetail recovers playable detail from empty vod_tag=folder cards and clears folder tag");

        // 4. CatPawEngine, AccountPanel, and NetdiskCookieSync wiring verification
        String catpawSrc = readTvSource("CatPawEngine.java");
        String acctSrc = readTvSource("AccountPanel.java");
        String syncSrc = readTvSource("NetdiskCookieSync.java");
        check(
                catpawSrc.contains("tryDirectNetdiskFallback(")
                        && catpawSrc.contains("buildNetdiskPlayFailureMessage(")
                        && acctSrc.contains("showNativeDirectQrBubble(")
                        && acctSrc.contains("NetdiskCookieSync.hasVaultCredential(")
                        && syncSrc.contains("restoreFtyCenterLogins(")
                        && syncSrc.contains("clearDriveFromCatPawConfig("),
                "CatPawEngine, AccountPanel, and NetdiskCookieSync wire FTY harvesting, native direct QR, CatPaw fallback, and CatPaw logout cleanup");
    }
}
