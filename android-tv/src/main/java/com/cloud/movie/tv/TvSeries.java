package com.cloud.movie.tv;

import android.content.SharedPreferences;
import com.cloud.movie.schedule.SeriesSchedule;
import com.cloud.movie.schedule.SeriesSchedule.Entry;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** Runs outside playback and the account refresh queue. Never sends playback data. */
final class TvSeries {
    private static final ExecutorService SYNC = Executors.newSingleThreadExecutor();
    private static final ExecutorService CHECK = Executors.newSingleThreadExecutor();
    private static final String PATH = "me/series-schedule";
    private final MainActivity a;
    private final CloudTvTvStation session;
    private final long generation;
    private final boolean signed;
    final SeriesSchedule store;

    TvSeries(MainActivity a) {
        this.a = a;
        session = CloudTvTvStation.of(a);
        String owner = "";
        generation = session.generation();
        if (!a.privateMode)
            try {
                owner = session.accountScope();
                if (generation != session.generation()) owner = "";
            } catch (Exception offline) {
                /* local only */
            }
        signed = !owner.isEmpty();
        SharedPreferences p =
                a.getSharedPreferences(
                        "series_schedule_v1."
                                + (a.privateMode ? "private" : signed ? owner : "guest"),
                        0);
        store = new SeriesSchedule(p);
    }

    boolean valid() {
        return !a.privateMode
                && !a.isDestroyed()
                && !a.isFinishing()
                && generation == session.generation();
    }

    private JSONObject exchange(JSONObject body, long revision) throws Exception {
        if (!valid()) throw new java.io.IOException();
        String tag = "\"" + revision + "\"";
        CloudTvTvStation.R r =
                session.api(generation, PATH, body == null ? "GET" : "PATCH", body, tag);
        if (r.code == 304) return null;
        if (r.code == 412) throw new SeriesSchedule.Stale();
        return r.object();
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
                        && TvWebsiteSources.allowed(site)) return site;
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
            a.openSearch(entry.title);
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
