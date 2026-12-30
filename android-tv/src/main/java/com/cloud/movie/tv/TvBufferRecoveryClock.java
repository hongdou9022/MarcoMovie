package com.cloud.movie.tv;

/** Monotonic, session-local buffering observations. All calls are made on the player looper. */
final class TvBufferRecoveryClock {
    private static final int HISTORY = 3;
    private final long[] ends = new long[HISTORY], lengths = new long[HISTORY];
    private int index;
    private long started = -1, position;

    static int limit(int mode) {
        switch (mode) {
            case 1:
                return 5000;
            case 2:
                return 15000;
            case 3:
                return Integer.MAX_VALUE;
            default:
                return 8000;
        }
    }

    void suspend() {
        started = -1;
        index = 0;
        java.util.Arrays.fill(ends, -1);
        java.util.Arrays.fill(lengths, 0);
    }

    TvBufferRecoveryClock() {
        suspend();
    }

    /** A pause, seek, offline interval, or actual playback movement restarts the window. */
    boolean observe(long now, long currentPosition, boolean eligible, int mode) {
        if (!eligible || mode == 3) {
            suspend();
            return false;
        }
        if (started < 0 || now < started || Math.abs(currentPosition - position) > 1250) {
            started = now;
            position = currentPosition;
            return false;
        }
        long elapsed = now - started, previous = 0;
        int runs = 1;
        for (int i = 0; i < HISTORY; i++) {
            if (ends[i] >= 0 && now >= ends[i] && now - ends[i] <= 60000) {
                runs++;
                previous += lengths[i];
            }
        }
        return elapsed >= limit(mode)
                || (runs >= 3 && elapsed >= 3000 && elapsed + previous > limit(mode));
    }

    /** Only completed, eligible buffering intervals contribute to the rolling window. */
    void end(long now, boolean eligible) {
        if (!eligible || (started >= 0 && now < started)) {
            suspend();
            return;
        }
        if (started >= 0) {
            int slot = index;
            index = (index + 1) % HISTORY;
            ends[slot] = now;
            lengths[slot] = now - started;
            started = -1;
        }
    }
}
