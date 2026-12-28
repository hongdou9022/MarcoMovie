// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Pure-JVM verification suite for the 4 merged Android TV improvements from branched session
 * 634b675b:
 *
 * <ol>
 *   <li>Android 6 (API 23) low-version WebView crash protection ({@link TvWebViewCompat},
 *       {@link WebViewJsEngine}, {@link WebResolver}, {@code webview-drpy-host.js})
 *   <li>High-bitrate netdisk seek / rewind / resume jump-back fixes ({@link MoviePlayer},
 *       {@link MediaDiskCache}, {@link PlaybackControls}, {@link MpvPlayer})
 *   <li>TV Module Management Center upgrade with China mirrors, verified SHA-256, Zip-Slip guard,
 *       and hardware capability badges ({@link TvModuleCatalog}, {@link TvModuleManagerDialog},
 *       {@code android_runner.py}, {@link MpvPlayer})
 *   <li>Home Library category click -> inline filters, tvOS translucent liquid glass focus (no
 *       opaque white flash), and top-level category row inside {@link InlineFilters}
 * </ol>
 */
public final class TvMergedBranchFourItemsChecks {
    private static int passed = 0;
    private static int failed = 0;

    private static void check(boolean cond, String label) {
        if (cond) {
            passed++;
            System.out.println("PASS: " + label);
        } else {
            failed++;
            System.out.println("FAIL: " + label);
        }
    }

