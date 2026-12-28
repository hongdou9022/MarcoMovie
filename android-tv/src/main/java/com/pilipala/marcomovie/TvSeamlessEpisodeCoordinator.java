// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import java.util.Locale;

/**
 * Pure-JVM policy & timing coordinator for seamless next-episode pre-caching, gapless Media3
 * playlist queueing, in-place {@code SurfaceView} reuse, and Intro/Outro skip coupling.
 *
 * <p>Coordinates three stages as the active episode approaches its effective end (either its
 * configured Outro Skip point {@code outroNodeMs} or full {@code durationMs}):
 * <ol>
 *   <li><b>Tail-aware pre-cache ({@code effectiveEnd - 75s})</b>: resolves the next episode URL and
 *       warms either direct HTTP Range blocks in {@link MediaDiskCache} (dynamically sized by RAM
 *       tier & 4K hint) or HLS playlists + post-intro segments in {@link HlsStreamProxy}. Refreshes
 *       any aged (> 4 min) cached URL within the final 45s so short-TTL CDN tokens never expire.
 *   <li><b>Gapless Media3 queue arming ({@code effectiveEnd - 35s})</b>: appends the next episode's
 *       {@code MediaSource} directly onto the active {@code ExoPlayer} pipeline so Media3 buffers
 *       and primes the boundary ahead of time.
 *   <li><b>Intro/Outro linked transition</b>: when Outro Skip fires (or natural episode end occurs),
 *       transitions in-place on the live {@code SurfaceView} directly to the next episode's
 *       configured Intro Skip offset (or existing mid-episode history bookmark) with zero view
 *       teardown and zero black screen flash.
 * </ol>
 */
final class TvSeamlessEpisodeCoordinator {
    static final long PREFETCH_LEAD_MS = 75_000L;
    static final long UNKNOWN_DURATION_PREFETCH_AFTER_MS = 30_000L;
    static final long AGED_URL_REFRESH_LEAD_MS = 45_000L;
    static final long AGED_URL_THRESHOLD_MS = 4L * 60L * 1000L;
    static final long ARM_QUEUE_LEAD_MS = 35_000L;

    static final int PREFETCH_BYTES_STANDARD_TV = 1536 * 1024; // 1.5 MiB (6 x 256 KiB blocks)
    static final int PREFETCH_BYTES_HIGH_RAM_HD = 2 * 1024 * 1024; // 2 MiB
    static final int PREFETCH_BYTES_HIGH_RAM_4K = 4 * 1024 * 1024; // 4 MiB

    private TvSeamlessEpisodeCoordinator() {}

    /**
     * Resolves the effective transition timestamp of the current episode: if an Outro Skip marker
     * {@code outroNodeMs} lies strictly inside {@code (0, durationMs)}, uses {@code outroNodeMs} so
     * pre-caching and queue arming complete <i>before</i> Outro Skip triggers.
     */
    static long resolveEffectiveEndMs(long durationMs, long outroNodeMs) {
        if (durationMs <= 0L) return 0L;
        if (outroNodeMs > 0L && outroNodeMs < durationMs) {
            return outroNodeMs;
        }
        return durationMs;
    }

    static boolean shouldTriggerNextPrefetch(long positionMs, long durationMs, long outroNodeMs) {
        if (positionMs < 0L) return false;
        long effectiveEnd = resolveEffectiveEndMs(durationMs, outroNodeMs);
        if (effectiveEnd <= 0L) {
            return positionMs >= UNKNOWN_DURATION_PREFETCH_AFTER_MS;
        }
        long triggerAt = Math.max(5_000L, effectiveEnd - PREFETCH_LEAD_MS);
        return positionMs >= triggerAt;
    }

    /**
     * Returns {@code true} when an earlier prefetched URL is older than 4 minutes and playback has
     * entered the final 45-second window before {@code effectiveEndMs}, ensuring short-TTL spider or
     * netdisk CDN signatures are refreshed right before switching.
     */
    static boolean shouldRefreshAgingPrefetch(
            long resolvedAgeMs, long positionMs, long durationMs, long outroNodeMs) {
        if (resolvedAgeMs < AGED_URL_THRESHOLD_MS || durationMs <= 0L) return false;
        long effectiveEnd = resolveEffectiveEndMs(durationMs, outroNodeMs);
        if (effectiveEnd <= 0L) return false;
        long refreshWindowStart = Math.max(5_000L, effectiveEnd - AGED_URL_REFRESH_LEAD_MS);
        return positionMs >= refreshWindowStart;
    }

