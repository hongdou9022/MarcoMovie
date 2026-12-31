package com.cloud.movie;

import android.content.Context;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Multi-platform ratings aggregator (TMDB, Douban, Bangumi, Trakt, IMDb / RottenTomatoes via
 * MDBList) and Airing / Follow Calendar client (Bangumi broadcast schedule + user Bangumi/Trakt
 * watching collection). Zero built-in credentials.
 */
final class TrackingRatingService {
    interface Callback<T> {
        void onResult(T value);
    }

    static final class MultiRating {
        double tmdb;
        double douban;
        double bangumi;
        double imdb;
        int rottenTomatoes;
        int rtAudience;
        int mdblistScore;
        int metacritic;
        double trakt;
        int resolvedTmdbId;
        String imdbId = "";
    }

    static final class MdblistSearchHit {
        final int tmdbId;
        final String imdbId;
        final int score;
        final String mediaType;

        MdblistSearchHit(int tmdbId, String imdbId, int score) {
            this(tmdbId, imdbId, score, "");
        }

        MdblistSearchHit(int tmdbId, String imdbId, int score, String mediaType) {
            this.tmdbId = tmdbId;
            this.imdbId = imdbId == null ? "" : imdbId.trim();
            this.score = score;
            this.mediaType = mediaType == null ? "" : mediaType.trim().toLowerCase(Locale.ROOT);
        }
    }

    static final class MdblistHttpResponse {
        final int statusCode;
        final String body;

        MdblistHttpResponse(int statusCode, String body) {
            this.statusCode = statusCode;
            this.body = body == null ? "" : body;
        }
    }

    private static final long MDBLIST_CACHE_TTL_MS = 24L * 60L * 60L * 1000L;
    private static final int MDBLIST_MEM_CACHE_MAX = 64;
    private static final Map<String, CachedMdblist> MDBLIST_MEM_CACHE =
            Collections.synchronizedMap(
                    new LinkedHashMap<String, CachedMdblist>(32, 0.75f, true) {
                        @Override
                        protected boolean removeEldestEntry(Map.Entry<String, CachedMdblist> e) {
                            return size() > MDBLIST_MEM_CACHE_MAX;
                        }
                    });

    private static final class CachedMdblist {
        final String rawJson;
        final long fetchedAtMs;

        CachedMdblist(String rawJson, long fetchedAtMs) {
            this.rawJson = rawJson;
            this.fetchedAtMs = fetchedAtMs;
        }
    }

    static final class CalendarEntry {
        final int weekday; // 1=Mon .. 7=Sun
        final String title;
        final String subtitle;
        final String posterUrl;
        final double rating;
        final String sourceBadge;

        CalendarEntry(
                int weekday,
                String title,
                String subtitle,
                String posterUrl,
                double rating,
                String sourceBadge) {
            this.weekday = weekday;
            this.title = title;
            this.subtitle = subtitle;
            this.posterUrl = posterUrl;
            this.rating = rating;
            this.sourceBadge = sourceBadge;
        }
    }

    private TrackingRatingService() {}

    private static String mdblistKey(MainActivity a) {
        MobileWebsiteMetadata w = TmdbService.website(a);
        return w.listKey;
    }

    static boolean hasMdblistKey(MainActivity a) {
        if (a == null) return false;
        return !mdblistKey(a).isEmpty();
    }

    static String mdblistStatusSummary(MainActivity a) {
        MobileWebsiteMetadata w = TmdbService.website(a);
        return w.revision < 0 ? "等待网站同步" : w.listKey.isEmpty() ? "网站未配置" : "网站已配置";
    }

    private static String normalizeMdblistBase(String baseUrl) {
        String base =
                baseUrl == null || baseUrl.trim().isEmpty()
                        ? "https://api.mdblist.com"
                        : baseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base.isEmpty() ? "https://api.mdblist.com" : base;
    }

    static String buildMdblistUrl(String baseUrl, String apiKey, int tmdbId, boolean isTv)
            throws Exception {
        String base = normalizeMdblistBase(baseUrl);
        return base
                + "/tmdb/"
                + (isTv ? "show" : "movie")
                + "/"
                + tmdbId
                + "?apikey="
                + URLEncoder.encode(apiKey == null ? "" : apiKey.trim(), "UTF-8");
    }

    static String buildMdblistImdbUrl(String baseUrl, String apiKey, String imdbId)
            throws Exception {
        return buildMdblistImdbUrl(baseUrl, apiKey, imdbId, "any");
    }

