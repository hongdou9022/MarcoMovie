package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** TV-only, optional TMDB artwork lookup. Credentials are never attached to image requests. */
final class TmdbArtwork {
    private static final String KEY = "tmdb_read_credential";
    private static final String API_PRIMARY = "https://api.themoviedb.org/3";
    private static final String API_ALTERNATE = "https://api.tmdb.org/3";
    private static final String KEY_ALTERNATE = "prefer_alternate_api";

    static String alternateApiOrigin() {
        return API_ALTERNATE.substring(0, API_ALTERNATE.length() - 2);
    }

    private static final Map<String, Images> cache =
            new LinkedHashMap<String, Images>(48, .75f, true) {
                protected boolean removeEldestEntry(Map.Entry<String, Images> eldest) {
                    return size() > 48;
                }
            };
    private static volatile long retryAfter;

    private static SharedPreferences storage(Context c) {
        return c.getSharedPreferences("tv_artwork_credentials", Context.MODE_PRIVATE);
    }

    static boolean configured(Context c) {
        return storage(c).contains(KEY) || TvTmdbArtworkClient.hasValidApiKey(c);
    }

    static String sanitizeCredential(String input) {
        return TvTmdbArtworkClient.sanitizeApiKey(input);
    }

    static String readStoredCredential(Context c) {
        if (c == null) return "";
        try {
            String encrypted = storage(c).getString(KEY, "");
            if (encrypted == null || encrypted.isEmpty()) return "";
            String token = SecureStorage.decrypt(encrypted);
            return token == null ? "" : sanitizeCredential(token);
        } catch (Throwable ignored) {
            return "";
        }
    }

    static void configureBestEffort(Context c, String input) {
        if (c == null) return;
        try {
            configure(c, input == null ? "" : input);
        } catch (Throwable ignored) {
        }
    }

