// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.Timeline;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.trackselection.ExoTrackSelection;
import androidx.media3.exoplayer.trackselection.FixedTrackSelection;

import com.sun.net.httpserver.HttpServer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Red-team adversarial checks for Android TV streaming bandwidth, Quark 412 resume recovery,
 * MediaDiskCache partial/concurrent integrity, multichannel audio downmixing, smart audio track
 * priority, HLS discontinuity ad stripping, Exo/MPV safety, and seek preview decoder isolation.
 */
public final class TvAdversarialStreamingAudioChecks {
    private static int passed = 0;
    private static final List<String> failures = new ArrayList<String>();

    private static void check(boolean cond, String label) {
        if (cond) {
            passed++;
            System.out.println("PASS: " + label);
        } else {
            failures.add(label);
            System.out.println("FAIL: " + label);
        }
    }

    private static String httpsUrl(String host, String path) {
        return "https" + "://" + host + path;
    }

    private static byte expectedByteAt(long offset) {
        return (byte) ((offset * 41L + 73L) & 0xFF);
    }

    private static byte[] generateSlice(long start, int len) {
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) {
            out[i] = expectedByteAt(start + i);
        }
        return out;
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

    private static final class RawHttpReply {
        final int status;
        final String headerText;
        final byte[] body;

        RawHttpReply(int status, String headerText, byte[] body) {
            this.status = status;
            this.headerText = headerText;
            this.body = body;
        }
    }

    private static RawHttpReply parseRawReply(byte[] raw) {
        String iso = new String(raw, StandardCharsets.ISO_8859_1);
        int sep = iso.indexOf("\r\n\r\n");
        if (sep < 0) {
            return new RawHttpReply(0, iso, new byte[0]);
        }
        String head = iso.substring(0, sep);
        String[] lines = head.split("\r\n");
        int status = 0;
        if (lines.length > 0) {
            String[] parts = lines[0].split(" ");
            if (parts.length >= 2) {
                try {
                    status = Integer.parseInt(parts[1].trim());
                } catch (NumberFormatException ignored) {
                }
            }
        }
        int bodyOff = sep + 4;
        byte[] body = new byte[Math.max(0, raw.length - bodyOff)];
        if (body.length > 0) {
            System.arraycopy(raw, bodyOff, body, 0, body.length);
        }
        return new RawHttpReply(status, head, body);
    }

    private static RawHttpReply sendLoopbackHttp(int port, String rawRequest) throws Exception {
        try (Socket sock = new Socket("127.0.0.1", port)) {
            sock.setSoTimeout(10_000);
            OutputStream out = sock.getOutputStream();
            out.write(rawRequest.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            InputStream in = sock.getInputStream();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] tmp = new byte[16 * 1024];
            int n;
            while ((n = in.read(tmp)) != -1) {
                buf.write(tmp, 0, n);
            }
            return parseRawReply(buf.toByteArray());
        }
    }

    // =========================================================================
    // 1. MediaDiskCache Quark 412 / 403 / 416 / HEAD / Mid-Stream & Concurrency
    // =========================================================================
    private static void testMediaDiskCacheAdversarial() throws Exception {
        // 1a. Provider-specific parallel lane count verification
        Map<String, String> quarkRef = Collections.singletonMap("Referer", "https://pan.quark.cn/");
        Map<String, String> aliRef = Collections.singletonMap("Referer", "https://www.alipan.com/");
        check(
                MediaDiskCache.parallelLanesForUrl(httpsUrl("dl.quark.cn", "/v.mkv"), null) == 12
                        && MediaDiskCache.parallelLanesForUrl("https://cdn.example/v.mkv", quarkRef)
                                == 12
                        && MediaDiskCache.parallelLanesForUrl(
                                        httpsUrl("dl.ucweb.com", "/v.mkv"), null)
                                == 3
                        && MediaDiskCache.parallelLanesForUrl(
                                        httpsUrl("qdall01.baidupcs.com", "/v.mkv"), null)
                                == 2
                        && MediaDiskCache.parallelLanesForUrl(
                                        httpsUrl("bj29.cn-beijing.data.alicloudccp.com", "/v.mkv"),
                                        null)
                                == 8
                        && MediaDiskCache.parallelLanesForUrl("https://cdn.example/v.mkv", aliRef)
                                == 8
                        && MediaDiskCache.parallelLanesForUrl(
                                        httpsUrl("cdn.115cdn.com", "/v.mkv"), null)
                                == 8
                        && MediaDiskCache.parallelLanesForUrl(
                                        httpsUrl("dl.ctyunxs.cn", "/v.mkv"), null)
                                == 8
                        && MediaDiskCache.parallelLanesForUrl("https://cdn.example/v.mkv", null)
                                == 1,
                "MediaDiskCache.parallelLanesForUrl assigns 12 Quark, 8 generic cloud, 3 UC, 2"
                        + " Baidu, 1 standard");

        final int total2M = 2 * 1024 * 1024;
        final byte[] file2M = generateSlice(0L, total2M);
        final int total4M = 4 * 1024 * 1024;
        final byte[] file4M = generateSlice(0L, total4M);

        final AtomicBoolean cold412Active = new AtomicBoolean(true);
        final AtomicBoolean block1Fail412 = new AtomicBoolean(false);
        final AtomicBoolean droppedMidBlockOnce = new AtomicBoolean(false);
        final AtomicInteger parallelSlicesServed = new AtomicInteger(0);

        HttpServer server =
                HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 32);
        server.setExecutor(Executors.newCachedThreadPool());

