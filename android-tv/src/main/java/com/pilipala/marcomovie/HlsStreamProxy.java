package com.pilipala.marcomovie;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Loopback HLS proxy with real-time 64 KiB MPEG-TS sync detection (strips fake PNG/GIF/JPEG
 * disguise headers without full-segment buffering), nested playlist/key URI rewriting, and opt-in
 * heuristic discontinuity ad-block stripping.
 */
public final class HlsStreamProxy {
    static final int PROBE_LIMIT = 64 * 1024;
    static final int TS_PACKET_SIZE = 188;
    private static final int MAX_SESSIONS = 64;
    private static final Pattern URI_ATTR = Pattern.compile("URI=\"([^\"]+)\"");
    private static final Pattern EXTINF_DURATION =
            Pattern.compile("^#EXTINF:([0-9]+(?:\\.[0-9]+)?)");
    private static final Pattern BANDWIDTH_ATTR = Pattern.compile("BANDWIDTH=(\\d+)");

    static final long PREFETCH_TTL_MS = 3L * 60L * 1000L;
    private static final int MAX_PREFETCH_PLAYLISTS = 4;
    private static final int MAX_PREFETCH_SEGMENTS = 8;
    private static final int MAX_SINGLE_PLAYLIST_PREFETCH_BYTES = 512 * 1024;
    private static final int MAX_SINGLE_SEGMENT_PREFETCH_BYTES = 2560 * 1024;
    private static final int MAX_TOTAL_PREFETCH_BYTES = 4608 * 1024;

    private static final class PrefetchedBlob {
        final String finalUrl;
        final String contentType;
        final byte[] data;
        final long fetchedAtMs;
        final boolean reusableAsset; // true for #EXT-X-KEY / #EXT-X-MAP init header

        PrefetchedBlob(
                String finalUrl,
                String contentType,
                byte[] data,
                long fetchedAtMs,
                boolean reusableAsset) {
            this.finalUrl = finalUrl;
            this.contentType = contentType;
            this.data = data;
            this.fetchedAtMs = fetchedAtMs;
            this.reusableAsset = reusableAsset;
        }

        boolean isFresh(long nowMs) {
            long age = nowMs - fetchedAtMs;
            return age >= 0L && age <= PREFETCH_TTL_MS;
        }
    }

    private static final Object PREFETCH_LOCK = new Object();
    private static final java.util.concurrent.atomic.AtomicLong PREFETCH_EPOCH =
            new java.util.concurrent.atomic.AtomicLong(0L);
    private static final LinkedHashMap<String, PrefetchedBlob> PREFETCHED_PLAYLISTS =
            new LinkedHashMap<>(8, 0.75f, true);
    private static final LinkedHashMap<String, PrefetchedBlob> PREFETCHED_SEGMENTS =
            new LinkedHashMap<>(12, 0.75f, true);
    private static int prefetchedPlaylistBytesTotal = 0;
    private static int prefetchedSegmentBytesTotal = 0;

    static void clearPrefetchCache() {
        PREFETCH_EPOCH.incrementAndGet();
        synchronized (PREFETCH_LOCK) {
            PREFETCHED_PLAYLISTS.clear();
            PREFETCHED_SEGMENTS.clear();
            prefetchedPlaylistBytesTotal = 0;
            prefetchedSegmentBytesTotal = 0;
        }
    }

    static void clearAllForSpaceSwitch() {
        clearPrefetchCache();
        synchronized (SESSIONS) {
            SESSIONS.clear();
        }
    }