    private static String readText(Path path) throws IOException {
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static String sha256Hex(byte[] data) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) sb.append(String.format(Locale.US, "%02x", b & 0xff));
        return sb.toString();
    }

    private static byte[] buildZipBytes(String[][] entries) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            for (String[] pair : entries) {
                zos.putNextEntry(new ZipEntry(pair[0]));
                zos.write(pair[1].getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        return baos.toByteArray();
    }

    private static TvHardwareCapability.Report makeHwReport(
            int sdkInt, long ramMb, int glMajor, boolean lowRam) {
        TvHardwareCapability.Snapshot snap =
                new TvHardwareCapability.Snapshot(
                        sdkInt,
                        ramMb * 1024L * 1024L,
                        ramMb >= 2048 ? 256 : 128,
                        ramMb * 1024L * 1024L / 4L,
                        lowRam,
                        4,
                        glMajor,
                        0,
                        ramMb >= 2048,
                        ramMb >= 2048 ? 2 : 1,
                        ramMb >= 2048,
                        false,
                        "",
                        false,
                        false);
        return TvHardwareCapability.evaluate(snap);
    }

    public static void main(String[] args) throws Exception {
        Path repoRoot = new File(".").getCanonicalFile().toPath();
        Path tvJava = repoRoot.resolve("android-tv/src/main/java/com/pilipala/marcomovie");
        Path tvAssets = repoRoot.resolve("android-tv/src/main/assets");

        // ------------------------------------------------------------------
        // Global Prefs.KEYS invariant
        // ------------------------------------------------------------------
        check(Prefs.KEYS.length == 46, "Prefs.KEYS stays strictly at 46 keys");

        // ------------------------------------------------------------------
        // Item 1: Android 6 (API 23) WebView crash protection
        // ------------------------------------------------------------------
        check(
                TvWebViewCompat.parseChromiumMajorVersion("44.0.2403.119") == 44
                        && TvWebViewCompat.parseChromiumMajorVersion("124.0.6367.82") == 124
                        && TvWebViewCompat.parseChromiumMajorVersion("83.0.4103.106-arm") == 83
                        && TvWebViewCompat.parseChromiumMajorVersion("") == -1
                        && TvWebViewCompat.parseChromiumMajorVersion(null) == -1
                        && TvWebViewCompat.parseChromiumMajorVersion("unknown") == -1,
                "TvWebViewCompat.parseChromiumMajorVersion handles real & malformed version strings");

        TvWebViewCompat.ProbeResult api23Old =
                TvWebViewCompat.evaluateProbe(
                        23, "com.android.webview", "44.0.2403.119", false, "");
        check(
                !api23Old.safeForJsFallback
                        && api23Old.isLegacyLowChromium()
                        && api23Old.safeForSniff
                        && api23Old.chromiumMajor == 44,
                "API 23 Chromium 44 blocks WebView JS fallback automatically while preserving sniff");

        TvWebViewCompat.ProbeResult api23Unknown =
                TvWebViewCompat.evaluateProbe(23, "com.android.webview", "", false, "");
        check(
                !api23Unknown.safeForJsFallback && api23Unknown.isLegacyLowChromium(),
                "API 23 unknown WebView version blocks WebView JS fallback safely");

        TvWebViewCompat.ProbeResult api23Upgraded =
                TvWebViewCompat.evaluateProbe(
                        23, "com.google.android.webview", "83.0.4103.106", false, "");
        check(
                api23Upgraded.safeForJsFallback && !api23Upgraded.isLegacyLowChromium(),
                "API 23 upgraded Chromium 83 (>= 70) permits WebView JS fallback");

        TvWebViewCompat.ProbeResult api28Modern =
                TvWebViewCompat.evaluateProbe(
                        28, "com.google.android.webview", "68.0.3440.91", false, "");
        check(
                api28Modern.safeForJsFallback && !api28Modern.isLegacyLowChromium(),
                "API 28+ (isolated WebView renderer) remains eligible for JS fallback");

        TvWebViewCompat.ProbeResult tripped =
                TvWebViewCompat.evaluateProbe(
                        30, "com.google.android.webview", "120.0.6099.43", true, "SIGSEGV");
        check(
                !tripped.safeForJsFallback && !tripped.safeForSniff && tripped.crashGuardTripped,
                "Tripped WebView crash guard blocks both JS fallback and page sniffing");

        check(
                TvWebViewCompat.shouldUseSoftwareLayer(23)
                        && TvWebViewCompat.shouldUseSoftwareLayer(25)
                        && !TvWebViewCompat.shouldUseSoftwareLayer(26),
                "TvWebViewCompat enforces LAYER_TYPE_SOFTWARE on API < 26 only");

        check(
                TvWebViewCompat.isFatalWebViewThrowable(
                                new UnsatisfiedLinkError("libwebviewchromium.so"))
                        && TvWebViewCompat.isFatalWebViewThrowable(
                                new RuntimeException("Failed to load WebView provider"))
                        && !TvWebViewCompat.isFatalWebViewThrowable(
                                new IOException("read timed out")),
                "TvWebViewCompat distinguishes fatal WebView linkage errors from transient IO errors");

        // Refcounted GuardToken safety (overlapping acquires + idempotent close)
        TvWebViewCompat.GuardToken g1 = new TvWebViewCompat.GuardToken(null);
        TvWebViewCompat.GuardToken g2 = new TvWebViewCompat.GuardToken(null);
        g1.close();
        g1.close();
        g2.close();
        check(
                TvWebViewCompat.currentInflightGuardDepthForTests() == 0,
                "TvWebViewCompat.GuardToken close is idempotent and never underflows refcount");

        String wvCompatSrc = readText(tvJava.resolve("TvWebViewCompat.java"));
        String catPawSettingsSrc = readText(tvJava.resolve("CatPawSettings.java"));
        String fnosDialogSrc = readText(tvJava.resolve("TvFnosConnectDialog.java"));
        check(
                wvCompatSrc.contains("private static final class Api26WebViewHelper")
                        && wvCompatSrc.contains(
                                "if (ctx != null) {\n            cachedProbe = res;")
                        && catPawSettingsSrc.contains("TvWebViewCompat.acquireNativeGuard(")
                        && fnosDialogSrc.contains("TvWebViewCompat.acquireNativeGuard("),
                "TvWebViewCompat isolates API 26 lookup, avoids null-ctx cache poison, and guards CatPawSettings/TvFnosConnectDialog");

        String hostJs = readText(tvAssets.resolve("js-host/webview-drpy-host.js"));
        check(
                !hostJs.contains("async function")
                        && !hostJs.contains("await import(")
                        && hostJs.contains("function dynamicImportModule(")
                        && hostJs.contains("new Function('u', 'return import(u);')"),
                "webview-drpy-host.js is ES5-safe with guarded dynamic import()");

        String webResolverSrc = readText(tvJava.resolve("WebResolver.java"));
        check(
                !webResolverSrc.contains("querySelectorAll('video,audio,source').forEach")
                        && webResolverSrc.contains("TvWebViewCompat.isDisabledByCrashGuard")
                        && webResolverSrc.contains("TvWebViewCompat.applyLegacySafety"),
                "WebResolver uses ES5 NodeList iteration and TvWebViewCompat crash/layer guards");

        String webViewJsSrc = readText(tvJava.resolve("WebViewJsEngine.java"));
        String sourceCtrlSrc = readText(tvJava.resolve("SourceController.java"));
        String gatewaySrc = readText(tvJava.resolve("SpiderGatewayServer.java"));
        check(
                webViewJsSrc.contains("TvWebViewCompat.probe(app)")
                        && webViewJsSrc.contains("TvWebViewCompat.resolveSafeWebViewContext(app)")
                        && webViewJsSrc.contains("TvWebViewCompat.acquireNativeGuard(")
                        && webViewJsSrc.contains("if (closed) {")
                        && webViewJsSrc.contains("readySlot.completeExceptionally(")
                        && sourceCtrlSrc.contains("TvWebViewCompat.probe(ctx)")
                        && gatewaySrc.contains("SourceController.shouldTryWebViewFallback("),
                "WebViewJsEngine, SourceController, and SpiderGatewayServer all enforce refcounted TvWebViewCompat");

        // ------------------------------------------------------------------
        // Item 2: High-bitrate netdisk seek / rewind / resume jump-back fixes
        // ------------------------------------------------------------------
        check(
                MoviePlayer.resolveTsTimestampSearchBytes(true, false) == 3600 * 188
                        && MoviePlayer.resolveTsTimestampSearchBytes(false, true) == 24000 * 188
                        && MoviePlayer.resolveTsTimestampSearchBytes(false, false) == 32000 * 188,
                "MoviePlayer expands TS timestamp search window for VOD/Blu-ray while keeping Live light");

        check(
                MoviePlayer.shouldRecoverUnexpectedZeroSnapback(
                                120_000, 0L, 3_600_000L, true, false)
                        && MoviePlayer.shouldRecoverUnexpectedZeroSnapback(
                                120_000, 1_800L, 3_600_000L, true, false)
                        && !MoviePlayer.shouldRecoverUnexpectedZeroSnapback(
                                120_000, 0L, 3_600_000L, true, true)
                        && !MoviePlayer.shouldRecoverUnexpectedZeroSnapback(
                                0, 0L, 3_600_000L, true, false)
                        && !MoviePlayer.shouldRecoverUnexpectedZeroSnapback(
                                10_000, 0L, 3_600_000L, true, false)
                        && !MoviePlayer.shouldRecoverUnexpectedZeroSnapback(
                                120_000, 0L, 3_600_000L, false, false)
                        && !MoviePlayer.shouldRecoverUnexpectedZeroSnapback(
                                120_000, 119_000L, 3_600_000L, true, false)
                        && !MoviePlayer.shouldRecoverUnexpectedZeroSnapback(
                                3_599_000, 0L, 3_600_000L, true, false),
                "MoviePlayer 1-shot zero snapback detector triggers safely without looping or blocking 00:00 seeks");

        check(
                PlaybackControls.shouldApplyPendingResume(12_000, 600_000, 3_600_000)
                        && PlaybackControls.shouldApplyPendingResume(25_000, 600_000, 3_600_000)
                        && !PlaybackControls.shouldApplyPendingResume(35_000, 600_000, 3_600_000)
                        && !PlaybackControls.shouldApplyPendingResume(9_000, 10_000, 3_600_000)
                        && !PlaybackControls.shouldApplyPendingResume(0, 3_599_500, 3_600_000)
                        && !PlaybackControls.shouldApplyPendingResume(0, 0, 3_600_000),
                "PlaybackControls.shouldApplyPendingResume survives >5s 4K duration probe delays");

        check(
                MediaDiskCache.parseRequestedRangeStart("bytes=0-524287") == 0L
                        && MediaDiskCache.parseRequestedRangeStart("bytes=1200000000-")
                                == 1200000000L
                        && MediaDiskCache.shouldDowngrade416ToFullStream("bytes=0-524287")
                        && !MediaDiskCache.shouldDowngrade416ToFullStream("bytes=1200000000-")
                        && !MediaDiskCache.shouldDowngrade416ToFullStream("bytes=-50000")
                        && MediaDiskCache.shouldRejectIgnoredNonZeroRange200(
                                200, "bytes=5000000-5262143")
                        && !MediaDiskCache.shouldRejectIgnoredNonZeroRange200(200, "bytes=0-524287")
                        && !MediaDiskCache.shouldRejectIgnoredNonZeroRange200(
                                206, "bytes=5000000-5262143")
                        && !MediaDiskCache.resolveCold200RangeSupported("none", 500_000_000L)
                        && MediaDiskCache.resolveCold200RangeSupported("bytes", 500_000_000L)
                        && !MediaDiskCache.resolveCold200RangeSupported(null, 500_000_000L)
                        && MediaDiskCache.resolveCold200RangeSupported(null, 65_536L),
                "MediaDiskCache Range-416, ignored-Range-200, and cold-200 policies never snap non-zero seeks to byte 0");

        // Live HttpServer verification for MediaDiskCache passthroughStream 416 handling
        Path cacheTmp = Files.createTempDirectory("tv-cache-416-test-");
        AtomicInteger fullByteZeroReqs = new AtomicInteger(0);
        AtomicInteger rangeSeekReqs = new AtomicInteger(0);
        HttpServer mediaServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mediaServer.createContext(
                "/video.mkv",
                ex -> {
                    String range = ex.getRequestHeaders().getFirst("Range");
                    if (range == null || range.isEmpty()) {
                        fullByteZeroReqs.incrementAndGet();
                        byte[] payload =
                                "BYTE_ZERO_BAD_FALLBACK".getBytes(StandardCharsets.US_ASCII);
                        ex.sendResponseHeaders(200, payload.length);
                        try (OutputStream os = ex.getResponseBody()) {
                            os.write(payload);
                        }
                    } else if (range.startsWith("bytes=0-")) {
                        // Simulate cold probe returning 200 without Accept-Ranges (large VOD size)
                        ex.getResponseHeaders().set("Content-Type", "video/x-matroska");
                        ex.sendResponseHeaders(200, 100_000_000L);
                        try (OutputStream os = ex.getResponseBody()) {
                            os.write(new byte[1024]);
                        } catch (IOException ignored) {
                        }
                    } else {
                        rangeSeekReqs.incrementAndGet();
                        ex.sendResponseHeaders(416, -1);
                        ex.close();
                    }
                });
        mediaServer.start();
        try {
            int port = mediaServer.getAddress().getPort();
            String url = "http://127.0.0.1:" + port + "/video.mkv";
            MediaDiskCache cache = new MediaDiskCache(cacheTmp.toFile(), 16L * 1024L * 1024L);
            String registeredUrl = cache.register(url, Collections.<String, String>emptyMap());
            String routePath = java.net.URI.create(registeredUrl).getPath();
            ByteArrayOutputStream respOut = new ByteArrayOutputStream();
            cache.handle(
                    routePath,
                    "GET",
                    Collections.singletonMap("range", "bytes=2000000-2065535"),
                    respOut);
            String rawHttp = new String(respOut.toByteArray(), StandardCharsets.ISO_8859_1);
            check(
                    rawHttp.startsWith("HTTP/1.1 416 ")
                            && rangeSeekReqs.get() >= 1
                            && fullByteZeroReqs.get() == 0,
                    "Live HttpServer: MediaDiskCache returns HTTP 416 on non-zero Range seek instead of downgrading to byte-0 200 OK");
        } finally {
            mediaServer.stop(0);
            deleteRecursive(cacheTmp.toFile());
        }

        String[] shortFwd = MpvPlayer.buildMpvSeekCommand(25_000, 10_000, false);
        String[] longJump = MpvPlayer.buildMpvSeekCommand(600_000, 10_000, false);
        String[] shortBack = MpvPlayer.buildMpvSeekCommand(5_000, 20_000, false);
        check(
                "absolute+keyframes".equals(MpvPlayer.resolveMpvSeekMode(false))
                        && "123.456".equals(MpvPlayer.formatMpvStartOption(123_456))
                        && "0.000".equals(MpvPlayer.formatMpvStartOption(-500))
                        && "relative+keyframes".equals(shortFwd[2])
                        && "15.000".equals(shortFwd[1])
                        && "absolute+keyframes".equals(longJump[2])
                        && "absolute+keyframes".equals(shortBack[2]),
                "MpvPlayer uses forward relative+keyframes for <=30s steps and absolute+keyframes for long jumps/rewinds");

        String moviePlayerSrc = readText(tvJava.resolve("MoviePlayer.java"));
        String mpvPlayerSrc = readText(tvJava.resolve("MpvPlayer.java"));
        String controlsSrc = readText(tvJava.resolve("PlaybackControls.java"));
        int loadfileIdx =
                mpvPlayerSrc.indexOf("new String[] {\"loadfile\", targetPath, \"replace\"}");
        int afterLoadfileEnd = Math.min(mpvPlayerSrc.length(), loadfileIdx + 220);
        String afterLoadfile =
                loadfileIdx >= 0 ? mpvPlayerSrc.substring(loadfileIdx, afterLoadfileEnd) : "";
        check(
                moviePlayerSrc.contains(
                                "resolveTsTimestampSearchBytes(liveStream, mountedBlurayStream)")
                        && moviePlayerSrc.contains("exoPendingSeekGen != recoveryGen")
                        && moviePlayerSrc.contains("lastRequestedSeekTargetMs = -1;")
                        && moviePlayerSrc.contains(
                                "resumePos > 0L\n                                                                    ? resumePos\n                                                                    : C.TIME_UNSET")
                        && mpvPlayerSrc.contains("initialStartPosMs")
                        && !afterLoadfile.contains("setPropertyString(\"start\", \"none\")")
                        && mpvPlayerSrc.contains("MPVLib.setPropertyString(\"start\", \"none\")")
                        && mpvPlayerSrc.contains("if (pendingStartMs >= 0)")
                        && mpvPlayerSrc.contains("MPVLib.setOptionString(\"config\", \"yes\")")
                        && mpvPlayerSrc.contains("MPVLib.setOptionString(\"config-dir\",")
                        && controlsSrc.contains(
                                "if (seekFramePreview != null || seekPreviewAnchor != null)")
                        && controlsSrc.contains(
                                "void recordUserSeek(int targetMs) {\n        pendingResumeMs = 0;"),
                "MoviePlayer, MpvPlayer, and PlaybackControls fix start-race, snapback gen-guard, subfont config-dir, and user-seek resume clearing");

        // ------------------------------------------------------------------
        // Item 3: TV Module Manager Upgrade + China Mirrors + SHA-256 + Zip-Slip
        // ------------------------------------------------------------------
        List<TvModuleCatalog.ModuleSpec> presets = TvModuleCatalog.presetModules();
        check(
                presets.size() == 5,
                "TvModuleCatalog exposes 5 verified preset downloadable modules");
        boolean allHashesValid = true;
        boolean allHttps = true;
        boolean chinaMirrorsFirst = true;
        for (TvModuleCatalog.ModuleSpec spec : presets) {
            for (TvModuleCatalog.ArtifactSpec art : spec.artifacts) {
                if (!art.sha256.matches("[0-9a-f]{64}")) allHashesValid = false;
                if (art.mirrorUrls.isEmpty()) allHttps = false;
                for (String u : art.mirrorUrls) {
                    if (!TvModuleCatalog.isAllowedDownloadUrl(u, false)) allHttps = false;
                }
                String first = art.mirrorUrls.get(0);
                if (spec.category == TvModuleCatalog.Category.PYTHON_EXT) {
                    if (!first.startsWith("https://pypi.tuna.tsinghua.edu.cn/")) {
                        chinaMirrorsFirst = false;
                    }
                } else {
                    if (!first.startsWith("https://fastly.jsdelivr.net/gh/")) {
                        chinaMirrorsFirst = false;
                    }
                }
            }
        }
        check(allHashesValid, "Every preset module artifact pins a valid 64-hex SHA-256 digest");
        check(allHttps, "Every production preset module mirror URL enforces HTTPS");
        check(
                chinaMirrorsFirst,
                "Every preset module prioritizes China-accessible mirrors (TUNA PyPI / fastly jsDelivr) first");
        check(
                !TvModuleCatalog.isAllowedDownloadUrl("http://example.com/a.whl", false)
                        && !TvModuleCatalog.isAllowedDownloadUrl(
                                "http://127.0.0.1:8080/a.whl", false)
                        && !TvModuleCatalog.isAllowedDownloadUrl("https://127.0.0.1/a.whl", false)
                        && !TvModuleCatalog.isAllowedDownloadUrl("https://localhost/a.whl", false)
                        && TvModuleCatalog.isPrivateOrLoopbackHost("127.0.0.1")
                        && TvModuleCatalog.isPrivateOrLoopbackHost("10.0.0.1")
                        && TvModuleCatalog.isPrivateOrLoopbackHost("172.16.0.5")
                        && !TvModuleCatalog.isPrivateOrLoopbackHost("172.32.0.5")
                        && TvModuleCatalog.isAllowedDownloadUrl(
                                "http://127.0.0.1:8080/a.whl", true),
                "TvModuleCatalog rejects non-HTTPS and private/loopback SSRF URLs in production");

        TvHardwareCapability.Report hiHw = makeHwReport(30, 4096, 3, false);
        TvHardwareCapability.Report loHw = makeHwReport(23, 1024, 2, true);
        TvModuleCatalog.ModuleSpec animePack =
                TvModuleCatalog.findPreset(TvModuleCatalog.ID_MPV_ANIME4K_PACK);
        TvModuleCatalog.ModuleSpec fontPack =
                TvModuleCatalog.findPreset(TvModuleCatalog.ID_MPV_CJK_FONT);
        check(
                TvModuleCatalog.evaluatePresetSuitability(animePack, hiHw, false).tier
                                == TvModuleCatalog.SuitabilityTier.RECOMMENDED
                        && TvModuleCatalog.evaluatePresetSuitability(animePack, loHw, false).tier
                                == TvModuleCatalog.SuitabilityTier.UNSUPPORTED
                        && TvModuleCatalog.evaluatePresetSuitability(fontPack, loHw, false).tier
                                == TvModuleCatalog.SuitabilityTier.RECOMMENDED
                        && TvModuleCatalog.evaluateCoreSuitability("webview", loHw, api23Old, false)
                                        .tier
                                == TvModuleCatalog.SuitabilityTier.UNSUPPORTED,
                "TvModuleCatalog hardware suitability classifies Anime4K, CJK font, and legacy WebView accurately");

        // Live HttpServer tests: mirror fallback + SHA-256 pass/fail + Zip-Slip rejection
        Path modTmp = Files.createTempDirectory("tv-mod-catalog-test-");
        byte[] goodWhl =
                buildZipBytes(
                        new String[][] {
                            {"demo_pkg/__init__.py", "VALUE = 42\n"},
                            {"demo_pkg-1.0.dist-info/METADATA", "Name: demo_pkg\n"}
                        });
        String goodWhlSha = sha256Hex(goodWhl);
        byte[] badBytes = "CORRUPTED_MIRROR_PAYLOAD".getBytes(StandardCharsets.UTF_8);
        byte[] slipWhl = buildZipBytes(new String[][] {{"../../escape.txt", "pwned"}});
        AtomicInteger mirror1Hits = new AtomicInteger(0);
        AtomicInteger mirror2Hits = new AtomicInteger(0);
        HttpServer modServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        modServer.createContext(
                "/mirror1/demo.whl",
                ex -> {
                    mirror1Hits.incrementAndGet();
                    ex.sendResponseHeaders(503, -1);
                    ex.close();
                });
        modServer.createContext(
                "/mirror2/demo.whl",
                ex -> {
                    mirror2Hits.incrementAndGet();
                    ex.sendResponseHeaders(200, goodWhl.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(goodWhl);
                    }
                });
        modServer.createContext(
                "/corrupt/demo.whl",
                ex -> {
                    ex.sendResponseHeaders(200, badBytes.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(badBytes);
                    }
                });
        modServer.createContext(
                "/downgrade-redirect/demo.whl",
                ex -> {
                    ex.getResponseHeaders().set("Location", "http://example.com/cleartext.whl");
                    ex.sendResponseHeaders(302, -1);
                    ex.close();
                });
        modServer.start();
        try {
            int port = modServer.getAddress().getPort();
            String m1 = "http://127.0.0.1:" + port + "/mirror1/demo.whl";
            String m2 = "http://127.0.0.1:" + port + "/mirror2/demo.whl";
            String bad = "http://127.0.0.1:" + port + "/corrupt/demo.whl";
            String downgrade = "http://127.0.0.1:" + port + "/downgrade-redirect/demo.whl";

            TvModuleCatalog.ModuleSpec testSpec =
                    new TvModuleCatalog.ModuleSpec(
                            "py_demo_test",
                            "Demo Wheel",
                            TvModuleCatalog.Category.PYTHON_EXT,
                            TvModuleCatalog.InstallKind.PYTHON_WHEEL,
                            "MIT",
                            "1 KB",
                            "test",
                            Collections.singletonList(
                                    new TvModuleCatalog.ArtifactSpec(
                                            "demo-1.0-py3-none-any.whl",
                                            goodWhlSha,
                                            1024 * 1024,
                                            Arrays.asList(m1, m2))),
                            Collections.singletonList("demo_pkg/__init__.py"));

            TvModuleCatalog.downloadAndInstall(modTmp.toFile(), testSpec, null, true, null);
            File unpackedPkg =
                    new File(
                            modTmp.toFile(),
                            "modules_v1/py-ext-packages/py_demo_test/demo_pkg/__init__.py");
            File skippedDistInfo =
                    new File(
                            modTmp.toFile(),
                            "modules_v1/py-ext-packages/py_demo_test/demo_pkg-1.0.dist-info");
            check(
                    "modules_v1/py-ext-packages".equals(TvModuleCatalog.PY_EXT_PACKAGES_REL)
                            && mirror1Hits.get() == 1
                            && mirror2Hits.get() == 1
                            && TvModuleCatalog.isInstalled(modTmp.toFile(), testSpec)
                            && unpackedPkg.isFile()
                            && !skippedDistInfo.exists()
                            && TvModuleCatalog.installedBytes(modTmp.toFile(), testSpec) > 0L,
                    "Live HttpServer: TvModuleCatalog unpacks wheel outside python311/, falls back across mirrors, verifies SHA-256 & skips .dist-info");

            TvModuleCatalog.ModuleSpec downgradeSpec =
                    new TvModuleCatalog.ModuleSpec(
                            "py_downgrade_test",
                            "Downgrade Test",
                            TvModuleCatalog.Category.PYTHON_EXT,
                            TvModuleCatalog.InstallKind.PYTHON_WHEEL,
                            "MIT",
                            "1 KB",
                            "test",
                            Collections.singletonList(
                                    new TvModuleCatalog.ArtifactSpec(
                                            "demo-1.0-py3-none-any.whl",
                                            goodWhlSha,
                                            1024 * 1024,
                                            Collections.singletonList(downgrade))),
                            Collections.singletonList("demo_pkg/__init__.py"));
            boolean rejectedDowngrade = false;
            try {
                TvModuleCatalog.downloadAndInstall(
                        modTmp.toFile(), downgradeSpec, null, true, null);
            } catch (IOException expected) {
                rejectedDowngrade =
                        expected.getMessage() != null && expected.getMessage().contains("重定向");
            }
            check(
                    rejectedDowngrade,
                    "Live HttpServer: TvModuleCatalog blocks unsafe HTTP redirect downgrade hops");

            long freed = TvModuleCatalog.uninstallModule(modTmp.toFile(), testSpec);
            check(
                    freed > 0L && !TvModuleCatalog.isInstalled(modTmp.toFile(), testSpec),
                    "TvModuleCatalog.uninstallModule cleans extracted wheel directory cleanly");

            TvModuleCatalog.ModuleSpec corruptSpec =
                    new TvModuleCatalog.ModuleSpec(
                            "py_corrupt_test",
                            "Corrupt Wheel",
                            TvModuleCatalog.Category.PYTHON_EXT,
                            TvModuleCatalog.InstallKind.PYTHON_WHEEL,
                            "MIT",
                            "1 KB",
                            "test",
                            Collections.singletonList(
                                    new TvModuleCatalog.ArtifactSpec(
                                            "demo-1.0-py3-none-any.whl",
                                            goodWhlSha,
                                            1024 * 1024,
                                            Collections.singletonList(bad))),
                            Collections.singletonList("demo_pkg/__init__.py"));
            boolean rejectedSha = false;
            try {
                TvModuleCatalog.downloadAndInstall(modTmp.toFile(), corruptSpec, null, true, null);
            } catch (IOException expected) {
                rejectedSha =
                        expected.getMessage() != null && expected.getMessage().contains("SHA-256");
            }
            check(
                    rejectedSha && !TvModuleCatalog.isInstalled(modTmp.toFile(), corruptSpec),
                    "Live HttpServer: TvModuleCatalog rejects SHA-256 mismatch and leaves zero residue");

            File slipFile = new File(modTmp.toFile(), "slip.whl");
            try (FileOutputStream fos = new FileOutputStream(slipFile)) {
                fos.write(slipWhl);
            }
            File extractDir = new File(modTmp.toFile(), "safe_root/sub");
            extractDir.mkdirs();
            boolean rejectedSlip = false;
            try {
                TvModuleCatalog.extractWheelSafely(slipFile, extractDir);
            } catch (IOException expected) {
                rejectedSlip =
                        expected.getMessage() != null && expected.getMessage().contains("Zip-Slip");
            }
            check(
                    rejectedSlip && !new File(modTmp.toFile(), "escape.txt").exists(),
                    "TvModuleCatalog.extractWheelSafely blocks Zip-Slip path traversal");
        } finally {
            modServer.stop(0);
            deleteRecursive(modTmp.toFile());
        }

        String runnerPy = readText(tvAssets.resolve("python-native/android_runner.py"));
        String modDialogSrc = readText(tvJava.resolve("TvModuleManagerDialog.java"));
        String nativePySrc = readText(tvJava.resolve("NativePythonEngine.java"));
        check(
                runnerPy.contains("def _refresh_ext_packages():")
                        && runnerPy.contains("\"py-ext-packages\"")
                        && runnerPy.contains("sys.modules.pop(mod_name, None)")
                        && nativePySrc.contains("private static File appFilesDir(")
                        && mpvPlayerSrc.contains("TvModuleCatalog.installedAnime4kShaders(context)")
                        && mpvPlayerSrc.contains(
                                "TvModuleCatalog.installedSubtitleFontsDir(context)")
                        && mpvPlayerSrc.contains("\"sub-fonts-dir\"")
                        && modDialogSrc.contains("TvModuleCatalog.presetModules()")
                        && modDialogSrc.contains("TvModuleCatalog.evaluateCoreSuitability(")
                        && modDialogSrc.contains("isActivityAlive(a)")
                        && modDialogSrc.contains("TvWebViewCompat.resetCrashGuard(a)"),
                "android_runner.py, NativePythonEngine, MpvPlayer, and TvModuleManagerDialog integrate TvModuleCatalog with Privacy Space & lifecycle safety");

        // ------------------------------------------------------------------
        // Item 4: Home category click -> inline filters + tvOS glass + category row
        // ------------------------------------------------------------------
        check(
                HomeScreen.shouldToggleFiltersOnCategoryClick(true, false, "1")
                        && !HomeScreen.shouldToggleFiltersOnCategoryClick(true, false, "")
                        && !HomeScreen.shouldToggleFiltersOnCategoryClick(true, true, "1")
                        && !HomeScreen.shouldToggleFiltersOnCategoryClick(false, false, "1"),
                "HomeScreen.shouldToggleFiltersOnCategoryClick activates only for TV filterable non-empty categories");

        check(
                ((GlassSelection.TV_CATEGORY_FOCUS_FILL >>> 24) & 0xff) < 0xc0
                        && ((HomeScreen.TV_FILTER_TOGGLE_FOCUS_FILL >>> 24) & 0xff) < 0xc0
                        && ((InlineFilters.TV_CHIP_FOCUS_FILL >>> 24) & 0xff) < 0xc0
                        && ((InlineFilters.TV_ACTION_FOCUS_FILL >>> 24) & 0xff) < 0xc0,
                "TV category & filter focus fills use translucent tvOS liquid glass (no opaque white block)");

        String glassSelSrc = readText(tvJava.resolve("GlassSelection.java"));
        String inlineFiltersSrc = readText(tvJava.resolve("InlineFilters.java"));
        String homeSrc = readText(tvJava.resolve("HomeScreen.java"));
        check(
                !glassSelSrc.contains("0xf6ffffff")
                        && !homeSrc.contains("0xfcffffff")
                        && glassSelSrc.contains("if (reducedTransparency)")
                        && homeSrc.contains("boolean collapseExpandedFiltersOnBack()")
                        && homeSrc.contains(
                                "void chooseFromInlineFilterCategory(String categoryId)")
                        && homeSrc.contains(
                                "void choose(String category, boolean user, boolean keepFiltersExpanded)")
                        && homeSrc.contains(
                                "panSearchWorkbench.findViewWithTag(\"pan-search-primary\")")
                        && inlineFiltersSrc.contains(
                                "void addCategoryRow(List<Cms.Category> categories)")
                        && inlineFiltersSrc.contains(
                                "CATEGORY_CHIP_TAG_PREFIX = \"home-filter:cat-tab:\"")
                        && inlineFiltersSrc.contains("centerChipInViewport(")
                        && inlineFiltersSrc.contains("signature.append(\"C|\")"),
                "HomeScreen, InlineFilters, and GlassSelection wire Back-to-collapse, non-colliding cat-tab tags, layout-safe centering, pan-search focus, and reduced-transparency glass");

        System.out.println("SUMMARY: passed=" + passed + " failed=" + failed);
        if (failed > 0) System.exit(1);
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursive(c);
            }
        }
        f.delete();
    }
}
