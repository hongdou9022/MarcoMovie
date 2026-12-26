package com.cloud.movie.tv;

/**
 * A pending remote seek belongs to exactly one player session. All calls are on
 * the UI thread. The caller schedules the idle flush and handles persistence.
 */
final class TvSeekBatch {
    static final long IDLE_MS = 250L;
    private Object owner;
    private int session, target;

    boolean belongsTo(Object player, int sessionId) {
        return owner != null && owner == player && session == sessionId;
    }

    int position(Object player, int sessionId, int fallback) {
        return belongsTo(player, sessionId) ? target : fallback;
    }

    void offer(Object player, int sessionId, int position, int duration) {
        if (player == null || duration <= 0) return;
        owner = player;
        session = sessionId;
        target = (int) Math.max(0L, Math.min((long) duration, (long) position));
    }

    int relative(Object player, int sessionId, int current, long delta, int duration) {
        if (player == null || duration <= 0) return -1;
        int base = position(player, sessionId, current);
        long bounded = Math.max(-(long) duration, Math.min((long) duration, delta));
        int result = (int) Math.max(0L, Math.min((long) duration, (long) base + bounded));
        if (result != base) offer(player, sessionId, result, duration);
        return result;
    }

    int take(Object player, int sessionId) {
        int result = belongsTo(player, sessionId) ? target : -1;
        clear();
        return result;
    }

    void clear() {
        owner = null;
        session = 0;
        target = 0;
    }
}
