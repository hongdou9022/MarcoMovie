package com.cloud.movie;

import android.content.Context;
import android.content.SharedPreferences;
import com.pilipala.catpaw.CatPawHost;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/** One aggregate search or one settings sheet. Never retains titles, queries or exceptions. */
final class MobileSearchStats {
    private static final ExecutorService IO =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "mobile-search-stats");
                        t.setDaemon(true);
                        return t;
                    });

    private static final Pattern XML_LIST = Pattern.compile("<list\\b", Pattern.CASE_INSENSITIVE);
    private final MainActivity a;
    private final CloudTvSession session;
    private final long generation;
    private final String owner, network;
    private final Cms.Config config;
    private final Map<Cms.Site, Request> pending = new ConcurrentHashMap<>();

    MobileSearchStats(MainActivity a) {
        this.a = a;
        config = a.config;
        session = CloudTvSession.get(a);
        generation = session.generation();
        owner = session.ownerAt(generation);
        network = a.privateMode ? null : MobileLineJournal.network(a);
    }

    boolean current() {
        return network != null
                && !owner.isEmpty()
                && !a.privateMode
                && config != null
                && a.config == config
                && owner.equals(session.ownerAt(generation))
                && network.equals(MobileLineJournal.network(a));
    }

    static final class Request {
        volatile long elapsed;
        private volatile boolean ignore, timeout, rejected;
        private volatile boolean eligible = true;

        // A valid response can still be cached when the network is unknown at dispatch.
        boolean acceptsResult() {
            return !ignore && !timeout && !rejected;
        }

        SearchCoordinator.Outcome counted(SearchCoordinator.Outcome outcome) {
            if (!eligible) return null;
            // The winning deadline can interrupt the worker before the listener runs.
            if (outcome == SearchCoordinator.Outcome.TIMEOUT) return outcome;
            if (ignore
                    || outcome == SearchCoordinator.Outcome.BUSY
                    || outcome == SearchCoordinator.Outcome.VERIFICATION_REQUIRED) return null;
            if (timeout) return SearchCoordinator.Outcome.TIMEOUT;
            return rejected ? SearchCoordinator.Outcome.FAILED : outcome;
        }

        private boolean verification(String text) {
            if (text == null) return false;
            String message = text.toLowerCase(java.util.Locale.ROOT);
            return message.contains("验证码")
                    || message.contains("drpy_verification_required")
                    || message.contains("请登录")
                    || message.contains("需要登录")
                    || message.contains("先登录")
                    || message.contains("未登录")
                    || message.contains("登录过期")
                    || message.contains("http 401")
                    || message.contains("login required")
                    || message.contains("unauthorized");
        }

        // Some sites report a challenge together with a syntactically valid empty list.
        // Inspect the envelope, never video titles. Keep the regular parser and UI outcome.
        private List<Cms.Video> parse(String raw) throws Exception {
            String body = raw == null ? "" : raw.trim();
            if (body.startsWith("{")) {
                JSONObject response = new JSONObject(raw);
                int code = response.optInt("code");
                ignore =
                        code == 401
                                || "drpy_verification_required".equals(response.optString("code"))
                                || verification(response.optString("msg"))
                                || verification(response.optString("message"))
                                || verification(response.optString("error"));
                rejected =
                        code < 0
                                || (code >= 400 && code < 600)
                                || !response.optBoolean("success", true);
                return Cms.jsonListing(response).videos;
            }
            if (!body.startsWith("<") || !XML_LIST.matcher(body).find()) {
                ignore = verification(body);
                rejected = true;
            }
            return Cms.listing(raw).videos;
        }

        private void failed(Exception error) {
            Throwable cause = error;
            for (int i = 0; cause != null && i < 12; i++, cause = cause.getCause()) {
                if (cause instanceof SocketTimeoutException || cause instanceof TimeoutException) {
                    timeout = true;
                } else if (cause instanceof InterruptedException
                        || cause instanceof InterruptedIOException
                        || cause instanceof CancellationException) {
                    // RequestScope publishes cancellation before interrupting a timed-out fetch.
                    // A source can also interrupt itself before the deadline.
                    RequestScope scope = RequestScope.current();
                    if (scope == null || !scope.cancelled) eligible = false;
                } else if (cause instanceof SearchCoordinator.VerificationRequiredException
                        || verification(cause.getMessage())
                        || (cause instanceof CatPawHost.DrpySourceException
                                && "drpy_verification_required"
                                        .equals(((CatPawHost.DrpySourceException) cause).code))) {
                    ignore = true;
                }
            }
        }
    }

    // Called only on a cache miss, after the engine was acquired. No UI or queue time.
    List<Cms.Video> measure(Cms.Site site, Callable<String> fetch) throws Exception {
        Request request = new Request();
        request.eligible = current();
        pending.put(site, request);
        long start = System.nanoTime();
        try {
            List<Cms.Video> videos = request.parse(fetch.call());
            // An interrupted engine can return partial items instead of throwing.
            if (Thread.currentThread().isInterrupted()) request.ignore = true;
            return videos;
        } catch (Exception error) {
            request.failed(error);
            throw error;
        } finally {
            request.elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        }
    }

    // Detach at coordinator completion, before queuing UI work. Engine setup and cache
    // hits have no request, even if the engine becomes available after a deadline.
    Request take(Cms.Site site) {
        return pending.remove(site);
    }

    void accept(Cms.Site site, SearchCoordinator.Outcome counted, long ms, boolean matched) {
        if (counted == null) return;
        IO.execute(
                () -> {
                    if (!current() || !MobileLineJournal.verify(a, network) || !current()) return;
                    SharedPreferences p = store();
                    Row row = read(p, site);
                    if (counted == SearchCoordinator.Outcome.TIMEOUT) row.timeouts++;
                    else if (counted == SearchCoordinator.Outcome.FAILED) row.failures++;
                    else {
                        if (matched) row.hits++;
                        else row.empty++;
                        row.responseMs += ms;
                    }
                    SharedPreferences.Editor edit = p.edit();
                    if (row.raw.isEmpty()) trim(p, edit);
                    edit.putString(row.key, row.encode()).apply();
                });
    }

    private SharedPreferences store() {
        return a.getSharedPreferences("mobile.search.stats.v1", Context.MODE_PRIVATE);
    }

    static void background(Runnable run) {
        IO.execute(run);
    }

    // IO owns this file. Count free slots conservatively so a large search needs one scan.
    private static int freeSlots;

    private static void trim(SharedPreferences p, SharedPreferences.Editor edit) {
        if (freeSlots == 0) {
            Map<String, ?> all = p.getAll();
            freeSlots = 4096 - all.size();
            if (freeSlots <= 0) {
                List<String> keys = new ArrayList<>(all.keySet());
                // Each value starts with the update time in epoch milliseconds.
                Collections.sort(
                        keys,
                        (x, y) -> String.valueOf(all.get(x)).compareTo(String.valueOf(all.get(y))));
                for (int i = 0; i < keys.size() - 3840; i++) edit.remove(keys.get(i));
                freeSlots = 256;
            }
        }
        freeSlots--;
    }

    private String key(Cms.Site site) {
        return LibraryWire.label(
                owner + "\n" + MobileLineJournal.bucket(network) + "\n" + site.key);
    }

    private Row read(SharedPreferences p, Cms.Site site) {
        String key = key(site);
        return new Row(site, key, p.getString(key, ""));
    }

    // All preference operations, including compare-and-remove, run on IO.
    List<Row> review(List<Cms.Site> sites) {
        List<Row> rows = new ArrayList<>();
        if (current() && MobileLineJournal.verify(a, network)) {
            SharedPreferences p = store();
            for (Cms.Site site : sites) rows.add(read(p, site));
        }
        return rows;
    }

    boolean reset(Row row) {
        if (!current()
                || row.total() == 0
                || !config.sites.contains(row.site)
                || !row.key.equals(key(row.site))) return false;
        SharedPreferences p = store();
        if (!row.raw.equals(p.getString(row.key, ""))
                || !MobileLineJournal.verify(a, network)
                || !current()) return false;
        p.edit().remove(row.key).apply();
        return true;
    }

    static final class Row {
        final Cms.Site site;
        final String key, raw;
        long hits, empty, failures, timeouts, responseMs;

        Row(Cms.Site site, String key, String raw) {
            this.site = site;
            this.key = key;
            this.raw = raw;
            if (raw.isEmpty()) return;
            try {
                JSONArray data = new JSONArray(raw);
                if (data.length() != 7) return;
                hits = data.optLong(2);
                empty = data.optLong(3);
                failures = data.optLong(4);
                timeouts = data.optLong(5);
                responseMs = data.optLong(6);
            } catch (org.json.JSONException invalid) {
                // Leave damaged local data unsampled.
            }
        }

        private String encode() {
            // A new revision also distinguishes a reset followed by identical counts.
            return new JSONArray()
                    .put(System.currentTimeMillis())
                    .put(UUID.randomUUID().toString())
                    .put(hits)
                    .put(empty)
                    .put(failures)
                    .put(timeouts)
                    .put(responseMs)
                    .toString();
        }

        long total() {
            return hits + empty + failures + timeouts;
        }

        private String rate(long count) {
            return count + "/" + total() + "（" + Math.round(100.0 * count / total()) + "%）";
        }

        String summary() {
            if (total() == 0) return "未采样 · 成功率和耗时未知";
            long responses = hits + empty;
            String average =
                    responses == 0 ? "未知" : Math.round((double) responseMs / responses) + " 毫秒";
            return "响应成功 "
                    + rate(responses)
                    + " · 命中 "
                    + rate(hits)
                    + "\n无匹配 "
                    + empty
                    + " · 失败 "
                    + failures
                    + " · 超时 "
                    + timeouts
                    + "\n平均响应耗时 "
                    + average;
        }
    }
}
