package com.cloud.movie.tv;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.json.JSONException;
import org.json.JSONObject;

/** Passive TV search page observations. Independent of source checks, priorities and VOD. */
final class TvSearchStats {
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tv-search-stats");
        t.setDaemon(true);
        return t;
    });

    private final MainActivity a;
    private final Cms.Config catalog;
    private final CloudTvTvStation station;
    private final long generation;
    private final String account, connection;
    private final Map<Cms.Site, List<Page>> requests = new HashMap<>();

    TvSearchStats(MainActivity a) {
        this.a = a;
        catalog = a.config;
        station = CloudTvTvStation.of(a);
        generation = station.generation();
        account = owner();
        connection = a.privateMode ? null : TvRouteHistory.network(a);
    }

    private String owner() {
        try {
            return station.accountScope();
        } catch (Exception revoked) {
            return "";
        }
    }

    boolean current() {
        return catalog != null && catalog == a.config && !a.privateMode
                && !account.isEmpty() && generation == station.generation() && account.equals(owner())
                && connection != null && connection.equals(TvRouteHistory.network(a));
    }

    private static final class Page {
        volatile long elapsed;
        volatile TvSourceCheck.State error;
        volatile boolean cancelled;

        Cms.Listing parse(String raw) throws Exception {
            String body = raw == null ? "" : raw.trim();
            JSONObject json = body.startsWith("{") ? new JSONObject(raw) : null;
            try {
                if (json == null) TvSourceCheck.checkText(body);
                else TvSourceCheck.checkStatus(json);
            } catch (java.io.IOException status) {
                // Preserve normal search delivery even if an error envelope includes a list.
                error = TvSourceCheck.error(status);
            }
            return json == null ? Cms.listing(raw) : Cms.jsonListing(json);
        }
    }

    // One coordinator can fetch several pages for a single press of "more".
    Cms.Listing fetch(Cms.Site site, Callable<String> call) throws Exception {
        if (!current()) return Cms.listing(call.call());
        Page page = new Page();
        synchronized (requests) {
            List<Page> pages = requests.get(site);
            if (pages == null) requests.put(site, pages = new ArrayList<>());
            pages.add(page);
        }
        long start = System.nanoTime();
        try {
            return page.parse(call.call());
        } catch (Exception error) {
            if (page.error == null) page.error = TvSourceCheck.error(error);
            page.cancelled = error instanceof InterruptedException || error instanceof CancellationException
                    || (error instanceof InterruptedIOException && !(error instanceof SocketTimeoutException));
            throw error;
        } finally {
            page.elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        }
    }

    // Called after the owner, query and result slots have accepted this callback.
    void accept(Cms.Site site, SearchCoordinator.Outcome outcome, boolean newHits) {
        List<Page> pages;
        synchronized (requests) {
            pages = requests.remove(site);
        }
        if (pages == null || outcome == SearchCoordinator.Outcome.BUSY
                || outcome == SearchCoordinator.Outcome.VERIFICATION_REQUIRED) return;
        Page last = pages.get(pages.size() - 1);
        boolean deadline = outcome == SearchCoordinator.Outcome.TIMEOUT;
        if (!deadline && (last.error == TvSourceCheck.State.AUTH || last.cancelled)) return;
        boolean failed = outcome == SearchCoordinator.Outcome.FAILED || last.error != null;
        boolean timeout = deadline || (failed && last.error == TvSourceCheck.State.TIMEOUT);
        // nextVideos stops at the first page with additions. Every preceding fetch was empty.
        int responses = pages.size() - (failed || deadline ? 1 : 0);
        int hits = newHits && !failed && !deadline ? 1 : 0;
        IO.execute(() -> {
            if (!current()) return;
            SharedPreferences prefs = store();
            Source source = load(prefs, site);
            source.success += responses;
            source.hits += hits;
            if (timeout) source.timeouts++;
            else if (failed) source.failures++;
            for (int i = 0; i < responses; i++) source.millis += pages.get(i).elapsed;
            SharedPreferences.Editor edit = prefs.edit();
            if (source.snapshot.isEmpty()) evictOldest(prefs, edit);
            edit.putString(source.key, source.encode()).apply();
        });
    }

    static void background(Runnable task) {
        IO.execute(task);
    }

    private SharedPreferences store() {
        return a.getSharedPreferences("tv.search.statistics.v1", Context.MODE_PRIVATE);
    }

    private String key(Cms.Site site) {
        return LibraryWire.label(account + "\n" + connection + "\n" + site.key);
    }

    private Source load(SharedPreferences prefs, Cms.Site site) {
        String key = key(site);
        return new Source(site, key, prefs.getString(key, ""));
    }

    List<Source> review(List<Cms.Site> sites) {
        List<Source> results = new ArrayList<>();
        if (current()) {
            SharedPreferences prefs = store();
            for (Cms.Site site : sites) results.add(load(prefs, site));
        }
        return results;
    }

    // Compare the exact revision shown to the user on the same queue as writes.
    boolean reset(Source source) {
        if (!current() || source.count() == 0 || !catalog.sites.contains(source.site)
                || !source.key.equals(key(source.site))) return false;
        SharedPreferences p = store();
        if (!source.snapshot.equals(p.getString(source.key, "")) || !current()) return false;
        p.edit().remove(source.key).apply();
        return true;
    }

    private static JSONObject decode(String text) {
        if (!text.isEmpty()) {
            try {
                return new JSONObject(text);
            } catch (JSONException invalid) {
                // A damaged entry cannot supply a success rate.
            }
        }
        return new JSONObject();
    }

    // Keep enough room for a large TV catalogue. Scan on the serial worker only at capacity.
    private static int estimatedSize = -1;

    private static void evictOldest(SharedPreferences prefs, SharedPreferences.Editor edit) {
        if (estimatedSize < 0 || estimatedSize >= 4096) {
            Map<String, ?> entries = prefs.getAll();
            estimatedSize = entries.size();
            if (estimatedSize >= 4096) {
                Map<String, Long> times = new HashMap<>();
                for (Map.Entry<String, ?> entry : entries.entrySet()) {
                    times.put(entry.getKey(), decode(String.valueOf(entry.getValue())).optLong("at"));
                }
                List<String> keys = new ArrayList<>(times.keySet());
                Collections.sort(keys, (x, y) -> times.get(x).compareTo(times.get(y)));
                for (int i = 0; i < keys.size() - 3840; i++) edit.remove(keys.get(i));
                estimatedSize = 3840;
            }
        }
        estimatedSize++;
    }

    static final class Source {
        final Cms.Site site;
        final String key, snapshot;
        long success, hits, failures, timeouts, millis;

        Source(Cms.Site site, String key, String snapshot) {
            this.site = site;
            this.key = key;
            this.snapshot = snapshot;
            JSONObject data = decode(snapshot);
            success = data.optLong("success");
            hits = data.optLong("hits");
            failures = data.optLong("failures");
            timeouts = data.optLong("timeouts");
            millis = data.optLong("millis");
        }

        private String encode() {
            try {
                return new JSONObject().put("at", System.currentTimeMillis())
                        .put("revision", UUID.randomUUID().toString())
                        .put("success", success).put("hits", hits).put("failures", failures)
                        .put("timeouts", timeouts).put("millis", millis).toString();
            } catch (JSONException invalid) {
                throw new IllegalStateException(invalid);
            }
        }

        long count() { return success + failures + timeouts; }

        private String fraction(long value) {
            return value + "/" + count() + "（" + Math.round(100.0 * value / count()) + "%）";
        }

        String rates() {
            return count() == 0 ? "未采样 · 成功率未知"
                    : "响应成功 " + fraction(success) + " · 命中 " + fraction(hits);
        }

        String detail() {
            if (count() == 0) return rates() + "\n平均响应耗时未知";
            String average = success == 0 ? "未知" : Math.round((double) millis / success) + " 毫秒";
            return rates() + "\n无匹配 " + (success - hits) + " · 失败 " + failures
                    + " · 超时 " + timeouts + "\n平均响应耗时 " + average;
        }
    }
}
