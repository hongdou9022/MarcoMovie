package com.cloud.movie;

import java.lang.ref.WeakReference;
import org.json.JSONObject;

/** One plugin resolution attempt. Only the winning attempt can publish to a player. */
final class MobilePluginDanmaku {
    // RefreshEvent has only a path. Child threads created by playerContent inherit its
    // identity, but a long-lived plugin thread must not retain an Activity or a URL.
    private static final InheritableThreadLocal<WeakReference<MobilePluginDanmaku>> CALL =
            new InheritableThreadLocal<>();

    private final MainActivity a;
    private final long account;
    // UI thread only. Keep the accepted request across inline/fullscreen player replacement.
    private WeakReference<Cms.Episode> raw, target;
    private String pending;

    MobilePluginDanmaku(MainActivity a, long account) {
        this.a = a;
        this.account = account;
    }

    JSONObject resolve(SourceEngine source, String flag, String id) throws Exception {
        WeakReference<MobilePluginDanmaku> previous = CALL.get();
        CALL.set(new WeakReference<>(this));
        try {
            return new JSONObject(source.player(flag, id));
        } finally {
            if (previous == null) CALL.remove();
            else CALL.set(previous);
        }
    }

    static void push(String path) {
        String url = path == null ? "" : path.trim();
        if (url.isEmpty()) return;
        WeakReference<MobilePluginDanmaku> ref = CALL.get();
        if (ref != null) {
            MobilePluginDanmaku request = ref.get();
            if (request != null) request.a.ui.post(() -> request.deliver(url, true));
            return;
        }
        // A loopback action or a pre-existing plugin pool carries no caller identity.
        // It may refresh the exact direct URL already on this result, never introduce one.
        MainActivity host = MainActivity.activeActivity;
        MobilePluginDanmaku request = host == null ? null : host.pluginDanmaku;
        if (request != null) host.ui.post(() -> request.deliver(url, false));
    }

    private boolean active() {
        return MainActivity.activeActivity == a
                && !a.isFinishing()
                && !a.isDestroyed()
                && !a.switchingPrivacy
                && account == CloudTvSession.get(a).generation();
    }

    // The controller has checked the page and resolution serial and committed any line change.
    void bind(Cms.Episode selected, Cms.Episode resolved) {
        if (!active() || selected == null || selected != a.activeEpisode) return;
        raw = new WeakReference<>(selected);
        target = new WeakReference<>(resolved);
        a.pluginDanmaku = this;
        if (pending != null) {
            remember(resolved, pending);
            pending = null;
        }
    }

    // A parser can create a new result object for the same request.
    static void transfer(MainActivity a, Cms.Episode from, Cms.Episode to) {
        MobilePluginDanmaku request = a.pluginDanmaku;
        if (request != null
                && request.target.get() == from
                && request.active()
                && request.raw.get() == a.activeEpisode) {
            request.target = new WeakReference<>(to);
        }
    }

    private void deliver(String path, boolean scoped) {
        if (!active()) return;
        if (target == null) {
            if (scoped) pending = path;
            return;
        }
        Cms.Episode resolved = target.get();
        if (a.pluginDanmaku != this
                || resolved == null
                || a.activeEpisode == null
                || a.activeEpisode != raw.get()) return;
        if (!scoped && !LocalProxy.rewrite(path).equals(resolved.media.optString("danmaku")))
            return;
        if (a.playbackControls != null && a.playbackControls.resolved == resolved) {
            a.playbackControls.applyExternalDanmaku(path);
        } else if (a.inlinePlayer != null && a.inlinePlayer.ownsPluginDanmaku(resolved)) {
            a.inlinePlayer.attachPluginDanmaku(path);
        } else if (a.playbackLoading != null) {
            remember(resolved, path);
        }
    }

    private static void remember(Cms.Episode resolved, String path) {
        try {
            if (!resolved.media.optString("danmaku").trim().isEmpty()) return;
            if (path.startsWith("[") || path.startsWith("{"))
                path = MediaOptions.extractDanmakuUrl(new JSONObject().put("danmaku", path));
            if (!path.isEmpty()) resolved.media.put("danmaku", LocalProxy.rewrite(path));
        } catch (org.json.JSONException ignored) {
        }
    }
}
