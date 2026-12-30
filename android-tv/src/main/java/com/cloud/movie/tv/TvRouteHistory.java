package com.cloud.movie.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import com.pilipala.source.PlaybackRouteStats;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import org.json.JSONArray;
import org.json.JSONObject;

/** Private, passive VOD observations. No probing, raw identifiers or cloud writes. */
final class TvRouteHistory {
    static final String PREFS = "tv.al14.route.stats";
    private static final java.util.concurrent.ScheduledExecutorService IO =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(
                    r -> {
                        Thread t = new Thread(r, "route-observations");
                        t.setDaemon(true);
                        return t;
                    });
    private static final Map<MoviePlayer, Observation> sampled = new WeakHashMap<>();

    private static final class Observation {
        final String mark;
        final Scope scope;
        int last = -1;
        boolean success, stall, discarded;

        Observation(String mark, Scope scope) {
            this.mark = mark;
            this.scope = scope;
        }

        boolean duplicate(int outcome) {
            return discarded
                    || (outcome == 1 ? success && last != 0 : outcome == 2 ? stall : last == 0);
        }

        void claim(int outcome) {
            last = outcome;
            if (outcome == 1) success = true;
            if (outcome == 2) stall = true;
        }
    }

    // All disk writes, eviction scans, review and reset share one platform-owned queue.
    static java.util.concurrent.Future<?> background(Runnable action) {
        return IO.submit(action);
    }

