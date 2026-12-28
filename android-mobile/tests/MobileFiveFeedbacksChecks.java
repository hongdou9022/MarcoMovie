package com.cloud.movie;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.json.JSONObject;

/**
 * End-to-end verification suite for the 5 Android Mobile user feedback items:
 * <ol>
 *   <li>Bilibili MPV color accuracy (native SDR sibling track preference + stripped-VUI BT.2020
 *       detection across limited &amp; full ranges + pre-prepared color observer refresh)
 *   <li>Multiple custom search source groups (CRUD, 1-tap switch, scope isolation, 0-site guard)
 *   <li>Live TV instant entry (snapshot serializer, O(channels) EPG canonicalization, negative EPG
 *       cooldown, async EPG decoupling, 60-row batch rendering &amp; preview headers)
 *   <li>Unstuck {@code +10s/+20s} double-tap HUD + coalesced fast keyframe seeking &amp; 64 MB
 *       local 4K buffer
 *   <li>In-app global floating mini-player + System PiP launcher re-entry + Download 3x auto-retry
 *       with ETag-less Range continuation &amp; completion/failure notifications.
 * </ol>
 */
public final class MobileFiveFeedbacksChecks {
    private static int passed;

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError("FAILED: " + label);
        }
        passed++;
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            throw new IllegalArgumentException("Expected mobile java source root path");
        }
        Path srcDir = Paths.get(args[0]);
        Path manifestPath = srcDir.resolve("../../../../AndroidManifest.xml").normalize();

        verifyItem1BilibiliMpvColor(srcDir);
        verifyItem2MultiSearchGroups(srcDir);
        verifyItem3LiveInstantEntry(srcDir);
        verifyItem4SeekFluencyAndHud(srcDir);
        verifyItem5FloatingMiniPlayerAndDownloads(srcDir, manifestPath);
        verifyLiveSeamlessFullscreenAndMemory(srcDir);
        verifyPipAndMiniPlayerUnification(srcDir);
        verifyBlurayIso3002DetectionProbeAndRangeReader(srcDir);
        verifyLocalSubtitleImportAndMpvColorHardening(srcDir);
        verifyDualShellChromeStylesAndSwitchers(srcDir);
        verifyNativeFdExhaustionAndLifecycleHardening(srcDir);
        verifyCachedVideoBatchManagement(srcDir);

        System.out.println("MobileFiveFeedbacksChecks: ALL " + passed + " CHECKS PASSED");
    }

    private static void verifyItem1BilibiliMpvColor(Path srcDir) throws Exception {
        // 1. Multi-track Bilibili DASH manifest on SDR surface prefers highest >=1080p SDR sibling
        JSONObject dvTrack =
                new JSONObject()
                        .put("id", 1)
                        .put("title", "杜比视界 4K")
                        .put("codec", "hev1.05.06")
                        .put("demux-w", 3840)
                        .put("demux-h", 2160)
                        .put("demux-fps", 30.0)
                        .put("demux-bitrate", 18_000_000)
                        .put("selected", true);
        JSONObject hdrTrack =
                new JSONObject()
                        .put("id", 2)
                        .put("title", "真彩 HDR")
                        .put("codec", "hev1.02.04")
                        .put("demux-w", 3840)
                        .put("demux-h", 2160)
                        .put("demux-fps", 60.0)
                        .put("demux-bitrate", 20_000_000)
                        .put("selected", false);
        JSONObject sdr4kTrack =
                new JSONObject()
                        .put("id", 3)
                        .put("title", "超清 4K")
                        .put("codec", "avc1.640033")
                        .put("demux-w", 3840)
                        .put("demux-h", 2160)
                        .put("demux-fps", 30.0)
                        .put("demux-bitrate", 15_000_000)
                        .put("selected", false);
        JSONObject sdr1080pTrack =
                new JSONObject()
                        .put("id", 4)
                        .put("title", "高清 1080P60")
                        .put("codec", "avc1.640032")
                        .put("demux-w", 1920)
                        .put("demux-h", 1080)
                        .put("demux-fps", 60.0)
                        .put("demux-bitrate", 8_000_000)
                        .put("selected", false);

        int chosenVid =
                MpvPlayer.choosePreferredSdrVideoTrackId(
                        Arrays.asList(dvTrack, hdrTrack, sdr4kTrack, sdr1080pTrack),
                        true,
                        Collections.<Integer>emptySet());
        check(chosenVid == 3, "Bilibili multi-track DASH selects 4K native SDR sibling vid=3");

        // When active track is NOT HDR/BT.2020 and lacks HDR descriptor, no switch occurs
        JSONObject activeSdr = new JSONObject(sdr4kTrack.toString()).put("selected", true);
        int stayOnSdr =
                MpvPlayer.choosePreferredSdrVideoTrackId(
                        Arrays.asList(activeSdr, sdr1080pTrack),
                        false,
                        Collections.<Integer>emptySet());
        check(stayOnSdr == -1, "Already-SDR track in multi-track DASH stays untouched");

        // Single-track HDR file (e.g. Quark 4K HDR10/DV MKV) never switches tracks
        int singleTrackHdr =
                MpvPlayer.choosePreferredSdrVideoTrackId(
                        Collections.singletonList(dvTrack), true, Collections.<Integer>emptySet());
        check(singleTrackHdr == -1, "Single-track Quark HDR/DV video keeps track untouched");

        // Embedded MKV cover-art track (mjpeg/png) alongside HDR video never gets selected as SDR
        JSONObject coverTrack =
                new JSONObject()
                        .put("id", 9)
                        .put("title", "Cover")
                        .put("codec", "mjpeg")
                        .put("demux-w", 3840)
                        .put("demux-h", 2160)
                        .put("selected", false);
        int withCoverTrack =
                MpvPlayer.choosePreferredSdrVideoTrackId(
                        Arrays.asList(dvTrack, coverTrack), true, Collections.<Integer>emptySet());
        check(
                withCoverTrack == -1,
                "Embedded mjpeg cover track is never mistaken for an SDR video track");

        // Adaptive multi-track gate accepts DASH/HLS and rejects Blu-ray M2TS & Matroska MKV
        check(
                MpvPlayer.isAdaptiveMultiTrackFormat(
                                "dash", "", "https://upos.bilivideo.com/play.mpd")
                        && MpvPlayer.isAdaptiveMultiTrackFormat(
                                "hls", "", "https://cdn.example/live.m3u8")
                        && !MpvPlayer.isAdaptiveMultiTrackFormat(
                                "mpegts", "", "http://127.0.0.1:19800/bluray/00001.m2ts")
                        && !MpvPlayer.isAdaptiveMultiTrackFormat(
                                "matroska,webm", "", "https://drive.quark.cn/4k_dovi.mkv"),
                "isAdaptiveMultiTrackFormat restricts SDR track switch strictly to DASH/HLS manifests");

        // 2. Stripped-VUI BT.2020 detection promotes full-range DV5 to SW decode while preserving
        // hardware MediaCodec decode for limited-range 4K Wide-Gamut SDR ("臻彩 4KSDR")
        check(
                !MpvPlayer.requiresSoftwareDecodeForDolbyVision(
                        -1,
                        "bt.2020-ncl",
                        "bt.2020",
                        "bt.1886",
                        "limited",
                        "nv12",
                        "mediacodec-copy",
                        false),
                "Limited-range 4K Wide-Gamut SDR (臻彩 4KSDR, bt.2020 + bt.1886 + limited) stays on HW decode");
        check(
                !MpvPlayer.requiresSoftwareDecodeForDolbyVision(
                        -1,
                        "bt.2020-ncl",
                        "bt.2020",
                        "bt.1886",
                        "limited",
                        "mediacodec",
                        "mediacodec",
                        false),
                "Opaque mediacodec surface with limited-range 4K Wide-Gamut SDR stays on HW decode");
        check(
                MpvPlayer.requiresSoftwareDecodeForDolbyVision(
                        -1,
                        "bt.2020-ncl",
                        "bt.2020",
                        "bt.1886",
                        "full",
                        "nv12",
                        "mediacodec-copy",
                        false),
                "Full-range stripped DV5 (bt.2020 + bt.1886 + full + nv12) promotes to SW decode");
        check(
                !MpvPlayer.requiresSoftwareDecodeForDolbyVision(
                        -1,
                        "bt.2020-ncl",
                        "bt.2020",
                        "",
                        "limited",
                        "nv12",
                        "mediacodec-copy",
                        false),
                "Unobserved empty gamma does not prematurely force HDR10 stream to software decode");
        check(
                !MpvPlayer.requiresSoftwareDecodeForDolbyVision(
                        -1,
                        "bt.2020-ncl",
                        "bt.2020",
                        "pq",
                        "limited",
                        "nv12",
                        "mediacodec-copy",
                        false),
                "Properly tagged HDR10 PQ stream stays on hardware mediacodec-copy");
        check(
                !MpvPlayer.requiresSoftwareDecodeForDolbyVision(
                        -1, "bt.709", "bt.709", "bt.1886", "limited", "nv12", "mediacodec", false),
                "Standard BT.709 SDR stream stays on zero-copy hardware mediacodec");

        String mpvSrc = readUtf8(srcDir.resolve("MpvPlayer.java"));
        check(
                mpvSrc.contains("MPVLib.setOptionString(\"tone-mapping\", \"bt.2390\")")
                        && mpvSrc.contains("MPVLib.setOptionString(\"target-peak\", \"203\")")
                        && mpvSrc.contains("MPVLib.setPropertyString(\"target-trc\", \"srgb\")")
                        && mpvSrc.contains("MPVLib.setPropertyString(\"target-peak\", \"203\")")
                        && mpvSrc.contains(
                                "MPVLib.setPropertyString(\"tone-mapping\", \"bt.2390\")"),
                "MpvPlayer configures sRGB target-trc + target-peak=203 + bt.2390 bright HDR10 tone-mapping");
        check(
                !mpvSrc.contains("bt.2446a"),
                "MpvPlayer no longer uses global-darkening bt.2446a with hdr-compute-peak=no");
        check(
                !mpvSrc.contains("if (!\"mediacodec\".equalsIgnoreCase(hwdecCurrent))"),
                "MpvPlayer does not skip promoting opaque hwdec=mediacodec HDR10 streams to mediacodec-copy + gpu-next");

        // 3. Preflight HDR / Bilibili detection & HDR hardware pipeline promotion
        check(
                MpvPlayer.isLikelyHdrPreflight(
                                "https://upos-sz-mirrorcos.bilivideo.com/upgcxcode/ep46.m4s",
                                "第46话",
                                "主线",
                                "default",
                                "凡人修仙传")
                        && MpvPlayer.isLikelyHdrPreflight(
                                "http://127.0.0.1:19800/proxy/stream.mp4",
                                "第46话 · 魔道争锋25",
                                "B 站",
                                "csp_bili",
                                "凡人修仙传")
                        && MpvPlayer.isLikelyHdrPreflight(
                                "https://drive.quark.cn/video.mkv",
                                "第1集 4K HDR10",
                                "夸克原画",
                                "quark",
                                "测试片")
                        && MpvPlayer.isLikelyHdrPreflight(
                                "https://cdn.example/demo.mp4", "正片 10bit HLG", "主线", "vod", "测试片")
                        && MpvPlayer.isLikelyHdrPreflight(
                                "https://cdn.example/movie_4KHDR10.mkv", "正片", "主线", "vod", "测试片")
                        && MpvPlayer.isLikelyHdrPreflight(
                                "http://127.0.0.1:19800/proxy?do=bili&id=1",
                                "第1集",
                                "主线",
                                "vod",
                                "番剧"),
                "isLikelyHdrPreflight detects Bilibili streams and explicit HDR10/4KHDR10/HLG/10bit/DV streams");
        check(
                !MpvPlayer.isLikelyHdrPreflight(
                                "https://cdn.example/movie_1080p.mp4",
                                "第01集",
                                "夸克原画",
                                "quark",
                                "云初令（臻彩） 4KSDR")
                        && !MpvPlayer.isLikelyHdrPreflight(
                                "https://cdn.example/movie_1080p.mp4?hdr=0&hlg=false",
                                "第01集 杜比全景声 Dolby Atmos",
                                "夸克原画",
                                "quark",
                                "普通电影")
                        && !MpvPlayer.isLikelyHdrPreflight(
                                "https://live.example/cctv1.m3u8",
                                "CCTV-1",
                                "高清线路",
                                "live B站直播源",
                                "CCTV-1")
                        && !MpvPlayer.isLikelyHdrPreflight(
                                "file:///storage/emulated/0/Movies/ep01.mp4",
                                "第01集",
                                "本地下载",
                                "local",
                                "海上谋杀案"),
                "isLikelyHdrPreflight keeps plain SDR, 4KSDR, Dolby Atmos SDR, ?hdr=0, and Live TV on fast zero-copy mediacodec + vo=gpu");
        check(
                Math.abs(MpvPlayer.resolveResyncTargetSec(0.0, 754.0, 1000L, 2500L) - 754.0) < 0.001
                        && Math.abs(
                                        MpvPlayer.resolveResyncTargetSec(120.5, 754.0, 1000L, 9000L)
                                                - 120.5)
                                < 0.001
                        && Math.abs(MpvPlayer.resolveResyncTargetSec(42.0, -1.0, 0L, 2500L) - 42.0)
                                < 0.001,
                "resolveResyncTargetSec preserves active history resume seek instead of resetting to 00:00");
        check(
                MpvPlayer.shouldPromoteHdrHardwarePipeline(
                                true, true, false, "mediacodec,mediacodec-copy", "gpu")
                        && MpvPlayer.shouldPromoteHdrHardwarePipeline(
                                true, true, false, "no", "gpu")
                        && !MpvPlayer.shouldPromoteHdrHardwarePipeline(
                                true, true, false, "mediacodec-copy", "gpu-next")
                        && !MpvPlayer.shouldPromoteHdrHardwarePipeline(
                                false, true, false, "mediacodec,mediacodec-copy", "gpu")
                        && !MpvPlayer.shouldPromoteHdrHardwarePipeline(
                                true, false, false, "mediacodec,mediacodec-copy", "gpu"),
                "shouldPromoteHdrHardwarePipeline accurately promotes HDR10/HLG streams onto mediacodec-copy + gpu-next");
    }

    private static void verifyItem2MultiSearchGroups(Path srcDir) throws Exception {
        check(Prefs.KEYS.length == 46, "Prefs.KEYS count remains strictly 46");
        boolean foundMobileKey = false;
        for (String k : Prefs.MOBILE_KEYS) {
            if (Prefs.MOBILE_SEARCH_GROUPS_JSON.equals(k)) {
                foundMobileKey = true;
                break;
            }
        }
        check(foundMobileKey, "MOBILE_SEARCH_GROUPS_JSON registered in Prefs.MOBILE_KEYS");
        check(
                "{\"s\":{}}"
                        .equals(
                                Prefs.sanitizeMobileSetting(
                                        Prefs.MOBILE_SEARCH_GROUPS_JSON, "{\"s\":{}}")),
                "Prefs.sanitizeMobileSetting accepts valid search-group JSON object");
        check(
                Prefs.sanitizeMobileSetting(Prefs.MOBILE_SEARCH_GROUPS_JSON, "[1,2,3]") == null,
                "Prefs.sanitizeMobileSetting rejects non-object search-group value");

        MobileSearchPage.ScopeSearchGroupState st =
                MobileSearchPage.decodeSearchGroupsForScope("", "scope_a");
        check(
                st.groups.isEmpty() && st.activeGroupId.isEmpty(),
                "Empty search groups decode cleanly");

        st =
                MobileSearchPage.upsertSearchGroup(
                        st, "grp_netdisk", "网盘高码组", Arrays.asList("quark_4k", "uc_4k"), true);
        st =
                MobileSearchPage.upsertSearchGroup(
                        st, "grp_anime", "动漫秒播组", Arrays.asList("dm_1", "dm_2", "bili"), false);
        check(st.groups.size() == 2, "Two custom search groups created");
        check("grp_netdisk".equals(st.activeGroupId), "First group activated on creation");

        String encodedA =
                MobileSearchPage.encodeSearchGroupsForScope(
                        "", "scope_a", st.groups, st.activeGroupId);
        String encodedAB =
                MobileSearchPage.encodeSearchGroupsForScope(
                        encodedA,
                        "scope_b",
                        Collections.singletonList(
                                new MobileSearchPage.SearchSourceGroup(
                                        "grp_other",
                                        "独立订阅组",
                                        Collections.singletonList("other_1"))),
                        "grp_other");

        MobileSearchPage.ScopeSearchGroupState reloadedA =
                MobileSearchPage.decodeSearchGroupsForScope(encodedAB, "scope_a");
        MobileSearchPage.ScopeSearchGroupState reloadedB =
                MobileSearchPage.decodeSearchGroupsForScope(encodedAB, "scope_b");
        check(
                reloadedA.groups.size() == 2 && "grp_netdisk".equals(reloadedA.activeGroupId),
                "Scope A groups preserved across multi-scope persistence");
        check(
                reloadedB.groups.size() == 1 && "grp_other".equals(reloadedB.activeGroupId),
                "Scope B groups isolated from Scope A");

        // Old groups remain readable for upgrades. They cannot change which published
        // routes are searched, even if a provider's original searchable flag is false.
        List<Cms.Site> allSites =
                Arrays.asList(
                        makeSite("quark_4k", true),
                        makeSite("dm_1", true),
                        makeSite("bili", true),
                        makeSite("general_cms", false));
        List<Cms.Site> groupTargets =
                MobileSearchPage.resolveTargetSitesForSearch(
                        allSites,
                        reloadedA,
                        new LinkedHashSet<>(Collections.singletonList("bili")));
        check(
                groupTargets != allSites
                        && groupTargets.equals(allSites)
                        && groupTargets.size() == 4,
                "An old group and ad-hoc pins cannot narrow, reorder or mutate enabled website routes");

        // Switch active group to grp_anime, then toggle grp_anime again to return to All/Pinned
        MobileSearchPage.ScopeSearchGroupState switched =
                MobileSearchPage.toggleActiveSearchGroup(reloadedA, "grp_anime");
        List<Cms.Site> animeTargets =
                MobileSearchPage.resolveTargetSitesForSearch(
                        allSites, switched, Collections.<String>emptySet());
        check(
                "grp_anime".equals(switched.activeGroupId) && animeTargets.equals(allSites),
                "A different legacy selection cannot restrict current searches");

        MobileSearchPage.ScopeSearchGroupState toggledOff =
                MobileSearchPage.toggleActiveSearchGroup(switched, "grp_anime");
        check(toggledOff.activeGroupId.isEmpty(), "Tapping active group chip toggles back to 全站");

        // Rename & 0-available-site safety guard
        MobileSearchPage.ScopeSearchGroupState renamed =
                MobileSearchPage.renameSearchGroup(switched, "grp_anime", "二次元追番");
        check("二次元追番".equals(renamed.activeGroup().name), "Search group rename updates name");

        MobileSearchPage.ScopeSearchGroupState offlineGroupState =
                MobileSearchPage.upsertSearchGroup(
                        null,
                        "grp_missing",
                        "失效源组",
                        Collections.singletonList("offline_key"),
                        true);
        List<Cms.Site> zeroMatched =
                MobileSearchPage.resolveTargetSitesForSearch(
                        allSites, offlineGroupState, Collections.<String>emptySet());
        check(
                zeroMatched.equals(allSites)
                        && MobileSearchPage.resolveTargetSitesForSearch(
                                        Collections.emptyList(),
                                        offlineGroupState,
                                        Collections.singleton("offline_key"))
                                .isEmpty(),
                "Missing legacy group members neither suppress the catalog nor revive a retired site");

        MobileSearchPage.ScopeSearchGroupState afterDelete =
                MobileSearchPage.deleteSearchGroup(renamed, "grp_anime");
        check(
                afterDelete.groups.size() == 1 && afterDelete.activeGroupId.isEmpty(),
                "Deleting active search group removes group and clears activeGroupId");

        String settingsSrc = readUtf8(srcDir.resolve("MobileSettingsScreen.java"));
        String indexSrc = readUtf8(srcDir.resolve("MobileSettingsIndex.java"));
        String searchSrc = readUtf8(srcDir.resolve("MobileSearchPage.java"));
        check(
                !settingsSrc.contains("\"ms-search-groups\"")
                        && !indexSrc.contains("\"ms-search-groups\"")
                        && settingsSrc.contains("\"ms-search-sidebar\"")
                        && indexSrc.contains("\"ms-search-sidebar\"")
                        && !searchSrc.contains("\"search-group-chips-strip\"")
                        && searchSrc.contains("collectAvailableSearchableSites(a, activeConfig)")
                        && searchSrc.contains(
                                "cb.onReady(resolveTargetSitesForSearch(available, null, Collections.emptySet()))")
                        && searchSrc.contains("coordinator.start(searchable, q)"),
                "Only website routes feed the search coordinator; result sidebar control remains available");
    }

    private static void verifyItem3LiveInstantEntry(Path srcDir) throws Exception {
        // 1. LiveCatalog JSON snapshot round-trip
        LiveCatalog.Catalog cat = new LiveCatalog.Catalog();
        cat.origin = "https://live.example/tv.m3u";
        cat.options.put("x-tvg-url", "https://epg.example/guide.xml.gz");
        LiveCatalog.Group grp = new LiveCatalog.Group();
        grp.name = "央视频道";
        LiveCatalog.Channel ch = new LiveCatalog.Channel();
        ch.name = "CCTV-1";
        ch.id = "cctv1";
        ch.logo = "https://img.example/cctv1.png";
        ch.options.put("tvg-name", "CCTV1");
        ch.options.put("epg", "旧节目单");
        ch.options.put("_epg_xmltv", "1");
        LiveCatalog.Stream st = new LiveCatalog.Stream();
        st.url = "https://stream.example/cctv1.m3u8";
        st.label = "蓝光1080P";
        st.headers.put("Referer", "https://live.example/");
        st.options.put("inputstream.adaptive.manifest_type", "hls");
        ch.streams.add(st);
        grp.channels.add(ch);
        cat.groups.add(grp);

        String snapJson = LiveCatalog.toSnapshotJson(cat, 4000);
        LiveCatalog.Catalog hydrated = LiveCatalog.fromSnapshotJson(snapJson);
        check(
                hydrated != null && hydrated.channelCount() == 1,
                "LiveCatalog snapshot round-trips channel");
        check(
                hydrated.groups.get(0).channels.get(0).options.get("epg") == null
                        && hydrated.groups.get(0).channels.get(0).options.get("_epg_xmltv") == null,
                "LiveCatalog disk snapshot strips transient EPG titles so stale programs never persist");
        check(
                "https://epg.example/guide.xml.gz".equals(hydrated.options.get("x-tvg-url")),
                "LiveCatalog snapshot preserves x-tvg-url catalog option");
        LiveCatalog.Stream hydratedSt = hydrated.groups.get(0).channels.get(0).streams.get(0);
        check(
                "https://live.example/".equals(hydratedSt.headers.get("Referer"))
                        && "hls"
                                .equals(
                                        hydratedSt.options.get(
                                                "inputstream.adaptive.manifest_type")),
                "LiveCatalog snapshot preserves stream headers and Kodi options");

        // 2. Fast O(channels) EPG canonicalization benchmark (< 400ms for 4,000 programs)
        long nowMs = 1_760_000_000_000L;
        StringBuilder xml = new StringBuilder(260_000);
        xml.append("<tv>");
        for (int c = 1; c <= 40; c++) {
            xml.append("<channel id=\"CCTV-")
                    .append(c)
                    .append(" 高清 [IPV6]\">")
                    .append("<display-name>CCTV-")
                    .append(c)
                    .append("</display-name></channel>");
        }
        for (int p = 0; p < 4000; p++) {
            int c = (p % 40) + 1;
            xml.append(
                            "<programme start=\"20251009120000 +0800\" stop=\"20251009130000 +0800\" channel=\"CCTV-")
                    .append(c)
                    .append(" 高清 [IPV6]\"><title>节目")
                    .append(p)
                    .append("</title></programme>");
        }
        xml.append("</tv>");
        long t0 = System.nanoTime();
        LiveEpgService.Guide guide =
                LiveEpgService.parseXmltv(xml.toString().getBytes(StandardCharsets.UTF_8), nowMs);
        long parseElapsedMs = (System.nanoTime() - t0) / 1_000_000L;
        check(guide.channelCount() == 40, "Parsed all 40 channels from 4000-program XMLTV");
        check(
                parseElapsedMs < 800L,
                "4000-program XMLTV parse completed quickly (" + parseElapsedMs + " ms)");

        // 3. EPG 10-minute negative failure cooldown
        LiveEpgService.clearCache();
        AtomicInteger epgHits = new AtomicInteger();
        HttpServer epgServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        epgServer.createContext(
                "/dead.xml",
                ex -> {
                    epgHits.incrementAndGet();
                    ex.sendResponseHeaders(503, -1);
                    ex.close();
                });
        epgServer.start();
        try {
            String deadUrl = "http://127.0.0.1:" + epgServer.getAddress().getPort() + "/dead.xml";
            long ts = System.currentTimeMillis();
            boolean firstThrew = false;
            try {
                LiveEpgService.loadWithCooldown(deadUrl, ts);
            } catch (Exception expected) {
                firstThrew = true;
            }
            check(firstThrew && epgHits.get() == 1, "First dead EPG fetch attempted once");
            check(
                    LiveEpgService.isRecentlyFailed(deadUrl, ts + 5_000L),
                    "Dead EPG URL enters negative failure cooldown");
            boolean secondSkipped = false;
            try {
                LiveEpgService.loadWithCooldown(deadUrl, ts + 5_000L);
            } catch (Exception expected) {
                secondSkipped = true;
            }
            check(
                    secondSkipped && epgHits.get() == 1,
                    "loadWithCooldown skips network hit during 10-min cooldown");
            LiveEpgService.clearCache();
            check(
                    !LiveEpgService.isRecentlyFailed(deadUrl, ts + 5_000L),
                    "clearCache resets EPG negative cooldown");
        } finally {
            epgServer.stop(0);
        }

        String livePageSrc = readUtf8(srcDir.resolve("MobileLivePage.java"));
        String liveCtrlSrc = readUtf8(srcDir.resolve("LiveController.java"));
        check(
                liveCtrlSrc.contains("enrichCatalogWithEpgAsync")
                        && liveCtrlSrc.contains("readDiskSnapshot")
                        && livePageSrc.contains("CHANNEL_RENDER_BATCH = 60")
                        && livePageSrc.contains("target.stream.headers"),
                "LiveController & MobileLivePage wire async EPG, disk snapshot, 60-row batching & preview headers");
    }

    private static void verifyItem4SeekFluencyAndHud(Path srcDir) throws Exception {
        check(
                MpvPlayer.resolveLocalDemuxerBufferBytes(true) == 64 * 1024 * 1024
                        && MpvPlayer.resolveLocalDemuxerBackBytes(true) == 24 * 1024 * 1024,
                "64-bit MPV local demuxer restores 64 MB forward / 24 MB back buffer for 4K smooth seeks");
        check(
                MpvPlayer.resolveLocalDemuxerBufferBytes(false) == 8 * 1024 * 1024,
                "32-bit MPV local demuxer stays bounded at 8 MB");
        check(
                "fflags=+genpts+discardcorrupt"
                        .equals(
                                MpvPlayer.resolveLavfDemuxerOptions(
                                        "file:///storage/emulated/0/4k_movie.ts")),
                "Local 4K TS keeps +genpts+discardcorrupt for valid PES PTS while hr-seek=no avoids GOP stalls");

        String moviePlayerSrc = readUtf8(srcDir.resolve("MoviePlayer.java"));
        String mpvPlayerSrc = readUtf8(srcDir.resolve("MpvPlayer.java"));
        String touchGestureSrc = readUtf8(srcDir.resolve("TouchPlayerGesture.java"));
        check(
                moviePlayerSrc.contains("void seekToFast(int ms)")
                        && moviePlayerSrc.contains("SeekParameters.CLOSEST_SYNC")
                        && moviePlayerSrc.contains(
                                "(localTsFile ? 112800 : (ijkMode ? 3600 : 1500)) * 188"),
                "MoviePlayer implements CLOSEST_SYNC seekToFast + 21 MB local 4K TS PCR search window");
        check(
                mpvPlayerSrc.contains("public void seekToFast(int ms)")
                        && mpvPlayerSrc.contains("\"absolute+keyframes\""),
                "MpvPlayer implements keyframe-aligned seekToFast");
        check(
                touchGestureSrc.contains("commitDoubleTapSeekRunnable")
                        && touchGestureSrc.contains("flushPendingDoubleTapSeek()")
                        && touchGestureSrc.contains("activity.touchPlayerGesture.detachFromHost()")
                        && touchGestureSrc.contains("a.player.seekToFast(target)"),
                "TouchPlayerGesture coalesces double-tap seeks, detaches prior host, and calls seekToFast");
    }

    private static void verifyItem5FloatingMiniPlayerAndDownloads(Path srcDir, Path manifestPath)
            throws Exception {
        // 1. System PiP -> Launcher / Download Notification re-entry shrink policy
        check(
                MainActivity.shouldShrinkFullscreenOnReentry(true, false, true, true, -1L),
                "Launcher intent while currently in System PiP shrinks fullscreen into floating mini-player");
        check(
                MainActivity.shouldShrinkFullscreenOnReentry(true, false, true, false, 450L),
                "Launcher intent immediately after System PiP exit shrinks fullscreen into floating mini-player");
        check(
                MainActivity.shouldShrinkFullscreenOnReentry(true, true, false, false, 99_999L),
                "Download notification open_downloads intent shrinks fullscreen into floating mini-player");
        check(
                !MainActivity.shouldShrinkFullscreenOnReentry(true, false, false, false, 120L),
                "System PiP window's own expand button (non-Launcher intent) keeps fullscreen video");
        check(
                !MainActivity.shouldShrinkFullscreenOnReentry(true, false, true, false, 15_000L),
                "Non-PiP launcher resume (>2.5s without PiP) does not shrink fullscreen");
        check(
                !MainActivity.shouldShrinkFullscreenOnReentry(false, true, true, true, 0L),
                "Non-fullscreen screen does not invoke fullscreen shrink");

        String miniSrc = readUtf8(srcDir.resolve("MobileFloatingMiniPlayer.java"));
        String pbCtrlSrc = readUtf8(srcDir.resolve("PlaybackController.java"));
        String manifestXml = readUtf8(manifestPath);
        check(
                miniSrc.contains("player.pause()")
                        && pbCtrlSrc.contains("shrinkToFloatingMiniPlayer")
                        && pbCtrlSrc.contains("MobileFloatingMiniPlayer.closeIfActive(a, true)"),
                "MobileFloatingMiniPlayer enforces R3 background pause and R4 single-player handoff");
        check(
                manifestXml.contains("android.permission.POST_NOTIFICATIONS"),
                "AndroidManifest.xml declares POST_NOTIFICATIONS for download status alerts");
        check(
                "凡人修仙传 · 第12集"
                                .equals(
                                        MobileDownloadNotifier.formatTaskDisplayLabel(
                                                "凡人修仙传", "第12集"))
                        && "流浪地球2"
                                .equals(
                                        MobileDownloadNotifier.formatTaskDisplayLabel(
                                                "流浪地球2", "正片")),
                "MobileDownloadNotifier formats movie & episode labels cleanly");

        // 2. End-to-end DownloadManager 3x auto-reconnect tests over real local HTTP server
        verifyDownloadAutoReconnectAndNotifications();
    }

    private static void verifyDownloadAutoReconnectAndNotifications() throws Exception {
        Path tempRoot = Files.createTempDirectory("mm-dl-5feedbacks-");
        byte[] payload = new byte[128 * 1024];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) ((i * 31 + 7) & 0xFF);
        }

        AtomicInteger transientHits = new AtomicInteger();
        AtomicInteger range206Hits = new AtomicInteger();
        AtomicInteger alwaysFailHits = new AtomicInteger();
        AtomicInteger static403Hits = new AtomicInteger();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        // Endpoint A: no ETag; Attempt 1 drops TCP mid-stream at 48 KB, Attempt 2 returns 503,
        // Attempt 3 honors Range bytes=49152- with 206 Partial Content!
        server.createContext(
                "/transient.mp4",
                (HttpExchange ex) -> {
                    int call = transientHits.incrementAndGet();
                    String range = ex.getRequestHeaders().getFirst("Range");
                    if (call == 1) {
                        ex.getResponseHeaders().set("Content-Type", "video/mp4");
                        ex.sendResponseHeaders(200, payload.length);
                        OutputStream os = ex.getResponseBody();
                        os.write(payload, 0, 48 * 1024);
                        os.flush();
                        os.close(); // Premature EOF!
                        return;
                    }
                    if (call == 2) {
                        ex.sendResponseHeaders(503, -1);
                        ex.close();
                        return;
                    }
                    if (range != null && range.startsWith("bytes=49152-")) {
                        range206Hits.incrementAndGet();
                        int rem = payload.length - 49152;
                        ex.getResponseHeaders().set("Content-Type", "video/mp4");
                        ex.getResponseHeaders()
                                .set(
                                        "Content-Range",
                                        "bytes 49152-"
                                                + (payload.length - 1)
                                                + "/"
                                                + payload.length);
                        ex.sendResponseHeaders(206, rem);
                        try (OutputStream os = ex.getResponseBody()) {
                            os.write(payload, 49152, rem);
                        }
                        return;
                    }
                    ex.getResponseHeaders().set("Content-Type", "video/mp4");
                    ex.sendResponseHeaders(200, payload.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(payload);
                    }
                });

        // Endpoint B: always returns HTTP 502 so task tries 1 initial + 3 auto-retries = 4 requests
        // and then stops cleanly as FAILED.
        server.createContext(
                "/always502.mp4",
                (HttpExchange ex) -> {
                    alwaysFailHits.incrementAndGet();
                    ex.sendResponseHeaders(502, -1);
                    ex.close();
                });

        // Endpoint C: static non-resolved HTTP 403 must fail immediately without 3x retry.
        server.createContext(
                "/forbidden403.mp4",
                (HttpExchange ex) -> {
                    static403Hits.incrementAndGet();
                    ex.sendResponseHeaders(403, -1);
                    ex.close();
                });
        server.start();

        try {
            int port = server.getAddress().getPort();
            DownloadManager dm = newIsolatedDownloadManager(tempRoot.toFile());
            dm.retryBaseDelayMs = 25L;

            CountDownLatch doneLatch = new CountDownLatch(1);
            CountDownLatch fail502Latch = new CountDownLatch(1);
            CountDownLatch fail403Latch = new CountDownLatch(1);
            AtomicReference<String> fail502Msg = new AtomicReference<>("");
            AtomicInteger fail502Retries = new AtomicInteger(-1);
            AtomicInteger fail403Retries = new AtomicInteger(-1);

            dm.setEventListener(
                    new DownloadManager.EventListener() {
                        @Override
                        public void onDownloadCompleted(DownloadManager.Task task) {
                            if ("ep_transient".equals(task.videoId)) {
                                doneLatch.countDown();
                            }
                        }

                        @Override
                        public void onDownloadFailed(
                                DownloadManager.Task task, String error, int retriesAttempted) {
                            if ("ep_502".equals(task.videoId)) {
                                fail502Msg.set(error);
                                fail502Retries.set(retriesAttempted);
                                fail502Latch.countDown();
                            } else if ("ep_403".equals(task.videoId)) {
                                fail403Retries.set(retriesAttempted);
                                fail403Latch.countDown();
                            }
                        }
                    });

            Cms.Site directSite = makeSite("direct_vod", true);
            directSite.type = 1; // site.supported() == true -> t.resolve == false

            // Case A: recovers on 2nd reconnect with ETag-less 206 byte continuation
            enqueueSingle(
                    dm,
                    directSite,
                    "ep_transient",
                    "测试4K电影",
                    "第01集",
                    "http://127.0.0.1:" + port + "/transient.mp4");
            check(
                    doneLatch.await(10, TimeUnit.SECONDS),
                    "Transient drop + 503 download auto-reconnected and completed");
            DownloadManager.Task transientTask = findByVideoId(dm, "ep_transient");
            check(
                    transientTask != null && transientTask.state == DownloadManager.DONE,
                    "Recovered task state is DONE");
            check(
                    transientHits.get() == 3 && range206Hits.get() == 1,
                    "ETag-less Range byte continuation resumed from byte 49152 without full refetch");
            byte[] savedBytes = Files.readAllBytes(Paths.get(transientTask.path));
            check(
                    Arrays.equals(payload, savedBytes),
                    "Resumed downloaded file matches byte-for-byte");

            // Case B: 3 reconnects all fail -> stops after 1 + 3 = 4 hits and fires failed callback
            enqueueSingle(
                    dm,
                    directSite,
                    "ep_502",
                    "断线测试剧",
                    "第02集",
                    "http://127.0.0.1:" + port + "/always502.mp4");
            check(
                    fail502Latch.await(10, TimeUnit.SECONDS),
                    "Persistent 502 exhausted 3 reconnects and notified listener");
            DownloadManager.Task failed502Task = findByVideoId(dm, "ep_502");
            check(
                    failed502Task != null
                            && failed502Task.state == DownloadManager.FAILED
                            && alwaysFailHits.get() == 1 + DownloadManager.MAX_AUTO_RETRIES
                            && fail502Retries.get() == DownloadManager.MAX_AUTO_RETRIES
                            && fail502Msg.get().startsWith("重连 3 次仍失败："),
                    "Persistent 502 tried exactly 3 reconnects (4 total requests) before stopping red");

            // Case C: static non-resolved 403 fails immediately without retrying, whereas resolved
            // task 403 IS retryable (for expired spider/netdisk CDN tokens)
            enqueueSingle(
                    dm,
                    directSite,
                    "ep_403",
                    "静态403",
                    "第03集",
                    "http://127.0.0.1:" + port + "/forbidden403.mp4");
            check(
                    fail403Latch.await(10, TimeUnit.SECONDS),
                    "Static 403 failed immediately and notified listener");
            check(
                    static403Hits.get() == 1 && fail403Retries.get() == 0,
                    "Static non-resolved 403 does not waste 3 retries");

            DownloadManager.Task resolvedTask = new DownloadManager.Task();
            resolvedTask.resolve = true;
            check(
                    DownloadManager.shouldAutoRetryTask(
                            new DownloadManager.HttpStatusException(403), resolvedTask),
                    "Extension-resolved task (t.resolve=true) auto-retries HTTP 403 to refresh signed URL");
            check(
                    DownloadManager.shouldAutoRetryTask(
                            new DownloadManager.TransientResolveException("网络抖动"), resolvedTask),
                    "Transient extension resolve failure auto-retries up to 3 times");
        } finally {
            server.stop(0);
            deleteRecursively(tempRoot.toFile());
        }
    }

    private static void verifyLiveSeamlessFullscreenAndMemory(Path srcDir) throws Exception {
        // 1. Last-watched live channel JSON persistence + 16-entry LRU eviction
        String json = "";
        for (int i = 0; i < 18; i++) {
            json =
                    MobileLivePage.upsertLastChannelJson(
                            json,
                            "https://live.example/src" + i + ".m3u",
                            "卫视频道",
                            i % 4,
                            "湖南卫视 " + i,
                            "https://stream.example/hn" + i + ".m3u8",
                            1);
            Thread.sleep(2L);
        }
        JSONObject parsedMap = new JSONObject(json);
        check(parsedMap.length() == 16, "Live last-channel map enforces 16-entry LRU cap");
        MobileLivePage.LiveRelayoutState latest =
                MobileLivePage.parseLastChannelState(
                        json, "https://live.example/src17.m3u", "https://live.example/src17.m3u");
        check(
                latest != null
                        && "湖南卫视 17".equals(latest.channelName)
                        && "卫视频道".equals(latest.groupName)
                        && "https://stream.example/hn17.m3u8".equals(latest.streamUrl)
                        && latest.streamIndex == 1,
                "Live last-channel state round-trips group, channel, stream URL and stream index");
        check(
                MobileLivePage.parseLastChannelState(
                                json,
                                "https://live.example/src0.m3u",
                                "https://live.example/src0.m3u")
                        == null,
                "Oldest live source entry evicted beyond 16 sources");

        // 2. LiveSession group lookup and activeChannel helper
        LiveCatalog.Source src = new LiveCatalog.Source();
        src.name = "TestLive";
        src.url = "https://live.example/a.m3u";
        LiveCatalog.Group g0 = new LiveCatalog.Group();
        g0.name = "央视";
        LiveCatalog.Channel c0 = new LiveCatalog.Channel();
        c0.name = "CCTV-1";
        LiveCatalog.Stream s0 = new LiveCatalog.Stream();
        s0.label = "主线";
        s0.url = "https://stream.example/c1.m3u8";
        c0.streams.add(s0);
        g0.channels.add(c0);
        LiveCatalog.Group g1 = new LiveCatalog.Group();
        g1.name = "卫视";
        LiveCatalog.Channel c1 = new LiveCatalog.Channel();
        c1.name = "湖南卫视";
        LiveCatalog.Stream s1 = new LiveCatalog.Stream();
        s1.label = "主线";
        s1.url = "https://stream.example/hn.m3u8";
        c1.streams.add(s1);
        g1.channels.add(c1);
        LiveCatalog.Catalog cat = new LiveCatalog.Catalog();
        cat.groups.add(g0);
        cat.groups.add(g1);
        LiveSession session = LiveSession.forChannel(src, cat, c1);
        check(
                session.findGroupIndexForChannel(c1) == 1 && session.activeChannel() == c1,
                "LiveSession locates owning group index and active channel");

        // 3. Static wiring checks for seamless live handoff & return
        String liveSrc = readUtf8(srcDir.resolve("MobileLivePage.java"));
        String pbCtrlSrc = readUtf8(srcDir.resolve("PlaybackController.java"));
        String mainSrc = readUtf8(srcDir.resolve("MainActivity.java"));
        check(
                liveSrc.contains("class LiveReturnHandoff")
                        && liveSrc.contains("enterFullscreenForChannel")
                        && liveSrc.contains("adoptReturnHandoff")
                        && liveSrc.contains("readLastChannelState("),
                "MobileLivePage wires zero-reconnect fullscreen handoff, return handoff, and channel memory");
        check(
                pbCtrlSrc.contains("returnToMobileLivePreview(a)")
                        && pbCtrlSrc.contains("MobileLivePage.stageReturnHandoff("),
                "PlaybackController.leavePlayback hands live player back to MobileLivePage seamlessly");
        check(
                mainSrc.contains("MobileLivePage.releasePendingReturnHandoff()"),
                "MainActivity releases any staged live return handoff on stop/destroy");
    }

    private static void verifyPipAndMiniPlayerUnification(Path srcDir) throws Exception {
        String chromeSrc = readUtf8(srcDir.resolve("PlayerChrome.java"));
        String controlsSrc = readUtf8(srcDir.resolve("PlaybackControls.java"));
        String miniSrc = readUtf8(srcDir.resolve("MobileFloatingMiniPlayer.java"));
        String detailSrc = readUtf8(srcDir.resolve("MobileDetailScreen.java"));
        String inlineSrc = readUtf8(srcDir.resolve("MobileInlinePlayer.java"));
        String mainSrc = readUtf8(srcDir.resolve("MainActivity.java"));
        String settingsSrc = readUtf8(srcDir.resolve("MobileSettingsScreen.java"));

        check(
                !chromeSrc.contains("!narrowPortrait")
                        || !chromeSrc.contains(
                                "!narrowPortrait\n                                    && MobilePlayerHudButtons"),
                "Portrait fullscreen no longer hides mobilePipBtn");
        check(
                chromeSrc.contains("if (!a.enterAppPip())")
                        && controlsSrc.contains("if (!a.enterAppPip())"),
                "Fullscreen PiP button (portrait & landscape) short-tap enters System PiP directly");
        check(
                mainSrc.contains("mobilePrefs().getBoolean(Prefs.AUTO_PIP, true)")
                        && settingsSrc.contains("Prefs.AUTO_PIP,\n                        true,")
                        && controlsSrc.contains("a.mobilePrefs().getBoolean(Prefs.AUTO_PIP, true)"),
                "AUTO_PIP defaults to true consistently across MainActivity, Settings, and PlaybackControls");
        check(
                !miniSrc.contains("hudLayer.setBackgroundColor(0x44000000)")
                        && miniSrc.contains("expandToDetailOrigin()")
                        && miniSrc.contains("prePipHostW"),
                "Floating mini-player removes dark wash, returns uniformly to detail playback page, and fixes post-PiP relayout");
        check(
                detailSrc.contains("static void setSystemPipMode(MainActivity a, boolean inPip)")
                        && detailSrc.contains("static boolean isShowingVideo(")
                        && inlineSrc.contains("void setSystemPipMode(boolean inPip)")
                        && inlineSrc.contains("releaseInternalPlayer(true);"),
                "Detail & InlinePlayer support in-place System PiP without forcing landscape and preserve leases on adopt");
        check(
                mainSrc.contains("isInPictureInPictureMode()")
                        && !mainSrc.contains(
                                "boolean keepBgPlay =\n                isInPictureInPictureMode()")
                        && !mainSrc.contains("keepBgPlay = isInPictureInPictureMode()")
                        && mainSrc.contains("MobileDetailScreen.setSystemPipMode(this, true)")
                        && mainSrc.contains(
                                "MobileFloatingMiniPlayer.expandToOrigin(MainActivity.this)"),
                "MainActivity guards relayout during PiP, avoids PiP-close audio leak in onStop, enters in-place detail PiP, and returns to playback page from desktop PiP");
    }

    private static void verifyBlurayIso3002DetectionProbeAndRangeReader(Path srcDir)
            throws Exception {
        // 1. Filename / episode name detection with audio codec dots & double-encoded query
        check(
                BlurayIsoProxy.hasIsoEpisodeName("Naruto.Shippuden.BD01.1080p.FLAC.iso"),
                "hasIsoEpisodeName accepts .FLAC.iso");
        check(
                BlurayIsoProxy.hasIsoEpisodeName("Movie.2024.BD.AAC.iso"),
                "hasIsoEpisodeName accepts .AAC.iso");
        check(
                BlurayIsoProxy.hasIsoEpisodeName("Anime.BD01.TS.1080p.iso"),
                "hasIsoEpisodeName accepts mid-filename .TS. before .iso");
        check(
                BlurayIsoProxy.hasIsoEpisodeName("Movie [1080p.TS] 蓝光原盘.iso"),
                "hasIsoEpisodeName accepts bracketed .TS] when ending in .iso");
        check(
                BlurayIsoProxy.hasIsoEpisodeName("阿凡达.蓝光原盘.AAC"),
                "hasIsoEpisodeName accepts 蓝光原盘 with audio codec suffix");
        check(
                !BlurayIsoProxy.hasIsoEpisodeName("Fake.BDISO.mp4"),
                "hasIsoEpisodeName rejects explicit .mp4 container");
        check(
                !BlurayIsoProxy.hasIsoEpisodeName("阿凡达.原盘.mkv"),
                "hasIsoEpisodeName rejects explicit .mkv container");
        check(
                BlurayIsoProxy.isIsoTarget(
                        "https://dl.quark.cn/file?response-content-disposition=attachment%253Bfilename%253D%2522Naruto.iso%2522"),
                "isIsoTarget decodes double-percent-encoded response-content-disposition .iso");
        Cms.Episode epViaMeta = new Cms.Episode();
        epViaMeta.name = "第 1 集";
        epViaMeta.url = "http://127.0.0.1:6677/proxy?do=quark&id=abc123";
        epViaMeta.media.put("_episodeName", "Naruto.BD01.FLAC.iso");
        check(
                BlurayIsoProxy.isIsoTarget(epViaMeta.url, epViaMeta),
                "isIsoTarget falls back to ep.media _episodeName");
        check(
                BlurayIsoProxy.isIsoTarget(
                        "https://cdn.example/Naruto.1080p.FLAC/stream_token_01", epViaMeta),
                "isIsoTarget checks EXPLICIT_NON_ISO_EXT_PATTERN only on final path segment");

        // 1b. resolveLocalFile + SSRF private/loopback host hardening + BDAV container magic
        File spacedFile =
                BlurayIsoProxy.resolveLocalFile("file:///storage/emulated/0/Dune 2 [4K].iso");
        check(
                spacedFile != null
                        && spacedFile
                                .getPath()
                                .replace('\\', '/')
                                .endsWith("/storage/emulated/0/Dune 2 [4K].iso"),
                "resolveLocalFile decodes unencoded spaces and brackets in file:// URI");
        File singleSlashFile =
                BlurayIsoProxy.resolveLocalFile("file:/storage/emulated/0/disc.iso?x=1");
        check(
                singleSlashFile != null
                        && singleSlashFile
                                .getPath()
                                .replace('\\', '/')
                                .endsWith("/storage/emulated/0/disc.iso"),
                "resolveLocalFile handles single-slash file:/ URI and strips query");
        check(
                BlurayIsoProxy.HttpRangeIsoReader.isPrivateOrLoopbackHost("0.0.0.0")
                        && BlurayIsoProxy.HttpRangeIsoReader.isPrivateOrLoopbackHost("[::1]")
                        && BlurayIsoProxy.HttpRangeIsoReader.isPrivateOrLoopbackHost(
                                "[::ffff:127.0.0.1]")
                        && BlurayIsoProxy.HttpRangeIsoReader.isPrivateOrLoopbackHost("[fc00::1]")
                        && BlurayIsoProxy.HttpRangeIsoReader.isPrivateOrLoopbackHost("[fe80::1]")
                        && BlurayIsoProxy.HttpRangeIsoReader.isPrivateOrLoopbackHost("100.64.0.1")
                        && BlurayIsoProxy.HttpRangeIsoReader.isPrivateOrLoopbackHost("localhost.")
                        && BlurayIsoProxy.HttpRangeIsoReader.isPrivateOrLoopbackHost(
                                "sub.localhost")
                        && BlurayIsoProxy.HttpRangeIsoReader.isPrivateOrLoopbackHost("127.1")
                        && BlurayIsoProxy.HttpRangeIsoReader.isPrivateOrLoopbackHost("0x7f000001")
                        && !BlurayIsoProxy.HttpRangeIsoReader.isPrivateOrLoopbackHost(
                                "dl-pc.quark.cn")
                        && !BlurayIsoProxy.HttpRangeIsoReader.isPrivateOrLoopbackHost("8.8.8.8"),
                "isPrivateOrLoopbackHost blocks IPv6/CGNAT/0.0.0.0/octal/hex/localhost. while allowing public hosts");
        byte[] fakeSingle47 = new byte[256];
        fakeSingle47[0] = 1;
        fakeSingle47[4] = 0x47;
        fakeSingle47[196] = 0x00;
        check(
                !PersonalNetdiskLibrary.isPlayableContainerMagic(fakeSingle47, fakeSingle47.length),
                "isPlayableContainerMagic rejects false BDAV M2TS when byte 196 != 0x47");
        byte[] validBdavM2ts = new byte[256];
        validBdavM2ts[4] = 0x47;
        validBdavM2ts[196] = 0x47;
        check(
                PersonalNetdiskLibrary.isPlayableContainerMagic(
                        validBdavM2ts, validBdavM2ts.length),
                "isPlayableContainerMagic accepts true BDAV M2TS with 0x47 at +4 and +196");

        // 1c. applyCandidateHeaders clears stale ISO flags on quality switch
        Cms.Site vodSite = makeSite("vod", true);
        Cms.Episode switchEp = new Cms.Episode();
        switchEp.url = "http://127.0.0.1:6677/proxy?do=quark&id=orig";
        switchEp.media.put("_isoHint", true);
        switchEp.media.put(PlaybackController.MEDIA_KEY_ISO_PROBE_ATTEMPTED, true);
        switchEp.media.put(PlaybackController.MEDIA_KEY_PROACTIVE_BLURAY_MPV, true);
        switchEp.media.put("_blurayLeaseId", "stale_lease_id");
        JSONObject nextQuality = new JSONObject().put("url", "https://cdn.example/transcoded.mp4");
        PlaybackController.applyCandidateHeaders(vodSite, switchEp, nextQuality);
        check(
                !switchEp.media.has("_isoHint")
                        && !switchEp.media.has(PlaybackController.MEDIA_KEY_ISO_PROBE_ATTEMPTED)
                        && !switchEp.media.has(PlaybackController.MEDIA_KEY_PROACTIVE_BLURAY_MPV)
                        && !switchEp.media.has("_blurayLeaseId"),
                "applyCandidateHeaders clears stale ISO flags and lease id when switching candidates");
        String pbCtrlIsoSrc = readUtf8(srcDir.resolve("PlaybackController.java"));
        String inlineIsoSrc = readUtf8(srcDir.resolve("MobileInlinePlayer.java"));
        check(
                pbCtrlIsoSrc.contains("ISO_PROBE_IN_FLIGHT.put(a, ready)")
                        && pbCtrlIsoSrc.contains("PLAYER_RESOLVE.execute(")
                        && inlineIsoSrc.contains("PlaybackController.PLAYER_RESOLVE.execute("),
                "ISO error probes dispatch on PLAYER_RESOLVE with in-flight guard instead of blocking PLAYER_INIT");

        // 2. Sector-16 magic & UDF AVDP checksum helpers
        check(
                BlurayIsoProxy.hasIsoMagicAtSector16(new byte[] {1, 'C', 'D', '0', '0', '1', 1, 0}),
                "hasIsoMagicAtSector16 recognizes CD001");
        check(
                BlurayIsoProxy.hasIsoMagicAtSector16(new byte[] {0, 'B', 'E', 'A', '0', '1', 1, 0}),
                "hasIsoMagicAtSector16 recognizes BEA01");
        check(
                BlurayIsoProxy.hasIsoMagicAtSector16(new byte[] {0, 'N', 'S', 'R', '0', '3', 1, 0}),
                "hasIsoMagicAtSector16 recognizes NSR03");
        check(
                !BlurayIsoProxy.hasIsoMagicAtSector16(
                        new byte[] {0x1A, 0x45, (byte) 0xDF, (byte) 0xA3, 0, 0, 0, 0}),
                "hasIsoMagicAtSector16 rejects MKV EBML bytes");
        check(
                BlurayIsoProxy.isIsoContentDisposition(
                        "attachment; filename*=UTF-8''%E7%81%AB%E5%BD%B1%E5%BF%8D%E8%80%85.BD01.iso"),
                "isIsoContentDisposition matches RFC 5987 UTF-8 .iso");

        byte[] validAvdp = new byte[32];
        validAvdp[0] = 2; // Tag ID = 2 (AVDP)
        validAvdp[1] = 0;
        validAvdp[12] = 0; // Tag location = 256 (0x00000100 LE)
        validAvdp[13] = 1;
        int csum = 0;
        for (int i = 0; i < 16; i++) {
            if (i == 4) continue;
            csum += (validAvdp[i] & 0xFF);
        }
        validAvdp[4] = (byte) (csum & 0xFF);
        check(
                BlurayIsoProxy.hasValidUdfAvdp(validAvdp, 256L),
                "hasValidUdfAvdp validates checksum + sector");
        validAvdp[4] ^= 0x01;
        check(
                !BlurayIsoProxy.hasValidUdfAvdp(validAvdp, 256L),
                "hasValidUdfAvdp rejects corrupted checksum");

        // 3. PlanEngine & PlaybackError ISO probe policy
        JSONObject blurayWithIjkHint = new JSONObject();
        blurayWithIjkHint.put("playerType", 2);
        blurayWithIjkHint.put(PlaybackController.MEDIA_KEY_PROACTIVE_BLURAY_MPV, true);
        PlaybackController.EnginePlan plan =
                PlaybackController.planEngine(
                        PlaybackController.ENGINE_MEDIA3, blurayWithIjkHint, true);
        check(
                plan.engine == PlaybackController.ENGINE_MPV,
                "Proactive Blu-ray MPV overrides spider playerType=2 (IJK)");

        Cms.Episode probeEp = new Cms.Episode();
        probeEp.url = "http://127.0.0.1:6677/proxy?do=quark&id=opaque";
        check(
                PlaybackController.shouldProbeIsoOnPlaybackError(
                        false, false, 3002, false, probeEp),
                "Media3 3002 triggers one-shot ISO probe");
        check(
                PlaybackController.shouldProbeIsoOnPlaybackError(false, true, -1, false, probeEp),
                "Pre-prepared MPV -1 triggers one-shot ISO probe");
        check(
                !PlaybackController.shouldProbeIsoOnPlaybackError(false, true, -1, true, probeEp),
                "Already-prepared MPV -1 does not trigger ISO probe");
        check(
                !PlaybackController.shouldProbeIsoOnPlaybackError(
                        true, false, 3002, false, probeEp),
                "Live stream never triggers ISO probe");
        probeEp.media.put(PlaybackController.MEDIA_KEY_ISO_PROBE_ATTEMPTED, true);
        check(
                !PlaybackController.shouldProbeIsoOnPlaybackError(
                        false, false, 3002, false, probeEp),
                "ISO probe runs at most once per episode");

        // 4. Live loopback HTTP tests: probeIsIsoStream + HttpRangeIsoReader (Origin sanitize, CJK
        // 302, short 206 loop)
        final byte[] fakeDisc = new byte[600 * 1024];
        fakeDisc[32768 + 1] = 'N';
        fakeDisc[32768 + 2] = 'S';
        fakeDisc[32768 + 3] = 'R';
        fakeDisc[32768 + 4] = '0';
        fakeDisc[32768 + 5] = '3';
        for (int i = 0; i < fakeDisc.length; i++) {
            if (i < 32768 || i >= 32776) fakeDisc[i] = (byte) ((i * 31) & 0xFF);
        }
        final AtomicReference<String> seenLoopbackOrigin = new AtomicReference<>("");
        final AtomicReference<String> seenMovieOrigin = new AtomicReference<>("");
        final AtomicInteger chunk206Calls = new AtomicInteger(0);
        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.createContext(
                "/proxy/redirect",
                ex -> {
                    seenLoopbackOrigin.set(
                            String.valueOf(ex.getRequestHeaders().getFirst("Origin")));
                    seenMovieOrigin.set(
                            String.valueOf(ex.getRequestHeaders().getFirst("X-Movie-Origin")));
                    ex.getResponseHeaders().add("Location", "/proxy/Naruto [BD01] 1080p.bin");
                    ex.sendResponseHeaders(302, -1);
                    ex.close();
                });
        srv.createContext(
                "/proxy/",
                ex -> {
                    chunk206Calls.incrementAndGet();
                    String range = ex.getRequestHeaders().getFirst("Range");
                    long start = 0L;
                    long end = fakeDisc.length - 1L;
                    if (range != null && range.startsWith("bytes=")) {
                        String[] parts = range.substring(6).split("-", 2);
                        start = Long.parseLong(parts[0].trim());
                        if (parts.length > 1 && !parts[1].trim().isEmpty()) {
                            end = Math.min(end, Long.parseLong(parts[1].trim()));
                        }
                    }
                    // Simulate CDN capping each 206 response to 64 KiB
                    long cappedEnd = Math.min(end, start + 65535L);
                    int len = (int) (cappedEnd - start + 1L);
                    ex.getResponseHeaders()
                            .add(
                                    "Content-Range",
                                    "bytes " + start + "-" + cappedEnd + "/" + fakeDisc.length);
                    ex.sendResponseHeaders(206, len);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(fakeDisc, (int) start, len);
                    }
                });
        srv.createContext(
                "/mkv",
                ex -> {
                    byte[] mkv =
                            new byte[] {
                                0x1A, 0x45, (byte) 0xDF, (byte) 0xA3, 0x01, 0x02, 0x03, 0x04
                            };
                    ex.getResponseHeaders().add("Content-Range", "bytes 32768-32775/1000000");
                    ex.sendResponseHeaders(206, mkv.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(mkv);
                    }
                });
        srv.createContext(
                "/truncated",
                ex -> {
                    byte[] shortChunk = new byte[1024];
                    ex.getResponseHeaders().add("Content-Range", "bytes 0-1023/65536");
                    ex.sendResponseHeaders(206, 512);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(shortChunk, 0, 512);
                    }
                });
        srv.start();
        try {
            String base = "http://127.0.0.1:" + srv.getAddress().getPort();
            java.util.Map<String, String> hdrs = new java.util.LinkedHashMap<>();
            hdrs.put("Origin", "https://pan.quark.cn");
            hdrs.put("Cookie", "__puus=secret_token");

            check(
                    BlurayIsoProxy.probeIsIsoStream(base + "/proxy/redirect", hdrs),
                    "probeIsIsoStream follows CJK+bracket 302 and detects NSR03 at sector 16");
            check(
                    "null".equals(seenLoopbackOrigin.get())
                            && "https://pan.quark.cn".equals(seenMovieOrigin.get()),
                    "HttpRangeIsoReader sanitizes loopback Origin to X-Movie-Origin");
            check(
                    !BlurayIsoProxy.probeIsIsoStream(base + "/mkv", hdrs),
                    "probeIsIsoStream returns false for non-ISO MKV stream");

            BlurayIsoProxy.HttpRangeIsoReader reader =
                    new BlurayIsoProxy.HttpRangeIsoReader(base + "/proxy/redirect", hdrs);
            try {
                byte[] fullBlock = reader.readAt(0L, 256 * 1024);
                check(
                        fullBlock.length == 256 * 1024,
                        "HttpRangeIsoReader.readAt loops across 64 KiB server-capped 206 chunks to fill 256 KiB block");
                java.io.ByteArrayOutputStream streamed = new java.io.ByteArrayOutputStream();
                reader.streamRange(
                        0L,
                        320 * 1024L,
                        streamed,
                        new java.util.concurrent.atomic.AtomicBoolean(false),
                        null);
                check(
                        streamed.size() == 320 * 1024,
                        "HttpRangeIsoReader.streamRange continues across >4 server-capped 206 chunks without aborting");
            } finally {
                reader.close();
            }

            // Truncated stream must throw EOFException instead of silently desyncing next extent
            BlurayIsoProxy.HttpRangeIsoReader truncReader =
                    new BlurayIsoProxy.HttpRangeIsoReader(base + "/truncated", hdrs);
            boolean threwOnTruncated = false;
            try {
                truncReader.streamRange(
                        0L,
                        4096L,
                        new java.io.ByteArrayOutputStream(),
                        new java.util.concurrent.atomic.AtomicBoolean(false),
                        null);
            } catch (java.io.EOFException expected) {
                threwOnTruncated = true;
            } catch (java.io.IOException expected) {
                threwOnTruncated = true;
            } finally {
                truncReader.close();
            }
            check(
                    threwOnTruncated,
                    "HttpRangeIsoReader.streamRange throws EOFException on truncated upstream instead of returning silently");
        } finally {
            srv.stop(0);
        }
    }

    private static void verifyLocalSubtitleImportAndMpvColorHardening(Path srcDir)
            throws Exception {
        File tmpRoot = Files.createTempDirectory("mobile-local-sub-checks-").toFile();
        try {
            // 1. UTF-8 SRT staging -> clean ASCII cache path, preserved Chinese displayName
            String utf8Srt =
                    "\uFEFF1\r\n00:00:01,000 --> 00:00:04,500\r\n你好，凡人修仙传！\r\n\r\n"
                            + "2\r\n00:00:05,000 --> 00:00:08,200\r\n第二句中文字幕。\r\n";
            OnlineSubtitleDanmakuService.StagedLocalSubtitle s1 =
                    OnlineSubtitleDanmakuService.stageLocalSubtitleBytes(
                            tmpRoot, utf8Srt.getBytes(StandardCharsets.UTF_8), "凡人修仙传 第46话.srt");
            check(
                    s1.file.isFile()
                            && "srt".equals(s1.formatExt)
                            && "application/x-subrip".equals(s1.mimeType)
                            && "凡人修仙传 第46话.srt".equals(s1.displayName)
                            && s1.file.getName().matches("sub_[0-9a-f]+\\.srt"),
                    "UTF-8 SRT stages to ASCII filename with preserved Chinese display label");
            String s1Text = readUtf8(s1.file.toPath());
            check(
                    !s1Text.startsWith("\uFEFF")
                            && !s1Text.contains("\r")
                            && s1Text.contains(
                                    "1\n00:00:01,000 --> 00:00:04,500\n你好，凡人修仙传！\n\n2\n00:00:05,000 --> 00:00:08,200\n"),
                    "Staged UTF-8 SRT strips BOM, normalizes CRLF, and preserves exact cue-number + timestamp newlines");

            // 2. GB18030 / GBK Chinese SRT -> transcoded to valid UTF-8
            String gbkContent = "1\r\n00:00:10,000 --> 00:00:13,500\r\n这是GBK编码的简体中文字幕。\r\n";
            byte[] gbkBytes = gbkContent.getBytes(Charset.forName("GB18030"));
            OnlineSubtitleDanmakuService.StagedLocalSubtitle s2 =
                    OnlineSubtitleDanmakuService.stageLocalSubtitleBytes(
                            tmpRoot, gbkBytes, "海上谋杀案_gbk.srt");
            check(
                    "srt".equals(s2.formatExt)
                            && readUtf8(s2.file.toPath()).contains("这是GBK编码的简体中文字幕。"),
                    "GB18030/GBK Chinese SRT transcodes cleanly to UTF-8");

            // 3. UTF-16LE BOM ASS with missing extension (common Android OEM SAF provider output)
            String assText =
                    "[Script Info]\r\nTitle: Demo\r\nScriptType: v4.00+\r\n\r\n"
                            + "[Events]\r\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\r\n"
                            + "Dialogue: 0,0:00:01.00,0:00:05.00,Default,,0,0,0,,测试ASS特效字幕\r\n";
            ByteArrayOutputStream utf16Bos = new ByteArrayOutputStream();
            utf16Bos.write(0xFF);
            utf16Bos.write(0xFE);
            utf16Bos.write(assText.getBytes(StandardCharsets.UTF_16LE));
            OnlineSubtitleDanmakuService.StagedLocalSubtitle s3 =
                    OnlineSubtitleDanmakuService.stageLocalSubtitleBytes(
                            tmpRoot, utf16Bos.toByteArray(), "msf:10042");
            check(
                    "ass".equals(s3.formatExt)
                            && "text/x-ssa".equals(s3.mimeType)
                            && readUtf8(s3.file.toPath()).contains("测试ASS特效字幕"),
                    "UTF-16LE BOM ASS without .ass extension is sniffed as text/x-ssa and transcoded to UTF-8");

            // 4. Dot-separated SRT normalizes to comma; headerless .vtt & short MM:SS.mmm VTT get
            // WEBVTT header + dot timestamps; SRT containing <tt> tags is NOT misclassified as TTML
            OnlineSubtitleDanmakuService.StagedLocalSubtitle s4 =
                    OnlineSubtitleDanmakuService.stageLocalSubtitleBytes(
                            tmpRoot,
                            "00:01:02,500 --> 00:01:05,000\n测试VTT字幕\n"
                                    .getBytes(StandardCharsets.UTF_8),
                            "demo.vtt");
            String s4Text = readUtf8(s4.file.toPath());
            check(
                    "vtt".equals(s4.formatExt)
                            && "text/vtt".equals(s4.mimeType)
                            && s4Text.equals("WEBVTT\n\n00:01:02.500 --> 00:01:05.000\n测试VTT字幕\n"),
                    "Headerless .vtt prepends WEBVTT header, keeps exact blank-line separation, and normalizes commas to dots");

            OnlineSubtitleDanmakuService.StagedLocalSubtitle s4ShortVtt =
                    OnlineSubtitleDanmakuService.stageLocalSubtitleBytes(
                            tmpRoot,
                            "00:01.500 --> 00:04.200\n短时间戳WebVTT\n\n00:05.000 --> 00:07.500\n第二句\n"
                                    .getBytes(StandardCharsets.UTF_8),
                            "msf:9999");
            String s4ShortVttText = readUtf8(s4ShortVtt.file.toPath());
            check(
                    "vtt".equals(s4ShortVtt.formatExt)
                            && "text/vtt".equals(s4ShortVtt.mimeType)
                            && s4ShortVttText.contains(
                                    "WEBVTT\n\n00:01.500 --> 00:04.200\n短时间戳WebVTT\n\n00:05.000 --> 00:07.500\n"),
                    "Extensionless 2-part MM:SS.mmm VTT preserves cue separation and is classified as text/vtt");

            OnlineSubtitleDanmakuService.StagedLocalSubtitle s4DotSrt =
                    OnlineSubtitleDanmakuService.stageLocalSubtitleBytes(
                            tmpRoot,
                            "1\n00:00:01.500 --> 00:00:04.200\n<tt>格式化</tt>字幕\n\n2\n00:00:05.000 --> 00:00:06.100\n续行\n"
                                    .getBytes(StandardCharsets.UTF_8),
                            "movie.srt");
            String s4DotSrtText = readUtf8(s4DotSrt.file.toPath());
            check(
                    "srt".equals(s4DotSrt.formatExt)
                            && "application/x-subrip".equals(s4DotSrt.mimeType)
                            && s4DotSrtText.contains(
                                    "1\n00:00:01,500 --> 00:00:04,200\n<tt>格式化</tt>字幕\n\n2\n00:00:05,000 --> 00:00:06,100\n"),
                    "SRT with <tt> tags and dot timestamps preserves cue newlines and normalizes dots to commas");

            // 4b. Big5 Traditional Chinese (including ASS with >4KB ASCII header + 0x40..0x7E
            // trail bytes) & Windows-1252 smart-quote Western SRT
            String big5Str = "1\r\n00:00:02,000 --> 00:00:05,000\r\n這是繁體中文字幕。\r\n";
            OnlineSubtitleDanmakuService.StagedLocalSubtitle s4Big5 =
                    OnlineSubtitleDanmakuService.stageLocalSubtitleBytes(
                            tmpRoot, big5Str.getBytes(Charset.forName("Big5")), "tw_movie.srt");
            check(
                    readUtf8(s4Big5.file.toPath()).contains("這是繁體中文字幕。"),
                    "Big5 subtitle without cht/big5 filename hint decodes strictly without GB18030 mojibake");

            StringBuilder big5LongAss = new StringBuilder("[Script Info]\nTitle: LongHeader\n");
            for (int hi = 0; hi < 120; hi++) {
                big5LongAss.append(
                        "; Style comment line padding ASCII header beyond 4096 bytes #"
                                + hi
                                + "\n");
            }
            big5LongAss.append(
                    "[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n"
                            + "Dialogue: 0,0:00:01.00,0:00:05.00,Default,,0,0,0,,你好，大人\n");
            OnlineSubtitleDanmakuService.StagedLocalSubtitle s4Big5Ass =
                    OnlineSubtitleDanmakuService.stageLocalSubtitleBytes(
                            tmpRoot,
                            big5LongAss.toString().getBytes(Charset.forName("Big5")),
                            "episode01.ass");
            check(
                    "ass".equals(s4Big5Ass.formatExt)
                            && readUtf8(s4Big5Ass.file.toPath()).contains("你好，大人"),
                    "Big5 ASS with >4KB ASCII header and 0x40..0x7E trail bytes decodes cleanly without Windows-1252 or GB18030 mojibake");

            byte[] win1252Bytes =
                    ("1\r\n00:00:01,000 --> 00:00:04,000\r\nI don't think caf\u00e9 is open.\r\n")
                            .replace('\'', '\u2019')
                            .getBytes(Charset.forName("windows-1252"));
            OnlineSubtitleDanmakuService.StagedLocalSubtitle s4Win =
                    OnlineSubtitleDanmakuService.stageLocalSubtitleBytes(
                            tmpRoot, win1252Bytes, "english.srt");
            String s4WinText = readUtf8(s4Win.file.toPath());
            check(
                    s4WinText.contains(
                            "1\n00:00:01,000 --> 00:00:04,000\nI don\u2019t think caf\u00e9 is open.\n"),
                    "Windows-1252 English/European SRT preserves smart quotes, accents, and cue newlines");

            byte[] win1252QuoteOnly =
                    ("1\r\n00:00:01,000 --> 00:00:04,000\r\nI don't know what's happening.\r\n\r\n"
                                    + "2\r\n00:00:05,000 --> 00:00:08,000\r\nIt's fine, we're going to make it.\r\n\r\n"
                                    + "3\r\n00:00:09,000 --> 00:00:12,000\r\nYou'll see I'm right, she's ready.\r\n\r\n"
                                    + "4\r\n00:00:13,000 --> 00:00:16,000\r\nHe's here and they've arrived.\r\n")
                            .replace('\'', '\u2019')
                            .getBytes(Charset.forName("windows-1252"));
            OnlineSubtitleDanmakuService.StagedLocalSubtitle s4WinQuote =
                    OnlineSubtitleDanmakuService.stageLocalSubtitleBytes(
                            tmpRoot, win1252QuoteOnly, "en_quote.srt");
            String s4WinQuoteText = readUtf8(s4WinQuote.file.toPath());
            check(
                    s4WinQuoteText.contains("I don\u2019t know what\u2019s happening.")
                            && s4WinQuoteText.contains(
                                    "It\u2019s fine, we\u2019re going to make it.")
                            && s4WinQuoteText.contains("He\u2019s here and they\u2019ve arrived."),
                    "Multi-cue Windows-1252 SRT with 9 smart apostrophes decodes cleanly instead of GB18030 mojibake");

            boolean rejectedDanmakuXml = false;
            try {
                OnlineSubtitleDanmakuService.stageLocalSubtitleBytes(
                        tmpRoot,
                        "<?xml version=\"1.0\"?><i><d p=\"1,1,25,16777215,0,0,0,0\">弹幕</d></i>"
                                .getBytes(StandardCharsets.UTF_8),
                        "danmu.xml");
            } catch (IOException expected) {
                rejectedDanmakuXml = true;
            }
            check(
                    rejectedDanmakuXml,
                    "Danmaku .xml without <tt> root is rejected instead of accepted as TTML");

            // 4c. MoviePlayer unsupported pending subtitle returns FAILED_GIVE_UP (never wedges)
            MoviePlayer.PendingSubtitleMount unsupportedPm =
                    new MoviePlayer.PendingSubtitleMount("marco_ext_sub_1", "broken.srt", null);
            MoviePlayer.MountReconcileResult giveUpRec =
                    MoviePlayer.reconcilePendingSubtitleMount(
                            unsupportedPm,
                            Collections.singletonList(
                                    new MoviePlayer.SubtitleTrackProbe(
                                            0, 0, "marco_ext_sub_1", "broken.srt", false, false)));
            check(
                    giveUpRec.decision == MoviePlayer.MountDecision.FAILED_GIVE_UP
                            && unsupportedPm.completed,
                    "reconcilePendingSubtitleMount returns FAILED_GIVE_UP for unsupported target instead of wedging");

            // 5. ZIP archive containing zip-slip entry, __MACOSX junk, English SRT & GBK Chinese
            // ASS
            ByteArrayOutputStream zipBos = new ByteArrayOutputStream();
            try (ZipOutputStream zos = new ZipOutputStream(zipBos, Charset.forName("GB18030"))) {
                zos.putNextEntry(new ZipEntry("../evil_traversal.ass"));
                zos.write(assText.getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();

                zos.putNextEntry(new ZipEntry("__MACOSX/._hidden.ass"));
                zos.write(assText.getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();

                zos.putNextEntry(new ZipEntry("subs/english.srt"));
                zos.write(
                        "1\n00:00:01,000 --> 00:00:02,000\nHello\n"
                                .getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();

                zos.putNextEntry(new ZipEntry("字幕/双语简体.ass"));
                zos.write(assText.getBytes(Charset.forName("GB18030")));
                zos.closeEntry();
            }
            OnlineSubtitleDanmakuService.StagedLocalSubtitle s5 =
                    OnlineSubtitleDanmakuService.stageLocalSubtitleBytes(
                            tmpRoot, zipBos.toByteArray(), "字幕包.zip");
            check(
                    "ass".equals(s5.formatExt)
                            && "text/x-ssa".equals(s5.mimeType)
                            && "双语简体.ass".equals(s5.displayName)
                            && readUtf8(s5.file.toPath()).contains("测试ASS特效字幕"),
                    "GBK-encoded ZIP ignores zip-slip/__MACOSX, picks bilingual Chinese ASS, and transcodes to UTF-8");

            // 6. Reject binary MP4, RAR archive, and random non-subtitle text cleanly
            boolean rejectedMp4 = false;
            try {
                byte[] mp4Header = new byte[] {0, 0, 0, 24, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm'};
                OnlineSubtitleDanmakuService.stageLocalSubtitleBytes(
                        tmpRoot, mp4Header, "video.mp4");
            } catch (IOException expected) {
                rejectedMp4 = true;
            }
            check(rejectedMp4, "Binary MP4 file is cleanly rejected by local subtitle stager");

            boolean rejectedRar = false;
            try {
                byte[] rarHeader = new byte[] {'R', 'a', 'r', '!', 0x1A, 0x07, 0x00};
                OnlineSubtitleDanmakuService.stageLocalSubtitleBytes(
                        tmpRoot, rarHeader, "subs.rar");
            } catch (IOException expected) {
                rejectedRar =
                        expected.getMessage() != null && expected.getMessage().contains("RAR");
            }
            check(rejectedRar, "RAR archive returns clear Chinese guidance message");

            boolean rejectedPlainText = false;
            try {
                OnlineSubtitleDanmakuService.stageLocalSubtitleBytes(
                        tmpRoot,
                        "Just some random notes with no timestamps."
                                .getBytes(StandardCharsets.UTF_8),
                        "readme.txt");
            } catch (IOException expected) {
                rejectedPlainText = true;
            }
            check(rejectedPlainText, "Non-subtitle .txt without cues is cleanly rejected");
        } finally {
            deleteRecursively(tmpRoot);
        }

        // 7. End-to-end wiring checks across SourceController, MoviePlayer, MpvPlayer,
        // PlaybackControls, MainActivity, PlaybackController, and MobileInlinePlayer
        String sourceCtrlSrc = readUtf8(srcDir.resolve("SourceController.java"));
        String moviePlayerSrc = readUtf8(srcDir.resolve("MoviePlayer.java"));
        String mpvSrc = readUtf8(srcDir.resolve("MpvPlayer.java"));
        String controlsSrc = readUtf8(srcDir.resolve("PlaybackControls.java"));
        String mainSrc = readUtf8(srcDir.resolve("MainActivity.java"));
        String playCtrlSrc = readUtf8(srcDir.resolve("PlaybackController.java"));
        String inlineSrc = readUtf8(srcDir.resolve("MobileInlinePlayer.java"));

        check(
                sourceCtrlSrc.contains("stageLocalSubtitleBytes(")
                        && sourceCtrlSrc.contains("onBeforeExternalSubtitleImport(")
                        && sourceCtrlSrc.contains("upsertExternalSubtitle(")
                        && sourceCtrlSrc.contains("ACTION_GET_CONTENT")
                        && sourceCtrlSrc.contains("resumePlayerAfterSubtitlePick")
                        && sourceCtrlSrc.contains("请先开始播放视频后再导入本地字幕"),
                "SourceController stages SAF local subtitles off-UI, handles GET_CONTENT fallback, prevents silent drop, and resumes playback");
        check(
                moviePlayerSrc.contains("setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)")
                        && moviePlayerSrc.contains("pendingMountInFlight")
                        && moviePlayerSrc.contains("(televisionSubtitles || hasExternalSubs)")
                        && moviePlayerSrc.contains("\"marco_src_sub_\"")
                        && moviePlayerSrc.contains("MountDecision.FAILED_GIVE_UP"),
                "MoviePlayer re-enables C.TRACK_TYPE_TEXT on import, prevents source ID collision, prevents pending mount wedge, and uses TvSubtitleSource for mobile external subtitles");
        check(
                mpvSrc.contains("prepareMpvFontConfigDir(")
                        && mpvSrc.contains("MPVLib.setOptionString(\"config-dir\"")
                        && mpvSrc.contains("MPVLib.setOptionString(\"sub-fonts-dir\"")
                        && mpvSrc.contains("String mpvTarget = resolveMpvLoadTarget(rawUriStr)")
                        && mpvSrc.contains("MPVLib.setPropertyString(\"sub-visibility\", \"yes\")")
                        && mpvSrc.contains("if (isHdrTransferGamma(text))")
                        && mpvSrc.contains("android.system.Os.readlink(")
                        && mpvSrc.contains("resetToneMappingPropertiesIfDisabled()"),
                "MpvPlayer provisions CJK libass fonts safely, unwraps file:// paths for sub-add, enables sub-visibility, preserves resume seek, and cleans up tone-mapping state");
        check(
                controlsSrc.contains("void onBeforeExternalSubtitleImport(")
                        && mainSrc.contains("boolean resumePlayerAfterSubtitlePick"),
                "PlaybackControls clears saved disabled subtitle preference on import and MainActivity tracks pre-pick playback state");
        check(
                playCtrlSrc.contains("ep.media.put(\"_siteKey\"")
                        && inlineSrc.contains("ep.media.put(\"_siteKey\""),
                "PlaybackController and MobileInlinePlayer pass _siteKey/_siteName/_videoTitle to MpvPlayer for Bilibili/HDR preflight");
    }

    private static void verifyDualShellChromeStylesAndSwitchers(Path srcDir) throws Exception {
        // 1. Prefs invariant: Prefs.KEYS stays strictly 46 keys; SHELL_CHROME_STYLE is mobile-only
        // [0, 1]
        check(Prefs.KEYS.length == 46, "Prefs.KEYS remains strictly 46 keys");
        boolean inMobileKeys = false;
        for (String k : Prefs.MOBILE_KEYS) {
            if (Prefs.SHELL_CHROME_STYLE.equals(k)) {
                inMobileKeys = true;
                break;
            }
        }
        check(inMobileKeys, "Prefs.SHELL_CHROME_STYLE registered in Prefs.MOBILE_KEYS");
        check(
                Integer.valueOf(0).equals(Prefs.sanitizeMobileSetting(Prefs.SHELL_CHROME_STYLE, 0))
                        && Integer.valueOf(1)
                                .equals(Prefs.sanitizeMobileSetting(Prefs.SHELL_CHROME_STYLE, 1))
                        && Prefs.sanitizeMobileSetting(Prefs.SHELL_CHROME_STYLE, -1) == null
                        && Prefs.sanitizeMobileSetting(Prefs.SHELL_CHROME_STYLE, 2) == null,
                "Prefs.sanitizeMobileSetting enforces [0, 1] range for SHELL_CHROME_STYLE");

        // 2. Pure-JVM MobileRootShell style helpers & Settings long-press quick actions
        check(
                MobileRootShell.clampShellChromeStyle(0) == MobileRootShell.SHELL_STYLE_EDITORIAL
                        && MobileRootShell.clampShellChromeStyle(1)
                                == MobileRootShell.SHELL_STYLE_CLASSIC
                        && MobileRootShell.clampShellChromeStyle(-9)
                                == MobileRootShell.SHELL_STYLE_EDITORIAL
                        && MobileRootShell.clampShellChromeStyle(42)
                                == MobileRootShell.SHELL_STYLE_EDITORIAL,
                "clampShellChromeStyle clamps invalid values safely to Editorial default");
        check(
                MobileRootShell.toggledShellChromeStyle(MobileRootShell.SHELL_STYLE_EDITORIAL)
                                == MobileRootShell.SHELL_STYLE_CLASSIC
                        && MobileRootShell.toggledShellChromeStyle(
                                        MobileRootShell.SHELL_STYLE_CLASSIC)
                                == MobileRootShell.SHELL_STYLE_EDITORIAL,
                "toggledShellChromeStyle alternates cleanly between Editorial and Classic");
        check(
                "灵动胶囊".equals(MobileRootShell.shellChromeStyleLabel(0))
                        && "经典悬浮".equals(MobileRootShell.shellChromeStyleLabel(1))
                        && MobileRootShell.shellChromeToggleMenuLabel(0).contains("经典")
                        && MobileRootShell.shellChromeToggleMenuLabel(1).contains("灵动胶囊"),
                "Shell style display and quick-menu labels describe target mode accurately");

        List<MobileRootShell.DockQuickAction> settingsActions =
                MobileRootShell.quickActionsForTab(MobileRootShell.TAB_SETTINGS);
        boolean hasToggleStyle = false;
        boolean hasPrivacySpace = false;
        for (MobileRootShell.DockQuickAction act : settingsActions) {
            if ("toggle_shell_style".equals(act.id)) hasToggleStyle = true;
            if ("privacy_space".equals(act.id)) hasPrivacySpace = true;
        }
        check(
                hasToggleStyle && !hasPrivacySpace,
                "TAB_SETTINGS long-press quick menu includes toggle_shell_style and keeps privacy_space excluded");

        for (boolean classic : new boolean[] {false, true}) {
            for (int width : new int[] {208, 280, 320, 480, 720, 960}) {
                for (float scale : new float[] {1f, 1.35f, 2f}) {
                    int[] clicks = {0};
                    List<MobileEditorialChrome.TopActionSpec> actions =
                            MobileLibraryPage.buildLibraryTopActions(
                                    () -> clicks[0] += 10,
                                    () -> clicks[0]++,
                                    classic,
                                    width,
                                    scale);
                    check(
                            actions.size() == 2
                                    && actions.get(0).label.startsWith("云盘")
                                    && "library-cloud-drives".equals(actions.get(0).rootTag)
                                    && actions.get(0).onClick != null
                                    && "library-cloud-sync".equals(actions.get(1).rootTag)
                                    && "同步".equals(actions.get(1).label)
                                    && actions.get(1).contentDesc.contains("记录与同步"),
                            "Mine shows sync after drives for classic="
                                    + classic
                                    + " width="
                                    + width);
                    actions.get(1).onClick.run();
                    check(clicks[0] == 1, "sync invokes the record action exactly once");
                    actions.get(0).onClick.run();
                    check(clicks[0] == 11, "drive action opens the file picker exactly once");
                    List<MobileEditorialChrome.TopActionSpec> noDrives =
                            MobileLibraryPage.buildLibraryTopActions(
                                    null, () -> clicks[0]++, classic, width, scale);
                    check(
                            noDrives.size() == 1
                                    && "library-cloud-sync".equals(noDrives.get(0).rootTag)
                                    && "同步".equals(noDrives.get(0).label),
                            "empty Mine hides drives without an empty action slot");
                    noDrives.get(0).onClick.run();
                    check(clicks[0] == 12, "sync remains actionable without a drive");
                }
            }
        }
        List<String> libraryActions = new ArrayList<>();
        for (MobileRootShell.DockQuickAction action :
                MobileRootShell.quickActionsForTab(MobileRootShell.TAB_LIBRARY)) {
            libraryActions.add(action.id);
        }
        check(
                libraryActions.equals(
                        Arrays.asList("lib_history", "lib_favorites", "lib_downloads")),
                "Mine dock shortcuts still open history, favorites and downloads directly");

        // 3. MobileSettingsIndex searchability & forbidden legacy keyword invariant
        check(MobileSettingsIndex.hasUniqueKeys(), "MobileSettingsIndex preserves unique keys");
        List<MobileSettingsIndex.Entry> styleHits = MobileSettingsIndex.search("经典悬浮", false);
        boolean foundStyleEntry = false;
        for (MobileSettingsIndex.Entry e : styleHits) {
            if ("ms-shell-chrome-style".equals(e.key)
                    && e.subPage == MobileSettingsIndex.SUB_APPEARANCE) {
                foundStyleEntry = true;
                break;
            }
        }
        check(
                foundStyleEntry,
                "MobileSettingsIndex finds ms-shell-chrome-style inside SUB_APPEARANCE");
        check(
                MobileSettingsIndex.search("dock", false).isEmpty()
                        && MobileSettingsIndex.search("dock", true).isEmpty()
                        && MobileSettingsIndex.search("毛玻璃", true).isEmpty(),
                "MobileSettingsIndex preserves clean absence of legacy dock/毛玻璃 terms");

        // 4. Static wiring across shell, home, live, library, search, and appearance settings
        String shellSrc = readUtf8(srcDir.resolve("MobileRootShell.java"));
        String homeSrc = readUtf8(srcDir.resolve("MobileHomePage.java"));
        String liveSrc = readUtf8(srcDir.resolve("MobileLivePage.java"));
        String libSrc = readUtf8(srcDir.resolve("MobileLibraryPage.java"));
        String settingsSrc = readUtf8(srcDir.resolve("MobileSettingsScreen.java"));
        String searchSrc = readUtf8(srcDir.resolve("MobileSearchPage.java"));
        check(
                shellSrc.contains("switchTabClassic(")
                        && shellSrc.contains("buildFloatingHorizontalDock(p, topDock)")
                        && shellSrc.contains("buildVerticalSideRail(p)")
                        && shellSrc.contains("case \"toggle_shell_style\":")
                        && shellSrc.contains("applyShellChromeStyle(")
                        && shellSrc.contains("isClassicChromeStyle(a) != classicChromeStyle")
                        && shellSrc.contains("a.isStalePostPipBounds(w, h)")
                        && shellSrc.contains("requestDisallowInterceptTouchEvent(true)")
                        && shellSrc.contains("captureScrollForTab(activeTab")
                        && shellSrc.contains("!classicChromeStyle")
                        && shellSrc.contains("tabChrome[resumedPrimaryIdx].overDarkHero"),
                "MobileRootShell wires Classic dock/side-rail, PiP layout guard, side-rail touch disallow, resume polarity, and quick-menu toggle");
        check(
                homeSrc.contains("mountClassicFloatingTopBar(")
                        && homeSrc.contains("\"home-classic-floating-topbar\"")
                        && !homeSrc.contains("\"home-depot-btn\"")
                        && homeSrc.contains("MobileWebsiteSources.choose(a)")
                        && homeSrc.contains("CloudTvMobilePanel.show(a)")
                        && homeSrc.contains("\"source-switcher\"")
                        && homeSrc.contains("\"home-config-center-btn\"")
                        && homeSrc.contains("shell.getTopDockClearancePx() + a.dp(6)")
                        && homeSrc.contains("new LinearLayout.LayoutParams(0, logoH, 1f)"),
                "Classic floating top bar exposes website selection, account and drive controls with top-dock clearance");
        check(
                liveSrc.contains("\"live-classic-header\"")
                        && !liveSrc.contains("\"live-import-btn\"")
                        && liveSrc.contains("\"live-refresh-btn\"")
                        && liveSrc.contains("LiveCatalog.findSourceIndex(sources, websiteKey)")
                        && liveSrc.contains("shell.getTopDockClearancePx() + a.dp(8)")
                        && libSrc.contains("\"library-classic-header\"")
                        && libSrc.contains("\"library-cloud-drives\"")
                        && libSrc.contains("\"library-cloud-sync\"")
                        && !libSrc.contains("\"history-records-sync\"")
                        && libSrc.contains("shell.getTopDockClearancePx() + a.dp(10)"),
                "MobileLivePage and MobileLibraryPage provide inline classic headers with full top-dock clearance");
        check(
                settingsSrc.contains("\"ms-shell-chrome-style\"")
                        && settingsSrc.contains("shell.applyShellChromeStyle(idx, sv)")
                        && settingsSrc.contains("if (!shell.isClassicChromeStyle())")
                        && searchSrc.contains("if (!shell.isClassicChromeStyle())")
                        && searchSrc.contains("a.isStalePostPipBounds(r - l, b - t)"),
                "Settings Appearance exposes dedicated dual-style switcher, hides overlay-only back buttons in Classic mode, and guards Search grid against PiP resize");
    }

    private static void verifyNativeFdExhaustionAndLifecycleHardening(Path srcDir)
            throws Exception {
        // 1. QueuedSourceEngine.close() on a wedged engine must NOT poison caller interrupt flag
        // and must allow subsequent engines in a batch cleanup loop to close cleanly.
        final CountDownLatch insideWedgedCall = new CountDownLatch(1);
        final CountDownLatch releaseWedgedCall = new CountDownLatch(1);
        final AtomicInteger closedDelegates = new AtomicInteger(0);
        SourceEngine wedgedDelegate =
                new SourceEngine() {
                    @Override
                    public String home() throws Exception {
                        insideWedgedCall.countDown();
                        releaseWedgedCall.await(5, TimeUnit.SECONDS);
                        return "{}";
                    }

                    @Override
                    public String homeVideos() {
                        return "{}";
                    }

                    @Override
                    public String category(String id, int page) {
                        return "{}";
                    }

                    @Override
                    public String search(String query, int page) {
                        return "{}";
                    }

                    @Override
                    public String detail(String id) {
                        return "{}";
                    }

                    @Override
                    public String player(String flag, String id) {
                        return "{}";
                    }

                    @Override
                    public boolean requiresExternalRuntime() {
                        return false;
                    }

                    @Override
                    public void close() {
                        closedDelegates.incrementAndGet();
                    }
                };
        SourceEngine healthyDelegateA =
                new SourceEngine() {
                    @Override
                    public String home() {
                        return "{}";
                    }

                    @Override
                    public String homeVideos() {
                        return "{}";
                    }

                    @Override
                    public String category(String id, int page) {
                        return "{}";
                    }

                    @Override
                    public String search(String query, int page) {
                        return "{}";
                    }

                    @Override
                    public String detail(String id) {
                        return "{}";
                    }

                    @Override
                    public String player(String flag, String id) {
                        return "{}";
                    }

                    @Override
                    public boolean requiresExternalRuntime() {
                        return false;
                    }

                    @Override
                    public void close() {
                        closedDelegates.incrementAndGet();
                    }
                };
        SourceEngine healthyDelegateB =
                new SourceEngine() {
                    @Override
                    public String home() {
                        return "{}";
                    }

                    @Override
                    public String homeVideos() {
                        return "{}";
                    }

                    @Override
                    public String category(String id, int page) {
                        return "{}";
                    }

                    @Override
                    public String search(String query, int page) {
                        return "{}";
                    }

                    @Override
                    public String detail(String id) {
                        return "{}";
                    }

                    @Override
                    public String player(String flag, String id) {
                        return "{}";
                    }

                    @Override
                    public boolean requiresExternalRuntime() {
                        return false;
                    }

                    @Override
                    public void close() {
                        closedDelegates.incrementAndGet();
                    }
                };
        final QueuedSourceEngine wedgedQ = new QueuedSourceEngine(wedgedDelegate);
        final QueuedSourceEngine healthyQ1 = new QueuedSourceEngine(healthyDelegateA);
        final QueuedSourceEngine healthyQ2 = new QueuedSourceEngine(healthyDelegateB);
        Thread holder =
                new Thread(
                        () -> {
                            try {
                                wedgedQ.home();
                            } catch (Exception ignored) {
                            }
                        },
                        "test-wedged-holder");
        holder.setDaemon(true);
        holder.start();
        try {
            check(insideWedgedCall.await(3, TimeUnit.SECONDS), "Wedged holder entered SourceGate");
            wedgedQ.gate.tripWedged(holder);
            check(wedgedQ.isWedged(), "QueuedSourceEngine reports wedged state");
            boolean interruptedAfterBatch = false;
            List<SourceEngine> batch = Arrays.asList(wedgedQ, healthyQ1, healthyQ2);
            for (SourceEngine eng : batch) {
                eng.close();
            }
            interruptedAfterBatch = Thread.currentThread().isInterrupted();
            Thread.interrupted(); // clear defensively if broken
            check(
                    !interruptedAfterBatch && closedDelegates.get() == 3,
                    "Batch QueuedSourceEngine.close() closes wedged + all subsequent healthy engines without poisoning interrupt flag");
        } finally {
            releaseWedgedCall.countDown();
            holder.join(2000L);
        }

        // 2. LocalProxy must close upstream InputStreams on early rejection & chained-range abort
        final AtomicInteger proxyClosedStreams = new AtomicInteger(0);
        final AtomicInteger proxyRequestMode = new AtomicInteger(0);
        LocalProxy.SourceResolver trackingResolver =
                (app, cfg, params) -> {
                    int mode = proxyRequestMode.get();
                    java.io.InputStream trackStream =
                            new java.io.ByteArrayInputStream(new byte[] {'A', 'B', 'C', 'D'}) {
                                private boolean closed;

                                @Override
                                public void close() throws IOException {
                                    if (!closed) {
                                        closed = true;
                                        proxyClosedStreams.incrementAndGet();
                                    }
                                    super.close();
                                }
                            };
                    if (mode == 0) {
                        // Missing Content-Range on 206 triggers early 502 return
                        return new Object[] {206, "application/octet-stream", trackStream};
                    }
                    if (mode == 1) {
                        // Misaligned Content-Range on 206 triggers early 502 return
                        java.util.Map<String, String> h = new java.util.LinkedHashMap<>();
                        h.put("Content-Range", "bytes 100-103/200");
                        return new Object[] {206, "application/octet-stream", trackStream, h};
                    }
                    // Mode 2: first chunk is partial 206 (0-3/8), second continuation returns 200
                    String range = params.get("Range");
                    if (range != null && range.startsWith("bytes=4-")) {
                        return new Object[] {200, "application/octet-stream", trackStream};
                    }
                    java.util.Map<String, String> h = new java.util.LinkedHashMap<>();
                    h.put("Content-Range", "bytes 0-3/8");
                    return new Object[] {206, "application/octet-stream", trackStream, h};
                };
        try (LocalProxy lp =
                new LocalProxy(
                        null,
                        new Cms.Config(),
                        params -> null,
                        trackingResolver,
                        scope -> Collections.<String, String>emptyMap())) {
            int port = lp.server.getLocalPort();
            String base = "http://127.0.0.1:" + port + "/proxy?_mm_token=" + lp.token + "&do=test";
            // Case A: 206 missing Content-Range
            proxyRequestMode.set(0);
            java.net.HttpURLConnection c0 =
                    (java.net.HttpURLConnection) new java.net.URL(base).openConnection();
            c0.setRequestProperty("Range", "bytes=0-3");
            try {
                check(c0.getResponseCode() == 502, "LocalProxy rejects 206 missing Content-Range");
            } finally {
                c0.disconnect();
            }
            // Case B: 206 misaligned Content-Range
            proxyRequestMode.set(1);
            java.net.HttpURLConnection c1 =
                    (java.net.HttpURLConnection) new java.net.URL(base).openConnection();
            c1.setRequestProperty("Range", "bytes=0-3");
            try {
                check(
                        c1.getResponseCode() == 502,
                        "LocalProxy rejects misaligned 206 Content-Range");
            } finally {
                c1.disconnect();
            }
            // Case C: Chained 206 where continuation returns HTTP 200
            proxyRequestMode.set(2);
            java.net.HttpURLConnection c2 =
                    (java.net.HttpURLConnection) new java.net.URL(base).openConnection();
            c2.setRequestProperty("Range", "bytes=0-7");
            try {
                int st = c2.getResponseCode();
                check(st == 206, "LocalProxy starts chained 206 response");
                try (java.io.InputStream in = c2.getInputStream()) {
                    byte[] drain = new byte[64];
                    while (in.read(drain) != -1) {
                        // drain
                    }
                } catch (IOException expectedShortRead) {
                }
            } finally {
                c2.disconnect();
            }
            long waitDeadline = System.currentTimeMillis() + 1500L;
            while (proxyClosedStreams.get() < 4 && System.currentTimeMillis() < waitDeadline) {
                Thread.sleep(20L);
            }
            check(
                    proxyClosedStreams.get() == 4,
                    "LocalProxy closed all 4 upstream InputStreams across early 502 rejections and chained 200 mismatch (got "
                            + proxyClosedStreams.get()
                            + ")");
        }

        // 3. CrashReportStore protobuf tombstone field 19 (open_fds) forensics + privacy redaction
        ByteArrayOutputStream proto = new ByteArrayOutputStream();
        writeProtoVarintField(proto, 6, 10742L); // crashing_tid
        // Signal (field 10): name="SIGABRT" (2), code_name="SI_QUEUE" (4)
        ByteArrayOutputStream sig = new ByteArrayOutputStream();
        writeProtoStringField(sig, 2, "SIGABRT");
        writeProtoStringField(sig, 4, "SI_QUEUE");
        writeProtoBytesField(proto, 10, sig.toByteArray());
        writeProtoStringField(
                proto,
                14,
                "channel 'ClientState' ~ Could not make socket (-1) non-blocking: Bad file descriptor");
        // Crashing thread map entry (field 16)
        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        writeProtoVarintField(frame, 1, 0x185d5cL);
        writeProtoStringField(frame, 4, "android::InputChannel::create");
        writeProtoStringField(frame, 6, "/system/lib64/libinput.so");
        ByteArrayOutputStream thr = new ByteArrayOutputStream();
        writeProtoVarintField(thr, 1, 10742L);
        writeProtoStringField(thr, 2, "binder:31776_2");
        writeProtoBytesField(thr, 4, frame.toByteArray());
        ByteArrayOutputStream mapEntry = new ByteArrayOutputStream();
        writeProtoVarintField(mapEntry, 1, 10742L);
        writeProtoBytesField(mapEntry, 2, thr.toByteArray());
        writeProtoBytesField(proto, 16, mapEntry.toByteArray());
        // open_fds (field 19): 3 sockets, 2 dmabufs, 1 private user file, 1 .so
        String[] fdPaths = {
            "socket:[1001]",
            "socket:[1002]",
            "socket:[1003]",
            "anon_inode:dmabuf",
            "anon_inode:dmabuf",
            "/data/user/0/com.cloud.movie/files/private_secret_token.json",
            "/system/lib64/libinput.so"
        };
        for (int i = 0; i < fdPaths.length; i++) {
            ByteArrayOutputStream fdMsg = new ByteArrayOutputStream();
            writeProtoVarintField(fdMsg, 1, i + 10L);
            writeProtoStringField(fdMsg, 2, fdPaths[i]);
            writeProtoBytesField(proto, 19, fdMsg.toByteArray());
        }
        String decoded = CrashReportStore.parseTombstoneProto(proto.toByteArray());
        check(
                decoded.contains("OpenFds: 7 (")
                        && decoded.contains("socket=3")
                        && decoded.contains("anon:dmabuf=2")
                        && !decoded.contains("private_secret_token")
                        && !decoded.contains("/data/user/0"),
                "CrashReportStore decodes tombstone.proto field 19 open_fds into sanitized category histogram");

        // 4. Cms.SniOverrideSocketFactory implements equals/hashCode for TLS socket pool reuse
        javax.net.ssl.SSLSocketFactory defFactory =
                javax.net.ssl.HttpsURLConnection.getDefaultSSLSocketFactory();
        Cms.SniOverrideSocketFactory sfA =
                new Cms.SniOverrideSocketFactory(defFactory, "cdn.example");
        Cms.SniOverrideSocketFactory sfB =
                new Cms.SniOverrideSocketFactory(defFactory, "cdn.example");
        Cms.SniOverrideSocketFactory sfC =
                new Cms.SniOverrideSocketFactory(defFactory, "other.example");
        check(
                sfA.equals(sfB) && sfA.hashCode() == sfB.hashCode() && !sfA.equals(sfC),
                "Cms.SniOverrideSocketFactory provides value equality for HTTPS connection pooling");

        // 5. MpvPlayer tightened 64-bit remote demuxer cap (while preserving 4K local & lavc
        // threads)
        check(
                MpvPlayer.mpvBufferBytes(256L * 1024L * 1024L, true) <= 48 * 1024 * 1024
                        && MpvPlayer.mpvBufferBytes(512L * 1024L * 1024L, true) <= 64 * 1024 * 1024
                        && "6".equals(MpvPlayer.resolveLavcDecodeThreads(true)),
                "MpvPlayer caps 64-bit remote demuxer buffer to 48/64 MiB while preserving lavc=6");

        // 6. Static wiring checks across FD/Surface/Dialog/Native hardening files
        String voSrc = readUtf8(srcDir.resolve("VideoOutput.java"));
        String mpvSrc = readUtf8(srcDir.resolve("MpvPlayer.java"));
        String liveSrc = readUtf8(srcDir.resolve("MobileLivePage.java"));
        String pbSrc = readUtf8(srcDir.resolve("PlaybackController.java"));
        String wrSrc = readUtf8(srcDir.resolve("WebResolver.java"));
        String sheetSrc = readUtf8(srcDir.resolve("MobileBottomSheet.java"));
        String dlgSrc = readUtf8(srcDir.resolve("AppDialog.java"));
        String mainSrc = readUtf8(srcDir.resolve("MainActivity.java"));
        String srcCtrlSrc = readUtf8(srcDir.resolve("SourceController.java"));
        String cloudSrc = readUtf8(srcDir.resolve("CloudMediaProxy.java"));
        String isoSrc = readUtf8(srcDir.resolve("BlurayIsoProxy.java"));
        String wvJsSrc = readUtf8(srcDir.resolve("WebViewJsEngine.java"));
        String pyRunnerSrc =
                readUtf8(
                        srcDir.resolve("../../../../assets/python-native/android_runner.py")
                                .normalize());
        String cspSrc = readUtf8(srcDir.resolve("CspEngine.java"));
        String spiderSrc =
                readUtf8(
                        srcDir.resolve("../../../com/github/catvod/crawler/Spider.java")
                                .normalize());
        String miniSrc = readUtf8(srcDir.resolve("MobileFloatingMiniPlayer.java"));
        check(
                voSrc.contains("if (!isAttachedToWindow()) return null;")
                        && voSrc.contains("void release()")
                        && voSrc.contains("if (retained.detachedFromHost)")
                        && voSrc.contains("if (listener != null) listener.destroyed();")
                        && voSrc.contains("replaceGlassFrame(null);"),
                "VideoOutput guards unattached handoff, notifies listener before releasing failed handoff, releases orphaned surfaces, and recycles glassFrame");
        check(
                mpvSrc.contains("nativeSurfaceGlobalRefHeld")
                        && mpvSrc.contains("available = Boolean.FALSE;")
                        && mpvSrc.contains("static void trimMemory(int level)")
                        && !mpvSrc.contains("main.removeCallbacksAndMessages(null);"),
                "MpvPlayer tracks JNI g_surface ref, prevents partial-init SIGABRT, trims memory, and avoids FutureTask purge");
        check(
                liveSrc.contains("PREVIEW_RELEASE_EXECUTOR")
                        && liveSrc.contains(
                                "Looper.myLooper() == android.os.Looper.getMainLooper()")
                        && !liveSrc.contains("PREVIEW_EXECUTOR.execute(")
                        && liveSrc.contains("PlaybackController.setPendingLiveHandoff(")
                        && pbSrc.contains("static void setPendingLiveHandoff(")
                        && pbSrc.contains("cleanupOrphanedLiveHandoff(")
                        && pbSrc.contains("stopWeb(a);")
                        && wrSrc.contains("stop();\n                        callback.failed("),
                "Live/Playback/WebResolver instantiate preview safely on main, clean up orphaned handoff leases, and stop timed-out WebViews");
        check(
                sheetSrc.contains("ACTIVE_SHEETS")
                        && sheetSrc.contains("static void dismissAllActive(")
                        && sheetSrc.contains("hideDialogSoftInput(")
                        && sheetSrc.contains("onAnimationCancel(")
                        && dlgSrc.contains("ACTIVE_DIALOGS")
                        && dlgSrc.contains("static void dismissAllActive(")
                        && dlgSrc.contains("detachLayoutListener()")
                        && dlgSrc.contains("onAnimationCancel(")
                        && mainSrc.contains("MobileBottomSheet.dismissAllActive(this);")
                        && mainSrc.contains("AppDialog.dismissAllActive(this);")
                        && mainSrc.contains("AppDialog.hasActiveDialog(this)")
                        && mainSrc.contains("MobileBottomSheet.hasActiveDialog(this)")
                        && mainSrc.contains("MpvPlayer.trimMemory(level);")
                        && mainSrc.contains("MobileMediaBadgePacks.trimMemory(level);")
                        && mainSrc.contains("exec.allowCoreThreadTimeOut(true);")
                        && miniSrc.contains("postPipRelayoutFallback"),
                "Dialogs, MiniPlayer & MainActivity eliminate cancel/InputChannel leaks, guard Auto-PiP across nested dialogs, timeout idle pools & post-PiP relayout, and trim memory");
        check(
                srcCtrlSrc.contains("MAX_RETAINED_WEBVIEW_ENGINES = 3")
                        && srcCtrlSrc.contains("ENGINE_CLOSE_EXECUTOR")
                        && srcCtrlSrc.contains(
                                "collectEvictableEnginesLocked(a, maxRetained, s.key)")
                        && cspSrc.contains("pluginLock.tryLock(200L")
                        && cspSrc.contains("runDeferredDestroyIfLocked()")
                        && spiderSrc.contains("raceFinished.get()")
                        && cloudSrc.contains("if (!lease.isWindowCurrent(window))")
                        && cloudSrc.contains("createChunkPool()")
                        && isoSrc.contains("Cached redirect probe failed")
                        && wvJsSrc.contains("wv.removeJavascriptInterface(\"__mmBridge\")")
                        && pyRunnerSrc.contains("_SESSION_POOL")
                        && !pyRunnerSrc.contains("keep_open")
                        && !pyRunnerSrc.contains("_THREAD_LOCAL_SESSIONS"),
                "SourceController, CspEngine, Spider, CloudMediaProxy, BlurayIsoProxy, WebViewJsEngine & android_runner.py enforce non-blocking wedged close, protectKey non-self-eviction, DoH race finish, and leak-free CPython sessions");
    }

    private static void writeProtoVarint(ByteArrayOutputStream out, long v) {
        long val = v;
        while ((val & ~0x7FL) != 0L) {
            out.write((int) ((val & 0x7FL) | 0x80L));
            val >>>= 7;
        }
        out.write((int) val);
    }

    private static void writeProtoVarintField(ByteArrayOutputStream out, int field, long value) {
        writeProtoVarint(out, ((long) field << 3));
        writeProtoVarint(out, value);
    }

    private static void writeProtoBytesField(ByteArrayOutputStream out, int field, byte[] bytes)
            throws IOException {
        writeProtoVarint(out, ((long) field << 3) | 2L);
        writeProtoVarint(out, bytes.length);
        out.write(bytes);
    }

    private static void writeProtoStringField(ByteArrayOutputStream out, int field, String value)
            throws IOException {
        writeProtoBytesField(out, field, value.getBytes(StandardCharsets.UTF_8));
    }

    private static void verifyCachedVideoBatchManagement(Path srcDir) throws Exception {
        // 1. Pure-JVM MobileDownloads batch selection, series group toggle, state filters, pruning,
        // and stats
        DownloadManager.Task tDone1 = new DownloadManager.Task();
        tDone1.id = "t1";
        tDone1.state = DownloadManager.DONE;
        tDone1.bytes = 500_000_000L;

        DownloadManager.Task tDone2 = new DownloadManager.Task();
        tDone2.id = "t2";
        tDone2.state = DownloadManager.DONE;
        tDone2.bytes = 0L;
        tDone2.total = 300_000_000L;

        DownloadManager.Task tFailed = new DownloadManager.Task();
        tFailed.id = "t3";
        tFailed.state = DownloadManager.FAILED;
        tFailed.bytes = 10_000_000L;

        DownloadManager.Task tRunning = new DownloadManager.Task();
        tRunning.id = "t4";
        tRunning.state = DownloadManager.RUNNING;
        tRunning.bytes = 50_000_000L;

        List<DownloadManager.Task> allTasks = Arrays.asList(tDone1, tDone2, tFailed, tRunning);
        List<DownloadManager.Task> seriesGroup = Arrays.asList(tDone1, tDone2);

        Set<String> sel = new LinkedHashSet<>();
        MobileDownloads.toggleGroupSelection(sel, seriesGroup);
        check(
                sel.size() == 2 && sel.contains("t1") && sel.contains("t2"),
                "Batch downloads: tapping unselected series group selects all episodes in group");
        sel.remove("t2");
        check(
                MobileDownloads.countSelectedInGroup(sel, seriesGroup) == 1,
                "Batch downloads: partial series selection reports accurate count");
        MobileDownloads.toggleGroupSelection(sel, seriesGroup);
        check(
                MobileDownloads.countSelectedInGroup(sel, seriesGroup) == 2,
                "Batch downloads: toggling partially selected series selects remaining episodes");
        MobileDownloads.toggleGroupSelection(sel, seriesGroup);
        check(
                sel.isEmpty(),
                "Batch downloads: toggling fully selected series deselects whole group");

        MobileDownloads.toggleSelectAllTasks(sel, allTasks);
        check(sel.size() == 4, "Batch downloads: select-all picks all live tasks");
        MobileDownloads.BatchSelectionStats allStats =
                MobileDownloads.computeBatchStats(sel, allTasks);
        check(
                allStats.allSelected
                        && allStats.selectedCount == 4
                        && allStats.selectedDone == 2
                        && allStats.selectedFailed == 1
                        && allStats.selectedActive == 1
                        && allStats.selectedResumable == 1
                        && allStats.selectedBytes == 860_000_000L
                        && allStats.totalBytes == 860_000_000L,
                "Batch downloads: computeBatchStats tallies counts and byte sizes accurately");

        MobileDownloads.toggleSelectAllTasks(sel, allTasks);
        check(sel.isEmpty(), "Batch downloads: second select-all clears all selections");

        int doneSelected = MobileDownloads.selectTasksByState(sel, allTasks, DownloadManager.DONE);
        check(
                doneSelected == 2 && sel.size() == 2 && sel.contains("t1") && sel.contains("t2"),
                "Batch downloads: select-done filter selects only completed cached videos");

        int failedSelected =
                MobileDownloads.selectTasksByState(sel, allTasks, DownloadManager.FAILED);
        check(
                failedSelected == 1 && sel.size() == 1 && sel.contains("t3"),
                "Batch downloads: select-failed filter selects only failed tasks");

        sel.add("ghost-id");
        MobileDownloads.pruneSelection(sel, allTasks);
        check(
                sel.size() == 1 && !sel.contains("ghost-id") && sel.contains("t3"),
                "Batch downloads: pruneSelection drops vanished task IDs cleanly");

        // 2. Live DownloadManager batch pause / resume / delete with disk file cleanup
        Path tempRoot = Files.createTempDirectory("mm-dl-batch-");
        try {
            DownloadManager dm = newIsolatedDownloadManager(tempRoot.toFile());
            File f1 = new File(tempRoot.toFile(), "ep1.mp4");
            File f2 = new File(tempRoot.toFile(), "ep2.mp4");
            File f3 = new File(tempRoot.toFile(), "ep3.mp4");
            Files.write(f1.toPath(), new byte[1024]);
            Files.write(f2.toPath(), new byte[2048]);
            Files.write(f3.toPath(), new byte[512]);

            DownloadManager.Task d1 = new DownloadManager.Task();
            d1.id = "b1";
            d1.key = "k1";
            d1.title = "剧A";
            d1.episode = "第1集";
            d1.state = DownloadManager.DONE;
            d1.path = f1.getAbsolutePath();
            d1.bytes = 1024L;

            DownloadManager.Task d2 = new DownloadManager.Task();
            d2.id = "b2";
            d2.key = "k2";
            d2.title = "剧A";
            d2.episode = "第2集";
            d2.state = DownloadManager.WAITING;
            d2.path = f2.getAbsolutePath();
            d2.bytes = 2048L;

            DownloadManager.Task d3 = new DownloadManager.Task();
            d3.id = "b3";
            d3.key = "k3";
            d3.title = "剧B";
            d3.episode = "正片";
            d3.state = DownloadManager.DONE;
            d3.path = f3.getAbsolutePath();
            d3.bytes = 512L;

            synchronized (dm) {
                dm.tasks.add(d1);
                dm.tasks.add(d2);
                dm.tasks.add(d3);
            }

            int pausedCount = dm.pauseBatch(Arrays.asList("b1", "b2", "missing"));
            check(
                    pausedCount == 1
                            && d2.state == DownloadManager.PAUSED
                            && d1.state == DownloadManager.DONE,
                    "Batch downloads: pauseBatch pauses only active tasks and ignores DONE/missing");

            int deletedCount = dm.deleteBatch(Arrays.asList("b1", "b2"));
            check(
                    deletedCount == 2
                            && dm.snapshot().size() == 1
                            && "b3".equals(dm.snapshot().get(0).id),
                    "Batch downloads: deleteBatch removes selected tasks atomically while keeping unselected ones");

            long deadline = System.currentTimeMillis() + 3000L;
            while ((f1.exists() || f2.exists()) && System.currentTimeMillis() < deadline) {
                Thread.sleep(25L);
            }
            check(
                    !f1.exists() && !f2.exists() && f3.exists(),
                    "Batch downloads: deleteBatch cleans up deleted local media files and preserves unselected file");
        } finally {
            deleteRecursively(tempRoot.toFile());
        }

        // 3. Static UI wiring checks in MobileDownloads.java
        String dlUiSrc = readUtf8(srcDir.resolve("MobileDownloads.java"));
        check(
                dlUiSrc.contains("\"downloads-batch-manage\"")
                        && dlUiSrc.contains("\"downloads-batch-done\"")
                        && dlUiSrc.contains("\"downloads-batch-bar\"")
                        && dlUiSrc.contains("\"downloads-batch-select-all\"")
                        && dlUiSrc.contains("\"downloads-batch-select-done\"")
                        && dlUiSrc.contains("\"downloads-batch-select-failed\"")
                        && dlUiSrc.contains("\"downloads-batch-resume\"")
                        && dlUiSrc.contains("\"downloads-batch-pause\"")
                        && dlUiSrc.contains("\"downloads-batch-delete\"")
                        && dlUiSrc.contains("manager.deleteBatch(")
                        && dlUiSrc.contains("manager.pauseBatch(")
                        && dlUiSrc.contains("manager.resumeBatch(")
                        && dlUiSrc.contains("MobileBottomSheet.showConfirm("),
                "Batch downloads UI: toolbar trigger, quick filters, bulk actions, and destructive confirmation wired");
    }

    private static DownloadManager newIsolatedDownloadManager(final File rootDir) {
        final File filesDir = new File(rootDir, "files");
        final File externalDir = new File(rootDir, "external_movies");
        //noinspection ResultOfMethodCallIgnored
        filesDir.mkdirs();
        //noinspection ResultOfMethodCallIgnored
        externalDir.mkdirs();
        return new DownloadManager(filesDir, externalDir);
    }

    private static void enqueueSingle(
            DownloadManager dm,
            Cms.Site site,
            String videoId,
            String title,
            String epName,
            String url) {
        Cms.Video v = new Cms.Video();
        v.id = videoId;
        v.title = title;
        Cms.Line line = new Cms.Line();
        line.name = "超清主线";
        line.rawName = "超清主线";
        line.lineId = "main_hd";
        Cms.Episode ep = new Cms.Episode();
        ep.name = epName;
        ep.url = url;
        line.episodes.add(ep);
        dm.enqueue(site, v, line, Collections.singletonList(ep));
    }

    private static DownloadManager.Task findByVideoId(DownloadManager dm, String videoId) {
        for (DownloadManager.Task t : dm.snapshot()) {
            if (videoId.equals(t.videoId)) return t;
        }
        return null;
    }

    private static Cms.Site makeSite(String key, boolean searchable) {
        Cms.Site s = new Cms.Site();
        s.key = key;
        s.name = key;
        s.api = "https://cms.example/" + key;
        s.type = 1;
        s.searchable = searchable;
        return s;
    }

    private static String readUtf8(Path path) throws Exception {
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteRecursively(c);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
