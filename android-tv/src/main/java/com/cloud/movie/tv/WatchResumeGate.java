package com.cloud.movie.tv;

/** One screen's UI-thread rendezvous between resolving its video and reading account progress. */
final class WatchResumeGate implements Runnable {
    static final int LIMIT_MS = 650;
    private boolean released;
    private Runnable pending;

    static boolean shouldRefresh(
            long now, long last, long retry, long capabilityRetry, boolean hinted) {
        if (now < retry || now < capabilityRetry) return false;
        return hinted || last <= 0 || last > now || now - last >= 4000;
    }

    // Source resolution may deliver both a listing and an enriched result before the read ends.
    // Use the most recent one. A late network response must never restart a timed-out player.
    boolean defer(Runnable ready) {
        if (released) return false;
        pending = ready;
        return true;
    }

    @Override
    public void run() {
        if (released) return;
        released = true;
        Runnable ready = pending;
        pending = null;
        if (ready != null) ready.run();
    }
}