    static java.util.concurrent.Future<?> delayed(Runnable action, long delayMs) {
        return IO.schedule(action, delayMs, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    private static final Object BOOT_LOCK = new Object();
    private static volatile String boot;

    private static String bootScope(android.content.ContentResolver resolver) {
        String cached = boot;
        if (cached != null) return cached;
        synchronized (BOOT_LOCK) {
            if (boot != null) return boot;
            try {
                if (android.os.Build.VERSION.SDK_INT >= 24) {
                    int count = android.provider.Settings.Global.getInt(resolver, "boot_count", -1);
                    if (count >= 0) return boot = "boot:" + count;
                }
            } catch (RuntimeException unavailable) {
            }
            // Old/locked-down systems cannot prove a boot identity: use process-only buckets.
            return boot = "process:" + java.util.UUID.randomUUID();
        }
    }

    // An Activity installs the process monitor before any playback or search UI.
    // Standalone journal callers without an Activity lifecycle read their own context.
    interface Monitor {
        String current();

        long revision();

        long account();

        boolean verify(String net);
    }

    private static volatile Monitor monitor;
    private static volatile Map<String, ?> scores = Collections.emptyMap();

    static void attach(Monitor source) {
        monitor = source;
    }

    static void loadScores(SharedPreferences p) {
        try {
            scores = p.getAll();
        } catch (RuntimeException unavailable) {
            scores = Collections.emptyMap();
        }
    }

    static String network(MainActivity a) {
        Monitor source = monitor;
        if (source != null) return source.current();
        try {
            Reading reading =
                    readNetwork(
                            (ConnectivityManager) a.getSystemService(Context.CONNECTIVITY_SERVICE),
                            a.getContentResolver());
            return reading == null ? null : reading.key;
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    // Keep the stored bucket stable. An in-flight operation also needs the same
    // login and uninterrupted connection, even if the original default returns.
    static final class Scope {
        private final Monitor source = monitor;
        private final long revision = source == null ? 0 : source.revision();
        private final long account = source == null ? 0 : source.account();
        private final Cms.Config config;
        final String net;

        Scope(MainActivity a) {
            config = a.config;
            net = a.privateMode || account < 0 ? null : network(a);
        }

        boolean current(MainActivity a) {
            return net != null
                    && !a.privateMode
                    && config == a.config
                    && source == monitor
                    && net.equals(network(a))
                    && (source == null
                            || (account == source.account() && revision == source.revision()));
        }

        String networkIfCurrent(MainActivity a) {
            return current(a) ? net : null;
        }

        // Only on the owning IO queue. A system change may precede its callback.
        boolean verified(MainActivity a) {
            return current(a) && (source == null || (source.verify(net) && current(a)));
        }
    }

    static final class Reading {
        final String handle, key;

        Reading(String handle, String key) {
            this.handle = handle;
            this.key = key;
        }
    }

    // Worker only. Reject mixed observations if the default changes during the query.
    static Reading readNetwork(ConnectivityManager m, android.content.ContentResolver resolver) {
        try {
            android.net.Network active = m == null ? null : m.getActiveNetwork();
            if (active == null) return null;
            NetworkInfo n = m.getActiveNetworkInfo();
            if (n == null || !n.isConnected()) return null;
            String bucket =
                    bootScope(resolver)
                            + ":"
                            + n.getType()
                            + ":"
                            + m.isActiveNetworkMetered()
                            + ":"
                            + active;
            android.net.Network end = m.getActiveNetwork();
            return end != null && active.toString().equals(end.toString())
                    ? new Reading(active.toString(), LibraryWire.label(bucket))
                    : null;
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    // CloudTV keys already include the account owner. Local observations work with
    // both library versions and when viewing-history sync is off.
    private static boolean eligible(MainActivity a, String site) {
        return a != null
                && !a.privateMode
                && site != null
                && !site.isEmpty()
                && !"live".equals(site)
                && !"download".equals(site);
    }

    private static String prefix(String site, String net) {
        return "r2." + net + "." + LibraryWire.label(site) + ".";
    }

    private static String key(String site, String line, String net) {
        return prefix(site, net) + "line." + LibraryWire.label(line);
    }

    private static String siteKey(String site, String net) {
        return prefix(site, net) + "site";
    }

    private static JSONArray load(Map<String, ?> rows, String id) {
        Object value = rows.get(id);
        if (value instanceof String) {
            try {
                return new JSONArray((String) value);
            } catch (org.json.JSONException invalid) {
            }
        }
        return new JSONArray();
    }

    // A promoted duplicate can use prior observations on this account and network.
    // Never copy samples between keys or change the active plugin grant.
    private static JSONArray samples(Map<String, ?> prefs, Cms.Site site, String net, String line) {
        JSONArray rows =
                load(prefs, line == null ? siteKey(site.key, net) : key(site.key, line, net));
        java.util.Set<String> seen = new java.util.HashSet<>();
        seen.add(site.key);
        int split = site.key.indexOf("@ct_");
        if (split > 3 && site.key.startsWith("ct@") && site.alternateKeys.length > 0) {
            String owner = site.key.substring(0, split + 1);
            for (String alias : site.alternateKeys) {
                String other = owner + alias;
                if (!seen.add(other)) continue;
                String id = line == null ? siteKey(other, net) : key(other, line, net);
                if (prefs.containsKey(id)) rows = PlaybackRouteStats.merge(rows, load(prefs, id));
            }
        }
        return PlaybackRouteStats.active(rows, System.currentTimeMillis());
    }

    private static SharedPreferences prefs(MainActivity a) {
        return a.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // Published snapshots have no dependency on SharedPreferences loading or its write lock.
    private static Map<String, ?> scores(MainActivity a) {
        return monitor == null ? prefs(a).getAll() : scores;
    }

    static double score(
            double success,
            double fluency,
            double frame,
            double bandwidth,
            double website,
            double title) {
        return PlaybackRouteStats.score(success, fluency, frame, bandwidth, website, title);
    }

    static void unresolved(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            Cms.Line line,
            Cms.Episode episode,
            String startedNetwork) {
        if (site != null && video != null && episode != null && startedNetwork != null) {
            record(a, null, site.key, video.id, line, episode.name, 0, startedNetwork);
        }
    }

    // 0 = exhausted playback attempt, 1 = playing, 2 = prolonged buffering.
    static void sample(
            MainActivity a,
            MoviePlayer player,
            String site,
            String vod,
            Cms.Line line,
            String episode,
            int outcome) {
        record(a, player, site, vod, line, episode, outcome, null);
    }

    private static void record(
            MainActivity a,
            MoviePlayer player,
            String site,
            String vod,
            Cms.Line line,
            String episode,
            int outcome,
            String startedNetwork) {
        if (!eligible(a, site) || (player == null && outcome != 0) || line == null || vod == null)
            return;
        try {
            String route = line.name == null ? "" : line.name;
            String mark =
                    site
                            + '\t'
                            + vod
                            + '\t'
                            + route
                            + '\t'
                            + episode
                            + '#'
                            + (player == null ? 0 : player.getRouteSessionId());
            Observation session;
            synchronized (sampled) {
                session = player == null ? null : sampled.get(player);
                if (session != null && !session.mark.equals(mark)) session = null;
                if (session != null && session.duplicate(outcome)) return;
            }
            if (session == null) {
                Observation fresh = new Observation(mark, new Scope(a));
                if (player == null) session = fresh;
                else
                    synchronized (sampled) {
                        session = sampled.get(player);
                        if (session == null || !session.mark.equals(mark)) {
                            session = fresh;
                            sampled.put(player, session);
                        }
                    }
            }
            Scope scope = session.scope;
            if (scope.net == null || (startedNetwork != null && !startedNetwork.equals(scope.net)))
                return;
            long delay = player == null ? -1 : player.getFirstFrameMs();
            if (outcome == 1
                    && (delay < 0 || !player.isPlaying() || player.getCurrentPosition() < 1000))
                return;
            String net = scope.net;
            if (!scope.current(a)) {
                synchronized (sampled) {
                    session.discarded = true;
                }
                return;
            }
            synchronized (sampled) {
                if (session.duplicate(outcome)) return;
                session.claim(outcome);
            }
            int pixels = 0;
            double throughput = -1;
            if (outcome == 1) {
                JSONObject d = player.playbackTelemetry();
                long rate = d.optLong("bandwidth_estimate_bps"),
                        bitrate = d.optLong("video_bitrate");
                if (rate > 0 && bitrate > 0) {
                    throughput = Math.min(1, rate / (Math.max(.25, player.getSpeed()) * bitrate));
                }
                int width = d.optInt("width"), height = d.optInt("height");
                if (width <= 0 || height <= 0) {
                    width = player.getVideoWidth();
                    height = player.getVideoHeight();
                }
                if (width > 0 && height > 0) pixels = Math.min(width, height);
            }
            long now = System.currentTimeMillis();
            JSONObject row =
                    new JSONObject()
                            .put("t", now)
                            .put("k", outcome)
                            .put("startup", delay)
                            .put("f", LibraryWire.label(vod))
                            .put("e", LibraryWire.label(vod + "/" + episode))
                            .put("pixels", pixels)
                            .put("line", displayLine(line));
            if (throughput >= 0) row.put("delivery", throughput);
            save(a, scope, key(site, route, net), siteKey(site, net), now, row);
        } catch (Exception ignored) {
            // A released decoder or unavailable preferences cannot break playback.
        }
    }

    private static void save(
            MainActivity a, Scope scope, String route, String site, long now, Object row) {
        background(
                () -> {
                    try {
                        SharedPreferences p = prefs(a);
                        if (!scope.verified(a)) return;
                        PlaybackRouteStats.save(p, route, site, now, row);
                        loadScores(p);
                    } catch (RuntimeException ignored) {
                    }
                });
    }

    private static String displayLine(Cms.Line line) {
        String name = line.name == null ? "未命名线路" : line.name.replace('\n', ' ').replace('\r', ' ');
        if (name.contains("://")) return "已采样线路";
        return name.substring(0, Math.min(60, name.length()));
    }

    // Completed, matching searches only. Cancellation/empty results are not playback failures.
    static void searched(
            MainActivity a, Cms.Site site, Cms.Video video, String net, long elapsedMs) {
        if (site == null || video == null || !eligible(a, site.key) || net == null || elapsedMs < 0)
            return;
        Scope scope = new Scope(a);
        if (!net.equals(scope.net)) return;
        try {
            long now = System.currentTimeMillis();
            String key = siteKey(site.key, net);
            Object row =
                    new JSONObject()
                            .put("t", now)
                            .put("k", 3)
                            .put("f", LibraryWire.label(video.id))
                            .put("search", elapsedMs);
            save(a, scope, key, key, now, row);
        } catch (Exception ignored) {
        }
    }

    static JSONArray review(MainActivity a, Cms.Site site, String net) {
        if (site == null || net == null || !eligible(a, site.key)) return new JSONArray();
        return samples(scores(a), site, net, null);
    }

    static JSONArray reviewRoutes(MainActivity a, Cms.Site site, String net) {
        JSONArray result = new JSONArray();
        if (site == null || net == null || !eligible(a, site.key)) return result;
        java.util.Set<String> prefixes = new java.util.HashSet<>();
        prefixes.add(prefix(site.key, net) + "line.");
        int split = site.key.indexOf("@ct_");
        if (split > 3 && site.key.startsWith("ct@")) {
            String owner = site.key.substring(0, split + 1);
            for (String alias : site.alternateKeys)
                prefixes.add(prefix(owner + alias, net) + "line.");
        }
        Map<String, JSONArray> histories = new java.util.TreeMap<>();
        Map<String, ?> view = scores(a);
        for (String id : view.keySet()) {
            for (String prefix : prefixes)
                if (id.startsWith(prefix)) {
                    String line = id.substring(prefix.length());
                    JSONArray prior = histories.get(line),
                            rows =
                                    PlaybackRouteStats.active(
                                            load(view, id), System.currentTimeMillis());
                    histories.put(
                            line, prior == null ? rows : PlaybackRouteStats.merge(prior, rows));
                    break;
                }
        }
        for (JSONArray rows : histories.values()) {
            String name = "已采样线路";
            if (rows.length() > 0) {
                JSONObject last = rows.optJSONObject(rows.length() - 1);
                if (last != null) name = last.optString("line", name);
            }
            JSONObject summary = PlaybackRouteStats.summary(rows, System.currentTimeMillis());
            if (summary.optInt("wins") + summary.optInt("failures") + summary.optInt("stalls") == 0)
                continue;
            try {
                result.put(new JSONObject().put("name", name).put("samples", rows));
            } catch (Exception ignored) {
            }
        }
        return result;
    }

    // Reset only this site's current network bucket, including same-account promoted duplicates.
    static void reset(MainActivity a, Cms.Site site, String net) {
        if (site == null || net == null || !eligible(a, site.key)) return;
        java.util.Set<String> prefixes = new java.util.HashSet<>();
        prefixes.add(prefix(site.key, net));
        int split = site.key.indexOf("@ct_");
        if (split > 3 && site.key.startsWith("ct@")) {
            String owner = site.key.substring(0, split + 1);
            for (String alias : site.alternateKeys) prefixes.add(prefix(owner + alias, net));
        }
        synchronized (PlaybackRouteStats.class) {
            SharedPreferences p = prefs(a);
            SharedPreferences.Editor edit = p.edit();
            for (String key : p.getAll().keySet()) {
                for (String prefix : prefixes)
                    if (key.startsWith(prefix)) {
                        edit.remove(key);
                        break;
                    }
            }
            edit.apply();
            loadScores(p);
        }
    }

    /** One network lookup and one score per site for the whole automatic selection. */
    static final class Sites {
        private final MainActivity host;
        private final Scope scope;
        private final long now = System.currentTimeMillis();
        private final Map<String, Integer> scores = new HashMap<>();

        Sites(MainActivity a) {
            host = a;
            scope = a == null ? null : new Scope(a);
        }

        int priority(Cms.Site site) {
            if (scope == null || !scope.current(host) || site == null || !eligible(host, site.key))
                return 50;
            Integer cached = scores.get(site.key);
            if (cached != null) return cached;
            int value = 50;
            try {
                if (SourcePreferences.isPreferred(host, site)) {
                    value = 101;
                } else {
                    JSONArray rows = samples(scores(host), site, scope.net, null);
                    value =
                            (int)
                                    Math.round(
                                            100
                                                    * PlaybackRouteStats.expected(
                                                            rows, now, null, null));
                }
            } catch (RuntimeException ignored) {
                // Fall back to the configured source order.
            }
            scores.put(site.key, value);
            return value;
        }

        void prioritize(List<Cms.Site> sites) {
            if (sites != null && sites.size() > 1 && scope != null && scope.current(host)) {
                // Freeze the sort keys so a concurrent invalidation cannot change the comparator.
                Map<Cms.Site, Integer> ranks = new HashMap<>();
                for (Cms.Site site : sites) ranks.put(site, priority(site));
                if (scope.current(host)) {
                    Collections.sort(sites, (x, y) -> Integer.compare(ranks.get(y), ranks.get(x)));
                }
            }
        }
    }

    /** Keep manual selection and bookmarks outside this automatic route comparator. */
    static List<Cms.Line> prioritize(
            MainActivity a,
            Cms.Site site,
            Cms.Video vod,
            Cms.Episode episode,
            List<Cms.Line> candidates) {
        if (candidates == null
                || candidates.isEmpty()
                || site == null
                || vod == null
                || !eligible(a, site.key)) return candidates;
        List<Cms.Line> order = new ArrayList<>(candidates);
        try {
            Scope scope = new Scope(a);
            String net = scope.net, film = LibraryWire.label(String.valueOf(vod.id));
            String ep = episode == null ? null : LibraryWire.label(vod.id + "/" + episode.name);
            if (net == null) return order;
            long now = System.currentTimeMillis();
            Map<String, ?> history = scores(a);
            Map<Cms.Line, Double> scores = new HashMap<>();
            for (Iterator<Cms.Line> it = order.iterator(); it.hasNext(); ) {
                Cms.Line line = it.next();
                if (line == null || line.episodes.isEmpty()) {
                    it.remove();
                    continue;
                }
                JSONArray rows = samples(history, site, net, line.name == null ? "" : line.name);
                // Automatic starts target each candidate's actual first episode. Bookmarks and
                // explicit selections are resolved by the host before this default-only path.
                Cms.Episode target = episode == null ? line.episodes.get(0) : episode;
                if (episode != null && rows.length() > 0) {
                    // Look up the measured episode on this route, including reordered lists.
                    target = PlaybackLineSelection.matching(line, episode);
                }
                String targetEpisode =
                        target == null ? ep : LibraryWire.label(vod.id + "/" + target.name);
                double value = PlaybackRouteStats.expected(rows, now, film, targetEpisode);
                if (value < 0 && episode != null) it.remove();
                else scores.put(line, value);
            }
            Collections.sort(order, (x, y) -> Double.compare(scores.get(y), scores.get(x)));
            if (!scope.current(a)) return candidates;
        } catch (RuntimeException ignored) {
            return candidates;
        }
        return order;
    }
}
