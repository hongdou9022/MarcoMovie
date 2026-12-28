package com.cloud.movie;

import android.content.SharedPreferences;
import com.cloud.movie.schedule.SeriesSchedule;
import com.cloud.movie.schedule.SeriesSchedule.Entry;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** Runs outside playback and the account refresh queue. Never sends playback data. */
final class MobileSeries {
    private static final ExecutorService SYNC = Executors.newSingleThreadExecutor();
    private static final ExecutorService CHECK = Executors.newSingleThreadExecutor();
    private static final String PATH = "/api/v2/me/series-schedule";
    private final MainActivity a;
    private final CloudTvSession session;
    private final long generation;
    private final boolean signed;
    final SeriesSchedule store;

    MobileSeries(MainActivity a) {
        this.a = a;
        session = CloudTvSession.get(a);
        generation = session.generation();
        String owner = a.privateMode ? "" : session.ownerAt(generation);
        signed = !owner.isEmpty();
        SharedPreferences p =
                a.getSharedPreferences(
                        "series_schedule_v1."
                                + (a.privateMode ? "private" : signed ? owner : "guest"),
                        0);
        store = new SeriesSchedule(p);
    }

    void offerLegacyImport(android.widget.LinearLayout parent, Runnable redraw) {
        String raw = a.mobilePrefs().getString("follow_weekly", "{}");
        SharedPreferences marker = a.mobilePrefs();
        if ("{}".equals(raw) || marker.getBoolean("series_legacy_imported", false) || !valid())
            return;
        android.widget.TextView move =
                a.text(signed ? "将本机旧排期加入当前账号" : "导入本机旧排期", 14, MobileTheme.of(a).accent);
        move.setPadding(0, a.dp(10), 0, a.dp(10));
        move.setOnClickListener(
                v -> {
                    if (!valid()) return;
                    try {
                        JSONObject old = new JSONObject(raw);
                        for (java.util.Iterator<String> it = old.keys(); it.hasNext(); ) {
                            String name = it.next();
                            int day = old.optInt(name, 0);
                            if (store.find(name) == null
                                    && day >= 1
                                    && day <= 7
                                    && !store.save("", new Entry(name, 1 << (day - 1), "", "", "")))
                                throw new java.io.IOException();
                        }
                        marker.edit().putBoolean("series_legacy_imported", true).apply();
                        move.setVisibility(android.view.View.GONE);
                        synchronize();
                        redraw.run();
                    } catch (Exception bad) {
                        a.toast("部分排期未导入，原数据已保留");
                    }
                });
        parent.addView(move, 1);
    }

    boolean valid() {
        return !a.privateMode
                && !a.isDestroyed()
                && !a.isFinishing()
                && generation == session.generation()
                && signed == !session.username().isEmpty();
    }

    private JSONObject exchange(JSONObject body, long revision) throws Exception {
        if (!valid()) throw new java.io.IOException();
        String tag = "\"" + revision + "\"";
        CloudTvSession.Reply r =
                session.call(
                        generation,
                        body == null ? "GET" : "PATCH",
                        PATH,
                        body,
                        body == null ? "If-None-Match" : "If-Match",
                        tag);
        if (r.status == 304) return null;
        if (r.status == 412) throw new SeriesSchedule.Stale();
        r.ok();
        return r.json();
    }

    void synchronize() {
        if (signed)
            SYNC.execute(
                    () -> {
                        boolean ok = false;
                        try {
                            if (valid()) {
                                store.sync(this::exchange);
                                ok = true;
                            }
                        } catch (Exception unavailable) {
                            /* retry on foreground, list open and manual refresh */
                        }
                        final boolean saved = ok;
                        a.runOnUiThread(
                                () -> {
                                    if (valid() && listener != null) {
                                        state = saved ? "排期已同步" : "同步待重试";
                                        listener.run();
                                    }
                                });
                    });
    }

    private Cms.Site site(Entry entry) {
        if (!entry.site.isEmpty() && a.config != null)
            for (Cms.Site site : a.config.sites)
                if (CloudTvManagedSites.matchesPublished(site, entry.site)
                        && CloudTvManagedSites.managed(a, site)
                        && MobileWebsiteSources.allowed(site)) return site;
        return null;
    }

    private static int count(Cms.Video v) {
        int result = 0;
        for (Cms.Line l : v.lines) if (l != null) result = Math.max(result, l.episodes.size());
        return result;
    }

    private static boolean matches(Entry entry, Cms.Video v) {
        return v != null
                && v.title != null
                && entry.title.equals(Entry.cleanTitle(v.title))
                && (entry.year.isEmpty()
                        || v.year == null
                        || v.year.isEmpty()
                        || entry.year.equals(v.year));
    }

    Entry followed(Cms.Video v) {
        Entry candidate = v == null ? null : store.find(v.title);
        return candidate != null && matches(candidate, v) ? candidate : null;
    }

    private boolean stillFollowing(Entry e) {
        Entry current = store.find(e.title);
        return current != null && current.localKey().equals(e.localKey());
    }

