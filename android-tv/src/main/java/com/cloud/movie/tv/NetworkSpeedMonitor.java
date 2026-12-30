// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import android.os.Handler;
import android.os.Looper;
import java.util.Locale;

/**
 * Lightweight, lifecycle-safe real-time network speed monitor for playback loading & buffering
 * overlays. Prefers active player-engine byte throughput when available (MPV {@code cache-speed},
 * ExoPlayer/Media3 {@code TransferListener}) and seamlessly falls back to TrafficStats
 * UID RX deltas so pre-player URL resolution, live streams, and SystemPlayer all report live speed.
 */
final class NetworkSpeedMonitor {
    static final long SAMPLE_INTERVAL_MS = 600L;

    interface RateSource {
        /** Returns active player bytes/sec or {@code -1} to fall back to UID TrafficStats. */
        long engineBytesPerSec();

        default boolean localMedia() {
            return false;
        }

        default int sessionId() {
            return 0;
        }
    }

    interface Listener {
        void onSpeedUpdated(long bytesPerSec, String formatted);
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final RateSource rateSource;
    private final Listener listener;
    private final TvUidTraffic.Window uid;
    private boolean running;
    private int sessionId;
    private long smoothedRate = -1L;

    private final Runnable ticker =
            new Runnable() {
                @Override
                public void run() {
                    if (!running) return;
                    sampleAndDispatch();
                    if (running) {
                        handler.postDelayed(this, SAMPLE_INTERVAL_MS);
                    }
                }
            };

    NetworkSpeedMonitor(MainActivity a, Listener listener) {
        this(
                a.uidTraffic,
                new RateSource() {
                    @Override
                    public long engineBytesPerSec() {
                        return engineRate(a.player);
                    }

                    @Override
                    public boolean localMedia() {
                        return isLocalPlayback(a);
                    }

                    @Override
                    public int sessionId() {
                        return a.playbackSessionId;
                    }
                },
                listener);
    }

    NetworkSpeedMonitor(TvUidTraffic traffic, RateSource rateSource, Listener listener) {
        uid = traffic.new Window();
        this.rateSource = rateSource;
        this.listener = listener;
    }

    void start() {
        start(true);
    }

    void start(boolean sampleUidBaseline) {
        if (running) return;
        running = true;
        resetSession(sampleUidBaseline);
    }

    /** Clears previous playback session rate immediately without stopping active sampling. */
    void resetSession() {
        resetSession(true);
    }

    private void resetSession(boolean sampleUidBaseline) {
        uid.reset();
        sessionId = rateSource.sessionId();
        dispatch(-1L);
        if (running) {
            if (sampleUidBaseline && !rateSource.localMedia()) uid.sample(null);
            handler.removeCallbacks(ticker);
            handler.postDelayed(ticker, SAMPLE_INTERVAL_MS);
        }
    }

    void stop() {
        if (!running) return;
        running = false;
        handler.removeCallbacks(ticker);
        uid.reset();
        smoothedRate = -1L;
    }

    boolean isRunning() {
        return running;
    }

    static long engineRate(MoviePlayer player) {
        try {
            return player != null ? player.networkSpeedBytesPerSec() : -1L;
        } catch (Throwable ignored) {
            return -1L;
        }
    }

    void sampleAndDispatch() {
        if (!running) return;
        if (sessionId != rateSource.sessionId()) {
            uid.reset();
            sessionId = rateSource.sessionId();
            dispatch(-1L);
        }
        if (rateSource.localMedia()) {
            uid.reset();
            dispatch(-1L);
            return;
        }
        long engine = rateSource.engineBytesPerSec();
        if (engine >= 0L) {
            uid.sample(null);
            dispatch(engine);
        } else {
            uid.sample(
                    rate -> {
                        if (running
                                && sessionId == rateSource.sessionId()
                                && !rateSource.localMedia()) {
                            dispatch(rate);
                        }
                    });
        }
    }

    private void dispatch(long rawRate) {
        smoothedRate = smoothRate(smoothedRate, rawRate);
        long displayRate = Math.max(0L, smoothedRate);
        if (listener != null) listener.onSpeedUpdated(displayRate, formatSpeedLabel(displayRate));
    }

    static boolean isLocalPlayback(MainActivity a) {
        if (a.activeEpisode != null) return isLocalMediaUrl(a.activeEpisode.url);
        // A finished download can go straight to the player with no catalog episode.
        return a.playbackControls != null
                && a.playbackControls.resolved != null
                && isLocalMediaUrl(a.playbackControls.resolved.url);
    }

    /** Returns true for clearly local media paths/URIs that perform no network transfer. */
    static boolean isLocalMediaUrl(String url) {
        if (url == null) return false;
        String trimmed = url.trim();
        if (trimmed.isEmpty()) return false;
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("file:")
                || lower.startsWith("content:")
                || lower.startsWith("android.resource:")
                || trimmed.startsWith("/")) {
            return true;
        }
        return false;
    }

    /** Pure-JVM rate helper returning bytes/sec or -1 on invalid intervals. */
    static long computeRateBytesPerSec(long deltaBytes, long deltaMs) {
        if (deltaMs <= 0L || deltaBytes < 0L) return -1L;
        return Math.round((deltaBytes * 1000.0) / (double) deltaMs);
    }

    /** Exponential smoothing favoring quick ramp-up while avoiding noisy jumps. */
    static long smoothRate(long previous, long current) {
        if (current < 0L) return -1L;
        if (previous < 0L) return current;
        if (current == 0L) return previous < 2048L ? 0L : Math.round(previous * 0.35);
        return Math.round(previous * 0.35 + current * 0.65);
    }

    /** Formats a raw bytes/sec value into crisp fixed-unit human text; unknown/zero renders 0 KB/s. */
    static String formatSpeed(long bytesPerSec) {
        if (bytesPerSec <= 0L) return "0 KB/s";
        if (bytesPerSec < 1024L) return bytesPerSec + " B/s";
        double kb = bytesPerSec / 1024.0;
        if (kb < 1024.0) return String.format(Locale.US, "%.0f KB/s", kb);
        double mb = kb / 1024.0;
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB/s", mb);
        return String.format(Locale.US, "%.2f GB/s", mb / 1024.0);
    }

    static String formatSpeedLabel(long bytesPerSec) {
        return "实时网速 " + formatSpeed(bytesPerSec);
    }
}
