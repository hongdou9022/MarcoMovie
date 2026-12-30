package com.cloud.movie.tv;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.Handler;
import android.os.SystemClock;
import java.text.SimpleDateFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/** TV session-local buffering observations, bound to the current decoder and remote intent. */
final class TvPlaybackRecovery {
    interface Gate {
        boolean valid();
    }

    private static final class Health {
        final TvBufferRecoveryClock clock = new TvBufferRecoveryClock();
        final Handler ui;
        boolean loading, fired;
        Runnable check;

        Health(Handler ui) {
            this.ui = ui;
        }
    }

    // Accessed on the player/UI looper. Call forget on release to cancel the pending check.
    private static final Map<MoviePlayer, Health> observations = new WeakHashMap<>();
    private static final long SAMPLE_MS = 1000;

    static int retrySeconds(Map<String, List<String>> headers, long now) {
        if (headers != null)
            for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
                if (!"Retry-After".equalsIgnoreCase(entry.getKey())
                        || entry.getValue() == null
                        || entry.getValue().isEmpty()) continue;
                String s = entry.getValue().get(0);
                try {
                    if (s.matches("[0-9]{1,9}"))
                        return (int) Math.min(86400, Math.max(1, Long.parseLong(s)));
                    SimpleDateFormat http =
                            new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US);
                    http.setLenient(false);
                    return (int)
                            Math.min(
                                    86400,
                                    Math.max(1, (http.parse(s).getTime() - now + 999) / 1000));
                } catch (Exception invalid) {
                    break;
                }
            }
        return 60;
    }

    private static boolean managed(Cms.Site site) {
        return site != null && site.key != null && site.key.startsWith("ct@");
    }

    static boolean allowBackup(MainActivity host, Cms.Site site) {
        return host == null || !managed(site) || ViewingLibrary.recoveryMode(host) != 3;
    }

    static boolean unavailable(Cms.Site site, MoviePlayer player) {
        return managed(site) && player != null && player.libraryHttpStatus() == 404;
    }

    static String holdMessage(MainActivity host, Cms.Site site, MoviePlayer player, int error) {
        if (!managed(site) || player == null || error < 2000 || error >= 3000) return null;
        if (!online(host)) return "网络已断开，进度已保留。恢复网络后可重试";
        return player.libraryHttpStatus() == 429
                ? "片源暂时限流，请在 " + Math.max(1, player.libraryRetryDelay()) + " 秒后重试，或手动换线"
                : null;
    }

    static boolean online(MainActivity host) {
        try {
            ConnectivityManager cm =
                    (ConnectivityManager) host.getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo net = cm == null ? null : cm.getActiveNetworkInfo();
            return net != null && net.isConnected();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    static void forget(MoviePlayer player) {
        if (player == null) return;
        Health h = observations.remove(player);
        if (h != null && h.check != null) {
            h.ui.removeCallbacks(h.check);
            h.loading = false;
            h.check = null;
        }
    }

    static void event(
            MainActivity a,
            MoviePlayer player,
            Cms.Site site,
            boolean loading,
            Gate gate,
            Runnable next) {
        if (player == null || site == null) return;
        Health h = observations.get(player);
        if (!loading) {
            if (h != null && h.loading) {
                if (h.check != null) a.ui.removeCallbacks(h.check);
                h.check = null;
                h.loading = false;
                if (h.fired) h.clock.suspend();
                else
                    h.clock.end(
                            SystemClock.elapsedRealtime(),
                            gate.valid() && online(a) && ViewingLibrary.identityReady(a, site.key));
                h.fired = false;
            }
            return;
        }
        // Local playback (including the diagnostic download fixture) has no managed
        // identity. Avoid rebuilding account state for every short rebuffer.
        int mode =
                managed(site) && ViewingLibrary.identityReady(a, site.key)
                        ? ViewingLibrary.recoveryMode(a)
                        : 3;
        if (mode == 3) {
            forget(player);
            return;
        }
        if (h == null) {
            h = new Health(a.ui);
            observations.put(player, h);
        }
        if (h.loading) return;
        h.loading = true;
        h.fired = false;
        final Health current = h;
        // Keep sampling while buffering. A seek, pause, or offline interval can end
        // without the decoder emitting another buffering-state transition.
        current.check =
                new Runnable() {
                    @Override
                    public void run() {
                        if (observations.get(player) != current
                                || current.check != this
                                || !current.loading
                                || current.fired) return;
                        int mode = ViewingLibrary.recoveryMode(a);
                        if (mode == 3
                                || a.isFinishing()
                                || a.isDestroyed()
                                || !ViewingLibrary.identityReady(a, site.key)) {
                            forget(player);
                            return;
                        }
                        boolean eligible = gate.valid() && online(a);
                        long position = eligible ? player.getCurrentPosition() : 0;
                        if (current.clock.observe(
                                SystemClock.elapsedRealtime(), position, eligible, mode)) {
                            current.fired = true;
                            current.check = null;
                            next.run();
                        } else {
                            a.ui.postDelayed(this, SAMPLE_MS);
                        }
                    }
                };
        boolean eligible = gate.valid() && online(a);
        current.clock.observe(
                SystemClock.elapsedRealtime(),
                eligible ? player.getCurrentPosition() : 0,
                eligible,
                mode);
        a.ui.postDelayed(current.check, SAMPLE_MS);
    }

    static boolean budget(Cms.Episode episode, long now, boolean hard) {
        if (episode == null || episode.media == null || episode.media.optInt("_lineHopCount") >= 3)
            return false;
        long last = episode.media.optLong("_al14LastSwitch");
        return hard || last == 0 || now - last >= 60000;
    }

    static void mark(Cms.Episode ep) {
        try {
            ep.media.put("_al14LastSwitch", SystemClock.elapsedRealtime());
        } catch (Exception ignored) {
        }
    }
}
