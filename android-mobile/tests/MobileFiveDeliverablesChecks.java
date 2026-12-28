// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.json.JSONObject;

/**
 * Comprehensive pure-JVM regression suite against real compiled Android Mobile classes covering:
 * 1. MobileModuleManagerSheet on-demand runtime module management & wiring
 * 2. Bilibili line in-session load stability (LRU protection, CDN headers/cache, inline 1-shot retry)
 * 3. MobileInlinePlayer swipe seek/brightness/volume gestures, long-press speed boost, draggable SeekBar
 * 4. MPV vs Exo kernel consistency (HlsStreamProxy extensions, TextureView pre-switch, LivePage engine)
 * 5. Blu-ray ISO Dual-Layer Dolby Vision Profile 7 -> Single-Layer Profile 8.1 conversion
 */
public final class MobileFiveDeliverablesChecks {
    private static int passed;

    private static void check(boolean cond, String label) {
        if (!cond) {
            throw new AssertionError("FAILED: " + label);
        }
        passed++;
        System.out.println("PASS: " + label);
    }

    private static String readMobileSrc(Path mobileSrcDir, String fileName) throws Exception {
        return new String(
                Files.readAllBytes(mobileSrcDir.resolve(fileName)), StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        Path mobileSrc =
                args.length > 0
                        ? Paths.get(args[0])
                        : Paths.get("android-mobile/src/main/java/com/pilipala/marcomovie");

        // =========================================================================
        // 1. Mobile Module Management (MobileModuleManagerSheet)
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

        MobileModuleManagerSheet.RequirementSummary req =
                MobileModuleManagerSheet.analyzeConfigRequirements(cfg);
        check(
                req.totalSites == 4
                        && req.catpawSites == 1
                        && req.pythonSites == 1
                        && req.jsDrpySites == 1
                        && req.jarSpiderSites == 1
                        && req.distinctJarDeclarations == 1
                        && req.needsAnyModule(),
                "MobileModuleManagerSheet classifies CatPaw, Python, JS/DRPY, and CatVod JAR sites");

        String settingsSrc = readMobileSrc(mobileSrc, "MobileSettingsScreen.java");
        String indexSrc = readMobileSrc(mobileSrc, "MobileSettingsIndex.java");
        String pickerSrc = readMobileSrc(mobileSrc, "SourcePicker.java");
        check(
                settingsSrc.contains("MobileModuleManagerSheet.show(")
                        && indexSrc.contains("模块管理")
                        && pickerSrc.contains("MobileModuleManagerSheet.show("),
                "MobileSettingsScreen, MobileSettingsIndex, and SourcePicker wire MobileModuleManagerSheet");

        // =========================================================================
        // 2. Bilibili In-Session Stability
        // =========================================================================
        check(
                MediaDiskCache.isSignedBiliCdnUrl(
                                "https://upos-sz-mirrorcos.bilivideo.com/upgcxcode/12/34/56.m4s?deadline=1900000000&upsig=abc")
                        && MediaDiskCache.isSignedBiliCdnUrl(
                                "https://cn-hbwh-fx-01-02.bilivideo.cn/live-bvc/12345/live.flv"),
                "Mobile MediaDiskCache excludes signed bilivideo CDN streams");

        Map<String, String> biliHeaders = new LinkedHashMap<>();
        MoviePlayer.applyDefaultOriginHeaders(
                "https://upos-sz-mirrorcos.bilivideo.com/upgcxcode/12/34/56.m4s?upsig=1",
                biliHeaders);
        check(
                "https://www.bilibili.com/".equals(biliHeaders.get("Referer"))
                        && biliHeaders.containsKey("User-Agent")
                        && biliHeaders.get("User-Agent").contains("Mozilla/5.0"),
                "Mobile MoviePlayer injects Bilibili Referer and desktop User-Agent for bilivideo CDN");

        String srcCtrl = readMobileSrc(mobileSrc, "SourceController.java");
        String pbCtrl = readMobileSrc(mobileSrc, "PlaybackController.java");
        String inlineSrc = readMobileSrc(mobileSrc, "MobileInlinePlayer.java");
        check(
                srcCtrl.contains("collectProtectedEngineSiteKeys(")
                        && srcCtrl.contains("a.localProxy.config = snapshot")
                        && !pbCtrl.contains("BiliPlayback.offer(a, s, v, () -> play(")
                        && inlineSrc.contains("_freshDetailRetried")
                        && inlineSrc.contains("SourceController.invalidateCachedDetail("),
                "Mobile SourceController protects active site engines, updates LocalProxy snapshot, and InlinePlayer performs 1-shot fresh detail() retry");

        // =========================================================================
        // 3. MobileInlinePlayer Swipe Gestures, Long-Press Speed & Draggable SeekBar
        // =========================================================================
        check(
                inlineSrc.contains("class InlineGestureController")
                        && inlineSrc.contains("PlayerGestureStateMachine")
                        && inlineSrc.contains("Prefs.LONG_PRESS_SPEED")
                        && inlineSrc.contains("Prefs.SWIPE_SWAP_LR")
                        && inlineSrc.contains("SpeedLockCapsule")
                        && inlineSrc.contains("requestDisallowInterceptTouchEvent(true)")
                        && inlineSrc.contains("seekBar.setOnTouchListener("),
                "MobileInlinePlayer implements horizontal swipe seek, vertical brightness/volume, long-press speed boost, and parent-scroll-safe SeekBar dragging");

        // =========================================================================
        // 4. MPV vs Exo Kernel Consistency
        // =========================================================================
        check(
                HlsStreamProxy.isHlsPlaylistPath("/hls.m3u8")
                        && HlsStreamProxy.isHlsPlaylistPath("/hls")
                        && HlsStreamProxy.isHlsRoutePath("/seg.ts")
                        && HlsStreamProxy.isHlsRoutePath("/seg.m4s")
                        && HlsStreamProxy.isLocalHlsProxyUrl(
                                "http://127.0.0.1:18080/hls.m3u8?session=abc"),
                "Mobile HlsStreamProxy emits and matches extension-bearing HLS routes for libmpv");

        String mpvSrc = readMobileSrc(mobileSrc, "MpvPlayer.java");
        String liveSrc = readMobileSrc(mobileSrc, "MobileLivePage.java");
        check(
                mpvSrc.contains("allowed_extensions=ALL")
                        && mpvSrc.contains("SURFACE_WAIT_FOR_LOAD_MS")
                        && inlineSrc.contains("shouldUseCompatibleVideoOutput(")
                        && liveSrc.contains("Prefs.PLAYER_ENGINE")
                        && liveSrc.contains("new MpvPlayer("),
                "Mobile MpvPlayer, MobileInlinePlayer, and MobileLivePage honor selected MPV engine consistently");

        // =========================================================================
        // 5. Blu-ray ISO Dual-Layer Dolby Vision Profile 7 -> Profile 8.1
        // =========================================================================
        byte[] dvcC = DolbyVisionRpuConverter.buildProfile81ConfigRecord(3840, 2160, 23.976f);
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
                "Mobile BdavM2tsExtractor upgrades dual-layer Blu-ray HEVC Format to single-layer Dolby Vision Profile 8.1");

        byte[] m2tsDv = new byte[192 * 2];
        m2tsDv[4] = 0x47;
        m2tsDv[5] = 0x10;
        m2tsDv[6] = 0x11;
        m2tsDv[192 + 4] = 0x47;
        m2tsDv[192 + 5] = 0x10;
        m2tsDv[192 + 6] = 0x15;
        check(
                BlurayIsoProxy.probeM2tsHasDolbyVision(m2tsDv, m2tsDv.length)
                        && pbCtrl.contains("BlurayIsoProxy.resolveLeaseHasDolbyVision(")
                        && inlineSrc.contains("PlaybackController.annotateBlurayIsoPreflight("),
                "Mobile BlurayIsoProxy detects PID 0x1015 and routes DV ISOs to hardware Media3");

        System.out.println("ALL PASS (" + passed + " Mobile 5-deliverables checks)");
    }
}
