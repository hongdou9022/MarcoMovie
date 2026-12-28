// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/**
 * Comprehensive pure-JVM regression suite against real compiled Android TV classes covering:
 * 1. TvModuleManagerDialog on-demand runtime module analysis & wiring
 * 2. Bilibili line in-session load stability (ExternalParserResolver, LRU guard, CDN headers/cache)
 * 3. MPV vs Exo kernel consistency (HlsStreamProxy extensions, allowed_extensions=ALL, HUD labels)
 * 4. Blu-ray ISO Dual-Layer Dolby Vision Profile 7 -> Single-Layer Profile 8.1 conversion
 * 5. TV MPV MKV audio-only black screen & remote control freeze fix
 * 6. TV Update popup 2-button single-row simplification & D-pad focus anti-clipping
 */
public final class TvSevenDeliverablesChecks {
    private static int passed;

    private static void check(boolean cond, String label) {
        if (!cond) {
            throw new AssertionError("FAILED: " + label);
        }
        passed++;
        System.out.println("PASS: " + label);
    }

    private static String readTvSrc(Path root, String fileName) throws Exception {
        return new String(
                Files.readAllBytes(
                        root.resolve(
                                "android-tv/src/main/java/com/pilipala/marcomovie/" + fileName)),
                StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        Path root = args.length > 0 ? Paths.get(args[0]) : Paths.get(".");

        // =========================================================================
        // 1. Module Management (TvModuleManagerDialog)
        // =========================================================================
        Cms.Config cfg = new Cms.Config();
        Cms.Site catSite = new Cms.Site();
        catSite.key = "cat_bili";
        catSite.api = "catpaw://bili";
        cfg.sites.add(catSite);

        Cms.Site pySite = new Cms.Site();
        pySite.key = "py_bili";
        pySite.api = "https://example.invalid/py_bili.py";
        pySite.type = 3;
        cfg.sites.add(pySite);

        Cms.Site jsSite = new Cms.Site();
        jsSite.key = "drpy_bili";
        jsSite.api = "csp_DRPY";
        jsSite.ext = "https://example.invalid/bili.js";
        jsSite.type = 3;
        cfg.sites.add(jsSite);

        Cms.Site jarSite = new Cms.Site();
        jarSite.key = "csp_bili";
        jarSite.api = "csp_Bili";
        jarSite.jar =
                "https://example.invalid/custom_spider.jar;md5;0123456789abcdef0123456789abcdef";
        jarSite.type = 3;
        cfg.sites.add(jarSite);

        TvModuleManagerDialog.RequirementSummary req =
                TvModuleManagerDialog.analyzeConfigRequirements(cfg);
        check(
                req.totalSites == 4
                        && req.catpawSites == 1
                        && req.pythonSites == 1
                        && req.jsDrpySites == 1
                        && req.jarSpiderSites == 1
                        && req.distinctJarDeclarations == 1
                        && req.needsAnyModule()
                        && req.describeShort().contains("猫源 1 站")
                        && req.describeShort().contains("Python 1 站")
                        && req.describeShort().contains("JS/DRPY 1 站")
                        && req.describeShort().contains("JAR 1 站"),
                "TvModuleManagerDialog classifies CatPaw, Python, JS/DRPY, and CatVod JAR sites");
        check(
                "0 B".equals(TvModuleManagerDialog.formatBytes(0))
                        && "1.5 KB".equals(TvModuleManagerDialog.formatBytes(1536))
                        && "2.0 MB".equals(TvModuleManagerDialog.formatBytes(2L * 1024L * 1024L)),
                "TvModuleManagerDialog formats module disk usage cleanly");
        String tvSettingsSrc = readTvSrc(root, "SettingsScreen.java");
        String tvPickerSrc = readTvSrc(root, "SourcePicker.java");
        String tvModSrc = readTvSrc(root, "TvModuleManagerDialog.java");
        check(
                tvSettingsSrc.contains("TvModuleManagerDialog.show(")
                        && tvPickerSrc.contains("TvModuleManagerDialog.show(")
                        && tvModSrc.contains("card.setClipChildren(false)")
                        && tvModSrc.contains("actionsRow.setClipChildren(false)"),
                "TV SettingsScreen & SourcePicker wire TvModuleManagerDialog with unclipped D-pad focus rows");

        // =========================================================================
        // 2. Bilibili In-Session Stability & Flag-Aware External Parser
        // =========================================================================
        String rawCfgJson =
                "{\"flags\":[\"bilibili\",\"qq\"],\"parses\":["
                        + "{\"name\":\"通用解析\",\"type\":1,\"url\":\"https://jx.example.invalid/common?url=\"},"
                        + "{\"name\":\"B站专线\",\"type\":1,\"url\":\"https://jx.example.invalid/bili?url=\",\"ext\":{\"flag\":[\"bilibili\",\"哔哩\"]}}"
                        + "],\"sites\":[{\"key\":\"bili\",\"name\":\"B站\",\"type\":1,\"api\":\"https://api.example.invalid/vod\"}]}";
        Cms.Config parsedCfg = Cms.parseConfig(rawCfgJson, "https://cfg.example.invalid/tv.json");
        check(
                parsedCfg.flags.contains("bilibili")
                        && parsedCfg.parses.size() == 2
                        && parsedCfg.parses.get(1).flags.contains("bilibili"),
                "Cms.parseConfig preserves top-level flags and parses[].ext.flag for TVBox subscriptions");

        List<Cms.Parse> ordered =
                ExternalParserResolver.orderParsersForFlag(
                        parsedCfg.parses, "哔哩哔哩", "", Collections.<String, String>emptyMap(), "B站");
        check(
                ordered.size() == 2
                        && "https://jx.example.invalid/bili?url=".equals(ordered.get(0).url),
                "ExternalParserResolver prioritizes bilibili/哔哩 flag-matched parser ahead of generic parsers");

        check(
                MediaDiskCache.isSignedBiliCdnUrl(
                                "https://upos-sz-mirrorcos.bilivideo.com/upgcxcode/12/34/56.m4s?deadline=1900000000&upsig=abc")
                        && MediaDiskCache.isSignedBiliCdnUrl(
                                "https://cn-hbwh-fx-01-02.bilivideo.cn/live-bvc/12345/live.flv"),
                "MediaDiskCache excludes signed bilivideo CDN streams from range cache");

        Map<String, String> biliHeaders = new LinkedHashMap<>();
        MoviePlayer.applyDefaultOriginHeaders(
                "https://upos-sz-mirrorcos.bilivideo.com/upgcxcode/12/34/56.m4s?upsig=1",
                biliHeaders);
        check(
                "https://www.bilibili.com/".equals(biliHeaders.get("Referer"))
                        && biliHeaders.containsKey("User-Agent")
                        && biliHeaders.get("User-Agent").contains("Mozilla/5.0"),
                "MoviePlayer injects Bilibili Referer and desktop User-Agent for bilivideo CDN");

        check(
                PlaybackController.requiresMedia3ForMpvIncompatibleDash(
                                "http://127.0.0.1:9978/proxy?do=bili&aid=1",
                                new JSONObject().put("mimeType", "application/dash+xml"))
                        && !PlaybackController.requiresMedia3ForMpvIncompatibleDash(
                                "https://cdn.example.invalid/movie.mkv", new JSONObject()),
                "PlaybackController routes loopback script-proxy DASH MPD streams to Media3");

        // =========================================================================
        // 3. MPV vs Exo Kernel Consistency (HlsStreamProxy extensions & MPV flags)
        // =========================================================================
        check(
                HlsStreamProxy.isHlsPlaylistPath("/hls.m3u8")
                        && HlsStreamProxy.isHlsPlaylistPath("/hls")
                        && HlsStreamProxy.isHlsRoutePath("/seg.ts")
                        && HlsStreamProxy.isHlsSegmentPath("/seg.m4s")
                        && "/seg.m4s"
                                .equals(
                                        HlsStreamProxy.segmentRouteForUrl(
                                                "https://cdn.example.invalid/chunk.m4s?token=1",
                                                false)),
                "HlsStreamProxy recognizes extension-bearing /hls.m3u8 and /seg.<ext> routes");

        JSONObject transientMedia =
                new JSONObject()
                        .put("_mpvFallback", true)
                        .put("_systemFallback", true)
                        .put("_mpvIncompatibleDash", true)
                        .put("mimeType", "video/mp4");
        PlaybackController.clearTransientFallbackFlags(transientMedia);
        check(
                !transientMedia.optBoolean("_mpvFallback")
                        && !transientMedia.optBoolean("_systemFallback")
                        && !transientMedia.optBoolean("_mpvIncompatibleDash")
                        && "video/mp4".equals(transientMedia.optString("mimeType")),
                "PlaybackController.clearTransientFallbackFlags resets sticky fallback flags on reload");

        // =========================================================================
        // 4. Blu-ray ISO Dual-Layer Dolby Vision Profile 7 -> Profile 8.1
        // =========================================================================
        byte[] dvcC = DolbyVisionRpuConverter.buildProfile81ConfigRecord(3840, 2160, 23.976f);
        check(
                dvcC.length == 24
                        && (dvcC[0] & 0xFF) == 1
                        && (dvcC[1] & 0xFF) == 0
                        && ((dvcC[2] >>> 1) & 0x7F) == 8
                        && (((dvcC[2] & 0x01) << 5) | ((dvcC[3] >>> 3) & 0x1F)) == 6
                        && ((dvcC[3] >>> 2) & 0x01) == 1
                        && ((dvcC[3] >>> 1) & 0x01) == 0
                        && (dvcC[3] & 0x01) == 1
                        && ((dvcC[4] >>> 4) & 0x0F) == 1
                        && "dvhe.08.06"
                                .equals(
                                        DolbyVisionRpuConverter.buildProfile81CodecString(
                                                3840, 2160, 23.976f)),
                "DolbyVisionRpuConverter builds valid 24-byte Profile 8.1 dvcC record and dvhe.08.06 codec string");

        Format hdr10Base =
                new Format.Builder()
                        .setSampleMimeType(MimeTypes.VIDEO_H265)
                        .setWidth(3840)
                        .setHeight(2160)
                        .setFrameRate(23.976f)
                        .setInitializationData(Collections.singletonList(new byte[] {1, 2, 3, 4}))
                        .setColorInfo(
                                new ColorInfo.Builder()
                                        .setColorSpace(6)
                                        .setColorTransfer(6)
                                        .build())
                        .build();
        Format upgradedDv = BdavM2tsExtractor.upgradeFormatToDolbyVisionProfile81(hdr10Base);
        check(
                MimeTypes.VIDEO_DOLBY_VISION.equals(upgradedDv.sampleMimeType)
                        && "dvhe.08.06".equals(upgradedDv.codecs)
                        && upgradedDv.initializationData.size() == 2
                        && Arrays.equals(dvcC, upgradedDv.initializationData.get(1)),
                "BdavM2tsExtractor upgrades dual-layer Blu-ray HEVC Format to single-layer Dolby Vision Profile 8.1");

        // Build synthetic 192-byte BDAV M2TS packet carrying PID 0x1015
        byte[] m2tsDv = new byte[192 * 2];
        m2tsDv[4] = 0x47;
        m2tsDv[5] = 0x10;
        m2tsDv[6] = 0x11;
        m2tsDv[192 + 4] = 0x47;
        m2tsDv[192 + 5] = 0x10;
        m2tsDv[192 + 6] = 0x15;
        byte[] m2tsHdr10Only = new byte[192 * 2];
        m2tsHdr10Only[4] = 0x47;
        m2tsHdr10Only[5] = 0x10;
        m2tsHdr10Only[6] = 0x11;
        m2tsHdr10Only[192 + 4] = 0x47;
        m2tsHdr10Only[192 + 5] = 0x11;
        m2tsHdr10Only[192 + 6] = 0x00;
        check(
                BlurayIsoProxy.probeM2tsHasDolbyVision(m2tsDv, m2tsDv.length)
                        && !BlurayIsoProxy.probeM2tsHasDolbyVision(
                                m2tsHdr10Only, m2tsHdr10Only.length),
                "BlurayIsoProxy.probeM2tsHasDolbyVision detects UHD BD Dolby Vision PID 0x1015");

        // Splice converted UNSPEC62 RPU before trailing EOS NAL (type 36)
        byte[] blSliceAndEos =
                new byte[] {
                    0,
                    0,
                    0,
                    1,
                    0x26,
                    0x01,
                    (byte) 0xAA,
                    (byte) 0xBB, // IDR_W_RADL (NAL 19)
                    0,
                    0,
                    0,
                    1,
                    0x48,
                    0x01 // EOS_NUT (NAL 36 = 0x24 << 1 = 0x48)
                };
        byte[] fakeRpu = new byte[] {0, 0, 0, 1, 0x7C, 0x01, 0x19, 0x08};
        byte[] spliced =
                DolbyVisionRpuConverter.spliceRpuIntoBaseLayerAnnexB(
                        blSliceAndEos, blSliceAndEos.length, fakeRpu);
        check(
                spliced.length == blSliceAndEos.length + fakeRpu.length
                        && (spliced[8 + 4] & 0xFF) == 0x7C
                        && (spliced[spliced.length - 2] & 0xFF) == 0x48,
                "DolbyVisionRpuConverter splices UNSPEC62 RPU after VCL slice and before EOS_NUT");

        // =========================================================================
        // 5. TV MPV MKV Audio-Only Black Screen & Remote Control Freeze Fix
        // =========================================================================
        check(
                MpvPlayer.isMkvTargetHint(
                                "https://cdn.example.invalid/Movie.2026.2160p.mkv", "", "")
                        && MpvPlayer.isMkvTargetHint(
                                "http://127.0.0.1:9978/proxy?file=test%2Emkv&token=1", "", "")
                        && MpvPlayer.isMkvTargetHint(
                                "http://127.0.0.1:9978/proxy?id=99",
                                "4K Remux video/x-matroska",
                                "")
                        && MpvPlayer.isMkvTargetHint("", "", "matroska,webm")
                        && !MpvPlayer.isMkvTargetHint(
                                "https://cdn.example.invalid/index.m3u8", "1080P", "hls"),
                "MpvPlayer.isMkvTargetHint detects direct, URL-encoded, MIME, and demuxer Matroska streams");

        check(
                "mediacodec-copy"
                                .equals(
                                        MpvPlayer.resolveTvMkvSafeHwdec(
                                                "mediacodec,mediacodec-copy",
                                                "https://cdn.example.invalid/film.mkv",
                                                "",
                                                false))
                        && "mediacodec,mediacodec-copy"
                                .equals(
                                        MpvPlayer.resolveTvMkvSafeHwdec(
                                                "mediacodec,mediacodec-copy",
                                                "https://cdn.example.invalid/film.mp4",
                                                "",
                                                false))
                        && "mediacodec,mediacodec-copy"
                                .equals(
                                        MpvPlayer.resolveTvMkvSafeHwdec(
                                                "mediacodec,mediacodec-copy",
                                                "https://cdn.example.invalid/dv5.mkv",
                                                "",
                                                true))
                        && "no"
                                .equals(
                                        MpvPlayer.resolveTvMkvSafeHwdec(
                                                "no",
                                                "https://cdn.example.invalid/film.mkv",
                                                "",
                                                false)),
                "MpvPlayer.resolveTvMkvSafeHwdec routes MKV away from zero-copy AImageReader onto mediacodec-copy");

        // Verify lock-free NativeLifecycleCoordinator wedge detection
        Object fakeNativeLock = new Object();
        MpvPlayer.NativeLifecycleCoordinator coord =
                new MpvPlayer.NativeLifecycleCoordinator(fakeNativeLock);
        long lease = coord.tryAcquireCreateLeaseImmediate();
        ExecutorService singleWorker = Executors.newSingleThreadExecutor();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch unblock = new CountDownLatch(1);
        try {
            check(!coord.isCommandWedged(120L), "Fresh coordinator is not wedged");
            coord.enqueueCommand(
                    lease,
                    singleWorker,
                    () -> {
                        entered.countDown();
                        try {
                            unblock.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException ignored) {
                        }
                    });
            check(entered.await(2, TimeUnit.SECONDS), "Worker entered native command");
            Thread.sleep(160L);
            check(
                    coord.isCommandWedged(120L),
                    "NativeLifecycleCoordinator detects wedged native command lock-free");
        } finally {
            unblock.countDown();
            coord.abortCreateLease(lease);
            singleWorker.shutdownNow();
        }

        String mpvSrc = readTvSrc(root, "MpvPlayer.java");
        String pbNorm = readTvSrc(root, "PlaybackController.java").replaceAll("\\s+", " ");
        check(
                mpvSrc.contains("MPVLib.observeProperty(\"estimated-vf-fps\"")
                        && mpvSrc.contains("MPVLib.observeProperty(\"file-format\"")
                        && mpvSrc.contains("videoFramesConfirmed")
                        && mpvSrc.contains("LIFECYCLE.isCommandWedged(")
                        && mpvSrc.contains(
                                "pendingPause != null || requestedSeekSerial != issuedSeekSerial")
                        && pbNorm.contains("!(mp instanceof MpvPlayer)) {"),
                "TV MpvPlayer & PlaybackController prevent MKV zero-frame false confirmation, worker starvation, and mid-stream HDMI mode resets");

        // =========================================================================
        // 6. TV Update Dialog Button Cleanup & Focus Anti-Clipping
        // =========================================================================
        String updateSrc = readTvSrc(root, "UpdateScreen.java");
        String dialogSrc = readTvSrc(root, "AppDialog.java");
        check(
                !updateSrc.contains("setNeutralButton")
                        && !updateSrc.contains("\"保存到本机下载\"")
                        && !updateSrc.contains("\"保存到下载\"")
                        && updateSrc.contains("exportVerifiedApkToDownloads()"),
                "TV UpdateScreen removes '保存到本机下载' button and all 3-button neutral slots so dialogs stay 2-button single-row");

        check(
                dialogSrc.contains("panel.setClipChildren(false);")
                        && dialogSrc.contains("panel.setClipToPadding(false);")
                        && dialogSrc.contains("fRow.setPadding(0, a.dp(6), 0, a.dp(6));")
                        && dialogSrc.contains("((ViewGroup) contentRoot).setClipChildren(false);")
                        && TvLiveGuideLayout.actionColumns(400, 156, 12, 2) == 2,
                "TV AppDialog unclips panel/window root, adds 6dp vertical focus clearance on fRow, and fits 2 install buttons on one horizontal row");

        System.out.println("ALL PASS (" + passed + " TV 7-deliverables checks)");
    }
}
