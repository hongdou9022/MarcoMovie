// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.SharedPreferences;
import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.common.DrmInitData;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Pure-JVM regression & adversarial verification for Android TV netdisk MKV playback across
 * ExoPlayer (Media3), MPV, LocalProxy legacy chunk chaining, MediaDiskCache cloud acceleration,
 * Web Remote Console engine mapping, and diagnostic log hygiene.
 */
public final class TvNetdiskMkvPlaybackChecks {
    private static int passed = 0;

    private static void check(boolean cond, String label) {
        if (!cond) throw new AssertionError("FAILED: " + label);
        passed++;
        System.out.println("PASS: " + label);
    }

    private static byte expectedByteAt(long offset) {
        return (byte) ((offset * 37L + 19L) & 0xFF);
    }

    private static byte[] generateSlice(long start, int len) {
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) {
            out[i] = expectedByteAt(start + i);
        }
        return out;
    }

    private static long[] parseRangeParam(Map<String, String> params) {
        String raw = params.get("range");
        if (raw == null) raw = params.get("Range");
        if (raw == null || !raw.startsWith("bytes=")) return new long[] {0L, -1L};
        String spec = raw.substring("bytes=".length()).trim();
        int dash = spec.indexOf('-');
        if (dash < 0) return new long[] {0L, -1L};
        long start = Long.parseLong(spec.substring(0, dash).trim());
        String endStr = spec.substring(dash + 1).trim();
        long end = endStr.isEmpty() ? -1L : Long.parseLong(endStr);
        return new long[] {start, end};
    }

    private static final class HttpReply {
        final int status;
        final byte[] body;

        HttpReply(int status, byte[] body) {
            this.status = status;
            this.body = body;
        }
    }

    private static HttpReply readHttpReply(InputStream in) throws Exception {
        ByteArrayOutputStream headBuf = new ByteArrayOutputStream();
        int prev = -1, cur;
        int crlfState = 0;
        while ((cur = in.read()) != -1) {
            headBuf.write(cur);
            if ((crlfState == 0 || crlfState == 2) && cur == '\r') {
                crlfState++;
            } else if ((crlfState == 1 || crlfState == 3) && cur == '\n') {
                crlfState++;
                if (crlfState == 4) break;
            } else {
                crlfState = cur == '\r' ? 1 : 0;
            }
            prev = cur;
        }
        String head = new String(headBuf.toByteArray(), StandardCharsets.ISO_8859_1);
        String[] lines = head.split("\r\n");
        int status = 0;
        if (lines.length > 0) {
            String[] parts = lines[0].split(" ");
            if (parts.length >= 2) status = Integer.parseInt(parts[1].trim());
        }
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        byte[] buf = new byte[16 * 1024];
        int n;
        while ((n = in.read(buf)) != -1) {
            body.write(buf, 0, n);
        }
        return new HttpReply(status, body.toByteArray());
    }

    private static void testMpvLoopbackHeaderSanitizationAndLiveProxy() throws Exception {
        Map<String, String> raw = new LinkedHashMap<>();
        raw.put("Origin", "https://pan.quark.cn");
        raw.put("Host", "dl-pc.quark.cn");
        raw.put("Referer", "https://pan.quark.cn/");
        raw.put("Cookie", "__pus=abc; __puus=def");
        raw.put("Accept-Encoding", "gzip, deflate");
        raw.put("Range", "bytes=0-100");
        raw.put("Connection", "keep-alive");
        raw.put("Transfer-Encoding", "chunked");

        Uri proxyUri = Uri.parse("http://127.0.0.1:9978/proxy?do=quark&id=42");
        MpvPlayer.PreparedHttpHeaders prep =
                MpvPlayer.prepareHttpHeaders(proxyUri, proxyUri.toString(), raw, "MarcoMovie/0.7");

        boolean hasRawOrigin = false;
        boolean hasRawHost = false;
        boolean hasForbiddenHeader = false;
        boolean hasXMovieOrigin = false;
        boolean hasXMovieHost = false;
        boolean hasIdentity = false;
        boolean hasCookie = false;
        for (String field : prep.extraHeaderFields) {
            if (field.startsWith("Origin:")) hasRawOrigin = true;
            if (field.startsWith("Host:")) hasRawHost = true;
            if (field.startsWith("Range:")
                    || field.startsWith("Connection:")
                    || field.startsWith("Transfer-Encoding:")) hasForbiddenHeader = true;
            if ("X-Movie-Origin: https://pan.quark.cn".equals(field)) hasXMovieOrigin = true;
            if ("X-Movie-Host: dl-pc.quark.cn".equals(field)) hasXMovieHost = true;
            if ("Accept-Encoding: identity".equals(field)) hasIdentity = true;
            if ("Cookie: __pus=abc; __puus=def".equals(field)) hasCookie = true;
        }
        check(
                !hasRawOrigin
                        && !hasRawHost
                        && !hasForbiddenHeader
                        && hasXMovieOrigin
                        && hasXMovieHost
                        && hasIdentity
                        && hasCookie
                        && "https://pan.quark.cn/".equals(prep.referer)
                        && "MarcoMovie/0.7".equals(prep.userAgent),
                "MpvPlayer.prepareHttpHeaders rewrites loopback Origin/Host, strips Range/hop-by-hop"
                        + " headers, and sets Accept-Encoding: identity");

        // Direct Baidu URL without explicit UA receives Baidu netdisk fallback UA and clears
        // referer
        Uri baiduUri = Uri.parse("https://yqall02.baidupcs.com/file/demo.mkv");
        MpvPlayer.PreparedHttpHeaders baiduPrep =
                MpvPlayer.prepareHttpHeaders(
                        baiduUri, baiduUri.toString(), Collections.emptyMap(), "MarcoMovie/0.7");
        check(
                TvCloudShareResolver.BAIDU_UA.equals(baiduPrep.userAgent)
                        && baiduPrep.referer.isEmpty(),
                "MpvPlayer.prepareHttpHeaders supplies Baidu fallback UA and empty referer");

        // Live TCP LocalProxy proof: raw Origin -> 403 Forbidden; MpvPlayer sanitized headers ->
        // 1. Live LocalProxy test: raw Origin -> 403; MpvPlayer.prepareHttpHeaders -> 206 OK
        final AtomicReference<String> seenOrigin = new AtomicReference<>("");
        final AtomicReference<String> seenLowerOriginInHashMap = new AtomicReference<>("");
        final byte[] payload = generateSlice(0L, 4096);
        try (LocalProxy proxy =
                new LocalProxy(
                        null,
                        new Cms.Config(),
                        params -> new Object[] {404, "text/plain", "unused"},
                        (app, cfg, params) -> {
                            HashMap<String, String> copy = new HashMap<>(params);
                            seenLowerOriginInHashMap.set(
                                    copy.get("origin") == null ? "" : copy.get("origin"));
                            String o = params.get("origin");
                            seenOrigin.set(o == null ? "" : o);
                            Map<String, String> h = new LinkedHashMap<>();
                            h.put("Content-Range", "bytes 0-4095/4096");
                            return new Object[] {206, "video/x-matroska", payload, h};
                        })) {
            Uri liveUri =
                    Uri.parse(LocalProxy.rewrite("http://127.0.0.1:9978/proxy?do=quark&id=99"));
            int port = ProxyAddress.port;
            String pathAndQuery = liveUri.getPath() + "?" + liveUri.getQuery();

            // 1. Raw Origin header (old MPV bug) -> 403 Forbidden
            try (Socket rawSock = new Socket("127.0.0.1", port)) {
                rawSock.setSoTimeout(5000);
                OutputStream out = rawSock.getOutputStream();
                String req =
                        "GET "
                                + pathAndQuery
                                + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                + port
                                + "\r\nOrigin: https://pan.quark.cn\r\nConnection: close\r\n\r\n";
                out.write(req.getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
                HttpReply reply = readHttpReply(rawSock.getInputStream());
                check(
                        reply.status == 403,
                        "LocalProxy rejects unsanitized loopback Origin with 403");
            }

            // 2. Sanitized headers from MpvPlayer.prepareHttpHeaders -> 206 + restored origin
            MpvPlayer.PreparedHttpHeaders livePrep =
                    MpvPlayer.prepareHttpHeaders(
                            liveUri, liveUri.toString(), raw, "MarcoMovie/0.7");
            try (Socket okSock = new Socket("127.0.0.1", port)) {
                okSock.setSoTimeout(5000);
                OutputStream out = okSock.getOutputStream();
                StringBuilder req =
                        new StringBuilder("GET ")
                                .append(pathAndQuery)
                                .append(" HTTP/1.1\r\nHost: 127.0.0.1:")
                                .append(port)
                                .append("\r\nUser-Agent: ")
                                .append(livePrep.userAgent)
                                .append("\r\nRange: bytes=0-\r\nConnection: close\r\n");
                for (String field : livePrep.extraHeaderFields) {
                    req.append(field).append("\r\n");
                }
                req.append("\r\n");
                out.write(req.toString().getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
                HttpReply reply = readHttpReply(okSock.getInputStream());
                check(
                        reply.status == 206
                                && reply.body.length == payload.length
                                && "https://pan.quark.cn".equals(seenOrigin.get())
                                && "https://pan.quark.cn".equals(seenLowerOriginInHashMap.get()),
                        "LocalProxy accepts MpvPlayer sanitized loopback headers and restores"
                                + " lowercase upstream origin for HashMap spiders");
            }
        }
    }

    private static void testMpvBufferingStallGuardAndNetworkOptions() throws Exception {
        // Slow network buffering (pausedForCache=true) MUST NOT downgrade hwdec or trigger fallback
        check(
                MpvPlayer.evaluatePlaybackStallAction(
                                        true,
                                        true,
                                        true,
                                        false,
                                        false,
                                        false,
                                        true,
                                        true,
                                        false,
                                        false,
                                        true,
                                        0,
                                        60_000L,
                                        "mediacodec,mediacodec-copy",
                                        false)
                                == MpvPlayer.StallRecoveryAction.NONE
                        && MpvPlayer.evaluatePlaybackStallAction(
                                        true,
                                        true,
                                        true,
                                        false,
                                        false,
                                        false,
                                        true,
                                        true,
                                        false,
                                        false,
                                        true,
                                        1,
                                        60_000L,
                                        "mediacodec-copy",
                                        false)
                                == MpvPlayer.StallRecoveryAction.NONE
                        && MpvPlayer.evaluatePlaybackStallAction(
                                        true, true, true, false, false, false, true, true, false,
                                        false, true, 2, 60_000L, "no", false)
                                == MpvPlayer.StallRecoveryAction.NONE,
                "MPV stall recovery never downgrades hwdec or blacklists codecs during network"
                        + " buffering (pausedForCache=true)");

        // Explicit direct mediacodec/EGL failure STILL triggers immediate Stage 1 downgrade
        check(
                MpvPlayer.evaluatePlaybackStallAction(
                                true,
                                true,
                                true,
                                false,
                                false,
                                false,
                                true,
                                true,
                                false,
                                true,
                                true,
                                0,
                                500L,
                                "mediacodec",
                                false)
                        == MpvPlayer.StallRecoveryAction.DOWNGRADE_TO_MEDIACODEC_COPY,
                "MPV explicit hwdec direct failure still fast-tracks mediacodec-copy recovery");

        check(
                MpvPlayer.VOD_STREAM_LAVF_OPTIONS.contains("reconnect=1")
                        && MpvPlayer.VOD_STREAM_LAVF_OPTIONS.contains("reconnect_streamed=1")
                        && MpvPlayer.VOD_STREAM_LAVF_OPTIONS.contains(
                                "reconnect_on_network_error=1")
                        && MpvPlayer.VOD_STREAM_LAVF_OPTIONS.contains(
                                "reconnect_on_http_error=429,500,502,503,504")
                        && MpvPlayer.VOD_STREAM_LAVF_OPTIONS.contains(
                                "reconnect_delay_total_max=15")
                        && "40".equals(MpvPlayer.MPV_NETWORK_TIMEOUT_SECONDS)
                        && "3".equals(MpvPlayer.MPV_VOD_CACHE_PAUSE_WAIT_SECONDS)
                        && "1".equals(MpvPlayer.MPV_LIVE_CACHE_PAUSE_WAIT_SECONDS),
                "MPV enables FFmpeg network+HTTP reconnect, 40s network-timeout, and 3s VOD"
                        + " cushion");

        // P0 #1 regression: keep-open=no normal EOF must NEVER become onError(2001)
        check(
                !MpvPlayer.shouldTreatEndFileAsStreamError(
                                true, false, false, false, 3_599_000L, 3_600_000L)
                        && !MpvPlayer.shouldTreatEndFileAsStreamError(
                                true, false, true, false, 120_000L, 3_600_000L)
                        && !MpvPlayer.shouldTreatEndFileAsStreamError(
                                true, true, false, false, 120_000L, 3_600_000L)
                        && MpvPlayer.shouldTreatEndFileAsStreamError(
                                true, false, false, false, 120_000L, 3_600_000L)
                        && MpvPlayer.shouldTreatEndFileAsStreamError(
                                true, false, false, true, 3_599_000L, 3_600_000L)
                        && MpvPlayer.shouldTreatEndFileAsStreamError(
                                true, false, false, false, 45_000L, 0L)
                        && !MpvPlayer.shouldTreatEndFileAsStreamError(
                                false, false, false, false, 0L, 3_600_000L),
                "MPV handleEndFile distinguishes normal keep-open=no completion from mid-stream"
                        + " drops");

        // Header CRLF stripping hardening
        Map<String, String> dirtyHeaders = new LinkedHashMap<>();
        dirtyHeaders.put("User-Agent", "TestUA\r\nInjected: bad");
        dirtyHeaders.put("Cookie", "a=1\nb=2");
        MpvPlayer.PreparedHttpHeaders cleaned =
                MpvPlayer.prepareHttpHeaders(
                        Uri.parse("https://media.example/a.mkv"),
                        "https://media.example/a.mkv",
                        dirtyHeaders,
                        "DefaultUA");
        check(
                !cleaned.userAgent.contains("\r")
                        && !cleaned.userAgent.contains("\n")
                        && cleaned.extraHeaderFields.contains("Cookie: a=1b=2")
                        && !cleaned.extraHeaderFields.toString().contains("\n")
                        && !cleaned.extraHeaderFields.toString().contains("\r"),
                "MpvPlayer.prepareHttpHeaders strips CR/LF from header names and values");
    }

    private static void testLocalProxyLegacyChainChunksRetryAndPrefetch() throws Exception {
        // 1. Transient chunk errors (503, IOException, empty body) + case-sensitive HashMap copy
        final long fileSize = 1024L * 1024L;
        final int chunkSize = 256 * 1024;
        final AtomicInteger chunk1Attempts = new AtomicInteger(0);
        final AtomicInteger chunk2Attempts = new AtomicInteger(0);
        final AtomicInteger chunk3Attempts = new AtomicInteger(0);
        final AtomicInteger lowercaseRangeSeen = new AtomicInteger(0);

        LocalProxy.SourceResolver flakySpider =
                (app, cfg, params) -> {
                    // Simulate spiders copying params into a case-sensitive HashMap and reading
                    // lowercase "range".
                    HashMap<String, String> copied = new HashMap<>(params);
                    String lowerRange = copied.get("range");
                    if (lowerRange != null && lowerRange.startsWith("bytes=")) {
                        lowercaseRangeSeen.incrementAndGet();
                    }
                    long[] reqRange = parseRangeParam(copied);
                    long start = reqRange[0];
                    int idx = (int) (start / chunkSize);
                    if (idx == 1 && chunk1Attempts.incrementAndGet() == 1) {
                        return new Object[] {503, "text/plain", new byte[0]};
                    }
                    if (idx == 2 && chunk2Attempts.incrementAndGet() == 1) {
                        throw new java.io.IOException("transient upstream reset");
                    }
                    if (idx == 3 && chunk3Attempts.incrementAndGet() == 1) {
                        Map<String, String> h = new LinkedHashMap<>();
                        h.put(
                                "Content-Range",
                                "bytes " + start + "-" + (start + chunkSize - 1L) + "/" + fileSize);
                        return new Object[] {
                            206, "video/x-matroska", new ByteArrayInputStream(new byte[0]), h
                        };
                    }
                    int len = (int) Math.min((long) chunkSize, fileSize - start);
                    Map<String, String> h = new LinkedHashMap<>();
                    h.put(
                            "Content-Range",
                            "bytes " + start + "-" + (start + len - 1L) + "/" + fileSize);
                    return new Object[] {206, "video/x-matroska", generateSlice(start, len), h};
                };

        try (LocalProxy proxy =
                new LocalProxy(
                        null,
                        new Cms.Config(),
                        params -> new Object[] {404, "text/plain", "unused"},
                        flakySpider)) {
            Uri uri = Uri.parse(LocalProxy.rewrite("http://127.0.0.1:9978/proxy?do=baidu&id=11"));
            int port = ProxyAddress.port;
            String pathAndQuery = uri.getPath() + "?" + uri.getQuery();
            try (Socket raw = new Socket("127.0.0.1", port)) {
                raw.setSoTimeout(10_000);
                OutputStream out = raw.getOutputStream();
                String req =
                        "GET "
                                + pathAndQuery
                                + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                + port
                                + "\r\nRange: bytes=0-\r\nConnection: close\r\n\r\n";
                out.write(req.getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
                HttpReply reply = readHttpReply(raw.getInputStream());
                boolean exact = reply.body.length == fileSize;
                for (int i = 0; exact && i < reply.body.length; i++) {
                    if (reply.body[i] != expectedByteAt(i)) exact = false;
                }
                check(
                        reply.status == 206
                                && exact
                                && chunk1Attempts.get() == 2
                                && chunk2Attempts.get() == 2
                                && chunk3Attempts.get() == 2
                                && lowercaseRangeSeen.get() >= 7,
                        "LocalProxy legacy chainChunks recovers transient 503/IOException/empty"
                                + " chunks and propagates lowercase range key");
            }
        }

        // 2. Small-slice Quark/UC prefetch eligibility + live 2-lane overlap for MPV clients
        long bigTotal = 512L * 1024L * 1024L;
        check(
                LocalProxy.shouldPrefetchLegacyChainChunks(
                                "quark", new long[] {0L, 256L * 1024L - 1L, bigTotal})
                        && LocalProxy.shouldPrefetchLegacyChainChunks(
                                "uc", new long[] {0L, 256L * 1024L - 1L, bigTotal})
                        && !LocalProxy.shouldPrefetchLegacyChainChunks(
                                "baidu", new long[] {0L, 256L * 1024L - 1L, bigTotal})
                        && !LocalProxy.shouldPrefetchLegacyChainChunks(
                                "quark", new long[] {0L, 256L * 1024L - 1L, 1024L * 1024L}),
                "LocalProxy enables 2-lane legacy prefetch only for large small-slice Quark/UC"
                        + " streams");

        final int sliceBytes = 256 * 1024;
        final AtomicInteger inflight = new AtomicInteger(0);
        final AtomicInteger peakInflight = new AtomicInteger(0);
        LocalProxy.SourceResolver quarkSmallSliceSpider =
                (app, cfg, params) -> {
                    int now = inflight.incrementAndGet();
                    peakInflight.accumulateAndGet(now, Math::max);
                    try {
                        long[] reqRange = parseRangeParam(params);
                        long start = reqRange[0];
                        if (start > 0L) {
                            Thread.sleep(60L);
                        }
                        int len = (int) Math.min((long) sliceBytes, bigTotal - start);
                        if (reqRange[1] >= start) {
                            len = (int) Math.min((long) len, (reqRange[1] - start) + 1L);
                        }
                        Map<String, String> h = new LinkedHashMap<>();
                        h.put(
                                "Content-Range",
                                "bytes " + start + "-" + (start + len - 1L) + "/" + bigTotal);
                        h.put("ETag", "\"quark-mkv-v1\"");
                        return new Object[] {206, "video/x-matroska", generateSlice(start, len), h};
                    } finally {
                        inflight.decrementAndGet();
                    }
                };
        try (LocalProxy proxy =
                new LocalProxy(
                        null,
                        new Cms.Config(),
                        params -> new Object[] {404, "text/plain", "unused"},
                        quarkSmallSliceSpider)) {
            Uri uri = Uri.parse(LocalProxy.rewrite("http://127.0.0.1:9978/proxy?do=quark&id=77"));
            int port = ProxyAddress.port;
            String pathAndQuery = uri.getPath() + "?" + uri.getQuery();
            try (Socket raw = new Socket("127.0.0.1", port)) {
                raw.setSoTimeout(10_000);
                OutputStream out = raw.getOutputStream();
                String req =
                        "GET "
                                + pathAndQuery
                                + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                + port
                                + "\r\nRange: bytes=0-1048575\r\nConnection: close\r\n\r\n";
                out.write(req.getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
                HttpReply reply = readHttpReply(raw.getInputStream());
                boolean exact = reply.body.length == 1024 * 1024;
                for (int i = 0; exact && i < reply.body.length; i++) {
                    if (reply.body[i] != expectedByteAt(i)) exact = false;
                }
                check(
                        reply.status == 206 && exact && peakInflight.get() >= 2,
                        "LocalProxy legacy chainChunks overlaps 2 parallel lanes on large"
                                + " small-slice Quark MKV streams");
            }
        }
    }

    private static void testExoNetdiskMkvParityAndAudioFallback() {
        okhttp3.OkHttpClient mediaHttp = MoviePlayer.mediaHttpClient();
        check(
                mediaHttp.connectTimeoutMillis() >= 20_000
                        && mediaHttp.readTimeoutMillis() >= 45_000,
                "ExoPlayer mediaHttpClient shares resilient 20s connect / 45s read timeouts");

        Uri proxyUri = Uri.parse("http://127.0.0.1:9978/proxy?do=quark&id=1");
        Uri kcacheUri = Uri.parse("http://127.0.0.1:9978/kcache/abcdef0123456789");
        Uri guardLoopUri = Uri.parse("http://127.0.0.1:6677/proxy/play/demo.mkv");
        Uri quarkDirect = Uri.parse("https://dl-pc.quark.cn/movie.mkv");
        Uri ucDirect = Uri.parse("https://dl.ucweb.com/movie.mkv");
        Uri baiduDirect = Uri.parse("https://yqall02.baidupcs.com/file/movie.mkv");
        Uri lanEmby = Uri.parse("http://nas.example:8096/Items/1/Download.mkv");

        check(
                !MoviePlayer.shouldUseLargeChunkDirectMovie(false, false, proxyUri, null, true)
                        && !MoviePlayer.shouldUseLargeChunkDirectMovie(
                                false, false, kcacheUri, null, true)
                        && !MoviePlayer.shouldUseLargeChunkDirectMovie(
                                false, false, guardLoopUri, null, true)
                        && !MoviePlayer.shouldUseLargeChunkDirectMovie(
                                false, false, quarkDirect, null, true)
                        && !MoviePlayer.shouldUseLargeChunkDirectMovie(
                                false, false, ucDirect, null, true)
                        && !MoviePlayer.shouldUseLargeChunkDirectMovie(
                                false, false, baiduDirect, null, true)
                        && MoviePlayer.shouldUseLargeChunkDirectMovie(
                                false, false, lanEmby, null, true)
                        && !MoviePlayer.shouldUseLargeChunkDirectMovie(
                                true, false, lanEmby, null, true),
                "Exo avoids 2-4 MiB large-chunk loader stalls on cloud drives & loopback proxies"
                        + " while preserving direct LAN movie fast-path");

        check(
                !MoviePlayer.shouldEnableProgressiveVodReserve(false, false, proxyUri, null)
                        && !MoviePlayer.shouldEnableProgressiveVodReserve(
                                false, false, kcacheUri, null)
                        && !MoviePlayer.shouldEnableProgressiveVodReserve(
                                false, false, guardLoopUri, null)
                        && !MoviePlayer.shouldEnableProgressiveVodReserve(
                                false, false, quarkDirect, null)
                        && !MoviePlayer.shouldEnableProgressiveVodReserve(
                                false, false, ucDirect, null)
                        && !MoviePlayer.shouldEnableProgressiveVodReserve(
                                false, false, baiduDirect, null)
                        && MoviePlayer.shouldEnableProgressiveVodReserve(
                                false, false, lanEmby, null),
                "Exo disables heavy 2s/5s demanding-VOD rebuffer reserve on throttled cloud/proxy"
                        + " MKVs while keeping it for direct LAN movies");

        check(
                MoviePlayer.isCloudDriveOrLocalProxyContainer(
                                kcacheUri, kcacheUri.toString().toLowerCase())
                        && MoviePlayer.isCloudDriveOrLocalProxyContainer(
                                ucDirect, ucDirect.toString().toLowerCase())
                        && MoviePlayer.isCloudDriveOrLocalProxyContainer(
                                baiduDirect, baiduDirect.toString().toLowerCase()),
                "MoviePlayer recognizes /kcache/, ucweb.com, and baidupcs.com as progressive"
                        + " cloud/proxy containers without extra startup sniff");

        check(
                MoviePlayer.isAudioPlaybackError(5001, C.TRACK_TYPE_UNKNOWN)
                        && MoviePlayer.isAudioPlaybackError(5002, C.TRACK_TYPE_UNKNOWN)
                        && MoviePlayer.isAudioPlaybackError(4001, C.TRACK_TYPE_AUDIO)
                        && !MoviePlayer.isAudioPlaybackError(4001, C.TRACK_TYPE_VIDEO)
                        && PlaybackController.shouldUseAudioSoftwareFallback(
                                5001, C.TRACK_TYPE_UNKNOWN, false, false)
                        && !PlaybackController.shouldUseAudioSoftwareFallback(
                                5001, C.TRACK_TYPE_UNKNOWN, true, false)
                        && !PlaybackController.shouldUseAudioSoftwareFallback(
                                5001, C.TRACK_TYPE_AUDIO, false, true),
                "AudioTrack/audio decoder errors trigger hardware-video + FFmpeg-audio fallback"
                        + " once, including under explicit hardware decoder mode");

        check(
                "kcache".equals(MoviePlayer.classifyRouteForLog(kcacheUri))
                        && "proxy".equals(MoviePlayer.classifyRouteForLog(proxyUri))
                        && "cloud".equals(MoviePlayer.classifyRouteForLog(baiduDirect))
                        && "direct".equals(MoviePlayer.classifyRouteForLog(lanEmby))
                        && "local"
                                .equals(
                                        MoviePlayer.classifyRouteForLog(
                                                Uri.parse("file:///a.mkv"))),
                "MoviePlayer.classifyRouteForLog emits privacy-safe route tokens with no URLs");
    }

    private static void testCloudDiskCacheAndUaFallback() {
        check(
                MediaDiskCache.isCloudDriveUrl("https://dl-pc.quark.cn/a.mkv", null)
                        && MediaDiskCache.isCloudDriveUrl("https://drive.uc.cn/a.mkv", null)
                        && MediaDiskCache.isCloudDriveUrl("https://dl.ucweb.com/a.mkv", null)
                        && MediaDiskCache.isCloudDriveUrl(
                                "https://yqall02.baidupcs.com/file/a.mkv", null)
                        && MediaDiskCache.isCloudDriveUrl("https://pcs.baidu.com/rest/a.mkv", null)
                        && !MediaDiskCache.isCloudDriveUrl("https://cdn.example/a.mkv", null)
                        && MediaDiskCache.parallelLanesForUrl("https://dl-pc.quark.cn/a.mkv", null)
                                == MediaDiskCache.CLOUD_PARALLEL_LANES
                        && MediaDiskCache.parallelLanesForUrl("https://dl.ucweb.com/a.mkv", null)
                                == 3
                        && MediaDiskCache.parallelLanesForUrl(
                                        "https://yqall02.baidupcs.com/file/a.mkv", null)
                                == 2
                        && MediaDiskCache.parallelLanesForUrl("https://cdn.example/a.mkv", null)
                                == 1,
                "MediaDiskCache applies provider-tuned parallel lanes (Quark=6, UC=3, Baidu=2,"
                        + " other=1)");

        check(
                TvCloudShareResolver.BAIDU_UA.equals(
                                TvCloudShareResolver.defaultMediaUaForUrl(
                                        "https://yqall02.baidupcs.com/file/a.mkv"))
                        && TvCloudShareResolver.BAIDU_UA.equals(
                                TvCloudShareResolver.defaultMediaUaForUrl(
                                        "https://pcs.baidu.com/rest/2.0/pcs/file"))
                        && TvCloudShareResolver.QUARK_UA.equals(
                                TvCloudShareResolver.defaultMediaUaForUrl(
                                        "https://dl-pc.quark.cn/a.mkv"))
                        && TvCloudShareResolver.UC_UA.equals(
                                TvCloudShareResolver.defaultMediaUaForUrl(
                                        "https://dl.ucweb.com/a.mkv"))
                        && TvCloudShareResolver.defaultMediaUaForUrl("https://media.example/a.mkv")
                                .isEmpty(),
                "TvCloudShareResolver resolves Quark/UC/Baidu fallback UAs cleanly");
    }

    private static void testRemoteConsoleEngineMappingAndDiagnosticLogHygiene() throws Exception {
        String htmlSrc =
                new String(
                        Files.readAllBytes(
                                Paths.get(
                                        "android-tv/src/main/java/com/pilipala/marcomovie/"
                                                + "TvRemoteConsoleHtml.java")),
                        StandardCharsets.UTF_8);
        check(
                htmlSrc.contains(
                                "['player_engine','播放器内核','sel',[[0,'Exo (Media3)'],[3,'MPV'],"
                                        + "[2,'IJK 兼容'],[1,'系统播放器']]]")
                        && htmlSrc.contains(
                                "['video_output','视频渲染','sel',[[0,'SurfaceView (默认)'],"
                                        + "[1,'TextureView']]]")
                        && htmlSrc.contains(
                                "['loudness_boost','音量增益','sel',[[0,'标准'],[4,'+4dB'],"
                                        + "[8,'+8dB'],[12,'+12dB']]]")
                        && htmlSrc.contains(
                                "['tv_mpv_passthrough','HDMI 音频源码直通（Exo / MPV）','bool']")
                        && !htmlSrc.contains("[1,'ExoPlayer']"),
                "TvRemoteConsoleHtml matches Prefs for player_engine, video_output,"
                        + " loudness_boost, and HDMI passthrough");

        String[] internalTvPrefs = {
            "tv_nas_workspace",
            "tv_home_sections_v1",
            "tv_artwork_credentials",
            "tv_cache_policy",
            "tv_netdisk_order_v1",
            "tv_tmdb_artwork",
            "fnos.accounts",
            "marco_remote_v1",
            "marco_onboarding_local",
            "marco_remote_notice",
            "movie_secure_credentials",
            "pan_search_hub",
            "private-lock",
            "live_channel_order",
            "live_state",
            "local_drive_library",
            "startup_boot_guard_v1",
            "updates"
        };
        for (String pref : internalTvPrefs) {
            check(
                    NetdiskCookieSync.isExcludedAppPrefName(pref)
                            && NetdiskCookieSync.isExcludedAppPrefName(pref + ".xml"),
                    "NetdiskCookieSync excludes internal TV pref from plugin observation: " + pref);
        }
        check(
                !NetdiskCookieSync.isExcludedAppPrefName("com.pilipala.marcomovie_preferences.xml")
                        && !NetdiskCookieSync.isExcludedAppPrefName("NewWexFnw_preferences")
                        && !NetdiskCookieSync.isExcludedAppPrefName("AiWex_preferences")
                        && !NetdiskCookieSync.isExcludedAppPrefName("custom_spider_cookie_prefs"),
                "NetdiskCookieSync still observes real third-party spider SharedPreferences");
    }

    private static final class InMemoryPrefs implements SharedPreferences {
        final Map<String, Object> map = new LinkedHashMap<>();

        @Override
        public Map<String, ?> getAll() {
            return new LinkedHashMap<>(map);
        }

        @Override
        public String getString(String key, String defValue) {
            Object v = map.get(key);
            return v instanceof String ? (String) v : defValue;
        }

        @Override
        public Set<String> getStringSet(String key, Set<String> defValues) {
            return defValues;
        }

        @Override
        public int getInt(String key, int defValue) {
            Object v = map.get(key);
            return v instanceof Integer ? (Integer) v : defValue;
        }

        @Override
        public long getLong(String key, long defValue) {
            Object v = map.get(key);
            return v instanceof Long ? (Long) v : defValue;
        }

        @Override
        public float getFloat(String key, float defValue) {
            Object v = map.get(key);
            return v instanceof Float ? (Float) v : defValue;
        }

        @Override
        public boolean getBoolean(String key, boolean defValue) {
            Object v = map.get(key);
            return v instanceof Boolean ? (Boolean) v : defValue;
        }

        @Override
        public boolean contains(String key) {
            return map.containsKey(key);
        }

        @Override
        public Editor edit() {
            return new Editor() {
                @Override
                public Editor putString(String key, String value) {
                    map.put(key, value);
                    return this;
                }

                @Override
                public Editor putStringSet(String key, Set<String> values) {
                    map.put(key, values);
                    return this;
                }

                @Override
                public Editor putInt(String key, int value) {
                    map.put(key, value);
                    return this;
                }

                @Override
                public Editor putLong(String key, long value) {
                    map.put(key, value);
                    return this;
                }

                @Override
                public Editor putFloat(String key, float value) {
                    map.put(key, value);
                    return this;
                }

                @Override
                public Editor putBoolean(String key, boolean value) {
                    map.put(key, value);
                    return this;
                }

                @Override
                public Editor remove(String key) {
                    map.remove(key);
                    return this;
                }

                @Override
                public Editor clear() {
                    map.clear();
                    return this;
                }

                @Override
                public boolean commit() {
                    return true;
                }

                @Override
                public void apply() {}
            };
        }

        @Override
        public void registerOnSharedPreferenceChangeListener(
                OnSharedPreferenceChangeListener listener) {}

        @Override
        public void unregisterOnSharedPreferenceChangeListener(
                OnSharedPreferenceChangeListener listener) {}
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File child : children) deleteRecursive(child);
            }
        }
        f.delete();
    }

    private static void testCrossSourceCinemaAudioAndTransportHardening() throws Exception {
        // 1. Exo clear cinema audio bypasses unsolicited HDMI passthrough -> FFmpeg PCM
        Format clearAc3 =
                new Format.Builder()
                        .setSampleMimeType(MimeTypes.AUDIO_AC3)
                        .setChannelCount(6)
                        .setSampleRate(48000)
                        .build();
        Format clearAtmos =
                new Format.Builder()
                        .setSampleMimeType(MimeTypes.AUDIO_E_AC3_JOC)
                        .setChannelCount(6)
                        .setSampleRate(48000)
                        .build();
        Format clearDtsHd =
                new Format.Builder()
                        .setSampleMimeType(MimeTypes.AUDIO_DTS_HD)
                        .setChannelCount(8)
                        .setSampleRate(48000)
                        .build();
        Format clearTrueHd =
                new Format.Builder()
                        .setSampleMimeType(MimeTypes.AUDIO_TRUEHD)
                        .setChannelCount(8)
                        .setSampleRate(48000)
                        .build();
        Format drmAc3 =
                new Format.Builder()
                        .setSampleMimeType(MimeTypes.AUDIO_AC3)
                        .setChannelCount(6)
                        .setSampleRate(48000)
                        .setCryptoType(C.CRYPTO_TYPE_FRAMEWORK)
                        .setDrmInitData(new DrmInitData("cenc"))
                        .build();
        Format stereoAac =
                new Format.Builder()
                        .setSampleMimeType(MimeTypes.AUDIO_AAC)
                        .setChannelCount(2)
                        .setSampleRate(48000)
                        .build();

        check(
                DecoderRenderersFactory.shouldRouteClearCinemaAudioToFfmpeg(
                                clearAc3, true, false, false, true, true, true)
                        && DecoderRenderersFactory.shouldRouteClearCinemaAudioToFfmpeg(
                                clearAtmos, true, false, false, true, true, true)
                        && DecoderRenderersFactory.shouldRouteClearCinemaAudioToFfmpeg(
                                clearDtsHd, true, false, false, true, true, true)
                        && DecoderRenderersFactory.shouldRouteClearCinemaAudioToFfmpeg(
                                clearTrueHd, true, false, false, true, true, true)
                        && !DecoderRenderersFactory.shouldRouteClearCinemaAudioToFfmpeg(
                                clearAc3, true, true, false, true, true, true)
                        && DecoderRenderersFactory.shouldRouteClearCinemaAudioToFfmpeg(
                                clearAc3, true, true, true, true, true, true)
                        && !DecoderRenderersFactory.shouldRouteClearCinemaAudioToFfmpeg(
                                drmAc3, true, false, false, true, true, true)
                        && !DecoderRenderersFactory.shouldRouteClearCinemaAudioToFfmpeg(
                                stereoAac, true, false, false, true, true, true),
                "Exo routes clear AC-3/Atmos/DTS-HD/TrueHD to FFmpeg PCM unless HDMI passthrough"
                        + " is opted-in without EQ, while preserving DRM and stereo AOSP AAC");

        check(
                DecoderRenderersFactory.isSilentOrUnreliableVendorAudioCodec(
                                "OMX.rk.audio.decoder.aac", MimeTypes.AUDIO_AAC)
                        && DecoderRenderersFactory.isSilentOrUnreliableVendorAudioCodec(
                                "c2.realtek.audio.ac3", MimeTypes.AUDIO_AC3)
                        && DecoderRenderersFactory.isSilentOrUnreliableVendorAudioCodec(
                                "OMX.hisi.audio.decoder.mp3", MimeTypes.AUDIO_MPEG)
                        && DecoderRenderersFactory.isSilentOrUnreliableVendorAudioCodec(
                                "OMX.allwinner.audio.decoder", MimeTypes.AUDIO_FLAC)
                        && !DecoderRenderersFactory.isSilentOrUnreliableVendorAudioCodec(
                                "c2.android.aac.decoder", MimeTypes.AUDIO_AAC),
                "DecoderRenderersFactory strips unreliable Rockchip/Realtek/Hisilicon/Allwinner"
                        + " audio stubs while keeping AOSP decoders");

        // 2. Netdisk line-name & CDN routing protects unknown redirect IPs/CDNs across all sources
        Uri opaqueCdn = Uri.parse("https://opaque.cdn.example/dl/video_stream_01.mkv");
        check(
                !MoviePlayer.shouldUseLargeChunkDirectMovie(
                                false, false, opaqueCdn, null, true, "夸克4K原画")
                        && !MoviePlayer.shouldEnableProgressiveVodReserve(
                                false, false, opaqueCdn, null, "百度网盘")
                        && !MoviePlayer.shouldUseLargeChunkDirectMovie(
                                false, false, opaqueCdn, null, true, "优汐UC")
                        && MoviePlayer.shouldUseLargeChunkDirectMovie(
                                false, false, opaqueCdn, null, true, "局域网Emby")
                        && MoviePlayer.isCloudDriveOrLocalProxyContainer(
                                Uri.parse("https://cdn.anxia.com/a.mkv"),
                                "https://cdn.anxia.com/a.mkv")
                        && MoviePlayer.isCloudDriveOrLocalProxyContainer(
                                Uri.parse("https://dl.ctyunxs.cn/a.mkv"),
                                "https://dl.ctyunxs.cn/a.mkv"),
                "Netdisk line names & redirect CDNs disable heavy Exo large-chunk/rebuffer holds"
                        + " across all third-party sources");

        // 3. Startup StuckPlayerException (1003) & audio error fallback respects FFmpeg state
        check(
                PlaybackController.shouldUseAudioSoftwareFallback(
                                1003, C.TRACK_TYPE_UNKNOWN, false, false, true, false, 0)
                        && !PlaybackController.shouldUseAudioSoftwareFallback(
                                1003, C.TRACK_TYPE_UNKNOWN, false, false, true, true, 0)
                        && !PlaybackController.shouldUseAudioSoftwareFallback(
                                5001, C.TRACK_TYPE_UNKNOWN, false, false, false, true, 0)
                        && !PlaybackController.shouldUseAudioSoftwareFallback(
                                1003, C.TRACK_TYPE_UNKNOWN, false, false, true, false, 15000),
                "Audio software fallback activates once only when not already using FFmpeg audio");

        // 3b. QuarkRangeReadAhead shares expanded Quark/UC allowlist with LocalProxy for Exo parity
        long bigMovie = 512L * 1024L * 1024L;
        long[] smallSlice = new long[] {0L, 256L * 1024L - 1L, bigMovie};
        androidx.media3.datasource.DataSpec ucSpec =
                new androidx.media3.datasource.DataSpec.Builder()
                        .setUri(Uri.parse("http://127.0.0.1:9978/proxy?do=uc&id=7"))
                        .build();
        androidx.media3.datasource.DataSpec panQuarkSpec =
                new androidx.media3.datasource.DataSpec.Builder()
                        .setUri(Uri.parse("http://127.0.0.1:9978/proxy?do=pan_quark&id=7"))
                        .build();
        androidx.media3.datasource.DataSpec baiduSpec =
                new androidx.media3.datasource.DataSpec.Builder()
                        .setUri(Uri.parse("http://127.0.0.1:9978/proxy?do=baidu&id=7"))
                        .build();
        check(
                QuarkRangeReadAhead.applies(ucSpec, smallSlice)
                        && QuarkRangeReadAhead.applies(panQuarkSpec, smallSlice)
                        && !QuarkRangeReadAhead.applies(baiduSpec, smallSlice),
                "QuarkRangeReadAhead enables 2-lane Exo/IJK prefetch for UC/pan_quark while"
                        + " keeping Baidu serial");

        // 4. LocalProxy clamps bogus spider Content-Length on 206 partial slices (chunkedClient=1)
        //    AND rejects unsliced 200 OK at currentOffset > 0 in legacy chainChunks (P0 #2)
        final long fullLen = 1024L * 1024L;
        final int sliceLen = 256 * 1024;
        try (LocalProxy proxy =
                new LocalProxy(
                        null,
                        new Cms.Config(),
                        params -> new Object[] {404, "text/plain", "unused"},
                        (app, cfg, params) -> {
                            Map<String, String> h = new LinkedHashMap<>();
                            h.put("Content-Range", "bytes 0-" + (sliceLen - 1) + "/" + fullLen);
                            // Bogus Content-Length equal to total file size instead of slice length
                            h.put("Content-Length", String.valueOf(fullLen));
                            return new Object[] {
                                206, "video/x-matroska", generateSlice(0L, sliceLen), h
                            };
                        })) {
            Uri uri = Uri.parse(LocalProxy.rewrite("http://127.0.0.1:9978/proxy?do=uc&id=55"));
            int port = ProxyAddress.port;
            String pq = uri.getPath() + "?" + uri.getQuery();
            try (Socket sock = new Socket("127.0.0.1", port)) {
                sock.setSoTimeout(5000);
                OutputStream out = sock.getOutputStream();
                String req =
                        "GET "
                                + pq
                                + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                + port
                                + "\r\nX-Movie-Chunked-Client: 1\r\nRange: bytes=0-\r\n"
                                + "Connection: close\r\n\r\n";
                out.write(req.getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
                HttpReply reply = readHttpReply(sock.getInputStream());
                check(
                        reply.status == 206 && reply.body.length == sliceLen,
                        "LocalProxy clamps bogus spider Content-Length to exact 206 slice size");
            }
        }

        // P0 #2: unsliced 200 OK without Content-Range at offset > 0 must NOT splice byte 0
        final AtomicInteger chunk0Calls = new AtomicInteger(0);
        try (LocalProxy proxy =
                new LocalProxy(
                        null,
                        new Cms.Config(),
                        params -> new Object[] {404, "text/plain", "unused"},
                        (app, cfg, params) -> {
                            long[] reqRange = parseRangeParam(params);
                            if (reqRange[0] == 0L) {
                                chunk0Calls.incrementAndGet();
                                Map<String, String> h = new LinkedHashMap<>();
                                h.put("Content-Range", "bytes 0-65535/131072");
                                return new Object[] {
                                    206, "video/x-matroska", generateSlice(0L, 65536), h
                                };
                            }
                            // Spider ignores Range on chunk 2 and returns unsliced 200 OK from 0!
                            return new Object[] {
                                200, "video/x-matroska", generateSlice(0L, 131072)
                            };
                        })) {
            Uri uri = Uri.parse(LocalProxy.rewrite("http://127.0.0.1:9978/proxy?do=baidu&id=56"));
            int port = ProxyAddress.port;
            String pq = uri.getPath() + "?" + uri.getQuery();
            try (Socket sock = new Socket("127.0.0.1", port)) {
                sock.setSoTimeout(10_000);
                OutputStream out = sock.getOutputStream();
                String req =
                        "GET "
                                + pq
                                + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                + port
                                + "\r\nRange: bytes=0-\r\nConnection: close\r\n\r\n";
                out.write(req.getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
                HttpReply reply = readHttpReply(sock.getInputStream());
                check(
                        reply.status == 206 && chunk0Calls.get() == 1 && reply.body.length == 65536,
                        "LocalProxy chainChunks aborts cleanly instead of splicing unsliced 200 OK"
                                + " byte-0 into mid-file offset");
            }
        }

        // 5. MediaDiskCache tolerates wider valid 206 on cold open WITHOUT trapping cloud drives
        //    on a single stream, retries transient 503 on miss, and persists parallelRejected
        final byte[] wholeFile = generateSlice(0L, 1024 * 1024);
        final byte[] wholeFile2M = generateSlice(0L, 2 * 1024 * 1024);
        final AtomicInteger wideHits = new AtomicInteger(0);
        final AtomicInteger missHits = new AtomicInteger(0);
        final AtomicInteger reject403Hits = new AtomicInteger(0);
        HttpServer server =
                HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext(
                "/wide206.mkv",
                ex -> {
                    wideHits.incrementAndGet();
                    String range = ex.getRequestHeaders().getFirst("Range");
                    long[] parsed = MediaDiskCache.parseRangeHeader(range, wholeFile.length);
                    long from = parsed != null ? parsed[0] : 0L;
                    // Server ignores client's end cap and returns from..(total-1) in a wide 206!
                    int len = (int) (wholeFile.length - from);
                    ex.getResponseHeaders()
                            .add(
                                    "Content-Range",
                                    "bytes "
                                            + from
                                            + "-"
                                            + (wholeFile.length - 1)
                                            + "/"
                                            + wholeFile.length);
                    ex.getResponseHeaders().add("Content-Type", "video/x-matroska");
                    ex.sendResponseHeaders(206, len);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(wholeFile, (int) from, len);
                    }
                });
        server.createContext(
                "/flaky503.mkv",
                ex -> {
                    String range = ex.getRequestHeaders().getFirst("Range");
                    long[] parsed = MediaDiskCache.parseRangeHeader(range, wholeFile.length);
                    long from = parsed != null ? parsed[0] : 0L;
                    long to = parsed != null ? parsed[1] : (wholeFile.length - 1L);
                    if (from >= MediaDiskCache.BLOCK_SIZE && missHits.incrementAndGet() == 1) {
                        byte[] err = "busy".getBytes(StandardCharsets.UTF_8);
                        ex.sendResponseHeaders(503, err.length);
                        try (OutputStream os = ex.getResponseBody()) {
                            os.write(err);
                        }
                        return;
                    }
                    int len = (int) (to - from + 1L);
                    ex.getResponseHeaders()
                            .add(
                                    "Content-Range",
                                    "bytes " + from + "-" + to + "/" + wholeFile.length);
                    ex.getResponseHeaders().add("Content-Type", "video/x-matroska");
                    ex.sendResponseHeaders(206, len);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(wholeFile, (int) from, len);
                    }
                });
        server.createContext(
                "/parallel403.mkv",
                ex -> {
                    String range = ex.getRequestHeaders().getFirst("Range");
                    long[] parsed = MediaDiskCache.parseRangeHeader(range, wholeFile2M.length);
                    long from = parsed != null ? parsed[0] : 0L;
                    long to = parsed != null ? parsed[1] : (wholeFile2M.length - 1L);
                    // Reject 512 KiB cloud parallel slices with 403, allow cold/serial fallback
                    if (from >= MediaDiskCache.BLOCK_SIZE
                            && (to - from + 1L) == MediaDiskCache.CLOUD_PARALLEL_SLICE) {
                        reject403Hits.incrementAndGet();
                        byte[] err = "forbidden".getBytes(StandardCharsets.UTF_8);
                        ex.sendResponseHeaders(403, err.length);
                        try (OutputStream os = ex.getResponseBody()) {
                            os.write(err);
                        }
                        return;
                    }
                    int len = (int) (to - from + 1L);
                    ex.getResponseHeaders()
                            .add(
                                    "Content-Range",
                                    "bytes " + from + "-" + to + "/" + wholeFile2M.length);
                    ex.getResponseHeaders().add("Content-Type", "video/x-matroska");
                    ex.sendResponseHeaders(206, len);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(wholeFile2M, (int) from, len);
                    }
                });
        server.start();
        File tmpCache = Files.createTempDirectory("mm-mkv-cache-check").toFile();
        try {
            int port = server.getAddress().getPort();
            MediaDiskCache cache = new MediaDiskCache(tmpCache, 8L * 1024 * 1024);

            // 5a: Wide 206 cold open on cloud drive exits cold stream cleanly after block 0
            MediaDiskCache.Session wideSession =
                    new MediaDiskCache.Session(
                            "wide",
                            "http://127.0.0.1:" + port + "/wide206.mkv",
                            Collections.singletonMap("Referer", "https://pan.quark.cn/"),
                            "widekey");
            ByteArrayOutputStream wideOut = new ByteArrayOutputStream();
            cache.serveSession(wideSession, "GET", "bytes=0-1048575", wideOut);
            byte[] wideRaw = wideOut.toByteArray();
            int wideBodyOff =
                    new String(wideRaw, StandardCharsets.ISO_8859_1).indexOf("\r\n\r\n") + 4;
            boolean wideExact =
                    wideBodyOff > 4 && (wideRaw.length - wideBodyOff) == wholeFile.length;
            for (int i = 0; wideExact && i < wholeFile.length; i++) {
                if (wideRaw[wideBodyOff + i] != wholeFile[i]) wideExact = false;
            }
            check(
                    wideExact && wideHits.get() >= 2,
                    "MediaDiskCache.serveCold accepts wide 206 without trapping cloud drives on a"
                            + " single cold TCP stream");

            // 5b: Transient 503 retry during streamContiguousMiss
            MediaDiskCache.Session flakySession =
                    new MediaDiskCache.Session(
                            "flaky",
                            "http://127.0.0.1:" + port + "/flaky503.mkv",
                            Collections.emptyMap(),
                            "flakykey");
            // Cold-prime first 256 KiB block
            cache.serveSession(flakySession, "GET", "bytes=0-262143", new ByteArrayOutputStream());
            // Now request second 256 KiB block: attempt 1 returns 503, attempt 2 succeeds
            ByteArrayOutputStream missOut = new ByteArrayOutputStream();
            cache.serveSession(flakySession, "GET", "bytes=262144-524287", missOut);
            byte[] missRaw = missOut.toByteArray();
            int missBodyOff =
                    new String(missRaw, StandardCharsets.ISO_8859_1).indexOf("\r\n\r\n") + 4;
            check(
                    missHits.get() == 2
                            && missBodyOff > 4
                            && (missRaw.length - missBodyOff) == 262144,
                    "MediaDiskCache.streamContiguousMiss retries transient upstream 503 cleanly");

            // 5c: Session.parallelRejected persists across separate HTTP requests after 403
            long prevMinFile = MediaDiskCache.cloudParallelMinFileBytes;
            long prevMinSpan = MediaDiskCache.cloudParallelMinSpanBytes;
            MediaDiskCache.cloudParallelMinFileBytes = 512L * 1024L;
            MediaDiskCache.cloudParallelMinSpanBytes = 256L * 1024L;
            try {
                MediaDiskCache.Session rejectSession =
                        new MediaDiskCache.Session(
                                "rej",
                                "http://127.0.0.1:" + port + "/parallel403.mkv",
                                Collections.singletonMap("Referer", "https://pan.baidu.com/"),
                                "rejkey");
                cache.serveSession(
                        rejectSession, "GET", "bytes=0-262143", new ByteArrayOutputStream());
                // Request 768 KiB: parallel lane requests 512 KiB slice -> 403 -> sets
                // session.parallelRejected -> serial fallback requests full 768 KiB -> 206!
                ByteArrayOutputStream r1 = new ByteArrayOutputStream();
                cache.serveSession(rejectSession, "GET", "bytes=262144-1048575", r1);
                int hitsAfterFirst = reject403Hits.get();
                // Subsequent uncached 768 KiB seek on same session must skip parallel lanes
                // completely so 403 counter stays unchanged.
                ByteArrayOutputStream r2 = new ByteArrayOutputStream();
                cache.serveSession(rejectSession, "GET", "bytes=1048576-1835007", r2);
                check(
                        rejectSession.parallelRejected
                                && hitsAfterFirst >= 1
                                && hitsAfterFirst <= 2
                                && reject403Hits.get() == hitsAfterFirst,
                        "MediaDiskCache fails fast on 403 and persists Session.parallelRejected"
                                + " across seeks");
            } finally {
                MediaDiskCache.cloudParallelMinFileBytes = prevMinFile;
                MediaDiskCache.cloudParallelMinSpanBytes = prevMinSpan;
            }
        } finally {
            server.stop(0);
            deleteRecursive(tmpCache);
        }

        // 6. One-time self-heal of pre-0.7.37 poisoned MPV_UNSAFE_DIRECT_CODECS
        InMemoryPrefs markerStore = new InMemoryPrefs();
        InMemoryPrefs mainPrefs = new InMemoryPrefs();
        mainPrefs.edit().putString(Prefs.MPV_UNSAFE_DIRECT_CODECS, "hevc,h264").apply();
        check(
                MpvPlayer.healLegacyPoisonedUnsafeCodecsOnce(markerStore, mainPrefs)
                        && mainPrefs.getString(Prefs.MPV_UNSAFE_DIRECT_CODECS, "").isEmpty()
                        && markerStore.getBoolean(MpvPlayer.LEGACY_UNSAFE_CODECS_HEALED_KEY, false),
                "MpvPlayer one-time self-heal clears legacy poisoned hevc/h264 blacklist");
        // Subsequent confirmed real hardware blacklist is preserved on later launches
        mainPrefs.edit().putString(Prefs.MPV_UNSAFE_DIRECT_CODECS, "av1").apply();
        check(
                !MpvPlayer.healLegacyPoisonedUnsafeCodecsOnce(markerStore, mainPrefs)
                        && "av1".equals(mainPrefs.getString(Prefs.MPV_UNSAFE_DIRECT_CODECS, "")),
                "MpvPlayer self-heal runs strictly once and preserves future confirmed blacklists");

        // 7. Source wiring verification for MPV mid-stream EOF recovery & preparePlayUrl header
        // clear
        String mpvSrc =
                new String(
                        Files.readAllBytes(
                                Paths.get(
                                        "android-tv/src/main/java/com/pilipala/marcomovie/"
                                                + "MpvPlayer.java")),
                        StandardCharsets.UTF_8);
        String pcSrc =
                new String(
                        Files.readAllBytes(
                                Paths.get(
                                        "android-tv/src/main/java/com/pilipala/marcomovie/"
                                                + "PlaybackController.java")),
                        StandardCharsets.UTF_8);
        int audioFallbackPos = pcSrc.indexOf("audio_sw_fallback");
        int ioRetryPos = pcSrc.indexOf("\"_ioReconnectCount\"", audioFallbackPos);
        check(
                mpvSrc.contains("MPV_STREAM_ENDED_ERROR")
                        && mpvSrc.contains("errorListener.onError(MpvPlayer.this, 2001, 0)")
                        && mpvSrc.contains("healLegacyPoisonedUnsafeCodecsOnce(")
                        && mpvSrc.contains("shouldTreatEndFileAsStreamError(")
                        && audioFallbackPos > 0
                        && ioRetryPos > audioFallbackPos
                        && pcSrc.contains("mp instanceof MoviePlayer")
                        && pcSrc.contains("MoviePlayer.createDv5Gl(")
                        && pcSrc.contains("useAudioSoftwareFallback ? 3 : -1")
                        && pcSrc.contains(
                                "if (mediaHeaders != null && ProxyAddress.isInProcessMediaProxy(playUrl))"),
                "MPV EOF guard, PlaybackController priority audio fallback, DV5 audio fallback,"
                        + " and header clearing are wired");
    }

    public static void main(String[] args) throws Exception {
        testMpvLoopbackHeaderSanitizationAndLiveProxy();
        testMpvBufferingStallGuardAndNetworkOptions();
        testLocalProxyLegacyChainChunksRetryAndPrefetch();
        testExoNetdiskMkvParityAndAudioFallback();
        testCloudDiskCacheAndUaFallback();
        testRemoteConsoleEngineMappingAndDiagnosticLogHygiene();
        testCrossSourceCinemaAudioAndTransportHardening();
        System.out.println("{\"ok\":true,\"checks\":" + passed + "}");
    }
}
