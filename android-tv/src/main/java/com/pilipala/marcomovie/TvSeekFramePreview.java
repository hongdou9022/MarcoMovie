// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaDataSource;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.IOException;
import java.net.URL;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One playback session. Only this passive overlay and its worker read preview frames. */
final class TvSeekFramePreview {
    private static final ExecutorService WORKER =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "tv-preview-frame");
                        t.setDaemon(true);
                        return t;
                    });
    private final Context app;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final FrameLayout layer;
    private final TvSeekPreviewAnchor anchor;
    private final String address;
    private final boolean network;
    private final Map<String, String> playbackHeaders;
    private final TvSeekStoryboard storyboard;
    private final TvHlsFramePreview hls;
    private final TvSeekPerf perf;
    private final TvSeekCommitWindow commit = new TvSeekCommitWindow();
    private final Runnable expireCommit = this::endCommit;
    private int readingKey = -1, readingGesture;
    private boolean readingIndex;
    private volatile boolean transientFailure;
    private final int width, height;
    private final LruCache<Integer, Bitmap> cache = new LruCache<>(48);
    private final Runnable dispatch = this::startLatest;
    private final Runnable deferredWarmup = this::runDeferredWarmup;
    private final Runnable bgPreSampleTick = this::runNextBackgroundPreSample;
    private final android.util.SparseBooleanArray missing = new android.util.SparseBooleanArray();
    private final java.util.HashSet<Integer> bgFailedKeys = new java.util.HashSet<>();
    private LinearLayout panel;
    private FrameLayout imageFrame;
    private ImageView image;
    private TextView loadingHint;
    private TextView caption;
    private volatile boolean closed;
    private volatile boolean mainPlaybackBuffering;
    private boolean busy,
            bgSampling,
            bgSamplePending,
            extractionFailedNoFrame,
            hardUnsupported,
            warmupScheduled;
    private int consecutiveFailures, bgConsecutiveFailures;
    private int wanted = -1, shown = -1, lastReady = -1, target;
    private volatile int duration;
    private volatile int playheadMs = -1;
    private long nextRead, retryAfter, readMs;
    private SeekGesture remoteGesture;
    private volatile int gesture;
    private volatile int latestTargetMs;
    private volatile TvPreviewRangeFile.Budget budget;
    private volatile TvPreviewRangeFile.Budget bgSampleBudget;
    private volatile TvPreviewRangeFile.Pages sessionPages;
    // Persistent warm native FFmpeg session (primary) and MediaMetadataRetriever (fallback) kept
    // across seeks for the active episode (worker thread only).
    private volatile TvPreviewRangeFile.Budget warmBudget;
    private volatile boolean ffmpegReady;
    private TvFfmpegFrameExtractor.Session warmFfmpeg;
    private boolean ffmpegDisabledForSession;
    // Default to explicit software single-I-frame decoding during active TV playback so
    // MediaMetadataRetriever never preempts or steals a TV SoC's sole hardware 4K/HEVC VPU slot
    // from the active main player (which causes main-screen blackouts during rapid FF/RW).
    private volatile boolean preferSoftwareDecoder = shouldPreferSoftwareDecoderDuringPlayback();
    private MediaMetadataRetriever warmRetriever;
    private MediaDataSource warmSource;
    private TvPreviewRangeFile warmFile;

    static boolean shouldPreferSoftwareDecoderDuringPlayback() {
        return true;
    }

    static final class PreviewVariant {
        final String url;
        final Map<String, String> headers;
        final boolean lowerResFallback;

        PreviewVariant(String url, Map<String, String> headers, boolean lowerResFallback) {
            this.url = url;
            this.headers = headers;
            this.lowerResFallback = lowerResFallback;
        }
    }

    private static int qualityWeight(String label) {
        if (label == null) return 50;
        String lower = label.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("流畅")
                || lower.contains("360")
                || lower.contains("480")
                || lower.contains("标清")
                || lower.contains("普清")) {
            return 10;
        }
        if (lower.contains("高清") || lower.contains("720")) return 20;
        if (lower.contains("超清") || lower.contains("1080") || lower.contains("蓝光")) return 35;
        if (lower.contains("4k")
                || lower.contains("2160")
                || lower.contains("原画")
                || lower.contains("臻彩")
                || lower.contains("hdr")
                || lower.contains("remux")) {
            return 90;
        }
        return 50;
    }

    /**
     * When playing a heavy 4K/original stream with lighter quality alternatives (such as Quark/UC
     * 720p/480p variants), pick the lowest-bitrate alternative for seek-preview decoding so we
     * never compete for a TV SoC's sole 4K hardware video decoder.
     */
    static PreviewVariant selectPreviewVariant(
            String activeAddress,
            Map<String, String> activeHeaders,
            org.json.JSONArray qualities,
            int activeQualityIdx) {
        if (qualities == null
                || qualities.length() <= 1
                || activeAddress == null
                || activeAddress.isEmpty()) {
            return new PreviewVariant(activeAddress, activeHeaders, false);
        }
        String activeName = "";
        org.json.JSONObject activeObj = qualities.optJSONObject(activeQualityIdx);
        if (activeObj != null) activeName = activeObj.optString("name", "");
        int activeWeight = qualityWeight(activeName);
        if (activeWeight < 80 && activeQualityIdx > 0) {
            return new PreviewVariant(activeAddress, activeHeaders, false);
        }
        String bestUrl = null;
        Map<String, String> bestHeaders = null;
        int bestScore = Integer.MAX_VALUE;
        for (int i = 0; i < qualities.length(); i++) {
            org.json.JSONObject q = qualities.optJSONObject(i);
            if (q == null) continue;
            String candUrl = q.optString("url", "").trim();
            if (candUrl.isEmpty() || candUrl.equals(activeAddress)) continue;
            if (!candUrl.startsWith("http://") && !candUrl.startsWith("https://")) continue;
            int w = qualityWeight(q.optString("name", ""));
            if (w >= 80) continue; // never pick another 4K/original variant
            // Prefer progressive over HLS at the same resolution tier, otherwise lowest resolution.
            boolean isHls = candUrl.toLowerCase(java.util.Locale.ROOT).contains(".m3u8");
            int score = w * 2 + (isHls ? 1 : 0);
            if (score < bestScore) {
                bestScore = score;
                bestUrl = candUrl;
                Map<String, String> merged = new java.util.LinkedHashMap<>();
                if (activeHeaders != null) merged.putAll(activeHeaders);
                org.json.JSONObject qh = q.optJSONObject("headers");
                if (qh != null) {
                    java.util.Iterator<String> it = qh.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        String v = qh.optString(k, "");
                        if (k != null && !v.isEmpty()) merged.put(k, v);
                    }
                }
                bestHeaders = merged;
            }
        }
        if (bestUrl != null) {
            return new PreviewVariant(bestUrl, bestHeaders, true);
        }
        return new PreviewVariant(activeAddress, activeHeaders, false);
    }

    /**
     * Resolves the effective network playback URL and headers for seek-preview extraction:
     * 1) If a lighter lower-resolution variant exists for a 4K stream, prefer it to reduce bytes;
     * 2) Otherwise prefer {@code preparedPlayUrl} when it points to an in-process media proxy
     *    ({@link HlsStreamProxy} with ad-stripping / headers baked in, or {@link MediaDiskCache}
     *    with cached header/body blocks) or normalized HTTP/HTTPS URL.
     */
    static PreviewVariant resolvePlaybackTarget(
            String rawAddress,
            Map<String, String> rawHeaders,
            String preparedPlayUrl,
            Map<String, String> preparedHeaders,
            org.json.JSONArray qualities,
            int activeQualityIdx) {
        PreviewVariant variant =
                selectPreviewVariant(rawAddress, rawHeaders, qualities, activeQualityIdx);
        if (variant.lowerResFallback) {
            return variant;
        }
        if (preparedPlayUrl != null
                && !preparedPlayUrl.isEmpty()
                && !BlurayIsoProxy.isBlurayProxyUrl(preparedPlayUrl)) {
            if (ProxyAddress.isInProcessMediaProxy(preparedPlayUrl)) {
                Map<String, String> effHeaders =
                        preparedHeaders != null
                                ? preparedHeaders
                                : java.util.Collections.emptyMap();
                return new PreviewVariant(preparedPlayUrl, effHeaders, false);
            }
            if ((preparedPlayUrl.startsWith("http://") || preparedPlayUrl.startsWith("https://"))
                    && !preparedPlayUrl.equals(rawAddress)) {
                Map<String, String> effHeaders;
                if (preparedHeaders != null && !preparedHeaders.isEmpty()) {
                    effHeaders = preparedHeaders;
                } else {
                    boolean sameOrigin = false;
                    try {
                        sameOrigin =
                                TvPreviewRangeFile.isSameOrigin(
                                        new URL(rawAddress), new URL(preparedPlayUrl));
                    } catch (Exception ignored) {
                    }
                    effHeaders = sameOrigin ? rawHeaders : java.util.Collections.emptyMap();
                }
                return new PreviewVariant(preparedPlayUrl, effHeaders, false);
            }
        }
        return variant;
    }

    /**
     * Pure-JVM decision gate for scheduling a frame extraction. Allows extraction during normal
     * scrubbing AND permits a single settled-target read inside {@link TvSeekCommitWindow} when
     * no exact frame has been rendered yet (fixing quick D-pad taps hanging on "提取画面…").
     */
    /**
     * Pure-JVM planner for background idle thumbnail pre-sampling so clicking FF/RW at any time
     * hits an already-decoded RAM frame immediately (0 ms).
     *
     * <p>Priority order:
     * 1) Immediate D-pad tap neighborhood around current playhead: {@code +15s, -15s, +30s, +45s,
     *    -30s, +60s, -45s, +90s};
     * 2) For progressive/local streams, an outward-expanding sparse timeline strip across the
     *    episode (~24 evenly spaced keyframes) so long scrubs also get an instant visual frame.
     */
    interface KeyMapper {
        int map(int timeMs);
    }

    static int pickNextBackgroundSampleKey(
            int playheadMs,
            int durationMs,
            int bucketMs,
            boolean isHls,
            java.util.Set<Integer> cachedKeys,
            java.util.Set<Integer> failedKeys) {
        return pickNextBackgroundSampleKey(
                playheadMs, durationMs, bucketMs, isHls, cachedKeys, failedKeys, null);
    }

    static int pickNextBackgroundSampleKey(
            int playheadMs,
            int durationMs,
            int bucketMs,
            boolean isHls,
            java.util.Set<Integer> cachedKeys,
            java.util.Set<Integer> failedKeys,
            KeyMapper mapper) {
        if (durationMs <= 0 || bucketMs <= 0) return -1;
        int maxValid = Math.max(0, durationMs - 1);
        int anchor = Math.max(0, Math.min(playheadMs >= 0 ? playheadMs : 0, maxValid));
        int[] neighborOffsets =
                isHls
                        ? new int[] {15_000, -15_000, 20_000, 30_000, -20_000, -30_000}
                        : new int[] {
                            15_000, -15_000, 20_000, 30_000, -20_000, 45_000, -30_000, 60_000,
                            -45_000, 90_000, 0
                        };
        for (int delta : neighborOffsets) {
            long cand = (long) anchor + delta;
            if (cand < 0L || cand > maxValid) continue;
            int key =
                    mapper != null ? mapper.map((int) cand) : (((int) cand / bucketMs) * bucketMs);
            if (key < 0) continue;
            if ((cachedKeys == null || !cachedKeys.contains(key))
                    && (failedKeys == null || !failedKeys.contains(key))) {
                return key;
            }
        }
        if (isHls) return -1;
        // Tier 2: sparse timeline strip across the episode, strictly capped at <= 24 frames
        // regardless of video duration so Tier 1 (11) + Tier 2 (<= 24) <= 35 < LruCache(48)
        // and never triggers LRU eviction thrashing on 2-3 hour movies.
        int minStep = Math.max(30_000, (int) (((long) durationMs + 23L) / 24L));
        int step = ((minStep + bucketMs - 1) / bucketMs) * bucketMs;
        int bestKey = -1;
        int bestDist = Integer.MAX_VALUE;
        for (int t = 0; t <= maxValid; t += step) {
            int key = mapper != null ? mapper.map(t) : ((t / bucketMs) * bucketMs);
            if (key < 0) continue;
            if ((cachedKeys != null && cachedKeys.contains(key))
                    || (failedKeys != null && failedKeys.contains(key))) {
                continue;
            }
            int dist = Math.abs(key - anchor);
            if (dist < bestDist) {
                bestDist = dist;
                bestKey = key;
            }
        }
        return bestKey;
    }

    /**
     * Pure-JVM nearest-key lookup across cached thumbnails so any seek instantly shows the
     * closest available frame (0 ms) while exact-target extraction refines it silently in-place.
     */
    static int findNearestCachedKey(
            java.util.Set<Integer> cachedKeys, int targetMs, int maxDeltaMs) {
        if (cachedKeys == null || cachedKeys.isEmpty() || maxDeltaMs < 0) return -1;
        int bestKey = -1;
        int bestDist = Integer.MAX_VALUE;
        for (Integer keyObj : cachedKeys) {
            if (keyObj == null || keyObj < 0) continue;
            int key = keyObj;
            int dist = Math.abs(key - targetMs);
            if (dist <= maxDeltaMs && dist < bestDist) {
                bestDist = dist;
                bestKey = key;
            }
        }
        return bestKey;
    }

    static boolean shouldDispatchExtraction(
            boolean commitActive,
            boolean busy,
            boolean missing,
            long nowMs,
            long retryAfterMs,
            boolean hasExactFrame) {
        if (busy || missing || nowMs < retryAfterMs) return false;
        if (!commitActive) return true;
        return !hasExactFrame;
    }

    static TvSeekFramePreview create(
            MainActivity host, Cms.Site site, Cms.Episode episode, TvSeekPreviewAnchor anchor) {
        return create(host, site, episode, null, null, anchor);
    }

    static TvSeekFramePreview create(
            MainActivity host,
            Cms.Site site,
            Cms.Episode episode,
            String preparedPlayUrl,
            Map<String, String> preparedHeaders,
            TvSeekPreviewAnchor anchor) {
        if (host == null
                || host.playbackLayer == null
                || host.switchingPrivacy
                || !host.isTvDevice()
                || episode == null
                || episode.media == null
                || site == null) {
            TvSeekPerf.rejected("no_session");
            return null;
        }
        if ("live".equals(site.key)
                || episode.media.optBoolean("live")
                || episode.media.has("drm")
                || !episode.media.optString("drmLicenseUrl").isEmpty()
                || !episode.media.optString("drmScheme").isEmpty()) {
            TvSeekPerf.rejected("live_or_protected");
            return null;
        }
        if (!TvHardwareCapability.isSeekPreviewUnlocked(host, host.prefs)) {
            TvSeekPerf.rejected("hardware_insufficient");
            return null;
        }
        String address = episode.url;
        if (address == null || address.isEmpty()) {
            TvSeekPerf.rejected("no_media");
            return null;
        }
        if (!episode.media.optString("_blurayLeaseId", "").isEmpty()
                || BlurayIsoProxy.isIsoTarget(address, episode)
                || BlurayIsoProxy.isBlurayProxyUrl(address)
                || (preparedPlayUrl != null && BlurayIsoProxy.isBlurayProxyUrl(preparedPlayUrl))) {
            TvSeekPerf.rejected("iso_disc");
            return null;
        }
        Uri uri = Uri.parse(address);
        boolean local =
                "file".equalsIgnoreCase(uri.getScheme())
                        || "content".equalsIgnoreCase(uri.getScheme())
                        || (uri.getScheme() == null && address.startsWith("/"));
        if (host.privateMode && !local) {
            TvSeekPerf.rejected("private_network");
            return null;
        }
        String vtt = "";
        org.json.JSONArray qualities = episode.media.optJSONArray("qualities");
        if (qualities == null || qualities.length() <= 1) {
            vtt = episode.media.optString("previewVtt", "");
            if (vtt.isEmpty() && episode.media.optJSONObject("media") != null)
                vtt = episode.media.optJSONObject("media").optString("previewVtt", "");
        } else {
            org.json.JSONObject q = qualities.optJSONObject(episode.media.optInt("_qualityIdx", 0));
            if (q != null && address.equals(q.optString("url")))
                vtt = q.optString("previewVtt", "");
        }
        if (vtt.isEmpty()
                && episode.details != null
                && address.equals(episode.details.optString("url", ""))) {
            vtt = episode.details.optString("previewVtt", "");
        }
        Cms.Episode selected = host.activeEpisode;
        if (vtt.isEmpty()
                && selected != null
                && address.equals(selected.url)
                && selected.details != null) {
            vtt = selected.details.optString("previewVtt", "");
        }
        TvSeekStoryboard track = TvSeekStoryboard.from(address, vtt);
        TvHlsFramePreview hls = null;
        Map<String, String> headers = java.util.Collections.emptyMap();
        String previewAddress = address;
        if (!local && track == null) {
            headers = Cms.inheritedHeaders(site.api, address, site.headers);
            Cms.mergeHeaders(headers, episode.headers);
            String declaredMime = MediaOptions.mime(episode.media);
            int qIdx = episode.media.optInt("_qualityIdx", 0);
            PreviewVariant variant =
                    resolvePlaybackTarget(
                            address, headers, preparedPlayUrl, preparedHeaders, qualities, qIdx);
            if (variant.url != null && !variant.url.isEmpty() && !variant.url.equals(address)) {
                String altMime = variant.lowerResFallback ? "" : declaredMime;
                TvHlsFramePreview altHls =
                        TvHlsFramePreview.forPlayback(variant.url, variant.headers, altMime);
                if (altHls != null || TvPreviewRangeFile.isPlaybackMedia(variant.url, altMime)) {
                    previewAddress = variant.url;
                    headers = variant.headers;
                    hls = altHls;
                }
            }
            if (hls == null && previewAddress.equals(address)) {
                hls = TvHlsFramePreview.forPlayback(address, headers, declaredMime);
                if (hls == null && !TvPreviewRangeFile.isPlaybackMedia(address, declaredMime)) {
                    TvSeekPerf.rejected("media_policy");
                    return null;
                }
            }
        }
        return new TvSeekFramePreview(host, previewAddress, !local, track, hls, headers, anchor);
    }

    private TvSeekFramePreview(
            MainActivity host,
            String address,
            boolean network,
            TvSeekStoryboard track,
            TvHlsFramePreview hls,
            Map<String, String> playbackHeaders,
            TvSeekPreviewAnchor anchor) {
        this.app = host.getApplicationContext();
        this.layer = host.playbackLayer;
        this.anchor = anchor;
        this.address = address;
        this.network = network;
        this.playbackHeaders = playbackHeaders;
        this.storyboard = track;
        this.hls = hls;
        perf =
                new TvSeekPerf(
                        track != null ? "vtt" : hls != null ? "hls" : network ? "mp4" : "local");
        // Native FFmpeg single-I-frame extraction is substantially faster than cold MediaExtractor.
        readMs = hls != null ? 900 : network ? 280 : 80;
        width = PlayerChrome.vp(host, 192);
        height = PlayerChrome.vp(host, 108);
        perf.report(TvSeekPerf.Event.CREATED, "eligible", 0, 0, 0L, width, height);
    }

    String activeAddress() {
        return address;
    }

    boolean isSeekingActive() {
        return budget != null || commit.active();
    }

    /**
     * Schedules a low-priority container/index pre-warm shortly after playback starts so the very
     * first D-pad seek hits an already-open FFmpeg demuxer (or parsed HLS/VTT index) without
     * waiting seconds for MKV Cues / MP4 moov discovery.
     */
    void onPlaybackPrepared() {
        if (closed || warmupScheduled || hardUnsupported) return;
        warmupScheduled = true;
        ui.removeCallbacks(deferredWarmup);
        ui.postDelayed(deferredWarmup, network ? 500L : 150L);
    }

    /**
     * Pauses background thumbnail pre-sampling whenever the main player is actively rebuffering
     * so we never compete for network bandwidth during playback stalls.
     */
    void setMainPlaybackBuffering(boolean buffering) {
        if (closed || this.mainPlaybackBuffering == buffering) return;
        this.mainPlaybackBuffering = buffering;
        if (buffering) {
            cancelBackgroundPreSample();
        } else if (!isExtractorWarm() && !warmupScheduled && !hardUnsupported) {
            onPlaybackPrepared();
        } else if (!busy
                && !bgSampling
                && !bgSamplePending
                && !isSeekingActive()
                && isExtractorWarm()
                && bgConsecutiveFailures < 3) {
            scheduleBackgroundPreSample(700L);
        }
    }

    /**
     * Keeps the background pre-sampler anchored to the live playback head so tapping FF/RW at any
     * point during viewing hits a pre-decoded RAM thumbnail immediately.
     */
    void onPlaybackProgress(int positionMs, int durationMs) {
        if (closed || durationMs <= 0) return;
        this.playheadMs = Math.max(0, Math.min(positionMs, durationMs - 1));
        this.duration = durationMs;
        if (!hardUnsupported
                && !mainPlaybackBuffering
                && !busy
                && !bgSampling
                && !bgSamplePending
                && !isSeekingActive()
                && isExtractorWarm()
                && bgConsecutiveFailures < 3) {
            scheduleBackgroundPreSample(300L);
        }
    }

    private void cancelBackgroundPreSample() {
        bgSamplePending = false;
        ui.removeCallbacks(bgPreSampleTick);
        TvPreviewRangeFile.Budget bg = bgSampleBudget;
        if (bg != null) {
            if (!closed && bg.sharedPages != null) sessionPages = bg.sharedPages;
            bg.cancel();
            bgSampleBudget = null;
        }
    }

    private void scheduleBackgroundPreSample(long delayMs) {
        if (closed
                || hardUnsupported
                || mainPlaybackBuffering
                || storyboard != null
                || bgConsecutiveFailures >= 3) return;
        ui.removeCallbacks(bgPreSampleTick);
        bgSamplePending = true;
        ui.postDelayed(bgPreSampleTick, delayMs);
    }

    private void runNextBackgroundPreSample() {
        bgSamplePending = false;
        if (closed
                || hardUnsupported
                || mainPlaybackBuffering
                || busy
                || bgSampling
                || isSeekingActive()
                || storyboard != null
                || !isExtractorWarm()
                || bgConsecutiveFailures >= 3) {
            return;
        }
        int dur = duration;
        if (dur <= 0) return;
        if (hls != null && !hls.matchesDuration(dur)) return;
        int bucketMs = network ? 5000 : 2000;
        java.util.Set<Integer> snapshotKeys = cache.snapshot().keySet();
        KeyMapper mapper = hls != null ? (t -> hls.startAt(t, dur)) : null;
        final int targetKey =
                pickNextBackgroundSampleKey(
                        playheadMs, dur, bucketMs, hls != null, snapshotKeys, bgFailedKeys, mapper);
        if (targetKey < 0 || cache.get(targetKey) != null || bgFailedKeys.contains(targetKey)) {
            return;
        }
        final TvPreviewRangeFile.Budget bgBudget =
                TvPreviewRangeFile.Budget.forPlayback(
                        hls == null ? null : hls.userAgent,
                        hls != null,
                        playbackHeaders,
                        sessionPages);
        bgSampleBudget = bgBudget;
        bgSampling = true;
        final boolean isNeighbor = Math.abs(targetKey - Math.max(0, playheadMs)) <= 95_000;
        WORKER.execute(
                () -> {
                    Bitmap decoded = null;
                    try {
                        if (!closed
                                && !mainPlaybackBuffering
                                && !bgBudget.cancelled()
                                && !isSeekingActive()) {
                            decoded = extract(targetKey, bgBudget, true);
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        if (!closed && bgBudget.sharedPages != null) {
                            sessionPages = bgBudget.sharedPages;
                        }
                    }
                    final Bitmap result = decoded;
                    ui.post(
                            () -> {
                                bgSampling = false;
                                if (bgSampleBudget == bgBudget) bgSampleBudget = null;
                                if (closed) return;
                                if (result != null) {
                                    bgConsecutiveFailures = 0;
                                    cache.put(targetKey, result);
                                } else if (!bgBudget.cancelled()
                                        && !mainPlaybackBuffering
                                        && !isSeekingActive()) {
                                    bgFailedKeys.add(targetKey);
                                    bgConsecutiveFailures++;
                                }
                                if (!isSeekingActive()
                                        && !mainPlaybackBuffering
                                        && bgConsecutiveFailures < 3) {
                                    scheduleBackgroundPreSample(
                                            isNeighbor ? (network ? 300L : 80L) : 1100L);
                                }
                            });
                });
    }

    private boolean isExtractorWarm() {
        if (storyboard != null) return storyboard.ready();
        if (hls != null) return hls.ready();
        return ffmpegReady || warmRetriever != null;
    }

    private void runDeferredWarmup() {
        if (closed || busy || isExtractorWarm() || hardUnsupported) return;
        if (mainPlaybackBuffering) {
            warmupScheduled = false;
            return;
        }
        WORKER.execute(
                () -> {
                    if (closed || mainPlaybackBuffering || isExtractorWarm()) return;
                    TvPreviewRangeFile.Budget wb =
                            TvPreviewRangeFile.Budget.forWarmup(
                                    hls == null ? null : hls.userAgent,
                                    hls != null,
                                    playbackHeaders,
                                    sessionPages);
                    if (storyboard != null || hls != null) {
                        warmBudget = wb;
                        if (closed) {
                            wb.cancel();
                            warmBudget = null;
                            return;
                        }
                    }
                    try {
                        if (storyboard != null) {
                            if (!storyboard.ready()) {
                                List<TvSeekStoryboard.Cue> cues = storyboard.load(wb);
                                if (!closed && cues != null) {
                                    ui.post(
                                            () -> {
                                                if (!closed && !storyboard.ready()) {
                                                    storyboard.install(cues);
                                                }
                                            });
                                }
                            }
                        } else if (hls != null) {
                            if (!hls.ready()) {
                                hls.prepare(wb);
                            }
                        } else if (TvFfmpegFrameExtractor.isAvailable()
                                && !ffmpegDisabledForSession) {
                            ensureWarmFfmpegSession(wb);
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        if (!closed) {
                            if (warmBudget != null && warmBudget.sharedPages != null) {
                                sessionPages = warmBudget.sharedPages;
                            } else if (wb.sharedPages != null) {
                                sessionPages = wb.sharedPages;
                            }
                        }
                        if (warmBudget == wb) warmBudget = null;
                    }
                    if (!closed && isExtractorWarm()) {
                        ui.post(() -> scheduleBackgroundPreSample(250L));
                    }
                });
    }

    /**
     * Continues an active seek preview seamlessly when the user taps FF/RW again during the
     * commit hold window, preserving the rendered thumbnail and in-flight worker instead of
     * flashing back to "提取画面…".
     */
    private void resumeFromCommit() {
        if (!commit.active()) return;
        commit.clear();
        ui.removeCallbacks(expireCommit);
        if (budget != null) {
            if (!budget.active()) {
                if (!closed && budget.sharedPages != null) sessionPages = budget.sharedPages;
                budget = null;
            } else {
                budget.refillForNextFrame();
            }
        }
    }

    /**
     * Cancels an in-flight opposite-direction predicted decode when the user reverses seek
     * direction mid-hold without blanking the currently displayed thumbnail.
     */
    void onDirectionReversed() {
        if (closed) return;
        cancelBackgroundPreSample();
        if (commit.active()) {
            commit.clear();
            ui.removeCallbacks(expireCommit);
        }
        gesture++;
        ui.removeCallbacks(dispatch);
        TvPreviewRangeFile.Budget old = budget;
        if (old != null) {
            if (!closed && old.sharedPages != null) sessionPages = old.sharedPages;
            old.cancel();
            budget = null;
        }
        nextRead = 0;
    }

    void request(int positionMs, int durationMs) {
        cancelBackgroundPreSample();
        resumeFromCommit();
        remoteGesture = null;
        update(positionMs, durationMs);
    }

    void requestRemote(SeekGesture remote) {
        cancelBackgroundPreSample();
        resumeFromCommit();
        remoteGesture = remote;
        update(remote.target, remote.duration);
    }

    void settle(int positionMs, int durationMs) {
        if (closed || durationMs <= 0 || budget == null) {
            anchor.end();
            cancel();
            return;
        }
        long now = SystemClock.uptimeMillis();
        remoteGesture = null;
        duration = durationMs;
        int point = Math.max(0, Math.min(positionMs, durationMs - 1));
        boolean sameRead = busy && readingGesture == gesture;
        commit.open(
                now,
                sameRead && readingIndex,
                sameRead && !readingIndex && readingKey == keyAt(point));
        if (transientFailure) retryAfter = 0;
        nextRead = now;
        ui.removeCallbacks(dispatch);
        anchor.update(positionMs, durationMs);
        perf.report(TvSeekPerf.Event.COMMIT, "remote_release", point, durationMs, 0L, 0, 0);
        ui.postAtTime(expireCommit, commit.expiresAt());
        update(point, durationMs);
        if (shown >= 0) panel.postInvalidateOnAnimation();
    }

    boolean holdingCommit() {
        return commit.active();
    }

    void endCommit() {
        if (!commit.active()) return;
        anchor.end();
        cancel();
    }

    private int keyAt(int time) {
        if (storyboard != null) return storyboard.ready() ? storyboard.find(time) : time;
        if (hls != null) return hls.ready() ? hls.startAt(time, duration) : time;
        int bucketMs = network ? 5000 : 2000;
        return (time / bucketMs) * bucketMs;
    }

    private int sampleTime(int key) {
        return storyboard == null ? key : storyboard.cue(key).start;
    }

    private boolean near(int key, long now) {
        return key >= 0 && remoteGesture != null && remoteGesture.nearFrame(sampleTime(key), now);
    }

    private void update(int positionMs, int durationMs) {
        if (closed || durationMs <= 0) return;
        if (commit.expired(SystemClock.uptimeMillis())) {
            endCommit();
            return;
        }
        duration = durationMs;
        target = Math.max(0, Math.min(positionMs, durationMs - 1));
        latestTargetMs = target;
        wanted = keyAt(target);
        if (budget == null) {
            long nowInit = SystemClock.uptimeMillis();
            if (!hardUnsupported || nowInit >= retryAfter) {
                extractionFailedNoFrame = false;
                if (nowInit >= retryAfter) {
                    hardUnsupported = false;
                    consecutiveFailures = 0;
                }
            }
            budget =
                    TvPreviewRangeFile.Budget.forPlayback(
                            hls == null ? null : hls.userAgent,
                            hls != null,
                            playbackHeaders,
                            sessionPages);
            ensurePanel();
            anchor.preparePicture(panel);
            perf.report(
                    TvSeekPerf.Event.REQUEST,
                    remoteGesture == null ? "touch" : "remote",
                    target,
                    duration,
                    0L,
                    0,
                    0);
        }
        if (wanted < 0) {
            if (hls != null && hls.ready()) {
                boolean mismatch = !hls.matchesDuration(duration);
                perf.report(
                        TvSeekPerf.Event.FAILURE,
                        mismatch ? "duration_mismatch" : "segment_gap",
                        target,
                        mismatch ? hls.durationMs() : duration,
                        0L,
                        0,
                        0);
            } else if (storyboard != null) {
                perf.report(TvSeekPerf.Event.FAILURE, "cue_gap", target, duration, 0L, 0, 0);
            }
            hide();
            return;
        }
        Bitmap hit = cache.get(wanted);
        if (hit != null) {
            if (!commit.active()
                    || Math.abs((long) sampleTime(wanted) - target) <= SeekGesture.TAP_MS * 2L) {
                show(wanted, hit);
                if (remoteGesture == null || !remoteGesture.accelerated(SystemClock.uptimeMillis()))
                    return;
            } else {
                if (image != null) image.setImageDrawable(null);
                shown = -1;
                showPendingPlaceholder();
            }
        } else {
            long now = SystemClock.uptimeMillis();
            int closest = near(shown, now) ? shown : -1;
            if (near(lastReady, now)
                    && (closest < 0
                            || Math.abs((long) sampleTime(lastReady) - target)
                                    < Math.abs((long) sampleTime(closest) - target)))
                closest = lastReady;
            if (storyboard == null) {
                int maxNearestDelta =
                        commit.active()
                                ? 60_000
                                : (remoteGesture != null && remoteGesture.accelerated(now)
                                        ? 180_000
                                        : 90_000);
                int nearestCached =
                        findNearestCachedKey(cache.snapshot().keySet(), target, maxNearestDelta);
                if (nearestCached >= 0
                        && (closest < 0
                                || Math.abs((long) sampleTime(nearestCached) - target)
                                        < Math.abs((long) sampleTime(closest) - target))) {
                    closest = nearestCached;
                }
            }
            if (!commit.active() && storyboard == null) {
                if (closest < 0 && lastReady >= 0 && cache.get(lastReady) != null) {
                    closest = lastReady;
                }
                if (closest < 0 && shown >= 0 && cache.get(shown) != null) {
                    closest = shown;
                }
            }
            Bitmap nearby = closest < 0 ? null : cache.get(closest);
            if (nearby != null) show(closest, nearby);
            else showPendingPlaceholder();
        }
        long now = SystemClock.uptimeMillis();
        if (shouldDispatchExtraction(
                commit.active(), busy, missing.get(wanted), now, retryAfter, shown == wanted)) {
            // Keep a single pending dispatch. Repeated key pulses replace the target, never queue
            // work. Inside commit.active(), TvSeekCommitWindow.reserve() strictly bounds work to
            // at most one settled-target frame read so quick taps never freeze on "提取画面…".
            ui.removeCallbacks(dispatch);
            boolean warm = isExtractorWarm();
            if (nextRead == 0) {
                nextRead = now + (network ? (warm ? 45L : 110L) : 16L);
            }
            ui.postAtTime(dispatch, Math.max(now, nextRead));
        }
    }

    private void startLatest() {
        if (closed
                || busy
                || wanted < 0
                || budget == null
                || SystemClock.uptimeMillis() < retryAfter) return;
        if (!budget.active()) {
            if (!budget.cancelled() && shown < 0 && lastReady < 0) {
                extractionFailedNoFrame = true;
                showPendingPlaceholder();
            }
            perf.report(
                    TvSeekPerf.Event.FAILURE,
                    budget.cancelled() ? "cancelled" : "byte_budget",
                    target,
                    duration,
                    0L,
                    0,
                    0);
            return;
        }
        final int token = gesture;
        long now = SystemClock.uptimeMillis();
        // Aim half a remote pulse past decoder completion. The sample still has to match the
        // current cursor before display, including if a fast decoder returns a future segment.
        int requested =
                remoteGesture == null
                        ? target
                        : remoteGesture.frameReadPosition(now, readMs + (hls != null ? 60 : 0));
        int predicted = keyAt(Math.min(requested, duration - 1));
        final int key = predicted < 0 ? wanted : predicted;
        if (cache.get(key) != null || missing.get(key)) return;
        final TvPreviewRangeFile.Budget currentBudget = budget;
        boolean index =
                (storyboard != null && !storyboard.ready()) || (hls != null && !hls.ready());
        if (!commit.reserve(index, now)) {
            if (shown < 0 && lastReady < 0 && imageFrame != null) {
                imageFrame.setVisibility(View.GONE);
            }
            return;
        }
        readingKey = key;
        readingGesture = gesture;
        readingIndex = index;
        transientFailure = false;
        busy = true;
        if (index) {
            WORKER.execute(
                    () -> {
                        List<TvSeekStoryboard.Cue> parsed = null;
                        try {
                            if (token == gesture) {
                                if (hls != null) hls.prepare(currentBudget);
                                else parsed = storyboard.load(currentBudget);
                            }
                        } catch (Exception unavailable) {
                            if (token == gesture)
                                transientFailure = TvSeekPerf.isTransient(unavailable);
                            perf.report(
                                    TvSeekPerf.Event.FAILURE,
                                    TvSeekPerf.failure(unavailable),
                                    key,
                                    0,
                                    now,
                                    0,
                                    0);
                        }
                        final List<TvSeekStoryboard.Cue> cues = parsed;
                        ui.post(
                                () -> {
                                    busy = false;
                                    if (closed || wanted < 0) return;
                                    if (token == gesture) {
                                        if (cues == null && !(hls != null && hls.ready())) {
                                            consecutiveFailures++;
                                            if (shown < 0 && lastReady < 0) {
                                                extractionFailedNoFrame = true;
                                                if (!transientFailure || consecutiveFailures >= 2) {
                                                    hardUnsupported = true;
                                                }
                                                showPendingPlaceholder();
                                            }
                                            retryAfter =
                                                    SystemClock.uptimeMillis()
                                                            + (hardUnsupported ? 15000L : 3000L);
                                            return;
                                        }
                                        if (cues != null) storyboard.install(cues);
                                        perf.report(
                                                TvSeekPerf.Event.INDEX,
                                                "ready",
                                                hls == null ? 0 : hls.durationMs(),
                                                duration,
                                                now,
                                                0,
                                                0);
                                        wanted = -1;
                                    }
                                    update(target, duration);
                                });
                    });
            return;
        }
        final long started = now;
        boolean warm = isExtractorWarm();
        nextRead =
                now + (network && storyboard == null ? (warm ? 95L : 180L) : (warm ? 50L : 100L));
        WORKER.execute(
                () -> {
                    Bitmap frame = null;
                    int decodedKey = key;
                    if (!closed && token == gesture) {
                        frame = extract(key, currentBudget, false);
                    }
                    final Bitmap result = frame;
                    final int finalKey = decodedKey;
                    ui.post(
                            () -> {
                                busy = false;
                                if (!closed && token == gesture) {
                                    if (result != null) {
                                        extractionFailedNoFrame = false;
                                        hardUnsupported = false;
                                        consecutiveFailures = 0;
                                        cache.put(finalKey, result);
                                        lastReady = finalKey;
                                        long elapsed =
                                                Math.max(1L, SystemClock.uptimeMillis() - started);
                                        readMs = Math.min(2500L, (readMs * 2L + elapsed) / 3L);
                                        perf.report(
                                                TvSeekPerf.Event.DECODED,
                                                "ready",
                                                sampleTime(finalKey),
                                                target,
                                                started,
                                                result.getWidth(),
                                                result.getHeight());
                                        if (finalKey != wanted
                                                && !near(finalKey, SystemClock.uptimeMillis()))
                                            perf.report(
                                                    TvSeekPerf.Event.DROPPED,
                                                    "outside_cursor",
                                                    sampleTime(finalKey),
                                                    target,
                                                    started,
                                                    0,
                                                    0);
                                    } else if (network) {
                                        consecutiveFailures++;
                                        if (shown < 0
                                                && lastReady < 0
                                                && (!transientFailure
                                                        || consecutiveFailures >= 2)) {
                                            extractionFailedNoFrame = true;
                                            if (!transientFailure || consecutiveFailures >= 3) {
                                                hardUnsupported = true;
                                            }
                                            showPendingPlaceholder();
                                        }
                                        // One failure must not trigger a request storm on a server
                                        // without Range; collapse cleanly instead of hanging.
                                        retryAfter =
                                                transientFailure
                                                                && commit.active()
                                                                && finalKey != wanted
                                                        ? 0
                                                        : SystemClock.uptimeMillis()
                                                                + (hardUnsupported
                                                                        ? 15000L
                                                                        : 2500L);
                                    } else {
                                        consecutiveFailures++;
                                        if (shown < 0 && lastReady < 0) {
                                            extractionFailedNoFrame = true;
                                            if (consecutiveFailures >= 2) hardUnsupported = true;
                                            showPendingPlaceholder();
                                        }
                                        missing.put(finalKey, true);
                                    }
                                } else if (result != null) {
                                    perf.report(
                                            TvSeekPerf.Event.DROPPED,
                                            "gesture_ended",
                                            sampleTime(finalKey),
                                            target,
                                            started,
                                            0,
                                            0);
                                }
                                if (!closed && wanted >= 0) update(target, duration);
                            });
                });
    }

    private void releaseWarmRetrieverOnWorker() {
        TvFfmpegFrameExtractor.Session ff = warmFfmpeg;
        MediaMetadataRetriever r = warmRetriever;
        MediaDataSource s = warmSource;
        TvPreviewRangeFile f = warmFile;
        TvPreviewRangeFile.Budget wb = warmBudget;
        warmFfmpeg = null;
        ffmpegReady = false;
        warmRetriever = null;
        warmSource = null;
        warmFile = null;
        warmBudget = null;
        if (wb != null) {
            if (!closed && wb.sharedPages != null) sessionPages = wb.sharedPages;
            wb.cancel();
        }
        if (ff != null) {
            ff.close();
        }
        if (r != null) {
            try {
                r.release();
            } catch (Exception ignored) {
            }
        }
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
        if (f != null) {
            f.close();
        }
    }

    private Bitmap extract(
            int position, TvPreviewRangeFile.Budget currentBudget, boolean background) {
        long started = SystemClock.uptimeMillis();
        if (storyboard != null) {
            Bitmap picture =
                    TvStoryboardImage.decode(storyboard, storyboard.cue(position), currentBudget);
            if (picture == null && !background)
                perf.report(
                        TvSeekPerf.Event.FAILURE,
                        "cue_image",
                        sampleTime(position),
                        0,
                        started,
                        0,
                        0);
            return picture;
        }
        try {
            if (hls != null) return hls.frame(position, currentBudget, background ? null : perf);
            if (closed) return null;
            // Primary path: pure-CPU FFmpeg 7.1 persistent demuxer + keyframe-only software
            // decoder (4K/10-bit HEVC/H.264/AV1/VP9, MKV/MP4/TS, zero VPU contention).
            if (TvFfmpegFrameExtractor.isAvailable() && !ffmpegDisabledForSession) {
                Bitmap ffFrame = extractWithFfmpeg(position, currentBudget);
                if (ffFrame != null) return ffFrame;
                if (closed || currentBudget.cancelled()) return null;
            }
            if (preferSoftwareDecoder) {
                Bitmap swDirect = extractWithSoftwareFallback(position, currentBudget);
                if (swDirect != null) return swDirect;
                if (!background && !closed && !currentBudget.cancelled()) {
                    perf.report(
                            TvSeekPerf.Event.FAILURE, "decoder_frame", position, 0, started, 0, 0);
                }
                return null;
            }
            // Reuse a single warm MediaMetadataRetriever across seeks so MKV Cues / MP4 moov
            // parsing happens once per episode and is never aborted mid-_setDataSource on D-pad
            // taps.
            Bitmap result = null;
            try {
                if (warmRetriever == null) {
                    MediaMetadataRetriever retriever = new MediaMetadataRetriever();
                    try {
                        if (network) {
                            ensureWarmNetworkSource();
                            retriever.setDataSource(warmSource);
                        } else {
                            Uri uri = Uri.parse(address);
                            if (uri.getScheme() == null) retriever.setDataSource(address);
                            else if ("file".equalsIgnoreCase(uri.getScheme()))
                                retriever.setDataSource(uri.getPath());
                            else retriever.setDataSource(app, uri);
                        }
                        if (closed) {
                            try {
                                retriever.release();
                            } catch (Exception ignored) {
                            }
                            return null;
                        }
                        warmRetriever = retriever;
                    } catch (Throwable initErr) {
                        try {
                            retriever.release();
                        } catch (Exception ignored) {
                        }
                        throw initErr;
                    }
                } else if (warmFile != null) {
                    warmFile.resetFrameBudget();
                }
                if (closed) return null;
                result = decodeStill(warmRetriever, position * 1000L);
            } catch (Exception | OutOfMemoryError retrieverErr) {
                if (warmRetriever != null) {
                    try {
                        warmRetriever.release();
                    } catch (Exception ignored) {
                    }
                    warmRetriever = null;
                }
                if (closed || currentBudget.cancelled()) throw retrieverErr;
            }
            if (result == null && !closed && !currentBudget.cancelled()) {
                // Hardware VPU decoder slot may be occupied by the active main player (common on
                // single-VPU Android TV SoCs) or blocked on API < 27 >1080p streams. Fall back to
                // pure software single-I-frame decoding.
                Bitmap swFrame = extractWithSoftwareFallback(position, currentBudget);
                if (swFrame != null) {
                    preferSoftwareDecoder = true;
                    releaseWarmRetrieverOnWorker();
                    return swFrame;
                }
                if (!background) {
                    perf.report(
                            TvSeekPerf.Event.FAILURE, "decoder_frame", position, 0, started, 0, 0);
                }
            }
            return result;
        } catch (Exception | OutOfMemoryError unreadable) {
            if (!currentBudget.cancelled() || warmFfmpeg == null || !warmFfmpeg.isOpen()) {
                releaseWarmRetrieverOnWorker();
            }
            if (!background) {
                if (!closed && !currentBudget.cancelled()) {
                    transientFailure = TvSeekPerf.isTransient(unreadable);
                }
                perf.report(
                        TvSeekPerf.Event.FAILURE,
                        TvSeekPerf.failure(unreadable),
                        position,
                        0,
                        started,
                        0,
                        0);
            }
            return null;
        }
    }

    private void ensureWarmNetworkSource() throws IOException {
        if (warmSource != null
                && warmFile != null
                && warmBudget != null
                && !warmBudget.cancelled()) {
            warmFile.resetFrameBudget();
            return;
        }
        TvPreviewRangeFile.Budget persistentBudget =
                TvPreviewRangeFile.Budget.forPlayback(null, false, playbackHeaders, sessionPages);
        warmBudget = persistentBudget;
        TvPreviewRangeFile file =
                new TvPreviewRangeFile(new URL(address), persistentBudget, playbackHeaders);
        MediaDataSource remote =
                new MediaDataSource() {
                    @Override
                    public synchronized int readAt(long p, byte[] b, int off, int n)
                            throws IOException {
                        return file.read(p, b, off, n);
                    }

                    @Override
                    public synchronized long getSize() throws IOException {
                        return file.size();
                    }

                    @Override
                    public synchronized void close() {
                        file.close();
                    }
                };
        warmFile = file;
        warmSource = remote;
    }

    private void ensureWarmFfmpegSession(TvPreviewRangeFile.Budget callBudget) throws IOException {
        if (warmFfmpeg != null && warmFfmpeg.isOpen()) {
            if (warmFile != null) warmFile.resetFrameBudget();
            ffmpegReady = true;
            return;
        }
        if (warmFfmpeg != null) {
            warmFfmpeg.close();
            warmFfmpeg = null;
            ffmpegReady = false;
        }
        TvFfmpegFrameExtractor.CancelledCheck cancelCheck =
                () -> closed || (callBudget != null && callBudget.cancelled());
        TvFfmpegFrameExtractor.Session opened;
        if (network) {
            ensureWarmNetworkSource();
            warmFile.setActiveCallBudget(callBudget);
            try {
                opened =
                        TvFfmpegFrameExtractor.openRangeFile(
                                warmFile,
                                TvFfmpegFrameExtractor.DEFAULT_MAX_W,
                                TvFfmpegFrameExtractor.DEFAULT_MAX_H,
                                cancelCheck);
            } finally {
                warmFile.setActiveCallBudget(null);
            }
        } else {
            opened =
                    TvFfmpegFrameExtractor.openLocalFile(
                            app,
                            address,
                            TvFfmpegFrameExtractor.DEFAULT_MAX_W,
                            TvFfmpegFrameExtractor.DEFAULT_MAX_H,
                            cancelCheck);
        }
        if (closed) {
            if (opened != null) opened.close();
            return;
        }
        if (opened != null) {
            warmFfmpeg = opened;
            ffmpegReady = true;
        }
    }

    private Bitmap extractWithFfmpeg(int position, TvPreviewRangeFile.Budget currentBudget)
            throws IOException {
        if (closed || currentBudget.cancelled()) return null;
        ensureWarmFfmpegSession(currentBudget);
        if (warmFfmpeg == null || !warmFfmpeg.isOpen()) {
            // Native FFmpeg could not open this stream (e.g., unsupported container/codec);
            // disable for this episode and fall through to Android software extractor.
            if (!closed && !currentBudget.cancelled()) {
                ffmpegDisabledForSession = true;
            }
            return null;
        }
        TvFfmpegFrameExtractor.CancelledCheck cancelCheck =
                () -> closed || currentBudget.cancelled();
        if (warmFile != null) {
            warmFile.resetFrameBudget();
            warmFile.setActiveCallBudget(currentBudget);
        }
        try {
            return warmFfmpeg.decodeAt(position * 1000L, cancelCheck);
        } catch (IOException fatalSeekErr) {
            if (warmFfmpeg != null) {
                warmFfmpeg.close();
                warmFfmpeg = null;
                ffmpegReady = false;
            }
            if (closed || currentBudget.cancelled()) return null;
            throw fatalSeekErr;
        } finally {
            if (warmFile != null) {
                warmFile.setActiveCallBudget(null);
            }
        }
    }

    private Bitmap extractWithSoftwareFallback(
            int position, TvPreviewRangeFile.Budget currentBudget) {
        try {
            if (closed || currentBudget.cancelled()) return null;
            if (network) {
                ensureWarmNetworkSource();
                warmFile.setActiveCallBudget(currentBudget);
                try {
                    return TvSoftwareFrameExtractor.decodeFromDataSource(
                            warmSource,
                            position * 1000L,
                            256,
                            144,
                            () -> closed || currentBudget.cancelled());
                } finally {
                    warmFile.setActiveCallBudget(null);
                }
            }
            return TvSoftwareFrameExtractor.decodeFromLocalFile(
                    app,
                    address,
                    position * 1000L,
                    256,
                    144,
                    () -> closed || currentBudget.cancelled());
        } catch (Exception | OutOfMemoryError ignored) {
            return null;
        }
    }

    static Bitmap decodeStill(MediaMetadataRetriever retriever, long micros) {
        if (Build.VERSION.SDK_INT >= 27) {
            return retriever.getScaledFrameAtTime(
                    micros, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 256, 144);
        }
        String wStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
        String hStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
        if (wStr != null && hStr != null) {
            try {
                int w = Integer.parseInt(wStr.trim());
                int h = Integer.parseInt(hStr.trim());
                if (w <= 0 || h <= 0 || (long) w * h > 1920L * 1080) return null;
            } catch (NumberFormatException ignored) {
            }
        }
        Bitmap full = retriever.getFrameAtTime(micros, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
        if (full == null) return null;
        float scale = Math.min(1f, Math.min(256f / full.getWidth(), 144f / full.getHeight()));
        Bitmap small =
                Bitmap.createScaledBitmap(
                        full,
                        Math.max(1, Math.round(full.getWidth() * scale)),
                        Math.max(1, Math.round(full.getHeight() * scale)),
                        true);
        if (small != full) full.recycle();
        return small;
    }

    private void ensurePanel() {
        if (panel == null) {
            Context context = layer.getContext();
            panel =
                    new LinearLayout(context) {
                        private int lastDrawn = -1;

                        @Override
                        protected void dispatchDraw(android.graphics.Canvas canvas) {
                            long now = SystemClock.uptimeMillis();
                            if (commit.expired(now)) return;
                            super.dispatchDraw(canvas);
                            if (shown >= 0 && shown == wanted && commit.drew(now)) {
                                perf.report(
                                        TvSeekPerf.Event.COMMIT_DRAW,
                                        "drawn",
                                        sampleTime(shown),
                                        target,
                                        commit.startedAt(),
                                        getWidth(),
                                        getHeight());
                                ui.removeCallbacks(expireCommit);
                                ui.postAtTime(expireCommit, commit.expiresAt());
                            }
                            if (shown >= 0 && shown != lastDrawn) {
                                lastDrawn = shown;
                                perf.report(
                                        TvSeekPerf.Event.SHOWN,
                                        "drawn",
                                        sampleTime(shown),
                                        target,
                                        0L,
                                        getWidth(),
                                        getHeight());
                            }
                        }
                    };
            panel.setTag("tv-seek-frame-preview");
            panel.setOrientation(LinearLayout.VERTICAL);
            panel.setGravity(Gravity.CENTER_HORIZONTAL);
            panel.setImportantForAccessibility(
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            float cornerRadius = Math.max(8, width / 16f);
            if (context instanceof MainActivity && ((MainActivity) context).isTvDevice()) {
                MainActivity host = (MainActivity) context;
                panel.setBackground(
                        TvGlassTier.createLiquidPanel(
                                host, cornerRadius, TvGlassTier.currentTier(host)));
            } else {
                GradientDrawable background = new GradientDrawable();
                background.setColor(0xD8141923);
                background.setCornerRadius(cornerRadius);
                background.setStroke(Math.max(1, (int) (width / 120f)), 0x58FFFFFF);
                panel.setBackground(background);
            }
            panel.setClipToOutline(true);
            imageFrame = new FrameLayout(context);
            imageFrame.setBackgroundColor(0xFF151922);
            image = new ImageView(context);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            image.setBackgroundColor(Color.TRANSPARENT);
            imageFrame.addView(image, new FrameLayout.LayoutParams(-1, -1));
            loadingHint = new TextView(context);
            loadingHint.setGravity(Gravity.CENTER);
            loadingHint.setTextColor(0xB8C7D1E0);
            loadingHint.setTextSize(11.5f);
            loadingHint.setSingleLine();
            loadingHint.setText("提取画面…");
            imageFrame.addView(loadingHint, new FrameLayout.LayoutParams(-1, -1));
            panel.addView(imageFrame, new LinearLayout.LayoutParams(-1, height));
            caption = new TextView(context);
            caption.setGravity(Gravity.CENTER);
            caption.setTextColor(Color.WHITE);
            caption.setTextSize(13);
            caption.setTypeface(Typeface.MONOSPACE);
            caption.setSingleLine();
            caption.setPadding(0, Math.max(2, width / 48), 0, Math.max(2, width / 48));
            caption.setText("00:00");
            panel.addView(caption, new LinearLayout.LayoutParams(-1, -2));
            FrameLayout.LayoutParams lp =
                    new FrameLayout.LayoutParams(width, -2, Gravity.TOP | Gravity.LEFT);
            panel.setVisibility(View.INVISIBLE);
            layer.addView(panel, lp);
        }
    }

    private void showPendingPlaceholder() {
        if (panel == null || caption == null) return;
        caption.setText(PlaybackController.formatTime(target));
        if (imageFrame != null) {
            if (extractionFailedNoFrame) {
                imageFrame.setVisibility(View.GONE);
            } else {
                imageFrame.setVisibility(View.VISIBLE);
                if (loadingHint != null) {
                    boolean hasPicture = image != null && image.getDrawable() != null;
                    loadingHint.setVisibility(hasPicture ? View.GONE : View.VISIBLE);
                }
            }
        }
        anchor.showPicture(panel);
    }

    private void show(int key, Bitmap frame) {
        boolean changed = shown != key;
        if (imageFrame != null) imageFrame.setVisibility(View.VISIBLE);
        if (loadingHint != null) loadingHint.setVisibility(View.GONE);
        if (changed) {
            image.setImageBitmap(frame);
        }
        if (key == wanted) {
            caption.setText(
                    (storyboard == null ? "约 " : "")
                            + PlaybackController.formatTime(sampleTime(key)));
        } else {
            caption.setText(PlaybackController.formatTime(target));
        }
        shown = key;
        String placement = anchor.showPicture(panel);
        if (changed) {
            perf.report(
                    TvSeekPerf.Event.BOUND,
                    placement,
                    sampleTime(key),
                    target,
                    0L,
                    panel.getWidth(),
                    panel.getHeight());
            panel.postInvalidateOnAnimation();
        }
    }

    private void hide() {
        anchor.clearPicture();
        if (panel != null) {
            if (budget == null) panel.setVisibility(View.GONE);
            image.setImageDrawable(null);
            if (loadingHint != null) loadingHint.setVisibility(View.VISIBLE);
        }
        shown = -1;
    }

    void cancel() {
        commit.clear();
        transientFailure = false;
        ui.removeCallbacks(expireCommit);
        gesture++;
        ui.removeCallbacks(dispatch);
        if (budget != null) {
            if (!closed && budget.sharedPages != null) sessionPages = budget.sharedPages;
            budget.cancel();
        }
        budget = null;
        wanted = -1;
        lastReady = -1;
        remoteGesture = null;
        nextRead = 0;
        hide();
        if (!closed && isExtractorWarm() && bgConsecutiveFailures < 3) {
            scheduleBackgroundPreSample(900L);
        }
    }

    void close() {
        if (closed) return;
        closed = true;
        ui.removeCallbacks(deferredWarmup);
        cancelBackgroundPreSample();
        sessionPages = null;
        TvPreviewRangeFile.Budget wb = warmBudget;
        if (wb != null) wb.cancel();
        cancel();
        WORKER.execute(this::releaseWarmRetrieverOnWorker);
        if (panel != null) layer.removeView(panel);
        cache.evictAll();
    }
}
