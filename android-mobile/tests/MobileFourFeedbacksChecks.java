package com.pilipala.marcomovie;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.File;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * End-to-end verification suite for the 4 post-test Android Mobile bugfixes:
 * <ol>
 *   <li>Netdisk download HTTP 206 initial &amp; multi-chunk Range continuation, HTTP 412 Range
 *       fallback, episode-hint container extension retention ({@code .mkv}), strict non-zero
 *       unsolicited 206 rejection, and multi-lease {@link CloudMediaProxy} retention in {@link
 *       CspEngine}.
 *   <li>Fullscreen HUD center play/pause &amp; seek cluster non-clipping press/bounce geometry in
 *       {@link PlayerChrome}.
 *   <li>Home immersive Hero full-height stage (no 78% horizontal cutoff seam), Daylight Alabaster
 *       high-key atmospheric wash (no muddy brown block), and monochrome-white ClearLogo inversion.
 *   <li>MPV gray P-frame &amp; UI-thread freeze elimination (strict full-range DV5 vs limited-range
 *       4K Wide-Gamut SDR {@code 臻彩 4KSDR} HW decode preservation, {@code hr-seek=no} + {@code
 *       +genpts+discardcorrupt}, zero {@code MPVLib.getProperty*} inside {@code
 *       evaluateDolbyVisionDecodePipeline}, {@code unsafeCsv} enforcement when {@code knownCodec}
 *       is empty, and non-blocking opaque {@code mediacodec} freeze escape).
 * </ol>
 */
public final class MobileFourFeedbacksChecks {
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

        verifyBug1Netdisk206AndChunkedDownloads(srcDir);
        verifyBug2FullscreenHudCenterNoClip(srcDir);
        verifyBug3HomeHeroSeamlessAtmosphere(srcDir);
        verifyBug4MpvGrayFrameAndFreezeElimination(srcDir);
        verifyBug5WebViewIsolatedExitReportFiltering(srcDir);
        verifyBug6QuarkHttp500AndBaiduEmptyUrlFixes(srcDir);

