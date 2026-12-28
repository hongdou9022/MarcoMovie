package com.cloud.movie.tv;

import android.content.*;
import android.net.*;
import android.os.*;
import java.util.concurrent.*;

/** Foreground-only independent subscription/settings triggers. Late callbacks cannot outlive their Activity. */
final class TvAccountSyncLifecycle {
    private static final Handler ui = new Handler(Looper.getMainLooper());
    private static final ExecutorService disk = Executors.newSingleThreadExecutor();
    private BroadcastReceiver receiver;
    private MainActivity a;
    private boolean foreground;
    private long gen;
    private final Runnable periodic =
            new Runnable() {
                public void run() {
                    if (!foreground) return;
                    refresh();
                    ui.postDelayed(this, 300000L);
                }
            };
    private final Runnable settle =
            () -> {
                if (foreground
                        && a != null
                        && !a.privateMode
                        && !CloudTvTvStation.of(a).name().isEmpty())
                    disk.execute(
                            () -> {
                                try {
                                    new TvAccountSettings(a).syncEdits();
                                } catch (Exception retryLater) {
                                }
                            });
            };
    private final SharedPreferences.OnSharedPreferenceChangeListener listener =
            (p, k) -> {
                MainActivity current = a;
                if (!foreground || current == null || current.privateMode || current.prefs == null)
                    return;
                if (!TvFieldSignal.schedules(
                        k,
                        p == current.prefs,
                        p == current.getSharedPreferences(DanmuSettingsPanel.PREFS_FILE, 0)))
                    return;
                final long g = CloudTvTvStation.of(current).generation();
                disk.execute(
                        () -> {
                            try {
                                if (foreground
                                        && current == a
                                        && g == CloudTvTvStation.of(current).generation()
                                        && !current.privateMode)
                                    new TvAccountSettings(current).changed();
                            } catch (Exception ignored) {
                            }
                        });
                ui.removeCallbacks(settle);
                ui.postDelayed(settle, 1500L);
            };

    private static boolean online(MainActivity a) {
        try {
            ConnectivityManager cm =
                    (ConnectivityManager) a.getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo network = cm == null ? null : cm.getActiveNetworkInfo();
            return network != null && network.isConnected();
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private final Runnable connected =
            () -> {
                MainActivity current = a;
                if (!foreground
                        || current == null
                        || current.privateMode
                        || current.isFinishing()
                        || current.isDestroyed()
                        || !online(current)) return;
                refresh();
                CloudTvTvReceiver.connected(current);
                ViewingLibrary.foreground(current);
            };

    private void refresh() {
        if (a == null || a.privateMode || CloudTvTvStation.of(a).name().isEmpty()) return;
        CloudTvTvReceiver.refresh(a, false);
    }

    void resume(MainActivity value) {
        if (foreground) pause();
        a = value;
        if (a.prefs == null) return;
        foreground = true;
        gen++;
        if (!a.privateMode && CloudTvTvStation.of(a).name().isEmpty()) {
            final MainActivity current = a;
            final long accountGeneration = CloudTvTvStation.of(current).generation();
            disk.execute(
                    () -> {
                        CloudTvTvStation station = CloudTvTvStation.of(current);
                        if (!current.privateMode
                                && accountGeneration == station.generation()
                                && station.name().isEmpty())
                            new TvAccountSettings(current).detach();
                    });
        }
        a.prefs.registerOnSharedPreferenceChangeListener(listener);
        a.getSharedPreferences(DanmuSettingsPanel.PREFS_FILE, 0)
                .registerOnSharedPreferenceChangeListener(listener);
        receiver =
                new BroadcastReceiver() {
                    public void onReceive(Context c, Intent i) {
                        if (!isInitialStickyBroadcast()) {
                            ui.removeCallbacks(connected);
                            ui.postDelayed(connected, 350);
                        }
                    }
                };
        try {
            a.registerReceiver(receiver, new IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION));
        } catch (RuntimeException ignored) {
            receiver = null;
        }
        ui.postDelayed(periodic, 300000);
    }

    void pause() {
        foreground = false;
        gen++;
        ui.removeCallbacks(periodic);
        ui.removeCallbacks(connected);
        ui.removeCallbacks(settle);
        if (a != null) {
            if (receiver != null)
                try {
                    a.unregisterReceiver(receiver);
                } catch (RuntimeException ignored) {
                }
            if (a.prefs != null) a.prefs.unregisterOnSharedPreferenceChangeListener(listener);
            a.getSharedPreferences(DanmuSettingsPanel.PREFS_FILE, 0)
                    .unregisterOnSharedPreferenceChangeListener(listener);
        }
        receiver = null;
    }
}
