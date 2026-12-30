package com.cloud.movie.tv;

/** Decisions for a single failure. The controller owns all mutations and deferred work. */
final class TvPlaybackErrorPolicy {
    private TvPlaybackErrorPolicy() {}

    static int resumePosition(int position, boolean prepared, int requested) {
        return position > 0 && (prepared || requested <= 0) ? position : Math.max(0, requested);
    }

    // A rejected short-lived plugin URL may be renewed once, never retried as an IO stall.
    static boolean allowOriginalRefresh(
            boolean unavailable, boolean renewPlugin, boolean restoringHistory) {
        return (!unavailable || renewPlugin) && !restoringHistory;
    }

    static boolean canReconnect(
            int code, boolean stuck, boolean unavailable, boolean live, int resumePosition) {
        return !unavailable
                && !live
                && (PlaybackFailure.retryableAsIo(code) || stuck)
                && resumePosition > 0;
    }

    static final class Reconnect {
        final int attempt;
        final int position;
        final boolean tryDirect;

        private Reconnect(int previous, boolean stuck, int resumePosition) {
            attempt = previous + 1;
            position = stuck && previous >= 1 ? Math.max(0, resumePosition - 5000) : resumePosition;
            tryDirect = stuck && previous == 0;
        }
    }

    /** Resolved URLs and their original episode share the same two-attempt budget. */
    static Reconnect reconnect(
            int resolvedCount, int originalCount, boolean stuck, int resumePosition) {
        int previous = Math.max(resolvedCount, originalCount);
        return previous < 2 ? new Reconnect(previous, stuck, resumePosition) : null;
    }

    static boolean retryHardware(
            int position, boolean retried, boolean software, boolean system, boolean dvProfile5) {
        return position >= 5000 && !retried && !software && !system && !dvProfile5;
    }

    enum BeforeFailover {
        REFRESH_CMS,
        CHECK_ISO,
        ADVANCE
    }

    static BeforeFailover beforeFailover(boolean rejected, boolean unavailable) {
        if (rejected) return BeforeFailover.REFRESH_CMS;
        return unavailable ? BeforeFailover.ADVANCE : BeforeFailover.CHECK_ISO;
    }

    static boolean useAlternativeBookmark(
            boolean unavailable,
            boolean prepared,
            int resumeAt,
            boolean restoringHistory,
            boolean hasFallbackBookmark) {
        return unavailable
                && !prepared
                && resumeAt >= 0
                && !restoringHistory
                && !hasFallbackBookmark;
    }
}
