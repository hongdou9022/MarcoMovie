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
    private static final ExecutorService IO =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "tv-search-stats");
                        t.setDaemon(true);
                        return t;
                    });

    private final MainActivity a;
    private final Cms.Config catalog;
    private final CloudTvTvStation station;
    private final long generation;
    private final String account;
    private final TvRouteHistory.Scope connection;
    private final Map<Cms.Site, List<Page>> requests = new HashMap<>();

    TvSearchStats(MainActivity a) {
        this.a = a;
        catalog = a.config;
        station = CloudTvTvStation.of(a);
        generation = station.generation();
        account = owner();
        connection = new TvRouteHistory.Scope(a);
    }

    private String owner() {
        try {
            return station.accountScope();
        } catch (Exception revoked) {
            return "";
        }
    }

    boolean current() {
        return catalog != null
                && catalog == a.config
                && !a.privateMode
                && !account.isEmpty()
                && generation == station.generation()
                && account.equals(owner())
                && connection.current(a);
    }

    static final class Page {
        private volatile long startedAt;
        private boolean worker;
        private volatile long elapsed;
        volatile TvSourceCheck.State error;
        volatile boolean cancelled;

        private boolean requiresVerification(JSONObject json) {
            String required = "drpy_verification_required";
            return required.equals(json.optString("code"))
                    || required.equals(json.optString("error"))
                    || required.equals(json.optString("message"))
                    || required.equals(json.optString("msg"));
        }

        private Cms.Listing parse(String raw) throws Exception {
            String body = raw == null ? "" : raw.trim();
            JSONObject json = body.startsWith("{") ? new JSONObject(raw) : null;
            try {
                if (json == null) TvSourceCheck.checkText(body);
                else if (requiresVerification(json)) error = TvSourceCheck.State.AUTH;
                else TvSourceCheck.checkStatus(json);
            } catch (java.io.IOException status) {
                // Preserve normal search delivery even if an error envelope includes a list.
                error = TvSourceCheck.error(status);
            }
            return json == null ? Cms.listing(raw) : Cms.jsonListing(json);
        }

        void waitForWorker() {
            worker = true;
        }

        void started() {
            startedAt = System.nanoTime();
        }

        static boolean isCancellation(Throwable cause) {
            for (int i = 0; cause != null && i < 12; i++, cause = cause.getCause()) {
                if (cause instanceof InterruptedException
                        || cause instanceof CancellationException
                        || (cause instanceof InterruptedIOException
                                && !(cause instanceof SocketTimeoutException))) return true;
            }
            return false;
        }

        Cms.Listing fetch(Callable<String> call) throws Exception {
            if (!worker) started();
            try {
                return parse(call.call());
            } catch (Exception failure) {
                if (error == null) error = TvSourceCheck.error(failure);
                // A timer publishes scope cancellation before interrupting the call.
                RequestScope scope = RequestScope.current();
                if ((scope == null || !scope.cancelled) && isCancellation(failure))
                    cancelled = true;
                throw failure;
            } finally {
                if (startedAt != 0)
                    elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
            }
        }
    }

    // Reserve the slot before engine setup so a failure there cannot be charged to
    // the preceding (already parsed) page. Only a started request is a sample.
    Page begin(Cms.Site site) {
        boolean valid = current();
        synchronized (requests) {
            // An empty list marks a revoked multi-page operation. Even if the original
            // connection returns, a later page must not donate its hit to an earlier one.
            if (!valid) {
                requests.put(site, Collections.emptyList());
                return null;
            }
            List<Page> pages = requests.get(site);
            if (pages == null) requests.put(site, pages = new ArrayList<>());
            else if (pages.isEmpty()) return null;
            Page page = new Page();
            pages.add(page);
            return page;
        }
    }

    // nextVideos stops on the first page with additions. A challenge or failure on
    // that last page must not erase prior responses, or turn prior errors into successes.
    void accept(Cms.Site site, SearchCoordinator.Outcome outcome, boolean newHits) {
        List<Page> pages;
        synchronized (requests) {
            pages = requests.remove(site);
        }
        if (pages == null || outcome == SearchCoordinator.Outcome.BUSY) return;
        long responses = 0, hits = 0, failures = 0, timeouts = 0, millis = 0;
        for (int i = 0; i < pages.size(); i++) {
            Page page = pages.get(i);
            if (page.startedAt == 0 || page.cancelled) continue;
            boolean last = i == pages.size() - 1;
            if (last && outcome == SearchCoordinator.Outcome.TIMEOUT) {
                timeouts++;
            } else if (page.error == TvSourceCheck.State.AUTH
                    || (last && outcome == SearchCoordinator.Outcome.VERIFICATION_REQUIRED)) {
                continue;
            } else if (page.error == TvSourceCheck.State.TIMEOUT) {
                timeouts++;
            } else if (page.error != null
                    || (last && outcome == SearchCoordinator.Outcome.FAILED)) {
                failures++;
            } else {
                responses++;
                millis += page.elapsed;
                if (last && newHits) hits++;
            }
        }
        if (responses + failures + timeouts == 0) return;
        record(site, responses, hits, failures, timeouts, millis);
    }

    private void record(
            Cms.Site site, long responses, long hits, long failures, long timeouts, long millis) {
        IO.execute(
                () -> {
                    if (!current()) return;
                    SharedPreferences prefs = store();
                    Source source = load(prefs, site);
                    source.success += responses;
                    source.hits += hits;
                    source.timeouts += timeouts;
                    source.failures += failures;
                    source.millis += millis;
                    if (!connection.verified(a) || !current()) return;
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
        return LibraryWire.label(account + "\n" + connection.net + "\n" + site.key);
    }

    private Source load(SharedPreferences prefs, Cms.Site site) {
        String key = key(site);
        return new Source(site, key, prefs.getString(key, ""));
    }

    List<Source> review(List<Cms.Site> sites) {
        List<Source> results = new ArrayList<>();
        if (current() && connection.verified(a)) {
            SharedPreferences prefs = store();
            for (Cms.Site site : sites) results.add(load(prefs, site));
        }
        return results;
    }

    // Compare the exact revision shown to the user on the same queue as writes.
    boolean reset(Source source) {
        if (!current()
                || source.count() == 0
                || !catalog.sites.contains(source.site)
                || !source.key.equals(key(source.site))) return false;
        SharedPreferences p = store();
        if (!source.snapshot.equals(p.getString(source.key, ""))
                || !current()
                || !connection.verified(a)) return false;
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
                    times.put(
                            entry.getKey(), decode(String.valueOf(entry.getValue())).optLong("at"));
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
                return new JSONObject()
                        .put("at", System.currentTimeMillis())
                        .put("revision", UUID.randomUUID().toString())
                        .put("success", success)
                        .put("hits", hits)
                        .put("failures", failures)
                        .put("timeouts", timeouts)
                        .put("millis", millis)
                        .toString();
            } catch (JSONException invalid) {
                throw new IllegalStateException(invalid);
            }
        }

        long count() {
            return success + failures + timeouts;
        }

        private String fraction(long value) {
            return value + "/" + count() + "（" + Math.round(100.0 * value / count()) + "%）";
        }

        String rates() {
            return count() == 0
                    ? "未采样 · 成功率未知"
                    : "响应成功 " + fraction(success) + " · 命中 " + fraction(hits);
        }

        String detail() {
            if (count() == 0) return rates() + "\n平均响应耗时未知";
            String average = success == 0 ? "未知" : Math.round((double) millis / success) + " 毫秒";
            return rates()
                    + "\n无匹配 "
                    + (success - hits)
                    + " · 失败 "
                    + failures
                    + " · 超时 "
                    + timeouts
                    + "\n平均响应耗时 "
                    + average;
        }
    }
}
