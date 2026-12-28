package com.pilipala.source;

import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Collections;
import java.util.Comparator;
import org.json.JSONArray;
import org.json.JSONObject;

/** Bounded device-only measurements. The caller owns all identity, network and eligibility decisions. */
public final class PlaybackRouteStats {
    private PlaybackRouteStats() {}

    private static final long WINDOW = 14L * 86_400_000;
    private static final int MAX_KEYS = 512;
    private static final int MAX_ROWS = 24;
    private static final double DECAY = .85;

    private static double unit(double value) {
        return Math.max(0, Math.min(1, value));
    }

    public static double score(
            double success,
            double fluency,
            double frame,
            double bandwidth,
            double website,
            double title) {
        return .30 * unit(success)
                + .25 * unit(fluency)
                + .15 * unit(frame)
                + .10 * unit(bandwidth)
                + .10 * unit(website)
                + .10 * unit(title);
    }

    public static JSONArray load(SharedPreferences p, String k) {
        try {
            return new JSONArray(p.getString(k, "[]"));
        } catch (Exception bad) {
            return new JSONArray();
        }
    }

    private static long recordedAt(JSONArray rows, int index) {
        JSONObject tv = rows.optJSONObject(index);
        if (tv != null) return tv.optLong("t");
        JSONArray row = rows.optJSONArray(index);
        return row != null ? row.optLong(0) : 0L;
    }

    /** Merge two chronological histories, retaining at most the latest sample budget. */
    public static JSONArray merge(JSONArray left, JSONArray right) {
        JSONArray result = new JSONArray();
        int a = 0, b = 0;
        while (a < left.length() || b < right.length()) {
            boolean takeLeft =
                    b == right.length()
                            || (a < left.length() && recordedAt(left, a) <= recordedAt(right, b));
            result.put(takeLeft ? left.opt(a++) : right.opt(b++));
        }
        return active(result, System.currentTimeMillis());
    }

    private static JSONArray append(SharedPreferences p, String key, long now, Object row) {
        return active(load(p, key).put(row), now);
    }

    /** Apply the same age and search budgets to appends, aliases and review output. */
    public static JSONArray active(JSONArray previous, long now) {
        JSONArray kept = new JSONArray();
        ArrayList<Object> recent = new ArrayList<>();
        int searches = 0;
        for (int i = previous.length() - 1; i >= 0 && recent.size() < MAX_ROWS; i--) {
            long time = recordedAt(previous, i);
            if (time < now - WINDOW || time > now) continue;
            JSONObject tv = previous.optJSONObject(i);
            JSONArray mobile = previous.optJSONArray(i);
            int kind = tv != null ? tv.optInt("k", -1) : mobile == null ? -1 : mobile.optInt(1, -1);
            // Searching repeatedly must not erase the playback reliability history.
            if (kind == 3 && ++searches > 6) continue;
            recent.add(previous.opt(i));
        }
        for (int i = recent.size() - 1; i >= 0; i--) kept.put(recent.get(i));
        return kept;
    }

    public static synchronized void save(
            SharedPreferences p, String route, String site, long now, Object row) {
        SharedPreferences.Editor edit = p.edit();
        Map<String, ?> existing = p.getAll();
        int overflow =
                existing.size()
                        + (p.contains(route) ? 0 : 1)
                        + (route.equals(site) || p.contains(site) ? 0 : 1)
                        - MAX_KEYS;
        if (overflow > 0) {
            ArrayList<String> keys = new ArrayList<>(existing.keySet());
            keys.remove(route);
            keys.remove(site);
            final Map<String, Long> stamps = new HashMap<>();
            for (String k : keys) {
                JSONArray history = load(p, k);
                stamps.put(k, recordedAt(history, history.length() - 1));
            }
            Collections.sort(
                    keys,
                    new Comparator<String>() {
                        @Override
                        public int compare(String left, String right) {
                            return stamps.get(left).compareTo(stamps.get(right));
                        }
                    });
            for (int i = 0; i < overflow; i++) edit.remove(keys.get(i));
        }
        edit.putString(route, append(p, route, now, row).toString());
        if (!route.equals(site)) edit.putString(site, append(p, site, now, row).toString());
        edit.apply();
    }