    static String buildMdblistImdbUrl(
            String baseUrl, String apiKey, String imdbId, String mediaType) throws Exception {
        String base = normalizeMdblistBase(baseUrl);
        String mt =
                mediaType == null || mediaType.trim().isEmpty()
                        ? "any"
                        : mediaType.trim().toLowerCase(Locale.ROOT);
        if (!"movie".equals(mt) && !"show".equals(mt)) mt = "any";
        return base
                + "/imdb/"
                + mt
                + "/"
                + URLEncoder.encode(imdbId == null ? "" : imdbId.trim(), "UTF-8")
                + "?apikey="
                + URLEncoder.encode(apiKey == null ? "" : apiKey.trim(), "UTF-8");
    }

    static String buildMdblistSearchUrl(
            String baseUrl, String apiKey, String query, String year, boolean isTv)
            throws Exception {
        return buildMdblistSearchUrl(baseUrl, apiKey, query, year, isTv ? "show" : "movie");
    }

    static String buildMdblistSearchUrl(
            String baseUrl, String apiKey, String query, String year, String mediaType)
            throws Exception {
        String base = normalizeMdblistBase(baseUrl);
        String mt =
                mediaType == null || mediaType.trim().isEmpty()
                        ? "any"
                        : mediaType.trim().toLowerCase(Locale.ROOT);
        if (!"movie".equals(mt) && !"show".equals(mt)) mt = "any";
        StringBuilder url = new StringBuilder();
        url.append(base)
                .append("/search/")
                .append(mt)
                .append("?query=")
                .append(URLEncoder.encode(query == null ? "" : query.trim(), "UTF-8"));
        if (year != null && year.trim().matches("(19|20)\\d{2}")) {
            url.append("&year=").append(year.trim());
        }
        url.append("&apikey=")
                .append(URLEncoder.encode(apiKey == null ? "" : apiKey.trim(), "UTF-8"));
        return url.toString();
    }

    private static int extractMdblistTmdbId(JSONObject obj) {
        if (obj == null) return 0;
        int tm = obj.optInt("tmdbid", 0);
        if (tm <= 0) tm = obj.optInt("tmdb_id", 0);
        if (tm <= 0) {
            JSONObject ids = obj.optJSONObject("ids");
            if (ids != null) {
                tm = ids.optInt("tmdb", 0);
                if (tm <= 0) tm = ids.optInt("tmdbid", 0);
            }
        }
        return Math.max(0, tm);
    }

    private static String extractMdblistImdbId(JSONObject obj) {
        if (obj == null) return "";
        String im = Cms.optSafeString(obj, "imdbid");
        if (im.isEmpty()) im = Cms.optSafeString(obj, "imdb_id");
        if (im.isEmpty()) {
            JSONObject ids = obj.optJSONObject("ids");
            if (ids != null) {
                im = Cms.optSafeString(ids, "imdb");
                if (im.isEmpty()) im = Cms.optSafeString(ids, "imdbid");
            }
        }
        return im;
    }

    private static int extractMdblistScore(JSONObject obj) {
        if (obj == null) return 0;
        double s = obj.isNull("score") ? 0.0 : obj.optDouble("score", 0.0);
        if (Double.isNaN(s) || s <= 0.0) {
            s = obj.isNull("score_average") ? 0.0 : obj.optDouble("score_average", 0.0);
        }
        if (!(s > 0 && s <= 100)) return 0;
        int rounded = (int) Math.round(s);
        return (rounded >= 1 && rounded <= 100) ? rounded : 0;
    }

    private static boolean hasParsedMdblistRating(MultiRating r) {
        return r != null
                && (r.mdblistScore > 0
                        || r.rottenTomatoes > 0
                        || r.rtAudience > 0
                        || r.imdb > 0
                        || r.trakt > 0
                        || r.metacritic > 0
                        || r.tmdb > 0);
    }

    private static String mediaKind(JSONObject obj) {
        String kind = Cms.optSafeString(obj, "mediatype");
        if (kind.isEmpty()) kind = Cms.optSafeString(obj, "type");
        if (kind.isEmpty()) kind = Cms.optSafeString(obj, "media_type");
        kind = kind.trim().toLowerCase(Locale.ROOT);
        return "tv".equals(kind) ? "show" : kind;
    }

    static MdblistSearchHit parseMdblistSearchFirst(String raw, String expectedYear, boolean isTv) {
        return selectMdblist(raw, "", expectedYear, isTv ? "show" : "movie");
    }