    static void configure(Context c, String input) throws Exception {
        String value = sanitizeCredential(input);
        SharedPreferences.Editor e = storage(c).edit();
        if (value.isEmpty()) e.remove(KEY);
        else {
            if (!value.matches("(?i)[a-f0-9]{32}")
                    && !value.matches("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+"))
                throw new IllegalArgumentException("请输入有效的 TMDB API Key 或 API Read Access Token");
            e.putString(KEY, SecureStorage.encrypt(value));
        }
        if (!e.commit()) throw new java.io.IOException("无法保存海报设置");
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

    static String selectBestTextlessOrLocalizedPoster(
            JSONArray posters, String fallbackPosterPath, String imageBase) {
        String base =
                (imageBase == null || imageBase.trim().isEmpty())
                        ? "https://image.tmdb.org"
                        : TvTmdbArtworkClient.normalizeProxyBase(imageBase);
        if (base.isEmpty()) base = "https://image.tmdb.org";
        String bestPath = "";
        int bestScore = Integer.MIN_VALUE;
        if (posters != null) {
            for (int i = 0; i < Math.min(150, posters.length()); i++) {
                JSONObject img = posters.optJSONObject(i);
                if (img == null) continue;
                String fp = img.optString("file_path", "").trim();
                if (!fp.matches("/[a-zA-Z0-9_-]{1,100}\\.(jpg|png|webp)")) continue;
                int w = img.optInt("width", 0);
                int h = img.optInt("height", 0);
                if (w > 0 && w < 500) continue;
                if (w > 0 && h > 0 && (w > h * 0.85 || w < h * 0.50)) continue;
                String rawIso =
                        img.isNull("iso_639_1") ? "" : img.optString("iso_639_1", "").trim();
                String iso = rawIso.toLowerCase(java.util.Locale.ROOT);
                boolean textless =
                        iso.isEmpty()
                                || "null".equals(iso)
                                || "xx".equals(iso)
                                || "und".equals(iso);
                int sc = 0;
                if (textless) sc += (w >= 500 ? 1500 : 100);
                else if ("zh".equals(iso) || "cn".equals(iso)) sc += 300;
                else if ("en".equals(iso)) sc += 150;
                if (w >= 1400) sc += 600;
                else if (w >= 1000) sc += 450;
                else if (w >= 680) sc += 250;
                sc += Math.min(80, (int) Math.round(img.optDouble("vote_average", 0.0) * 8.0));
                sc += Math.min(40, img.optInt("vote_count", 0));
                if (sc > bestScore) {
                    bestScore = sc;
                    bestPath = fp;
                }
            }
        }
        if (bestPath.isEmpty()
                && fallbackPosterPath != null
                && fallbackPosterPath.matches("/[a-zA-Z0-9_-]{1,100}\\.(jpg|png|webp)")) {
            bestPath = fallbackPosterPath;
        }
        return bestPath.isEmpty() ? "" : (base + "/t/p/w780" + bestPath);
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
        if (a.privateMode || !configured(a) || Thread.currentThread().isInterrupted()) return null;
        long now = android.os.SystemClock.elapsedRealtime();
        String key = title + "#" + year + "#" + series;
        synchronized (cache) {
            Images hit = cache.get(key);
            if (hit != null && hit.expires > now && (!needBackdrops || hit.backdropsLoaded))
                return hit;
        }
        if (now < retryAfter) return null;
        try {
            String encrypted = storage(a).getString(KEY, "");
            String token =
                    (encrypted == null || encrypted.isEmpty())
                            ? ""
                            : sanitizeCredential(SecureStorage.decrypt(encrypted));
            if (token.isEmpty()) {
                token = TvTmdbArtworkClient.getApiKey(a);
            }
            if (token == null || token.isEmpty()) return null;
            String imageBase = TvTmdbArtworkClient.getImageBaseUrl(a);
            JSONObject search =
                    api(
                            a,
                            "/search/multi?language=zh-CN&include_adult=false&query="
                                    + URLEncoder.encode(title, "UTF-8"),
                            token);
            JSONObject item = match(search.optJSONArray("results"), title, year, series);
            Images images = new Images();
            if (item != null && !Thread.currentThread().isInterrupted()) {
                String route =
                        "/"
                                + item.getString("media_type")
                                + "/"
                                + item.getLong("id")
                                + "/images?include_image_language=null,xx,zh,en";
                JSONObject galleryJson = api(a, route, token);
                if (needBackdrops) images = rank(galleryJson.optJSONArray("backdrops"));
                images.portrait =
                        selectBestTextlessOrLocalizedPoster(
                                galleryJson.optJSONArray("posters"),
                                item.optString("poster_path"),
                                imageBase);
            }
            images.backdropsLoaded = item == null || needBackdrops;
            images.expires = now + 30L * 60 * 1000;
            if ((encrypted != null && !encrypted.equals(storage(a).getString(KEY, "")))
                    || a.privateMode) return null;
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

    private static JSONObject api(Context context, String path, String token) throws Exception {
        SharedPreferences preferences = storage(context);
        String first = preferences.getBoolean(KEY_ALTERNATE, false) ? API_ALTERNATE : API_PRIMARY;
        String fallback = API_PRIMARY.equals(first) ? API_ALTERNATE : API_PRIMARY;
        try {
            return request(first, path, token);
        } catch (IOException connectionFailure) {
            if (connectionFailure instanceof ApiStatusException
                    || Thread.currentThread().isInterrupted()) throw connectionFailure;
            JSONObject response = request(fallback, path, token);
            preferences.edit().putBoolean(KEY_ALTERNATE, API_ALTERNATE.equals(fallback)).apply();
            return response;
        }
    }

    private static final class ApiStatusException extends IOException {
        ApiStatusException(int status) {
            super("TMDB " + status);
        }
    }

    private static JSONObject request(String endpoint, String path, String token) throws Exception {
        boolean key = token.matches("(?i)[a-f0-9]{32}");
        String query = key ? (path.contains("?") ? "&" : "?") + "api_key=" + token : "";
        HttpURLConnection c = (HttpURLConnection) new URL(endpoint + path + query).openConnection();
        try {
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(2500);
            c.setReadTimeout(3500);
            c.setRequestProperty("Accept", "application/json");
            if (!key) c.setRequestProperty("Authorization", "Bearer " + token);
            int code = c.getResponseCode();
            if (code != 200) {
                if (code == 401 || code == 403 || code == 429)
                    retryAfter =
                            android.os.SystemClock.elapsedRealtime()
                                    + (code == 429 ? 60000 : 300000);
                throw new ApiStatusException(code);
            }
            try (InputStream in = c.getInputStream();
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (Thread.currentThread().isInterrupted() || bytes.size() + n > 1024 * 1024)
                        throw new java.io.InterruptedIOException();
                    bytes.write(buf, 0, n);
                }
                return new JSONObject(bytes.toString("UTF-8"));
            }
        } finally {
            c.disconnect();
        }
    }

    private TmdbArtwork() {}
}
