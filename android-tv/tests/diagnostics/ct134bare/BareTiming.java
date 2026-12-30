package com.cloud.movie.tv;

/** One outstanding marker per looper. All times in uptime ms or thread CPU ms. */
final class BareTiming {
    static final long LIMIT = 130000;
    private long pending = -1, first = -1, last = -1, lastCpu, totalCpu;
    private long maxWait = -1, sentAt = -1, waitGap = -1, waitCpu = -1;
    private long maxGap = -1, gapAt = -1, gapCpu = -1;
    private int count;

    synchronized boolean post(long now) {
        if (pending >= 0) return false;
        pending = now;
        return true;
    }

    synchronized void sample(long now, long cpu) {
        long gap = last < 0 ? -1 : now - last;
        long used = last < 0 ? -1 : cpu - lastCpu;
        if (pending >= 0) {
            count++;
            if (now - pending > maxWait) {
                maxWait = now - pending;
                sentAt = pending;
                waitGap = gap;
                waitCpu = used;
            }
            pending = -1;
        }
        if (gap > maxGap) {
            maxGap = gap;
            gapAt = last;
            gapCpu = used;
        }
        if (last >= 0) totalCpu += used;
        else first = now;
        last = now;
        lastCpu = cpu;
    }

    synchronized String report(long end) {
        return "gap=" + maxGap + " gapAt=" + gapAt + " gapCpu=" + gapCpu
                + " cpu=" + (maxGap < 0 ? -1 : totalCpu) + " from=" + first + " to=" + last
                + (count == 0 && pending < 0 ? "" : " delivered=" + count + " wait=" + maxWait
                + " sentAt=" + sentAt + " waitGap=" + waitGap + " waitCpu=" + waitCpu
                + " pending=" + (pending < 0 ? -1 : end - pending));
    }

    static String source(String target, String probe, String consent, int api, String engine, String mode) {
        if (!"local.ct139.tv".equals(target) || !"local.ct134bare.probe".equals(probe)
                || !"ct134bare".equals(consent) || (api != 23 && api != 24 && api != 32)
                || !("exo".equals(engine) || "movie".equals(engine))
                || !("audio".equals(mode) || "video".equals(mode))) throw new IllegalArgumentException();
        return "http://127.0.0.1:18127/ct127-" + ("audio".equals(mode) ? "a" : "v") + ".mp4";
    }

    static boolean reached(boolean audio, int selected, boolean video, long first, long position, long now) {
        return selected == (audio ? 1 : 0) && video && first >= 0 && first <= now
                && position > 15000 && now <= LIMIT;
    }
}