    private final java.util.Set<String> failed =
            java.util.Collections.newSetFromMap(
                    new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
    private volatile int round;
    private volatile String state = "";
    private Runnable listener;

    String state() {
        return signed && store.pending() ? "有修改待同步" : state;
    }

    String artwork(Entry e) {
        Cms.Site site = site(e);
        if (site == null) return "";
        try {
            return LibraryPoster.cached(
                    a.getSharedPreferences(Prefs.FILE, 0), session.owner(), site.key, e.vod);
        } catch (Exception ignored) {
            return "";
        }
    }

    boolean canPlay(Entry e) {
        return site(e) != null;
    }

    String status(Entry entry) {
        return store.updates(entry) + (failed.contains(entry.localKey()) ? " · 检查失败" : "");
    }

    void refresh(boolean force, Runnable redraw) {
        listener = redraw;
        int ticket = ++round;
        int page = a.generation;
        state = "正在检查更新…";
        redraw.run();
        SYNC.execute(
                () -> {
                    boolean offline = false;
                    if (signed)
                        try {
                            store.sync(this::exchange);
                        } catch (Exception unavailable) {
                            offline = true;
                        }
                    if (!valid() || round != ticket || a.generation != page) return;
                    String result = offline ? "同步待重试 · 显示本机片单" : signed ? "排期已同步" : "仅保存在本机";
                    a.runOnUiThread(
                            () -> {
                                if (valid() && round == ticket && page == a.generation)
                                    redraw.run();
                            });
                    CHECK.execute(
                            () -> {
                                failed.clear();
                                for (Entry e : store.list()) {
                                    if (!valid() || round != ticket || a.generation != page) return;
                                    if (e.site.isEmpty()
                                            || (!force
                                                    && System.currentTimeMillis() - store.checked(e)
                                                            < 1800000L)) continue;
                                    try {
                                        Cms.Site site = site(e);
                                        if (site == null) throw new java.io.IOException();
                                        int epoch = a.engineEpoch;
                                        String raw = a.engine(site).detail(e.vod);
                                        Cms.Listing data = Cms.listing(raw);
                                        Cms.Video v = data.videos.get(0);
                                        if (!matches(e, v) || !e.vod.equals(v.id) || count(v) == 0)
                                            throw new java.io.IOException();
                                        if (!valid() || round != ticket || a.generation != page)
                                            return;
                                        if (!stillFollowing(e)
                                                || site(e) != site
                                                || epoch != a.engineEpoch) continue;
                                        // A normal detail open prefers this memory key over the
                                        // disk copy.
                                        if (!site.isNetdiskSite())
                                            a.detailCache.put(
                                                    epoch
                                                            + ":"
                                                            + site.key.length()
                                                            + ":"
                                                            + site.key
                                                            + e.vod,
                                                    raw);
                                        store.observe(e, count(v), false);
                                    } catch (Exception unavailable) {
                                        failed.add(e.localKey());
                                    }
                                }
                                a.runOnUiThread(
                                        () -> {
                                            if (valid()
                                                    && round == ticket
                                                    && page == a.generation) {
                                                state =
                                                        result
                                                                + (failed.isEmpty()
                                                                        ? ""
                                                                        : " · "
                                                                                + failed.size()
                                                                                + " 部待重试");
                                                redraw.run();
                                            }
                                        });
                            });
                });
    }

    void cancel() {
        round++;
        listener = null;
    }

    void open(Entry entry) {
        if (!valid()) return;
        if (!stillFollowing(entry)) {
            a.toast("片单已更新，请刷新");
            return;
        }
        Cms.Site site = site(entry);
        if (site == null) {
            MobileRootShell.openSearch(a, entry.title);
            return;
        }
        Cms.Video v = new Cms.Video();
        v.id = entry.vod;
        v.title = entry.title;
        v.year = entry.year;
        a.detail(site, v);
    }

    void observed(Cms.Site site, Cms.Video video) {
        if (!valid() || video == null || video.title == null) return;
        Entry entry = store.find(video.title);
        if (entry != null
                && matches(entry, video)
                && !entry.site.isEmpty()
                && CloudTvManagedSites.matchesPublished(site, entry.site)
                && entry.vod.equals(video.id)) store.observe(entry, count(video), true);
    }

    boolean save(Entry before, String title, int days, Cms.Site site, Cms.Video video) {
        if (!valid()) return false;
        if (before != null && !stillFollowing(before)) {
            a.toast("排期已变化，请刷新后重试");
            return false;
        }
        if (before == null && store.find(title) != null) {
            a.toast("已有同名追剧，请先核对原片单");
            return false;
        }
        boolean linked = video != null && CloudTvManagedSites.managed(a, site);
        boolean same = before != null && before.title.equals(title);
        Entry next =
                new Entry(
                        title,
                        days,
                        linked ? video.year : same ? before.year : "",
                        linked ? CloudTvManagedSites.wireKey(site) : same ? before.site : "",
                        linked ? video.id : same ? before.vod : "");
        if (!store.replace(before, next)) {
            a.toast("请检查剧名或重复项，最多可追 200 部");
            return false;
        }
        if (linked && !next.site.isEmpty()) store.observe(next, count(video), true);
        synchronize();
        a.toast(next.site.isEmpty() ? "排期已保存，播放时可关联片源" : "已保存追剧 · " + next.when());
        return true;
    }

    void remove(Entry e) {
        if (valid() && e != null && store.replace(e, null)) {
            synchronize();
            a.toast("已取消追剧");
        } else if (valid()) a.toast("片单已变化，请刷新后重试");
    }
}
