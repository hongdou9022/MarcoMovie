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
    // A callback and the synchronous service can lead each other. Only constrain
    // the reader until the announced default is confirmed, not for its lifetime.
    private String confirmed, awaiting, lost;
    private Boolean metered;
    private int retries;
    private java.util.concurrent.Future<?> retry;
    private volatile long checkAfter;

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

    @Override
    public String current() {
        long after = checkAfter;
        if (net == null && after != 0 && System.nanoTime() - after >= 0) {
            synchronized (this) {
                if (checkAfter == after) refresh(false);
            }
        }
        return net;
    }

    @Override
    public long revision() {
        return revision;
    }

    @Override
    public long account() {
        CloudTvTvStation owner = station;
        if (owner == null) return -1;
        long epoch = owner.generation();
        return owner.name().isEmpty() ? -1 : epoch;
    }

    private ConnectivityManager manager() {
        return (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
    }

    private TvRouteHistory.Reading read() {
        try {
            return TvRouteHistory.readNetwork(manager(), app.getContentResolver());
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    @Override
    public boolean verify(String expected) {
        long before = revision;
        TvRouteHistory.Reading reading = read();
        if (reading != null && expected.equals(reading.key)) return true;
        // A write can reach the worker before the system delivers the notification.
        synchronized (this) {
            if (revision == before && expected.equals(net)) refresh(true);
        }
        return false;
    }

    private synchronized void refresh(boolean changed) {
        if (changed) {
            net = null;
            revision++;
            retries = 0;
        }
        checkAfter = 0;
        if (retry != null) {
            retry.cancel(false);
            retry = null;
        }
        if (pending) return;
        pending = true;
        TvRouteHistory.background(this::update);
    }

    private void update() {
        synchronized (this) {
            pending = false;
        }
        if (!registered) {
            station = CloudTvTvStation.of(app);
            registered = register();
            if (!registered) return;
            TvRouteHistory.loadScores(
                    app.getSharedPreferences(TvRouteHistory.PREFS, Context.MODE_PRIVATE));
        }
        long before = revision;
        TvRouteHistory.Reading next = read();
        synchronized (this) {
            if (before != revision) return; // A newer callback has already queued another read.
            // If a pending B is lost before it is confirmed, neither stale B
            // nor the last confirmed A is evidence of a new default.
            if (next == null
                    || (awaiting != null && !awaiting.equals(next.handle))
                    || (lost != null
                            && (lost.equals(next.handle) || next.handle.equals(confirmed)))) {
                if (net != null) revision++;
                net = null;
                if (!pending) retryLater();
                return;
            }
            if (net != null && !net.equals(next.key)) revision++;
            if (!next.handle.equals(confirmed) && awaiting == null) metered = null;
            confirmed = next.handle;
            awaiting = lost = null;
            retries = 0;
            net = next.key;
        }
    }

    // Allow the service to catch up without sleeping on the IO queue. Once the
    // burst is exhausted, retry only on demand or on the next notification.
    private void retryLater() {
        if ((awaiting == null && lost == null) || retries >= 4) {
            checkAfter = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(2);
            return;
        }
        long before = revision;
        retry =
                TvRouteHistory.delayed(
                        () -> {
                            synchronized (this) {
                                if (revision != before || net != null) return;
                                retry = null;
                                refresh(false);
                            }
                        },
                        100L << retries++);
    }

    private synchronized void available(String handle) {
        awaiting = handle;
        lost = null;
        metered = null;
        refresh(true);
    }

    private synchronized void departed(String handle) {
        String latest = awaiting != null ? awaiting : confirmed;
        if (lost != null || (latest != null && !latest.equals(handle))) return;
        lost = handle;
        awaiting = null;
        metered = null;
        refresh(true);
    }

    private synchronized void capabilities(String handle, boolean nextMetered) {
        if (lost != null || !handle.equals(awaiting != null ? awaiting : confirmed)) return;
        if (metered == null || nextMetered != metered) {
            metered = nextMetered;
            refresh(true);
        } else if (net == null) {
            refresh(false);
        }
    }

    private boolean register() {
        if (Build.VERSION.SDK_INT >= 24) {
            try {
                manager()
                        .registerDefaultNetworkCallback(
                                new ConnectivityManager.NetworkCallback() {
                                    @Override
                                    public void onAvailable(Network network) {
                                        available(network.toString());
                                    }

                                    @Override
                                    public void onLost(Network network) {
                                        departed(network.toString());
                                    }

                                    @Override
                                    public void onCapabilitiesChanged(
                                            Network network, NetworkCapabilities caps) {
                                        capabilities(
                                                network.toString(),
                                                !caps.hasCapability(
                                                        NetworkCapabilities
                                                                .NET_CAPABILITY_NOT_METERED));
                                    }
                                });
                return true;
            } catch (RuntimeException | LinkageError unavailable) {
                // Try the same dynamic receiver used on Android 6.
            }
        }
        try {
            app.registerReceiver(
                    new BroadcastReceiver() {
                        @Override
                        public void onReceive(Context context, Intent intent) {
                            if (!isInitialStickyBroadcast()) refresh(true);
                        }
                    },
                    new IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION));
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }
}
