// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pure-JVM regression tests for the Android TV native FFmpeg seek-preview overhaul:
 * 1) Commit-window single-tap dispatch gate (prevents "提取画面…" freeze on quick D-pad taps)
 * 2) Prepared playback URL handoff (HlsStreamProxy / MediaDiskCache vs lower-res variants)
 * 3) TvPreviewRangeFile activeCallBudget instant cancellation + 2nd header block pinning
 * 4) TvFfmpegFrameExtractor pure-JVM helpers & graceful non-native fallback
 * 5) Source contracts for native FFmpeg JNI C bridge, build integration, and UI lifecycle
 */
public final class TvSeekPreviewFfmpegChecks {
    private static int checks;

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError("FAIL: " + label);
        checks++;
        System.out.println("PASS " + label);
    }

    private static String readSrc(Path root, String rel) throws Exception {
        return new String(Files.readAllBytes(root.resolve(rel)), StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        Path root = Paths.get(args.length > 0 ? args[0] : ".").toAbsolutePath().normalize();
        checkDispatchGate();
        checkBackgroundPreSamplerAndNearestLookup();
        checkResolvePlaybackTarget();
        checkFfmpegHelpers();
        checkActiveCallBudgetAndHeaderPinning();
        checkMidFileOneRttAlignmentAndTailPinning();
        checkSourceAndNativeContracts(root);
        System.out.println("ALL PASS (" + checks + " TV seek-preview FFmpeg checks)");
    }

    private static void checkDispatchGate() {
        long now = 5000L;
        check(
                TvSeekFramePreview.shouldDispatchExtraction(false, false, false, now, 0L, false),
                "normal active scrubbing dispatches extraction");
        check(
                TvSeekFramePreview.shouldDispatchExtraction(true, false, false, now, 0L, false),
                "settled single-tap commit dispatches one bounded extraction when no exact frame shown");
        check(
                !TvSeekFramePreview.shouldDispatchExtraction(true, false, false, now, 0L, true),
                "settled commit does NOT re-extract once exact frame is already displayed");
        check(
                !TvSeekFramePreview.shouldDispatchExtraction(false, true, false, now, 0L, false),
                "busy worker blocks duplicate extraction dispatch");
        check(
                !TvSeekFramePreview.shouldDispatchExtraction(false, false, true, now, 0L, false),
                "missing marker blocks extraction dispatch");
        check(
                !TvSeekFramePreview.shouldDispatchExtraction(
                        false, false, false, now, now + 1000L, false),
                "retryAfter cooldown blocks extraction storm");
    }

    private static void checkBackgroundPreSamplerAndNearestLookup() {
        int playhead = 451_400; // 07:31.4
        int duration = 1_217_000; // 20:17
        int bucket = 5_000;
        java.util.HashSet<Integer> cached = new java.util.HashSet<>();
        java.util.HashSet<Integer> failed = new java.util.HashSet<>();

        int first =
                TvSeekFramePreview.pickNextBackgroundSampleKey(
                        playhead, duration, bucket, false, cached, failed);
        check(first == 465_000, "Tier 1 pre-sampler picks +15s playhead neighbor first");
        cached.add(first);

        int second =
                TvSeekFramePreview.pickNextBackgroundSampleKey(
                        playhead, duration, bucket, false, cached, failed);
        check(second == 435_000, "Tier 1 pre-sampler picks -15s playhead neighbor second");
        cached.add(second);

        int third =
                TvSeekFramePreview.pickNextBackgroundSampleKey(
                        playhead, duration, bucket, false, cached, failed);
        check(third == 470_000, "Tier 1 pre-sampler picks +20s drift buffer third");
        cached.add(third);

        int fourth =
                TvSeekFramePreview.pickNextBackgroundSampleKey(
                        playhead, duration, bucket, false, cached, failed);
        check(fourth == 480_000, "Tier 1 pre-sampler picks +30s neighbor fourth");
        cached.add(fourth);

        // Skip failed -20s key cleanly and advance to +45s
        failed.add(430_000);
        int fifth =
                TvSeekFramePreview.pickNextBackgroundSampleKey(
                        playhead, duration, bucket, false, cached, failed);
        check(fifth == 495_000, "Tier 1 pre-sampler skips failed keys cleanly");

        // HLS stops after immediate playhead neighbors (no full-episode sparse download)
        java.util.HashSet<Integer> hlsCached = new java.util.HashSet<>();
        for (int delta : new int[] {15_000, -15_000, 20_000, 30_000, -20_000, -30_000}) {
            hlsCached.add(((playhead + delta) / bucket) * bucket);
        }
        check(
                TvSeekFramePreview.pickNextBackgroundSampleKey(
                                playhead, duration, bucket, true, hlsCached, failed)
                        == -1,
                "HLS background pre-sampler caps strictly at immediate playhead neighbors");

        // Progressive advances to Tier 2 sparse timeline strip once all Tier 1 neighbors are cached
        java.util.HashSet<Integer> allNeighbors = new java.util.HashSet<>();
        for (int delta :
                new int[] {
                    15_000, -15_000, 20_000, 30_000, -20_000, 45_000, -30_000, 60_000, -45_000,
                    90_000, 0
                }) {
            allNeighbors.add(((playhead + delta) / bucket) * bucket);
        }
        int tier2 =
                TvSeekFramePreview.pickNextBackgroundSampleKey(
                        playhead, duration, bucket, false, allNeighbors, new java.util.HashSet<>());
        check(
                tier2 >= 0 && !allNeighbors.contains(tier2),
                "Progressive pre-sampler transitions smoothly to Tier 2 sparse episode strip");

        // C1 regression guard: 3-hour movie (180 min) must strictly cap Tier 1 + Tier 2 <= 35 <
        // LruCache(48)
        int movie3h = 180 * 60 * 1000;
        java.util.HashSet<Integer> movieCache = new java.util.HashSet<>();
        java.util.HashSet<Integer> noFail = new java.util.HashSet<>();
        int steps = 0;
        while (steps < 60) {
            int nextKey =
                    TvSeekFramePreview.pickNextBackgroundSampleKey(
                            3_600_000, movie3h, bucket, false, movieCache, noFail);
            if (nextKey < 0) break;
            check(movieCache.add(nextKey), "3h movie pre-sampler never duplicates cached key");
            steps++;
        }
        check(
                steps <= 35
                        && TvSeekFramePreview.pickNextBackgroundSampleKey(
                                        3_600_000, movie3h, bucket, false, movieCache, noFail)
                                == -1,
                "3h movie pre-sampler terminates at <= 35 keys (< 48 LRU cap, zero eviction thrashing)");

        // H1 regression guard: non-5s HLS segments (6s segments) cycle cleanly through all distinct
        // neighbors
        java.util.HashSet<Integer> hls6sCache = new java.util.HashSet<>();
        TvSeekFramePreview.KeyMapper seg6s = t -> (t / 6_000) * 6_000;
        int hlsCount = 0;
        while (hlsCount < 10) {
            int nextSeg =
                    TvSeekFramePreview.pickNextBackgroundSampleKey(
                            451_400, duration, bucket, true, hls6sCache, noFail, seg6s);
            if (nextSeg < 0) break;
            check(
                    hls6sCache.add(nextSeg),
                    "6s HLS pre-sampler never re-picks already cached segment");
            hlsCount++;
        }
        check(
                hlsCount >= 4 && hlsCount <= 6,
                "6s HLS pre-sampler populates all distinct playhead neighbor segments without wedging");

        // Nearest cached frame lookup
        java.util.HashSet<Integer> strip = new java.util.HashSet<>();
        strip.add(100_000);
        strip.add(200_000);
        strip.add(465_000);
        check(
                TvSeekFramePreview.findNearestCachedKey(strip, 465_000, 90_000) == 465_000
                        && TvSeekFramePreview.findNearestCachedKey(strip, 490_000, 90_000)
                                == 465_000
                        && TvSeekFramePreview.findNearestCachedKey(strip, 700_000, 90_000) == -1,
                "findNearestCachedKey resolves exact/nearest RAM thumbnails within delta and rejects distant keys");
    }

    private static void checkResolvePlaybackTarget() throws Exception {
        Map<String, String> rawHeaders = Collections.singletonMap("Cookie", "sid=raw");
        Map<String, String> emptyHeaders = Collections.emptyMap();

        // Case 1: HlsStreamProxy prepared URL supersedes raw .m3u8 (ad-stripped duration alignment)
        String hlsProxyUrl = ProxyAddress.base() + "/hls?sid=abc123";
        TvSeekFramePreview.PreviewVariant hlsProxy =
                TvSeekFramePreview.resolvePlaybackTarget(
                        "https://cdn.example/vod/index.m3u8",
                        rawHeaders,
                        hlsProxyUrl,
                        emptyHeaders,
                        null,
                        0);
        check(
                hlsProxyUrl.equals(hlsProxy.url) && hlsProxy.headers.isEmpty(),
                "resolvePlaybackTarget adopts HlsStreamProxy loopback URL and empty proxy headers");

        // Case 2: MediaDiskCache prepared URL supersedes raw MKV/MP4 (0ms cached header reuse)
        String diskCacheUrl = ProxyAddress.base() + "/kcache/s01";
        TvSeekFramePreview.PreviewVariant diskCache =
                TvSeekFramePreview.resolvePlaybackTarget(
                        "https://cdn.example/film/movie.mkv",
                        rawHeaders,
                        diskCacheUrl,
                        emptyHeaders,
                        null,
                        0);
        check(
                diskCacheUrl.equals(diskCache.url) && diskCache.headers.isEmpty(),
                "resolvePlaybackTarget adopts MediaDiskCache loopback URL");

        // Case 3: Lighter 720p quality variant still beats 4K stream when available
        JSONArray qualities =
                new JSONArray()
                        .put(
                                new JSONObject()
                                        .put("name", "4K原画")
                                        .put("url", "https://cdn.example/4k.mkv"))
                        .put(
                                new JSONObject()
                                        .put("name", "高清720P")
                                        .put("url", "https://cdn.example/720p.mp4"));
        TvSeekFramePreview.PreviewVariant lighter =
                TvSeekFramePreview.resolvePlaybackTarget(
                        "https://cdn.example/4k.mkv",
                        rawHeaders,
                        ProxyAddress.base() + "/kcache/s4k",
                        emptyHeaders,
                        qualities,
                        0);
        check(
                lighter.lowerResFallback && "https://cdn.example/720p.mp4".equals(lighter.url),
                "resolvePlaybackTarget keeps lower-resolution fallback variant when available");

        // Case 4: Blu-ray ISO proxy URL is NEVER adopted
        TvSeekFramePreview.PreviewVariant isoBlocked =
                TvSeekFramePreview.resolvePlaybackTarget(
                        "https://cdn.example/film/movie.mkv",
                        rawHeaders,
                        "http://127.0.0.1:18345/bluray/lease1/00001.m2ts",
                        emptyHeaders,
                        null,
                        0);
        check(
                "https://cdn.example/film/movie.mkv".equals(isoBlocked.url),
                "resolvePlaybackTarget never adopts Blu-ray ISO proxy URL");

        // Case 5: Cross-origin preparedPlayUrl with empty preparedHeaders NEVER leaks raw Cookie
        TvSeekFramePreview.PreviewVariant crossOrigin =
                TvSeekFramePreview.resolvePlaybackTarget(
                        "https://origin-a.example/video.mkv",
                        rawHeaders,
                        "https://origin-b.example/video.mkv",
                        emptyHeaders,
                        null,
                        0);
        check(
                "https://origin-b.example/video.mkv".equals(crossOrigin.url)
                        && crossOrigin.headers.isEmpty(),
                "resolvePlaybackTarget strips origin-bound rawHeaders when crossing origins");

        // Case 6: Redirect SSRF & cross-origin credential stripping helpers
        URL extOrigin = new URL("https://cdn.example/movie.mkv");
        URL extOther = new URL("https://cdn2.example/movie.mkv");
        URL loopbackTarget = new URL("http://127.0.0.1:9978/proxy");
        check(
                !TvPreviewRangeFile.isSafeRedirectTarget(extOrigin, loopbackTarget)
                        && TvPreviewRangeFile.isSafeRedirectTarget(extOrigin, extOther)
                        && TvPreviewRangeFile.isSafeRedirectTarget(loopbackTarget, loopbackTarget),
                "TvPreviewRangeFile.isSafeRedirectTarget blocks external->loopback SSRF redirects");
        Map<String, String> creds = new java.util.LinkedHashMap<>();
        creds.put("Cookie", "sid=secret");
        creds.put("Authorization", "Bearer tok");
        creds.put("X-Emby-Token", "emby123");
        creds.put("User-Agent", "MarcoTV/1.0");
        Map<String, String> crossClean =
                TvPreviewRangeFile.sanitizeHeadersForTarget(extOther, creds, true, false);
        check(
                !crossClean.containsKey("Cookie")
                        && !crossClean.containsKey("Authorization")
                        && !crossClean.containsKey("X-Emby-Token")
                        && "MarcoTV/1.0".equals(crossClean.get("User-Agent")),
                "sanitizeHeadersForTarget strips Cookie/Authorization/X-Emby-Token on cross-origin redirect");
    }

    private static void checkFfmpegHelpers() {
        check(
                !TvFfmpegFrameExtractor.isAvailable(),
                "TvFfmpegFrameExtractor reports unavailable cleanly on host JVM without Android .so");
        check(
                TvFfmpegFrameExtractor.normalizeRotation(0) == 0
                        && TvFfmpegFrameExtractor.normalizeRotation(90) == 90
                        && TvFfmpegFrameExtractor.normalizeRotation(-90) == 270
                        && TvFfmpegFrameExtractor.normalizeRotation(180) == 180
                        && TvFfmpegFrameExtractor.normalizeRotation(450) == 90,
                "TvFfmpegFrameExtractor normalizes display matrix rotations accurately");
        check(
                TvFfmpegFrameExtractor.rgb565BufferBytes(256, 144) == 73728
                        && TvFfmpegFrameExtractor.rgb565BufferBytes(0, 144) == 0
                        && TvFfmpegFrameExtractor.rgb565BufferBytes(4096, 4096) == 0,
                "TvFfmpegFrameExtractor bounds RGB565 thumbnail output buffer size safely");
        check(
                TvFfmpegFrameExtractor.decodeMemory(new byte[32], 0, 32, 256, 144) == null,
                "TvFfmpegFrameExtractor.decodeMemory returns null harmlessly when native unavailable");
    }

    private static void checkActiveCallBudgetAndHeaderPinning() throws Exception {
        // Verify Pages pins block 0, block 1 (2nd header block), and final 2 EOF blocks across 30
        // evictions
        TvPreviewRangeFile.Pages pages = new TvPreviewRangeFile.Pages("http://127.0.0.1/4k.mkv");
        int blk = 256 * 1024;
        pages.length = 40L * blk;
        byte[] b0 = new byte[] {1};
        byte[] b1 = new byte[] {2};
        byte[] bTailPrev = new byte[] {38};
        byte[] bTailLast = new byte[] {39};
        pages.put(0L, b0, blk, true);
        pages.put(blk, b1, blk, true);
        pages.put(38L * blk, bTailPrev, blk, true);
        pages.put(39L * blk, bTailLast, blk, true);
        for (int i = 2; i < 36; i++) {
            pages.put((long) i * blk, new byte[] {(byte) i}, blk, true);
        }
        check(
                pages.get(0L) == b0
                        && pages.get(blk) == b1
                        && pages.get(38L * blk) == bTailPrev
                        && pages.get(39L * blk) == bTailLast,
                "TvPreviewRangeFile.Pages pins header blocks 0 & 1 plus last 2 EOF Cues blocks across evictions");

        // Verify activeCallBudget cancels an in-flight read WITHOUT poisoning persistent warmBudget
        byte[] fixture = new byte[1024 * 1024];
        for (int i = 0; i < fixture.length; i++) fixture[i] = (byte) (i & 0xFF);
        AtomicInteger hits = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/movie.mkv",
                ex -> {
                    try {
                        String range = ex.getRequestHeaders().getFirst("Range");
                        String[] bounds = range.substring(6).split("-");
                        int start = Integer.parseInt(bounds[0]);
                        int last = Math.min(fixture.length - 1, Integer.parseInt(bounds[1]));
                        hits.incrementAndGet();
                        ex.getResponseHeaders()
                                .add(
                                        "Content-Range",
                                        "bytes " + start + "-" + last + "/" + fixture.length);
                        ex.sendResponseHeaders(206, last - start + 1);
                        ex.getResponseBody().write(fixture, start, last - start + 1);
                    } finally {
                        ex.close();
                    }
                });
        server.start();
        try {
            URL url = new URL("http://127.0.0.1:" + server.getAddress().getPort() + "/movie.mkv");
            TvPreviewRangeFile.Budget warmBudget =
                    TvPreviewRangeFile.Budget.forPlayback(
                            null, false, Collections.emptyMap(), null);
            try (TvPreviewRangeFile file = new TvPreviewRangeFile(url, warmBudget)) {
                check(file.size() == fixture.length, "warm TvPreviewRangeFile probes size cleanly");
                TvPreviewRangeFile.Budget callA =
                        TvPreviewRangeFile.Budget.forPlayback(
                                null, false, Collections.emptyMap(), null);
                callA.cancel();
                file.setActiveCallBudget(callA);
                boolean aborted = false;
                try {
                    file.read(512 * 1024, new byte[16], 0, 16);
                } catch (IOException expected) {
                    aborted = true;
                } finally {
                    file.setActiveCallBudget(null);
                }
                check(
                        aborted && !warmBudget.cancelled(),
                        "cancelled activeCallBudget aborts read without poisoning warmBudget");

                TvPreviewRangeFile.Budget callB =
                        TvPreviewRangeFile.Budget.forPlayback(
                                null, false, Collections.emptyMap(), null);
                file.setActiveCallBudget(callB);
                try {
                    byte[] out = new byte[16];
                    int n = file.read(512 * 1024, out, 0, 16);
                    check(
                            n == 16 && (out[0] & 0xFF) == 0,
                            "subsequent callBudget reads cleanly on same warm TvPreviewRangeFile");
                } finally {
                    file.setActiveCallBudget(null);
                }
            }
        } finally {
            server.stop(0);
        }
    }

    private static void checkMidFileOneRttAlignmentAndTailPinning() throws Exception {
        final int blk = 512 * 1024;
        byte[] fixture = new byte[6 * blk]; // 3 MiB = 6 blocks of 512 KiB
        for (int i = 0; i < fixture.length; i++) fixture[i] = (byte) ((i * 31) & 0xFF);
        java.util.List<Long> requestedStarts =
                java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/align.mkv",
                ex -> {
                    try {
                        String range = ex.getRequestHeaders().getFirst("Range");
                        String[] bounds = range.substring(6).split("-");
                        int start = Integer.parseInt(bounds[0]);
                        int last = Math.min(fixture.length - 1, Integer.parseInt(bounds[1]));
                        requestedStarts.add((long) start);
                        ex.getResponseHeaders()
                                .add(
                                        "Content-Range",
                                        "bytes " + start + "-" + last + "/" + fixture.length);
                        ex.sendResponseHeaders(206, last - start + 1);
                        ex.getResponseBody().write(fixture, start, last - start + 1);
                    } finally {
                        ex.close();
                    }
                });
        server.start();
        try {
            URL url = new URL("http://127.0.0.1:" + server.getAddress().getPort() + "/align.mkv");
            TvPreviewRangeFile.Budget b =
                    TvPreviewRangeFile.Budget.forPlayback(
                            null, false, Collections.emptyMap(), null);
            try (TvPreviewRangeFile file = new TvPreviewRangeFile(url, b)) {
                check(file.size() == fixture.length, "alignment fixture probes 3 MiB cleanly");
                requestedStarts.clear();
                // Mid-file seek at block 2 + 400 KiB (only 112 KiB left in block 2):
                // Reading 256 KiB across the 1536 KiB block boundary must complete in 1 single HTTP
                // RTT!
                long midPos = 2L * blk + 400L * 1024L;
                byte[] buf = new byte[256 * 1024];
                int got = 0;
                while (got < buf.length) {
                    int n = file.read(midPos + got, buf, got, buf.length - got);
                    if (n <= 0) break;
                    got += n;
                }
                long expected64kStart = (midPos / (64L * 1024L)) * (64L * 1024L);
                check(
                        got == buf.length
                                && requestedStarts.size() == 1
                                && requestedStarts.get(0) == expected64kStart
                                && buf[0] == fixture[(int) midPos]
                                && buf[buf.length - 1] == fixture[(int) midPos + buf.length - 1],
                        "mid-file unaligned 4K IDR read across 512 KiB block boundary finishes in 1 single 64 KiB-aligned HTTP RTT");

                // EOF Cues read near tail of final block must stay 512 KiB-aligned so tailFirst
                // pins it!
                requestedStarts.clear();
                long tailPos = 5L * blk + 450L * 1024L;
                byte[] tailOut = new byte[32];
                int tn = file.read(tailPos, tailOut, 0, tailOut.length);
                check(
                        tn == 32
                                && requestedStarts.size() == 1
                                && requestedStarts.get(0) == 5L * blk,
                        "EOF Cues read preserves 512 KiB alignment so tail block pins cleanly");
            }
        } finally {
            server.stop(0);
        }
    }

    private static void checkSourceAndNativeContracts(Path root) throws Exception {
        String cSrc = readSrc(root, "android-tv/src/main/cpp/tv_preview_ffmpeg.c");
        String ffJava =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/TvFfmpegFrameExtractor.java");
        String anchorSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/TvSeekPreviewAnchor.java");
        String buildPy = readSrc(root, "android-tv/build_media3_video_jni.py");
        String prevSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/TvSeekFramePreview.java");
        String hlsSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/TvHlsFramePreview.java");
        String controlsSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/PlaybackControls.java");
        String controllerSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/PlaybackController.java");
        String mainActivitySrc =
                readSrc(root, "android-tv/src/main/java/com/pilipala/marcomovie/MainActivity.java");

        check(
                cSrc.contains("FF_THREAD_SLICE")
                        && cSrc.contains("AVDISCARD_NONKEY")
                        && cSrc.contains("AVDISCARD_NONREF")
                        && cSrc.contains("AV_PIX_FMT_RGB565LE")
                        && cSrc.contains("AVFMT_FLAG_CUSTOM_IO")
                        && cSrc.contains("avio_context_free")
                        && cSrc.contains("avformat_close_input")
                        && cSrc.contains("strstr(codec->name, \"mediacodec\")")
                        && cSrc.contains("EXPECTED_AVFORMAT_MAJOR 61")
                        && cSrc.contains("mem_interrupt_cb")
                        && cSrc.contains("first_seek_done")
                        && !cSrc.contains("av_log_set_level"),
                "tv_preview_ffmpeg.c enforces FFmpeg 7.1 ABI, pure-CPU slice decode, RGB565LE output, eager Cues init, cancelable memory decode, and zero global av_log side-effects");
        check(
                ffJava.contains("System.loadLibrary(\"swresample\")")
                        && ffJava.indexOf("loadLibrary(\"swresample\")")
                                < ffJava.indexOf("loadLibrary(\"avcodec\")"),
                "TvFfmpegFrameExtractor preloads libswresample.so before libavcodec.so for Android 6-7 linker safety");
        check(
                anchorSrc.contains("boolean imageVisible = image.getVisibility() != View.GONE;")
                        && prevSrc.contains("shown >= 0 && shown == wanted && commit.drew(now)")
                        && controlsSrc.contains("if (BlurayIsoProxy.isBlurayProxyUrl(playUrl))"),
                "TvSeekPreviewAnchor permits time-only pill layout, dispatchDraw gates commit.drew on exact target, and PlaybackControls closes preview on Blu-ray ISO");
        check(
                buildPy.contains("ffmpeg-7.1.1.tar.xz")
                        && buildPy.contains("libmarco_preview_ffmpeg.so")
                        && buildPy.contains("libavformat.so")
                        && buildPy.contains("libswscale.so"),
                "build_media3_video_jni.py pins FFmpeg 7.1.1 headers and builds libmarco_preview_ffmpeg.so");
        check(
                prevSrc.contains("TvFfmpegFrameExtractor.openRangeFile")
                        && prevSrc.contains("onPlaybackPrepared()")
                        && prevSrc.contains("shouldDispatchExtraction(")
                        && prevSrc.contains("resolvePlaybackTarget("),
                "TvSeekFramePreview integrates native FFmpeg primary extractor, deferred pre-warm, and commit-window dispatch fix");
        check(
                hlsSrc.contains("TvFfmpegFrameExtractor.decodeMemory(")
                        && hlsSrc.contains("PLAYBACK_FAST_PREFIX")
                        && hlsSrc.contains("PLAYBACK_MAX_PREFIX"),
                "TvHlsFramePreview uses native FFmpeg memory decoder with adaptive 512 KiB -> 1.5 MiB prefix");
        check(
                controlsSrc.contains("void onPreparedPlayUrl(")
                        && controlsSrc.contains("seekFramePreview.onPlaybackPrepared()")
                        && controlsSrc.contains("seekFramePreview.setMainPlaybackBuffering(")
                        && controlsSrc.contains(
                                "seekFramePreview.onPlaybackProgress(actualPosition, duration)")
                        && controllerSrc.contains("a.playbackControls.onPreparedPlayUrl(")
                        && mainActivitySrc.contains("isCommittedSeekContinuationKey(")
                        && prevSrc.contains("pickNextBackgroundSampleKey(")
                        && prevSrc.contains("findNearestCachedKey(")
                        && prevSrc.contains("resumeFromCommit(")
                        && prevSrc.contains("bgSamplePending"),
                "PlaybackController/Controls/MainActivity/TvSeekFramePreview wire preparedPlayUrl, background playhead pre-sampling, buffering pause, and non-blanking rapid seek continuation");
    }
}
