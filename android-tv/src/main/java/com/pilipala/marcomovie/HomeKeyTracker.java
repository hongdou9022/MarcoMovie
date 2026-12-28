package com.pilipala.marcomovie;

/**
 * Tracks discrete home-screen key sequences:
 *
 * <ul>
 *   <li>Three discrete Up taps in 1s ({@link #up(long, int)})
 *   <li>Two discrete Menu taps in 450ms ({@link #menuTap(long, int)}) to open the NAS / Marco
 *       resource library chooser from anywhere on Home.
 * </ul>
 */
final class HomeKeyTracker {
    static final long MENU_DOUBLE_TAP_WINDOW_MS = 450L;

    int taps;
    long first;
    long lastMenuTapMs;

    boolean up(long time, int repeat) {
        if (repeat != 0) {
            reset();
            return false;
        }
        if (taps == 0 || time < first || time - first > 1000) {
            first = time;
            taps = 1;
            return false;
        }
        if (++taps == 3) {
            reset();
            return true;
        }
        return false;
    }

    boolean menuTap(long timeMs, int repeat) {
        if (repeat != 0) {
            resetMenu();
            return false;
        }
        if (lastMenuTapMs > 0L
                && timeMs >= lastMenuTapMs
                && timeMs - lastMenuTapMs <= MENU_DOUBLE_TAP_WINDOW_MS) {
            resetMenu();
            return true;
        }
        lastMenuTapMs = Math.max(1L, timeMs);
        return false;
    }

    void resetMenu() {
        lastMenuTapMs = 0L;
    }

    void reset() {
        taps = 0;
        first = 0;
        lastMenuTapMs = 0L;
    }
}