    static boolean shouldArmGaplessQueue(
            long positionMs,
            long durationMs,
            long outroNodeMs,
            boolean autoNextEnabled,
            int repeatMode,
            boolean sleepEndsAtEpisode) {
        if (sleepEndsAtEpisode) return false;
        // repeatMode == 1 is single-episode repeat; repeatMode == 2 is playlist loop.
        if (repeatMode == 1) return false;
        if (!autoNextEnabled && repeatMode != 2) return false;
        long effectiveEnd = resolveEffectiveEndMs(durationMs, outroNodeMs);
        if (effectiveEnd <= 0L) return false;
        long armAt = Math.max(3_000L, effectiveEnd - ARM_QUEUE_LEAD_MS);
        return positionMs >= armAt;
    }

    static final long EARLY_SEAMLESS_PREFETCH_AFTER_MS = 3_000L;
    static final long TAIL_FAST_WINDOW_MS = 45_000L;

    static boolean shouldTriggerEarlySeamlessPrefetch(
            long positionMs, long durationMs, long outroNodeMs, boolean seamlessEnabled) {
        if (!seamlessEnabled || positionMs < 0L) return false;
        if (shouldTriggerNextPrefetch(positionMs, durationMs, outroNodeMs)) return true;
        return positionMs >= EARLY_SEAMLESS_PREFETCH_AFTER_MS;
    }

    static boolean isInTailFastWindow(long positionMs, long durationMs, long outroNodeMs) {
        if (positionMs < 0L || durationMs <= 0L) return false;
        long effectiveEnd = resolveEffectiveEndMs(durationMs, outroNodeMs);
        return effectiveEnd > 0L && (effectiveEnd - positionMs) <= TAIL_FAST_WINDOW_MS;
    }

    static boolean shouldArmSeamlessQueueNow(
            long positionMs,
            long durationMs,
            long outroNodeMs,
            boolean seamlessEnabled,
            boolean autoNextEnabled,
            int repeatMode,
            boolean sleepEndsAtEpisode,
            boolean hasFreshPrefetch) {
        if (!seamlessEnabled || sleepEndsAtEpisode || repeatMode == 1 || !hasFreshPrefetch) {
            return false;
        }
        if (shouldArmGaplessQueue(
                positionMs, durationMs, outroNodeMs, autoNextEnabled, repeatMode, false)) {
            return true;
        }
        return positionMs >= EARLY_SEAMLESS_PREFETCH_AFTER_MS
                && (autoNextEnabled || repeatMode == 2);
    }

    static boolean shouldSuppressHudOnEpisodeSwitch(
            boolean tvDevice,
            boolean miniMode,
            boolean inPlayer,
            boolean automatic,
            boolean seamlessEnabled) {
        return tvDevice && !miniMode && inPlayer && (automatic || seamlessEnabled);
    }

    static int resolvePrefetchHeadBytes(
            int memoryClassMb, boolean isLowRamDevice, boolean is4kHint) {
        if (isLowRamDevice || memoryClassMb <= 128) return 0;
        if (memoryClassMb >= 256) {
            return is4kHint ? PREFETCH_BYTES_HIGH_RAM_4K : PREFETCH_BYTES_HIGH_RAM_HD;
        }
        return PREFETCH_BYTES_STANDARD_TV;
    }

    static int resolveHlsPrefetchSegments(int memoryClassMb, boolean isLowRamDevice) {
        if (isLowRamDevice || memoryClassMb <= 128) return 0;
        return memoryClassMb >= 256 ? 3 : 2;
    }

    static boolean looksLike4kHint(String episodeName, String lineName, int currentVideoWidth) {
        if (currentVideoWidth >= 3200) return true;
        String meta =
                ((episodeName == null ? "" : episodeName)
                                + " "
                                + (lineName == null ? "" : lineName))
                        .toLowerCase(Locale.ROOT);
        return meta.contains("4k") || meta.contains("2160p") || meta.contains("uhd");
    }

    /**
     * Computes the exact target start position (ms) for the next episode:
     * <ul>
     *   <li>Preserves any existing mid-episode history bookmark ({@code savedBookmarkResumeMs > 0}).
     *   <li>Otherwise, when chaining episodes automatically (Outro Skip or natural episode end),
     *       couples directly to {@code nextIntroMs} so the next episode opens straight into the
     *       main feature past its intro.
     *   <li>Clamps safely against {@code knownNextDurationMs} when positive so an oversized intro
     *       marker on a short bonus clip never seeks past EOF.
     * </ul>
     */
    static int resolveNextStartPositionMs(
            int savedBookmarkResumeMs,
            int nextIntroMs,
            int knownNextDurationMs,
            boolean automaticContinuousSwitch) {
        int candidate = 0;
        if (savedBookmarkResumeMs > 0) {
            candidate = savedBookmarkResumeMs;
        } else if (automaticContinuousSwitch && nextIntroMs > 0) {
            candidate = nextIntroMs;
        }
        if (candidate <= 0) return 0;
        if (knownNextDurationMs > 0 && candidate >= knownNextDurationMs - 1500) {
            return 0;
        }
        return candidate;
    }
}
