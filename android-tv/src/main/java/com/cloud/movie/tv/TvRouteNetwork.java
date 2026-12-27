package com.cloud.movie.tv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;

/** One application-scoped listener. Neither callbacks nor UI callers query the network service. */
final class TvRouteNetwork implements TvRouteHistory.Monitor {
    private static TvRouteNetwork instance;
    private final Context app;
    private volatile CloudTvTvStation station;
    private volatile String net;
    private volatile long revision;
    private boolean registered, pending;

    private TvRouteNetwork(Context app) {
        this.app = app;
    }

    static void start(MainActivity a) {
        // Main thread only. Never retain the Activity or register once per screen.
        if (instance == null) {
            instance = new TvRouteNetwork(a.getApplicationContext());
            TvRouteHistory.attach(instance);
        }
        instance.refresh(false);
    }

    @Override public String current() { return net; }
    @Override public long revision() { return revision; }
    @Override public long account() {
        CloudTvTvStation owner = station;
        if (owner == null) return -1;
        long epoch = owner.generation();
        return owner.name().isEmpty() ? -1 : epoch;
    }

    private ConnectivityManager manager() {
        return (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
    }

    private String read() {
        try {
            return TvRouteHistory.readNetwork(manager(), app.getContentResolver());
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    @Override public boolean verify(String expected) {
        if (expected.equals(read())) return true;
        // A write can reach the worker before the system delivers the notification.
        if (expected.equals(net)) refresh(true);
        return false;
    }

    private synchronized void refresh(boolean changed) {
        if (changed) {
            net = null;
            revision++;
        }
        if (pending) return;
        pending = true;
        TvRouteHistory.background(this::update);
    }

    private void update() {
        synchronized (this) { pending = false; }
        if (!registered) {
            station = CloudTvTvStation.of(app);
            registered = register();
            if (!registered) return;
            TvRouteHistory.loadScores(app.getSharedPreferences(TvRouteHistory.PREFS, Context.MODE_PRIVATE));
        }
        long before = revision;
        String next = read();
        synchronized (this) {
            if (before != revision) return; // A newer callback has already queued another read.
            if (net != null && !net.equals(next)) revision++;
            net = next;
        }
    }

    private boolean register() {
        if (Build.VERSION.SDK_INT >= 24) {
            try {
                manager().registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
                    private Boolean metered;
                    @Override public void onAvailable(Network network) {
                        metered = null;
                        refresh(true);
                    }
                    @Override public void onLost(Network network) { refresh(true); }
                    @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                        boolean next = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
                        if (metered == null || next != metered) refresh(true);
                        metered = next;
                    }
                });
                return true;
            } catch (RuntimeException | LinkageError unavailable) {
                // Try the same dynamic receiver used on Android 6.
            }
        }
        try {
            app.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    if (!isInitialStickyBroadcast()) refresh(true);
                }
            }, new IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION));
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }
}