    static MdblistSearchHit selectMdblist(String raw, String title, String year, String kind) {
        if (raw == null) return null;
        try {
            JSONObject body = new JSONObject(raw);
            if (!validResponse(body)) return null;
            JSONArray list = body.optJSONArray("search");
            if (list == null || (body.has("total") && body.optInt("total", -1) != list.length()))
                return null;
            String want = TmdbService.compactTitleKey(title);
            MdblistSearchHit best = null;
            for (int i = 0; i < list.length(); i++) {
                JSONObject item = list.optJSONObject(i);
                if (item == null) continue;
                String type = mediaKind(item);
                if (type.isEmpty() && !"any".equals(kind)) type = kind;
                if (!"movie".equals(type) && !"show".equals(type)) continue;
                if (!"any".equals(kind) && !kind.equals(type)) continue;
                if (!want.isEmpty()
                        && !want.equals(
                                TmdbService.compactTitleKey(Cms.optSafeString(item, "title")))
                        && !want.equals(
                                TmdbService.compactTitleKey(
                                        Cms.optSafeString(item, "original_title")))
                        && !want.equals(
                                TmdbService.compactTitleKey(Cms.optSafeString(item, "name"))))
                    continue;
                if (year.matches("(19|20)[0-9]{2}")
                        && !year.equals(Cms.optSafeString(item, "year"))) continue;
                int tm = extractMdblistTmdbId(item);
                String im = extractMdblistImdbId(item);
                if (tm <= 0 && !im.matches("tt[0-9]+")) continue;
                if (best != null
                        && (!best.mediaType.equals(type)
                                || tm != best.tmdbId
                                || (!im.isEmpty()
                                        && !best.imdbId.isEmpty()
                                        && !im.equals(best.imdbId)))) return null;
                best = new MdblistSearchHit(tm, im, extractMdblistScore(item), type);
            }
            return best;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static boolean validResponse(JSONObject body) {
        return body.optBoolean("response", true)
                && body.optBoolean("success", true)
                && body.isNull("error")
                && !body.has("documentation");
    }

    static boolean validDetail(JSONObject data, int id, String imdb, String kind) {
        if (!validResponse(data)) return false;
        String type = mediaKind(data);
        if (!type.isEmpty() && !kind.equals(type)) return false;
        int returned = extractMdblistTmdbId(data);
        String returnedImdb = extractMdblistImdbId(data);
        return (id <= 0 || returned <= 0 || id == returned)
                && (imdb.isEmpty() || returnedImdb.isEmpty() || imdb.equals(returnedImdb));
    }

    static void parseMdblistResponse(String raw, MultiRating r) {
        if (raw == null || !raw.trim().startsWith("{") || r == null) return;
        try {
            JSONObject obj = new JSONObject(raw);
            if (!validResponse(obj)) return;
            int topScore = extractMdblistScore(obj);
            if (topScore >= 1 && topScore <= 100) {
                r.mdblistScore = topScore;
            }
            int tmdbId = extractMdblistTmdbId(obj);
            if (tmdbId > 0) r.resolvedTmdbId = tmdbId;
            String imdbId = extractMdblistImdbId(obj);
            if (!imdbId.isEmpty()) r.imdbId = imdbId;

            JSONArray ratings = obj.optJSONArray("ratings");
            if (ratings == null) return;
            for (int i = 0; i < ratings.length(); i++) {
                JSONObject item = ratings.optJSONObject(i);
                if (item == null) continue;
                String src =
                        Cms.optSafeString(item, "source")
                                .trim()
                                .toLowerCase(Locale.ROOT)
                                .replace("_", "")
                                .replace("-", "")
                                .replace(" ", "");
                double val = item.isNull("value") ? 0.0 : item.optDouble("value", 0.0);
                boolean normalized = !(val > 0);
                if (normalized) {
                    double scoreField = item.isNull("score") ? 0.0 : item.optDouble("score", 0.0);
                    if (!Double.isNaN(scoreField) && scoreField > 0) val = scoreField;
                }
                if (!(val > 0 && val <= 100)) continue;
                if ("imdb".equals(src)) {
                    r.imdb = normalized || val > 10 ? val / 10.0 : val;
                } else if ("tomatoes".equals(src) || "rottentomatoes".equals(src)) {
                    r.rottenTomatoes = Math.min(100, Math.max(1, (int) Math.round(val)));
                } else if ("tomatoesaudience".equals(src)
                        || "rottentomatoesaudience".equals(src)
                        || "popcorn".equals(src)
                        || "audience".equals(src)
                        || "rtaudience".equals(src)) {
                    r.rtAudience = Math.min(100, Math.max(1, (int) Math.round(val)));
                } else if ("metacritic".equals(src)) {
                    r.metacritic = Math.min(100, Math.max(1, (int) Math.round(val)));
                } else if ("mdblist".equals(src)) {
                    r.mdblistScore = Math.min(100, Math.max(1, (int) Math.round(val)));
                } else if ("trakt".equals(src)) {
                    r.trakt = normalized || val > 10 ? val / 10.0 : val;
                } else if ("tmdb".equals(src) && r.tmdb <= 0) {
                    r.tmdb = normalized || val > 10 ? val / 10.0 : val;
                }
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * Performs a direct HTTP GET against MDBList preserving 4xx/5xx JSON error bodies so callers
     * can accurately report invalid API keys (401/403) and rate limits (429). Never logs URL/key.
     */
    static MdblistHttpResponse fetchMdblistHttp(String urlStr) throws Exception {
        Cms.ensureApi23RootTrust();
        URL u = new URL(urlStr);
        HttpURLConnection conn = ProxyAddress.openHttpConnection(u);
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("User-Agent", Cms.USER_AGENT);
        RequestScope.attach(conn);
        try {
            int code = conn.getResponseCode();
            InputStream stream =
                    (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            String body = "";
            if (stream != null) {
                try (InputStream in = stream) {
                    body = Cms.read(in, 512 * 1024);
                }
            }
            return new MdblistHttpResponse(code, body);
        } finally {
            RequestScope.detach(conn);
            conn.disconnect();
        }
    }

    /**
     * Tests user-provided MDBList API key against a stable known movie (TMDB #550). Never logs the
     * URL or API key. Returns {@code null} on success or a concise Chinese error message.
     */
    static String testMdblistConnectivity(String apiKey) {
        return testMdblistConnectivity("https://api.mdblist.com", apiKey);
    }

    static String testMdblistConnectivity(String baseUrl, String apiKey) {
        String key = apiKey == null ? "" : apiKey.trim();
        if (key.isEmpty()) return "请先填写 MDBList API Key";
        try {
            String url = buildMdblistUrl(baseUrl, key, 550, false);
            MdblistHttpResponse resp = fetchMdblistHttp(url);
            int code = resp.statusCode;
            String trimmed = resp.body == null ? "" : resp.body.trim();
            if (code == 401 || code == 403) {
                return "API Key 无效或未启用，请检查是否复制完整";
            }
            if (code == 429) {
                String lower = trimmed.toLowerCase(Locale.ROOT);
                if (lower.contains("daily")) {
                    return "已达今日免费额度上限，次日自动恢复";
                }
                return "请求过于频繁，请稍后再试";
            }
            if (code >= 500) {
                return "MDBList 服务暂时不可用（HTTP " + code + "），请稍后重试";
            }
            if (trimmed.isEmpty()) {
                return "未收到 MDBList 响应，请检查网络";
            }
            if (!trimmed.startsWith("{")) {
                return "MDBList 返回内容异常，请稍后重试";
            }
            JSONObject obj = new JSONObject(trimmed);
            String err = Cms.optSafeString(obj, "error");
            if (!err.isEmpty()) {
                String lower = err.toLowerCase(Locale.ROOT);
                if (lower.contains("invalid") || lower.contains("key") || lower.contains("auth")) {
                    return "API Key 无效或未启用，请检查是否复制完整";
                }
                if (lower.contains("limit") || lower.contains("rate")) {
                    return "已达今日免费额度上限，次日自动恢复";
                }
                return "MDBList 校验失败，请检查密钥";
            }
            if (obj.has("response") && !obj.optBoolean("response", true)) {
                return "API Key 校验未通过，请核对密钥";
            }
            if (code < 200 || code >= 300) {
                return "MDBList 校验失败（HTTP " + code + "），请核对密钥";
            }
            MultiRating probe = new MultiRating();
            parseMdblistResponse(trimmed, probe);
            if (hasParsedMdblistRating(probe)) {
                return null;
            }
            return "连接成功但未解析到评分数据，请确认密钥有效";
        } catch (Exception e) {
            return "网络无法访问 api.mdblist.com，请检查网络连接";
        }
    }

    private static final String MDBLIST_CACHE_DIR = "mdblist_ratings_v2";
    private static final String[] RATING_CACHE_DIRS = {MDBLIST_CACHE_DIR, "mdblist_ratings_v1"};

    static long mdblistCacheBytes(File cacheDir) {
        long bytes = 0;
        for (String name : RATING_CACHE_DIRS) {
            File[] files = new File(cacheDir, name).listFiles();
            if (files == null) continue;
            for (File file : files) if (file.isFile()) bytes += file.length();
        }
        return bytes;
    }

    static void clearMdblistCache(Context ctx) {
        MDBLIST_MEM_CACHE.clear();
        if (ctx == null) return;
        for (String name : RATING_CACHE_DIRS) {
            try {
                File dir = new File(ctx.getCacheDir(), name);
                File[] files = dir.isDirectory() ? dir.listFiles() : null;
                if (files != null) {
                    for (File f : files) {
                        if (f != null && f.isFile()) f.delete();
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static String readMdblistCache(Context ctx, String cacheKey) {
        long now = System.currentTimeMillis();
        CachedMdblist mem = MDBLIST_MEM_CACHE.get(cacheKey);
        if (mem != null && now - mem.fetchedAtMs < MDBLIST_CACHE_TTL_MS) {
            return mem.rawJson;
        }
        if (ctx == null) return null;
        try {
            File f = new File(new File(ctx.getCacheDir(), MDBLIST_CACHE_DIR), cacheKey + ".json");
            if (!f.isFile()
                    || now - f.lastModified() >= MDBLIST_CACHE_TTL_MS
                    || f.length() > 256 * 1024) {
                return null;
            }
            try (FileInputStream in = new FileInputStream(f)) {
                byte[] data = new byte[(int) f.length()];
                int off = 0;
                while (off < data.length) {
                    int n = in.read(data, off, data.length - off);
                    if (n < 0) break;
                    off += n;
                }
                String txt = new String(data, 0, off, StandardCharsets.UTF_8);
                if (txt.trim().startsWith("{")) {
                    MDBLIST_MEM_CACHE.put(cacheKey, new CachedMdblist(txt, f.lastModified()));
                    return txt;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void writeMdblistCache(Context ctx, String cacheKey, String rawJson) {
        if (rawJson == null || !rawJson.trim().startsWith("{")) return;
        long now = System.currentTimeMillis();
        MDBLIST_MEM_CACHE.put(cacheKey, new CachedMdblist(rawJson, now));
        if (ctx == null) return;
        try {
            File dir = new File(ctx.getCacheDir(), MDBLIST_CACHE_DIR);
            if (!dir.exists()) dir.mkdirs();
            File f = new File(dir, cacheKey + ".json");
            try (FileOutputStream out = new FileOutputStream(f, false)) {
                out.write(rawJson.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
        }
    }

    private static String fetchMdblistBodyOk(String url) {
        try {
            MdblistHttpResponse resp = fetchMdblistHttp(url);
            if (resp.statusCode >= 200
                    && resp.statusCode < 300
                    && resp.body != null
                    && resp.body.trim().startsWith("{")
                    && !resp.body.contains("\"response\":false")) {
                return resp.body;
            }
        } catch (Exception ignored) {
            // Never log URL or exception message that might carry apikey.
        }
        return null;
    }

    interface Lookup {
        String get(String url) throws Exception;
    }

    private static boolean emptySearch(String raw) {
        if (raw == null) return false;
        try {
            JSONObject body = new JSONObject(raw);
            JSONArray search = body.optJSONArray("search");
            return validResponse(body)
                    && search != null
                    && search.length() == 0
                    && (!body.has("total") || body.optInt("total", -1) == 0);
        } catch (Exception malformed) {
            return false;
        }
    }

    // A TMDB number alone is not globally unique: movie and show have separate namespaces.
    // Resolve a title once, then read/cache only a validated, nonempty provider detail response.
    private static String resolveMdblist(
            MainActivity a,
            String key,
            String title,
            Cms.RatingAlias alias,
            String year,
            int id,
            String kind,
            Lookup lookup,
            MultiRating out)
            throws Exception {
        MdblistSearchHit hit = null;
        if (id <= 0) {
            if (TmdbService.compactTitleKey(title).isEmpty()) return null;
            String search =
                    lookup.get(
                            buildMdblistSearchUrl(
                                    "https://api.mdblist.com", key, title, year, kind));
            hit = selectMdblist(search, title, year, kind);
            // A rate limit, ambiguous result, or partial page must never trigger a
            // second guess. A confirmed zero is the only reason to try an alias.
            if (hit == null && alias != null && emptySearch(search)) {
                // Only the page worker waits, and only on cold startup. Reject
                // possible romanized slugs if the local index is unavailable.
                if (a.phonetic == null)
                    a.phoneticReady.await(500, java.util.concurrent.TimeUnit.MILLISECONDS);
                PhoneticSearchIndex index = a.phonetic;
                if (index == null || index.matches(title, alias.name)) return null;
                String second =
                        lookup.get(
                                buildMdblistSearchUrl(
                                        "https://api.mdblist.com", key, alias.name, year, kind));
                hit = selectMdblist(second, alias.name, year, kind);
            }
            if (hit == null) return null;
            id = hit.tmdbId;
            kind = hit.mediaType;
        }
        if (!"movie".equals(kind) && !"show".equals(kind)) return null;
        String imdb = hit == null ? "" : hit.imdbId;
        String raw =
                id > 0
                        ? lookup.get(
                                buildMdblistUrl(
                                        "https://api.mdblist.com", key, id, "show".equals(kind)))
                        : lookup.get(
                                buildMdblistImdbUrl("https://api.mdblist.com", key, imdb, kind));
        if (raw != null && !validDetail(new JSONObject(raw), id, imdb, kind)) return null;
        if (raw != null) parseMdblistResponse(raw, out);
        if (out.mdblistScore == 0 && hit != null && hit.score > 0) {
            // The summary score is absent on the detail response. Do not cache
            // an incomplete payload that would lose this score on the next visit.
            out.mdblistScore = hit.score;
            return null;
        }
        return hasParsedMdblistRating(out) ? raw : null;
    }

    static void lookupMdblistAsync(
            final MainActivity a,
            Cms.Video video,
            JSONObject binding,
            final int tmdbId,
            boolean tv,
            final boolean refreshMissing,
            final Callback<MultiRating> callback) {
        if (a == null || video == null || callback == null) return;
        final MobileWebsiteMetadata profile = TmdbService.website(a);
        if (profile.listKey.isEmpty()) return;
        final int ticket = a.generation;
        final String title, year, kind;
        final Cms.RatingAlias alias;
        if (tmdbId > 0) {
            title = year = "";
            kind = tv ? "show" : "movie";
            alias = null;
        } else {
            TmdbService.SmartDetailQuery query = TmdbService.buildSmartDetailQuery(video);
            String name = query == null ? "" : query.title;
            String date = query == null ? "" : query.year;
            String type = query == null ? "" : query.preferredType;
            if (binding != null) {
                name = binding.optString("title", name);
                date = binding.optString("year", date);
                type = binding.optString("kind", type);
            }
            title = name;
            year = date;
            kind = "movie".equals(type) ? "movie" : "tv".equals(type) ? "show" : "any";
            Cms.RatingAlias hint = video.ratingAlias;
            alias =
                    binding == null
                                    && (profile.list || profile.rotten)
                                    && hint != null
                                    && hint.title.equals(title)
                                    && hint.year.equals(year)
                                    && hint.type.equals(type)
                            ? hint
                            : null;
        }
        final String identity =
                tmdbId > 0
                        ? Integer.toString(tmdbId)
                        : new JSONArray()
                                .put(title)
                                .put(alias == null ? "" : alias.name)
                                .put(year)
                                .toString();
        final String cacheKey =
                TmdbService.providerCacheKey(a, profile, "mdb/" + kind + "/" + identity);
        if (cacheKey.isEmpty()) return;
        Context ctx = a.getApplicationContext();
        a.submitPage(
                () -> {
                    if (ticket != a.generation || TmdbService.website(a) != profile) return;
                    MultiRating r = new MultiRating();
                    String cached = refreshMissing ? null : readMdblistCache(ctx, cacheKey);
                    if (cached != null) {
                        try {
                            JSONObject data = new JSONObject(cached);
                            String type = "any".equals(kind) ? mediaKind(data) : kind;
                            if (validDetail(data, tmdbId, "", type))
                                parseMdblistResponse(cached, r);
                        } catch (Exception malformed) {
                            // A truncated file must fall through to the network.
                        }
                    }
                    if (!hasParsedMdblistRating(r)) {
                        try {
                            String body =
                                    resolveMdblist(
                                            a,
                                            profile.listKey,
                                            title,
                                            alias,
                                            year,
                                            tmdbId,
                                            kind,
                                            url ->
                                                    ticket == a.generation
                                                                    && TmdbService.website(a)
                                                                            == profile
                                                            ? fetchMdblistBodyOk(url)
                                                            : null,
                                            r);
                            if (body != null && TmdbService.website(a) == profile)
                                writeMdblistCache(ctx, cacheKey, body);
                        } catch (Exception ignored) {
                            // Provider exceptions may contain the authenticated URL.
                        }
                    }
                    a.ui.post(
                            () -> {
                                if (!a.isFinishing()
                                        && !a.isDestroyed()
                                        && ticket == a.generation
                                        && TmdbService.website(a) == profile) callback.onResult(r);
                            });
                });
    }

    static void lookupRatingsAsync(
            final MainActivity a,
            final String rawTitle,
            final int tmdbId,
            final boolean isTv,
            final double knownTmdb,
            final double knownDouban,
            final Callback<MultiRating> callback) {
        if (a == null || rawTitle == null || callback == null) return;
        final int ticket = a.generation;
        final String cleanTitle =
                EpisodeNameCleaner.cleanSearchTitle(
                        SeasonParser.parseSeasonMeta(rawTitle).baseTitle);
        a.worker.execute(
                () -> {
                    final MultiRating r = new MultiRating();
                    r.tmdb = knownTmdb;
                    r.douban = knownDouban;

                    // 1. Bangumi subject rating lookup (official public API)
                    try {
                        String bgmUrl =
                                "https://api.bgm.tv/search/subject/"
                                        + URLEncoder.encode(cleanTitle, "UTF-8")
                                        + "?type=2&responseGroup=small&max_results=3";
                        Map<String, String> headers = new HashMap<>();
                        String bgmToken =
                                a.secretsPrefs().getString(Prefs.SECRET_BANGUMI_TOKEN, "").trim();
                        if (!bgmToken.isEmpty()) {
                            headers.put("Authorization", "Bearer " + bgmToken);
                        }
                        String raw = TmdbService.httpGet(bgmUrl, headers);
                        if (raw != null && raw.startsWith("{")) {
                            JSONArray list = new JSONObject(raw).optJSONArray("list");
                            if (list != null && list.length() > 0) {
                                JSONObject first = list.getJSONObject(0);
                                JSONObject ratingObj = first.optJSONObject("rating");
                                if (ratingObj != null) {
                                    r.bangumi = ratingObj.optDouble("score", 0.0);
                                }
                            }
                        }
                    } catch (Exception ignored) {
                    }

                    // 2. MDBList multi-score lookup when user configured SECRET_MDBLIST_API_KEY
                    String mdbKey = mdblistKey(a);
                    if (!mdbKey.isEmpty() && tmdbId > 0) {
                        try {
                            String url =
                                    buildMdblistUrl(
                                            "https://api.mdblist.com", mdbKey, tmdbId, isTv);
                            String raw = fetchMdblistBodyOk(url);
                            if (raw != null
                                    && validDetail(
                                            new JSONObject(raw),
                                            tmdbId,
                                            "",
                                            isTv ? "show" : "movie")) parseMdblistResponse(raw, r);
                        } catch (Exception ignored) {
                            // Never log URL or exception message that might carry apikey.
                        }
                    }

                    a.ui.post(
                            () -> {
                                if (!a.isFinishing() && ticket == a.generation) {
                                    callback.onResult(r);
                                }
                            });
                });
    }

    /**
     * Loads the weekly broadcast & personal watching calendar (Bangumi weekly schedule + optional
     * user Bangumi watching collection + optional Trakt show calendar).
     */
    static void fetchFollowCalendarAsync(
            final MainActivity a, final Callback<List<CalendarEntry>> callback) {
        if (a == null || callback == null) return;
        final int ticket = a.generation;
        a.worker.execute(
                () -> {
                    final List<CalendarEntry> out = new ArrayList<>();
                    Map<Integer, String> watching = new HashMap<>();
                    // 1. User's personal Trakt watching calendar if configured
                    String traktToken =
                            a.secretsPrefs().getString(Prefs.SECRET_TRAKT_TOKEN, "").trim();
                    String traktClient =
                            a.secretsPrefs().getString(Prefs.SECRET_TRAKT_CLIENT_ID, "").trim();
                    if (!traktToken.isEmpty() && !traktClient.isEmpty()) {
                        try {
                            Map<String, String> headers = new HashMap<>();
                            headers.put("Authorization", "Bearer " + traktToken);
                            headers.put("trakt-api-version", "2");
                            headers.put("trakt-api-key", traktClient);
                            String raw =
                                    TmdbService.httpGet(
                                            "https://api.trakt.tv/calendars/my/shows/"
                                                    + weekStart()
                                                    + "/7?extended=full",
                                            headers);
                            if (raw != null && raw.startsWith("[")) {
                                JSONArray arr = new JSONArray(raw);
                                for (int i = 0; i < arr.length(); i++) {
                                    JSONObject row = arr.getJSONObject(i);
                                    JSONObject show = row.optJSONObject("show");
                                    JSONObject ep = row.optJSONObject("episode");
                                    int weekday =
                                            airWeekday(
                                                    row.optString("first_aired"),
                                                    java.util.TimeZone.getDefault());
                                    if (show == null || weekday == 0) continue;
                                    String title = show.optString("title", "");
                                    String sub =
                                            ep == null
                                                    ? ""
                                                    : String.format(
                                                            Locale.US,
                                                            "S%02dE%02d %s",
                                                            ep.optInt("season", 1),
                                                            ep.optInt("number", 1),
                                                            ep.optString("title", ""));
                                    out.add(
                                            new CalendarEntry(
                                                    weekday,
                                                    title,
                                                    sub.trim(),
                                                    "",
                                                    show.optDouble("rating", 0.0),
                                                    "Trakt 追剧"));
                                }
                            }
                        } catch (Exception ignored) {
                        }
                    }

                    // 2. User's Bangumi watching collection if username configured
                    String bgmUser =
                            a.secretsPrefs().getString(Prefs.SECRET_BANGUMI_USERNAME, "").trim();
                    if (!bgmUser.isEmpty()) {
                        try {
                            Map<String, String> headers = new HashMap<>();
                            String bgmToken =
                                    a.secretsPrefs()
                                            .getString(Prefs.SECRET_BANGUMI_TOKEN, "")
                                            .trim();
                            if (!bgmToken.isEmpty()) {
                                headers.put("Authorization", "Bearer " + bgmToken);
                            }
                            String raw =
                                    TmdbService.httpGet(
                                            "https://api.bgm.tv/v0/users/"
                                                    + URLEncoder.encode(bgmUser, "UTF-8")
                                                    + "/collections?subject_type=2&type=3&limit=24",
                                            headers);
                            if (raw != null && raw.startsWith("{")) {
                                JSONArray data = new JSONObject(raw).optJSONArray("data");
                                if (data != null) {
                                    for (int i = 0; i < data.length(); i++) {
                                        JSONObject item = data.getJSONObject(i);
                                        JSONObject subj = item.optJSONObject("subject");
                                        if (subj == null) continue;
                                        int epStatus = item.optInt("ep_status", 0);
                                        int epsTotal = subj.optInt("eps", 0);
                                        String sub =
                                                "已看 "
                                                        + epStatus
                                                        + (epsTotal > 0 ? (" / " + epsTotal) : "")
                                                        + " 话";
                                        watching.put(
                                                subj.optInt("id", item.optInt("subject_id")), sub);
                                    }
                                }
                            }
                        } catch (Exception ignored) {
                        }
                    }

                    // 3. Weekly broadcast schedule from Bangumi /calendar
                    try {
                        String raw =
                                Cms.fetchNonHtml(
                                        "https://api.bgm.tv/calendar",
                                        Collections.singletonMap(
                                                "User-Agent",
                                                "Pilipala9919/MarcoMovie (https://github.com/Pilipala9919/MarcoMovie)"));
                        if (raw != null && raw.startsWith("[")) {
                            JSONArray days = new JSONArray(raw);
                            for (int d = 0; d < days.length(); d++) {
                                JSONObject dayObj = days.getJSONObject(d);
                                JSONObject wk = dayObj.optJSONObject("weekday");
                                int dayId = wk == null ? (d + 1) : wk.optInt("id", d + 1);
                                JSONArray items = dayObj.optJSONArray("items");
                                if (items == null) continue;
                                for (int i = 0; i < items.length(); i++) {
                                    JSONObject it = items.getJSONObject(i);
                                    String cn = it.optString("name_cn", "").trim();
                                    String name =
                                            cn.isEmpty() ? it.optString("name", "").trim() : cn;
                                    if (name.isEmpty()) continue;
                                    JSONObject images = it.optJSONObject("images");
                                    String pic =
                                            images == null
                                                    ? ""
                                                    : images.optString(
                                                            "common",
                                                            images.optString("medium", ""));
                                    JSONObject rating = it.optJSONObject("rating");
                                    double score =
                                            rating == null ? 0.0 : rating.optDouble("score", 0.0);
                                    String progress = watching.get(it.optInt("id"));
                                    out.add(
                                            new CalendarEntry(
                                                    dayId,
                                                    name,
                                                    progress == null ? "每周放送" : progress,
                                                    pic,
                                                    score,
                                                    progress == null ? "每日放送" : "Bangumi 在看"));
                                }
                            }
                        }
                    } catch (Exception e) {
                        AppLog.w("TrackingRating", "calendar fetch failed", e);
                    }

                    a.ui.post(
                            () -> {
                                if (!a.isFinishing() && ticket == a.generation) {
                                    callback.onResult(out);
                                }
                            });
                });
    }

    static int airWeekday(String utc, java.util.TimeZone local) {
        if (utc == null || !utc.matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?Z"))
            return 0;
        java.text.SimpleDateFormat parser =
                new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
        parser.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        parser.setLenient(false);
        try {
            Calendar c = Calendar.getInstance(local);
            c.setTime(parser.parse(utc.substring(0, 19)));
            return (c.get(Calendar.DAY_OF_WEEK) + 5) % 7 + 1;
        } catch (java.text.ParseException e) {
            return 0;
        }
    }

    private static String weekStart() {
        Calendar monday = Calendar.getInstance();
        monday.add(Calendar.DATE, 1 - todayWeekday());
        return new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(monday.getTime());
    }

    static int todayWeekday() {
        int dow = Calendar.getInstance().get(Calendar.DAY_OF_WEEK);
        return dow == Calendar.SUNDAY ? 7 : (dow - 1);
    }
}
