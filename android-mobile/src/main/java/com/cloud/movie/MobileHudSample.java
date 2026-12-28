package com.cloud.movie;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.TrafficStats;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.SystemClock;
import java.lang.ref.WeakReference;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** One fullscreen HUD read. The worker never owns a player, Activity or view. */
final class MobileHudSample implements Runnable {
    // Leave room for a replacement while a previous system call is still returning.
    private static final ThreadPoolExecutor IO =
            new ThreadPoolExecutor(
                    0,
                    1,
                    30L,
                    TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(1),
                    r -> {
                        Thread t = new Thread(r, "mobile-hud");
                        t.setDaemon(true);
                        return t;
                    });

    private final Context app;
    private final Handler ui;
    private final WeakReference<MobilePlayerOverlay> owner;
    private final int page, session, resolveSerial, fields;
    private volatile boolean cancelled;
    private long rx = -1, timeMs;
    private boolean total;
    int battery = -1;
    boolean charging;

    private MobileHudSample(MainActivity a, MobilePlayerOverlay overlay, int fields) {
        app = a.getApplicationContext();
        ui = a.ui;
        owner = new WeakReference<>(overlay);
        page = a.generation;
        session = a.fullscreenPlaybackSession;
        resolveSerial = a.playbackResolveSerial;
        this.fields = fields;
    }

    static MobileHudSample start(MainActivity a, MobilePlayerOverlay overlay, int fields) {
        MobileHudSample sample = new MobileHudSample(a, overlay, fields);
        try {
            IO.execute(sample);
            return sample;
        } catch (RejectedExecutionException busy) {
            return null; // Retry on a later pulse, never run the read on the caller.
        }
    }

    boolean matches(MainActivity a, int visibleFields) {
        // Live tuning can change the source before it replaces the fullscreen player.
        return page == a.generation
                && session == a.fullscreenPlaybackSession
                && resolveSerial == a.playbackResolveSerial
                && fields == visibleFields;
    }

    void cancel() {
        cancelled = true;
        owner.clear();
        IO.remove(this);
    }

    @Override
    public void run() {
        if (cancelled) return;
        if ((fields & Prefs.HUD_NET_SPEED) != 0) {
            try {
                rx = TrafficStats.getUidRxBytes(android.os.Process.myUid());
                total = rx == TrafficStats.UNSUPPORTED;
                if (total && !cancelled) rx = TrafficStats.getTotalRxBytes();
                timeMs = SystemClock.elapsedRealtime();
            } catch (RuntimeException | LinkageError ignored) {
                rx = -1;
            }
        }
        if (!cancelled && (fields & Prefs.HUD_BATTERY) != 0 && app != null) {
            try {
                BatteryManager bm = (BatteryManager) app.getSystemService(Context.BATTERY_SERVICE);
                if (bm != null) {
                    int cap = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                    if (cap >= 0 && cap <= 100) battery = cap;
                }
            } catch (RuntimeException | LinkageError ignored) {
            }
            if (battery >= 0 && !cancelled) {
                try {
                    Intent intent =
                            app.registerReceiver(
                                    null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                    if (intent != null) {
                        int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                        charging =
                                status == BatteryManager.BATTERY_STATUS_CHARGING
                                        || status == BatteryManager.BATTERY_STATUS_FULL;
                    }
                } catch (RuntimeException | LinkageError ignored) {
                }
            }
        }
        if (!cancelled)
            ui.post(
                    () -> {
                        MobilePlayerOverlay overlay = owner.get();
                        if (overlay != null) overlay.acceptHudSample(this);
                    });
    }

    // A visibility refresh or slow read can land just before the next 1 Hz pulse.
    // Use the playback details sheet's 400 ms minimum and keep the baseline until then.
    boolean tooSoonForSpeed() {
        long elapsed = SystemClock.elapsedRealtime() - timeMs;
        return rx > 0 && elapsed >= 0 && elapsed < 400L;
    }

    String speedSince(MobileHudSample previous) {
        if (previous == null
                || total != previous.total
                || previous.rx <= 0
                || rx < previous.rx
                || timeMs <= previous.timeMs) return "";
        long delta = rx - previous.rx;
        return MobilePlayerOverlay.formatNetSpeed(
                (long) (delta * 1000.0 / (timeMs - previous.timeMs)));
    }
}
