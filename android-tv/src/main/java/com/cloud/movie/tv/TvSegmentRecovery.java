package com.cloud.movie.tv;

/** One renewal per established Media3 playback, excluding paused and buffering time. */
final class TvSegmentRecovery {
    private static final long MIN_PLAYED_MS = 60_000L;
    private long started = -1;
    private long accumulated;
    private boolean consumed;

    void reset() {
        started = -1;
        accumulated = 0;
        consumed = false;
    }

    void playing(boolean active, long nowMs) {
        if (active) {
            if (started < 0) started = nowMs;
        } else if (started >= 0) {
            accumulated += Math.max(0, nowMs - started);
            started = -1;
        }
    }

    boolean take(int status, boolean ownedSegment, long nowMs) {
        if (consumed || !ownedSegment || (status != 403 && status != 404)) return false;
        long activeMs = started < 0 ? 0 : Math.max(0, nowMs - started);
        if (accumulated + activeMs < MIN_PLAYED_MS) return false;
        consumed = true;
        return true;
    }
}
