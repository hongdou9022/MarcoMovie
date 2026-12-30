package com.cloud.movie.tv;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** TV-only, optional TMDB artwork lookup. Credentials are never attached to image requests. */
final class TmdbArtwork {
    private static final Map<String, Images> cache =
            new LinkedHashMap<String, Images>(48, .75f, true) {
                protected boolean removeEldestEntry(Map.Entry<String, Images> eldest) {
                    return size() > 48;
                }
            };
    private static volatile long retryAfter;

    static void clearCache() {
        retryAfter = 0;
        synchronized (cache) {
            cache.clear();
        }
    }

    static final class Images {
        final List<String> ranked = new ArrayList<>();
        String portrait = "";
        boolean backdropsLoaded;
        long expires;
    }

    static JSONObject match(JSONArray results, String title, String year, boolean series) {
        if (results == null) return null;
        String q = SearchVariants.canonicalSearchKey(title);
        JSONObject best = null;
        int bestRank = -1;
        boolean ambiguous = false;
        for (int i = 0; !q.isEmpty() && i < results.length(); i++) {
            JSONObject o = results.optJSONObject(i);
            if (o == null || o.optLong("id") <= 0 || o.optBoolean("adult")) continue;
            String kind = o.optString("media_type");
            boolean tv = kind.equals("tv");
            if (!tv && !kind.equals("movie")) continue;
            if (!q.equals(SearchVariants.canonicalSearchKey(o.optString(tv ? "name" : "title")))
                    && !q.equals(
                            SearchVariants.canonicalSearchKey(
                                    o.optString(tv ? "original_name" : "original_title"))))
                continue;
            String date = o.optString(tv ? "first_air_date" : "release_date");
            if (!year.isEmpty() && !date.startsWith(year + "-")) continue;
            int rank = tv == series ? 1 : 0;
            if (rank > bestRank) {
                best = o;
                bestRank = rank;
                ambiguous = false;
            } else if (rank == bestRank && o.optLong("id") != best.optLong("id")) ambiguous = true;
        }
        return ambiguous ? null : best;
    }

    static Images rank(JSONArray backdrops) {
        Images out = new Images();
        if (backdrops == null) return out;
        List<JSONObject> choices = new ArrayList<>();
        for (int i = 0; i < Math.min(150, backdrops.length()); i++) {
            JSONObject img = backdrops.optJSONObject(i);
            if (img == null) continue;
            int w = img.optInt("width"), h = img.optInt("height");
            if (w < 960
                    || h < 480
                    || w < h * 1.35
                    || w > h * 2.45
                    || !img.optString("file_path")
                            .matches("/[a-zA-Z0-9_-]{1,100}\\.(jpg|png|webp)")) continue;
            choices.add(img);
        }
        Collections.sort(choices, (x, y) -> Integer.compare(score(y), score(x)));
        for (JSONObject img : choices) {
            String url = "https://image.tmdb.org/t/p/original" + img.optString("file_path");
            if (!out.ranked.contains(url)) out.ranked.add(url);
            if (out.ranked.size() == 6) break;
        }
        return out;
    }

    private static int score(JSONObject img) {
        int hd = img.optInt("width") >= 1920 ? 1000 : 0;
        int language = "zh".equals(img.optString("iso_639_1")) ? 750 : 0;
        return hd
                + language
                + Math.min(img.optInt("width"), 4096) / 16
                + Math.min(40, img.optInt("vote_count"));
    }

    static void collect(
            MainActivity a, String title, String year, boolean series, Set<String> out) {
        Images images = lookup(a, title, year, series, true);
        if (images != null) out.addAll(images.ranked);
    }

    static String findPortrait(MainActivity a, String title, String year, boolean series) {
        Images images = lookup(a, title, year, series, false);
        return images == null ? "" : images.portrait;
    }

    private static Images lookup(
            MainActivity a, String title, String year, boolean series, boolean needBackdrops) {
        TvWebsiteMetadata profile = TvTmdbArtworkClient.website(a);
        if (a.privateMode || profile.credential.isEmpty() || Thread.currentThread().isInterrupted())
            return null;
        long now = android.os.SystemClock.elapsedRealtime();
        String key = title + "#" + year + "#" + series;
        key +=
                "#"
                        + profile.revision
                        + "#"
                        + profile.apiProxy
                        + "#"
                        + profile.imageProxy
                        + "#"
                        + profile.language;
        synchronized (cache) {
            Images hit = cache.get(key);
            if (hit != null && hit.expires > now && (!needBackdrops || hit.backdropsLoaded))
                return hit;
        }
        if (now < retryAfter) return null;
        try {
            String query =
                    "/search/multi?include_adult=false&query=" + URLEncoder.encode(title, "UTF-8");
            JSONObject search =
                    TvTmdbArtworkClient.requestEpisodeMetadata(a, query, profile.language);
            if (search == null || profile != TvTmdbArtworkClient.website(a)) return null;
            JSONObject item = match(search.optJSONArray("results"), title, year, series);
            Images images = new Images();
            if (item != null && !Thread.currentThread().isInterrupted()) {
                String route =
                        "/" + item.getString("media_type") + "/" + item.getLong("id") + "/images";
                if (needBackdrops) {
                    JSONObject gallery =
                            TvTmdbArtworkClient.requestEpisodeMetadata(a, route, profile.language);
                    if (gallery != null) images = rank(gallery.optJSONArray("backdrops"));
                }
                String path = item.optString("poster_path");
                if (path.matches("/[a-zA-Z0-9_-]{1,100}\\.(jpg|png|webp)")) {
                    images.portrait =
                            (profile.imageProxy.isEmpty()
                                            ? "https://image.tmdb.org"
                                            : profile.imageProxy)
                                    + "/t/p/w500"
                                    + path;
                }
            }
            images.backdropsLoaded = item == null || needBackdrops;
            images.expires = now + 30L * 60 * 1000;
            if (a.privateMode || profile != TvTmdbArtworkClient.website(a)) return null;
            synchronized (cache) {
                Images prior = cache.get(key);
                if (prior == null
                        || prior.expires <= now
                        || images.backdropsLoaded
                        || !prior.backdropsLoaded) cache.put(key, images);
            }
            return images;
        } catch (Exception unavailable) {
            if (!Thread.currentThread().isInterrupted())
                retryAfter = Math.max(retryAfter, now + 15000);
            return null;
        }
    }

    private TmdbArtwork() {}
}
