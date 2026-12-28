package com.cloud.movie.tv;

import android.net.TrafficStats;
import android.os.Handler;
import android.os.Process;
import android.os.SystemClock;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/** One UID read at a time per Activity. Only the counter and its timestamp run off main. */
final class TvUidTraffic {
    interface Result {
        void onRate(long rate);
    }

    private final Executor worker;
    private final Handler ui;
    private Map<Window, Result> reading;
    private Map<Window, Result> pending = new LinkedHashMap<>();

    TvUidTraffic(Executor worker, Handler ui) {
        this.worker = worker;
        this.ui = ui;
    }

    /** Independent deltas for the 600 ms loading indicator and the 1 Hz details dialog. */
    final class Window {
        private long bytes = -1L;
        private long timeMs = -1L;

        void reset() {
            if (reading != null) reading.remove(this);
            pending.remove(this);
            bytes = timeMs = -1L;
        }

        // A null listener keeps the baseline warm without overriding a newer engine rate.
        void sample(Result fallback) {
            if (fallback == null && reading != null && reading.containsKey(this)) {
                reading.put(this, null);
            }
            pending.put(this, fallback);
            pump();
        }

        private void accept(long rx, long now, Result fallback) {
            long rate =
                    rx >= 0L && bytes >= 0L && timeMs > 0L
                            ? NetworkSpeedMonitor.computeRateBytesPerSec(rx - bytes, now - timeMs)
                            : -1L;
            bytes = rx;
            timeMs = now;
            if (fallback != null) fallback.onRate(rate);
        }
    }

    private void pump() {
        if (reading != null || pending.isEmpty()) return;
        reading = pending;
        pending = new LinkedHashMap<>();
        // A stuck native call must not retain a screen, player or listener.
        WeakReference<TvUidTraffic> owner = new WeakReference<>(this);
        Handler main = ui;
        try {
            worker.execute(
                    () -> {
                        long rx = readUidRxBytesSafe();
                        long now = SystemClock.elapsedRealtime();
                        main.post(
                                () -> {
                                    TvUidTraffic traffic = owner.get();
                                    if (traffic != null) traffic.complete(rx, now);
                                });
                    });
        } catch (RejectedExecutionException closed) {
            complete(-1L, SystemClock.elapsedRealtime());
        }
    }

    private void complete(long rx, long now) {
        // A listener can stop another window while this batch is being delivered.
        for (Window window : new ArrayList<>(reading.keySet())) {
            if (reading.containsKey(window)) window.accept(rx, now, reading.remove(window));
        }
        reading = null;
        pump();
    }

    private static long readUidRxBytesSafe() {
        try {
            long rx = TrafficStats.getUidRxBytes(Process.myUid());
            return rx >= 0L ? rx : -1L;
        } catch (Throwable ignored) {
            return -1L;
        }
    }
}
