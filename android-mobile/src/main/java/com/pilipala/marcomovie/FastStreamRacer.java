package com.pilipala.marcomovie;

import android.os.SystemClock;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Zero-idle-overhead Happy-Eyeballs concurrent stream speed racer ({@code FastStreamRacer}) for
 * multi-line Live TV channels and same-work multi-route VOD playback.
 *
 * <ul>
 *   <li><b>Zero Idle Threads / Zero Bloat</b>: {@code corePoolSize = 4} with {@code
 *       allowCoreThreadTimeOut(true)} and {@code 15s} keep-alive so 0 worker threads stay alive
 *       when not actively probing.
 *   <li><b>First-Winner Instant Loser Cancellation</b>: Fires up to 4 lightweight byte-range /
 *       manifest probes concurrently; the millisecond the fastest valid stream responds, all slower
 *       in-flight {@link HttpURLConnection}s are disconnected immediately to save bandwidth &amp;
 *       battery.
 *   <li><b>Fake-200 Error Body Rejection</b>: Verifies that {@code .m3u8} responses start with
 *       {@code #EXTM3U} (rejecting HTML/JSON soft-404 error pages served with HTTP 200) and binary
 *       streams do not return {@code text/html}.
 *   <li><b>Measured TTFB &amp; Failure Cooldown Memory</b>: Caches recent TTFB latencies (8 min
 *       TTL) and dead-link cooldowns (3 min TTL) in bounded LRU memory so repeated channel/episode
 *       launches lock onto the fastest line in 0ms.
 * </ul>
 */
final class FastStreamRacer {
    static final int MAX_RACE_CANDIDATES = 4;
    static final int CONNECT_TIMEOUT_MS = 1200;
    static final int READ_TIMEOUT_MS = 1300;
    static final long FRESH_TTFB_TTL_MS = 8L * 60L * 1000L;
    static final long DEAD_LINK_COOLDOWN_MS = 3L * 60L * 1000L;

    private static final AtomicInteger THREAD_SEQ = new AtomicInteger(1);
    private static final ThreadPoolExecutor RACE_POOL = createZeroIdlePool();

    private static ThreadPoolExecutor createZeroIdlePool() {
        ThreadPoolExecutor pool =
                new ThreadPoolExecutor(
                        4,
                        6,
                        15L,
                        TimeUnit.SECONDS,
                        new LinkedBlockingQueue<Runnable>(),
                        new ThreadFactory() {
                            @Override
                            public Thread newThread(Runnable r) {
                                Thread t =
                                        new Thread(
                                                r,
                                                "fast-stream-race-" + THREAD_SEQ.getAndIncrement());
                                t.setDaemon(true);
                                t.setPriority(Thread.NORM_PRIORITY);
                                return t;
                            }
                        });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    static final class Candidate {
        final int index;
        final String url;
        final Map<String, String> headers;

        Candidate(int index, String url, Map<String, String> headers) {
            this.index = index;
            this.url = url == null ? "" : url.trim();
            this.headers =
                    headers == null
                            ? Collections.<String, String>emptyMap()
                            : new LinkedHashMap<>(headers);
        }
    }

    static final class ProbeResult {
        final int index;
        final String url;
        final boolean ok;
        final long latencyMs;
        final int httpStatus;
        final String detail;

        ProbeResult(
                int index, String url, boolean ok, long latencyMs, int httpStatus, String detail) {
            this.index = index;
            this.url = url == null ? "" : url;
            this.ok = ok;
            this.latencyMs = Math.max(1L, latencyMs);
            this.httpStatus = httpStatus;
            this.detail = detail == null ? "" : detail;
        }
    }

    interface TransportProber {
        ProbeResult probe(Candidate candidate, AtomicBoolean cancelled);
    }

    private static final class CachedHealth {
        final boolean ok;
        final long latencyMs;
        final long recordedAtElapsedMs;

        CachedHealth(boolean ok, long latencyMs, long recordedAtElapsedMs) {
            this.ok = ok;
            this.latencyMs = latencyMs;
            this.recordedAtElapsedMs = recordedAtElapsedMs;
        }
    }

    private static final Map<String, CachedHealth> HEALTH_CACHE =
            Collections.synchronizedMap(
                    new LinkedHashMap<String, CachedHealth>(128, 0.75f, true) {
                        @Override
                        protected boolean removeEldestEntry(
                                Map.Entry<String, CachedHealth> eldest) {
                            return size() > 256;
                        }
                    });

    private FastStreamRacer() {}

    static void clearCache() {
        HEALTH_CACHE.clear();
    }

    static String cacheKey(String rawUrl) {
        if (rawUrl == null) return "";
        String clean = LiveQualityPolicy.metricKey(rawUrl.trim());
        return clean.isEmpty() ? rawUrl.trim() : clean;
    }

    static void recordProbeOutcome(String url, boolean ok, long latencyMs, long nowElapsedMs) {
        String key = cacheKey(url);
        if (key.isEmpty()) return;
        HEALTH_CACHE.put(key, new CachedHealth(ok, Math.max(1L, latencyMs), nowElapsedMs));
    }

    static Long peekFreshLatencyMs(String url, long nowElapsedMs) {
        String key = cacheKey(url);
        if (key.isEmpty()) return null;
        CachedHealth h = HEALTH_CACHE.get(key);
        if (h == null || !h.ok) return null;
        if (nowElapsedMs - h.recordedAtElapsedMs > FRESH_TTFB_TTL_MS) return null;
        return h.latencyMs;
    }

    static boolean isInDeadCooldown(String url, long nowElapsedMs) {
        String key = cacheKey(url);
        if (key.isEmpty()) return false;
        CachedHealth h = HEALTH_CACHE.get(key);
        if (h == null || h.ok) return false;
        return (nowElapsedMs - h.recordedAtElapsedMs) <= DEAD_LINK_COOLDOWN_MS;
    }

    static String formatLatencyBadge(String url) {
        long now = safeElapsedRealtime();
        if (isInDeadCooldown(url, now)) return "超时/失效";
        Long ms = peekFreshLatencyMs(url, now);
        if (ms == null) return "";
        return ms + "ms";
    }

    private static long safeElapsedRealtime() {
        try {
            long v = SystemClock.elapsedRealtime();
            return v > 0L ? v : System.currentTimeMillis();
        } catch (Throwable ignored) {
            return System.currentTimeMillis();
        }
    }

    /**
     * Pure-JVM validator rejecting fake HTTP 200 HTML/JSON error pages disguised as HLS playlists
     * or direct media streams.
     */
    static boolean isValidStreamPayloadSample(
            String requestUrl, int httpStatus, String contentType, byte[] headBytes, int headLen) {
        if (httpStatus != 200 && httpStatus != 206) return false;
        String ct = contentType == null ? "" : contentType.trim().toLowerCase(Locale.ROOT);
        String u = requestUrl == null ? "" : requestUrl.trim().toLowerCase(Locale.ROOT);
        int q = u.indexOf('?');
        String pathOnly = q >= 0 ? u.substring(0, q) : u;
        boolean expectsHls =
                pathOnly.endsWith(".m3u8")
                        || pathOnly.endsWith(".m3u")
                        || ct.contains("mpegurl")
                        || ct.contains("x-mpegurl");

        String prefix = "";
        if (headBytes != null && headLen > 0) {
            int take = Math.min(headLen, 96);
            prefix = new String(headBytes, 0, take, StandardCharsets.UTF_8).trim();
            if (!prefix.isEmpty() && prefix.charAt(0) == '\uFEFF') {
                prefix = prefix.substring(1).trim();
            }
        }
        String lowerPrefix = prefix.toLowerCase(Locale.ROOT);
        if (lowerPrefix.startsWith("<!doctype html")
                || lowerPrefix.startsWith("<html")
                || lowerPrefix.startsWith("<head")
                || lowerPrefix.startsWith("<script")) {
            return false;
        }
        if (expectsHls) {
            return prefix.startsWith("#EXTM3U");
        }
        if (ct.startsWith("text/html")) {
            return false;
        }
        if (lowerPrefix.startsWith("{\"code\":4")
                || lowerPrefix.startsWith("{\"code\":5")
                || lowerPrefix.startsWith("{\"error\"")) {
            return false;
        }
        return true;
    }

    /**
     * Picks the best cached healthy candidate in 0ms when warm TTFB metrics exist, or skips
     * known-dead cooldown lines when selecting an initial default candidate.
     */
    static int selectInstantBestCandidateIndex(
            List<Candidate> candidates, int preferredIndex, long nowElapsedMs) {
        if (candidates == null || candidates.isEmpty()) return -1;
        int bestFastIdx = -1;
        long bestFastMs = Long.MAX_VALUE;
        int firstNonDeadIdx = -1;
        for (Candidate c : candidates) {
            if (c == null || c.url.isEmpty()) continue;
            if (isInDeadCooldown(c.url, nowElapsedMs)) continue;
            if (firstNonDeadIdx < 0) firstNonDeadIdx = c.index;
            Long ms = peekFreshLatencyMs(c.url, nowElapsedMs);
            if (ms != null && ms < bestFastMs) {
                bestFastMs = ms;
                bestFastIdx = c.index;
            }
        }
        if (bestFastIdx >= 0) return bestFastIdx;
        for (Candidate c : candidates) {
            if (c != null && c.index == preferredIndex && !isInDeadCooldown(c.url, nowElapsedMs)) {
                return preferredIndex;
            }
        }
        return firstNonDeadIdx >= 0 ? firstNonDeadIdx : candidates.get(0).index;
    }

    /**
     * Happy-Eyeballs first-winner race: concurrently probes up to {@link #MAX_RACE_CANDIDATES}
     * candidates and returns as soon as the fastest valid stream responds (immediately signaling
     * {@code cancelled} to abort slower connections), or after {@code maxWaitMs}.
     */
    static ProbeResult raceFirstWinner(
            List<Candidate> candidates, long maxWaitMs, TransportProber customProber) {
        if (candidates == null || candidates.isEmpty()) return null;
        final TransportProber prober =
                customProber != null ? customProber : FastStreamRacer::defaultHttpProbe;
        final int count = Math.min(candidates.size(), MAX_RACE_CANDIDATES);
        if (count == 1) {
            return prober.probe(candidates.get(0), new AtomicBoolean(false));
        }

        final AtomicBoolean winnerFound = new AtomicBoolean(false);
        final AtomicReference<ProbeResult> winnerRef = new AtomicReference<>(null);
        final AtomicInteger remaining = new AtomicInteger(count);
        final CountDownLatch doneLatch = new CountDownLatch(1);
        final List<HttpURLConnection> liveConnections =
                Collections.synchronizedList(new ArrayList<HttpURLConnection>(count));

        for (int i = 0; i < count; i++) {
            final Candidate cand = candidates.get(i);
            RACE_POOL.execute(
                    () -> {
                        try {
                            if (winnerFound.get()) return;
                            ProbeResult res =
                                    customProber != null
                                            ? prober.probe(cand, winnerFound)
                                            : httpProbeTracking(cand, winnerFound, liveConnections);
                            if (res != null && res.ok) {
                                if (winnerFound.compareAndSet(false, true)) {
                                    winnerRef.set(res);
                                    doneLatch.countDown();
                                    disconnectAll(liveConnections);
                                }
                            }
                        } finally {
                            if (remaining.decrementAndGet() <= 0) {
                                doneLatch.countDown();
                            }
                        }
                    });
        }

        try {
            doneLatch.await(Math.max(120L, maxWaitMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
        winnerFound.set(true);
        disconnectAll(liveConnections);
        return winnerRef.get();
    }

    /**
     * Concurrently measures ALL passed candidates (up to 8) for interactive "⚡ 测速优选" sheets,
     * returning every candidate's measured millisecond TTFB or failure status sorted by speed.
     */
    static List<ProbeResult> probeAllConcurrently(
            List<Candidate> candidates, long maxWaitMs, TransportProber customProber) {
        if (candidates == null || candidates.isEmpty()) {
            return Collections.emptyList();
        }
        final int count = Math.min(candidates.size(), 8);
        final ProbeResult[] slots = new ProbeResult[count];
        final CountDownLatch latch = new CountDownLatch(count);
        final AtomicBoolean abort = new AtomicBoolean(false);
        final List<HttpURLConnection> liveConnections =
                Collections.synchronizedList(new ArrayList<HttpURLConnection>(count));

        for (int i = 0; i < count; i++) {
            final int slot = i;
            final Candidate cand = candidates.get(i);
            RACE_POOL.execute(
                    () -> {
                        try {
                            slots[slot] =
                                    customProber != null
                                            ? customProber.probe(cand, abort)
                                            : httpProbeTracking(cand, abort, liveConnections);
                        } finally {
                            latch.countDown();
                        }
                    });
        }

        try {
            latch.await(Math.max(300L, maxWaitMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
        abort.set(true);
        disconnectAll(liveConnections);

        List<ProbeResult> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            ProbeResult r = slots[i];
            if (r == null) {
                Candidate c = candidates.get(i);
                recordProbeOutcome(c.url, false, maxWaitMs, safeElapsedRealtime());
                r = new ProbeResult(c.index, c.url, false, maxWaitMs, 0, "超时");
            }
            out.add(r);
        }
        return out;
    }

    private static void disconnectAll(List<HttpURLConnection> list) {
        List<HttpURLConnection> snap;
        synchronized (list) {
            snap = new ArrayList<>(list);
            list.clear();
        }
        for (HttpURLConnection c : snap) {
            if (c != null) {
                try {
                    c.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static ProbeResult defaultHttpProbe(Candidate cand, AtomicBoolean cancelled) {
        return httpProbeTracking(cand, cancelled, null);
    }

    private static ProbeResult httpProbeTracking(
            Candidate cand, AtomicBoolean cancelled, List<HttpURLConnection> trackedConnections) {
        long startNs = System.nanoTime();
        long nowElapsed = safeElapsedRealtime();
        if (cand == null || !Cms.isHttp(cand.url)) {
            return new ProbeResult(
                    cand != null ? cand.index : -1,
                    cand != null ? cand.url : "",
                    false,
                    1L,
                    0,
                    "非HTTP流");
        }
        if (isLoopbackHttpUrl(cand.url)) {
            // Local proxy routes already run in-process; avoid double self-probing loopback.
            return new ProbeResult(cand.index, cand.url, true, 5L, 200, "本地代理");
        }
        HttpURLConnection conn = null;
        try {
            String currentUrl = Cms.normalizeHttp(cand.url);
            for (int hop = 0; hop < 4; hop++) {
                if (cancelled != null && cancelled.get()) {
                    return new ProbeResult(cand.index, cand.url, false, 1L, 0, "已取消");
                }
                URL u = new URL(currentUrl);
                conn = ProxyAddress.openHttpConnection(u, false);
                if (trackedConnections != null) {
                    trackedConnections.add(conn);
                }
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(READ_TIMEOUT_MS);
                conn.setRequestMethod("GET");
                conn.setRequestProperty("Accept-Encoding", "identity");
                conn.setRequestProperty("Range", "bytes=0-1023");
                boolean hasUa = false;
                for (Map.Entry<String, String> h : cand.headers.entrySet()) {
                    if (h.getKey() != null && h.getValue() != null && !h.getValue().isEmpty()) {
                        if ("User-Agent".equalsIgnoreCase(h.getKey())) hasUa = true;
                        conn.setRequestProperty(h.getKey(), h.getValue());
                    }
                }
                if (!hasUa) {
                    conn.setRequestProperty("User-Agent", Cms.USER_AGENT);
                }
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    if (trackedConnections != null) trackedConnections.remove(conn);
                    conn = null;
                    if (loc == null || loc.trim().isEmpty()) {
                        recordProbeOutcome(cand.url, false, elapsedMs(startNs), nowElapsed);
                        return new ProbeResult(
                                cand.index, cand.url, false, elapsedMs(startNs), code, "重定向为空");
                    }
                    currentUrl = Cms.resolve(currentUrl, loc.trim());
                    continue;
                }
                byte[] head = new byte[256];
                int totalRead = 0;
                if (code == 200 || code == 206) {
                    try (InputStream in = conn.getInputStream()) {
                        while (totalRead < head.length) {
                            if (cancelled != null && cancelled.get()) break;
                            int n = in.read(head, totalRead, head.length - totalRead);
                            if (n <= 0) break;
                            totalRead += n;
                            if (totalRead >= 64) break;
                        }
                    }
                }
                long ttfbMs = elapsedMs(startNs);
                boolean valid =
                        isValidStreamPayloadSample(
                                currentUrl, code, conn.getContentType(), head, totalRead);
                recordProbeOutcome(cand.url, valid, ttfbMs, safeElapsedRealtime());
                return new ProbeResult(
                        cand.index,
                        cand.url,
                        valid,
                        ttfbMs,
                        code,
                        valid ? (ttfbMs + "ms") : ("HTTP " + code));
            }
            long ms = elapsedMs(startNs);
            recordProbeOutcome(cand.url, false, ms, safeElapsedRealtime());
            return new ProbeResult(cand.index, cand.url, false, ms, 0, "重定向过多");
        } catch (Throwable err) {
            long ms = elapsedMs(startNs);
            if (cancelled == null || !cancelled.get()) {
                recordProbeOutcome(cand.url, false, ms, safeElapsedRealtime());
            }
            return new ProbeResult(cand.index, cand.url, false, ms, 0, "连接超时");
        } finally {
            if (conn != null) {
                if (trackedConnections != null) trackedConnections.remove(conn);
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static boolean isLoopbackHttpUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isEmpty()) return false;
        if (ProxyAddress.isSourceProxy(rawUrl)) return true;
        try {
            URL u = new URL(Cms.normalizeHttp(rawUrl));
            return ProxyAddress.isLoopbackHost(u.getHost());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static long elapsedMs(long startNs) {
        return Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
    }

    static void executeAsync(Runnable task) {
        if (task != null) {
            RACE_POOL.execute(task);
        }
    }
}
