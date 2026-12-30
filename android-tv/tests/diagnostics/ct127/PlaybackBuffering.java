package com.cloud.movie.tv;

import androidx.media3.common.Player;

/** Callback delivery times on the same uptime clock as CT127 t= and CT135 SAMPLE.
 * Called under the trace lock, independently of both detail budgets. */
final class PlaybackBuffering {
    private static final class Window {
        boolean observed;
        int starts, carryIn, cut;
        long since = -1, total, longest;

        void state(long now, boolean buffering) {
            observed = true;
            if (buffering) enter(now, false);
            else leave(now, false);
        }

        void enter(long now, boolean carried) {
            if (since >= 0) return;
            since = now;
            if (carried) carryIn++;
            else starts++;
        }

        void leave(long now, boolean boundary) {
            if (since < 0) return;
            long duration = now - since;
            longest = Math.max(longest, duration);
            total += duration;
            since = -1;
            if (boundary) cut++;
        }

        String report(long now) {
            if (!observed) return "starts=-1 carryIn=-1 sumMs=-1 maxMs=-1 open=-1 cut=-1";
            // Include the elapsed part exactly once, without closing the interval on a sample.
            long pending = since < 0 ? 0 : now - since;
            return "starts=" + starts + " carryIn=" + carryIn + " sumMs=" + (total + pending)
                    + " maxMs=" + Math.max(longest, pending) + " open=" + PlaybackTrace.bit(since >= 0)
                    + " cut=" + cut;
        }
    }

    private final Window pre = new Window(), post = new Window(), soak = new Window();
    private Window phase;
    private long preparation, soakStart = -1, soakEnd = -1;
    private boolean seen, complete;

    private boolean soaking() {
        return soakStart >= 0 && soakEnd < 0;
    }

    private void endSoak(long now, boolean done) {
        if (!soaking()) return;
        soak.leave(now, true);
        soakEnd = now;
        complete = done;
    }

    private void stop(long now) {
        if (phase != null) phase.leave(now, true);
        phase = null;
        endSoak(now, false);
    }

    void event(PlaybackTrace.Event event, long[] values, long now) {
        switch (event) {
            case PREPARE:
                stop(now);
                preparation = values[0];
                seen = false;
                phase = pre;
                break;
            case STATE:
                // Only onPlaybackStateChanged carries a transition. 1/2 read the current
                // state in other callbacks, 3/4 are menu snapshots.
                if (phase == null || values[0] != preparation || values[1] != 0) return;
                seen = true;
                boolean buffering = values[2] == Player.STATE_BUFFERING;
                phase.state(now, buffering);
                if (soaking()) soak.state(now, buffering);
                break;
            case FRAME:
                if (phase != pre || values[0] != preparation) return;
                post.observed |= seen;
                if (pre.since >= 0) post.enter(now, true);
                pre.leave(now, true);
                phase = post;
                break;
            case PLAYER_RELEASED: case PLAYER_ERROR:
                if (values[0] == preparation) stop(now);
                break;
            case BEFORE_MENU: case TIMEOUT: case FAILED: case OBSERVER_LOST:
                stop(now);
                break;
            default:
                break;
        }
    }

    String sample(long now, boolean done) {
        if (soakStart < 0 && phase != null) {
            soakStart = now;
            soak.observed = seen;
            if (phase.since >= 0) soak.enter(now, true);
        }
        if (done) endSoak(now, true);
        return soak.report(now);
    }

    String finish(long now) {
        stop(now);
        return "CT127 BUFFERING phase=preFrame " + pre.report(now) + "\n"
                + "CT127 BUFFERING phase=postFrame " + post.report(now) + "\n"
                + (soakStart < 0 ? "" : "CT127 BUFFERING phase=soak " + soak.report(now)
                        + " complete=" + PlaybackTrace.bit(complete) + " elapsedMs=" + (soakEnd - soakStart) + "\n");
    }
}