        System.out.println("MobileFourFeedbacksChecks: ALL " + passed + " CHECKS PASSED");
    }

    private static void verifyBug1Netdisk206AndChunkedDownloads(Path srcDir) throws Exception {
        // 1. Container extension fallback preserves .mkv / .ts from episode title when proxy URL is
        // /cloud/<leaseId> with application/octet-stream
        check(
                ".mkv"
                        .equals(
                                DownloadManager.extensionWithFallbackHint(
                                        "/cloud/9f8e7d6c5b4a",
                                        "application/octet-stream",
                                        null,
                                        "[1.88GB] 4KSDR（全） 01.mkv")),
                "CloudMediaProxy /cloud/<leaseId> preserves .mkv extension from episode title");
        check(
                ".mkv"
                        .equals(
                                DownloadManager.extensionWithFallbackHint(
                                        "/proxy",
                                        "application/octet-stream",
                                        "attachment; filename=\"EP01.mkv\"",
                                        "第01集")),
                "CatVod /proxy preserves .mkv extension from Content-Disposition");

        // 2. Real HTTP server simulating CloudMediaProxy 206, CatVod chunked 206, strict 412 CDN,
        // and malicious unsolicited non-zero 206
        Path tempRoot = Files.createTempDirectory("mm-dl-4bugs-");
        byte[] payload = new byte[144 * 1024];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) ((i * 37 + 13) & 0xFF);
        }

        AtomicInteger chunkedHits = new AtomicInteger();
        AtomicInteger strict412Hits = new AtomicInteger();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

        // Case A: CloudMediaProxy /cloud/<id> returning 206 Partial Content bytes 0-(N-1)/N even
        // when client sends no Range header
        server.createContext(
                "/cloud/lease_quark_1",
                (HttpExchange ex) -> {
                    ex.getResponseHeaders().set("Content-Type", "application/octet-stream");
                    ex.getResponseHeaders().set("Accept-Ranges", "bytes");
                    ex.getResponseHeaders()
                            .set(
                                    "Content-Range",
                                    "bytes 0-" + (payload.length - 1) + "/" + payload.length);
                    ex.sendResponseHeaders(206, payload.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(payload);
                    }
                });

        // Case B: JS/Python spider /proxy returning fixed 48 KiB 206 chunks (3 chunks -> 144 KiB)
        // with a weak ETag AND RFC-9110 §13.1.5 strict If-Range handling (rejecting weak If-Range
        // W/"..." with 200 OK just like Nginx / Apache / Go net/http!)
        final int chunkSize = 48 * 1024;
        server.createContext(
                "/proxy_chunked_quark",
                (HttpExchange ex) -> {
                    chunkedHits.incrementAndGet();
                    String range = ex.getRequestHeaders().getFirst("Range");
                    String ifRange = ex.getRequestHeaders().getFirst("If-Range");
                    if (ifRange != null && ifRange.trim().startsWith("W/")) {
                        // RFC 9110 §13.1.5: weak If-Range fails strong comparison -> 200 OK
                        ex.getResponseHeaders().set("Content-Type", "application/octet-stream");
                        ex.getResponseHeaders().set("ETag", "W/\"spider-chunked\"");
                        ex.sendResponseHeaders(200, payload.length);
                        try (OutputStream os = ex.getResponseBody()) {
                            os.write(payload);
                        }
                        return;
                    }
                    int start = 0;
                    if (range != null && range.startsWith("bytes=")) {
                        int dash = range.indexOf('-');
                        start = Integer.parseInt(range.substring(6, dash).trim());
                    }
                    int end = Math.min(payload.length - 1, start + chunkSize - 1);
                    int sliceLen = (end - start) + 1;
                    ex.getResponseHeaders().set("Content-Type", "application/octet-stream");
                    ex.getResponseHeaders().set("ETag", "W/\"spider-chunked\"");
                    ex.getResponseHeaders()
                            .set(
                                    "Content-Range",
                                    "bytes " + start + "-" + end + "/" + payload.length);
                    ex.sendResponseHeaders(206, sliceLen);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(payload, start, sliceLen);
                    }
                });

        // Case C: Strict cloud CDN returning 412 without Range, 206 with Range: bytes=0-
        server.createContext(
                "/cdn_requires_range.mkv",
                (HttpExchange ex) -> {
                    strict412Hits.incrementAndGet();
                    String range = ex.getRequestHeaders().getFirst("Range");
                    if (range == null || !range.startsWith("bytes=0-")) {
                        ex.sendResponseHeaders(412, -1);
                        ex.close();
                        return;
                    }
                    ex.getResponseHeaders().set("Content-Type", "video/x-matroska");
                    ex.getResponseHeaders()
                            .set(
                                    "Content-Range",
                                    "bytes 0-" + (payload.length - 1) + "/" + payload.length);
                    ex.sendResponseHeaders(206, payload.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(payload);
                    }
                });

        // Case D: Unsolicited non-zero start 206 (bytes 1024-...) on initial request MUST be
        // rejected!
        server.createContext(
                "/bad_nonzero_206.mp4",
                (HttpExchange ex) -> {
                    int rem = payload.length - 1024;
                    ex.getResponseHeaders().set("Content-Type", "video/mp4");
                    ex.getResponseHeaders()
                            .set(
                                    "Content-Range",
                                    "bytes 1024-" + (payload.length - 1) + "/" + payload.length);
                    ex.sendResponseHeaders(206, rem);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(payload, 1024, rem);
                    }
                });

        server.start();
        DownloadManager dm = newIsolatedDownloadManager(tempRoot.toFile());
        dm.retryBaseDelayMs = 20L;
        try {
            int port = server.getAddress().getPort();
            CountDownLatch latch = new CountDownLatch(4);
            dm.setEventListener(
                    new DownloadManager.EventListener() {
                        @Override
                        public void onDownloadCompleted(DownloadManager.Task task) {
                            latch.countDown();
                        }

                        @Override
                        public void onDownloadFailed(
                                DownloadManager.Task task, String error, int retriesAttempted) {
                            latch.countDown();
                        }
                    });

            Cms.Site site = new Cms.Site();
            site.key = "netdisk_test";
            site.name = "netdisk_test";
            site.api = "http://127.0.0.1:" + port + "/api";
            site.type = 1;

            enqueueSingle(
                    dm,
                    site,
                    "vid_cloud_206",
                    "云初令（臻彩）",
                    "[1.88GB] 4KSDR（全） 01.mkv",
                    "http://127.0.0.1:" + port + "/cloud/lease_quark_1?_cm_token=abc");
            enqueueSingle(
                    dm,
                    site,
                    "vid_chunked_206",
                    "云初令（臻彩）",
                    "[1.88GB] 4KSDR（全） 02.mkv",
                    "http://127.0.0.1:" + port + "/proxy_chunked_quark?do=quark");
            enqueueSingle(
                    dm,
                    site,
                    "vid_412_range",
                    "云初令（臻彩）",
                    "第03集",
                    "http://127.0.0.1:" + port + "/cdn_requires_range.mkv");
            enqueueSingle(
                    dm,
                    site,
                    "vid_bad_206",
                    "恶意偏移测试",
                    "第01集",
                    "http://127.0.0.1:" + port + "/bad_nonzero_206.mp4");

            check(latch.await(15, TimeUnit.SECONDS), "All 4 download test cases settled in time");

            DownloadManager.Task tCloud = findByVideoId(dm, "vid_cloud_206");
            check(
                    tCloud != null && tCloud.state == DownloadManager.DONE,
                    "CloudMediaProxy initial HTTP 206 download succeeded: "
                            + (tCloud == null ? "null" : tCloud.error));
            check(
                    tCloud.path.endsWith(".mkv"),
                    "CloudMediaProxy download saved with .mkv extension: " + tCloud.path);
            check(
                    Arrays.equals(payload, Files.readAllBytes(Paths.get(tCloud.path))),
                    "CloudMediaProxy 206 downloaded bytes match 100%");

            DownloadManager.Task tChunked = findByVideoId(dm, "vid_chunked_206");
            check(
                    tChunked != null && tChunked.state == DownloadManager.DONE,
                    "Chunked spider 206 download succeeded across 3 chunks: "
                            + (tChunked == null ? "null" : tChunked.error));
            check(
                    chunkedHits.get() == 3,
                    "Chunked spider 206 fetched exactly 3 sequential Range slices (got "
                            + chunkedHits.get()
                            + ")");
            check(
                    Arrays.equals(payload, Files.readAllBytes(Paths.get(tChunked.path))),
                    "Chunked 206 assembled file matches byte-for-byte");

            DownloadManager.Task t412 = findByVideoId(dm, "vid_412_range");
            check(
                    t412 != null && t412.state == DownloadManager.DONE && strict412Hits.get() == 2,
                    "Strict 412 CDN fell back to Range: bytes=0- and completed");
            check(
                    Arrays.equals(payload, Files.readAllBytes(Paths.get(t412.path))),
                    "Strict 412 CDN downloaded bytes match 100%");

            DownloadManager.Task tBad = findByVideoId(dm, "vid_bad_206");
            check(
                    tBad != null
                            && tBad.state == DownloadManager.FAILED
                            && tBad.path.isEmpty()
                            && "服务器未返回完整视频".equals(tBad.error),
                    "Unsolicited non-zero Content-Range 206 strictly rejected without publishing file");
        } finally {
            server.stop(0);
            dm.pool.shutdownNow();
            dm.saver.shutdown();
            dm.saver.awaitTermination(5, TimeUnit.SECONDS);
            deleteRecursively(tempRoot.toFile());
        }

        // 3. CspEngine retains bounded multi-lease ring so background downloads never revoke live
        // playback
        String cspSrc = readUtf8(srcDir.resolve("CspEngine.java"));
        check(
                cspSrc.contains("MAX_RETAINED_SHARE_LEASES = 6")
                        && cspSrc.contains("retainShareLease(proxy, baiduShareLeases, lease)")
                        && !cspSrc.contains(".openQuarkShare(")
                        && cspSrc.contains("retainShareLease(proxy, ucShareLeases, next)"),
                "CspEngine retains bounded FIFO ring of CloudMediaProxy leases for concurrent play + download");
    }

    private static void verifyBug2FullscreenHudCenterNoClip(Path srcDir) throws Exception {
        String chromeSrc = readUtf8(srcDir.resolve("PlayerChrome.java"));
        check(
                chromeSrc.contains("overlay.setClipChildren(a.isTvDevice());")
                        && chromeSrc.contains("centerRow.setClipChildren(false);")
                        && chromeSrc.contains("centerRow.setClipToPadding(false);")
                        && chromeSrc.contains(
                                "centerRow.setPadding(centerPad, centerPad, centerPad, centerPad);")
                        && chromeSrc.contains(
                                "float safeInset = Math.max(a.dp(1.5f), strokeW * 0.5f + 1.5f);"),
                "PlayerChrome disables child/padding clipping on mobile overlay + centerRow, adds 12dp bounce padding, and insets StateGlyph circle");
    }

    private static void verifyBug3HomeHeroSeamlessAtmosphere(Path srcDir) throws Exception {
        // 1. Light Mode poster colors (including 云初令 dark reddish-brown #5B2820, deep black,
        // crimson, gold)
        // harmonize to airy high-key Daylight Alabaster tints with zero dark muddy block!
        int[] posterSeeds = {0xFF5B2820, 0xFF101216, 0xFFB81D24, 0xFFE8B949, 0xFF1D4E89};
        for (int seed : posterSeeds) {
            int lightAtmo = MobileHomePage.resolveRexHeroAtmosphere(seed, false);
            double lightLum = relativeLuminance(lightAtmo);
            check(
                    lightLum >= 0.72 && !MobileHomePage.useLightInkForHeroAtmo(lightAtmo, false),
                    String.format(
                            "Light Mode Hero atmosphere for #%06X stays luminous (lum=%.3f >= 0.72) with dark editorial ink",
                            seed & 0xFFFFFF, lightLum));

            int darkAtmo = MobileHomePage.resolveRexHeroAtmosphere(seed, true);
            double darkLum = relativeLuminance(darkAtmo);
            check(
                    darkLum <= 0.045 && MobileHomePage.useLightInkForHeroAtmo(darkAtmo, true),
                    String.format(
                            "Dark Mode Hero atmosphere for #%06X stays deep Obsidian-harmonized (lum=%.3f <= 0.045)",
                            seed & 0xFFFFFF, darkLum));
        }

        // 2. Structural Hero seamless full-height stage & liveAtmo backdrop synchronization
        String homeSrc = readUtf8(srcDir.resolve("MobileHomePage.java"));
        String backdropSrc = readUtf8(srcDir.resolve("MobileImmersiveBackdropView.java"));
        String titleSrc = readUtf8(srcDir.resolve("MobileArtisticTitleView.java"));
        check(
                !homeSrc.contains("extendPortraitPosterStage")
                        && !homeSrc.contains("0.78f")
                        && homeSrc.contains("slideBackdrops[i].setCanvasColor(liveAtmo);")
                        && homeSrc.contains("HeroHorizontalDissolveView")
                        && homeSrc.contains("(!titleCentered && p.isDark)")
                        && homeSrc.contains("int solidPast = 0;")
                        && backdropSrc.contains("void setCanvasColor(int nextCanvasColor)")
                        && backdropSrc.contains(
                                "ambMid = MobileTheme.blend(canvasOpaque, rawMid, 0.18f);")
                        && titleSrc.contains("resolvedLogo.avgLuma > 0.88f"),
                "MobileHomePage removes 78% poster cutoff seam, unifies liveAtmo across all postures (including split & wide tablet Light Mode), removes solid color slab below Hero, and inverts pure-white ClearLogos on light fades");
    }

    private static void verifyBug4MpvGrayFrameAndFreezeElimination(Path srcDir) throws Exception {
        // 1. 4K Wide-Gamut SDR ("臻彩 4KSDR", bt.2020 + bt.1886 + limited) stays on HW decode;
        // full-range stripped DV5 (bt.2020 + bt.1886 + full + nv12) promotes to SW decode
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
                "4K Wide-Gamut SDR (臻彩 4KSDR, limited range) keeps hardware MediaCodec decode");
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
                "Stripped full-range Dolby Vision Profile 5 on mediacodec-copy promotes to software decode");
        check(
                MpvPlayer.requiresSoftwareDecodeForDolbyVision(
                        -1,
                        "bt.2020-ncl",
                        "bt.2020",
                        "bt.1886",
                        "full",
                        "mediacodec",
                        "mediacodec",
                        false),
                "Stripped full-range Dolby Vision Profile 5 on opaque mediacodec promotes to software decode");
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
                "Limited-range 4K Wide-Gamut SDR (臻彩 4KSDR) on opaque mediacodec keeps hardware decode");

        // 1b. Untitled libmpv DASH representations (codec=hevc, codec-profile=Main 10,
        // dolby-vision-profile=5) & AV1/VP9 10-bit CICP PQ/HLG codecs resolve to 8-bit 4K SDR
        // sibling
        check(
                MpvPlayer.looksExplicitHdrTrackDescriptor("", "av01.0.13M.10.0.110.09.16.09.0")
                        && MpvPlayer.looksExplicitHdrTrackDescriptor(
                                "", "vp09.02.51.10.01.09.18.09.01")
                        && MpvPlayer.looksExplicitHdrTrackDescriptor("", "dav1.08.09")
                        && MpvPlayer.looksExplicitHdrTrackDescriptor("", "hev1.5.06")
                        && !MpvPlayer.looksExplicitHdrTrackDescriptor(
                                "", "av01.0.08M.08.0.110.01.01.01.0"),
                "looksExplicitHdrTrackDescriptor detects AV1/VP9 CICP PQ/HLG, AV1 DV, and unpadded HEVC DV while allowing 8-bit AV1 SDR");

        org.json.JSONObject untitledDv =
                new org.json.JSONObject()
                        .put("id", 1)
                        .put("title", "")
                        .put("codec", "hevc")
                        .put("codec-profile", "Main 10")
                        .put("dolby-vision-profile", 5)
                        .put("demux-w", 3840)
                        .put("demux-h", 2160)
                        .put("demux-fps", 60.0)
                        .put("selected", true);
        org.json.JSONObject untitledHdr10 =
                new org.json.JSONObject()
                        .put("id", 2)
                        .put("title", "")
                        .put("codec", "hevc")
                        .put("codec-profile", "Main 10")
                        .put("demux-w", 3840)
                        .put("demux-h", 2160)
                        .put("demux-fps", 60.0)
                        .put("selected", false);
        org.json.JSONObject untitledSdr4k =
                new org.json.JSONObject()
                        .put("id", 3)
                        .put("title", "")
                        .put("codec", "h264")
                        .put("codec-profile", "High")
                        .put("demux-w", 3840)
                        .put("demux-h", 2160)
                        .put("demux-fps", 30.0)
                        .put("selected", false);
        check(
                MpvPlayer.choosePreferredSdrVideoTrackId(
                                Arrays.asList(untitledDv, untitledHdr10, untitledSdr4k),
                                false,
                                Collections.<Integer>emptySet())
                        == 3,
                "Untitled DV DASH track skips untitled Main-10 HDR10 sibling and picks 8-bit 4K SDR vid=3 even before video-params observation");

        org.json.JSONObject untitledHdr10Selected =
                new org.json.JSONObject(untitledHdr10.toString()).put("selected", true);
        check(
                MpvPlayer.choosePreferredSdrVideoTrackId(
                                Arrays.asList(untitledHdr10Selected, untitledSdr4k),
                                false,
                                Collections.<Integer>emptySet())
                        == 3,
                "Untitled Main-10 HDR10 DASH track switches to 8-bit 4K SDR vid=3 at FILE_LOADED before video-params observation");

        // 1c. Preflight MEDIA_KEY_FORCE_MPV_SOFTWARE_DOVI override when an SDR/HDR10 sibling track
        // is selected
        org.json.JSONObject doviPreflightOpts =
                new org.json.JSONObject()
                        .put(PlaybackController.MEDIA_KEY_FORCE_MPV_SOFTWARE_DOVI, true);
        check(
                MpvPlayer.shouldForceDoviSoftware(doviPreflightOpts, false)
                        && !MpvPlayer.shouldForceDoviSoftware(doviPreflightOpts, true),
                "shouldForceDoviSoftware disables catalog DV software lock once an SDR/non-DV sibling track is active");
        check(
                MpvPlayer.isExplicitDolbyVisionTrackObject(untitledDv)
                        && !MpvPlayer.isExplicitDolbyVisionTrackObject(untitledHdr10)
                        && !MpvPlayer.isExplicitDolbyVisionTrackObject(untitledSdr4k),
                "isExplicitDolbyVisionTrackObject distinguishes DV5 track from Main-10 HDR10 and 8-bit 4K SDR siblings");

        // 2. Local TS/HLS keeps +genpts+discardcorrupt without +igndts
        check(
                "fflags=+genpts+discardcorrupt"
                        .equals(MpvPlayer.resolveLavfDemuxerOptions("/storage/Movies/ep06.ts")),
                "Local TS download keeps +genpts+discardcorrupt for valid PES PTS");

        // 3. selectInitialHwdecMode honors non-empty unsafeCsv even when knownCodec is empty at
        // prepareAsync
        check(
                "mediacodec-copy"
                        .equals(
                                MpvPlayer.selectInitialHwdecMode(
                                        0, false, true, false, "hevc", "")),
                "Blacklisted direct codec switches initial hwdec to mediacodec-copy even before codec probe");
        check(
                "mediacodec,mediacodec-copy"
                        .equals(MpvPlayer.selectInitialHwdecMode(0, false, true, false, "", "")),
                "Clean device keeps zero-copy mediacodec,mediacodec-copy initial hwdec");

        // 4. Static thread-safety & keyframe-resync checks on MpvPlayer.java
        String mpvSrc = readUtf8(srcDir.resolve("MpvPlayer.java"));
        check(!mpvSrc.contains("+igndts"), "MpvPlayer never contains +igndts");
        check(
                mpvSrc.contains("MPVLib.setOptionString(\"hr-seek\", \"no\");"),
                "MpvPlayer sets hr-seek=no for instant keyframe seeks without 4K GOP decode stalls");
        check(
                !mpvSrc.contains("needBounceOpaque") && !mpvSrc.contains("pendingAutoSdrVid"),
                "MpvPlayer removes mid-GOP hwdec bounce and postAtFrontOfQueue track-switch polling");
        check(
                mpvSrc.contains("maybePreferSdrSiblingVideoTrackOnLoad()")
                        && mpvSrc.contains("autoSwitchedToSdrSibling")
                        && mpvSrc.contains("restoreDefaultPipelineAfterDoviExit()"),
                "MpvPlayer evaluates adaptive DASH/HLS SDR sibling track on load and restores hardware decode despite catalog DV preflight");

        // Verify evaluateDolbyVisionDecodePipeline body performs ZERO MPVLib.getProperty* or
        // mpvTracks calls
        int evalIdx = mpvSrc.indexOf("private void evaluateDolbyVisionDecodePipeline()");
        int nextIdx = mpvSrc.indexOf("private void scheduleFreezeWatchdog()", evalIdx);
        check(
                evalIdx > 0 && nextIdx > evalIdx,
                "Located evaluateDolbyVisionDecodePipeline method body");
        String evalBody = mpvSrc.substring(evalIdx, nextIdx).replaceAll("(?m)^\\s*//.*$", "");
        check(
                !evalBody.contains("MPVLib.getProperty") && !evalBody.contains("mpvTracks("),
                "evaluateDolbyVisionDecodePipeline performs zero synchronous JNI property reads");
    }

    private static void verifyBug5WebViewIsolatedExitReportFiltering(Path srcDir) throws Exception {
        String pkg = "com.pilipala.marcomovie";
        check(
                CrashReportStore.isOwnedAppProcessName(pkg, pkg)
                        && CrashReportStore.isOwnedAppProcessName(pkg, "")
                        && !CrashReportStore.isOwnedAppProcessName(
                                pkg,
                                "com.google.android.webview:sandboxed_process0:org.chromium.content.app.SandboxedProcessService0:0")
                        && !CrashReportStore.isOwnedAppProcessName(
                                pkg,
                                "com.pilipala.marcomovie:sandboxed_process0:org.chromium.content.app.SandboxedProcessService0:0"),
                "CrashReportStore.isOwnedAppProcessName rejects WebView isolated sandboxed_process0 child services");

        check(
                CrashReportStore.shouldRecordLowMemoryExit(100, pkg, pkg, "")
                        && CrashReportStore.shouldRecordLowMemoryExit(200, pkg, pkg, "")
                        && CrashReportStore.shouldRecordLowMemoryExit(230, pkg, pkg, "")
                        && !CrashReportStore.shouldRecordLowMemoryExit(
                                300, pkg, pkg, "isolated not needed")
                        && !CrashReportStore.shouldRecordLowMemoryExit(300, pkg, pkg, "")
                        && !CrashReportStore.shouldRecordLowMemoryExit(325, pkg, pkg, "")
                        && !CrashReportStore.shouldRecordLowMemoryExit(
                                100, pkg, pkg, "isolated not needed"),
                "CrashReportStore.shouldRecordLowMemoryExit filters WebView 'isolated not needed' and non-perceptible Importance >= 300");

        // Reproduce exact realme RMX3461 fingerprint ed5a4587989e report on disk and verify
        // auto-purge
        long nowMs = 1_800_000_000_000L;
        CrashReportStore.CrashReport isolatedReport = new CrashReportStore.CrashReport();
        isolatedReport.id = "exit_1797497280000_0003";
        isolatedReport.timestampMs = nowMs - 5_000L;
        isolatedReport.kind = CrashReportStore.KIND_LOW_MEMORY;
        isolatedReport.screen = "上次运行进程异常终止";
        isolatedReport.summary = "内存不足 (OOM/LMK) (status=0, isolated not needed)";
        isolatedReport.stackTrace =
                "ProcessExitReason: 3\n"
                        + "Importance: 300\n"
                        + "Status/Signal: 0\n"
                        + "PSS(KB): 18017 / RSS(KB): 32164\n"
                        + "ConfiguredEngine: 3 (mpvAvailable=true)\n"
                        + "Description: isolated not needed";

        CrashReportStore.CrashReport genuineFgOom = new CrashReportStore.CrashReport();
        genuineFgOom.id = "exit_1797497290000_0003";
        genuineFgOom.timestampMs = nowMs - 2_000L;
        genuineFgOom.kind = CrashReportStore.KIND_LOW_MEMORY;
        genuineFgOom.screen = "上次运行进程异常终止";
        genuineFgOom.summary = "内存不足 (OOM/LMK) (status=0)";
        genuineFgOom.stackTrace =
                "ProcessExitReason: 3\n"
                        + "ProcessName: com.pilipala.marcomovie\n"
                        + "Importance: 100\n"
                        + "Status/Signal: 0\n"
                        + "PSS(KB): 620000 / RSS(KB): 780000";

        check(
                CrashReportStore.isConfirmedBackgroundLowMemoryReport(isolatedReport)
                        && !CrashReportStore.isPromptEligible(isolatedReport, nowMs)
                        && !CrashReportStore.isConfirmedBackgroundLowMemoryReport(genuineFgOom)
                        && CrashReportStore.isPromptEligible(genuineFgOom, nowMs),
                "WebView isolated-not-needed exit report is classified non-actionable while genuine foreground LMK remains promptable");

        Path tmp = Files.createTempDirectory("mm-isolated-crash-test-");
        try {
            File filesDir = tmp.toFile();
            CrashReportStore.saveReport(filesDir, isolatedReport);
            CrashReportStore.saveReport(filesDir, genuineFgOom);
            java.util.List<CrashReportStore.CrashReport> loaded =
                    CrashReportStore.loadReports(filesDir);
            check(
                    loaded.size() == 1 && genuineFgOom.id.equals(loaded.get(0).id),
                    "loadReports automatically purges stale on-disk 'isolated not needed' false-positive report");
        } finally {
            deleteRecursively(tmp.toFile());
        }

        String catPawSrc = readUtf8(srcDir.resolve("CatPawSettings.java"));
        check(
                catPawSrc.contains("onRenderProcessGone(") && catPawSrc.contains("removeView(web)"),
                "CatPawSettings isolates WebView onRenderProcessGone on API 26+ and detaches WebView before destroy");
    }

    private static void verifyBug6QuarkHttp500AndBaiduEmptyUrlFixes(Path srcDir) throws Exception {
        // 1. Provider-scoped cloud CDN redirect cookie rules (Quark, UC, Baidu PCS)
        java.net.URL loopbackSpider =
                new java.net.URL("http://127.0.0.1:6677/proxy/play/quark/video.mkv");
        java.net.URL quarkApi = new java.net.URL("https://drive-pc.quark.cn/1/clouddrive/file");
        java.net.URL quarkCdn = new java.net.URL("https://dl-pc-zb.quark.cn/file/stream.mkv");
        java.net.URL baiduPcs =
                new java.net.URL("https://d.pcs.baidu.com/file/Proxies.2026.2160p.mkv");
        java.net.URL baiduEdge =
                new java.net.URL("https://qdall01.baidupcs.com/file/Proxies.2026.2160p.mkv");
        java.net.URL thirdParty = new java.net.URL("https://cdn.unrelated.example/file.mkv");
        java.net.URL insecureQuark = new java.net.URL("http://dl-pc-zb.quark.cn/file/stream.mkv");
        java.net.URL customPortQuark =
                new java.net.URL("https://dl-pc-zb.quark.cn:8443/file/stream.mkv");

        check(
                DownloadManager.allowScopedCloudRedirectCookie(loopbackSpider, quarkCdn)
                        && DownloadManager.allowScopedCloudRedirectCookie(quarkApi, quarkCdn)
                        && DownloadManager.allowScopedCloudRedirectCookie(baiduPcs, baiduEdge)
                        && DownloadManager.allowScopedCloudRedirectCookie(loopbackSpider, baiduEdge)
                        && !DownloadManager.allowScopedCloudRedirectCookie(quarkApi, baiduEdge)
                        && !DownloadManager.allowScopedCloudRedirectCookie(quarkApi, thirdParty)
                        && !DownloadManager.allowScopedCloudRedirectCookie(
                                loopbackSpider, thirdParty)
                        && !DownloadManager.allowScopedCloudRedirectCookie(quarkApi, insecureQuark)
                        && !DownloadManager.allowScopedCloudRedirectCookie(
                                quarkApi, customPortQuark),
                "Scoped cloud redirect cookie rule allows only loopback/same-vendor -> standard-port HTTPS cloud CDN");

        check(
                "__puus=qk_val; __pus=qk_pus"
                                .equals(
                                        DownloadManager.filterScopedCloudRedirectCookie(
                                                quarkCdn,
                                                "session=drop_me; __puus=qk_val; other=1; __pus=qk_pus"))
                        && "BDUSS=bd_secret_123456; STOKEN=bd_st"
                                .equals(
                                        DownloadManager.filterScopedCloudRedirectCookie(
                                                baiduEdge,
                                                "BAIDUID=drop; BDUSS=bd_secret_123456; STOKEN=bd_st; session=drop"))
                        && DownloadManager.filterScopedCloudRedirectCookie(
                                        thirdParty, "__puus=qk_val; BDUSS=bd_secret")
                                .isEmpty(),
                "Scoped cloud redirect cookie filter forwards only exact provider media cookies and drops arbitrary cookies");

        // 2. Real HTTP server:
        //    (a) Spider loopback proxy returning HTTP 500 when Range is absent, rejecting raw
        //        Origin header (403), and serving unencoded '[3.72GB] （2026） 西班牙...' path
        //    (b) Multi-quality fallback when primary '代理原画' always returns HTTP 500 while
        //        secondary '原画' succeeds using inherited result.header User-Agent & Referer
        Path tempRoot = Files.createTempDirectory("mm-dl-quark-baidu-");
        byte[] sampleBytes = new byte[96 * 1024];
        for (int i = 0; i < sampleBytes.length; i++) {
            sampleBytes[i] = (byte) ((i * 53 + 7) & 0xFF);
        }
        AtomicInteger rangeRequiredHits = new AtomicInteger();
        AtomicInteger always500Hits = new AtomicInteger();
        AtomicInteger fallbackDirectHits = new AtomicInteger();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/proxy/quark/",
                (HttpExchange ex) -> {
                    rangeRequiredHits.incrementAndGet();
                    // Simulate LocalProxy.isAllowedRequest rejecting unsanitized Origin headers
                    String rawOrigin = ex.getRequestHeaders().getFirst("Origin");
                    String safeMovieOrigin = ex.getRequestHeaders().getFirst("X-Movie-Origin");
                    if (rawOrigin != null && !rawOrigin.isEmpty()) {
                        ex.sendResponseHeaders(403, -1);
                        ex.close();
                        return;
                    }
                    if (!"https://pan.quark.cn".equals(safeMovieOrigin)) {
                        ex.sendResponseHeaders(400, -1);
                        ex.close();
                        return;
                    }
                    // Simulate spider NanoHTTPD throwing HTTP 500 when Range header is null
                    String range = ex.getRequestHeaders().getFirst("Range");
                    if (range == null || !range.startsWith("bytes=0-")) {
                        ex.sendResponseHeaders(500, -1);
                        ex.close();
                        return;
                    }
                    ex.getResponseHeaders().set("Content-Type", "application/octet-stream");
                    ex.getResponseHeaders()
                            .set(
                                    "Content-Range",
                                    "bytes 0-"
                                            + (sampleBytes.length - 1)
                                            + "/"
                                            + sampleBytes.length);
                    ex.sendResponseHeaders(206, sampleBytes.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(sampleBytes);
                    }
                });
        server.createContext(
                "/proxy/dead500.mkv",
                (HttpExchange ex) -> {
                    always500Hits.incrementAndGet();
                    ex.sendResponseHeaders(500, -1);
                    ex.close();
                });
        server.createContext(
                "/direct/quark-raw.mkv",
                (HttpExchange ex) -> {
                    fallbackDirectHits.incrementAndGet();
                    String ua = ex.getRequestHeaders().getFirst("User-Agent");
                    String ref = ex.getRequestHeaders().getFirst("Referer");
                    if (!"quark-cloud-drive/3.14.2".equals(ua)
                            || !"https://pan.quark.cn/".equals(ref)) {
                        ex.sendResponseHeaders(403, -1);
                        ex.close();
                        return;
                    }
                    ex.getResponseHeaders().set("Content-Type", "video/x-matroska");
                    ex.sendResponseHeaders(200, sampleBytes.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(sampleBytes);
                    }
                });
        server.start();
        int port = server.getAddress().getPort();
        String base = "http://127.0.0.1:" + port;
        DownloadManager dm = newIsolatedDownloadManager(tempRoot.toFile());
        dm.retryBaseDelayMs = 10L;
        try {
            Cms.Site directSite = new Cms.Site();
            directSite.key = "quark_direct_test";
            directSite.name = "夸克测试";
            directSite.type = 1;
            directSite.api = base + "/api";

            Cms.Video video = new Cms.Video();
            video.id = "vid_proxies_2026";
            video.title = "以他人之名";

            Cms.Line quarkLine = new Cms.Line();
            quarkLine.name = "夸父原画";

            // Case A: Unencoded brackets, spaces, full-width parens, CJK + Origin header + HTTP 500
            // on missing Range
            Cms.Episode epA = new Cms.Episode();
            epA.name = "[3.72GB] （2026） 西班牙 Proxies.2026.mkv";
            epA.url = base + "/proxy/quark/[3.72GB] （2026） 西班牙 Proxies.2026.mkv";
            epA.headers.put("Origin", "https://pan.quark.cn");

            check(
                    dm.enqueue(directSite, video, quarkLine, Collections.singletonList(epA)) == 1,
                    "Enqueue Quark episode with raw brackets/spaces/CJK and Origin header");
            DownloadManager.Task taskA = dm.snapshot().get(0);
            awaitTerminal(taskA, 10_000L);
            check(
                    taskA.state == DownloadManager.DONE
                            && taskA.retryCount == 0
                            && rangeRequiredHits.get() == 2
                            && taskA.path.endsWith(".mkv")
                            && Arrays.equals(
                                    sampleBytes, Files.readAllBytes(Paths.get(taskA.path))),
                    "Quark loopback proxy HTTP 500 without Range immediately recovers via Range: bytes=0- with URL normalization and Origin sanitization (state="
                            + taskA.state
                            + ", error="
                            + taskA.error
                            + ")");

            // Case B: Multi-quality result where primary '代理原画' always returns HTTP 500 and
            // secondary '原画' succeeds with inherited top-level result headers
            org.json.JSONObject spiderResult =
                    new org.json.JSONObject()
                            .put(
                                    "url",
                                    new org.json.JSONArray()
                                            .put("代理原画")
                                            .put(base + "/proxy/dead500.mkv")
                                            .put("原画")
                                            .put(base + "/direct/quark-raw.mkv"))
                            .put(
                                    "header",
                                    new org.json.JSONObject()
                                            .put("User-Agent", "quark-cloud-drive/3.14.2")
                                            .put("Referer", "https://pan.quark.cn/"));
            Cms.Episode seedEp = new Cms.Episode();
            seedEp.name = "[3.72GB] 原画回退测试.mkv";
            seedEp.url = "share_ep_2";
            Cms.Episode resolvedMulti = MediaOptions.episode(directSite, seedEp, spiderResult);
            java.util.List<DownloadManager.QualityCandidate> extracted =
                    DownloadManager.extractFallbackQualities(
                            directSite,
                            seedEp,
                            spiderResult,
                            resolvedMulti.media,
                            resolvedMulti.url);
            check(
                    extracted.size() == 1
                            && (base + "/direct/quark-raw.mkv").equals(extracted.get(0).url)
                            && "quark-cloud-drive/3.14.2"
                                    .equals(extracted.get(0).headers.get("User-Agent"))
                            && "https://pan.quark.cn/"
                                    .equals(extracted.get(0).headers.get("Referer")),
                    "extractFallbackQualities preserves top-level spider result headers for alternate qualities");

            // Attach qualities with inherited headers on a direct-site episode and verify automatic
            // fallback
            resolvedMulti
                    .media
                    .getJSONArray("qualities")
                    .getJSONObject(1)
                    .put(
                            "headers",
                            new org.json.JSONObject()
                                    .put("User-Agent", "quark-cloud-drive/3.14.2")
                                    .put("Referer", "https://pan.quark.cn/"));
            check(
                    dm.enqueue(
                                    directSite,
                                    video,
                                    quarkLine,
                                    Collections.singletonList(resolvedMulti))
                            == 1,
                    "Enqueue multi-quality Quark episode");
            DownloadManager.Task taskB = dm.snapshot().get(1);
            awaitTerminal(taskB, 10_000L);
            check(
                    taskB.state == DownloadManager.DONE
                            && taskB.retryCount == 0
                            && always500Hits.get() >= 2
                            && fallbackDirectHits.get() == 1
                            && Arrays.equals(
                                    sampleBytes, Files.readAllBytes(Paths.get(taskB.path))),
                    "DownloadManager automatically falls back from broken HTTP 500 代理原画 to working 原画 quality (state="
                            + taskB.state
                            + ", error="
                            + taskB.error
                            + ")");
        } finally {
            server.stop(0);
            dm.pool.shutdownNow();
            dm.saver.shutdown();
            dm.saver.awaitTermination(3, TimeUnit.SECONDS);
            deleteRecursively(tempRoot.toFile());
        }

        // 3. Baidu Netdisk: cloud-drive.json + Cloud-drive.txt baiduCookie, cloneDepotSite
        // siteScope
        //    preservation, FtyBaiduStream Baidu line matching, and CspEngine/SourceController hooks
        java.util.Map<String, String> baiduOnly =
                Collections.singletonMap(
                        "baidu", "BDUSS=bduss_valid_1234567890; STOKEN=st_valid_123");
        String scopedCloudJson =
                NetdiskCookieSync.scopedAccountPayload("cloud-drive.json", baiduOnly);
        check(
                scopedCloudJson != null
                        && "BDUSS=bduss_valid_1234567890; STOKEN=st_valid_123"
                                .equals(
                                        new org.json.JSONObject(scopedCloudJson)
                                                .optString("baiduCookie")),
                "scopedAccountPayload(cloud-drive.json) includes baiduCookie even when only Baidu is logged in");

        Path syncTmp = Files.createTempDirectory("mm-baidu-sync-");
        try {
            File tvDir = new File(syncTmp.toFile(), "TV");
            NetdiskCookieSync.mirrorVaultToDirectories(
                    baiduOnly,
                    Collections.singletonList(tvDir),
                    Collections.<File>emptyList(),
                    Collections.<File>emptyList(),
                    Collections.<File>emptyList(),
                    "baidu,quark,uc,ali");
            org.json.JSONObject onDiskCloudDrive =
                    new org.json.JSONObject(
                            NetdiskCookieSync.readTextFile(
                                    new File(tvDir, "Cloud-drive.txt"), 65536));
            check(
                    "BDUSS=bduss_valid_1234567890; STOKEN=st_valid_123"
                            .equals(onDiskCloudDrive.optString("baiduCookie")),
                    "On-disk Cloud-drive.txt includes baiduCookie");
            NetdiskCookieSync.purgeDriveFromDirectory(tvDir, "baidu");
            org.json.JSONObject afterPurge =
                    new org.json.JSONObject(
                            NetdiskCookieSync.readTextFile(
                                    new File(tvDir, "Cloud-drive.txt"), 65536));
            check(
                    afterPurge.optString("baiduCookie", "").isEmpty(),
                    "purgeDriveFromDirectory scrubs baiduCookie on Baidu logout");
        } finally {
            deleteRecursively(syncTmp.toFile());
        }

        // Sub-depot cloneDepotSite must preserve siteId() so NetdiskCookieSync.siteScope matches
        // shared_sites
        Cms.Config subDepotCfg = new Cms.Config();
        subDepotCfg.origin = "https://depot.example/fty.json";
        subDepotCfg.spider = "https://depot.example/fty.jar;md5;abcd";
        Cms.Site rawSubSite = new Cms.Site();
        rawSubSite.key = "csp_WoGGGuard";
        rawSubSite.name = "玩偶哥哥";
        rawSubSite.api = "csp_WoGGGuard";
        rawSubSite.sourceOrigin = subDepotCfg.origin;
        rawSubSite.ownerConfig = subDepotCfg;
        Cms.Site clonedSubSite = MobileSearchPage.cloneDepotSite(rawSubSite, 1, "饭太硬", subDepotCfg);
        check(
                "d1:csp_WoGGGuard".equals(clonedSubSite.key)
                        && "csp_WoGGGuard".equals(clonedSubSite.siteId())
                        && NetdiskCookieSync.siteScope(subDepotCfg, rawSubSite)
                                .equals(NetdiskCookieSync.siteScope(subDepotCfg, clonedSubSite)),
                "MobileSearchPage.cloneDepotSite preserves original siteId() so sub-depot netdisk siteScope matches shared_sites");

        check(
                FtyBaiduStream.matches(
                                "百度原画",
                                "http://127.0.0.1:6678/proxy/play/%E5%98%9F%E5%98%9F%E7%9B%98/a.mkv")
                        && FtyBaiduStream.matches(
                                "嘟嘟无限2", "http://127.0.0.1:6678/proxy/play/嘟嘟盘/100%纯真.mkv")
                        && !FtyBaiduStream.matches(
                                "夸父原2", "http://127.0.0.1:6678/proxy/play/嘟嘟盘/a.mkv"),
                "FtyBaiduStream matches both 百度* and 嘟嘟* Baidu flags (even with literal % in filename) while rejecting non-Baidu lines");

        // Literal non-hex % in raw media filename must percent-encode to %25 without
        // double-encoding valid %XX
        String normLiteralPct =
                ProxyAddress.normalizeMediaHttpUrl(
                        "http://127.0.0.1:6677/proxy/play/100%纯真 100% Love %E4%B8%AD.mkv");
        check(
                normLiteralPct.contains("100%25%E7%BA%AF%E7%9C%9F%20100%25%20Love%20%E4%B8%AD.mkv")
                        && java.net
                                .URI
                                .create(normLiteralPct)
                                .getPath()
                                .contains("100%纯真 100% Love 中.mkv"),
                "ProxyAddress.normalizeMediaHttpUrl encodes bare literal % to %25 while preserving valid %XX escapes");

        // _mm_token rotation and dynamic loopback /proxy ports (9978..9999) canonicalize to
        // identical mediaIdentity
        check(
                DownloadManager.mediaIdentity(
                                "http://127.0.0.1:9978/proxy?do=quark&fid=abc&_mm_token=uuid-session-1")
                        .equals(
                                DownloadManager.mediaIdentity(
                                        "http://localhost:9985/proxy?do=quark&fid=abc&_mm_token=uuid-session-2")),
                "DownloadManager canonicalizes dynamic loopback /proxy ports and strips per-session _mm_token for cross-restart 206 resume");

        String cspSrc = readUtf8(srcDir.resolve("CspEngine.java"));
        String scSrc = readUtf8(srcDir.resolve("SourceController.java"));
        String searchSrc = readUtf8(srcDir.resolve("MobileSearchPage.java"));
        String dmSrc = readUtf8(srcDir.resolve("DownloadManager.java"));
        String syncSrc = readUtf8(srcDir.resolve("NetdiskCookieSync.java"));
        String pcSrc = readUtf8(srcDir.resolve("PlaybackController.java"));
        check(
                cspSrc.contains("if (isBaiduLine) prepareBaiduDrive();")
                        && !cspSrc.contains("&& !(initExt instanceof JSONObject)")
                        && cspSrc.contains(
                                "ProxyAddress.sanitizeLoopbackHeaders(targetUrl.getHost(), headers)"),
                "CspEngine refreshes Baidu session on player(), initializes Pan for Guard JSONObject sites, and sanitizes Origin in deliversLocalProxyBytes");
        check(
                scSrc.contains("static Cms.Site findSiteForDownload(")
                        && scSrc.contains("static String resolvePlayerForDownload(")
                        && scSrc.contains(
                                "NetdiskCookieSync.authorizeExtraConfigIfDriveAlreadyConsented(")
                        && scSrc.contains("!NetdiskCookieSync.isDriveCredentialSynced(a, drive)")
                        && scSrc.contains("diagnoseEmptyDownloadResult(")
                        && syncSrc.contains(
                                "Map<String, String> consentedOnly = readUnifiedVaultMap(app);")
                        && pcSrc.contains("PanSearchSupport.findPushSite(")
                        && readUtf8(srcDir.resolve("PanSearchSupport.java"))
                                .contains("MobileSearchPage.cloneDepotSite("),
                "SourceController, NetdiskCookieSync & PlaybackController enforce consented-only sub-depot grant without exporting unsynced drives and clone sub-depot push sites safely");
        check(
                searchSrc.contains("depotOrigIndices.add(i);")
                        && dmSrc.contains("resetBeforeQualityFallback(run, t);")
                        && dmSrc.contains("name.matches(\"[va]_init_[0-9]+\\\\.mp4\")")
                        && dmSrc.contains("isPermanentZeroRangeRejection(probeErr)"),
                "MobileSearchPage preserves original sub-depot indices and DownloadManager resets single/multi-init fMP4/ext state before quality fallback without transient probe poisoning");

        // Quark Android native AppKey deep link (b20b84fd735a8dd3f7541129bacc4e9a, NOT iOS key)
        String quarkHandoffSrc = readUtf8(srcDir.resolve("QuarkAppHandoff.java"));
        String qrBrowserSrc = readUtf8(srcDir.resolve("PersonalNetdiskBrowser.java"));
        check(
                quarkHandoffSrc.contains("qklink://www.uc.cn/b20b84fd735a8dd3f7541129bacc4e9a?")
                        && !quarkHandoffSrc.contains("656bdcddd4758b39206a8181c91a7d14")
                        && qrBrowserSrc.contains("intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)")
                        && qrBrowserSrc.contains("statusTv.setText(tip)"),
                "QuarkAppHandoff targets Android com.quark.browser AppKey b20b84fd735a8dd3f7541129bacc4e9a with NEW_TASK and QR sheet updates visible statusTv on failure");
    }

    private static double relativeLuminance(int argb) {
        double r = linearize(((argb >> 16) & 0xFF) / 255.0);
        double g = linearize(((argb >> 8) & 0xFF) / 255.0);
        double b = linearize((argb & 0xFF) / 255.0);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double linearize(double c) {
        return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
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
        line.name = "夸克4K";
        line.rawName = "夸克4K";
        line.lineId = "quark_4k";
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

    private static void awaitTerminal(DownloadManager.Task task, long timeoutMs)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline
                && (task.state == DownloadManager.WAITING
                        || task.state == DownloadManager.RUNNING)) {
            Thread.sleep(10L);
        }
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
