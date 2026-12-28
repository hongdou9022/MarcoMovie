package com.cloud.movie;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;

/** Process-wide default connection for the local route and search journals. */
final class MobileRouteConnection implements MobileLineJournal.Scope {
    private static MobileRouteConnection instance;
    private final Context app;
    private final CloudTvSession session;
    private ConnectivityManager manager;
    private boolean registered;
    private volatile Network announced;
    private long generation;
    private volatile String token;

    // MainActivity calls this on the UI thread before constructing any selectors.
    // Keep only the application context and one subscription across Activity recreation.
    static void start(MainActivity a) {
        if (instance != null) return;
        instance = new MobileRouteConnection(a);
        MobileLineJournal.attach(instance);
        MobileLineJournal.background(instance::register);
    }

    static void resume() {
        // An OEM may deny registration or return incomplete information during a handover.
        // Retry on foreground entry, never from playback ticks or the search dispatch loop.
        MobileLineJournal.background(
                () -> {
                    if (!instance.registered) instance.register();
                    else if (instance.token == null) instance.changed();
                });
    }

    private MobileRouteConnection(MainActivity a) {
        app = a.getApplicationContext();
        session = CloudTvSession.get(a);
    }

    private void register() {
        try {
            manager = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (manager == null) return;
            MobileLineJournal.publish(
                    app.getSharedPreferences(MobileLineJournal.FILE, Context.MODE_PRIVATE));
            if (Build.VERSION.SDK_INT < 24 || !watchDefault()) {
                // Use broadcasts only to invalidate. Their extras never identify a bucket.
                app.registerReceiver(
                        new BroadcastReceiver() {
                            @Override
                            public void onReceive(Context c, Intent i) {
                                changed();
                            }
                        },
                        new IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION));
            }
            registered = true;
            changed();
        } catch (RuntimeException | LinkageError unavailable) {
            // Without notifications a cached connection would be unsafe to reuse.
            token = null;
        }
    }

    private boolean watchDefault() {
        try {
            manager.registerDefaultNetworkCallback(
                    new ConnectivityManager.NetworkCallback() {
                        private Boolean metered;

                        @Override
                        public void onAvailable(Network n) {
                            announced = n;
                            metered = null;
                            changed();
                        }

                        @Override
                        public void onLost(Network n) {
                            if (announced != null && !n.equals(announced)) return;
                            announced = null;
                            invalidate();
                        }

                        @Override
                        public void onCapabilitiesChanged(Network n, NetworkCapabilities caps) {
                            if (!n.equals(announced)) return;
                            boolean next =
                                    !caps.hasCapability(
                                            NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
                            // Ignore changes such as signal strength that do not partition scores.
                            if (metered == null || metered != next || token == null) changed();
                            metered = next;
                        }
                    });
            return true;
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    // Invalidate before queuing work. Never hold the monitor during a system call.
    private synchronized long invalidate() {
        token = null;
        return ++generation;
    }

    private void changed() {
        long request = invalidate();
        MobileLineJournal.background(() -> refresh(request, 0));
    }

    // On API 24/25 onAvailable can precede the active-network update with no later
    // capabilities callback. Retry only this announcement, keeping the token unknown.
    private static final int[] RETRY_MS = {100, 300, 900, 2700};

    private void refresh(long request, int attempt) {
        synchronized (this) {
            if (generation != request) return;
        }
        String key = read();
        synchronized (this) {
            if (generation != request) return;
            if (key != null) token = key + ":" + request;
            else if (announced != null && attempt < RETRY_MS.length) {
                MobileLineJournal.retryConnection(
                        () -> refresh(request, attempt + 1), RETRY_MS[attempt]);
            }
        }
    }

    private String read() {
        try {
            return MobileLineJournal.readNetwork(manager, app.getContentResolver(), announced);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    @Override
    public String current() {
        String captured = token;
        return captured == null ? null : captured + ":" + session.generation();
    }

    @Override
    public boolean verify(String net) {
        if (!net.equals(current())) return false;
        if (!MobileLineJournal.bucket(net).equals(read())) {
            synchronized (this) {
                if (net.equals(current())) changed();
            }
            return false;
        }
        return net.equals(current());
    }

    @Override
    public boolean owns(String site) {
        if (!site.startsWith("ct@")) return true;
        String owner = session.ownerAt(session.generation());
        return !owner.isEmpty() && site.startsWith("ct@" + owner + "@");
    }
}
