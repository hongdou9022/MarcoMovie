package com.cloud.movie;

import android.content.*;
import java.util.*;
import org.json.*;

/** Only typed origin-detail facts. Fuzzy artwork/metadata lookups never become ID provenance. */
final class MobileOriginCredits {
    private static String field(String s, int bytes) {
        if (s == null) return "";
        s = s.trim();
        if (s.isEmpty()
                || s.matches("(?s).*[\\p{Cntrl}\\\\/?#&=@|].*")
                || s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > bytes
                || s.matches("(?i)暂无|未知|unknown|n/a|null")) return "";
        return s;
    }

    private static JSONArray names(String csv, int max) {
        Set<String> distinct = new LinkedHashSet<>();
        if (csv != null)
            for (String s : csv.split("[,，、/;；|]+")) {
                String v = field(s, 96);
                if (!v.isEmpty()) distinct.add(v);
                if (distinct.size() >= max) break;
            }
        return new JSONArray(distinct);
    }

    static void remember(MainActivity a, Cms.Site s, Cms.Video v) {
        if (a == null
                || a.privateMode
                || s == null
                || v == null
                || v.id == null
                || !ViewingLibrary.identityReady(a, s.key)) return;
        try {
            SharedPreferences pref =
                    a.getSharedPreferences("MobileOriginCredits.v2", Context.MODE_PRIVATE);
            String k = LibraryWire.label(s.key + "\n" + v.id);
            JSONObject facts = new JSONObject();
            String movie = field(v.tmdbMovieId, 11), series = field(v.tmdbSeriesId, 11);
            if (movie.matches("[1-9][0-9]{0,9}") && series.isEmpty())
                facts.put("tmdbKey", "movie:" + movie);
            if (series.matches("[1-9][0-9]{0,9}") && movie.isEmpty())
                facts.put("tmdbKey", "tv:" + series);
            if (v.doubanId != null && v.doubanId.matches("[0-9]{5,12}"))
                facts.put("douban", v.doubanId);
            JSONArray directors = names(v.director, 2), cast = names(v.actor, 5);
            if (directors.length() > 0) facts.put("directors", directors);
            if (cast.length() > 0) facts.put("cast", cast);
            String area = field(v.area, 128);
            if (!area.isEmpty()) facts.put("region", area);
            if (facts.length() == 0) return;
            ViewingLibrary.reviewOrigin(a, s.key, v.id, facts);
            synchronized (MobileOriginCredits.class) {
                String value = facts.toString();
                if (value.equals(pref.getString(k, ""))) return;
                JSONArray oldest = new JSONArray(pref.getString("recent", "[]")),
                        next = new JSONArray();
                SharedPreferences.Editor change = pref.edit();
                for (int i = 0; i < oldest.length(); i++) {
                    String prev = oldest.optString(i);
                    if (prev.equals(k)) continue;
                    if (i == 0 && oldest.length() >= 255) {
                        change.remove(prev);
                        continue;
                    }
                    next.put(prev);
                }
                next.put(k);
                change.putString(k, value).putString("recent", next.toString()).apply();
            }
        } catch (Exception ignored) {
        }
    }

    static JSONObject get(MainActivity a, String site, String vod) {
        try {
            if (!ViewingLibrary.identityReady(a, site)) return new JSONObject();
            return new JSONObject(
                    a.getSharedPreferences("MobileOriginCredits.v2", Context.MODE_PRIVATE)
                            .getString(LibraryWire.label(site + "\n" + vod), "{}"));
        } catch (Exception bad) {
            return new JSONObject();
        }
    }
}
