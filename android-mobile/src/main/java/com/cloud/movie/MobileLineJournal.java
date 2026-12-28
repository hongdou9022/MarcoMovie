package com.cloud.movie;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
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
final class MobileLineJournal {
    private static final java.util.concurrent.ScheduledExecutorService IO =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(
                    r -> {
                        Thread t = new Thread(r, "route-observations");
                        t.setDaemon(true);
                        return t;
                    });
    private static final Map<MoviePlayer, Observation> sampled = new WeakHashMap<>();

    private static final class Observation {
        final String mark, network;
        int last = -1;
        boolean success, stall, discarded;

        Observation(String mark, String network) {
            this.mark = mark;
            this.network = network;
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

    static void retryConnection(Runnable action, long delayMs) {
        IO.schedule(action, delayMs, java.util.concurrent.TimeUnit.MILLISECONDS);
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

    interface Scope {
        String current();

        boolean verify(String net);

        boolean owns(String site);
    }

    private static volatile Scope scope;
    private static volatile Map<String, ?> routes = Collections.emptyMap();

    static void attach(Scope value) {
        scope = value;
    }

    // getAll returns a copy. Only IO replaces it, including after eviction and manual reset.
    static void publish(SharedPreferences p) {
        routes = p.getAll();
    }

    static String network(MainActivity a) {
        Scope active = scope;
        if (active != null) return active.current();
        // Standalone callers without an Activity lifecycle have no connection observer.
        try {
            return readNetwork(
                    (ConnectivityManager) a.getSystemService(Context.CONNECTIVITY_SERVICE),
                    a.getContentResolver(),
                    null);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    // Writer/review queues only. UI, search dispatch and scoring use the snapshot above.
    static boolean verify(MainActivity a, String net) {
        Scope active = scope;
        return net != null && (active == null ? net.equals(network(a)) : active.verify(net));
    }

    // The in-flight generation changes on handover or login. Preserve existing on-disk keys.
    static String bucket(String net) {
        int split = net.indexOf(':');
        return split < 0 ? net : net.substring(0, split);
    }

    // A handover between the separate Binder reads cannot yield a hybrid bucket.
    static String readNetwork(
            ConnectivityManager m, android.content.ContentResolver resolver, Network announced) {
        try {
            if (m == null) return null;
            Network before = android.os.Build.VERSION.SDK_INT >= 23 ? m.getActiveNetwork() : null;
            if (announced != null
                    && (before == null || !announced.toString().equals(before.toString())))
                return null;
            NetworkInfo n = m.getActiveNetworkInfo();
            if (n == null || !n.isConnected()) return null;
            boolean metered = m.isActiveNetworkMetered();
            String connection;
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                Network active = m.getActiveNetwork();
                if (before == null
                        || active == null
                        || !before.toString().equals(active.toString())) return null;
                connection = active.toString();
            } else {
                connection = n.getExtraInfo();
                if (connection == null
                        || connection.isEmpty()
                        || "<unknown ssid>".equals(connection)) return null;
            }
            return LibraryWire.label(
                    bootScope(resolver) + ":" + n.getType() + ":" + metered + ":" + connection);
        } catch (Exception | LinkageError unavailable) {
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
                && !MobileDownloads.DOWNLOAD_SITE_KEY.equals(site)
                && (scope == null || scope.owns(site));
    }

    private static String prefix(String site, String net) {
        return "r2." + bucket(net) + "." + LibraryWire.label(site) + ".";
    }

    private static String key(String site, String line, String net) {
        return prefix(site, net) + "line." + LibraryWire.label(line);
    }

    private static String siteKey(String site, String net) {
        return prefix(site, net) + "site";
    }

    // A promoted duplicate can use prior observations on this account and network.
    // Never copy samples between keys or change the active plugin grant.
    private static JSONArray samples(Map<String, ?> data, Cms.Site site, String net, String line) {
        JSONArray rows =
                load(data, line == null ? siteKey(site.key, net) : key(site.key, line, net));
        java.util.Set<String> seen = new java.util.HashSet<>();
        seen.add(site.key);
        int split = site.key.indexOf("@ct_");
        if (split > 3 && site.key.startsWith("ct@") && site.alternateKeys.length > 0) {
            String owner = site.key.substring(0, split + 1);
            for (String alias : site.alternateKeys) {
                String other = owner + alias;
                if (!seen.add(other)) continue;
                String id = line == null ? siteKey(other, net) : key(other, line, net);
                if (data.containsKey(id)) rows = PlaybackRouteStats.merge(rows, load(data, id));
            }
        }
        return PlaybackRouteStats.active(rows, System.currentTimeMillis());
    }

    static final String FILE = "al14.mobile.routes";

    private static SharedPreferences prefs(MainActivity a) {
        return a.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    private static Map<String, ?> snapshot(MainActivity a) {
        return scope == null ? prefs(a).getAll() : routes;
    }

    private static JSONArray load(Map<String, ?> data, String key) {
        Object raw = data.get(key);
        if (raw instanceof String) {
            try {
                return new JSONArray((String) raw);
            } catch (org.json.JSONException invalid) {
            }
        }
        return new JSONArray();
    }

    private static void enqueue(
            MainActivity a, String site, String net, String route, long now, JSONArray row) {
        background(
                () -> {
                    try {
                        // The callback can lag a handover. Verify the original token against the OS
                        // on the writer, never assign the sample to whichever network is active
                        // now.
                        if (!verify(a, net) || !eligible(a, site)) return;
                        SharedPreferences p = prefs(a);
                        String source = siteKey(site, net);
                        PlaybackRouteStats.save(
                                p,
                                route == null ? source : key(site, route, net),
                                source,
                                now,
                                row);
                        if (scope != null) publish(p);
                    } catch (RuntimeException ignored) {
                    }
                });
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
    static void observe(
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
            String route = PlaybackLineSelection.lineKey(line);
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
            Observation session = null;
            if (player != null) {
                synchronized (sampled) {
                    session = sampled.get(player);
                    if (session != null && !session.mark.equals(mark)) session = null;
                    if (session != null && session.duplicate(outcome)) return;
                }
            }
            if (session == null) {
                Observation fresh =
                        new Observation(mark, startedNetwork == null ? network(a) : startedNetwork);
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
            synchronized (sampled) {
                if (session.duplicate(outcome) || session.network == null) return;
            }
            long delay = player == null ? -1 : player.getFirstFrameMs();
            if (outcome == 1
                    && (delay < 0 || !player.isPlaying() || player.getCurrentPosition() < 1000))
                return;
            String net = session.network;
            if (!net.equals(network(a))) {
                synchronized (sampled) {
                    session.discarded = true;
                }
                return;
            }
            synchronized (sampled) {
                if (session.duplicate(outcome)) return;
                session.claim(outcome);
            }
            int throughput = -1, pixels = 0;
            if (outcome == 1) {
                JSONObject d = player.decoderDiagnostics();
                long rate = d.optLong("bandwidth_estimate_bps"),
                        bitrate = d.optLong("video_bitrate");
                if (rate > 0 && bitrate > 0) {
                    throughput =
                            (int)
                                    (100
                                            * Math.min(
                                                    1,
                                                    rate
                                                            / (Math.max(.25, player.getSpeed())
                                                                    * bitrate)));
                }
                int width = d.optInt("width"), height = d.optInt("height");
                if (width <= 0 || height <= 0) {
                    width = player.getVideoWidth();
                    height = player.getVideoHeight();
                }
                if (width > 0 && height > 0) pixels = Math.min(width, height);
            }
            long now = System.currentTimeMillis();
            JSONArray row =
                    new JSONArray()
                            .put(now)
                            .put(outcome)
                            .put(delay)
                            .put(throughput)
                            .put(LibraryWire.label(vod))
                            .put(LibraryWire.label(vod + "\n" + episode))
                            .put(pixels)
                            .put(-1)
                            .put(displayLine(line));
            enqueue(a, site, net, route, now, row);
        } catch (Exception ignored) {
            // A released decoder or unavailable preferences cannot break playback.
        }
    }

    private static String displayLine(Cms.Line line) {
        String name = line.name == null ? "未命名线路" : line.name.replace('\n', ' ').replace('\r', ' ');
        if (name.contains("://")) return "已采样线路";
        return name.substring(0, Math.min(60, name.length()));
    }

    // Completed, matching searches only. Cancellation/empty results are not playback failures.
    static void searched(
            MainActivity a, Cms.Site site, Cms.Video video, String net, long elapsedMs) {
        if (site == null
                || video == null
                || !eligible(a, site.key)
                || net == null
                || !net.equals(network(a))
                || elapsedMs < 0) return;
        try {
            long now = System.currentTimeMillis();
            JSONArray row =
                    new JSONArray()
                            .put(now)
                            .put(3)
                            .put(-1)
                            .put(-1)
                            .put(LibraryWire.label(video.id))
                            .put("")
                            .put(0)
                            .put(elapsedMs);
            enqueue(a, site.key, net, null, now, row);
        } catch (Exception ignored) {
        }
    }

    static JSONArray review(MainActivity a, Cms.Site site, String net) {
        if (site == null || net == null || !eligible(a, site.key)) return new JSONArray();
        return samples(snapshot(a), site, net, null);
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
        Map<String, ?> data = snapshot(a);
        for (String id : data.keySet()) {
            for (String prefix : prefixes)
                if (id.startsWith(prefix)) {
                    String line = id.substring(prefix.length());
                    JSONArray prior = histories.get(line),
                            rows =
                                    PlaybackRouteStats.active(
                                            load(data, id), System.currentTimeMillis());
                    histories.put(
                            line, prior == null ? rows : PlaybackRouteStats.merge(prior, rows));
                    break;
                }
        }
        for (JSONArray rows : histories.values()) {
            String name = "已采样线路";
            if (rows.length() > 0) {
                JSONArray last = rows.optJSONArray(rows.length() - 1);
                if (last != null) name = last.optString(8, name);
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
        if (site == null || !verify(a, net) || !eligible(a, site.key)) return;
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
            if (scope != null) publish(p);
        }
    }

    /** One network lookup and one score per site for the whole automatic selection. */
    static final class Sites {
        private final MainActivity host;
        private final String net;
        private final long now = System.currentTimeMillis();
        private final Map<String, Integer> scores = new HashMap<>();

        Sites(MainActivity a) {
            host = a;
            net = a == null || a.privateMode ? null : network(a);
        }

        int priority(Cms.Site site) {
            if (net == null || (scope != null && !net.equals(scope.current()))) return 50;
            return scoreFor(site);
        }

        private int scoreFor(Cms.Site site) {
            if (site == null || !eligible(host, site.key)) return 50;
            Integer cached = scores.get(site.key);
            if (cached != null) return cached;
            int value = 50;
            try {
                if (SourcePreferences.isPreferred(host, site)) {
                    value = 101;
                } else {
                    JSONArray rows = samples(snapshot(host), site, net, null);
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
            if (sites != null
                    && sites.size() > 1
                    && net != null
                    && (scope == null || net.equals(scope.current()))) {
                Collections.sort(sites, (x, y) -> Integer.compare(scoreFor(y), scoreFor(x)));
            }
        }
    }

    /** Stable ties retain the previous order. During recovery skip routes in cooldown.
     * During initial selection retain them as a last resort, so a site stays playable. */
    static List<Cms.Line> ranked(
            MainActivity a,
            Cms.Site site,
            Cms.Video vod,
            Cms.Line failed,
            Cms.Episode episode,
            List<Cms.Line> all) {
        List<Cms.Line> order = new ArrayList<>();
        if (all == null || all.isEmpty()) return order;
        int start = failed == null ? -1 : all.indexOf(failed);
        for (int i = 1; i <= all.size(); i++) {
            Cms.Line line = all.get((start + i) % all.size());
            if (line != null && line != failed && !line.episodes.isEmpty()) order.add(line);
        }
        if (site == null || vod == null || !eligible(a, site.key)) return order;
        try {
            String net = network(a), film = LibraryWire.label(String.valueOf(vod.id));
            String ep = episode == null ? null : LibraryWire.label(vod.id + "\n" + episode.name);
            if (net == null) return order;
            long now = System.currentTimeMillis();
            Map<String, ?> data = snapshot(a);
            Map<Cms.Line, Double> scores = new HashMap<>();
            for (Iterator<Cms.Line> it = order.iterator(); it.hasNext(); ) {
                Cms.Line line = it.next();
                JSONArray rows = samples(data, site, net, PlaybackLineSelection.lineKey(line));
                // Automatic starts target each candidate's actual first episode. Bookmarks and
                // explicit selections are resolved by the host before this default-only path.
                // Observations use the local label. EP04 and 第04集 can be the same selection.
                Cms.Episode target =
                        episode == null
                                ? line.episodes.get(0)
                                : rows.length() == 0
                                        ? null
                                        : PlaybackLineSelection.matching(line, episode);
                String targetEpisode =
                        target == null ? ep : LibraryWire.label(vod.id + "\n" + target.name);
                double value = PlaybackRouteStats.expected(rows, now, film, targetEpisode);
                if (value < 0 && failed != null) it.remove();
                else scores.put(line, value);
            }
            Collections.sort(order, (x, y) -> Double.compare(scores.get(y), scores.get(x)));
        } catch (RuntimeException ignored) {
            // Unavailable local storage leaves the original priority order usable.
        }
        return order;
    }
}