    static String headerFingerprint(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) return "";
        String cookie = "";
        String auth = "";
        String referer = "";
        String ua = "";
        for (Map.Entry<String, String> e : headers.entrySet()) {
            String k = e.getKey();
            String v = e.getValue();
            if (k == null || v == null || v.isEmpty()) continue;
            if (k.equalsIgnoreCase("Cookie")) cookie = v;
            else if (k.equalsIgnoreCase("Authorization")) auth = v;
            else if (k.equalsIgnoreCase("Referer")) referer = v;
            else if (k.equalsIgnoreCase("User-Agent")) ua = v;
        }
        if (cookie.isEmpty() && auth.isEmpty() && referer.isEmpty() && ua.isEmpty()) return "";
        String raw = cookie + "\n" + auth + "\n" + referer + "\n" + ua;
        return Integer.toHexString(raw.hashCode()) + ":" + raw.length();
    }

    private static String prefetchCacheKey(String url, Map<String, String> headers) {
        if (url == null) return "";
        String fp = headerFingerprint(headers);
        return fp.isEmpty() ? url : (url + "|" + fp);
    }

    static boolean isCacheableVodOrMasterPlaylist(String text) {
        if (text == null || !text.contains("#EXTM3U")) return false;
        return text.contains("#EXT-X-STREAM-INF")
                || text.contains("#EXT-X-ENDLIST")
                || text.contains("#EXT-X-PLAYLIST-TYPE:VOD");
    }

    private static void evictToFitBudgetLocked(int incomingBytes) {
        java.util.Iterator<Map.Entry<String, PrefetchedBlob>> segIt =
                PREFETCHED_SEGMENTS.entrySet().iterator();
        while (segIt.hasNext()
                && (prefetchedPlaylistBytesTotal + prefetchedSegmentBytesTotal + incomingBytes
                        > MAX_TOTAL_PREFETCH_BYTES)) {
            PrefetchedBlob evicted = segIt.next().getValue();
            segIt.remove();
            prefetchedSegmentBytesTotal =
                    Math.max(0, prefetchedSegmentBytesTotal - evicted.data.length);
        }
        java.util.Iterator<Map.Entry<String, PrefetchedBlob>> plIt =
                PREFETCHED_PLAYLISTS.entrySet().iterator();
        while (plIt.hasNext()
                && (prefetchedPlaylistBytesTotal + prefetchedSegmentBytesTotal + incomingBytes
                        > MAX_TOTAL_PREFETCH_BYTES)) {
            PrefetchedBlob evicted = plIt.next().getValue();
            plIt.remove();
            prefetchedPlaylistBytesTotal =
                    Math.max(0, prefetchedPlaylistBytesTotal - evicted.data.length);
        }
    }

    private static void putPrefetchedPlaylist(
            String requestUrl,
            String finalUrl,
            Map<String, String> headers,
            byte[] bytes,
            long expectedEpoch,
            AtomicBoolean cancelled) {
        if (requestUrl == null
                || bytes == null
                || bytes.length == 0
                || bytes.length > MAX_SINGLE_PLAYLIST_PREFETCH_BYTES) {
            return;
        }
        if (cancelled != null && cancelled.get()) return;
        String reqKey = prefetchCacheKey(requestUrl, headers);
        String finalKey =
                finalUrl != null && !finalUrl.isEmpty() && !finalUrl.equals(requestUrl)
                        ? prefetchCacheKey(finalUrl, headers)
                        : null;
        long now = System.currentTimeMillis();
        PrefetchedBlob blob =
                new PrefetchedBlob(
                        finalUrl == null || finalUrl.isEmpty() ? requestUrl : finalUrl,
                        "application/vnd.apple.mpegurl",
                        bytes,
                        now,
                        false);
        synchronized (PREFETCH_LOCK) {
            if (PREFETCH_EPOCH.get() != expectedEpoch || (cancelled != null && cancelled.get())) {
                return;
            }
            PrefetchedBlob prevReq = PREFETCHED_PLAYLISTS.remove(reqKey);
            if (prevReq != null) {
                prefetchedPlaylistBytesTotal =
                        Math.max(0, prefetchedPlaylistBytesTotal - prevReq.data.length);
            }
            if (finalKey != null) {
                PrefetchedBlob prevFinal = PREFETCHED_PLAYLISTS.remove(finalKey);
                if (prevFinal != null) {
                    prefetchedPlaylistBytesTotal =
                            Math.max(0, prefetchedPlaylistBytesTotal - prevFinal.data.length);
                }
            }
            int addedSlots = finalKey != null ? 2 : 1;
            int addedBytes = bytes.length * addedSlots;
            java.util.Iterator<Map.Entry<String, PrefetchedBlob>> it =
                    PREFETCHED_PLAYLISTS.entrySet().iterator();
            while (it.hasNext()
                    && PREFETCHED_PLAYLISTS.size() + addedSlots > MAX_PREFETCH_PLAYLISTS) {
                PrefetchedBlob evicted = it.next().getValue();
                it.remove();
                prefetchedPlaylistBytesTotal =
                        Math.max(0, prefetchedPlaylistBytesTotal - evicted.data.length);
            }
            evictToFitBudgetLocked(addedBytes);
            PREFETCHED_PLAYLISTS.put(reqKey, blob);
            prefetchedPlaylistBytesTotal += bytes.length;
            if (finalKey != null) {
                PREFETCHED_PLAYLISTS.put(finalKey, blob);
                prefetchedPlaylistBytesTotal += bytes.length;
            }
        }
    }

    private static PrefetchedBlob takeOrPeekPrefetchedPlaylist(
            String url, Map<String, String> headers, boolean peekOnly) {
        if (url == null) return null;
        String key = prefetchCacheKey(url, headers);
        long now = System.currentTimeMillis();
        synchronized (PREFETCH_LOCK) {
            PrefetchedBlob blob = PREFETCHED_PLAYLISTS.get(key);
            if (blob == null) return null;
            if (!blob.isFresh(now)) {
                PREFETCHED_PLAYLISTS.remove(key);
                prefetchedPlaylistBytesTotal =
                        Math.max(0, prefetchedPlaylistBytesTotal - blob.data.length);
                return null;
            }
            if (!peekOnly) {
                PREFETCHED_PLAYLISTS.remove(key);
                prefetchedPlaylistBytesTotal =
                        Math.max(0, prefetchedPlaylistBytesTotal - blob.data.length);
            }
            return blob;
        }
    }

    private static void putPrefetchedSegment(
            String url,
            Map<String, String> headers,
            String contentType,
            byte[] data,
            boolean reusableAsset,
            long expectedEpoch,
            AtomicBoolean cancelled) {
        if (url == null
                || data == null
                || data.length == 0
                || data.length > MAX_SINGLE_SEGMENT_PREFETCH_BYTES) {
            return;
        }
        if (cancelled != null && cancelled.get()) return;
        String key = prefetchCacheKey(url, headers);
        long now = System.currentTimeMillis();
        synchronized (PREFETCH_LOCK) {
            if (PREFETCH_EPOCH.get() != expectedEpoch || (cancelled != null && cancelled.get())) {
                return;
            }
            PrefetchedBlob prev = PREFETCHED_SEGMENTS.remove(key);
            if (prev != null) {
                prefetchedSegmentBytesTotal =
                        Math.max(0, prefetchedSegmentBytesTotal - prev.data.length);
            }
            java.util.Iterator<Map.Entry<String, PrefetchedBlob>> it =
                    PREFETCHED_SEGMENTS.entrySet().iterator();
            while (it.hasNext() && PREFETCHED_SEGMENTS.size() >= MAX_PREFETCH_SEGMENTS) {
                PrefetchedBlob evicted = it.next().getValue();
                it.remove();
                prefetchedSegmentBytesTotal =
                        Math.max(0, prefetchedSegmentBytesTotal - evicted.data.length);
            }
            evictToFitBudgetLocked(data.length);
            PREFETCHED_SEGMENTS.put(
                    key, new PrefetchedBlob(url, contentType, data, now, reusableAsset));
            prefetchedSegmentBytesTotal += data.length;
        }
    }

    private static PrefetchedBlob takeOrPeekPrefetchedSegment(
            String url, Map<String, String> headers, boolean peekOnly) {
        if (url == null) return null;
        String key = prefetchCacheKey(url, headers);
        long now = System.currentTimeMillis();
        synchronized (PREFETCH_LOCK) {
            PrefetchedBlob blob = PREFETCHED_SEGMENTS.get(key);
            if (blob == null) return null;
            if (!blob.isFresh(now)) {
                PREFETCHED_SEGMENTS.remove(key);
                prefetchedSegmentBytesTotal =
                        Math.max(0, prefetchedSegmentBytesTotal - blob.data.length);
                return null;
            }
            if (!peekOnly && !blob.reusableAsset) {
                PREFETCHED_SEGMENTS.remove(key);
                prefetchedSegmentBytesTotal =
                        Math.max(0, prefetchedSegmentBytesTotal - blob.data.length);
            }
            return blob;
        }
    }

    /**
     * Pure-JVM master playlist selector: resolves the highest-bandwidth {@code #EXT-X-STREAM-INF}
     * variant URL (matching Media3's VOD highest-bitrate selection), or returns {@code ""} when
     * {@code playlistText} is already a media playlist.
     */
    static String selectHighestBandwidthVariantUrl(String playlistText, String baseUrl) {
        if (playlistText == null || !playlistText.contains("#EXT-X-STREAM-INF")) return "";
        String[] lines = playlistText.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        String bestUrl = "";
        long bestBandwidth = -1L;
        boolean awaitingUri = false;
        long pendingBw = 0L;
        for (String raw : lines) {
            String t = raw.trim();
            if (t.isEmpty()) continue;
            if (t.startsWith("#EXT-X-STREAM-INF")) {
                awaitingUri = true;
                pendingBw = 0L;
                Matcher m = BANDWIDTH_ATTR.matcher(t);
                if (m.find()) {
                    try {
                        pendingBw = Long.parseLong(m.group(1));
                    } catch (NumberFormatException ignored) {
                    }
                }
            } else if (awaitingUri && !t.startsWith("#")) {
                awaitingUri = false;
                String resolved = resolveUrl(baseUrl, t);
                if (Cms.isHttp(resolved) && pendingBw >= bestBandwidth) {
                    bestBandwidth = pendingBw;
                    bestUrl = resolved;
                }
            } else if (t.startsWith("#")) {
                // ignore other comment/tag lines
            }
        }
        return bestUrl;
    }

    static final class SelectedPrefetchTarget {
        final String url;
        final boolean reusableAsset;

        SelectedPrefetchTarget(String url, boolean reusableAsset) {
            this.url = url;
            this.reusableAsset = reusableAsset;
        }
    }

    /**
     * Pure-JVM Intro-aware HLS segment selector: skips media segments strictly prior to {@code
     * startOffsetSec} (e.g. a 90s configured Intro Skip!) while preserving the active {@code
     * #EXT-X-KEY} and {@code #EXT-X-MAP} init header at that offset, then selects up to {@code
     * maxMediaSegments} media segments starting right at {@code startOffsetSec}.
     */
    static List<SelectedPrefetchTarget> selectPrefetchTargets(
            String mediaPlaylistText,
            String baseUrl,
            boolean stripAds,
            int startOffsetSec,
            int maxMediaSegments) {
        if (mediaPlaylistText == null || maxMediaSegments <= 0) {
            return Collections.emptyList();
        }
        String[] rawLines =
                mediaPlaylistText.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        List<String> lines = new ArrayList<>(rawLines.length);
        Collections.addAll(lines, rawLines);
        if (stripAds) {
            lines = stripDiscontinuityAds(lines, baseUrl);
        }

        String activeKeyUrl = "";
        String activeMapUrl = "";
        double cumulativeSec = 0.0;
        double pendingDur = 0.0;
        double targetSec = Math.max(0, startOffsetSec);

        List<SelectedPrefetchTarget> targets = new ArrayList<>();
        List<String> allMediaFallback = new ArrayList<>();
        String firstKeyFallback = "";
        String firstMapFallback = "";
        boolean startedCollecting = false;
        boolean nextIsByteRange = false;
        int mediaCollected = 0;

        for (String raw : lines) {
            String t = raw.trim();
            if (t.isEmpty()) continue;
            if (t.startsWith("#EXT-X-BYTERANGE:")) {
                nextIsByteRange = true;
                continue;
            }
            if (t.startsWith("#EXT-X-KEY:")) {
                Matcher km = URI_ATTR.matcher(t);
                if (km.find()) {
                    String ku = resolveUrl(baseUrl, km.group(1));
                    if (Cms.isHttp(ku)) {
                        activeKeyUrl = ku;
                        if (firstKeyFallback.isEmpty()) firstKeyFallback = ku;
                        if (startedCollecting) {
                            addUniqueTarget(targets, ku, true);
                        }
                    }
                } else if (t.contains("METHOD=NONE")) {
                    activeKeyUrl = "";
                }
                continue;
            }
            if (t.startsWith("#EXT-X-MAP:")) {
                if (t.toUpperCase(Locale.ROOT).contains("BYTERANGE=")) {
                    activeMapUrl = "";
                    continue;
                }
                Matcher mm = URI_ATTR.matcher(t);
                if (mm.find()) {
                    String mu = resolveUrl(baseUrl, mm.group(1));
                    if (Cms.isHttp(mu)) {
                        activeMapUrl = mu;
                        if (firstMapFallback.isEmpty()) firstMapFallback = mu;
                        if (startedCollecting) {
                            addUniqueTarget(targets, mu, true);
                        }
                    }
                }
                continue;
            }
            if (t.startsWith("#EXTINF:")) {
                Matcher dm = EXTINF_DURATION.matcher(t);
                if (dm.find()) {
                    try {
                        pendingDur = Math.max(0.0, Double.parseDouble(dm.group(1)));
                    } catch (NumberFormatException ignored) {
                        pendingDur = 0.0;
                    }
                }
                continue;
            }
            if (t.startsWith("#")) continue;

            String segUrl = resolveUrl(baseUrl, t);
            double segEnd = cumulativeSec + (pendingDur > 0.0 ? pendingDur : 4.0);
            pendingDur = 0.0;
            boolean byteRangeSlice = nextIsByteRange;
            nextIsByteRange = false;
            if (!Cms.isHttp(segUrl) || byteRangeSlice) {
                cumulativeSec = segEnd;
                continue;
            }
            if (allMediaFallback.size() < maxMediaSegments) {
                allMediaFallback.add(segUrl);
            }
            if (!startedCollecting && segEnd > targetSec) {
                startedCollecting = true;
                if (!activeKeyUrl.isEmpty()) addUniqueTarget(targets, activeKeyUrl, true);
                if (!activeMapUrl.isEmpty()) addUniqueTarget(targets, activeMapUrl, true);
            }
            if (startedCollecting && mediaCollected < maxMediaSegments) {
                addUniqueTarget(targets, segUrl, false);
                mediaCollected++;
                if (mediaCollected >= maxMediaSegments) break;
            }
            cumulativeSec = segEnd;
        }

        if (mediaCollected == 0 && !allMediaFallback.isEmpty()) {
            if (!firstKeyFallback.isEmpty()) addUniqueTarget(targets, firstKeyFallback, true);
            if (!firstMapFallback.isEmpty()) addUniqueTarget(targets, firstMapFallback, true);
            for (String seg : allMediaFallback) {
                addUniqueTarget(targets, seg, false);
            }
        }
        return targets;
    }

    private static void addUniqueTarget(
            List<SelectedPrefetchTarget> list, String url, boolean reusable) {
        for (SelectedPrefetchTarget existing : list) {
            if (existing.url.equals(url)) return;
        }
        list.add(new SelectedPrefetchTarget(url, reusable));
    }

    /**
     * Pre-caches the next episode's HLS playlist (following master variant if needed) and up to
     * {@code maxMediaSegments} starting at {@code startOffsetSec}. Aborts immediately on {@code
     * cancelled.get()} so main-player rebuffering never competes for bandwidth.
     */
    static int prefetchHeadSegments(
            String playlistUrl,
            Map<String, String> headers,
            boolean stripAds,
            int startOffsetSec,
            int maxMediaSegments,
            int maxTotalBytes,
            AtomicBoolean cancelled) {
        if (!Cms.isHttp(playlistUrl) || maxMediaSegments <= 0 || maxTotalBytes <= 0) return 0;
        if (cancelled != null && cancelled.get()) return 0;
        final long epochSnap = PREFETCH_EPOCH.get();
        int totalFetched = 0;
        try {
            String currentPlaylistUrl = playlistUrl;
            String mediaPlaylistText = null;
            String mediaBaseUrl = playlistUrl;

            for (int depth = 0; depth < 2; depth++) {
                if ((cancelled != null && cancelled.get()) || PREFETCH_EPOCH.get() != epochSnap) {
                    return totalFetched;
                }
                try (MediaDiskCache.UpstreamCall up =
                        MediaDiskCache.openUpstreamCall(currentPlaylistUrl, headers, null)) {
                    if (up.response.code() >= 400 || up.response.body() == null) {
                        return totalFetched;
                    }
                    String finalUrl = up.response.request().url().toString();
                    byte[] raw =
                            readAllCancellable(
                                    up.response.body().byteStream(),
                                    MAX_SINGLE_PLAYLIST_PREFETCH_BYTES,
                                    up.call,
                                    cancelled);
                    if (raw == null || raw.length == 0) return totalFetched;
                    totalFetched += raw.length;
                    String text = new String(raw, StandardCharsets.UTF_8);
                    if (!isCacheableVodOrMasterPlaylist(text)) {
                        return totalFetched;
                    }
                    putPrefetchedPlaylist(
                            currentPlaylistUrl, finalUrl, headers, raw, epochSnap, cancelled);
                    String variant = selectHighestBandwidthVariantUrl(text, finalUrl);
                    if (!variant.isEmpty() && depth == 0) {
                        currentPlaylistUrl = variant;
                        continue;
                    }
                    mediaPlaylistText = text;
                    mediaBaseUrl = finalUrl;
                    break;
                }
            }

            if (mediaPlaylistText == null
                    || (cancelled != null && cancelled.get())
                    || PREFETCH_EPOCH.get() != epochSnap) {
                return totalFetched;
            }
            List<SelectedPrefetchTarget> targets =
                    selectPrefetchTargets(
                            mediaPlaylistText,
                            mediaBaseUrl,
                            stripAds,
                            startOffsetSec,
                            maxMediaSegments);
            int remainingBudget = Math.min(maxTotalBytes, MAX_TOTAL_PREFETCH_BYTES);
            for (SelectedPrefetchTarget target : targets) {
                if ((cancelled != null && cancelled.get())
                        || PREFETCH_EPOCH.get() != epochSnap
                        || Thread.currentThread().isInterrupted()
                        || remainingBudget <= 32 * 1024) {
                    break;
                }
                int cap = Math.min(remainingBudget, MAX_SINGLE_SEGMENT_PREFETCH_BYTES);
                try (MediaDiskCache.UpstreamCall segUp =
                        MediaDiskCache.openUpstreamCall(target.url, headers, null)) {
                    if (segUp.response.code() != 200 || segUp.response.body() == null) continue;
                    long cl = parseOkHttpContentLength(segUp.response);
                    if (cl > cap) continue;
                    byte[] segBytes =
                            readAllCancellable(
                                    segUp.response.body().byteStream(), cap, segUp.call, cancelled);
                    if (segBytes != null && segBytes.length > 0) {
                        putPrefetchedSegment(
                                target.url,
                                headers,
                                segUp.response.header("Content-Type"),
                                segBytes,
                                target.reusableAsset,
                                epochSnap,
                                cancelled);
                        totalFetched += segBytes.length;
                        remainingBudget -= segBytes.length;
                    }
                } catch (IOException ignoredSeg) {
                    // Segment too large or aborted — stop prefetching further segments cleanly
                    break;
                }
            }
            return totalFetched;
        } catch (Throwable ignored) {
            return totalFetched;
        }
    }

    private static byte[] readAllCancellable(
            InputStream in, int maxBytes, okhttp3.Call call, AtomicBoolean cancelled)
            throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(16384);
        byte[] buf = new byte[16384];
        int n;
        int total = 0;
        while ((n = in.read(buf)) != -1) {
            if ((cancelled != null && cancelled.get()) || Thread.currentThread().isInterrupted()) {
                if (call != null) call.cancel();
                return null;
            }
            if (n > 0) {
                total += n;
                if (total > maxBytes) {
                    if (call != null) call.cancel();
                    throw new IOException("Prefetch item exceeds cap");
                }
                out.write(buf, 0, n);
            }
        }
        return out.toByteArray();
    }

    static final class Session {
        final String id;
        final Map<String, String> headers;
        final boolean stripAds;
        final ConcurrentHashMap<Integer, String> idToUrl = new ConcurrentHashMap<>();
        final ConcurrentHashMap<String, Integer> urlToId = new ConcurrentHashMap<>();
        final AtomicInteger nextId = new AtomicInteger(0);

        Session(String id, Map<String, String> headers, boolean stripAds) {
            this.id = id;
            this.headers =
                    headers == null
                            ? Collections.emptyMap()
                            : Collections.unmodifiableMap(new LinkedHashMap<>(headers));
            this.stripAds = stripAds;
        }

        int registerUrl(String url) {
            Integer existing = urlToId.get(url);
            if (existing != null) return existing;
            int assigned = nextId.getAndIncrement();
            Integer raced = urlToId.putIfAbsent(url, assigned);
            if (raced != null) return raced;
            idToUrl.put(assigned, url);
            return assigned;
        }

        String resolveId(int index) {
            return idToUrl.get(index);
        }
    }

    private static final Map<String, Session> SESSIONS =
            Collections.synchronizedMap(
                    new LinkedHashMap<String, Session>(32, 0.75f, true) {
                        @Override
                        protected boolean removeEldestEntry(Map.Entry<String, Session> eldest) {
                            return size() > MAX_SESSIONS;
                        }
                    });

    private HlsStreamProxy() {}

    public static boolean isHlsPlaylistPath(String path) {
        return "/hls".equals(path) || "/hls.m3u8".equals(path);
    }

    public static boolean isHlsSegmentPath(String path) {
        return "/seg".equals(path) || (path != null && path.startsWith("/seg."));
    }

    public static boolean isHlsRoutePath(String path) {
        return isHlsPlaylistPath(path) || isHlsSegmentPath(path);
    }

    static String segmentRouteForUrl(String resolvedUrl, boolean raw) {
        if (resolvedUrl != null && !resolvedUrl.isEmpty()) {
            String clean = resolvedUrl.split("[?#]", 2)[0].toLowerCase(Locale.ROOT);
            if (clean.endsWith(".m4s")) return "/seg.m4s";
            if (clean.endsWith(".mp4") || clean.endsWith(".cmfv") || clean.endsWith(".cmfa")) {
                return "/seg.mp4";
            }
            if (clean.endsWith(".aac")) return "/seg.aac";
            if (clean.endsWith(".mp3")) return "/seg.mp3";
            if (clean.endsWith(".ac3") || clean.endsWith(".eac3")) return "/seg.ac3";
            if (clean.endsWith(".vtt")) return "/seg.vtt";
            if (clean.endsWith(".key")) return "/seg.key";
        }
        return raw ? "/seg.bin" : "/seg.ts";
    }

    public static boolean looksLikeHls(String url, String declaredMime) {
        if (declaredMime != null && declaredMime.toLowerCase(Locale.ROOT).contains("mpegurl")) {
            return true;
        }
        if (url == null || !Cms.isHttp(url)) return false;
        String lower = url.toLowerCase(Locale.ROOT);
        if (ProxyAddress.isLoopbackHost(safeHost(url))
                && (lower.contains("/hls?")
                        || lower.contains("/hls.m3u8?")
                        || lower.contains("/seg?")
                        || lower.contains("/seg."))) {
            return false;
        }
        String path = lower.split("[?#]", 2)[0];
        return path.endsWith(".m3u8")
                || path.endsWith(".m3u")
                || lower.contains(".m3u8?")
                || lower.contains(".m3u8&");
    }

    private static String safeHost(String url) {
        try {
            return new URI(url).getHost();
        } catch (Exception ignored) {
            return "";
        }
    }

    public static String register(
            String playlistUrl, Map<String, String> headers, boolean stripAds) {
        LocalProxy.hlsRouteHandler = HlsStreamProxy::handle;
        String sid = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        Session session = new Session(sid, headers, stripAds);
        int rootId = session.registerUrl(playlistUrl);
        SESSIONS.put(sid, session);
        return buildLocalUrl("/hls.m3u8", sid, rootId, false);
    }

    static String buildLocalUrl(String route, String sid, int targetId, boolean raw) {
        StringBuilder sb =
                new StringBuilder(ProxyAddress.base())
                        .append(route)
                        .append("?sid=")
                        .append(sid)
                        .append("&t=")
                        .append(targetId);
        if (raw) sb.append("&raw=1");
        String tok = ProxyAddress.token;
        if (tok != null && !tok.isEmpty()) {
            sb.append("&_mm_token=").append(tok);
        }
        return sb.toString();
    }

    /**
     * Locates the first MPEG-TS sync byte ({@code 0x47}) aligned on a 188-byte packet stride.
     * Returns {@code 0} if the buffer already begins with TS packets or if no valid TS sync stride
     * is present (e.g., fMP4 / AAC / WebVTT segments).
     */
    public static int findTsSyncOffset(byte[] buf, int length) {
        if (buf == null || length <= 0) return 0;
        int limit = Math.min(buf.length, Math.min(length, PROBE_LIMIT));
        if (limit >= TS_PACKET_SIZE * 2 + 1) {
            int maxStart = limit - TS_PACKET_SIZE * 2 - 1;
            for (int i = 0; i <= maxStart; i++) {
                if ((buf[i] & 0xFF) == 0x47
                        && (buf[i + TS_PACKET_SIZE] & 0xFF) == 0x47
                        && (buf[i + TS_PACKET_SIZE * 2] & 0xFF) == 0x47) {
                    return i;
                }
            }
        }
        if (limit >= TS_PACKET_SIZE + 1) {
            int maxStart = limit - TS_PACKET_SIZE - 1;
            for (int i = 0; i <= maxStart; i++) {
                if ((buf[i] & 0xFF) == 0x47 && (buf[i + TS_PACKET_SIZE] & 0xFF) == 0x47) {
                    return i;
                }
            }
        }
        return 0;
    }

    static String resolveUrl(String baseUrl, String relative) {
        if (relative == null) return "";
        String trimmed = relative.trim();
        if (trimmed.isEmpty()) return "";
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed;
        try {
            return new URL(new URL(baseUrl), trimmed).toString();
        } catch (Exception ignored) {
            return trimmed;
        }
    }

    interface LinkRewriter {
        String rewrite(String resolvedUrl, boolean playlist, boolean raw);
    }

    static String rewritePlaylist(
            String content, String baseUrl, boolean stripAds, LinkRewriter rewriter) {
        if (content == null) return "";
        String[] rawLines = content.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        List<String> lines = new ArrayList<>(rawLines.length);
        Collections.addAll(lines, rawLines);
        if (stripAds) {
            lines = stripDiscontinuityAds(lines, baseUrl);
        }
        StringBuilder out = new StringBuilder(content.length() + 512);
        boolean nextIsVariantPlaylist = false;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            String trimmed = line.trim();
            if (i > 0) out.append('\n');
            if (trimmed.isEmpty()) {
                out.append(line);
                continue;
            }
            if (trimmed.startsWith("#")) {
                if (trimmed.startsWith("#EXT-X-STREAM-INF")) {
                    nextIsVariantPlaylist = true;
                }
                if (trimmed.contains("URI=\"")) {
                    boolean isMediaPlaylistTag =
                            trimmed.startsWith("#EXT-X-MEDIA")
                                    || trimmed.startsWith("#EXT-X-I-FRAME-STREAM-INF");
                    Matcher m = URI_ATTR.matcher(line);
                    StringBuffer sb = new StringBuffer();
                    while (m.find()) {
                        String resolved = resolveUrl(baseUrl, m.group(1));
                        boolean isPlaylist =
                                isMediaPlaylistTag
                                        && resolved.toLowerCase(Locale.ROOT).contains(".m3u");
                        String replacement =
                                Cms.isHttp(resolved)
                                        ? rewriter.rewrite(resolved, isPlaylist, !isPlaylist)
                                        : m.group(1);
                        m.appendReplacement(
                                sb, Matcher.quoteReplacement("URI=\"" + replacement + "\""));
                    }
                    m.appendTail(sb);
                    out.append(sb);
                } else {
                    out.append(line);
                }
            } else {
                String resolved = resolveUrl(baseUrl, trimmed);
                if (Cms.isHttp(resolved)) {
                    boolean isPlaylist =
                            nextIsVariantPlaylist
                                    || resolved.split("[?#]", 2)[0]
                                            .toLowerCase(Locale.ROOT)
                                            .endsWith(".m3u8");
                    out.append(rewriter.rewrite(resolved, isPlaylist, false));
                } else {
                    out.append(line);
                }
                nextIsVariantPlaylist = false;
            }
        }
        return out.toString();
    }

    private static final class SegmentBlock {
        final List<String> lines = new ArrayList<>();
        int segmentCount;
        double durationSec;
        boolean adUrlHint;
        String hostPathPrefix = "";
        String keySignature = "NONE";
        boolean entryRecorded;
        String entryKeySignature = "NONE";
        String entryKeyLine;
        String exitKeySignature = "NONE";
        String namePatternSignature = "";
    }

    /**
     * Conservative VOD discontinuity ad-block filter. Only removes bounded short blocks (<= 60s, <=
     * 20 segments) separated by {@code #EXT-X-DISCONTINUITY} whose host/directory prefix, {@code
     * #EXT-X-KEY} encryption signature, or segment filename pattern differs from the dominant
     * feature-film blocks or whose segment URLs match explicit ad markers. Never removes more than
     * 40% of total playlist duration.
     */
    static List<String> stripDiscontinuityAds(List<String> lines, String baseUrl) {
        boolean isVod = false;
        boolean hasDiscontinuity = false;
        for (String line : lines) {
            String t = line.trim();
            if ("#EXT-X-ENDLIST".equals(t) || "#EXT-X-PLAYLIST-TYPE:VOD".equals(t)) {
                isVod = true;
            } else if ("#EXT-X-DISCONTINUITY".equals(t)) {
                hasDiscontinuity = true;
            }
        }
        if (!isVod || !hasDiscontinuity) return lines;

        List<String> header = new ArrayList<>();
        List<String> footer = new ArrayList<>();
        List<SegmentBlock> blocks = new ArrayList<>();
        SegmentBlock current = null;
        boolean inFooter = false;
        double pendingDuration = 0.0;
        String activeKeySignature = "NONE";
        String activeKeyLine = null;
        String pendingIntraKeyLine = null;

        for (String line : lines) {
            String t = line.trim();
            if ("#EXT-X-ENDLIST".equals(t)) {
                inFooter = true;
                footer.add(line);
                continue;
            }
            if (inFooter) {
                footer.add(line);
                continue;
            }
            if ("#EXT-X-DISCONTINUITY".equals(t)) {
                pendingIntraKeyLine = null;
                current = new SegmentBlock();
                current.keySignature = activeKeySignature;
                current.exitKeySignature = activeKeySignature;
                blocks.add(current);
                pendingDuration = 0.0;
                continue;
            }
            if (t.startsWith("#EXT-X-KEY:")) {
                activeKeySignature = parseExtXKeySignature(t, baseUrl);
                activeKeyLine = "NONE".equals(activeKeySignature) ? null : line;
                if (current != null && current.entryRecorded) {
                    // Defer emitting an intra-block #EXT-X-KEY until a segment in the SAME block
                    // actually consumes it; if #EXT-X-DISCONTINUITY follows immediately, this key
                    // belongs to the upcoming block and must not taint the current block.
                    pendingIntraKeyLine = line;
                }
                continue;
            }
            boolean isSegmentMeta =
                    t.startsWith("#EXTINF:")
                            || t.startsWith("#EXT-X-BYTERANGE:")
                            || t.startsWith("#EXT-X-PROGRAM-DATE-TIME:");
            boolean isSegmentUri = !t.isEmpty() && !t.startsWith("#");
            if (current == null && (isSegmentMeta || isSegmentUri)) {
                current = new SegmentBlock();
                current.keySignature = activeKeySignature;
                current.exitKeySignature = activeKeySignature;
                blocks.add(current);
            }
            if (current == null) {
                header.add(line);
                continue;
            }
            if (isSegmentMeta || isSegmentUri) {
                if (!current.entryRecorded) {
                    current.entryRecorded = true;
                    current.entryKeySignature = activeKeySignature;
                    current.entryKeyLine = activeKeyLine;
                    current.keySignature = activeKeySignature;
                    current.exitKeySignature = activeKeySignature;
                } else if (pendingIntraKeyLine != null) {
                    current.lines.add(pendingIntraKeyLine);
                    pendingIntraKeyLine = null;
                    current.exitKeySignature = activeKeySignature;
                }
            }
            current.lines.add(line);
            if (t.startsWith("#EXTINF:")) {
                Matcher m = EXTINF_DURATION.matcher(t);
                if (m.find()) {
                    try {
                        pendingDuration = Double.parseDouble(m.group(1));
                    } catch (NumberFormatException ignored) {
                        pendingDuration = 0.0;
                    }
                }
            } else if (isSegmentUri) {
                current.segmentCount++;
                current.durationSec += pendingDuration;
                pendingDuration = 0.0;
                current.exitKeySignature = activeKeySignature;
                String resolved = resolveUrl(baseUrl, t);
                if (current.hostPathPrefix.isEmpty()) {
                    current.hostPathPrefix = urlPrefixSignature(resolved);
                }
                if (current.namePatternSignature.isEmpty()) {
                    current.namePatternSignature = segmentFilenameSignature(resolved);
                }
                String lower = resolved.toLowerCase(Locale.ROOT);
                if (lower.contains("/ad/")
                        || lower.contains("/ads/")
                        || lower.contains("adjump")
                        || lower.contains("advert")
                        || lower.contains("_ad_")
                        || lower.contains("-ad-")) {
                    current.adUrlHint = true;
                }
            }
        }
        if (blocks.size() < 2) return lines;

        Map<String, Double> prefixDurations = new LinkedHashMap<>();
        Map<String, Double> keyDurations = new LinkedHashMap<>();
        Map<String, Double> nameDurations = new LinkedHashMap<>();
        double totalDuration = 0.0;
        for (SegmentBlock b : blocks) {
            totalDuration += b.durationSec;
            if (!b.hostPathPrefix.isEmpty()) {
                Double prev = prefixDurations.get(b.hostPathPrefix);
                prefixDurations.put(b.hostPathPrefix, (prev == null ? 0.0 : prev) + b.durationSec);
            }
            if (!b.keySignature.isEmpty()) {
                Double prevK = keyDurations.get(b.keySignature);
                keyDurations.put(b.keySignature, (prevK == null ? 0.0 : prevK) + b.durationSec);
            }
            if (!b.namePatternSignature.isEmpty()) {
                Double prevN = nameDurations.get(b.namePatternSignature);
                nameDurations.put(
                        b.namePatternSignature, (prevN == null ? 0.0 : prevN) + b.durationSec);
            }
        }
        if (totalDuration <= 0.0) return lines;

        String dominantPrefix = "";
        double dominantDuration = -1.0;
        for (Map.Entry<String, Double> entry : prefixDurations.entrySet()) {
            if (entry.getValue() > dominantDuration) {
                dominantDuration = entry.getValue();
                dominantPrefix = entry.getKey();
            }
        }
        String dominantKey = "";
        double dominantKeyDuration = -1.0;
        for (Map.Entry<String, Double> entry : keyDurations.entrySet()) {
            if (entry.getValue() > dominantKeyDuration) {
                dominantKeyDuration = entry.getValue();
                dominantKey = entry.getKey();
            }
        }
        String dominantNamePat = "";
        double dominantNameDuration = -1.0;
        for (Map.Entry<String, Double> entry : nameDurations.entrySet()) {
            if (entry.getValue() > dominantNameDuration) {
                dominantNameDuration = entry.getValue();
                dominantNamePat = entry.getKey();
            }
        }

        List<SegmentBlock> kept = new ArrayList<>();
        double removedDuration = 0.0;
        for (int i = 0; i < blocks.size(); i++) {
            SegmentBlock b = blocks.get(i);
            boolean shortBlock =
                    b.segmentCount > 0 && b.segmentCount <= 20 && b.durationSec <= 60.0;
            boolean foreignPrefix =
                    !dominantPrefix.isEmpty()
                            && !b.hostPathPrefix.isEmpty()
                            && !dominantPrefix.equals(b.hostPathPrefix);
            boolean keyMismatch =
                    dominantKeyDuration >= totalDuration * 0.60
                            && !dominantKey.isEmpty()
                            && !b.keySignature.isEmpty()
                            && !dominantKey.equals(b.keySignature);
            boolean namePatternMismatch =
                    dominantNameDuration >= totalDuration * 0.60
                            && !dominantNamePat.isEmpty()
                            && !b.namePatternSignature.isEmpty()
                            && !dominantNamePat.equals(b.namePatternSignature);
            boolean likelyAd =
                    shortBlock
                            && (b.adUrlHint
                                    || keyMismatch
                                    || (i > 0 && (foreignPrefix || namePatternMismatch)));
            if (likelyAd) {
                removedDuration += b.durationSec;
            } else {
                kept.add(b);
            }
        }
        if (kept.isEmpty() || removedDuration <= 0.0 || removedDuration > totalDuration * 0.40) {
            return lines;
        }
        List<String> rebuilt = new ArrayList<>(lines.size());
        rebuilt.addAll(header);
        String emittedKeySig = "NONE";
        for (int i = 0; i < kept.size(); i++) {
            SegmentBlock b = kept.get(i);
            if (i > 0) rebuilt.add("#EXT-X-DISCONTINUITY");
            if (b.entryRecorded && !b.entryKeySignature.equals(emittedKeySig)) {
                if (b.entryKeyLine != null && !"NONE".equals(b.entryKeySignature)) {
                    rebuilt.add(b.entryKeyLine);
                } else {
                    rebuilt.add("#EXT-X-KEY:METHOD=NONE");
                }
                emittedKeySig = b.entryKeySignature;
            }
            rebuilt.addAll(b.lines);
            if (b.entryRecorded) {
                emittedKeySig = b.exitKeySignature;
            }
        }
        rebuilt.addAll(footer);
        return rebuilt;
    }

    private static String parseExtXKeySignature(String tagLine, String baseUrl) {
        if (tagLine == null) return "NONE";
        String upper = tagLine.toUpperCase(Locale.ROOT);
        if (upper.contains("METHOD=NONE")) return "NONE";
        Matcher um = URI_ATTR.matcher(tagLine);
        if (um.find()) {
            String rawUri = um.group(1);
            String resolved = resolveUrl(baseUrl, rawUri);
            int q = resolved.indexOf('?');
            String clean = q >= 0 ? resolved.substring(0, q) : resolved;
            return "KEY:" + clean;
        }
        return "KEY:INLINE";
    }

    private static String segmentFilenameSignature(String resolvedUrl) {
        if (resolvedUrl == null || resolvedUrl.isEmpty()) return "";
        try {
            String clean = resolvedUrl.split("[?#]", 2)[0];
            int slash = clean.lastIndexOf('/');
            String file = slash >= 0 ? clean.substring(slash + 1) : clean;
            if (file.isEmpty()) return "";
            int dot = file.lastIndexOf('.');
            String stem = dot > 0 ? file.substring(0, dot) : file;
            String ext = dot > 0 ? file.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
            if (stem.matches("\\d+")) {
                return "num:" + (stem.length() >= 8 ? "long" : "seq") + ":" + ext;
            }
            if (stem.matches("(?i)[0-9a-f]{16,64}")) {
                return "hex:" + stem.length() + ":" + ext;
            }
            String prefix = stem.replaceAll("\\d+$", "");
            if (prefix.length() > 8) prefix = prefix.substring(0, 8);
            return "stem:" + prefix.toLowerCase(Locale.ROOT) + ":" + ext;
        } catch (Exception ignored) {
            return "";
        }
    }

    private static String urlPrefixSignature(String url) {
        try {
            URI u = new URI(url);
            String host = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
            String path = u.getPath() == null ? "/" : u.getPath();
            int slash = path.lastIndexOf('/');
            String dir = slash > 0 ? path.substring(0, slash) : "/";
            return host + dir;
        } catch (Exception ignored) {
            return "";
        }
    }

    static boolean handle(
            String path,
            String method,
            Map<String, String> queryParams,
            Map<String, String> requestHeaders,
            OutputStream out)
            throws IOException {
        String sid = queryParams.get("sid");
        String targetStr = queryParams.get("t");
        if (sid == null || targetStr == null) {
            LocalProxy.simple(out, 400, "Missing HLS session parameters");
            return false;
        }
        Session session = SESSIONS.get(sid);
        if (session == null) {
            LocalProxy.simple(out, 404, "HLS session expired");
            return false;
        }
        int targetId;
        try {
            targetId = Integer.parseInt(targetStr);
        } catch (NumberFormatException invalid) {
            LocalProxy.simple(out, 400, "Invalid HLS target");
            return false;
        }
        String targetUrl = session.resolveId(targetId);
        if (targetUrl == null || !Cms.isHttp(targetUrl)) {
            LocalProxy.simple(out, 404, "HLS target not found");
            return false;
        }
        if (isHlsPlaylistPath(path)) {
            return servePlaylist(session, targetUrl, method, out);
        }
        boolean raw = "1".equals(queryParams.get("raw"));
        return serveSegment(session, targetUrl, method, raw, requestHeaders, out);
    }

    private static boolean servePlaylist(
            Session session, String targetUrl, String method, OutputStream out) throws IOException {
        PrefetchedBlob cachedPl =
                takeOrPeekPrefetchedPlaylist(
                        targetUrl, session.headers, "HEAD".equalsIgnoreCase(method));
        if (cachedPl != null && cachedPl.data != null && cachedPl.data.length > 0) {
            String text = new String(cachedPl.data, StandardCharsets.UTF_8);
            String rewritten =
                    rewritePlaylist(
                            text,
                            cachedPl.finalUrl,
                            session.stripAds,
                            (resolved, isPlaylist, isRaw) -> {
                                int id = session.registerUrl(resolved);
                                return buildLocalUrl(
                                        isPlaylist
                                                ? "/hls.m3u8"
                                                : segmentRouteForUrl(resolved, isRaw),
                                        session.id,
                                        id,
                                        isRaw);
                            });
            byte[] payload = rewritten.getBytes(StandardCharsets.UTF_8);
            String headers =
                    "HTTP/1.1 200 OK\r\n"
                            + "Content-Type: application/vnd.apple.mpegurl; charset=utf-8\r\n"
                            + "Cache-Control: no-store\r\n"
                            + "Connection: close\r\n"
                            + "Content-Length: "
                            + payload.length
                            + "\r\n\r\n";
            out.write(headers.getBytes(StandardCharsets.ISO_8859_1));
            if (!"HEAD".equals(method)) {
                out.write(payload);
            }
            out.flush();
            return false;
        }
        try (MediaDiskCache.UpstreamCall up =
                MediaDiskCache.openUpstreamCall(targetUrl, session.headers, null)) {
            int code = up.response.code();
            String finalUrl = up.response.request().url().toString();
            if (code >= 400) {
                LocalProxy.simple(out, code, "Upstream playlist HTTP " + code);
                return false;
            }
            okhttp3.ResponseBody body = up.response.body();
            byte[] rawBytes =
                    body != null ? readAllBounded(body.byteStream(), 8 * 1024 * 1024) : new byte[0];
            String text = new String(rawBytes, StandardCharsets.UTF_8);
            String rewritten =
                    rewritePlaylist(
                            text,
                            finalUrl,
                            session.stripAds,
                            (resolved, isPlaylist, isRaw) -> {
                                int id = session.registerUrl(resolved);
                                return buildLocalUrl(
                                        isPlaylist
                                                ? "/hls.m3u8"
                                                : segmentRouteForUrl(resolved, isRaw),
                                        session.id,
                                        id,
                                        isRaw);
                            });
            byte[] payload = rewritten.getBytes(StandardCharsets.UTF_8);
            String headers =
                    "HTTP/1.1 200 OK\r\n"
                            + "Content-Type: application/vnd.apple.mpegurl; charset=utf-8\r\n"
                            + "Cache-Control: no-store\r\n"
                            + "Connection: close\r\n"
                            + "Content-Length: "
                            + payload.length
                            + "\r\n\r\n";
            out.write(headers.getBytes(StandardCharsets.ISO_8859_1));
            if (!"HEAD".equals(method)) {
                out.write(payload);
            }
            out.flush();
            return false;
        }
    }

    private static boolean serveSegment(
            Session session,
            String targetUrl,
            String method,
            boolean raw,
            Map<String, String> requestHeaders,
            OutputStream out)
            throws IOException {
        String range = requestHeaders != null ? requestHeaders.get("range") : null;
        if (range == null || range.trim().isEmpty()) {
            PrefetchedBlob cachedSeg =
                    takeOrPeekPrefetchedSegment(
                            targetUrl, session.headers, "HEAD".equalsIgnoreCase(method));
            if (cachedSeg != null && cachedSeg.data != null) {
                String lowerCachedPath =
                        cachedSeg.finalUrl.split("[?#]", 2)[0].toLowerCase(Locale.ROOT);
                boolean skipCachedProbe =
                        raw
                                || lowerCachedPath.endsWith(".m4s")
                                || lowerCachedPath.endsWith(".mp4")
                                || lowerCachedPath.endsWith(".key")
                                || lowerCachedPath.endsWith(".vtt");
                int strippedOffset =
                        skipCachedProbe
                                ? 0
                                : findTsSyncOffset(
                                        cachedSeg.data,
                                        Math.min(PROBE_LIMIT, cachedSeg.data.length));
                int outLen = Math.max(0, cachedSeg.data.length - strippedOffset);
                String responseMime =
                        strippedOffset > 0
                                ? "video/mp2t"
                                : (cachedSeg.contentType != null
                                                && LocalProxy.safe(cachedSeg.contentType)
                                        ? cachedSeg.contentType
                                        : "video/mp2t");
                String head =
                        "HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Type: "
                                + responseMime
                                + "\r\nContent-Length: "
                                + outLen
                                + "\r\n\r\n";
                out.write(head.getBytes(StandardCharsets.ISO_8859_1));
                if (!"HEAD".equals(method) && outLen > 0) {
                    out.write(cachedSeg.data, strippedOffset, outLen);
                }
                out.flush();
                return false;
            }
        }
        try (MediaDiskCache.UpstreamCall up =
                MediaDiskCache.openUpstreamCall(targetUrl, session.headers, range)) {
            int code = up.response.code();
            if (code >= 400) {
                LocalProxy.simple(out, code, "Upstream segment HTTP " + code);
                return false;
            }
            String contentType = up.response.header("Content-Type");
            long upstreamLength = parseOkHttpContentLength(up.response);
            String contentRange = up.response.header("Content-Range");
            if ("HEAD".equals(method)) {
                StringBuilder head =
                        new StringBuilder("HTTP/1.1 ")
                                .append(code)
                                .append(code == 206 ? " Partial Content" : " OK")
                                .append("\r\nConnection: close\r\nContent-Type: ")
                                .append(
                                        contentType != null && LocalProxy.safe(contentType)
                                                ? contentType
                                                : "video/mp2t")
                                .append("\r\n");
                if (upstreamLength >= 0) {
                    head.append("Content-Length: ").append(upstreamLength).append("\r\n");
                }
                head.append("\r\n");
                out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
                return false;
            }

            String finalUrl = up.response.request().url().toString();
            String lowerPath = finalUrl.split("[?#]", 2)[0].toLowerCase(Locale.ROOT);
            boolean skipProbe =
                    raw
                            || range != null
                            || lowerPath.endsWith(".m4s")
                            || lowerPath.endsWith(".mp4")
                            || lowerPath.endsWith(".key")
                            || lowerPath.endsWith(".vtt");

            okhttp3.ResponseBody body = up.response.body();
            try (InputStream upstream =
                    body != null ? body.byteStream() : new ByteArrayInputStream(new byte[0])) {
                InputStream bodyStream = upstream;
                int strippedOffset = 0;
                if (!skipProbe) {
                    byte[] probe = new byte[PROBE_LIMIT];
                    int filled = readFullyUpTo(upstream, probe, probe.length);
                    strippedOffset = findTsSyncOffset(probe, filled);
                    ByteArrayInputStream prefixStream =
                            new ByteArrayInputStream(
                                    probe, strippedOffset, Math.max(0, filled - strippedOffset));
                    bodyStream = new SequenceInputStream(prefixStream, upstream);
                }

                String responseMime =
                        strippedOffset > 0
                                ? "video/mp2t"
                                : (contentType != null && LocalProxy.safe(contentType)
                                        ? contentType
                                        : "video/mp2t");
                long finalLength =
                        upstreamLength >= 0 ? Math.max(0L, upstreamLength - strippedOffset) : -1L;
                StringBuilder head =
                        new StringBuilder("HTTP/1.1 ")
                                .append(code)
                                .append(code == 206 ? " Partial Content" : " OK")
                                .append("\r\nConnection: close\r\nContent-Type: ")
                                .append(responseMime)
                                .append("\r\n");
                if (contentRange != null && strippedOffset == 0 && LocalProxy.safe(contentRange)) {
                    head.append("Content-Range: ").append(contentRange).append("\r\n");
                }
                if (finalLength >= 0) {
                    head.append("Content-Length: ").append(finalLength).append("\r\n\r\n");
                } else {
                    head.append("Transfer-Encoding: chunked\r\n\r\n");
                }
                out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));

                byte[] buf = new byte[64 * 1024];
                int n;
                if (finalLength >= 0) {
                    long remaining = finalLength;
                    while (remaining > 0
                            && (n = bodyStream.read(buf, 0, (int) Math.min(buf.length, remaining)))
                                    != -1) {
                        if (n > 0) {
                            if (skipProbe) MediaDiskCache.recordUpstreamBytes(n);
                            out.write(buf, 0, n);
                            remaining -= n;
                        }
                    }
                } else {
                    while ((n = bodyStream.read(buf)) != -1) {
                        if (n == 0) continue;
                        if (skipProbe) MediaDiskCache.recordUpstreamBytes(n);
                        out.write(
                                (Integer.toHexString(n) + "\r\n")
                                        .getBytes(StandardCharsets.US_ASCII));
                        out.write(buf, 0, n);
                        out.write(new byte[] {13, 10});
                    }
                    out.write("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                }
                if (!skipProbe && finalLength > 0) {
                    // Record bytes read after the 64 KiB probe prefix
                    long postProbe =
                            Math.max(0L, finalLength - Math.max(0, PROBE_LIMIT - strippedOffset));
                    if (postProbe > 0L) MediaDiskCache.recordUpstreamBytes(postProbe);
                }
                out.flush();
                return false;
            }
        }
    }

    private static long parseOkHttpContentLength(okhttp3.Response resp) {
        String header = resp.header("Content-Length");
        if (header != null) {
            try {
                return Long.parseLong(header.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        okhttp3.ResponseBody body = resp.body();
        return body != null ? body.contentLength() : -1L;
    }

    private static int readFullyUpTo(InputStream in, byte[] dst, int maxBytes) throws IOException {
        int total = 0;
        while (total < maxBytes) {
            int n = in.read(dst, total, maxBytes - total);
            if (n < 0) break;
            if (n > 0) MediaDiskCache.recordUpstreamBytes(n);
            total += n;
        }
        return total;
    }

    private static byte[] readAllBounded(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
        byte[] buf = new byte[8192];
        int n;
        int total = 0;
        while ((n = in.read(buf)) != -1) {
            if (n > 0) MediaDiskCache.recordUpstreamBytes(n);
            total += n;
            if (total > maxBytes) throw new IOException("HLS playlist too large");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }
}
