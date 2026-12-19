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
    private final LruCache<Integer, Bitmap> cache = new LruCache<>(12);
    private final Runnable dispatch = this::startLatest;
    private final android.util.SparseBooleanArray missing = new android.util.SparseBooleanArray();
    private LinearLayout panel;
    private FrameLayout imageFrame;
    private ImageView image;
    private TextView loadingHint;
    private TextView caption;
    private volatile boolean closed;
    private boolean busy, extractionFailedNoFrame;
    private int wanted = -1, shown = -1, lastReady = -1, target, duration;
    private long nextRead, retryAfter, readMs;
    private SeekGesture remoteGesture;
    private volatile int gesture;
    private volatile int latestTargetMs;
    private TvPreviewRangeFile.Budget budget;
    private TvPreviewRangeFile.Pages sessionPages;
    // Persistent warm MediaMetadataRetriever kept across seeks for the active episode (worker
    // thread only).
    private volatile TvPreviewRangeFile.Budget warmBudget;
    private volatile boolean preferSoftwareDecoder;
    private MediaMetadataRetriever warmRetriever;
    private MediaDataSource warmSource;
    private TvPreviewRangeFile warmFile;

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

    static TvSeekFramePreview create(
            MainActivity host, Cms.Site site, Cms.Episode episode, TvSeekPreviewAnchor anchor) {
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
                || BlurayIsoProxy.isBlurayProxyUrl(address)) {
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
            PreviewVariant variant = selectPreviewVariant(address, headers, qualities, qIdx);
            if (variant.lowerResFallback) {
                TvHlsFramePreview altHls =
                        TvHlsFramePreview.forPlayback(variant.url, variant.headers, "");
                if (altHls != null || TvPreviewRangeFile.isPlaybackMedia(variant.url, "")) {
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
        // HLS reads include a segment fetch and a cold TS decoder, unlike progressive Range reads.
        readMs = hls != null ? 1800 : network ? 400 : 100;
        width = PlayerChrome.vp(host, 192);
        height = PlayerChrome.vp(host, 108);
        perf.report(TvSeekPerf.Event.CREATED, "eligible", 0, 0, 0L, width, height);
    }

    void request(int positionMs, int durationMs) {
        endCommit();
        remoteGesture = null;
        update(positionMs, durationMs);
    }

    void requestRemote(SeekGesture remote) {
        endCommit();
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
            extractionFailedNoFrame = false;
            budget =
                    TvPreviewRangeFile.Budget.forPlayback(
                            hls == null ? null : hls.userAgent,
                            hls != null,
                            playbackHeaders,
                            sessionPages);
            ensurePanel();
            anchor.preparePicture(panel);
            showPendingPlaceholder();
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
            } else {
                showPendingPlaceholder();
            }
            if (remoteGesture == null || !remoteGesture.accelerated(SystemClock.uptimeMillis()))
                return;
        } else {
            long now = SystemClock.uptimeMillis();
            int closest = near(shown, now) ? shown : -1;
            if (near(lastReady, now)
                    && (closest < 0
                            || Math.abs((long) sampleTime(lastReady) - target)
                                    < Math.abs((long) sampleTime(closest) - target)))
                closest = lastReady;
            if (closest < 0 && lastReady >= 0 && cache.get(lastReady) != null) {
                closest = lastReady;
            }
            Bitmap nearby = closest < 0 ? null : cache.get(closest);
            if (nearby != null) show(closest, nearby);
            else showPendingPlaceholder();
        }
        if (!busy && !missing.get(wanted) && SystemClock.uptimeMillis() >= retryAfter) {
            // Keep a single pending dispatch. Repeated key pulses replace the target, never queue
            // work.
            ui.removeCallbacks(dispatch);
            long time = SystemClock.uptimeMillis();
            if (nextRead == 0) nextRead = time + (network ? 175 : 32);
            ui.postAtTime(dispatch, Math.max(time, nextRead));
        }
    }

    private void startLatest() {
        if (closed
                || busy
                || wanted < 0
                || budget == null
                || SystemClock.uptimeMillis() < retryAfter) return;
        if (!budget.active()) {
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
        if (!commit.reserve(index, now)) return;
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
                                            retryAfter = SystemClock.uptimeMillis() + 3000;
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
        nextRead = now + (network && storyboard == null ? 240 : 130);
        WORKER.execute(
                () -> {
                    Bitmap frame = null;
                    int decodedKey = key;
                    if (!closed && token == gesture) {
                        frame = extract(key, currentBudget);
                        // If warm container header init took time and the user scrubbed further,
                        // immediately decode the freshest target using the now-warm retriever.
                        int freshTarget = latestTargetMs;
                        int freshKey =
                                keyAt(
                                        Math.min(
                                                Math.max(0, freshTarget),
                                                Math.max(0, duration - 1)));
                        if (frame != null
                                && !closed
                                && token == gesture
                                && storyboard == null
                                && hls == null
                                && (warmRetriever != null || preferSoftwareDecoder)
                                && freshKey >= 0
                                && freshKey != decodedKey) {
                            Bitmap newer = extract(freshKey, currentBudget);
                            if (newer != null) {
                                frame = newer;
                                decodedKey = freshKey;
                            }
                        }
                    }
                    final Bitmap result = frame;
                    final int finalKey = decodedKey;
                    ui.post(
                            () -> {
                                busy = false;
                                if (!closed && token == gesture) {
                                    if (result != null) {
                                        extractionFailedNoFrame = false;
                                        cache.put(finalKey, result);
                                        lastReady = finalKey;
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
                                        readMs =
                                                Math.min(
                                                        3000L,
                                                        SystemClock.uptimeMillis() - started);
                                    } else if (network) {
                                        if (!transientFailure && shown < 0 && lastReady < 0) {
                                            extractionFailedNoFrame = true;
                                        }
                                        // One failure must not trigger a request storm on a server
                                        // without Range.
                                        retryAfter =
                                                transientFailure
                                                                && commit.active()
                                                                && finalKey != wanted
                                                        ? 0
                                                        : SystemClock.uptimeMillis() + 2500;
                                    } else {
                                        if (shown < 0 && lastReady < 0) {
                                            extractionFailedNoFrame = true;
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
        MediaMetadataRetriever r = warmRetriever;
        MediaDataSource s = warmSource;
        TvPreviewRangeFile f = warmFile;
        TvPreviewRangeFile.Budget wb = warmBudget;
        warmRetriever = null;
        warmSource = null;
        warmFile = null;
        warmBudget = null;
        if (wb != null) {
            if (wb.sharedPages != null) sessionPages = wb.sharedPages;
            wb.cancel();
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

    private Bitmap extract(int position, TvPreviewRangeFile.Budget currentBudget) {
        long started = SystemClock.uptimeMillis();
        if (storyboard != null) {
            Bitmap picture =
                    TvStoryboardImage.decode(storyboard, storyboard.cue(position), currentBudget);
            if (picture == null)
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
            if (hls != null) return hls.frame(position, currentBudget, perf);
            if (closed) return null;
            if (preferSoftwareDecoder) {
                Bitmap swDirect = extractWithSoftwareFallback(position, currentBudget);
                if (swDirect != null) return swDirect;
                if (!closed && !currentBudget.cancelled()) {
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
                perf.report(TvSeekPerf.Event.FAILURE, "decoder_frame", position, 0, started, 0, 0);
            }
            return result;
        } catch (Exception | OutOfMemoryError unreadable) {
            releaseWarmRetrieverOnWorker();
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

    private Bitmap extractWithSoftwareFallback(
            int position, TvPreviewRangeFile.Budget currentBudget) {
        try {
            if (closed || currentBudget.cancelled()) return null;
            if (network) {
                ensureWarmNetworkSource();
                return TvSoftwareFrameExtractor.decodeFromDataSource(
                        warmSource,
                        position * 1000L,
                        256,
                        144,
                        () -> closed || currentBudget.cancelled());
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
                            if (shown >= 0 && commit.drew(now)) {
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
            GradientDrawable background = new GradientDrawable();
            background.setColor(0xEE12151C);
            background.setCornerRadius(Math.max(4, width / 20));
            panel.setBackground(background);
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
                if (loadingHint != null) loadingHint.setVisibility(View.VISIBLE);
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
            caption.setText(
                    (storyboard == null ? "约 " : "")
                            + PlaybackController.formatTime(sampleTime(key)));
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
            if (budget.sharedPages != null) sessionPages = budget.sharedPages;
            budget.cancel();
        }
        budget = null;
        wanted = -1;
        lastReady = -1;
        remoteGesture = null;
        nextRead = 0;
        hide();
    }

    void close() {
        if (closed) return;
        closed = true;
        sessionPages = null;
        TvPreviewRangeFile.Budget wb = warmBudget;
        if (wb != null) wb.cancel();
        cancel();
        WORKER.execute(this::releaseWarmRetrieverOnWorker);
        if (panel != null) layer.removeView(panel);
        cache.evictAll();
    }
}