    /** Newest samples carry more weight. Two neutral observations dampen cold starts.
     * Old six-field entries have no measured video size and use a neutral quality prior. */
    public static double expected(JSONArray rows, long now, String film, String episode) {
        double wins = 0, losses = 0, stalls = 0;
        double frame = 1, frames = 2, rate = 1, rates = 2, resolution = 1, sizes = 2;
        double title = .5, weight = 1;
        int recentFailures = 0;
        boolean recovered = false;
        double search = 1, searches = 2, searchWeight = 1;
        for (int i = rows.length() - 1; i >= 0; i--) {
            JSONArray r = rows.optJSONArray(i);
            JSONObject tv = rows.optJSONObject(i);
            if (r == null && tv == null) continue;
            long age = now - recordedAt(rows, i);
            if (age < 0 || age > WINDOW) continue;
            int outcome = tv != null ? tv.optInt("k", -1) : r.optInt(1, -1);
            if (outcome == 3) {
                long delay = tv != null ? tv.optLong("search", -1) : r.optLong(7, -1);
                if (delay >= 0) {
                    search +=
                            searchWeight
                                    * unit(
                                            1
                                                    - Math.log(Math.max(100, delay) / 100.)
                                                            / Math.log(100));
                    searches += searchWeight;
                    searchWeight *= DECAY;
                }
                continue;
            }
            if (outcome < 0 || outcome > 2) continue;
            // An actual later success ends the failure streak. Search and buffering do not.
            boolean sameFilm =
                    film != null && film.equals(tv != null ? tv.optString("f") : r.optString(4));
            boolean sameEpisode =
                    sameFilm
                            && episode != null
                            && episode.equals(tv != null ? tv.optString("e") : r.optString(5));
            double relevance = film == null ? 1 : (sameEpisode ? 2 : sameFilm ? 1 : .35);
            double measuredWeight = weight * relevance;
            if (outcome == 1) {
                recovered = true;
                wins += measuredWeight;
                if (film != null && film.equals(tv != null ? tv.optString("f") : r.optString(4)))
                    title = Math.max(title, .5 + weight / 2);
                long delay = tv != null ? tv.optLong("startup", -1) : r.optLong(2, -1);
                if (delay >= 0) {
                    // Same logarithmic startup curve as Old's SiteScoreStore.
                    frame +=
                            measuredWeight
                                    * unit(
                                            1
                                                    - Math.log(Math.max(300, delay) / 300.)
                                                            / Math.log(8000. / 300));
                    frames += measuredWeight;
                }
                double throughput =
                        tv != null ? tv.optDouble("delivery", -1) : r.optInt(3, -1) / 100.;
                if (throughput >= 0) {
                    rate += measuredWeight * unit(throughput);
                    rates += measuredWeight;
                }
                int pixels = tv != null ? tv.optInt("pixels") : r.optInt(6);
                if (pixels > 0) {
                    resolution +=
                            measuredWeight
                                    * unit(Math.log(Math.max(360, pixels) / 360.) / Math.log(6));
                    sizes += measuredWeight;
                }
            } else if (outcome == 2) {
                stalls += measuredWeight;
            } else if (outcome == 0) {
                losses += measuredWeight;
                if (!recovered && age < 900_000) {
                    recentFailures++;
                    if (episode != null && (recentFailures >= 2 || (age < 600_000 && sameEpisode)))
                        return -1;
                }
            }
            weight *= DECAY;
        }
        if (wins + losses + stalls == 0) return searches == 2 ? .5 : .45 + .10 * search / searches;
        // Reuse the old six-factor reliability policy and reserve 25% for decoded resolution.
        double value =
                .75
                                * score(
                                        (wins + 1) / (wins + losses + 2),
                                        (wins + 1) / (wins + stalls + 2),
                                        frame / frames,
                                        rate / rates,
                                        .5,
                                        title)
                        + .25 * resolution / sizes;
        // Search is a small tie-breaker; repeated failures must also demote site-level starts.
        return unit(.95 * value + .05 * search / searches - .08 * Math.min(3, recentFailures));
    }

    /** Raw measured averages for the local review screen; absent measurements stay absent. */
    public static JSONObject summary(JSONArray rows, long now) {
        JSONObject result = new JSONObject();
        int wins = 0, failures = 0, stalls = 0, searches = 0, frames = 0, sizes = 0;
        long startup = 0, search = 0, pixels = 0;
        for (int i = 0; i < rows.length(); i++) {
            long age = now - recordedAt(rows, i);
            if (age < 0 || age > WINDOW) continue;
            JSONObject tv = rows.optJSONObject(i);
            JSONArray r = rows.optJSONArray(i);
            if (tv == null && r == null) continue;
            int kind = tv != null ? tv.optInt("k", -1) : r.optInt(1, -1);
            if (kind == 0) failures++;
            else if (kind == 2) stalls++;
            else if (kind == 1) {
                wins++;
                long delay = tv != null ? tv.optLong("startup", -1) : r.optLong(2, -1);
                int size = tv != null ? tv.optInt("pixels") : r.optInt(6);
                if (delay >= 0) {
                    startup += delay;
                    frames++;
                }
                if (size > 0) {
                    pixels += size;
                    sizes++;
                }
            } else if (kind == 3) {
                long delay = tv != null ? tv.optLong("search", -1) : r.optLong(7, -1);
                if (delay >= 0) {
                    search += delay;
                    searches++;
                }
            }
        }
        try {
            result.put("score", Math.round(100 * expected(rows, now, null, null)))
                    .put("wins", wins)
                    .put("failures", failures)
                    .put("stalls", stalls)
                    .put("searches", searches)
                    .put("startupMs", frames == 0 ? -1 : startup / frames)
                    .put("searchMs", searches == 0 ? -1 : search / searches)
                    .put("pixels", sizes == 0 ? -1 : pixels / sizes);
        } catch (Exception ignored) {
        }
        return result;
    }
}
