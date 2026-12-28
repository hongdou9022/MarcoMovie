// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

/**
 * Pure-JVM eligibility policy for reusing a live Media3 {@link MoviePlayer} kernel across
 * consecutive episodes of the same series.
 *
 * <p>Reusing the underlying {@code ExoPlayer} instance during same-series episode switches avoids
 * repeated player/thread/codec-list initialization overhead while strictly refusing reuse whenever
 * the engine flavor, decoder mode, DRM scheme, output mode, or health state differs.
 */
final class TvKernelReusePolicy {
    static final class SessionSpec {
        final String siteKey;
        final String videoId;
        final boolean live;
        final boolean ijkMode;
        final int decoderMode;
        final boolean dv5Gl;
        final boolean compatibleOutput;
        final boolean softwareFallback;
        final boolean audioSoftwareFallback;
        final String drmScheme;
        final boolean blurayIso;
        final String playbackPrefsSignature;

        SessionSpec(
                String siteKey,
                String videoId,
                boolean live,
                boolean ijkMode,
                int decoderMode,
                boolean dv5Gl,
                boolean compatibleOutput,
                boolean softwareFallback,
                boolean audioSoftwareFallback,
                String drmScheme,
                boolean blurayIso) {
            this(
                    siteKey,
                    videoId,
                    live,
                    ijkMode,
                    decoderMode,
                    dv5Gl,
                    compatibleOutput,
                    softwareFallback,
                    audioSoftwareFallback,
                    drmScheme,
                    blurayIso,
                    "");
        }

        SessionSpec(
                String siteKey,
                String videoId,
                boolean live,
                boolean ijkMode,
                int decoderMode,
                boolean dv5Gl,
                boolean compatibleOutput,
                boolean softwareFallback,
                boolean audioSoftwareFallback,
                String drmScheme,
                boolean blurayIso,
                String playbackPrefsSignature) {
            this.siteKey = siteKey == null ? "" : siteKey.trim();
            this.videoId = videoId == null ? "" : videoId.trim();
            this.live = live;
            this.ijkMode = ijkMode;
            this.decoderMode = decoderMode;
            this.dv5Gl = dv5Gl;
            this.compatibleOutput = compatibleOutput;
            this.softwareFallback = softwareFallback;
            this.audioSoftwareFallback = audioSoftwareFallback;
            this.drmScheme =
                    drmScheme == null ? "" : drmScheme.trim().toLowerCase(java.util.Locale.ROOT);
            this.blurayIso = blurayIso;
            this.playbackPrefsSignature =
                    playbackPrefsSignature == null ? "" : playbackPrefsSignature;
        }
    }

    private TvKernelReusePolicy() {}

    static boolean canReuseMedia3Kernel(
            SessionSpec previous,
            SessionSpec next,
            boolean previousReleased,
            boolean previousHadFatalError) {
        if (previous == null || next == null) return false;
        if (previousReleased || previousHadFatalError) return false;
        if (previous.live || next.live) return false;
        if (previous.blurayIso || next.blurayIso) return false;
        if (previous.dv5Gl || next.dv5Gl) return false;
        if (previous.softwareFallback || next.softwareFallback) return false;
        // Never reuse across DRM sessions (avoids legacy TV MediaDrm slot exhaustion).
        if (!previous.drmScheme.isEmpty() || !next.drmScheme.isEmpty()) return false;
        if (previous.siteKey.isEmpty() || !previous.siteKey.equals(next.siteKey)) return false;
        if (previous.videoId.isEmpty() || !previous.videoId.equals(next.videoId)) return false;
        if (previous.ijkMode != next.ijkMode) return false;
        if (previous.decoderMode != next.decoderMode) return false;
        if (previous.audioSoftwareFallback != next.audioSoftwareFallback) return false;
        if (previous.compatibleOutput != next.compatibleOutput) return false;
        return previous.playbackPrefsSignature.equals(next.playbackPrefsSignature);
    }

    /**
     * Quick check before leaving the current episode: determines whether the live {@link
     * MoviePlayer} is even a candidate to park for same-series reuse.
     */
    static boolean isParkCandidate(
            SessionSpec current,
            String nextSiteKey,
            String nextVideoId,
            boolean currentReleased,
            boolean currentHadFatalError) {
        if (current == null || currentReleased || currentHadFatalError) return false;
        if (current.live
                || current.blurayIso
                || current.dv5Gl
                || current.softwareFallback
                || !current.drmScheme.isEmpty()) {
            return false;
        }
        String nSite = nextSiteKey == null ? "" : nextSiteKey.trim();
        String nVid = nextVideoId == null ? "" : nextVideoId.trim();
        return !current.siteKey.isEmpty()
                && current.siteKey.equals(nSite)
                && !current.videoId.isEmpty()
                && current.videoId.equals(nVid);
    }
}
