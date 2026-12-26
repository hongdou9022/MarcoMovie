package com.cloud.movie;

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
final class MobileLineJournal {
    private static final Map<MoviePlayer, String> sampled = new WeakHashMap<>();

    private static String network(MainActivity a) {
        try {
            ConnectivityManager m = (ConnectivityManager) a.getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo n = m == null ? null : m.getActiveNetworkInfo();
            return n == null ? "offline" : n.getType() + (m.isActiveNetworkMetered() ? ":metered" : ":free");
        } catch (Exception | LinkageError unavailable) {
            return "unknown";
        }
    }

    // CloudTV keys already include the account owner. Local observations work with
    // both library versions and when viewing-history sync is off.
    private static boolean eligible(MainActivity a, String site) {
        return a != null && !a.privateMode && site != null && !site.isEmpty()
                && !"live".equals(site) && !MobileDownloads.DOWNLOAD_SITE_KEY.equals(site);
    }

    private static String key(String site, String line, String net) {
        return LibraryWire.label(site + "\n" + net + "\n" + line);
    }

    private static String siteKey(String site, String net) {
        return LibraryWire.label("site\n" + site + "\n" + net);
    }

    // A promoted duplicate can use prior observations on this account and network.
    // Never copy samples between keys or change the active plugin grant.
    private static JSONArray samples(SharedPreferences prefs, Cms.Site site, String net, String line) {
        JSONArray rows = PlaybackRouteStats.load(prefs, line == null
                ? siteKey(site.key, net) : key(site.key, line, net));
        int split = site.key.indexOf("@ct_");
        if (split > 3 && site.key.startsWith("ct@") && site.alternateKeys.length > 0) {
            String owner = site.key.substring(0, split + 1);
            for (String alias : site.alternateKeys) {
                String other = owner + alias;
                String id = line == null ? siteKey(other, net) : key(other, line, net);
                if (prefs.contains(id)) rows = PlaybackRouteStats.merge(rows, PlaybackRouteStats.load(prefs, id));
            }
        }
        return rows;
    }

    private static SharedPreferences prefs(MainActivity a) {
        return a.getSharedPreferences("al14.mobile.routes", Context.MODE_PRIVATE);
    }

    static double score(double success, double fluency, double frame, double bandwidth, double website, double title) {
        return PlaybackRouteStats.score(success, fluency, frame, bandwidth, website, title);
    }

    static void unresolved(MainActivity a, Cms.Site site, Cms.Video video, Cms.Line line, Cms.Episode episode) {
        if (site != null && video != null && episode != null) {
            observe(a, null, site.key, video.id, line, episode.name, 0);
        }
    }

    // 0 = exhausted playback attempt, 1 = playing, 2 = prolonged buffering.
    static void observe(MainActivity a, MoviePlayer player, String site, String vod,
            Cms.Line line, String episode, int outcome) {
        if (!eligible(a, site) || (player == null && outcome != 0) || line == null || vod == null) return;
        try {
            String route = PlaybackLineSelection.lineKey(line);
            String mark = site + '\t' + vod + '\t' + route + '\t' + episode + '#';
            synchronized (sampled) {
                String state = player == null ? null : sampled.get(player);
                if (state != null && state.startsWith(mark)
                        && (outcome == 1 || state.equals(mark + outcome))) return;
            }
            long delay = player == null ? -1 : player.getFirstFrameMs();
            if (outcome == 1 && (delay < 0 || !player.isPlaying()
                    || player.getCurrentPosition() < 1000)) return;
            String net = network(a);
            if ("offline".equals(net) && outcome != 1) return;
            int throughput = -1, pixels = 0;
            if (outcome == 1) {
                JSONObject d = player.decoderDiagnostics();
                long rate = d.optLong("bandwidth_estimate_bps"), bitrate = d.optLong("video_bitrate");
                if (rate > 0 && bitrate > 0) {
                    throughput = (int) (100 * Math.min(1, rate / (Math.max(.25, player.getSpeed()) * bitrate)));
                }
                int width = d.optInt("width"), height = d.optInt("height");
                if (width <= 0 || height <= 0) {
                    width = player.getVideoWidth();
                    height = player.getVideoHeight();
                }
                if (width > 0 && height > 0) pixels = Math.min(width, height);
            }
            long now = System.currentTimeMillis();
            JSONArray row = new JSONArray().put(now).put(outcome).put(delay).put(throughput)
                    .put(LibraryWire.label(vod)).put(LibraryWire.label(vod + "\n" + episode))
                    .put(pixels);
            PlaybackRouteStats.save(prefs(a), key(site, route, net), siteKey(site, net), now, row);
            synchronized (sampled) {
                if (player != null) sampled.put(player, mark + outcome);
            }
        } catch (Exception ignored) {
            // A released decoder or unavailable preferences cannot break playback.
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
            if (net == null || site == null || !eligible(host, site.key)) return 50;
            Integer cached = scores.get(site.key);
            if (cached != null) return cached;
            int value = 50;
            try {
                if (SourcePreferences.isPreferred(host, site)) {
                    value = 101;
                } else {
                    JSONArray rows = samples(prefs(host), site, net, null);
                    value = (int) Math.round(100 * PlaybackRouteStats.expected(rows, now, null, null));
                }
            } catch (RuntimeException ignored) {
                // Fall back to the configured source order.
            }
            scores.put(site.key, value);
            return value;
        }

        void prioritize(List<Cms.Site> sites) {
            if (sites != null && sites.size() > 1 && net != null) {
                Collections.sort(sites, (x, y) -> Integer.compare(priority(y), priority(x)));
            }
        }
    }

    /** Stable ties retain the previous order. During recovery skip routes in cooldown.
     * During initial selection retain them as a last resort, so a site stays playable. */
    static List<Cms.Line> ranked(MainActivity a, Cms.Site site, Cms.Video vod, Cms.Line failed,
            Cms.Episode episode, List<Cms.Line> all) {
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
            long now = System.currentTimeMillis();
            Map<Cms.Line, Double> scores = new HashMap<>();
            for (Iterator<Cms.Line> it = order.iterator(); it.hasNext();) {
                Cms.Line line = it.next();
                JSONArray rows = samples(prefs(a), site, net, PlaybackLineSelection.lineKey(line));
                double value = PlaybackRouteStats.expected(rows, now, film, ep);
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