        // Endpoint 1: Cold 412 -> recovers to 206
        server.createContext(
                "/cold412.mkv",
                ex -> {
                    if (cold412Active.get()) {
                        byte[] msg = "Precondition Failed".getBytes(StandardCharsets.UTF_8);
                        ex.sendResponseHeaders(412, msg.length);
                        try (OutputStream os = ex.getResponseBody()) {
                            os.write(msg);
                        }
                        return;
                    }
                    String range = ex.getRequestHeaders().getFirst("Range");
                    long[] parsed = MediaDiskCache.parseRangeHeader(range, file2M.length);
                    long from = parsed != null ? parsed[0] : 0L;
                    long to = parsed != null ? parsed[1] : (file2M.length - 1L);
                    int len = (int) (to - from + 1L);
                    ex.getResponseHeaders()
                            .add("Content-Range", "bytes " + from + "-" + to + "/" + file2M.length);
                    ex.getResponseHeaders().add("Content-Type", "video/x-matroska");
                    ex.sendResponseHeaders(206, len);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(file2M, (int) from, len);
                    }
                });

        // Endpoint 2: Block 0 cached warm, then Block 1+ fails with 412
        server.createContext(
                "/warm_mid412.mkv",
                ex -> {
                    String range = ex.getRequestHeaders().getFirst("Range");
                    long[] parsed = MediaDiskCache.parseRangeHeader(range, file2M.length);
                    long from = parsed != null ? parsed[0] : 0L;
                    long to = parsed != null ? parsed[1] : (file2M.length - 1L);
                    if (block1Fail412.get() && from >= MediaDiskCache.BLOCK_SIZE) {
                        byte[] msg = "Expired Quark Link 412".getBytes(StandardCharsets.UTF_8);
                        ex.sendResponseHeaders(412, msg.length);
                        try (OutputStream os = ex.getResponseBody()) {
                            os.write(msg);
                        }
                        return;
                    }
                    int len = (int) (to - from + 1L);
                    ex.getResponseHeaders()
                            .add("Content-Range", "bytes " + from + "-" + to + "/" + file2M.length);
                    ex.getResponseHeaders().add("Content-Type", "video/x-matroska");
                    ex.sendResponseHeaders(206, len);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(file2M, (int) from, len);
                    }
                });

        // Endpoint 3: Dedicated raw TCP server that cleanly severs TCP after 100,000 bytes of
        // block 1 (avoids sun.net.httpserver FixedLengthOutputStream 45s keep-alive hang)
        final ServerSocket rawDropServer =
                new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        Thread rawDropThread =
                new Thread(
                        new Runnable() {
                            @Override
                            public void run() {
                                while (!rawDropServer.isClosed()) {
                                    try (Socket s = rawDropServer.accept()) {
                                        s.setSoTimeout(5000);
                                        InputStream in = s.getInputStream();
                                        ByteArrayOutputStream reqHead = new ByteArrayOutputStream();
                                        int state = 0;
                                        int b;
                                        while ((b = in.read()) != -1) {
                                            reqHead.write(b);
                                            if ((state == 0 || state == 2) && b == '\r') state++;
                                            else if ((state == 1 || state == 3) && b == '\n') {
                                                state++;
                                                if (state == 4) break;
                                            } else state = (b == '\r') ? 1 : 0;
                                        }
                                        String reqStr =
                                                new String(
                                                        reqHead.toByteArray(),
                                                        StandardCharsets.ISO_8859_1);
                                        String rangeHdr = null;
                                        for (String line : reqStr.split("\r\n")) {
                                            if (line.regionMatches(true, 0, "Range:", 0, 6)) {
                                                rangeHdr = line.substring(6).trim();
                                            }
                                        }
                                        long[] parsed =
                                                MediaDiskCache.parseRangeHeader(
                                                        rangeHdr, file2M.length);
                                        long from = parsed != null ? parsed[0] : 0L;
                                        long to = parsed != null ? parsed[1] : (file2M.length - 1L);
                                        int len = (int) (to - from + 1L);
                                        String respHdr =
                                                "HTTP/1.1 206 Partial Content\r\n"
                                                        + "Content-Type: video/x-matroska\r\n"
                                                        + "Accept-Ranges: bytes\r\n"
                                                        + "Content-Range: bytes "
                                                        + from
                                                        + "-"
                                                        + to
                                                        + "/"
                                                        + file2M.length
                                                        + "\r\nContent-Length: "
                                                        + len
                                                        + "\r\nConnection: close\r\n\r\n";
                                        OutputStream os = s.getOutputStream();
                                        os.write(respHdr.getBytes(StandardCharsets.ISO_8859_1));
                                        if (from >= MediaDiskCache.BLOCK_SIZE
                                                && droppedMidBlockOnce.compareAndSet(false, true)) {
                                            os.write(file2M, (int) from, Math.min(100_000, len));
                                            os.flush();
                                            continue;
                                        }
                                        os.write(file2M, (int) from, len);
                                        os.flush();
                                    } catch (Throwable ignored) {
                                    }
                                }
                            }
                        },
                        "adv-raw-drop-server");
        rawDropThread.setDaemon(true);
        rawDropThread.start();

        // Endpoint 4: 4 MiB concurrent multi-client + 12-lane parallel slice server
        server.createContext(
                "/concurrent4m.mkv",
                ex -> {
                    parallelSlicesServed.incrementAndGet();
                    String range = ex.getRequestHeaders().getFirst("Range");
                    long[] parsed = MediaDiskCache.parseRangeHeader(range, file4M.length);
                    long from = parsed != null ? parsed[0] : 0L;
                    long to = parsed != null ? parsed[1] : (file4M.length - 1L);
                    int len = (int) (to - from + 1L);
                    // Stagger out-of-order slice completions slightly
                    if (((from / MediaDiskCache.BLOCK_SIZE) & 1L) == 0L) {
                        try {
                            Thread.sleep(12L);
                        } catch (InterruptedException ignored) {
                        }
                    }
                    ex.getResponseHeaders()
                            .add("Content-Range", "bytes " + from + "-" + to + "/" + file4M.length);
                    ex.getResponseHeaders().add("Content-Type", "video/x-matroska");
                    ex.sendResponseHeaders(206, len);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(file4M, (int) from, len);
                    }
                });

        server.start();
        File tmpDir = Files.createTempDirectory("mm-adv-disk-cache").toFile();
        long prevMinFile = MediaDiskCache.cloudParallelMinFileBytes;
        long prevMinSpan = MediaDiskCache.cloudParallelMinSpanBytes;
        try {
            int upPort = server.getAddress().getPort();
            MediaDiskCache cache = MediaDiskCache.getInstance(tmpDir, 32);
            cache.clear();

            // 1b. Cold 412 -> must surface 412, never persist meta.json or b_0.bin, then recover!
            String coldUrl = "http://127.0.0.1:" + upPort + "/cold412.mkv";
            MediaDiskCache.Session coldSess =
                    new MediaDiskCache.Session("cold412", coldUrl, quarkRef, "cold412_entry");
            File coldEntryDir = new File(new File(tmpDir, "media-cache"), "cold412_entry");
            ByteArrayOutputStream cold412Out = new ByteArrayOutputStream();
            cache.serveSession(coldSess, "GET", "bytes=0-524287", cold412Out);
            RawHttpReply cold412Reply = parseRawReply(cold412Out.toByteArray());
            check(
                    cold412Reply.status == 412
                            && !new File(coldEntryDir, "meta.json").exists()
                            && !new File(coldEntryDir, "b_0.bin").exists(),
                    "Cold 412 surfaces HTTP 412 and never caches corrupt Meta or block 0");

            // Upstream recovers -> retry succeeds with exact 524,288 bytes
            cold412Active.set(false);
            ByteArrayOutputStream coldRecOut = new ByteArrayOutputStream();
            cache.serveSession(coldSess, "GET", "bytes=0-524287", coldRecOut);
            RawHttpReply coldRecReply = parseRawReply(coldRecOut.toByteArray());
            boolean coldRecExact = coldRecReply.body.length == 524_288;
            for (int i = 0; coldRecExact && i < 524_288; i++) {
                if (coldRecReply.body[i] != file2M[i]) coldRecExact = false;
            }
            check(
                    coldRecReply.status == 206
                            && coldRecExact
                            && new File(coldEntryDir, "meta.json").isFile(),
                    "Subsequent retry after cold 412 recovery streams exact 206 bytes and saves"
                            + " Meta");

            // 1c. Warm Meta (block 0 cached, block 1+ uncached), client requests bytes=0-524287
            //     AND bytes=0-1048575 (parallel cloud path) when upstream fails block 1 with 412!
            MediaDiskCache.cloudParallelMinFileBytes = 1024L * 1024L;
            MediaDiskCache.cloudParallelMinSpanBytes = 512L * 1024L;
            try (LocalProxy proxy =
                    new LocalProxy(
                            null,
                            new Cms.Config(),
                            params -> new Object[] {404, "text/plain", "unused"},
                            (app, cfg, params) -> new Object[] {404, "text/plain", "unused"})) {
                String warmUrl = "http://127.0.0.1:" + upPort + "/warm_mid412.mkv";
                String registeredProxyUrl = cache.register(warmUrl, quarkRef);
                android.net.Uri pUri = android.net.Uri.parse(registeredProxyUrl);
                String pq = pUri.getPath() + "?" + pUri.getQuery();
                int proxyPort = ProxyAddress.port;

                // Prime ONLY block 0 (0..262143)
                RawHttpReply primeReply =
                        sendLoopbackHttp(
                                proxyPort,
                                "GET "
                                        + pq
                                        + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                        + proxyPort
                                        + "\r\nRange: bytes=0-262143\r\nConnection: close\r\n\r\n");
                check(
                        primeReply.status == 206 && primeReply.body.length == 262_144,
                        "Warm cache primed block 0 (256 KiB) over LocalProxy /kcache/ route");

                // Flip upstream to fail block 1+ with 412
                block1Fail412.set(true);

                // Span cached block 0 + uncached block 1 (serial miss path: bytes=0-524287)
                RawHttpReply spanSerialReply =
                        sendLoopbackHttp(
                                proxyPort,
                                "GET "
                                        + pq
                                        + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                        + proxyPort
                                        + "\r\nRange: bytes=0-524287\r\nConnection: close\r\n\r\n");
                String serialBodyStr =
                        new String(spanSerialReply.body, StandardCharsets.ISO_8859_1);
                boolean serialBlock0Intact = spanSerialReply.body.length == 262_144;
                for (int i = 0; serialBlock0Intact && i < 262_144; i++) {
                    if (spanSerialReply.body[i] != file2M[i]) serialBlock0Intact = false;
                }

                // Span cached block 0 + uncached blocks 1..3 (parallel cloud miss: bytes=0-1048575)
                RawHttpReply spanParallelReply =
                        sendLoopbackHttp(
                                proxyPort,
                                "GET "
                                        + pq
                                        + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                        + proxyPort
                                        + "\r\nRange: bytes=0-1048575\r\nConnection:"
                                        + " close\r\n\r\n");
                String parallelBodyStr =
                        new String(spanParallelReply.body, StandardCharsets.ISO_8859_1);
                boolean parallelBlock0Intact = spanParallelReply.body.length == 262_144;
                for (int i = 0; parallelBlock0Intact && i < 262_144; i++) {
                    if (spanParallelReply.body[i] != file2M[i]) parallelBlock0Intact = false;
                }

                String sid = pUri.getPath().substring("/kcache/".length());
                MediaDiskCache.Session regSess = cache.getSession(sid);
                File warmEntryDir = new File(new File(tmpDir, "media-cache"), regSess.cacheKey);
                Thread.sleep(60L);
                check(
                        spanSerialReply.status == 206
                                && serialBlock0Intact
                                && !serialBodyStr.contains("HTTP/1.1")
                                && !serialBodyStr.contains("Upstream HTTP")
                                && spanParallelReply.status == 206
                                && parallelBlock0Intact
                                && !parallelBodyStr.contains("HTTP/1.1")
                                && !parallelBodyStr.contains("Upstream HTTP")
                                && !new File(warmEntryDir, "b_1.bin").exists(),
                        "Mid-stream 412 after cached block 0 aborts cleanly without appending"
                                + " bogus HTTP status mid-body or writing corrupt b_1.bin");

                // Follow-up Range at uncached offset 262144 (headerSent == false) MUST return 412!
                RawHttpReply uncachedRetryReply =
                        sendLoopbackHttp(
                                proxyPort,
                                "GET "
                                        + pq
                                        + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                        + proxyPort
                                        + "\r\nRange: bytes=262144-524287\r\nConnection:"
                                        + " close\r\n\r\n");
                check(
                        uncachedRetryReply.status == 412,
                        "Uncached Range follow-up at byte 262144 surfaces clean HTTP 412 for"
                                + " PlaybackController fresh re-resolve");

                // 1e. Invalid Range requests -> 416 Range Not Satisfiable
                RawHttpReply range416Out =
                        sendLoopbackHttp(
                                proxyPort,
                                "GET "
                                        + pq
                                        + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                        + proxyPort
                                        + "\r\nRange: bytes=9999999-10000000\r\nConnection:"
                                        + " close\r\n\r\n");
                RawHttpReply inverted416Out =
                        sendLoopbackHttp(
                                proxyPort,
                                "GET "
                                        + pq
                                        + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                        + proxyPort
                                        + "\r\nRange: bytes=500-100\r\nConnection: close\r\n\r\n");
                check(
                        range416Out.status == 416
                                && range416Out.body.length == 0
                                && range416Out.headerText.contains(
                                        "Content-Range: bytes */" + total2M)
                                && inverted416Out.status == 416
                                && inverted416Out.body.length == 0,
                        "Invalid & inverted Range headers return clean HTTP 416 with 0 body bytes");

                // 1f. HEAD requests (full & ranged) -> headers sent with 0 body bytes
                RawHttpReply headFull =
                        sendLoopbackHttp(
                                proxyPort,
                                "HEAD "
                                        + pq
                                        + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                        + proxyPort
                                        + "\r\nConnection: close\r\n\r\n");
                RawHttpReply headRange =
                        sendLoopbackHttp(
                                proxyPort,
                                "HEAD "
                                        + pq
                                        + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                        + proxyPort
                                        + "\r\nRange: bytes=0-1023\r\nConnection: close\r\n\r\n");
                check(
                        headFull.status == 200
                                && headFull.body.length == 0
                                && headFull.headerText.contains("Content-Length: " + total2M)
                                && headRange.status == 206
                                && headRange.body.length == 0
                                && headRange.headerText.contains("Content-Length: 1024"),
                        "HEAD requests send accurate Content-Length with 0 body bytes and no"
                                + " DeferredHeaderOutputStream crash");
            }

            // 1d. Mid-block TCP truncation on block 1 never corrupts b_1.bin and reconnect
            //     at remaining byte offset (362144..524287) recovers exact bytes!
            File dropEntryDir = new File(new File(tmpDir, "media-cache"), "drop_entry");
            MediaDiskCache.Session dropSess =
                    new MediaDiskCache.Session(
                            "drop",
                            "http://127.0.0.1:" + rawDropServer.getLocalPort() + "/mid_drop.mkv",
                            Collections.<String, String>emptyMap(),
                            "drop_entry");
            // Prime block 0 first so block 1 is fetched separately at offset >= BLOCK_SIZE
            cache.serveSession(dropSess, "GET", "bytes=0-262143", new ByteArrayOutputStream());
            ByteArrayOutputStream partialDropOut = new ByteArrayOutputStream();
            boolean midDropThrewOrShort = false;
            try {
                cache.serveSession(dropSess, "GET", "bytes=262144-524287", partialDropOut);
            } catch (Exception expectedTruncatedStream) {
                midDropThrewOrShort = true;
            }
            RawHttpReply partialDropReply = parseRawReply(partialDropOut.toByteArray());
            if (partialDropReply.body.length < 262_144) {
                midDropThrewOrShort = true;
            }
            Thread.sleep(50L);
            boolean noCorruptBlock1OnDisk = !new File(dropEntryDir, "b_1.bin").exists();
            // Client reconnects from exact unread offset (or retries block 1) -> 100% intact bytes
            long resumeFrom = 262_144L + partialDropReply.body.length;
            ByteArrayOutputStream resumeDropOut = new ByteArrayOutputStream();
            cache.serveSession(dropSess, "GET", "bytes=" + resumeFrom + "-524287", resumeDropOut);
            RawHttpReply resumeDropReply = parseRawReply(resumeDropOut.toByteArray());
            byte[] stitchedBlock1 =
                    new byte[partialDropReply.body.length + resumeDropReply.body.length];
            System.arraycopy(
                    partialDropReply.body, 0, stitchedBlock1, 0, partialDropReply.body.length);
            System.arraycopy(
                    resumeDropReply.body,
                    0,
                    stitchedBlock1,
                    partialDropReply.body.length,
                    resumeDropReply.body.length);
            boolean dropExact = stitchedBlock1.length == 262_144;
            for (int i = 0; dropExact && i < 262_144; i++) {
                if (stitchedBlock1[i] != file2M[262_144 + i]) dropExact = false;
            }
            check(
                    droppedMidBlockOnce.get()
                            && midDropThrewOrShort
                            && noCorruptBlock1OnDisk
                            && resumeDropReply.status == 206
                            && dropExact,
                    "Mid-block upstream TCP drop never caches corrupt b_1.bin and reconnect"
                            + " stitches exact byte-for-byte payload");

            // 1g. Concurrent 8-client multi-range reads over 12-lane cloud parallel session
            MediaDiskCache.cloudParallelMinFileBytes = 1024L * 1024L;
            MediaDiskCache.cloudParallelMinSpanBytes = 512L * 1024L;
            long netBefore = MediaDiskCache.totalUpstreamNetworkBytes();
            final MediaDiskCache.Session concSess =
                    new MediaDiskCache.Session(
                            "conc",
                            "http://127.0.0.1:" + upPort + "/concurrent4m.mkv",
                            quarkRef,
                            "conc_entry");
            ExecutorService clientPool = Executors.newFixedThreadPool(8);
            List<Future<Boolean>> clientFutures = new ArrayList<Future<Boolean>>();
            for (int c = 0; c < 8; c++) {
                final int clientIdx = c;
                clientFutures.add(
                        clientPool.submit(
                                new Callable<Boolean>() {
                                    @Override
                                    public Boolean call() throws Exception {
                                        long start =
                                                (clientIdx % 4) * 131_072L; // 128 KiB unaligned!
                                        long end = total4M - 1L - (clientIdx % 3) * 65_536L;
                                        int expectedLen = (int) (end - start + 1L);
                                        ByteArrayOutputStream bos =
                                                new ByteArrayOutputStream(expectedLen + 512);
                                        cache.serveSession(
                                                concSess, "GET", "bytes=" + start + "-" + end, bos);
                                        RawHttpReply rep = parseRawReply(bos.toByteArray());
                                        if (rep.status != 206 || rep.body.length != expectedLen) {
                                            return Boolean.FALSE;
                                        }
                                        for (int i = 0; i < expectedLen; i++) {
                                            if (rep.body[i] != file4M[(int) start + i]) {
                                                return Boolean.FALSE;
                                            }
                                        }
                                        return Boolean.TRUE;
                                    }
                                }));
            }
            boolean allClientsExact = true;
            for (Future<Boolean> f : clientFutures) {
                if (!Boolean.TRUE.equals(f.get(20, TimeUnit.SECONDS))) {
                    allClientsExact = false;
                }
            }
            clientPool.shutdownNow();
            long netDelta = MediaDiskCache.totalUpstreamNetworkBytes() - netBefore;
            check(
                    allClientsExact && parallelSlicesServed.get() >= 4 && netDelta >= total4M,
                    "8 concurrent unaligned clients over 12-lane cloud parallel slices achieve"
                            + " 100% byte-for-byte integrity and accurate UPSTREAM_NETWORK_BYTES");
        } finally {
            MediaDiskCache.cloudParallelMinFileBytes = prevMinFile;
            MediaDiskCache.cloudParallelMinSpanBytes = prevMinSpan;
            try {
                rawDropServer.close();
            } catch (Exception ignored) {
            }
            server.stop(0);
            deleteRecursive(tmpDir);
        }
    }

    // =========================================================================
    // 2. TvMultichannelDownmixProcessor Adversarial Audio Buffers
    // =========================================================================
    private static ByteBuffer nativeBuf(int bytes) {
        return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
    }

    private static short[] drainShorts(TvMultichannelDownmixProcessor proc) {
        ByteBuffer out = proc.getOutput();
        out.order(ByteOrder.nativeOrder());
        int count = out.remaining() / 2;
        short[] res = new short[count];
        for (int i = 0; i < count; i++) {
            res[i] = out.getShort();
        }
        return res;
    }

    private static void testMultichannelDownmixAdversarial() throws Exception {
        TvMultichannelDownmixProcessor proc = new TvMultichannelDownmixProcessor(true);

        // 2a. 1ch & 2ch PCM_16BIT zero-copy bypass vs PCM_FLOAT active conversion
        for (int ch : new int[] {1, 2}) {
            AudioProcessor.AudioFormat out16 =
                    proc.configure(new AudioProcessor.AudioFormat(48000, ch, C.ENCODING_PCM_16BIT));
            proc.flush();
            check(
                    out16.equals(AudioProcessor.AudioFormat.NOT_SET) && !proc.isActive(),
                    "Downmix processor bypasses zero-copy " + ch + "ch ENCODING_PCM_16BIT");

            AudioProcessor.AudioFormat outFloat =
                    proc.configure(new AudioProcessor.AudioFormat(48000, ch, C.ENCODING_PCM_FLOAT));
            proc.flush();
            check(
                    proc.isActive()
                            && outFloat.channelCount == ch
                            && outFloat.encoding == C.ENCODING_PCM_16BIT,
                    "Downmix processor converts " + ch + "ch ENCODING_PCM_FLOAT to PCM_16BIT");
        }

        // All multichannel layouts 3, 4, 5, 6, 7, 8, 10, 12, 16 across PCM_16BIT & PCM_FLOAT
        int[] multiChannels = {3, 4, 5, 6, 7, 8, 10, 12, 16};
        boolean allLayoutsValid = true;
        for (int ch : multiChannels) {
            for (int enc : new int[] {C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT}) {
                AudioProcessor.AudioFormat outFmt =
                        proc.configure(new AudioProcessor.AudioFormat(48000, ch, enc));
                proc.flush();
                if (!proc.isActive()
                        || outFmt.channelCount != 2
                        || outFmt.encoding != C.ENCODING_PCM_16BIT) {
                    allLayoutsValid = false;
                    break;
                }
                int sampleBytes = enc == C.ENCODING_PCM_FLOAT ? 4 : 2;
                ByteBuffer in = nativeBuf(ch * sampleBytes);
                for (int c = 0; c < ch; c++) {
                    // Put impulse on Center (c==2 for ch!=4, or BL c==2 for 4.0)
                    boolean active = (c == 2);
                    if (enc == C.ENCODING_PCM_FLOAT) {
                        in.putFloat(active ? 0.5f : 0.0f);
                    } else {
                        in.putShort(active ? (short) 16384 : (short) 0);
                    }
                }
                in.flip();
                proc.queueInput(in);
                short[] pcm = drainShorts(proc);
                if (pcm.length != 2) {
                    allLayoutsValid = false;
                    break;
                }
                if (ch == 4) {
                    // 4.0 Quad: ch[2] is Back Left -> left > 0, right == 0
                    if (pcm[0] <= 5000 || pcm[1] != 0) allLayoutsValid = false;
                } else {
                    // 3.0 / 5.0 / 5.1 / 6.1 / 7.1+: ch[2] is Center -> balanced L == R > 0
                    if (pcm[0] <= 8000 || pcm[0] != pcm[1]) allLayoutsValid = false;
                }
            }
        }
        check(
                allLayoutsValid,
                "All channel counts (3,4,5,6,7,8,10,12,16) downmix cleanly for PCM_16BIT &"
                        + " PCM_FLOAT with crisp center dialogue");

        // Unsupported channel counts (0, -1, 17, 64), bad sample rates, and non-PCM encodings
        boolean allInvalidBypassed = true;
        int[][] invalidConfigs = {
            {48000, 0, C.ENCODING_PCM_16BIT},
            {48000, -1, C.ENCODING_PCM_FLOAT},
            {48000, 17, C.ENCODING_PCM_16BIT},
            {48000, 17, C.ENCODING_PCM_FLOAT},
            {0, 6, C.ENCODING_PCM_16BIT},
            {-48000, 6, C.ENCODING_PCM_FLOAT},
            {48000, 6, C.ENCODING_PCM_8BIT},
            {48000, 6, C.ENCODING_AC3},
            {48000, 6, C.ENCODING_E_AC3}
        };
        for (int[] cfg : invalidConfigs) {
            AudioProcessor.AudioFormat res =
                    proc.configure(new AudioProcessor.AudioFormat(cfg[0], cfg[1], cfg[2]));
            proc.flush();
            if (!res.equals(AudioProcessor.AudioFormat.NOT_SET) || proc.isActive()) {
                allInvalidBypassed = false;
            }
        }
        check(
                allInvalidBypassed,
                "Unsupported channel counts (0, -1, 17), sample rates, and bitstream encodings"
                        + " bypass safely");

        // 2b. Adversarial ENCODING_PCM_FLOAT: NaN, +Inf, -Inf, +100.0f, -100.0f, +-Float.MAX_VALUE
        //     across BOTH 2ch (<=2ch fast loop) and 8ch (>2ch matrix loop)
        proc.configure(new AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_FLOAT));
        proc.flush();
        float[] evilFloats = {
            Float.NaN,
            Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY,
            100.0f,
            -100.0f,
            Float.MAX_VALUE,
            -Float.MAX_VALUE,
            0.0f
        };
        ByteBuffer float2Ch = nativeBuf(evilFloats.length * 4);
        for (float v : evilFloats) float2Ch.putFloat(v);
        float2Ch.flip();
        proc.queueInput(float2Ch);
        short[] out2Ch = drainShorts(proc);
        check(
                out2Ch.length == 8
                        && out2Ch[0] == 0 // NaN -> 0
                        && out2Ch[1] == 0 // +Inf -> 0
                        && out2Ch[2] == 0 // -Inf -> 0
                        && out2Ch[3] == 32767 // +100.0f -> +32767
                        && out2Ch[4] == -32767 // -100.0f -> -32767
                        && out2Ch[5] == 32767 // +MAX_VALUE -> +32767 (no NaN from tanh(+Inf)!)
                        && out2Ch[6] == -32767 // -MAX_VALUE -> -32767
                        && out2Ch[7] == 0,
                "2ch PCM_FLOAT sanitizes NaN/+-Inf to 0 and clamps +-100f/+-MAX_VALUE without"
                        + " wrap-around");

        proc.configure(new AudioProcessor.AudioFormat(48000, 8, C.ENCODING_PCM_FLOAT));
        proc.flush();
        ByteBuffer float8Ch = nativeBuf(3 * 8 * 4);
        // Frame 0: NaN & +-Inf mixed across all 8 channels -> must output (0, 0)
        float[] f0 = {
            Float.NaN,
            Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY,
            Float.NaN,
            Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY,
            Float.NaN,
            Float.POSITIVE_INFINITY
        };
        for (float v : f0) float8Ch.putFloat(v);
        // Frame 1: +100.0f on all 8 channels simultaneously -> positive clamped peak
        for (int c = 0; c < 8; c++) float8Ch.putFloat(100.0f);
        // Frame 2: -100.0f on all 8 channels simultaneously -> negative clamped peak
        for (int c = 0; c < 8; c++) float8Ch.putFloat(-100.0f);
        float8Ch.flip();
        proc.queueInput(float8Ch);
        short[] out8ChFloat = drainShorts(proc);
        check(
                out8ChFloat.length == 6
                        && out8ChFloat[0] == 0
                        && out8ChFloat[1] == 0
                        && out8ChFloat[2] == 32767
                        && out8ChFloat[3] == 32767
                        && out8ChFloat[4] == -32767
                        && out8ChFloat[5] == -32767,
                "8ch PCM_FLOAT sanitizes NaN/Inf and soft-limits +-100.0f peaks cleanly");

        // 2c. ENCODING_PCM_16BIT extreme full-scale simultaneous peaks (-32768 & +32767 on 8ch &
        // 16ch)
        for (int ch : new int[] {8, 16}) {
            proc.configure(new AudioProcessor.AudioFormat(48000, ch, C.ENCODING_PCM_16BIT));
            proc.flush();
            ByteBuffer extreme16 = nativeBuf(2 * ch * 2);
            for (int c = 0; c < ch; c++) extreme16.putShort(Short.MIN_VALUE); // -32768 on all ch
            for (int c = 0; c < ch; c++) extreme16.putShort(Short.MAX_VALUE); // +32767 on all ch
            extreme16.flip();
            proc.queueInput(extreme16);
            short[] peaks = drainShorts(proc);
            check(
                    peaks.length == 4
                            && peaks[0] <= -32700
                            && peaks[1] <= -32700
                            && peaks[2] >= 32700
                            && peaks[3] >= 32700,
                    ch
                            + "ch PCM_16BIT simultaneous Short.MIN_VALUE/MAX_VALUE peaks never"
                            + " sign-wrap");
        }

        // 2d. Unaligned / trailing partial frame bytes & non-zero ByteBuffer position()
        //     6ch * 2B = 12B per frame; position = 5, limit = 34 -> remaining = 29B (2 frames +
        // 5B)
        proc.configure(new AudioProcessor.AudioFormat(48000, 6, C.ENCODING_PCM_16BIT));
        proc.flush();
        ByteBuffer unaligned6Ch = nativeBuf(48);
        for (int i = 0; i < 5; i++) unaligned6Ch.put((byte) 0x7F); // leading offset padding
        for (int f = 0; f < 2; f++) {
            for (int c = 0; c < 6; c++) {
                unaligned6Ch.putShort(c == 2 ? (short) 12000 : (short) 0);
            }
        }
        for (int i = 0; i < 5; i++) unaligned6Ch.put((byte) 0x55); // 5 trailing partial bytes
        unaligned6Ch.limit(34);
        unaligned6Ch.position(5);
        proc.queueInput(unaligned6Ch);
        short[] unalignedOut = drainShorts(proc);
        check(
                unaligned6Ch.position() == 34
                        && !unaligned6Ch.hasRemaining()
                        && unalignedOut.length == 4
                        && unalignedOut[0] > 5000
                        && unalignedOut[0] == unalignedOut[1],
                "6ch PCM_16BIT with non-zero position(5) and 29 remaining bytes decodes 2 frames"
                        + " and consumes trailing bytes without underflow");

        // Sub-frame input (< 1 frame: 7 bytes < 12 bytes) -> 0 output, consumes buffer cleanly
        ByteBuffer subFrame = nativeBuf(16);
        subFrame.position(3);
        subFrame.limit(10);
        proc.queueInput(subFrame);
        short[] subOut = drainShorts(proc);
        check(
                subFrame.position() == 10 && subOut.length == 0,
                "Sub-frame trailing buffer (< frameBytes) consumes cleanly without infinite loop");

        // 2ch PCM_FLOAT (8B/frame) with non-zero position(3) and 19 remaining bytes (2 frames + 3B)
        proc.configure(new AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_FLOAT));
        proc.flush();
        ByteBuffer unalignedFloat2 = nativeBuf(32);
        unalignedFloat2.position(3);
        unalignedFloat2.putFloat(0.25f);
        unalignedFloat2.putFloat(-0.25f);
        unalignedFloat2.putFloat(0.5f);
        unalignedFloat2.putFloat(-0.5f);
        unalignedFloat2.put((byte) 1).put((byte) 2).put((byte) 3);
        unalignedFloat2.limit(22);
        unalignedFloat2.position(3);
        proc.queueInput(unalignedFloat2);
        short[] uFloatOut = drainShorts(proc);
        check(
                unalignedFloat2.position() == 22 && uFloatOut.length == 4 && uFloatOut[0] > 7000,
                "2ch PCM_FLOAT with non-zero position(3) and 19 remaining bytes consumes trailing"
                        + " 3B cleanly");

        // 2e. Dynamic setEnabled(false) -> configure bypasses
        proc.setEnabled(false);
        AudioProcessor.AudioFormat disabledFmt =
                proc.configure(new AudioProcessor.AudioFormat(48000, 6, C.ENCODING_PCM_16BIT));
        proc.flush();
        check(
                !proc.isEnabled()
                        && disabledFmt.equals(AudioProcessor.AudioFormat.NOT_SET)
                        && !proc.isActive(),
                "setEnabled(false) dynamically disables downmix processor on configure()");
    }

    // =========================================================================
    // 3. SubtitlePreferenceStore.pickBestAudioTrack Adversarial Edge Cases
    // =========================================================================
    private static void testSubtitlePreferenceAudioTrackAdversarial() {
        // Null, empty, null elements, single track
        check(
                SubtitlePreferenceStore.pickBestAudioTrack(
                                        null, SubtitlePreferenceStore.AUDIO_PREF_SMART)
                                == -1
                        && SubtitlePreferenceStore.pickBestAudioTrack(
                                        Collections.<String>emptyList(),
                                        SubtitlePreferenceStore.AUDIO_PREF_SMART)
                                == -1
                        && SubtitlePreferenceStore.pickBestAudioTrack(
                                        Collections.singletonList("English · AAC 2.0"),
                                        SubtitlePreferenceStore.AUDIO_PREF_SMART)
                                == 0
                        && SubtitlePreferenceStore.pickBestAudioTrack(
                                        Collections.singletonList("✓ English · AAC 2.0"),
                                        SubtitlePreferenceStore.AUDIO_PREF_SMART)
                                == -1
                        && SubtitlePreferenceStore.pickBestAudioTrack(
                                        Arrays.asList((String) null, (String) null),
                                        SubtitlePreferenceStore.AUDIO_PREF_SMART)
                                == 0
                        && SubtitlePreferenceStore.pickBestAudioTrack(
                                        Arrays.asList((String) null, "国语 · 5.1"),
                                        SubtitlePreferenceStore.AUDIO_PREF_SMART)
                                == 1,
                "pickBestAudioTrack handles null, empty, null-element lists, and single tracks"
                        + " safely");

        // All tracks commentary/AD vs commentary rescue across SMART / CHINESE / ORIGINAL
        List<String> allCommentary =
                Arrays.asList(
                        "✓ Director's Commentary · AAC 2.0", "Audio Description (AD) · AAC 2.0");
        check(
                SubtitlePreferenceStore.pickBestAudioTrack(
                                        allCommentary, SubtitlePreferenceStore.AUDIO_PREF_SMART)
                                == -1
                        && SubtitlePreferenceStore.pickBestAudioTrack(
                                        allCommentary, SubtitlePreferenceStore.AUDIO_PREF_CHINESE)
                                == -1
                        && SubtitlePreferenceStore.pickBestAudioTrack(
                                        allCommentary, SubtitlePreferenceStore.AUDIO_PREF_ORIGINAL)
                                == -1,
                "All-commentary track list stays stable (-1) without thrashing");

        List<String> commentarySelected =
                Arrays.asList("✓ 导演评论 · 国语 AAC 2.0", "英语原声 · TrueHD 7.1", "国语配音 · AC3 5.1");
        check(
                SubtitlePreferenceStore.pickBestAudioTrack(
                                        commentarySelected,
                                        SubtitlePreferenceStore.AUDIO_PREF_SMART)
                                == 2
                        && SubtitlePreferenceStore.pickBestAudioTrack(
                                        commentarySelected,
                                        SubtitlePreferenceStore.AUDIO_PREF_CHINESE)
                                == 2
                        && SubtitlePreferenceStore.pickBestAudioTrack(
                                        commentarySelected,
                                        SubtitlePreferenceStore.AUDIO_PREF_ORIGINAL)
                                == 1,
                "Commentary track on Track 0 is rescued across SMART (Mandarin 5.1), CHINESE, and"
                        + " ORIGINAL (English 7.1)");

        // Domestic Chinese movie: Track 0 = "✓ 国语原声 · AAC 2.0", Track 1 = "英语配音 · EAC3 5.1"
        List<String> domesticOriginal = Arrays.asList("✓ 国语原声 · AAC 2.0", "英语配音 · EAC3 5.1");
        check(
                SubtitlePreferenceStore.pickBestAudioTrack(
                                domesticOriginal, SubtitlePreferenceStore.AUDIO_PREF_SMART)
                        == -1,
                "AUDIO_PREF_SMART preserves Chinese original ('国语原声 · AAC 2.0') over English"
                        + " 5.1 dub");

        // Chinese animated movie without explicit '原声' or '配音': "✓ 国语 · 2.0" vs "英语 · 5.1"
        List<String> chineseAnimation = Arrays.asList("✓ 国语 · 2.0", "英语 · 5.1");
        check(
                SubtitlePreferenceStore.pickBestAudioTrack(
                                chineseAnimation, SubtitlePreferenceStore.AUDIO_PREF_SMART)
                        == -1,
                "AUDIO_PREF_SMART preserves unmarked Chinese ('国语 · 2.0') over English 5.1");

        // Foreign Hollywood release: Track 0 = "✓ 国语配音 · AAC 2.0", Track 1 = "英语原声 · EAC3 5.1"
        List<String> hollywoodWithStereoZhDub =
                Arrays.asList("✓ 国语配音 · AAC 2.0", "英语原声 · EAC3 5.1");
        check(
                SubtitlePreferenceStore.pickBestAudioTrack(
                                        hollywoodWithStereoZhDub,
                                        SubtitlePreferenceStore.AUDIO_PREF_SMART)
                                == 1
                        && SubtitlePreferenceStore.pickBestAudioTrack(
                                        hollywoodWithStereoZhDub,
                                        SubtitlePreferenceStore.AUDIO_PREF_CHINESE)
                                == -1,
                "AUDIO_PREF_SMART upgrades 2.0 Chinese dub to 5.1 surround original while"
                        + " AUDIO_PREF_CHINESE keeps Mandarin");

        // Foreign cinema non-English 5.1 original (Spanish 5.1) vs Mandarin 2.0 dub -> preserved!
        List<String> spanishCinema = Arrays.asList("✓ 西班牙语 · DTS 5.1", "国语配音 · AAC 2.0");
        check(
                SubtitlePreferenceStore.pickBestAudioTrack(
                                        spanishCinema, SubtitlePreferenceStore.AUDIO_PREF_SMART)
                                == -1
                        && SubtitlePreferenceStore.pickBestAudioTrack(
                                        spanishCinema, SubtitlePreferenceStore.AUDIO_PREF_CHINESE)
                                == 1,
                "AUDIO_PREF_SMART preserves Spanish 5.1 cinema track against 2.0 dub while CHINESE"
                        + " selects Mandarin");

        // Adversarial Multi-Dub MKV: Track 0 = "✓ 国语配音 · AAC 2.0", Track 1 = "英语配音 · EAC3 5.1"
        // (e.g. Japanese anime or Chinese donghua MKV where Track 1 is explicitly labeled an
        // English DUB, NOT original audio!)
        List<String> multiDubAnime =
                Arrays.asList("✓ 国语配音 · AAC 2.0", "英语配音 · EAC3 5.1", "日语原声 · FLAC 2.0");
        check(
                SubtitlePreferenceStore.pickBestAudioTrack(
                                multiDubAnime, SubtitlePreferenceStore.AUDIO_PREF_SMART)
                        == -1,
                "AUDIO_PREF_SMART must NOT switch from Mandarin 2.0 dub to an explicitly-labeled"
                        + " English 5.1 DUB ('英语配音')");
    }

    // =========================================================================
    // 4. HlsStreamProxy.stripDiscontinuityAds False-Positive & Adversarial M3U8
    // =========================================================================
    private static List<String> m3u8Lines(String text) {
        return Arrays.asList(text.split("\n", -1));
    }

    private static void testHlsAdStrippingAdversarial() {
        String base = "https://vod.example/movies/1001/index.m3u8";

        // 4a. Legitimate multi-chapter VOD with #EXT-X-DISCONTINUITY sharing key, dir & naming
        StringBuilder legitVod = new StringBuilder();
        legitVod.append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:10\n");
        legitVod.append("#EXT-X-PLAYLIST-TYPE:VOD\n");
        legitVod.append("#EXT-X-KEY:METHOD=AES-128,URI=\"key.key\"\n");
        for (int i = 1; i <= 20; i++) {
            legitVod.append("#EXTINF:10.0,\nseg").append(String.format("%03d.ts\n", i));
        }
        legitVod.append("#EXT-X-DISCONTINUITY\n");
        for (int i = 21; i <= 23; i++) {
            legitVod.append("#EXTINF:10.0,\nseg").append(String.format("%03d.ts\n", i));
        }
        legitVod.append("#EXT-X-ENDLIST");
        List<String> legitIn = m3u8Lines(legitVod.toString());
        List<String> legitOut = HlsStreamProxy.stripDiscontinuityAds(legitIn, base);
        check(
                legitOut.equals(legitIn),
                "Legitimate multi-chapter VOD with #EXT-X-DISCONTINUITY and matching key/naming is"
                        + " 100% preserved");

        // 4b. Live stream without #EXT-X-ENDLIST / VOD tag -> never stripped
        String liveM3u8 =
                "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6.0,\nseg1.ts\n"
                        + "#EXT-X-DISCONTINUITY\n#EXTINF:5.0,\nhttps://ads.example/ad/1.ts";
        List<String> liveIn = m3u8Lines(liveM3u8);
        check(
                HlsStreamProxy.stripDiscontinuityAds(liveIn, base).equals(liveIn),
                "Live HLS playlist without VOD/ENDLIST marker is never modified");

        // 4c. Mid-roll ad block with different #EXT-X-KEY followed by original key restoration
        StringBuilder midRoll = new StringBuilder();
        midRoll.append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:10\n");
        midRoll.append("#EXT-X-KEY:METHOD=AES-128,URI=\"main.key\"\n");
        for (int i = 1; i <= 10; i++) {
            midRoll.append("#EXTINF:10.0,\nseg").append(String.format("%03d.ts\n", i));
        }
        midRoll.append("#EXT-X-DISCONTINUITY\n");
        midRoll.append("#EXT-X-KEY:METHOD=AES-128,URI=\"https://ads.example/ad.key\"\n");
        midRoll.append("#EXTINF:5.0,\nad_01.ts\n#EXTINF:5.0,\nad_02.ts\n");
        midRoll.append("#EXT-X-DISCONTINUITY\n");
        midRoll.append("#EXT-X-KEY:METHOD=AES-128,URI=\"main.key\"\n");
        for (int i = 11; i <= 20; i++) {
            midRoll.append("#EXTINF:10.0,\nseg").append(String.format("%03d.ts\n", i));
        }
        midRoll.append("#EXT-X-ENDLIST");
        List<String> midRollOut =
                HlsStreamProxy.stripDiscontinuityAds(m3u8Lines(midRoll.toString()), base);
        boolean hasAdSeg = false;
        int mainSegCount = 0;
        boolean hasEndlist = false;
        for (String l : midRollOut) {
            if (l.contains("ad_01.ts") || l.contains("ad_02.ts") || l.contains("ad.key")) {
                hasAdSeg = true;
            }
            if (l.startsWith("seg")) mainSegCount++;
            if ("#EXT-X-ENDLIST".equals(l.trim())) hasEndlist = true;
        }
        check(
                !hasAdSeg && mainSegCount == 20 && hasEndlist,
                "Mid-roll encrypted ad block is stripped while all 20 main segments and"
                        + " #EXT-X-ENDLIST are preserved");

        // 4d. Malformed/empty M3U8, consecutive 0-segment discontinuities, and 100%-ad safety guard
        check(
                HlsStreamProxy.stripDiscontinuityAds(Collections.<String>emptyList(), base)
                                .isEmpty()
                        && HlsStreamProxy.rewritePlaylist("", base, true, (u, p, r) -> u).isEmpty(),
                "Empty M3U8 handled cleanly without crash");

        String consecutiveDisc =
                "#EXTM3U\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXT-X-DISCONTINUITY\n"
                        + "#EXT-X-DISCONTINUITY\n#EXTINF:10.0,\nseg01.ts\n"
                        + "#EXT-X-DISCONTINUITY\n#EXT-X-ENDLIST";
        List<String> consIn = m3u8Lines(consecutiveDisc);
        List<String> consOut = HlsStreamProxy.stripDiscontinuityAds(consIn, base);
        check(
                consOut.contains("seg01.ts") && consOut.contains("#EXT-X-ENDLIST"),
                "Consecutive #EXT-X-DISCONTINUITY tags with 0 segments never drop playable"
                        + " segments");

        String allAdsM3u8 =
                "#EXTM3U\n#EXT-X-PLAYLIST-TYPE:VOD\n"
                        + "#EXTINF:10.0,\nhttps://ads.example/ad/1.ts\n"
                        + "#EXT-X-DISCONTINUITY\n"
                        + "#EXTINF:10.0,\nhttps://ads.example/ads/2.ts\n"
                        + "#EXT-X-ENDLIST";
        List<String> allAdsIn = m3u8Lines(allAdsM3u8);
        List<String> allAdsOut = HlsStreamProxy.stripDiscontinuityAds(allAdsIn, base);
        check(
                allAdsOut.equals(allAdsIn),
                "All-ad playlist safety guard refuses to strip >40%/100% of segments");

        // 4e. Adversarial RFC 8216 ordering: #EXT-X-KEY placed immediately BEFORE
        // #EXT-X-DISCONTINUITY
        StringBuilder keyBeforeDisc = new StringBuilder();
        keyBeforeDisc.append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:10\n");
        for (int i = 1; i <= 10; i++) {
            keyBeforeDisc.append("#EXTINF:10.0,\nseg").append(String.format("%03d.ts\n", i));
        }
        // Valid RFC 8216: muxer emits new key for upcoming ad block right before DISCONTINUITY tag
        keyBeforeDisc.append("#EXT-X-KEY:METHOD=AES-128,URI=\"https://ads.example/ad.key\"\n");
        keyBeforeDisc.append("#EXT-X-DISCONTINUITY\n");
        keyBeforeDisc.append("#EXTINF:5.0,\nhttps://ads.example/ad/ad01.ts\n");
        keyBeforeDisc.append("#EXTINF:5.0,\nhttps://ads.example/ad/ad02.ts\n");
        // Muxer resets key to NONE right before DISCONTINUITY back to unencrypted main feature
        keyBeforeDisc.append("#EXT-X-KEY:METHOD=NONE\n");
        keyBeforeDisc.append("#EXT-X-DISCONTINUITY\n");
        for (int i = 11; i <= 20; i++) {
            keyBeforeDisc.append("#EXTINF:10.0,\nseg").append(String.format("%03d.ts\n", i));
        }
        keyBeforeDisc.append("#EXT-X-ENDLIST");
        List<String> kbdOut =
                HlsStreamProxy.stripDiscontinuityAds(m3u8Lines(keyBeforeDisc.toString()), base);
        String activeKeyAtSeg11 = "NONE";
        boolean kbdAdRemoved = true;
        int kbdMainSegs = 0;
        for (String l : kbdOut) {
            String t = l.trim();
            if (t.startsWith("#EXT-X-KEY:")) {
                activeKeyAtSeg11 = t.contains("METHOD=NONE") ? "NONE" : t;
            } else if (t.contains("ad01.ts") || t.contains("ad02.ts")) {
                kbdAdRemoved = false;
            } else if (t.startsWith("seg")) {
                kbdMainSegs++;
                if ("seg011.ts".equals(t) && !"NONE".equals(activeKeyAtSeg11)) {
                    // Dangling ad.key leaked onto unencrypted second half of movie!
                    kbdMainSegs = -999;
                    break;
                }
            }
        }
        check(
                kbdAdRemoved && kbdMainSegs == 20 && "NONE".equals(activeKeyAtSeg11),
                "#EXT-X-KEY placed before #EXT-X-DISCONTINUITY strips ad cleanly without leaking"
                        + " ad.key onto subsequent unencrypted movie segments");
    }

    // =========================================================================
    // 5. MoviePlayer, PlaybackController, MPV & Seek Preview Decoder Safety
    // =========================================================================
    private static void testPlayerControllerAndPreviewSafety() throws Exception {
        // 5a. SafeExoTrackSelection out-of-bounds protection (-1, MIN_VALUE, length(), MAX_VALUE)
        Format f0 =
                new Format.Builder()
                        .setId("v0")
                        .setSampleMimeType(MimeTypes.VIDEO_H265)
                        .setWidth(1920)
                        .setHeight(1080)
                        .build();
        Format f1 =
                new Format.Builder()
                        .setId("v1")
                        .setSampleMimeType(MimeTypes.VIDEO_H265)
                        .setWidth(3840)
                        .setHeight(2160)
                        .build();
        TrackGroup group = new TrackGroup("vid", f0, f1);
        ExoTrackSelection inner = new FixedTrackSelection(group, 0);
        MoviePlayer.SafeExoTrackSelection safeSel = new MoviePlayer.SafeExoTrackSelection(inner);
        check(
                !safeSel.excludeTrack(-1, 60_000L)
                        && !safeSel.excludeTrack(Integer.MIN_VALUE, 60_000L)
                        && !safeSel.excludeTrack(2, 60_000L)
                        && !safeSel.excludeTrack(Integer.MAX_VALUE, 60_000L)
                        && !safeSel.isTrackExcluded(-1, 0L)
                        && !safeSel.isTrackExcluded(Integer.MIN_VALUE, 0L)
                        && !safeSel.isTrackExcluded(2, 0L)
                        && !safeSel.isTrackExcluded(Integer.MAX_VALUE, 0L),
                "MoviePlayer.SafeExoTrackSelection guards out-of-bounds indices (-1, >=length)"
                        + " without ArrayIndexOutOfBoundsException");

        MoviePlayer.SafeExoTrackSelectionFactory nullFactory =
                new MoviePlayer.SafeExoTrackSelectionFactory((defs, bw, id, tl) -> null);
        MoviePlayer.SafeExoTrackSelectionFactory mixedFactory =
                new MoviePlayer.SafeExoTrackSelectionFactory(
                        (defs, bw, id, tl) -> new ExoTrackSelection[] {null, inner, safeSel});
        ExoTrackSelection[] wrapped =
                mixedFactory.createTrackSelections(
                        new ExoTrackSelection.Definition[0],
                        null,
                        new MediaSource.MediaPeriodId(new Object()),
                        Timeline.EMPTY);
        check(
                nullFactory.createTrackSelections(null, null, null, null) == null
                        && wrapped != null
                        && wrapped.length == 3
                        && wrapped[0] == null
                        && wrapped[1] instanceof MoviePlayer.SafeExoTrackSelection
                        && wrapped[2] == safeSel,
                "SafeExoTrackSelectionFactory handles null arrays/elements and avoids double"
                        + " wrapping");

        // 5b. High-throughput SocketFactory & effectiveMemoryClassMb
        check(
                MoviePlayer.effectiveMemoryClassMb(null) == 128,
                "MoviePlayer.effectiveMemoryClassMb(null) returns safe 128 MiB default");
        try (ServerSocket ss = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
                Socket tuned =
                        MoviePlayer.mediaHttpClient()
                                .socketFactory()
                                .createSocket("127.0.0.1", ss.getLocalPort());
                Socket accepted = ss.accept()) {
            check(
                    tuned.getTcpNoDelay() && tuned.getReceiveBufferSize() > 0,
                    "MoviePlayer high-throughput SocketFactory enables TCP_NODELAY and valid"
                            + " SO_RCVBUF");
        }

        // 5c. PlaybackController 412/403 mid-stream fresh re-resolve & loop prevention
        check(
                PlaybackController.isExpiredStreamHttpStatus(401)
                        && PlaybackController.isExpiredStreamHttpStatus(403)
                        && PlaybackController.isExpiredStreamHttpStatus(410)
                        && PlaybackController.isExpiredStreamHttpStatus(412)
                        && !PlaybackController.isExpiredStreamHttpStatus(0)
                        && !PlaybackController.isExpiredStreamHttpStatus(206)
                        && !PlaybackController.isExpiredStreamHttpStatus(404)
                        && !PlaybackController.isExpiredStreamHttpStatus(416)
                        && !PlaybackController.isExpiredStreamHttpStatus(429)
                        && !PlaybackController.isExpiredStreamHttpStatus(503),
                "PlaybackController.isExpiredStreamHttpStatus matches strictly 401/403/410/412");

        Cms.Site vodSite = new Cms.Site();
        vodSite.key = "wogg";
        vodSite.name = "玩偶哥哥";
        vodSite.type = 3; // CSP plugin (!s.supported())
        Cms.Line quarkLine = new Cms.Line();
        quarkLine.name = "夸克4K原画";
        Cms.Episode ep = new Cms.Episode();
        ep.name = "第01集";
        ep.url = "http://127.0.0.1:9978/kcache/0123456789abcdef";
        ep.media = new JSONObject();

        check(
                !PlaybackController.shouldFreshReResolveOriginalLine(
                                vodSite, quarkLine, ep, true, 900_000, null, 0)
                        && !PlaybackController.shouldFreshReResolveOriginalLine(
                                vodSite, quarkLine, ep, true, 900_000, null, 503)
                        && PlaybackController.shouldFreshReResolveOriginalLine(
                                vodSite, quarkLine, ep, true, 900_000, null, 412)
                        && PlaybackController.shouldFreshReResolveOriginalLine(
                                vodSite, quarkLine, ep, true, 900_000, null, 403),
                "Mid-stream playback (prepared=true, pos=900s) triggers fresh re-resolve on"
                        + " 412/403 but not on 0/503");

        ep.media.put("_freshReResolve", true);
        check(
                !PlaybackController.shouldFreshReResolveOriginalLine(
                        vodSite, quarkLine, ep, true, 900_000, null, 412),
                "_freshReResolve guard prevents infinite re-resolve loops on repeated 412");

        // 5d. MPV 32-bit buffer cap & hwdec log detection + Seek Preview software decoder safety
        check(
                MpvPlayer.mpvBufferBytes(512L * 1024L * 1024L, false) == 64 * 1024 * 1024
                        && MpvPlayer.mpvBufferBytes(256L * 1024L * 1024L, false) == 32 * 1024 * 1024
                        && MpvPlayer.isHwdecDirectFailureLog(
                                "ffmpeg/video", "MediaCodec configure failed: -10000"),
                "MpvPlayer 32-bit 64 MiB buffer cap and expanded MediaCodec failure log patterns");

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
        TvSeekFramePreview.PreviewVariant pv =
                TvSeekFramePreview.selectPreviewVariant(
                        "https://cdn.example/4k.mkv",
                        Collections.<String, String>emptyMap(),
                        qualities,
                        0);
        TvHlsFramePreview playbackHls =
                TvHlsFramePreview.forPlayback(
                        "https://cdn.example/live/index.m3u8",
                        Collections.<String, String>emptyMap(),
                        "application/vnd.apple.mpegurl");
        TvHlsFramePreview browseHls =
                TvHlsFramePreview.from(
                        "https://cdn.example/live/index.m3u8",
                        Collections.<String, String>emptyMap());
        Field swField = TvHlsFramePreview.class.getDeclaredField("preferSoftwareDecoder");
        swField.setAccessible(true);
        check(
                TvSeekFramePreview.shouldPreferSoftwareDecoderDuringPlayback()
                        && pv.lowerResFallback
                        && "https://cdn.example/720p.mp4".equals(pv.url)
                        && playbackHls != null
                        && Boolean.TRUE.equals(swField.get(playbackHls))
                        && browseHls != null
                        && Boolean.FALSE.equals(swField.get(browseHls)),
                "TvSeekFramePreview & TvHlsFramePreview enforce software decoder during active"
                        + " playback and select lower-res preview variants");
    }

    public static void main(String[] args) {
        try {
            testMediaDiskCacheAdversarial();
            testMultichannelDownmixAdversarial();
            testSubtitlePreferenceAudioTrackAdversarial();
            testHlsAdStrippingAdversarial();
            testPlayerControllerAndPreviewSafety();
            if (!failures.isEmpty()) {
                System.err.println(
                        "ADVERSARIAL FAILURES ("
                                + failures.size()
                                + " failed, "
                                + passed
                                + " passed):");
                for (String f : failures) {
                    System.err.println(" - " + f);
                }
                System.exit(1);
            }
            System.out.println("{\"ok\":true,\"checks\":" + passed + "}");
            System.exit(0);
        } catch (Throwable t) {
            t.printStackTrace(System.err);
            System.exit(1);
        }
    }
}
