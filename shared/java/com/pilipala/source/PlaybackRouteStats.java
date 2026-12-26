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

    public static double score(double success, double fluency, double frame, double bandwidth, double website, double title) {
        return .30 * unit(success) + .25 * unit(fluency) + .15 * unit(frame)
                + .10 * unit(bandwidth) + .10 * unit(website) + .10 * unit(title);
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
            boolean takeLeft = b == right.length() || (a < left.length()
                    && recordedAt(left, a) <= recordedAt(right, b));
            int remaining = left.length() + right.length() - a - b;
            Object row = takeLeft ? left.opt(a++) : right.opt(b++);
            if (remaining <= MAX_ROWS) result.put(row);
        }
        return result;
    }

    private static JSONArray append(SharedPreferences p, String key, long now, Object row) {
        JSONArray previous = load(p, key), kept = new JSONArray();
        for (int i = Math.max(0, previous.length() - MAX_ROWS + 1); i < previous.length(); i++) {
            long time = recordedAt(previous, i);
            if (time >= now - WINDOW && time <= now) kept.put(previous.opt(i));
        }
        return kept.put(row);
    }

    public static synchronized void save(SharedPreferences p, String route, String site,
            long now, Object row) {
        SharedPreferences.Editor edit = p.edit();
        Map<String, ?> existing = p.getAll();
        int overflow = existing.size() + (p.contains(route) ? 0 : 1)
                + (p.contains(site) ? 0 : 1) - MAX_KEYS;
        if (overflow > 0) {
            ArrayList<String> keys = new ArrayList<>(existing.keySet());
            keys.remove(route);
            keys.remove(site);
            final Map<String, Long> stamps = new HashMap<>();
            for (String k : keys) {
                JSONArray history = load(p, k);
                stamps.put(k, recordedAt(history, history.length() - 1));
            }
            Collections.sort(keys, new Comparator<String>() {
                @Override public int compare(String left, String right) {
                    return stamps.get(left).compareTo(stamps.get(right));
                }
            });
            for (int i = 0; i < overflow; i++) edit.remove(keys.get(i));
        }
        edit.putString(route, append(p, route, now, row).toString())
                .putString(site, append(p, site, now, row).toString()).apply();
    }

    /** Newest samples carry more weight. Two neutral observations dampen cold starts.
     * Old six-field entries have no measured video size and use a neutral quality prior. */
    public static double expected(JSONArray rows, long now, String film, String episode) {
        double wins = 0, losses = 0, stalls = 0;
        double frame = 1, frames = 2, rate = 1, rates = 2, resolution = 1, sizes = 2;
        double title = .5, weight = 1;
        int recentFailures = 0;
        for (int i = rows.length() - 1; i >= 0; i--) {
            JSONArray r = rows.optJSONArray(i);
            JSONObject tv = rows.optJSONObject(i);
            if (r == null && tv == null) continue;
            long age = now - recordedAt(rows, i);
            if (age < 0 || age > WINDOW) continue;
            int outcome = tv != null ? tv.optInt("k", -1) : r.optInt(1, -1);
            if (outcome == 1) {
                wins += weight;
                if (film != null && film.equals(tv != null ? tv.optString("f") : r.optString(4))) title = Math.max(title, .5 + weight / 2);
                long delay = tv != null ? tv.optLong("startup", -1) : r.optLong(2, -1);
                if (delay >= 0) {
                    // Same logarithmic startup curve as Old's SiteScoreStore.
                    frame += weight * unit(1 - Math.log(Math.max(300, delay) / 300.) / Math.log(8000. / 300));
                    frames += weight;
                }
                double throughput = tv != null ? tv.optDouble("delivery", -1) : r.optInt(3, -1) / 100.;
                if (throughput >= 0) {
                    rate += weight * unit(throughput);
                    rates += weight;
                }
                int pixels = tv != null ? tv.optInt("pixels") : r.optInt(6);
                if (pixels > 0) {
                    resolution += weight * unit(Math.log(Math.max(360, pixels) / 360.) / Math.log(6));
                    sizes += weight;
                }
            } else if (outcome == 2) {
                stalls += weight;
            } else if (outcome == 0) {
                losses += weight;
                if (age < 900_000 && episode != null) {
                    if (++recentFailures >= 2 || (age < 600_000 && episode.equals(tv != null ? tv.optString("e") : r.optString(5)))) return -1;
                }
            }
            weight *= DECAY;
        }
        if (wins + losses + stalls == 0) return .5;
        // Reuse the old six-factor reliability policy and reserve 25% for decoded resolution.
        return .75 * score((wins + 1) / (wins + losses + 2), (wins + 1) / (wins + stalls + 2),
                frame / frames, rate / rates, .5, title) + .25 * resolution / sizes;
    }

}
