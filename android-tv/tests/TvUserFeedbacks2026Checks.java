package com.pilipala.marcomovie;

import android.net.Uri;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.datasource.ByteArrayDataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.extractor.DefaultExtractorInput;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.TrackOutput;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * End-to-end regression suite for the 5 Android TV user feedback items:
 * <ol>
 *   <li>Module Management Center ({@link TvModuleManagerDialog}, on-demand CatPaw/Python/JS/JAR)
 *   <li>Bilibili session-scoped playback reliability (engine eviction protection, ephemeral detail
 *       cache bypass, loopback script {@code /proxy} MPD sniff, CDN headers &amp; flag-aware parser
 *       ordering)
 *   <li>Engine consistency ({@code /hls.m3u8} &amp; {@code /seg.<ext>} routes, MPV
 *       {@code allowed_extensions=ALL}, honest active-engine HUD &amp; fallback reset)
 *   <li>Blu-ray ISO Dual-Layer Dolby Vision Profile 7 -&gt; Profile 8.1 RPU conversion &amp; BDAV
 *       PID {@code 0x1011}+{@code 0x1015} merger.
 * </ol>
 */
public final class TvUserFeedbacks2026Checks {
    private static int passed;

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError("FAILED: " + label);
        }
        passed++;
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            throw new IllegalArgumentException("Expected android-tv java source root");
        }
        Path srcDir = Paths.get(args[0]);

        verifyItem1ModuleManager(srcDir);
        verifyItem2BilibiliSessionReliability();
        verifyItem4MpvEngineConsistency(srcDir);
        verifyItem5DolbyVisionIsoProfile7To81();
        verifyItem6SubscriptionRefreshEffectiveness(srcDir);

        System.out.println("TvUserFeedbacks2026Checks: ALL " + passed + " CHECKS PASSED");
    }

    private static void verifyItem1ModuleManager(Path srcDir) throws Exception {
        Cms.Config cfg =
                Cms.parseConfig(
                        "{"
                                + "\"spider\":\"https://example.com/spider.jar;md5;0123456789abcdef0123456789abcdef\","
                                + "\"sites\":["
                                + "{\"key\":\"cp1\",\"name\":\"猫源站\",\"type\":3,\"api\":\"catpaw://0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef/site\"},"
                                + "{\"key\":\"py1\",\"name\":\"B站Py\",\"type\":3,\"api\":\"https://example.com/bili.py\"},"
                                + "{\"key\":\"dr1\",\"name\":\"DRPY站\",\"type\":3,\"api\":\"csp_Drpy\",\"ext\":\"https://example.com/rule.js\"},"
                                + "{\"key\":\"jar1\",\"name\":\"JAR站\",\"type\":3,\"api\":\"csp_AppYsV2\"},"
                                + "{\"key\":\"cms1\",\"name\":\"直连站\",\"type\":1,\"api\":\"https://example.com/api.php/provide/vod/\"}"
                                + "]}",
                        "https://example.com/config.json");
        TvModuleManagerDialog.RequirementSummary req =
                TvModuleManagerDialog.analyzeConfigRequirements(cfg);
        check(req.totalSites == 5, "TV module manager counts all 5 sites");
        check(req.catpawSites == 1, "TV module manager detects catpaw:// site");
        check(req.pythonSites == 1, "TV module manager detects Python spider site");
        check(req.jsDrpySites == 1, "TV module manager detects JS/DRPY site");
        check(req.jarSpiderSites == 1, "TV module manager detects JAR Spider site");
        check(
                req.distinctJarDeclarations == 1,
                "TV module manager collects spider JAR declaration");
        check(req.needsAnyModule(), "TV module manager flags module requirement");
        check(
                "0 B".equals(TvModuleManagerDialog.formatBytes(0))
                        && "2.0 MB".equals(TvModuleManagerDialog.formatBytes(2L * 1024L * 1024L)),
                "TV module manager formats byte sizes");

        String settingsSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("SettingsScreen.java")),
                        StandardCharsets.UTF_8);
        String pickerSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("SourcePicker.java")),
                        StandardCharsets.UTF_8);
        check(
                settingsSrc.contains("settings-module-manager")
                        && settingsSrc.contains("TvModuleManagerDialog.show"),
                "TV SettingsScreen wires 模块管理 entry");
        check(
                pickerSrc.contains("source-module-manager")
                        && pickerSrc.contains("TvModuleManagerDialog.show"),
                "TV SourcePicker wires 模块管理 toolbar pill");
    }

    private static void verifyItem2BilibiliSessionReliability() {
        Cms.Site biliSite = new Cms.Site();
        biliSite.key = "bili_official";
        biliSite.name = "哔哩哔哩精选";
        biliSite.api = "https://example.com/bili.js";
        check(
                SourceController.isEphemeralDetailSite(biliSite),
                "Bilibili site marked ephemeral for detail disk cache");

        Cms.Site normalSite = new Cms.Site();
        normalSite.key = "vod_cms";
        normalSite.name = "普通影视";
        normalSite.api = "https://example.com/vod.php";
        check(
                !SourceController.isEphemeralDetailSite(normalSite),
                "Ordinary CMS site remains eligible for detail disk cache");

        check(
                SourceController.hasEphemeralDetailUrls(
                        "{\"list\":[{\"vod_play_url\":\"正片$http://127.0.0.1:18990/proxy?do=js&siteKey=deadbeef&aid=1\"}]}"),
                "Loopback /proxy detail URLs never persist to detail_v1 disk cache");
        check(
                SourceController.hasEphemeralDetailUrls(
                        "{\"list\":[{\"vod_play_url\":\"第1话$https://upos-sz-mirrorcos.bilivideo.com/upgcxcode/11/22/33.m4s?upsig=xyz\"}]}"),
                "Signed bilivideo URLs never persist to detail_v1 disk cache");
        check(
                !SourceController.hasEphemeralDetailUrls(
                        "{\"list\":[{\"vod_play_url\":\"第1集$https://cdn.example.com/vod/1/index.m3u8\"}]}"),
                "Static m3u8 detail URLs still use detail_v1 disk cache");

        check(
                !MoviePlayer.isBinaryNetdiskLoopbackProxy(
                        "http://127.0.0.1:18990/proxy?do=bili&aid=123"),
                "Script/Bili loopback /proxy route is allowed through sniffMime MPD detection");
        check(
                MoviePlayer.isBinaryNetdiskLoopbackProxy(
                        "http://127.0.0.1:18990/proxy?do=quark&share=abc"),
                "Binary netdisk loopback /proxy?do=quark stays excluded from sniffMime");

        Map<String, String> biliHeaders = new HashMap<>();
        MoviePlayer.applyDefaultOriginHeaders(
                "https://upos-sz-mirrorali.bilivideo.com/upgcxcode/00/11/12345-1-30080.m4s?e=1",
                biliHeaders);
        check(
                "https://www.bilibili.com/".equals(biliHeaders.get("Referer"))
                        && biliHeaders.get("User-Agent") != null
                        && biliHeaders.get("User-Agent").contains("Mozilla/5.0"),
                "Auto-injects Bilibili Referer and browser User-Agent on bilivideo CDN");
        check(
                !MediaDiskCache.isCacheableDirectUrl(
                        "https://upos-sz-mirrorali.bilivideo.com/upgcxcode/00/11/12345.mp4", ""),
                "Excludes signed bilivideo CDN streams from MediaDiskCache");

        List<Cms.Parse> parses = new ArrayList<>();
        Cms.Parse otherFlag = new Cms.Parse();
        otherFlag.name = "优酷解析";
        otherFlag.type = 1;
        otherFlag.url = "https://api.example.com/youku?url=";
        otherFlag.flags.add("youku");
        parses.add(otherFlag);

        Cms.Parse genericJson = new Cms.Parse();
        genericJson.name = "通用JSON";
        genericJson.type = 1;
        genericJson.url = "https://api.example.com/json?url=";
        parses.add(genericJson);

        Cms.Parse biliJson = new Cms.Parse();
        biliJson.name = "B站专属JSON";
        biliJson.type = 1;
        biliJson.url = "https://api.example.com/bili?url=";
        biliJson.flags.add("bilibili");
        parses.add(biliJson);

        List<Cms.Parse> ordered =
                ExternalParserResolver.orderParsersForFlag(parses, "bilibili", "", null, "哔哩源");
        check(
                ordered.size() == 3
                        && ordered.get(0) == biliJson
                        && ordered.get(1) == genericJson
                        && ordered.get(2) == otherFlag,
                "ExternalParserResolver orders flag-matched Bilibili parser ahead of generic & other flags");
        check(
                ExternalParserResolver.shouldRouteThroughExternalParsers(
                        1, 0, "", "https://www.bilibili.com/video/BV1xx411c7mD", parses),
                "Bilibili webpage URL with parse=1 routes through configured external parsers");
    }

    private static void verifyItem4MpvEngineConsistency(Path srcDir) throws Exception {
        String playlist =
                HlsStreamProxy.register("https://vod.example.com/master.m3u8", null, true);
        check(
                playlist.contains("/hls.m3u8?"),
                "HlsStreamProxy emits /hls.m3u8 path so FFmpeg/MPV accepts local HLS proxy");
        check(
                HlsStreamProxy.isHlsPlaylistPath("/hls.m3u8")
                        && HlsStreamProxy.isHlsPlaylistPath("/hls")
                        && !HlsStreamProxy.isHlsPlaylistPath("/seg.ts"),
                "HlsStreamProxy recognizes both /hls.m3u8 and legacy /hls");
        check(
                "/seg.ts"
                                .equals(
                                        HlsStreamProxy.segmentRouteForUrl(
                                                "https://cdn.example.com/disguised_chunk_001.png",
                                                false))
                        && "/seg.m4s"
                                .equals(
                                        HlsStreamProxy.segmentRouteForUrl(
                                                "https://cdn.example.com/chunk_init.m4s?token=1",
                                                false))
                        && "/seg.key"
                                .equals(
                                        HlsStreamProxy.segmentRouteForUrl(
                                                "https://cdn.example.com/enc.key", false)),
                "HlsStreamProxy maps disguised image segments to /seg.ts and fMP4/key extensions");
        check(
                HlsStreamProxy.isHlsSegmentPath("/seg.ts")
                        && HlsStreamProxy.isHlsSegmentPath("/seg.m4s")
                        && HlsStreamProxy.isHlsSegmentPath("/seg"),
                "HlsStreamProxy recognizes all segment extensions plus legacy /seg");

        String mpvSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("MpvPlayer.java")),
                        StandardCharsets.UTF_8);
        String controlsSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("PlaybackControls.java")),
                        StandardCharsets.UTF_8);
        String controllerSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("PlaybackController.java")),
                        StandardCharsets.UTF_8);
        check(
                mpvSrc.contains("allowed_extensions=ALL"),
                "TV MpvPlayer enables allowed_extensions=ALL for HTTP(S) streams");
        check(
                controlsSrc.contains("effectiveActiveEngineMode")
                        && controlsSrc.contains("全局: ")
                        && controllerSrc.contains("clearTransientFallbackFlags"),
                "TV PlaybackControls displays actual active engine and clears transient fallback on new play");
    }

    private static void verifyItem5DolbyVisionIsoProfile7To81() throws Exception {
        byte[] p7Rbsp = buildProfile7MelRpuRbsp();
        byte[] p7AnnexB = DolbyVisionRpuConverter.wrapRbspAsAnnexBUnspec62(p7Rbsp);

        byte[] p81AnnexB =
                DolbyVisionRpuConverter.extractAndConvertRpuFromAnnexB(
                        p7AnnexB, 0, p7AnnexB.length);
        check(
                p81AnnexB != null
                        && p81AnnexB.length > 12
                        && p81AnnexB[0] == 0
                        && p81AnnexB[1] == 0
                        && p81AnnexB[2] == 0
                        && p81AnnexB[3] == 1
                        && ((p81AnnexB[4] >> 1) & 0x3F) == 62,
                "DolbyVisionRpuConverter emits valid Annex-B UNSPEC62 NAL");

        byte[] p81Rbsp =
                DolbyVisionRpuConverter.unescapeEmulationPrevention(
                        p81AnnexB, 6, p81AnnexB.length - 6);
        check(
                p81Rbsp.length >= 8
                        && (p81Rbsp[0] & 0xFF) == 0x19
                        && (p81Rbsp[p81Rbsp.length - 1] & 0xFF) == 0x80,
                "Converted Profile 8.1 RPU starts with 0x19 and ends with 0x80 trailing byte");
        int expectedCrc = DolbyVisionRpuConverter.computeCrc32Mpeg2(p81Rbsp, 1, p81Rbsp.length - 6);
        int actualCrc =
                ((p81Rbsp[p81Rbsp.length - 5] & 0xFF) << 24)
                        | ((p81Rbsp[p81Rbsp.length - 4] & 0xFF) << 16)
                        | ((p81Rbsp[p81Rbsp.length - 3] & 0xFF) << 8)
                        | (p81Rbsp[p81Rbsp.length - 2] & 0xFF);
        check(expectedCrc == actualCrc, "Converted Profile 8.1 RPU passes CRC-32/MPEG-2");

        SimpleBitReader br = new SimpleBitReader(p81Rbsp, 0);
        int prefix = br.readBits(8);
        int rpuType = br.readBits(6);
        int rpuFormat = br.readBits(11);
        int vdrProfile = br.readBits(4);
        int vdrLevel = br.readBits(4);
        int seqPresent = br.readBits(1);
        check(
                prefix == 25 && rpuType == 2 && (rpuFormat & 0x700) == 0 && seqPresent == 1,
                "Converted RPU header structure intact");
        br.readBits(1); // chroma_resampling_explicit_filter_flag
        br.readBits(2); // coef_data_type
        br.readUe(); // coef_log2_denom
        br.readBits(2); // vdr_rpu_normalized_idc
        br.readBits(1); // bl_video_full_range_flag
        br.readUe(); // bl_bit_depth_minus8
        br.readUe(); // el_bit_depth_minus8
        br.readUe(); // vdr_bit_depth_minus8
        br.readBits(1); // spatial_resampling_filter_flag
        br.readBits(3); // reserved_zero_3bits
        int elSpatialResampling = br.readBits(1);
        int disableResidual = br.readBits(1);
        check(
                vdrProfile == 1
                        && vdrLevel == 6
                        && elSpatialResampling == 0
                        && disableResidual == 1,
                "Profile 7 RPU rewritten to Profile 8.1 (vdr_rpu_profile=1, el_spatial=0, disable_residual=1)");

        // Also test Profile 7 FEL (disable_residual_flag=0 with non-zero NLQ parameters)
        byte[] felRbsp = buildProfile7FelRpuRbsp();
        byte[] felAnnexB = DolbyVisionRpuConverter.wrapRbspAsAnnexBUnspec62(felRbsp);
        byte[] felTo81 =
                DolbyVisionRpuConverter.extractAndConvertRpuFromAnnexB(
                        felAnnexB, 0, felAnnexB.length);
        check(
                felTo81 != null && felTo81.length < felAnnexB.length,
                "Profile 7 FEL RPU strips NLQ residuals and rewrites identity Profile 8.1 RPU");

        byte[] dvcc = DolbyVisionRpuConverter.buildProfile81ConfigRecord(3840, 2160, 24f);
        check(
                dvcc.length == 24
                        && dvcc[0] == 1
                        && dvcc[1] == 0
                        && ((dvcc[2] >> 1) & 0x7F) == 8
                        && (dvcc[3] & 0x07) == 0x05 // rpu=1, el=0, bl=1
                        && ((dvcc[4] >> 4) & 0x0F) == 1, // HDR10 compatibility id=1
                "24-byte dvcC config record declares Profile 8.1 HDR10-compatible BL+RPU");

        // End-to-end BDAV 192-byte M2TS dual-layer PID 0x1011 (BL) + PID 0x1015 (EL) merge check
        byte[] m2tsBytes = buildDualLayerDolbyVisionBdavM2ts(p7AnnexB);
        CapturingExtractorOutput out = new CapturingExtractorOutput();
        BdavM2tsExtractor extractor =
                new BdavM2tsExtractor(
                        androidx.media3.extractor.text.SubtitleParser.Factory.UNSUPPORTED);
        extractor.init(out);
        ByteArrayDataSource ds = new ByteArrayDataSource(m2tsBytes);
        ds.open(new DataSpec(Uri.parse("http://127.0.0.1/bluray.m2ts")));
        DefaultExtractorInput input = new DefaultExtractorInput(ds, 0, m2tsBytes.length);
        PositionHolder pos = new PositionHolder();
        int loops = 0;
        while (loops++ < 256) {
            int res = extractor.read(input, pos);
            if (res == Extractor.RESULT_END_OF_INPUT) break;
            if (res == Extractor.RESULT_SEEK) {
                long seekPos = pos.position;
                ByteArrayDataSource seekDs = new ByteArrayDataSource(m2tsBytes);
                seekDs.open(
                        new DataSpec(
                                Uri.parse("http://127.0.0.1/bluray.m2ts"),
                                seekPos,
                                m2tsBytes.length - seekPos));
                input = new DefaultExtractorInput(seekDs, seekPos, m2tsBytes.length);
            }
        }

        CapturingTrack videoTrack = out.tracks.get(0x1011);
        check(
                videoTrack != null && videoTrack.format != null,
                "BDAV extractor emits PID 0x1011 track");
        check(
                MimeTypes.VIDEO_DOLBY_VISION.equals(videoTrack.format.sampleMimeType)
                        && videoTrack.format.codecs != null
                        && videoTrack.format.codecs.startsWith("dvhe.08."),
                "BDAV extractor upgrades dual-layer HEVC+DV track to video/dolby-vision dvhe.08.*");
        boolean hasDvccInit = false;
        for (byte[] init : videoTrack.format.initializationData) {
            if (init != null && init.length == 24 && ((init[2] >> 1) & 0x7F) == 8) {
                hasDvccInit = true;
            }
        }
        check(hasDvccInit, "Upgraded Dolby Vision Format carries 24-byte Profile 8.1 dvcC record");
        check(
                !videoTrack.samples.isEmpty()
                        && containsAnnexBNalType(videoTrack.samples.get(0), 62),
                "Merged Base Layer access unit contains converted Profile 8.1 UNSPEC62 RPU NAL (samples="
                        + videoTrack.samples.size()
                        + ", firstLen="
                        + (videoTrack.samples.isEmpty() ? -1 : videoTrack.samples.get(0).length)
                        + ")");
    }

    private static byte[] buildMinimalDexJar(String marker) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(bos)) {
            zos.putNextEntry(new java.util.zip.ZipEntry("classes.dex"));
            zos.write(("dex\n035\0" + marker).getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        return bos.toByteArray();
    }

    private static void verifyItem6SubscriptionRefreshEffectiveness(Path srcDir) throws Exception {
        // 1. Live loopback HTTP verification: Cms.fetchFreshImport sends no-cache headers AND
        // CspEngine.invalidateHttpJarSelectorsForRefresh re-downloads updated spider.jar while
        // falling back to last-good cached JAR if upstream returns 503.
        final java.util.concurrent.atomic.AtomicReference<String> lastCacheControl =
                new java.util.concurrent.atomic.AtomicReference<>("");
        final java.util.concurrent.atomic.AtomicReference<String> lastPragma =
                new java.util.concurrent.atomic.AtomicReference<>("");
        final java.util.concurrent.atomic.AtomicReference<byte[]> activeJarPayload =
                new java.util.concurrent.atomic.AtomicReference<>(buildMinimalDexJar("spider_v1"));
        final java.util.concurrent.atomic.AtomicBoolean failJar503 =
                new java.util.concurrent.atomic.AtomicBoolean(false);

        try (java.net.ServerSocket server =
                new java.net.ServerSocket(0, 16, java.net.InetAddress.getByName("127.0.0.1"))) {
            final int port = server.getLocalPort();
            Thread acceptLoop =
                    new Thread(
                            () -> {
                                while (!server.isClosed()) {
                                    try (java.net.Socket sock = server.accept()) {
                                        sock.setSoTimeout(3000);
                                        java.io.BufferedReader reader =
                                                new java.io.BufferedReader(
                                                        new java.io.InputStreamReader(
                                                                sock.getInputStream(),
                                                                StandardCharsets.US_ASCII));
                                        String reqLine = reader.readLine();
                                        if (reqLine == null) continue;
                                        String cc = "";
                                        String pragma = "";
                                        String line;
                                        while ((line = reader.readLine()) != null
                                                && !line.isEmpty()) {
                                            int colon = line.indexOf(':');
                                            if (colon > 0) {
                                                String h = line.substring(0, colon).trim();
                                                String v = line.substring(colon + 1).trim();
                                                if ("Cache-Control".equalsIgnoreCase(h)) cc = v;
                                                else if ("Pragma".equalsIgnoreCase(h)) pragma = v;
                                            }
                                        }
                                        lastCacheControl.set(cc);
                                        lastPragma.set(pragma);
                                        java.io.OutputStream out = sock.getOutputStream();
                                        if (reqLine.contains("/spider.jar")) {
                                            if (failJar503.get()) {
                                                out.write(
                                                        "HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                                                .getBytes(
                                                                        StandardCharsets.US_ASCII));
                                            } else {
                                                byte[] body = activeJarPayload.get();
                                                String hdr =
                                                        "HTTP/1.1 200 OK\r\nContent-Type: application/java-archive\r\nContent-Length: "
                                                                + body.length
                                                                + "\r\nConnection: close\r\n\r\n";
                                                out.write(hdr.getBytes(StandardCharsets.US_ASCII));
                                                out.write(body);
                                            }
                                        } else {
                                            byte[] body =
                                                    "{\"sites\":[{\"key\":\"s1\",\"name\":\"鲜活片源\",\"type\":1,\"api\":\"https://vod.example.com/api\"}]}"
                                                            .getBytes(StandardCharsets.UTF_8);
                                            String hdr =
                                                    "HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: "
                                                            + body.length
                                                            + "\r\nConnection: close\r\n\r\n";
                                            out.write(hdr.getBytes(StandardCharsets.US_ASCII));
                                            out.write(body);
                                        }
                                        out.flush();
                                    } catch (Throwable ignored) {
                                    }
                                }
                            },
                            "tv-refresh-test-http");
            acceptLoop.setDaemon(true);
            acceptLoop.start();

            String freshBody = Cms.fetchFreshImport("http://127.0.0.1:" + port + "/sub.json");
            check(
                    freshBody.contains("鲜活片源")
                            && lastCacheControl.get().toLowerCase().contains("no-cache")
                            && "no-cache".equalsIgnoreCase(lastPragma.get()),
                    "Cms.fetchFreshImport sends Cache-Control: no-cache and Pragma: no-cache");

            Path tmpRoot = Files.createTempDirectory("tv-sub-refresh-test");
            java.io.File filesDir = tmpRoot.resolve("files").toFile();
            filesDir.mkdirs();
            String jarUrl = "http://127.0.0.1:" + port + "/spider.jar";
            java.io.File jarV1 = CspEngine.obtainFromFilesDir(null, filesDir, false, jarUrl);
            String shaV1 = CspEngine.digest(jarV1, "SHA-256");

            // Upstream updates spider.jar at the same URL (without ;md5; change in config.json)
            activeJarPayload.set(buildMinimalDexJar("spider_v2_updated_upstream"));
            java.io.File stillCached = CspEngine.obtainFromFilesDir(null, filesDir, false, jarUrl);
            check(
                    shaV1.equals(CspEngine.digest(stillCached, "SHA-256")),
                    "Before refresh invalidation, unpinned cached JAR selector returns cached v1");

            int invalidated = CspEngine.invalidateHttpJarSelectorsForRefresh(filesDir);
            java.io.File jarV2 = CspEngine.obtainFromFilesDir(null, filesDir, false, jarUrl);
            String shaV2 = CspEngine.digest(jarV2, "SHA-256");
            check(
                    invalidated == 1
                            && !shaV1.equals(shaV2)
                            && lastCacheControl.get().toLowerCase().contains("no-cache"),
                    "invalidateHttpJarSelectorsForRefresh forces fresh re-download of updated spider.jar");

            // Offline fallback: if spider CDN fails with 503 after invalidation, restore last-good
            // v2
            CspEngine.invalidateHttpJarSelectorsForRefresh(filesDir);
            failJar503.set(true);
            java.io.File fallbackJar = CspEngine.obtainFromFilesDir(null, filesDir, false, jarUrl);
            check(
                    shaV2.equals(CspEngine.digest(fallbackJar, "SHA-256")),
                    "CspEngine restores last-good cached JAR when upstream spider host returns 503");

            // 2. Volatile cache purge verification (home_snap_v1, detail_v1, js-modules,
            // python-spiders)
            java.io.File cacheDir = tmpRoot.resolve("cache").toFile();
            for (String sub :
                    new String[] {"home_snap_v1", "detail_v1", "js-modules", "python-spiders"}) {
                java.io.File d = new java.io.File(cacheDir, sub);
                d.mkdirs();
                Files.write(
                        new java.io.File(d, "cached.dat").toPath(),
                        "stale".getBytes(StandardCharsets.UTF_8));
            }
            SourceController.purgeVolatileRefreshCaches(cacheDir);
            check(
                    !new java.io.File(cacheDir, "home_snap_v1").exists()
                            && !new java.io.File(cacheDir, "detail_v1").exists()
                            && !new java.io.File(cacheDir, "js-modules").exists()
                            && !new java.io.File(cacheDir, "python-spiders").exists(),
                    "purgeVolatileRefreshCaches wipes stale home snapshots, details, JS, and Python caches");

            // 3. Multi-warehouse (多仓) child depot preservation + directory update on TV
            java.io.File msDir = tmpRoot.resolve("tv-multisource").toFile();
            msDir.mkdirs();
            ConfigLibrary lib = new ConfigLibrary(msDir);
            TvMultiSourceStore store = new TvMultiSourceStore(msDir);
            final String rootUrl = "https://duocang.example.com/root.json";
            final String c1Url = "https://duocang.example.com/child1.json";
            final String c2Url = "https://duocang.example.com/child2.json";
            final String c3Url = "https://duocang.example.com/child3.json";

            final Map<String, String> remote = new HashMap<>();
            remote.put(
                    rootUrl,
                    "{\"urls\":[{\"name\":\"一号线\",\"url\":\""
                            + c1Url
                            + "\"},{\"name\":\"二号线\",\"url\":\""
                            + c2Url
                            + "\"}]}");
            remote.put(
                    c1Url,
                    "{\"spider\":\"./c1.jar\",\"sites\":[{\"key\":\"c1_a\",\"name\":\"一仓A\",\"type\":1,\"api\":\"https://c1.example.com/api\"}]}");
            remote.put(
                    c2Url,
                    "{\"spider\":\"./c2_old.jar\",\"sites\":[{\"key\":\"c2_a\",\"name\":\"二仓旧A\",\"type\":1,\"api\":\"https://c2.example.com/api\"}]}");

            Cms.Config initialParsed =
                    Cms.parseConfigWithFetcher(remote.get(rootUrl), rootUrl, remote::get);
            TvMultiSourceStore.SubscriptionRecord rec =
                    store.registerSubscription(
                            lib, initialParsed.raw, rootUrl, "测试多仓", true, 1000L);

            // User switches from child1 to child2
            Cms.Config child2Initial =
                    Cms.parseConfigWithFetcher(remote.get(c2Url), c2Url, remote::get);
            store.switchSubscriptionDepot(lib, rec.id, rootUrl, child2Initial, 2000L);

            // Upstream adds child3 to root.json AND updates child2.json with new sites + new spider
            remote.put(
                    rootUrl,
                    "{\"urls\":[{\"name\":\"一号线\",\"url\":\""
                            + c1Url
                            + "\"},{\"name\":\"二号线\",\"url\":\""
                            + c2Url
                            + "\"},{\"name\":\"三号线新增\",\"url\":\""
                            + c3Url
                            + "\"}]}");
            remote.put(
                    c2Url,
                    "{\"spider\":\"./c2_new.jar\",\"sites\":[{\"key\":\"c2_a\",\"name\":\"二仓新A\",\"type\":1,\"api\":\"https://c2.example.com/api_v2\"},{\"key\":\"c2_b\",\"name\":\"二仓新增B\",\"type\":1,\"api\":\"https://c2.example.com/api_b\"}]}");
            remote.put(
                    c3Url,
                    "{\"sites\":[{\"key\":\"c3_a\",\"name\":\"三仓A\",\"type\":1,\"api\":\"https://c3.example.com/api\"}]}");

            boolean refreshed = store.refreshSingleSubscription(lib, rec.id, remote::get, 3000L);
            TvMultiSourceStore.EffectiveBuild eff =
                    store.buildEffectiveConfig(lib, "", (cfg, s) -> true);
            TvMultiSourceStore.SubscriptionRecord afterRec = store.readState().findById(rec.id);
            ConfigLibrary.Entry savedEntry = null;
            for (ConfigLibrary.Entry e : lib.entries()) {
                if (afterRec != null && e.id.equals(afterRec.libraryEntryId)) {
                    savedEntry = e;
                    break;
                }
            }
            Cms.Config savedSubCfg =
                    savedEntry != null ? Cms.parseConfig(lib.raw(savedEntry), rootUrl) : null;
            check(
                    refreshed
                            && eff.config.sites.size() == 2
                            && eff.config.sites.get(0).name.contains("二仓新A")
                            && eff.config.sites.get(1).name.contains("二仓新增B")
                            && eff.config.spider.endsWith("/c2_new.jar")
                            && savedSubCfg != null
                            && savedSubCfg.depots != null
                            && savedSubCfg.depots.length() == 3,
                    "TV multi-warehouse refresh preserves active child2, loads child2's updated sites/spider, and syncs new child3 depot");
        }

        // 4. MainActivity & SourceController Home reload wiring checks
        String mainSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("MainActivity.java")),
                        StandardCharsets.UTF_8);
        String scSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("SourceController.java")),
                        StandardCharsets.UTF_8);
        check(
                !mainSrc.contains("!nextSiteKey.equals(prevSelected)")
                        && mainSrc.contains("s.retainedHome = null;")
                        && scSrc.contains("purgeVolatileRefreshCaches(a)")
                        && scSrc.contains("invalidateHttpJarSelectorsForRefresh(a)")
                        && scSrc.contains("fetchFreshImport(a, url)"),
                "TV MainActivity reloads retainedHome even when selected site key is unchanged and clears back-stack stale retainedHome");
    }

    private static byte[] buildProfile7MelRpuRbsp() {
        return buildProfile7RpuRbsp(false);
    }

    private static byte[] buildProfile7FelRpuRbsp() {
        return buildProfile7RpuRbsp(true);
    }

    private static byte[] buildProfile7RpuRbsp(boolean fel) {
        SimpleBitWriter bw = new SimpleBitWriter();
        bw.writeBits(8, 25); // rpu_nal_prefix = 0x19
        bw.writeBits(6, 2); // vdr_rpu_type = 2
        bw.writeBits(11, 0); // vdr_rpu_format = 0
        bw.writeBits(4, 1); // vdr_rpu_profile = 1 (spec value for Profile 7 & Profile 8)
        bw.writeBits(4, 6); // vdr_rpu_level = 6
        bw.writeBit(true); // vdr_seq_info_present_flag = 1
        bw.writeBit(false); // chroma_resampling_explicit_filter_flag = 0
        bw.writeBits(2, 0); // coef_data_type = 0
        bw.writeUe(23); // coef_log2_denom = 23
        bw.writeBits(2, 1); // vdr_rpu_normalized_idc = 1
        bw.writeBit(false); // bl_video_full_range_flag = 0
        bw.writeUe(2); // bl_bit_depth_minus8 = 2 (10-bit)
        bw.writeUe(2); // el_bit_depth_minus8 = 2 (10-bit)
        bw.writeUe(4); // vdr_bit_depth_minus8 = 4 (12-bit)
        bw.writeBit(false); // spatial_resampling_filter_flag = 0
        bw.writeBits(3, 0); // reserved_zero_3bits = 0
        bw.writeBit(true); // el_spatial_resampling_filter_flag = 1 (Dual-Layer Profile 7 EL)
        bw.writeBit(!fel); // disable_residual_flag = 0 for FEL, 1 for MEL
        bw.writeBit(true); // vdr_dm_metadata_present_flag = 1
        bw.writeBit(false); // use_prev_vdr_rpu_flag = 0
        bw.writeUe(0); // vdr_rpu_id = 0
        bw.writeUe(0); // mapping_color_space = 0
        bw.writeUe(0); // mapping_chroma_format_idc = 0
        for (int cmp = 0; cmp < 3; cmp++) {
            bw.writeUe(0); // num_pivots_minus2 = 0 (1 piece)
            bw.writeBits(10, 0);
            bw.writeBits(10, 1023);
        }
        if (fel) {
            bw.writeBits(3, 0); // nlq_method_idc = 0
            bw.writeBits(10, 0); // nlq_pred_pivot_value[0]
            bw.writeBits(10, 1023); // nlq_pred_pivot_value[1]
        }
        bw.writeUe(0); // num_x_partitions_minus1 = 0
        bw.writeUe(0); // num_y_partitions_minus1 = 0
        for (int cmp = 0; cmp < 3; cmp++) {
            bw.writeUe(0); // mapping_idc = 0 (polynomial)
            bw.writeUe(0); // poly_order_minus1 = 0
            bw.writeBit(false); // linear_interp_flag = 0
            bw.writeSe(0L); // poly_coef_int[0] = 0
            bw.writeBitsLong(23, 0L); // poly_coef[0] = 0 (forces 0x00 0x00 RBSP escape test!)
            bw.writeSe(1L); // poly_coef_int[1] = 1
            bw.writeBitsLong(23, 0L); // poly_coef[1] = 0
        }
        if (fel) {
            for (int cmp = 0; cmp < 3; cmp++) {
                bw.writeBits(10, 16); // nlq_offset != 0 (FEL)
                bw.writeUe(1L); // vdr_in_max_int
                bw.writeBitsLong(23, 1024L); // vdr_in_max
                bw.writeUe(0L); // linear_deadzone_slope_int
                bw.writeBitsLong(23, 512L); // linear_deadzone_slope
                bw.writeUe(0L); // linear_deadzone_threshold_int
                bw.writeBitsLong(23, 256L); // linear_deadzone_threshold
            }
        }
        bw.writeUe(0); // affected_dm_metadata_id
        bw.writeUe(0); // current_dm_metadata_id
        bw.writeUe(0); // scene_refresh_flag
        for (int i = 0; i < 9; i++) bw.writeBits(16, i % 4 == 0 ? 8192 : 0);
        for (int i = 0; i < 3; i++) bw.writeBitsLong(32, 0L);
        for (int i = 0; i < 9; i++) bw.writeBits(16, i % 4 == 0 ? 4096 : 0);
        bw.writeBits(16, 0);
        bw.writeBits(16, 0);
        bw.writeBits(16, 0);
        bw.writeBitsLong(32, 0L);
        bw.writeBits(5, 1);
        bw.writeBits(2, 0);
        bw.writeBits(2, 0);
        bw.writeBits(2, 1);
        bw.writeBits(12, 50);
        bw.writeBits(12, 3079);
        bw.writeBits(10, 0);
        bw.writeUe(0); // num_ext_blocks = 0
        bw.alignToByte();

        byte[] body = bw.toByteArray();
        // Dolby Vision RPU CRC-32/MPEG-2 excludes byte 0 (rpu_nal_prefix = 0x19)
        int crc = DolbyVisionRpuConverter.computeCrc32Mpeg2(body, 1, body.length - 1);
        byte[] full = new byte[body.length + 5];
        System.arraycopy(body, 0, full, 0, body.length);
        full[body.length] = (byte) ((crc >>> 24) & 0xFF);
        full[body.length + 1] = (byte) ((crc >>> 16) & 0xFF);
        full[body.length + 2] = (byte) ((crc >>> 8) & 0xFF);
        full[body.length + 3] = (byte) (crc & 0xFF);
        full[body.length + 4] = (byte) 0x80;
        return full;
    }

    private static boolean containsAnnexBNalType(byte[] data, int targetType) {
        if (data == null) return false;
        for (int i = 0; i + 4 < data.length; i++) {
            if (data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 0 && data[i + 3] == 1) {
                int nalType = (data[i + 4] >> 1) & 0x3F;
                if (nalType == targetType) return true;
            }
        }
        return false;
    }

    private static byte[] buildDualLayerDolbyVisionBdavM2ts(byte[] elRpuAnnexB) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(makePsiBdavPacket(0x0000, 0, buildPatSection(0x0100)), 0, 192);
        out.write(makePsiBdavPacket(0x0100, 0, buildDualLayerDvPmtSection()), 0, 192);

        byte[] blAu1 =
                concat(
                        new byte[] {0, 0, 0, 1, 0x46, 0x01, (byte) 0x80},
                        buildMinimalHevcVps(),
                        buildMinimalHevcSps3840x2160(),
                        new byte[] {0, 0, 0, 1, 0x44, 0x01, (byte) 0xC1, 0x73, (byte) 0xD1, 0x24},
                        new byte[] {
                            0,
                            0,
                            0,
                            1,
                            0x26,
                            0x01,
                            (byte) 0xAF,
                            0x08,
                            0x44,
                            0x22,
                            0x11,
                            0x22,
                            0x33,
                            0x44,
                            (byte) 0x80
                        });
        byte[] elAu1 = concat(new byte[] {0, 0, 0, 1, 0x46, 0x01, (byte) 0x80}, elRpuAnnexB);

        Map<Integer, Integer> ccByPid = new HashMap<>();
        writePesPackets(out, 0x1015, 90000L, elAu1, ccByPid);
        writePesPackets(out, 0x1011, 90000L, blAu1, ccByPid);

        byte[] blAu2 =
                concat(
                        new byte[] {0, 0, 0, 1, 0x46, 0x01, (byte) 0x80},
                        new byte[] {
                            0,
                            0,
                            0,
                            1,
                            0x02,
                            0x01,
                            (byte) 0xD0,
                            0x11,
                            0x22,
                            0x33,
                            0x44,
                            0x55,
                            0x66,
                            0x77,
                            (byte) 0x80
                        });
        byte[] elAu2 = concat(new byte[] {0, 0, 0, 1, 0x46, 0x01, (byte) 0x80}, elRpuAnnexB);
        writePesPackets(out, 0x1015, 93750L, elAu2, ccByPid);
        writePesPackets(out, 0x1011, 93750L, blAu2, ccByPid);

        byte[] blAu3 =
                concat(
                        new byte[] {0, 0, 0, 1, 0x46, 0x01, (byte) 0x80},
                        new byte[] {
                            0,
                            0,
                            0,
                            1,
                            0x02,
                            0x01,
                            (byte) 0xD0,
                            0x11,
                            0x22,
                            0x33,
                            0x44,
                            0x55,
                            0x66,
                            0x77,
                            (byte) 0x80
                        },
                        new byte[] {0, 0, 0, 1, 0x46, 0x01, (byte) 0x80});
        byte[] elAu3 = concat(new byte[] {0, 0, 0, 1, 0x46, 0x01, (byte) 0x80}, elRpuAnnexB);
        writePesPackets(out, 0x1015, 97500L, elAu3, ccByPid);
        writePesPackets(out, 0x1011, 97500L, blAu3, ccByPid);
        for (int i = 0; i < 8; i++) {
            out.write(makePsiBdavPacket(0x1FFF, i & 0x0F, new byte[0]), 0, 192);
        }
        return out.toByteArray();
    }

    private static byte[] makePsiBdavPacket(int pid, int cc, byte[] sectionWithPointer) {
        byte[] payload = new byte[184];
        Arrays.fill(payload, (byte) 0xFF);
        System.arraycopy(
                sectionWithPointer, 0, payload, 0, Math.min(184, sectionWithPointer.length));
        return makeBdavPacket(pid, sectionWithPointer.length > 0, cc, payload);
    }

    /** Minimal HEVC VPS NAL (type 32) because Media3 H265Reader requires VPS + SPS + PPS! */
    private static byte[] buildMinimalHevcVps() {
        SimpleBitWriter bw = new SimpleBitWriter();
        bw.writeBits(4, 0); // vps_video_parameter_set_id = 0
        bw.writeBits(2, 3); // vps_base_layer_internal_flag=1, vps_base_layer_available_flag=1
        bw.writeBits(6, 0); // vps_max_layers_minus1 = 0
        bw.writeBits(3, 0); // vps_max_sub_layers_minus1 = 0
        bw.writeBit(true); // vps_temporal_id_nesting_flag = 1
        bw.writeBits(16, 0xFFFF); // vps_reserved_0xffff_16bits
        // profile_tier_level(1, 0) = 12 bytes
        bw.writeBits(2, 0);
        bw.writeBit(true);
        bw.writeBits(5, 2);
        bw.writeBitsLong(32, 0x20000000L);
        bw.writeBits(16, 0xB000);
        bw.writeBitsLong(32, 0L);
        bw.writeBits(8, 153);
        bw.writeBit(false); // vps_sub_layer_ordering_info_present_flag
        bw.writeUe(1);
        bw.writeUe(0);
        bw.writeUe(0);
        bw.writeBits(6, 0); // vps_max_layer_id
        bw.writeUe(0); // vps_num_layer_sets_minus1
        bw.writeBit(false); // vps_timing_info_present_flag
        bw.writeBit(false); // vps_extension_flag
        bw.writeBit(true); // rbsp_stop_one_bit
        bw.alignToByte();
        return wrapHevcNal(32, bw.toByteArray());
    }

    private static byte[] buildMinimalHevcSps3840x2160() {
        SimpleBitWriter bw = new SimpleBitWriter();
        bw.writeBits(4, 0);
        bw.writeBits(3, 0);
        bw.writeBit(true);
        bw.writeBits(2, 0);
        bw.writeBit(true);
        bw.writeBits(5, 2);
        bw.writeBitsLong(32, 0x20000000L);
        bw.writeBits(16, 0xB000);
        bw.writeBitsLong(32, 0L);
        bw.writeBits(8, 153);
        bw.writeUe(0);
        bw.writeUe(1);
        bw.writeUe(3840);
        bw.writeUe(2160);
        bw.writeBit(false);
        bw.writeUe(2);
        bw.writeUe(2);
        bw.writeUe(4);
        bw.writeBit(false);
        bw.writeUe(1);
        bw.writeUe(0);
        bw.writeUe(0);
        bw.writeUe(0);
        bw.writeUe(3);
        bw.writeUe(0);
        bw.writeUe(3);
        bw.writeUe(2);
        bw.writeUe(2);
        bw.writeBit(false);
        bw.writeBit(false);
        bw.writeBit(true);
        bw.writeBit(false);
        bw.writeUe(0);
        bw.writeBit(false);
        bw.writeBit(true);
        bw.writeBit(true);
        bw.writeBit(false);
        bw.writeBit(false);
        bw.writeBit(true);
        bw.alignToByte();
        return wrapHevcNal(33, bw.toByteArray());
    }

    private static byte[] wrapHevcNal(int nalType, byte[] rbsp) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(rbsp.length + 12);
        out.write(0x00);
        out.write(0x00);
        out.write(0x00);
        out.write(0x01);
        out.write((nalType << 1) & 0x7E);
        out.write(0x01);
        int zeroRun = 0;
        for (int i = 0; i < rbsp.length; i++) {
            int b = rbsp[i] & 0xFF;
            if (zeroRun >= 2 && b <= 0x03) {
                out.write(0x03);
                zeroRun = 0;
            }
            out.write(b);
            zeroRun = (b == 0) ? (zeroRun + 1) : 0;
        }
        return out.toByteArray();
    }

    private static byte[] buildPatSection(int pmtPid) {
        ByteArrayOutputStream sec = new ByteArrayOutputStream();
        sec.write(0x00);
        sec.write(0x00);
        int sectionLen = 13;
        sec.write(0xB0 | ((sectionLen >> 8) & 0x0F));
        sec.write(sectionLen & 0xFF);
        sec.write(0x00);
        sec.write(0x01);
        sec.write(0xC1);
        sec.write(0x00);
        sec.write(0x00);
        sec.write(0x00);
        sec.write(0x01);
        sec.write(0xE0 | ((pmtPid >> 8) & 0x1F));
        sec.write(pmtPid & 0xFF);
        byte[] pre = sec.toByteArray();
        int crc = DolbyVisionRpuConverter.computeCrc32Mpeg2(pre, 1, pre.length - 1);
        sec.write((crc >>> 24) & 0xFF);
        sec.write((crc >>> 16) & 0xFF);
        sec.write((crc >>> 8) & 0xFF);
        sec.write(crc & 0xFF);
        return sec.toByteArray();
    }

    private static byte[] buildDualLayerDvPmtSection() {
        byte[] progDesc = new byte[] {0x05, 0x04, 'H', 'D', 'M', 'V'};
        byte[] elDesc = new byte[] {0x05, 0x04, 'D', 'O', 'V', 'I'};
        int sectionLen = 9 + progDesc.length + 5 + (5 + elDesc.length) + 4;
        ByteArrayOutputStream sec = new ByteArrayOutputStream();
        sec.write(0x00);
        sec.write(0x02);
        sec.write(0xB0 | ((sectionLen >> 8) & 0x0F));
        sec.write(sectionLen & 0xFF);
        sec.write(0x00);
        sec.write(0x01);
        sec.write(0xC1);
        sec.write(0x00);
        sec.write(0x00);
        sec.write(0xE0 | ((0x1011 >> 8) & 0x1F));
        sec.write(0x1011 & 0xFF);
        sec.write(0xF0);
        sec.write(progDesc.length);
        sec.write(progDesc, 0, progDesc.length);
        sec.write(0x24);
        sec.write(0xE0 | ((0x1011 >> 8) & 0x1F));
        sec.write(0x1011 & 0xFF);
        sec.write(0xF0);
        sec.write(0x00);
        sec.write(0x24);
        sec.write(0xE0 | ((0x1015 >> 8) & 0x1F));
        sec.write(0x1015 & 0xFF);
        sec.write(0xF0);
        sec.write(elDesc.length);
        sec.write(elDesc, 0, elDesc.length);
        byte[] pre = sec.toByteArray();
        int crc = DolbyVisionRpuConverter.computeCrc32Mpeg2(pre, 1, pre.length - 1);
        sec.write((crc >>> 24) & 0xFF);
        sec.write((crc >>> 16) & 0xFF);
        sec.write((crc >>> 8) & 0xFF);
        sec.write(crc & 0xFF);
        return sec.toByteArray();
    }

    private static void writePesPackets(
            ByteArrayOutputStream out,
            int pid,
            long pts90k,
            byte[] payload,
            Map<Integer, Integer> ccByPid) {
        byte[] pesHeader = new byte[14];
        pesHeader[2] = 0x01;
        pesHeader[3] = (byte) 0xE0;
        pesHeader[6] = (byte) 0x80;
        pesHeader[7] = (byte) 0x80;
        pesHeader[8] = 0x05;
        pesHeader[9] = (byte) (0x21 | (((pts90k >>> 30) & 0x07) << 1));
        pesHeader[10] = (byte) ((pts90k >>> 22) & 0xFF);
        pesHeader[11] = (byte) (0x01 | (((pts90k >>> 15) & 0x7F) << 1));
        pesHeader[12] = (byte) ((pts90k >>> 7) & 0xFF);
        pesHeader[13] = (byte) (0x01 | ((pts90k & 0x7F) << 1));

        byte[] pes = concat(pesHeader, payload);
        int offset = 0;
        Integer cur = ccByPid.get(pid);
        int cc = cur == null ? 0 : cur;
        while (offset < pes.length) {
            int chunk = Math.min(184, pes.length - offset);
            byte[] slice = new byte[chunk];
            System.arraycopy(pes, offset, slice, 0, chunk);
            out.write(makeBdavPacket(pid, offset == 0, cc, slice), 0, 192);
            offset += chunk;
            cc = (cc + 1) & 0x0F;
        }
        ccByPid.put(pid, cc);
    }

    private static byte[] makeBdavPacket(int pid, boolean pusi, int cc, byte[] payload) {
        byte[] pkt = new byte[192];
        pkt[4] = 0x47;
        pkt[5] = (byte) ((pusi ? 0x40 : 0x00) | ((pid >> 8) & 0x1F));
        pkt[6] = (byte) (pid & 0xFF);
        if (payload.length == 184) {
            pkt[7] = (byte) (0x10 | (cc & 0x0F));
            System.arraycopy(payload, 0, pkt, 8, 184);
        } else {
            int stuffTotal = 184 - payload.length;
            pkt[7] = (byte) (0x30 | (cc & 0x0F));
            pkt[8] = (byte) (stuffTotal - 1);
            if (stuffTotal >= 2) {
                pkt[9] = 0x00;
                for (int i = 10; i < 8 + stuffTotal; i++) pkt[i] = (byte) 0xFF;
            }
            System.arraycopy(payload, 0, pkt, 8 + stuffTotal, payload.length);
        }
        return pkt;
    }

    private static byte[] concat(byte[]... arrays) {
        int len = 0;
        for (byte[] a : arrays) len += a.length;
        byte[] res = new byte[len];
        int pos = 0;
        for (byte[] a : arrays) {
            System.arraycopy(a, 0, res, pos, a.length);
            pos += a.length;
        }
        return res;
    }

    private static final class SimpleBitReader {
        private final byte[] data;
        private int bitPos;

        SimpleBitReader(byte[] data, int byteOffset) {
            this.data = data;
            this.bitPos = byteOffset * 8;
        }

        int readBits(int n) {
            int v = 0;
            for (int i = 0; i < n; i++) {
                int b = (data[bitPos >>> 3] >>> (7 - (bitPos & 7))) & 1;
                v = (v << 1) | b;
                bitPos++;
            }
            return v;
        }

        long readUe() {
            int zeros = 0;
            while (readBits(1) == 0) zeros++;
            if (zeros == 0) return 0L;
            long suffix = 0;
            for (int i = 0; i < zeros; i++) suffix = (suffix << 1) | readBits(1);
            return ((1L << zeros) - 1L) + suffix;
        }
    }

    private static final class SimpleBitWriter {
        private byte[] buf = new byte[128];
        private int bitPos;

        private void ensure(int extra) {
            int need = (bitPos + extra + 7) >>> 3;
            if (need > buf.length) buf = Arrays.copyOf(buf, Math.max(need, buf.length * 2));
        }

        void writeBit(boolean b) {
            ensure(1);
            if (b) buf[bitPos >>> 3] |= (byte) (1 << (7 - (bitPos & 7)));
            bitPos++;
        }

        void writeBits(int n, int value) {
            ensure(n);
            for (int i = n - 1; i >= 0; i--) {
                if (((value >>> i) & 1) != 0) {
                    buf[bitPos >>> 3] |= (byte) (1 << (7 - (bitPos & 7)));
                }
                bitPos++;
            }
        }

        void writeBitsLong(int n, long value) {
            ensure(n);
            for (int i = n - 1; i >= 0; i--) {
                if (((value >>> i) & 1L) != 0L) {
                    buf[bitPos >>> 3] |= (byte) (1 << (7 - (bitPos & 7)));
                }
                bitPos++;
            }
        }

        void writeUe(long val) {
            long code = val + 1L;
            int bits = 63 - Long.numberOfLeadingZeros(code);
            for (int i = 0; i < bits; i++) writeBit(false);
            writeBit(true);
            if (bits > 0) writeBitsLong(bits, code - (1L << bits));
        }

        void writeSe(long val) {
            long codeNum = val <= 0L ? (-2L * val) : (2L * val - 1L);
            writeUe(codeNum);
        }

        void alignToByte() {
            int rem = bitPos & 7;
            if (rem != 0) {
                ensure(8 - rem);
                bitPos += (8 - rem);
            }
        }

        byte[] toByteArray() {
            return Arrays.copyOf(buf, (bitPos + 7) >>> 3);
        }
    }

    private static final class CapturingExtractorOutput implements ExtractorOutput {
        final Map<Integer, CapturingTrack> tracks = new HashMap<>();

        @Override
        public TrackOutput track(int id, int type) {
            CapturingTrack t = tracks.get(id);
            if (t == null) {
                t = new CapturingTrack();
                tracks.put(id, t);
            }
            return t;
        }

        @Override
        public void endTracks() {}

        @Override
        public void seekMap(SeekMap seekMap) {}
    }

    private static final class CapturingTrack implements TrackOutput {
        Format format;
        final ByteArrayOutputStream pending = new ByteArrayOutputStream();
        final List<byte[]> samples = new ArrayList<>();

        @Override
        public void format(Format format) {
            this.format = format;
        }

        @Override
        public int sampleData(
                androidx.media3.common.DataReader input,
                int length,
                boolean allowEndOfInput,
                int sampleDataPart)
                throws java.io.IOException {
            byte[] buf = new byte[length];
            int n = input.read(buf, 0, length);
            if (n < 0) return androidx.media3.common.C.RESULT_END_OF_INPUT;
            pending.write(buf, 0, n);
            return n;
        }

        @Override
        public void sampleData(ParsableByteArray data, int length, int sampleDataPart) {
            byte[] buf = new byte[length];
            data.readBytes(buf, 0, length);
            pending.write(buf, 0, length);
        }

        @Override
        public void sampleMetadata(
                long timeUs, int flags, int size, int offset, CryptoData cryptoData) {
            byte[] all = pending.toByteArray();
            pending.reset();
            if (all.length >= size) {
                byte[] sample = new byte[size];
                System.arraycopy(all, 0, sample, 0, size);
                samples.add(sample);
                if (all.length > size) {
                    pending.write(all, size, all.length - size);
                }
            }
        }
    }
}
