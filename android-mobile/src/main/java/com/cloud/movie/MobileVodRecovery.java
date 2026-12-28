package com.cloud.movie;

import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.SystemClock;
import java.util.ArrayDeque;
import java.util.Map;

/** VOD health monitoring. All window operations and callbacks run on the main thread. */
final class MobileVodRecovery {
    interface Gate {
        boolean valid();
    }

    static final class Window {
        MainActivity host;
        MoviePlayer player;
        Cms.Site site;
        Gate valid;
        Runnable hop, work, restart;
        boolean buffering, suspended, active, fired;
        long start, version;
        int position;
        final ArrayDeque<long[]> ended = new ArrayDeque<>();
    }

    static boolean eligible(long begin, long now, long recentMs, int stalls, int mode) {
        long threshold = mode == 1 ? 5000 : mode == 2 ? 15000 : mode == 3 ? Long.MAX_VALUE : 8000;
        return mode != 3
                && now >= begin
                && (now - begin >= threshold || stalls >= 3 && recentMs + now - begin > threshold);
    }

    static int retrySeconds(Map<String, java.util.List<String>> headers, long now) {
        if (headers != null)
            for (Map.Entry<String, java.util.List<String>> entry : headers.entrySet()) {
                if (!"Retry-After".equalsIgnoreCase(entry.getKey())
                        || entry.getValue() == null
                        || entry.getValue().isEmpty()) continue;
                String s = entry.getValue().get(0);
                try {
                    if (s.matches("[0-9]{1,9}"))
                        return (int) Math.min(86400, Math.max(1, Long.parseLong(s)));
                    java.text.SimpleDateFormat http =
                            new java.text.SimpleDateFormat(
                                    "EEE, dd MMM yyyy HH:mm:ss zzz", java.util.Locale.US);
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

    static boolean allowLineChange(MainActivity host, Cms.Site site) {
        return site != null && (!managed(site) || ViewingLibrary.recoveryMode(host) != 3);
    }

    private static boolean managed(Cms.Site site) {
        return site != null && site.key != null && site.key.startsWith("ct@");
    }

    static boolean missingStream(Cms.Site site, MoviePlayer player) {
        return managed(site) && player != null && player.libraryHttpStatus() == 404;
    }

    static String holdMessage(MainActivity host, Cms.Site site, MoviePlayer player, int error) {
        if (!managed(site) || player == null || error < 2000 || error >= 3000) return null;
        try {
            ConnectivityManager cm =
                    (ConnectivityManager)
                            host.getSystemService(android.content.Context.CONNECTIVITY_SERVICE);
            if (cm != null
                    && (cm.getActiveNetworkInfo() == null
                            || !cm.getActiveNetworkInfo().isConnected()))
                return "网络已断开，进度已保留。恢复网络后可重试";
        } catch (RuntimeException unknown) {
        }
        return player.libraryHttpStatus() == 429
                ? "片源暂时限流，请在 " + Math.max(1, player.libraryRetryDelay()) + " 秒后重试，或手动换线"
                : null;
    }

    static boolean online(MainActivity a) {
        try {
            ConnectivityManager manager =
                    (ConnectivityManager)
                            a.getSystemService(android.content.Context.CONNECTIVITY_SERVICE);
            NetworkInfo n = manager == null ? null : manager.getActiveNetworkInfo();
            return n != null && n.isConnected();
        } catch (RuntimeException unknown) {
            return false;
        }
    }

    private static void clearActive(Window w) {
        w.version++;
        if (w.work != null) w.host.ui.removeCallbacks(w.work);
        if (w.restart != null) w.host.ui.removeCallbacks(w.restart);
        w.work = null;
        w.restart = null;
        w.active = false;
        w.start = 0;
        w.position = 0;
    }

    /** Release the window on engine release or handoff so its closures cannot retain the old UI. */
    static void dispose(MoviePlayer player) {
        if (player == null) return;
        Window w = player.vodRecoveryWindow;
        player.vodRecoveryWindow = null;
        if (w != null) {
            clearActive(w);
            w.ended.clear();
        }
    }

    /** User pause, backgrounding, and seek gestures interrupt the current stall. */
    static void suspend(MoviePlayer player) {
        Window w = player == null ? null : player.vodRecoveryWindow;
        if (w == null) return;
        clearActive(w);
        w.ended.clear();
        w.fired = false;
        w.suspended = true;
    }

    /** Recheck after playback resumes or a seek settles even if no new buffering event arrived. */
    static void resume(MoviePlayer player) {
        Window w = player == null ? null : player.vodRecoveryWindow;
        if (w == null) return;
        if (w.restart != null) {
            w.host.ui.removeCallbacks(w.restart);
            w.restart = null;
        }
        w.suspended = false;
        if (!w.buffering) {
            w.host = null;
            w.player = null;
            w.site = null;
            w.valid = null;
            w.hop = null;
            return;
        }
        if (!player.isBuffering() || w.active || w.work != null || w.fired) return;
        begin(w);
    }

    static void userSeek(MainActivity a, MoviePlayer player) {
        if (player == null) return;
        suspend(player);
        Window w = player.vodRecoveryWindow;
        if (w == null) return;
        w.host = a;
        long version = w.version;
        w.restart =
                () -> {
                    if (player.vodRecoveryWindow == w && w.version == version) {
                        w.restart = null;
                        resume(player);
                    }
                };
        a.ui.postDelayed(w.restart, 600);
    }

    static void event(
            MainActivity a,
            MoviePlayer player,
            Cms.Site site,
            boolean buffering,
            Gate valid,
            Runnable hop) {
        if (player == null || site == null || buffering != player.isBuffering()) return;
        if (!ViewingLibrary.identityReady(a, site.key)) {
            dispose(player);
            return;
        }
        Window w = player.vodRecoveryWindow;
        if (w == null) {
            if (!buffering) return;
            w = new Window();
            player.vodRecoveryWindow = w;
        }
        w.host = a;
        w.player = player;
        w.site = site;
        w.valid = valid;
        w.hop = hop;
        w.buffering = buffering;
        if (!buffering) {
            long now = SystemClock.elapsedRealtime();
            if (w.active && now > w.start) {
                w.ended.addLast(new long[] {now, now - w.start});
                while (w.ended.size() > 16) w.ended.removeFirst();
            }
            clearActive(w);
            w.fired = false;
            w.host = null;
            w.player = null;
            w.site = null;
            w.valid = null;
            w.hop = null;
            return;
        }
        if (w.suspended || w.active || w.work != null || w.fired) return;
        begin(w);
    }

    private static void begin(Window w) {
        if (!w.buffering
                || w.suspended
                || w.valid == null
                || !w.valid.valid()
                || !ViewingLibrary.identityReady(w.host, w.site.key)) {
            clearActive(w);
            return;
        }
        if (!online(w.host)) {
            retryOnline(w);
            return;
        }
        int mode = ViewingLibrary.recoveryMode(w.host);
        if (mode == 3) {
            clearActive(w);
            return;
        }
        long now = SystemClock.elapsedRealtime();
        while (!w.ended.isEmpty() && now - w.ended.peekFirst()[0] > 60000) w.ended.removeFirst();
        long recent = 0;
        for (long[] e : w.ended) recent += e[1];
        int stalls = w.ended.size() + 1;
        long limit = mode == 1 ? 5000 : mode == 2 ? 15000 : 8000;
        long wait = stalls >= 3 ? Math.max(3000, limit - recent + 1) : limit;
        w.active = true;
        w.start = now;
        w.position = w.player.getCurrentPosition();
        long version = ++w.version;
        final long used = recent;
        w.work =
                () -> {
                    if (version != w.version || w.player == null || w.player.vodRecoveryWindow != w)
                        return;
                    w.work = null;
                    if (!w.buffering
                            || w.suspended
                            || !w.valid.valid()
                            || !ViewingLibrary.identityReady(w.host, w.site.key)) {
                        clearActive(w);
                        return;
                    }
                    if (!online(w.host)) {
                        clearActive(w);
                        retryOnline(w);
                        return;
                    }
                    long time = SystemClock.elapsedRealtime();
                    if (Math.abs((long) w.player.getCurrentPosition() - w.position) > 1250) {
                        clearActive(w);
                        begin(w);
                        return;
                    }
                    int currentMode = ViewingLibrary.recoveryMode(w.host);
                    if (currentMode == 3) {
                        clearActive(w);
                        return;
                    }
                    if (!eligible(w.start, time, used, stalls, currentMode)) {
                        clearActive(w);
                        begin(w);
                        return;
                    }
                    clearActive(w);
                    w.fired = true;
                    w.hop.run();
                };
        w.host.ui.postDelayed(w.work, wait + 30);
    }

    // Network connectivity may return without another buffering event. This only checks
    // connectivity and ownership. It never makes a request or changes the active source.
    private static void retryOnline(Window w) {
        long version = ++w.version;
        w.work =
                () -> {
                    if (version != w.version || w.player == null || w.player.vodRecoveryWindow != w)
                        return;
                    w.work = null;
                    if (w.buffering && !w.suspended && w.valid.valid()) begin(w);
                    else clearActive(w);
                };
        w.host.ui.postDelayed(w.work, 3000);
    }

    static boolean budget(Cms.Episode ep, long time, boolean hard) {
        if (ep == null || ep.media == null || ep.media.optInt("_lineHopCount", 0) >= 3)
            return false;
        long last = ep.media.optLong("_al14LastSwitch", 0);
        return hard || last == 0 || time - last >= 60000;
    }

    static void mark(Cms.Episode e) {
        try {
            if (e != null && e.media != null)
                e.media.put("_al14LastSwitch", SystemClock.elapsedRealtime());
        } catch (Exception ignored) {
        }
    }
}
