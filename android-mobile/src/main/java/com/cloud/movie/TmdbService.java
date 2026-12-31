package com.cloud.movie;

import android.content.SharedPreferences;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/**
 * User-configured TMDB v3 metadata/artwork client + TheIntroDB automatic intro/outro timestamp
 * lookup. Supports custom API/image reverse proxies and disk caching; zero built-in keys.
 */
final class TmdbService {
    interface Callback<T> {
        void onResult(T value);
    }

    interface RatingProgress {
        void matched(int id, boolean tv, double vote);
    }

    static final class DetailCallback implements Callback<EnrichedMeta> {
        final Callback<EnrichedMeta> done;
        final RatingProgress rating;
        final boolean ratingsOnly;

        DetailCallback(Callback<EnrichedMeta> done, RatingProgress rating) {
            this.done = done;
            this.rating = rating;
            ratingsOnly = false;
        }

        DetailCallback(RatingProgress rating, Runnable complete) {
            this.done = ignored -> complete.run();
            this.rating = rating;
            ratingsOnly = true;
        }

        @Override
        public void onResult(EnrichedMeta meta) {
            done.onResult(meta);
        }
    }

    // Report an unambiguous search hit before waiting for credits, translations or
    // season artwork. A direct TMDB vote supersedes a lower precision MDBList vote.
    private static void matched(
            MainActivity a, Callback<EnrichedMeta> callback, int id, boolean tv, double vote) {
        if (callback instanceof DetailCallback) {
            a.ui.post(() -> ((DetailCallback) callback).rating.matched(id, tv, vote));
        }
    }

    static final class MediaCard {
        final int tmdbId;
        final boolean isTv;
        final String title;
        final String posterUrl;
        final String backdropUrl;
        final String year;
        final double rating;
        final String overview;

        MediaCard(
                int tmdbId,
                boolean isTv,
                String title,
                String posterUrl,
                String backdropUrl,
                String year,
                double rating,
                String overview) {
            this.tmdbId = tmdbId;
            this.isTv = isTv;
            this.title = title;
            this.posterUrl = posterUrl;
            this.backdropUrl = backdropUrl;
            this.year = year;
            this.rating = rating;
            this.overview = overview;
        }
    }

    static final class DiscoveryFeed {
        final List<MediaCard> trending = new ArrayList<>();
        final List<MediaCard> popularMovies = new ArrayList<>();
        final List<MediaCard> popularTv = new ArrayList<>();
        final List<MediaCard> topRated = new ArrayList<>();
    }

    static final class EpisodeStill {
        final int episodeNumber;
        final String name;
        final String overview;
        final String stillUrl;
        final String airDate;
        final int runtimeMinutes;

        EpisodeStill(
                int episodeNumber,
                String name,
                String overview,
                String stillUrl,
                String airDate,
                int runtimeMinutes) {
            this.episodeNumber = episodeNumber;
            this.name = name;
            this.overview = overview;
            this.stillUrl = stillUrl;
            this.airDate = airDate;
            this.runtimeMinutes = runtimeMinutes;
        }
    }

    static final class EnrichedMeta {
        final int tmdbId;
        final boolean isTv;
        final String title;
        final String originalTitle;
        final String originalLanguage;
        final List<String> originCountries;
        final String overview;
        final String posterUrl;
        final String backdropUrl;
        final double voteAverage;
        final String releaseYear;
        final String genres;
        final String castLine;
        final Map<Integer, EpisodeStill> episodes = new HashMap<>();

        EnrichedMeta(
                int tmdbId,
                boolean isTv,
                String title,
                String overview,
                String posterUrl,
                String backdropUrl,
                double voteAverage,
                String releaseYear,
                String genres,
                String castLine) {
            this(
                    tmdbId,
                    isTv,
                    title,
                    "",
                    "",
                    Collections.<String>emptyList(),
                    overview,
                    posterUrl,
                    backdropUrl,
                    voteAverage,
                    releaseYear,
                    genres,
                    castLine);
        }

        EnrichedMeta(
                int tmdbId,
                boolean isTv,
                String title,
                String originalTitle,
                String originalLanguage,
                List<String> originCountries,
                String overview,
                String posterUrl,
                String backdropUrl,
                double voteAverage,
                String releaseYear,
                String genres,
                String castLine) {
            this.tmdbId = tmdbId;
            this.isTv = isTv;
            this.title = title;
            this.originalTitle = originalTitle == null ? "" : originalTitle;
            this.originalLanguage = originalLanguage == null ? "" : originalLanguage;
            this.originCountries =
                    originCountries == null || originCountries.isEmpty()
                            ? Collections.<String>emptyList()
                            : Collections.unmodifiableList(new ArrayList<>(originCountries));
            this.overview = overview;
            this.posterUrl = posterUrl;
            this.backdropUrl = backdropUrl;
            this.voteAverage = voteAverage;
            this.releaseYear = releaseYear;
            this.genres = genres;
            this.castLine = castLine;
        }
    }

    /** One millisecond interval from TheIntroDB ({@code endMs < 0} means open-ended to EOF). */
    static final class TimeRange {
        final long startMs;
        final long endMs;

        TimeRange(long startMs, long endMs) {
            this.startMs = startMs;
            this.endMs = endMs;
        }
    }

    static final class IntroTimestamps {
        final List<TimeRange> intros;
        final List<TimeRange> credits;
        final int introStartSec;
        final int introEndSec;
        final int outroStartSec;

        IntroTimestamps(int introStartSec, int introEndSec, int outroStartSec) {
            List<TimeRange> iList = new ArrayList<>();
            if (introEndSec > Math.max(0, introStartSec)) {
                iList.add(new TimeRange(Math.max(0, introStartSec) * 1000L, introEndSec * 1000L));
            }
            List<TimeRange> cList = new ArrayList<>();
            if (outroStartSec > 0) {
                cList.add(new TimeRange(outroStartSec * 1000L, -1L));
            }
            this.intros = Collections.unmodifiableList(iList);
            this.credits = Collections.unmodifiableList(cList);
            this.introStartSec = introStartSec;
            this.introEndSec = introEndSec;
            this.outroStartSec = outroStartSec;
        }

        IntroTimestamps(List<TimeRange> intros, List<TimeRange> credits) {
            List<TimeRange> cleanIntros =
                    intros == null ? new ArrayList<TimeRange>() : new ArrayList<>(intros);
            List<TimeRange> cleanCredits =
                    credits == null ? new ArrayList<TimeRange>() : new ArrayList<>(credits);
            this.intros = Collections.unmodifiableList(cleanIntros);
            this.credits = Collections.unmodifiableList(cleanCredits);
            if (!this.intros.isEmpty()) {
                TimeRange first = this.intros.get(0);
                this.introStartSec = (int) Math.max(0L, first.startMs / 1000L);
                this.introEndSec = (int) Math.max(0L, first.endMs / 1000L);
            } else {
                this.introStartSec = -1;
                this.introEndSec = -1;
            }
            if (!this.credits.isEmpty()) {
                this.outroStartSec = (int) Math.max(0L, this.credits.get(0).startMs / 1000L);
            } else {
                this.outroStartSec = -1;
            }
        }

        boolean isEmpty() {
            return intros.isEmpty() && credits.isEmpty();
        }
    }

    static final String DEFAULT_API_BASE = "https://api.themoviedb.org/3";
    static final String DEFAULT_IMAGE_BASE = "https://image.tmdb.org/t/p";

    private TmdbService() {}

    static MobileWebsiteMetadata website(MainActivity a) {
        if (a == null || a.privateMode || a.isDestroyed()) return MobileWebsiteMetadata.EMPTY;
        return CloudTvSession.get(a).verifiedMetadata();
    }

    static String providerCacheKey(MainActivity a, MobileWebsiteMetadata profile, String query) {
        CloudTvSession session = CloudTvSession.get(a);
        String owner = session.ownerAt(session.generation());
        if (owner.isEmpty() || profile.revision < 0 || website(a) != profile) return "";
        return sha256(owner + "\n" + profile.revision + "\n" + query);
    }

    static String language(MainActivity a) {
        return website(a).language;
    }

    // Take one snapshot for both credential and destination, including during logout/rotation.
    static final class Endpoint {
        final String key, base, language;

        Endpoint(MainActivity a) {
            this(website(a));
        }

        Endpoint(MobileWebsiteMetadata w) {
            key = w.tmdbKey;
            base = buildApiBase(w.apiProxy);
            language = w.language;
        }
    }

    static boolean isConfigured(MainActivity a) {
        if (a == null || a.isTvDevice()) return false;
        MobileWebsiteMetadata w = website(a);
        return !w.tmdbKey.isEmpty();
    }

    static boolean isAllowedForArtwork(MainActivity a) {
        return a != null && !a.privateMode && isConfigured(a);
    }

    static JSONObject fetchImagesJsonSync(MainActivity a, int tmdbId, boolean isTv) {
        if (!isAllowedForArtwork(a) || tmdbId <= 0) return null;
        try {
            String prefLang = language(a);
            StringBuilder langs = new StringBuilder("zh,zh-CN,zh-TW,zh-HK,cn,en,ja,null");
            if (prefLang != null && !prefLang.trim().isEmpty()) {
                String clean = prefLang.trim();
                String shortIso =
                        clean.contains("-") ? clean.substring(0, clean.indexOf('-')) : clean;
                if (!langs.toString().contains(clean)) {
                    langs.append(',').append(URLEncoder.encode(clean, "UTF-8"));
                }
                if (!shortIso.isEmpty() && !langs.toString().contains(shortIso)) {
                    langs.append(',').append(URLEncoder.encode(shortIso, "UTF-8"));
                }
            }
            String path =
                    (isTv ? "/tv/" : "/movie/")
                            + tmdbId
                            + "/images?include_image_language="
                            + langs;
            return getJson(a, path, 86400_000L);
        } catch (Exception e) {
            AppLog.w("TmdbService", "fetchImagesJsonSync failed", e);
            return null;
        }
    }

    private static final String PUBLIC_WEB_HOST = "www.themoviedb.org";
    private static final int PUBLIC_GALLERY_MAX_HTML_BYTES = 768 * 1024;

    /**
     * Fetches regional language tags ({@code zh-CN}, {@code zh-SG}, {@code zh-TW}, {@code zh-HK})
     * for a title's Chinese logos from TMDB's official public logo gallery.
     *
     * <p>TMDB's v3 {@code /images} API omits {@code iso_3166_1} and returns every Simplified and
     * Traditional Chinese logo as bare {@code "zh"}. This helper recovers the exact regional tag
     * attached to each {@code file_path} so Simplified Chinese ({@code zh-CN}) logos reliably beat
     * Taiwan/HK Traditional variants ({@code zh-TW}/{@code zh-HK}). Cached for 24h in {@code
     * tmdb_cache_v1} (strictly skipped in private mode).
     */
    static JSONArray fetchPublicLogoLocaleMetadataSync(
            MainActivity a, int tmdbId, boolean isTv, String preferredLang) {
        if (!isAllowedForArtwork(a) || tmdbId <= 0) return null;
        String targetRegion = MobileClearLogoAudit.preferredRegionForLanguage(preferredLang);
        if (targetRegion.isEmpty()) targetRegion = "CN";
        String cacheKey =
                "tmdb_publogo_v1_" + (isTv ? "tv" : "movie") + "_" + tmdbId + "_" + targetRegion;
        if (!a.privateMode) {
            String cached = readCache(a, cacheKey, 86400_000L);
            if (cached != null) {
                try {
                    JSONArray arr = new JSONObject(cached).optJSONArray("logos");
                    if (arr != null) return arr;
                } catch (Exception ignored) {
                }
            }
        }
        try {
            JSONArray fetched =
                    fetchPublicLogoLocaleMetadataSync(
                            getTmdbOkHttpClient(), tmdbId, isTv, preferredLang);
            if (fetched != null && fetched.length() > 0 && !a.privateMode) {
                JSONObject wrapper = new JSONObject();
                wrapper.put("logos", fetched);
                writeCache(a, cacheKey, wrapper.toString());
            }
            return fetched;
        } catch (Exception e) {
            AppLog.w("TmdbService", "fetchPublicLogoLocaleMetadataSync failed", e);
            return null;
        }
    }

    /**
     * Pure-JVM testable core for TMDB public gallery logo region resolution. Supports both current
     * {@code li[data-image-kind=title_logo][data-language=zh-CN]} cards and legacy {@code
     * input[data-kind=title_logo][data-region=CN]} cards, plus regional pagination links.
     */
    static JSONArray fetchPublicLogoLocaleMetadataSync(
            okhttp3.OkHttpClient baseClient, int tmdbId, boolean isTv, String preferredLang)
            throws IOException {
        if (baseClient == null || tmdbId <= 0) return null;
        okhttp3.OkHttpClient client =
                baseClient
                        .newBuilder()
                        .followRedirects(false)
                        .followSslRedirects(false)
                        .connectTimeout(3000, TimeUnit.MILLISECONDS)
                        .readTimeout(4000, TimeUnit.MILLISECONDS)
                        .build();
        String mediaPath = (isTv ? "tv/" : "movie/") + tmdbId + "/images/logos";
        okhttp3.HttpUrl baseUrl =
                new okhttp3.HttpUrl.Builder()
                        .scheme("https")
                        .host(PUBLIC_WEB_HOST)
                        .addPathSegments(mediaPath)
                        .addQueryParameter("language", "zh-CN")
                        .addQueryParameter("image_language", "zh")
                        .build();
        String firstHtml = fetchPublicGalleryHtml(client, baseUrl);
        if (firstHtml == null || firstHtml.isEmpty()) return null;
        Document firstDoc = Jsoup.parse(firstHtml);
        Map<String, JSONObject> byPath = new java.util.LinkedHashMap<>();
        collectPublicLogoCards(firstDoc, "", byPath);

        String primaryRegion = MobileClearLogoAudit.preferredRegionForLanguage(preferredLang);
        if (primaryRegion.isEmpty()) primaryRegion = "CN";
        String[] fallbackRegions;
        if ("TW".equals(primaryRegion)) {
            fallbackRegions = new String[] {"TW", "HK"};
        } else if ("HK".equals(primaryRegion)) {
            fallbackRegions = new String[] {"HK", "TW"};
        } else {
            fallbackRegions = new String[] {"CN", "SG"};
        }

        if (!containsLogoForRegion(byPath, primaryRegion)) {
            for (String reg : fallbackRegions) {
                if (firstDoc.selectFirst("a[href*=image_region=" + reg + "]") == null) {
                    continue;
                }
                okhttp3.HttpUrl regUrl =
                        baseUrl.newBuilder().addQueryParameter("image_region", reg).build();
                try {
                    String regHtml = fetchPublicGalleryHtml(client, regUrl);
                    if (regHtml != null && !regHtml.isEmpty()) {
                        collectPublicLogoCards(Jsoup.parse(regHtml), reg, byPath);
                        if (containsLogoForRegion(byPath, reg)) {
                            break;
                        }
                    }
                } catch (IOException ignored) {
                }
            }
        }

        JSONArray out = new JSONArray();
        for (JSONObject entry : byPath.values()) {
            out.put(entry);
        }
        return out;
    }

    static JSONArray parsePublicLogoGalleryHtml(String html, String defaultRegion) {
        JSONArray out = new JSONArray();
        if (html == null || html.isEmpty()) return out;
        Map<String, JSONObject> byPath = new java.util.LinkedHashMap<>();
        collectPublicLogoCards(Jsoup.parse(html), defaultRegion, byPath);
        for (JSONObject entry : byPath.values()) {
            out.put(entry);
        }
        return out;
    }

    private static void collectPublicLogoCards(
            Document doc, String defaultRegion, Map<String, JSONObject> out) {
        if (doc == null || out == null) return;
        Element panel = doc.selectFirst("section.user_images .results");
        org.jsoup.select.Elements cards =
                panel != null
                        ? panel.select("ul.images.logos > li")
                        : doc.select("ul.images.logos > li");
        String safeDefaultReg = MobileClearLogoAudit.safeRegion(defaultRegion);
        for (Element card : cards) {
            if (card == null) continue;
            String rawLang = "";
            String rawRegion = "";
            String rawUrl = "";
            int width = 0;
            int height = 0;

            String imageKind = card.attr("data-image-kind").trim();
            if (!imageKind.isEmpty()) {
                if (!"title_logo".equalsIgnoreCase(imageKind)) continue;
                rawLang = card.attr("data-language");
                rawRegion = card.attr("data-region");
                rawUrl = card.attr("data-image-url");
                if (rawUrl == null || rawUrl.trim().isEmpty()) {
                    Element source = card.selectFirst(".image_content > a.image[href]");
                    if (source != null) rawUrl = source.attr("href");
                }
                width = parsePositiveInt(card.attr("data-image-width"));
                height = parsePositiveInt(card.attr("data-image-height"));
            } else {
                Element legacyTag = card.selectFirst("input[data-kind=title_logo][data-language]");
                if (legacyTag == null) continue;
                rawLang = legacyTag.attr("data-language");
                rawRegion = legacyTag.attr("data-region");
                Element source = card.selectFirst(".image_content > a.image[href]");
                if (source == null) continue;
                rawUrl = source.attr("href");
            }

            String filePath = extractTmdbLogoFilePath(rawUrl);
            if (filePath.isEmpty()) continue;

            String cleanLang = MobileClearLogoAudit.safeIso(rawLang).replace('_', '-');
            String iso639 = cleanLang;
            String iso3166 = MobileClearLogoAudit.safeRegion(rawRegion);
            if (cleanLang.contains("-")) {
                String[] parts = cleanLang.split("-", -1);
                iso639 = parts[0];
                for (int i = 1; i < parts.length; i++) {
                    if ("hans".equals(parts[i]) && iso3166.isEmpty()) {
                        iso3166 = "CN";
                    } else if ("hant".equals(parts[i]) && iso3166.isEmpty()) {
                        iso3166 = "TW";
                    } else if (parts[i].length() == 2 && iso3166.isEmpty()) {
                        iso3166 = MobileClearLogoAudit.safeRegion(parts[i]);
                    }
                }
            }
            if (iso3166.isEmpty() && !safeDefaultReg.isEmpty()) {
                iso3166 = safeDefaultReg;
            }
            if (iso639.isEmpty() && !iso3166.isEmpty()) {
                iso639 = "zh";
            }

            try {
                JSONObject existing = out.get(filePath);
                if (existing != null) {
                    if (existing.optString("iso_3166_1", "").isEmpty() && !iso3166.isEmpty()) {
                        existing.put("iso_3166_1", iso3166);
                    }
                    if (existing.optInt("width", 0) <= 0 && width > 0) {
                        existing.put("width", width);
                    }
                    if (existing.optInt("height", 0) <= 0 && height > 0) {
                        existing.put("height", height);
                    }
                    continue;
                }
                JSONObject item = new JSONObject();
                item.put("file_path", filePath);
                item.put("iso_639_1", iso639);
                if (!iso3166.isEmpty()) {
                    item.put("iso_3166_1", iso3166);
                }
                if (width > 0) item.put("width", width);
                if (height > 0) item.put("height", height);
                out.put(filePath, item);
            } catch (Exception ignored) {
            }
        }
    }

    private static boolean containsLogoForRegion(Map<String, JSONObject> byPath, String region) {
        if (byPath == null || region == null || region.isEmpty()) return false;
        for (JSONObject item : byPath.values()) {
            if (item != null && region.equalsIgnoreCase(item.optString("iso_3166_1", ""))) {
                return true;
            }
        }
        return false;
    }

    static String extractTmdbLogoFilePath(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return "";
        okhttp3.HttpUrl parsed = okhttp3.HttpUrl.parse(rawUrl.trim());
        if (parsed == null || !parsed.isHttps()) return "";
        String host = parsed.host().toLowerCase(Locale.ROOT);
        if (!"image.tmdb.org".equals(host) && !"media.themoviedb.org".equals(host)) {
            return "";
        }
        List<String> segs = parsed.pathSegments();
        if (segs.size() != 4 || !"t".equals(segs.get(0)) || !"p".equals(segs.get(1))) {
            return "";
        }
        String file = segs.get(3);
        if (file == null || file.length() < 5 || file.length() > 128) return "";
        String lower = file.toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".png") && !lower.endsWith(".svg")) return "";
        for (int i = 0; i < file.length(); i++) {
            char c = file.charAt(i);
            boolean ok =
                    (c >= 'a' && c <= 'z')
                            || (c >= 'A' && c <= 'Z')
                            || (c >= '0' && c <= '9')
                            || c == '_'
                            || c == '-'
                            || c == '.';
            if (!ok) return "";
        }
        return "/" + file;
    }

    private static String fetchPublicGalleryHtml(
            okhttp3.OkHttpClient client, okhttp3.HttpUrl startUrl) throws IOException {
        okhttp3.HttpUrl url = startUrl;
        for (int hop = 0; hop < 3; hop++) {
            RequestScope.checkCurrent();
            if (url == null
                    || !url.isHttps()
                    || !PUBLIC_WEB_HOST.equalsIgnoreCase(url.host())
                    || url.port() != 443
                    || !url.username().isEmpty()
                    || !url.password().isEmpty()) {
                throw new IOException("Disallowed TMDB gallery URL");
            }
            okhttp3.Request req =
                    new okhttp3.Request.Builder()
                            .url(url)
                            .header("Accept", "text/html")
                            .header("Accept-Language", "zh-CN,en;q=0.5")
                            .header("User-Agent", Cms.USER_AGENT)
                            .build();
            okhttp3.Call call = client.newCall(req);
            Runnable cancelHook = call::cancel;
            RequestScope.onCancel(cancelHook);
            try (okhttp3.Response resp = call.execute()) {
                if (resp.isRedirect()) {
                    String loc = resp.header("Location");
                    okhttp3.HttpUrl next = loc == null ? null : url.resolve(loc);
                    if (next == null) throw new IOException("Invalid TMDB gallery redirect");
                    url = next;
                    continue;
                }
                if (!resp.isSuccessful()) {
                    throw new IOException("TMDB gallery HTTP " + resp.code());
                }
                okhttp3.ResponseBody body = resp.body();
                if (body == null) return "";
                long contentLen = body.contentLength();
                if (contentLen > PUBLIC_GALLERY_MAX_HTML_BYTES) {
                    throw new IOException("TMDB gallery response too large");
                }
                try (InputStream in = body.byteStream()) {
                    byte[] bytes = readBoundedBytes(in, PUBLIC_GALLERY_MAX_HTML_BYTES);
                    return bytes == null ? "" : new String(bytes, StandardCharsets.UTF_8);
                }
            } finally {
                RequestScope.offCancel(cancelHook);
            }
        }
        throw new IOException("Too many TMDB gallery redirects");
    }

    static JSONObject studioJson(MainActivity a, String path) throws Exception {
        if (!isAllowedForArtwork(a)) return null;
        return getJson(a, path, 86400_000L);
    }

    private static String multiPath(String lang, String title)
            throws java.io.UnsupportedEncodingException {
        return "/search/multi?language="
                + URLEncoder.encode(lang, "UTF-8")
                + "&include_adult=false&query="
                + URLEncoder.encode(title, "UTF-8");
    }

    static JSONObject searchMultiSync(MainActivity a, String query) {
        if (!isAllowedForArtwork(a) || query == null || query.trim().isEmpty()) return null;
        try {
            String lang = language(a);
            String safeLang = (lang == null || lang.trim().isEmpty()) ? "zh-CN" : lang.trim();
            String path = multiPath(safeLang, query.trim());
            return getJson(a, path, 86400_000L);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Normalizes a user-supplied TMDB API or image reverse proxy base URL (parity with TV edition):
     * auto-prepends "https://" when omitted, strips trailing slashes, and rejects invalid
     * schemes or malformed hosts. Returns {@code ""} for blank or invalid inputs.
     */
    static String normalizeProxyBase(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty() || s.length() > MobileWebsiteMetadata.MAX_PROXY_LENGTH) return "";
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= 0x20 || c == 0x7f) return "";
        }
        String lower = s.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            if (s.contains("://")) return "";
            s = "https://" + s;
        }
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        try {
            URI uri = URI.create(s);
            String host = uri.getHost();
            if (host == null || host.trim().isEmpty()) return "";
            return s;
        } catch (Exception ignored) {
            return "";
        }
    }

    /** Returns an error message if a non-blank proxy input is malformed, or {@code null} if valid. */
    static String validateProxyInput(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        return normalizeProxyBase(raw).isEmpty() ? "请输入有效的 http(s) 反代域名或地址" : null;
    }

    static String buildApiBase(String customApiProxy) {
        String proxy = normalizeProxyBase(customApiProxy);
        if (proxy.isEmpty()) return DEFAULT_API_BASE;
        if (proxy.endsWith("/3")) return proxy;
        return proxy + "/3";
    }

    static String buildImageBase(String customImageProxy) {
        String proxy = normalizeProxyBase(customImageProxy);
        if (proxy.isEmpty()) return DEFAULT_IMAGE_BASE;
        if (proxy.endsWith("/t/p") || proxy.contains("/t/p/")) return proxy;
        return proxy + "/t/p";
    }

    static String getApiProxy(MainActivity a) {
        if (a == null) return "";
        MobileWebsiteMetadata w = website(a);
        return normalizeProxyBase(w.apiProxy);
    }

    static String getImageProxy(MainActivity a) {
        if (a == null) return "";
        MobileWebsiteMetadata w = website(a);
        return normalizeProxyBase(w.imageProxy);
    }

    static String apiBase(MainActivity a) {
        return buildApiBase(getApiProxy(a));
    }

    static String imageUrl(MainActivity a, String path, String size) {
        if (path == null || path.isEmpty() || "null".equals(path)) return "";
        String base = buildImageBase(getImageProxy(a));
        String sz = (size == null || size.trim().isEmpty()) ? "w500" : size.trim();
        return base + "/" + sz + (path.startsWith("/") ? path : ("/" + path));
    }

    static String rewriteImageUrl(MainActivity a, String rawUrl) {
        return rewriteImageUrlWithProxy(rawUrl, getImageProxy(a));
    }

    static String rewriteImageUrlWithProxy(String rawUrl, String customImageProxy) {
        if (rawUrl == null || rawUrl.isEmpty()) return "";
        String proxy = normalizeProxyBase(customImageProxy);
        if (proxy.isEmpty()) return rawUrl;
        String lower = rawUrl.toLowerCase(Locale.ROOT);
        final String httpsPrefix = "https://image.tmdb.org/t/p";
        final String httpPrefix = "http://image.tmdb.org/t/p";
        String suffix = null;
        if (lower.startsWith(httpsPrefix)) {
            suffix = rawUrl.substring(httpsPrefix.length());
        } else if (lower.startsWith(httpPrefix)) {
            suffix = rawUrl.substring(httpPrefix.length());
        }
        if (suffix == null) return rawUrl;
        return buildImageBase(proxy) + suffix;
    }

    static String statusSummary(MainActivity a) {
        return website(a).summary();
    }

    static boolean isOfficialTmdbHost(String host) {
        if (host == null) return false;
        String h = host.toLowerCase(Locale.ROOT);
        return "api.themoviedb.org".equals(h) || "image.tmdb.org".equals(h);
    }

    /**
     * Tests connectivity against {@code /configuration} using either the supplied custom API proxy
     * or direct official API with built-in DoH. Returns {@code null} on success, or a clear Chinese
     * diagnostic message on failure.
     */
    static String testConnectivity(String rawApiKey, String rawApiProxy) {
        String apiKey = rawApiKey == null ? "" : rawApiKey.trim();
        if (apiKey.isEmpty()) return "请先填写 TMDB API Key 或 Read Access Token";
        String proxyErr = validateProxyInput(rawApiProxy);
        if (proxyErr != null) return proxyErr;
        try {
            String base = buildApiBase(rawApiProxy);
            Map<String, String> headers = new HashMap<>();
            String fullUrl;
            if (apiKey.length() > 64 || apiKey.startsWith("eyJ")) {
                fullUrl = base + "/configuration";
                headers.put("Authorization", "Bearer " + apiKey);
            } else {
                fullUrl = base + "/configuration?api_key=" + URLEncoder.encode(apiKey, "UTF-8");
            }
            String body = httpGet(fullUrl, headers);
            if (body != null
                    && body.contains("\"images\"")
                    && body.contains("\"secure_base_url\"")) {
                return null;
            }
            return "返回数据异常，请检查反代地址是否正确";
        } catch (Exception e) {
            String msg = e.getMessage();
            if (msg != null && msg.contains("HTTP 401")) {
                return "密钥无效或已过期 (HTTP 401)";
            }
            if (msg != null && msg.contains("HTTP 403")) {
                return "访问被拒绝 (HTTP 403)，请检查反代或密钥权限";
            }
            if (msg != null && msg.contains("HTTP 404")) {
                return "反代路径无效 (HTTP 404)，请确认反代指向 TMDB API";
            }
            if (e instanceof java.net.SocketTimeoutException) {
                return "连接超时，建议配置 TMDB 反代域名";
            }
            if (e instanceof java.net.UnknownHostException) {
                return "无法解析域名，请检查网络或反代地址";
            }
            if (e instanceof javax.net.ssl.SSLException) {
                return "安全连接失败 (TLS/SSL)，请检查反代证书或网络";
            }
            return msg == null || msg.trim().isEmpty() ? "连接失败，请检查网络与反代设置" : ("连接失败：" + msg.trim());
        }
    }

    static void fetchDiscoveryAsync(final MainActivity a, final Callback<DiscoveryFeed> callback) {
        if (!isConfigured(a) || callback == null) return;
        final int ticket = a.generation;
        final String lang = language(a);
        a.worker.execute(
                () -> {
                    try {
                        DiscoveryFeed feed = new DiscoveryFeed();
                        parseCardList(
                                a,
                                getJson(a, "/trending/all/day?language=" + lang, 3600_000L),
                                false,
                                feed.trending);
                        parseCardList(
                                a,
                                getJson(a, "/tv/popular?language=" + lang, 7200_000L),
                                true,
                                feed.popularTv);
                        parseCardList(
                                a,
                                getJson(a, "/movie/popular?language=" + lang, 7200_000L),
                                false,
                                feed.popularMovies);
                        parseCardList(
                                a,
                                getJson(a, "/tv/top_rated?language=" + lang, 14400_000L),
                                true,
                                feed.topRated);
                        a.ui.post(
                                () -> {
                                    if (!a.isFinishing() && ticket == a.generation) {
                                        callback.onResult(feed);
                                    }
                                });
                    } catch (Exception e) {
                        AppLog.w("TmdbService", "fetchDiscoveryAsync failed", e);
                        a.ui.post(
                                () -> {
                                    if (!a.isFinishing() && ticket == a.generation) {
                                        callback.onResult(null);
                                    }
                                });
                    }
                });
    }

    private static final Pattern EXPLICIT_SEASON =
            Pattern.compile(
                    "(?i)^.+(?:第\\s*[一二三四五六七八九十百零两0-9]{1,4}\\s*季|\\b(?:Season\\s*|S)0*[1-9][0-9]?)\\s*[)）\\]】]?$");
    private static final Pattern NUMBERED_EPISODE =
            Pattern.compile("^第\\s*([一二三四五六七八九十百零两0-9]{1,5})\\s*[集话期](?:$|\\W).*");
    private static final Pattern ALT_NUMBERED_EPISODE =
            Pattern.compile("(?i)^(?:S\\d{1,2}\\s*[._ -]?)?EP?\\s*0*([1-9]\\d{0,3})(?:$|\\W).*");
    private static final Pattern BARE_EPISODE_NUMBER = Pattern.compile("^0*([1-9]\\d{0,2})$");
    private static final Pattern EPISODE_NOISE_LABEL =
            Pattern.compile(
                    "(?i).*(预告|花絮|彩蛋|特辑|番外|先导|特别篇|SP\\d*|OVA|PV|TC|TS|HD|BD|4K|1080P|720P).*");
    private static final Pattern TITLE_YEAR =
            Pattern.compile("^(.+?)\\s*[(（]((?:19|20)[0-9]{2})[)）]$");
    private static final Pattern REMARKS_SERIES_HINT =
            Pattern.compile("(?i)(?:更新至|全|共|连载至|第)\\s*\\d+\\s*[集话期]|连载中|更新中");
    private static final int STRICT_SEARCH_MAX_PAGES = 3;

    static final class StrictDetailQuery {
        final String title, type, year;
        final int season;

        StrictDetailQuery(String title, String type, String year, int season) {
            this.title = title;
            this.type = type;
            this.year = year;
            this.season = season;
        }
    }

    static final class SmartDetailQuery {
        final String title;
        final String fallbackTitle;
        final String preferredType;
        final String year;
        final int season;

        SmartDetailQuery(
                String title, String fallbackTitle, String preferredType, String year, int season) {
            this.title = title == null ? "" : title;
            this.fallbackTitle = fallbackTitle == null ? "" : fallbackTitle;
            this.preferredType = preferredType == null ? "" : preferredType;
            this.year = year == null ? "" : year;
            this.season = Math.max(1, season);
        }
    }

    static String classifyCmsTagKind(String rawTag) {
        if (rawTag == null) return "";
        String tag = rawTag.trim().toLowerCase(Locale.ROOT);
        if (tag.isEmpty()) return "";
        if ("movie".equals(tag) || "电影".equals(tag) || "电影片".equals(tag)) return "movie";
        if ("tv".equals(tag)
                || "剧集".equals(tag)
                || "电视剧".equals(tag)
                || "电视节目".equals(tag)
                || "连续剧".equals(tag)) {
            return "tv";
        }
        if (tag.contains("电视剧")
                || tag.contains("剧集")
                || tag.contains("连续剧")
                || tag.contains("短剧")
                || tag.contains("动漫")
                || tag.contains("日漫")
                || tag.contains("国漫")
                || tag.contains("美漫")
                || tag.contains("动画")
                || tag.contains("纪录片")
                || tag.contains("番剧")
                || tag.contains("综艺")
                || tag.endsWith("剧")
                || tag.endsWith("番")) {
            return "tv";
        }
        if (tag.contains("电影") || (tag.endsWith("片") && tag.length() >= 2 && !tag.contains("纪录"))) {
            return "movie";
        }
        return "";
    }

    private static int parseStrictEpisodeNumber(String rawName) {
        if (rawName == null) return -1;
        String label = rawName.trim();
        if (label.isEmpty()) return -1;
        Matcher m1 = NUMBERED_EPISODE.matcher(label);
        if (m1.matches()) {
            int n = SeasonParser.parseChineseNumber(m1.group(1));
            return n > 0 ? n : -1;
        }
        if (EPISODE_NOISE_LABEL.matcher(label).matches()) return -1;
        Matcher m2 = ALT_NUMBERED_EPISODE.matcher(label);
        if (m2.matches()) {
            int n = SeasonParser.parseChineseNumber(m2.group(1));
            return n > 0 ? n : -1;
        }
        Matcher m3 = BARE_EPISODE_NUMBER.matcher(label);
        if (m3.matches()) {
            int n = SeasonParser.parseChineseNumber(m3.group(1));
            return n > 0 ? n : -1;
        }
        return -1;
    }

    static StrictDetailQuery strictDetailQuery(Cms.Video video) {
        if (video == null || video.title == null || video.title.trim().isEmpty()) return null;
        String raw = video.title.trim();
        String year = video.year == null ? "" : video.year.trim();
        if (!year.matches("(?:19|20)[0-9]{2}")) year = "";
        Matcher yearSuffix = TITLE_YEAR.matcher(raw);
        if (yearSuffix.matches()) {
            if (!year.isEmpty() && !year.equals(yearSuffix.group(2))) return null;
            raw = yearSuffix.group(1).trim();
            year = yearSuffix.group(2);
        }
        String tagKind = classifyCmsTagKind(video.tag);
        if (tagKind.isEmpty()) tagKind = video.ratingType;
        boolean movie = "movie".equals(tagKind);
        boolean tv = "tv".equals(tagKind);
        boolean explicitSeason = EXPLICIT_SEASON.matcher(raw).matches();
        Set<Integer> episodeNumbers = new LinkedHashSet<>();
        for (Cms.Line line : video.lines) {
            if (line == null) continue;
            for (Cms.Episode ep : line.episodes) {
                if (ep != null && ep.name != null) {
                    int n = parseStrictEpisodeNumber(ep.name);
                    if (n > 0) episodeNumbers.add(n);
                }
            }
        }
        tv |= explicitSeason || episodeNumbers.size() >= 2;
        if (movie == tv) return null; // Unknown or contradictory kind; use manual search.
        SeasonParser.SeasonMeta season = explicitSeason ? SeasonParser.parseSeasonMeta(raw) : null;
        if (season != null && !season.explicit) return null;
        String title = season == null ? raw : season.baseTitle;
        return new StrictDetailQuery(
                title,
                tv ? "tv" : "movie",
                year,
                season == null ? 1 : Math.max(1, season.seasonNumber));
    }

    private static final Pattern EPISODE_SEASON_HINT =
            Pattern.compile("(?i)(?:^|[^A-Za-z0-9])S0*(\\d{1,2})\\s*E0*\\d{1,4}(?:[^0-9]|$)");
    private static final Pattern TRAILING_MEDIA_NOISE =
            Pattern.compile(
                    "(?i)(?:[\\s·._-]*(?:蓝光原盘|蓝光版?|原盘|高码版?|杜比视界|杜比全景声|臻彩|原画|"
                            + "未删减版?|加长版|导演剪辑版|国语中字|国粤双语|双语字幕|中文字幕|内封字幕|"
                            + "全\\d*集|更新至?\\d+集?))+$");
    private static final Pattern FINAL_SEASON_SUFFIX =
            Pattern.compile(
                    "(?i)(?:[\\s·:：\\-—]*(?:[（(\\[【]\\s*)?(?:最终季|完结篇|Final\\s+Season)(?:\\s*[)）\\]】])?)+$");
    private static final Pattern DELIMITED_YEAR_PATTERN =
            Pattern.compile(
                    "(?:[（(\\[【]\\s*((?:19|20)\\d{2})\\s*[)）\\]】]|\\s+((?:19|20)\\d{2})\\s*$)");

    static String extractDelimitedReleaseYear(String title) {
        if (title == null || title.trim().isEmpty()) return "";
        int maxPlausibleYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR) + 2;
        Matcher m = DELIMITED_YEAR_PATTERN.matcher(title.trim());
        String found = "";
        while (m.find()) {
            String y = m.group(1) != null ? m.group(1) : m.group(2);
            if (y == null) continue;
            try {
                int yi = Integer.parseInt(y);
                if (yi >= 1900 && yi <= maxPlausibleYear) {
                    found = y;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return found;
    }

    static SmartDetailQuery buildSmartDetailQuery(Cms.Video video) {
        if (video == null || video.title == null || video.title.trim().isEmpty()) return null;
        String cleaned = EpisodeNameCleaner.cleanSearchTitle(video.title);
        if (cleaned.isEmpty()) cleaned = video.title.trim();
        for (int pass = 0; pass < 3; pass++) {
            String before = cleaned;
            String strippedNoise = TRAILING_MEDIA_NOISE.matcher(cleaned).replaceAll("").trim();
            if (!strippedNoise.isEmpty()) cleaned = strippedNoise;
            String strippedEd = SeasonParser.stripEditionTagsOnly(cleaned);
            if (!strippedEd.isEmpty()) cleaned = strippedEd;
            if (cleaned.equals(before)) break;
        }
        String year = video.year == null ? "" : video.year.trim();
        if (!year.matches("(?:19|20)[0-9]{2}")) {
            year = extractDelimitedReleaseYear(video.title);
        }
        Matcher yearSuffix = TITLE_YEAR.matcher(cleaned);
        if (yearSuffix.matches()) {
            String candidateYear = yearSuffix.group(2);
            int maxPlausibleYear =
                    java.util.Calendar.getInstance().get(java.util.Calendar.YEAR) + 2;
            try {
                int cy = Integer.parseInt(candidateYear);
                if (year.isEmpty() && cy >= 1900 && cy <= maxPlausibleYear) {
                    year = candidateYear;
                }
            } catch (NumberFormatException ignored) {
            }
            cleaned = yearSuffix.group(1).trim();
        }
        boolean finalSeasonHint = false;
        Matcher finalMatcher = FINAL_SEASON_SUFFIX.matcher(cleaned);
        if (finalMatcher.find()) {
            String strippedFinal = finalMatcher.replaceAll("").trim();
            if (!strippedFinal.isEmpty()) {
                cleaned = strippedFinal;
                finalSeasonHint = true;
            }
        }
        String tagKind = classifyCmsTagKind(video.tag);
        if (tagKind.isEmpty()) tagKind = video.ratingType;
        boolean bareSequelDigit = SeasonParser.isBareSequelDigitMatch(cleaned);
        SeasonParser.SeasonMeta sMeta = SeasonParser.parseSeasonMeta(cleaned);
        boolean validExplicitSeason =
                sMeta.explicit && sMeta.seasonNumber >= 1 && sMeta.seasonNumber <= 99;
        if (sMeta.explicit && sMeta.seasonNumber >= 1900 && sMeta.seasonNumber <= 2100) {
            int maxPlausibleYear =
                    java.util.Calendar.getInstance().get(java.util.Calendar.YEAR) + 2;
            if (sMeta.seasonNumber <= maxPlausibleYear) {
                if (year.isEmpty()) year = String.valueOf(sMeta.seasonNumber);
                if (!sMeta.baseTitle.trim().isEmpty()) cleaned = sMeta.baseTitle.trim();
            }
        }
        Set<Integer> episodeNumbers = new LinkedHashSet<>();
        int maxLineEps = 0;
        int epSeasonDetected = 0;
        for (Cms.Line line : video.lines) {
            if (line == null || line.episodes == null) continue;
            if (line.episodes.size() > maxLineEps) maxLineEps = line.episodes.size();
            for (Cms.Episode ep : line.episodes) {
                if (ep != null && ep.name != null) {
                    int n = parseStrictEpisodeNumber(ep.name);
                    if (n <= 0) {
                        n = EpisodeNameCleaner.extractTrailingEpisodeNumber(ep.name, video.title);
                    }
                    if (n > 0) episodeNumbers.add(n);
                    if ((!validExplicitSeason || bareSequelDigit) && epSeasonDetected == 0) {
                        Matcher sm = EPISODE_SEASON_HINT.matcher(ep.name);
                        if (sm.find()) {
                            try {
                                int sn = Integer.parseInt(sm.group(1));
                                if (sn >= 1 && sn <= 99) epSeasonDetected = sn;
                            } catch (NumberFormatException ignored) {
                            }
                        }
                    }
                }
            }
        }
        boolean remarksSeries =
                video.remarks != null && REMARKS_SERIES_HINT.matcher(video.remarks).find();
        boolean nonSeasonTvEvidence =
                "tv".equals(tagKind)
                        || finalSeasonHint
                        || epSeasonDetected > 0
                        || episodeNumbers.size() >= 2
                        || remarksSeries
                        || maxLineEps >= 4;
        if (bareSequelDigit && ("movie".equals(tagKind) || !nonSeasonTvEvidence)) {
            // Preserve movie sequel numbers (e.g. "流浪地球2", "战狼2", "哪吒2") instead of
            // misclassifying them as TV Season 2.
            validExplicitSeason = false;
        }
        String baseTitle =
                validExplicitSeason && !sMeta.baseTitle.trim().isEmpty()
                        ? sMeta.baseTitle.trim()
                        : cleaned;
        String strippedInnerEdition = SeasonParser.stripEditionTagsOnly(baseTitle);
        if (!strippedInnerEdition.isEmpty()) baseTitle = strippedInnerEdition;
        int season = validExplicitSeason ? sMeta.seasonNumber : 1;
        if (!validExplicitSeason && epSeasonDetected > 1) {
            season = epSeasonDetected;
        }
        boolean likelyTv = nonSeasonTvEvidence || validExplicitSeason;
        String preferredType = likelyTv ? "tv" : ("movie".equals(tagKind) ? "movie" : "");
        String fallbackTitle = "";
        int colonIdx = Math.max(baseTitle.indexOf('：'), baseTitle.indexOf(':'));
        if (colonIdx >= 2) {
            fallbackTitle = baseTitle.substring(0, colonIdx).trim();
        }
        if (baseTitle.isEmpty()) return null;
        return new SmartDetailQuery(baseTitle, fallbackTitle, preferredType, year, season);
    }

    static String compactTitleKey(String raw) {
        if (raw == null) return "";
        return strictTitleKey(raw).replaceAll("[\\s·:：\\-—_（）()【】\\[\\]《》〈〉\"“”'’!！?？,，.。/]+", "");
    }

    /**
     * Pure-JVM high-confidence fallback matcher used when strict multi-search rejects real CMS
     * entries (e.g., Season 2 CMS year != TMDB Season 1 first_air_date, >3 result pages, or noisy
     * CMS title/tag). Never mutates source metadata and rejects low-confidence hits.
     */
    static JSONObject pickSmartDetailHit(
            SmartDetailQuery query, JSONArray results, String forcedMediaType) {
        if (query == null || results == null || results.length() == 0) return null;
        String want = compactTitleKey(query.title);
        if (want.isEmpty()) return null;
        JSONObject hit = null;
        for (int i = 0; i < results.length(); i++) {
            JSONObject item = results.optJSONObject(i);
            if (item == null || item.optInt("id") <= 0) continue;
            String type = item.optString("media_type", forcedMediaType);
            boolean tv = "tv".equals(type);
            if (!tv && !"movie".equals(type)) continue;
            if (!query.preferredType.isEmpty() && !query.preferredType.equals(type)) continue;
            if (!want.equals(compactTitleKey(item.optString(tv ? "name" : "title")))
                    && !want.equals(
                            compactTitleKey(
                                    item.optString(tv ? "original_name" : "original_title"))))
                continue;
            String year =
                    MobileClearLogoAudit.extractFourDigitYear(
                            item.optString(tv ? "first_air_date" : "release_date"));
            if (!query.year.isEmpty() && !query.year.equals(year)) {
                if (year.isEmpty()) return null;
                // Season 2+ may be dated by the season instead of the series premiere.
                if (!tv || query.season <= 1 || year.compareTo(query.year) > 0) continue;
            }
            if (hit != null
                    && (hit.optInt("id") != item.optInt("id")
                            || !type.equals(hit.optString("media_type", forcedMediaType))))
                return null;
            hit = item;
        }
        return hit;
    }

    private static String strictTitleKey(String raw) {
        if (raw == null) return "";
        return Normalizer.normalize(raw, Normalizer.Form.NFKC)
                .replaceAll("\\s+", " ")
                .trim()
                .toLowerCase(Locale.ROOT);
    }

    // Called only over a complete bounded result set. Different IDs are different works,
    // regardless of popularity or result position.
    static JSONObject pickStrictDetailHit(StrictDetailQuery query, JSONArray results) {
        if (query == null || results == null) return null;
        String wantTitle = strictTitleKey(query.title);
        if (wantTitle.isEmpty()) return null;
        boolean tv = "tv".equals(query.type);
        JSONObject hit = null;
        Set<Integer> incomplete = new LinkedHashSet<>();
        for (int i = 0; i < results.length(); i++) {
            JSONObject item = results.optJSONObject(i);
            if (item == null || !query.type.equals(item.optString("media_type"))) continue;
            int id = item.optInt("id");
            if (id <= 0) continue;
            if (!wantTitle.equals(strictTitleKey(item.optString(tv ? "name" : "title")))
                    && !wantTitle.equals(
                            strictTitleKey(
                                    item.optString(tv ? "original_name" : "original_title"))))
                continue;
            if (!query.year.isEmpty()) {
                String date = item.optString(tv ? "first_air_date" : "release_date");
                String year =
                        date.matches("(?:19|20)[0-9]{2}-[0-9]{2}-[0-9]{2}")
                                ? date.substring(0, 4)
                                : "";
                if (year.isEmpty()) {
                    incomplete.add(id);
                    continue;
                }
                if (!query.year.equals(year)) continue;
            }
            if (hit != null && hit.optInt("id") != id) return null;
            hit = item;
        }
        if (hit != null
                && (incomplete.isEmpty()
                        || (incomplete.size() == 1 && incomplete.contains(hit.optInt("id")))))
            return hit;
        return null;
    }

    interface StrictSearchPage {
        JSONObject load(int page) throws Exception;
    }

    static JSONArray fetchStrictSearch(StrictSearchPage load) throws Exception {
        JSONArray all = new JSONArray();
        int pages = 1;
        for (int page = 1; page <= pages; page++) {
            JSONObject response = load.load(page);
            if (response == null) return null;
            if (page == 1) pages = response.optInt("total_pages", -1);
            if (pages < 1
                    || pages > STRICT_SEARCH_MAX_PAGES
                    || response.optInt("total_pages", -1) != pages
                    || response.optInt("page", -1) != page) return null;
            JSONArray batch = response.optJSONArray("results");
            if (batch == null) return null;
            for (int n = 0; n < batch.length(); n++) all.put(batch.opt(n));
        }
        return all;
    }

    /**
     * Detail enrichment for a CMS video: tries strict bounded matching first, then falls back to
     * season-aware dedicated TV/Movie TMDB search so real CMS titles, regional tags, and Season 2+
     * series reliably receive TMDB details and per-episode stills without mutating source data.
     */
    static void enrichDetailAsync(
            MainActivity a, Cms.Video video, Callback<EnrichedMeta> callback) {
        if (a == null || callback == null) return;
        StrictDetailQuery strict = strictDetailQuery(video);
        SmartDetailQuery smart = buildSmartDetailQuery(video);
        int ticket = a.generation;
        TvSearchContext scope = new TvSearchContext(a.config, a.privateMode, a.engineEpoch);
        if (!isAllowedForArtwork(a) || (strict == null && smart == null)) {
            postStrictDetail(a, ticket, scope, callback, null);
            return;
        }
        String rawTitle = video != null && video.title != null ? video.title : "";
        int season = strict != null ? strict.season : (smart != null ? smart.season : 1);
        enrichDetailAsync(a, rawTitle, season, callback, strict, smart, scope);
    }

    /**
     * Enriches a manually bound work (TMDB, Douban, or Bangumi) with TMDB details and per-episode
     * stills so binding a work enhances rather than disables episode still scraping.
     */
    static void enrichDetailByBindingAsync(
            final MainActivity a,
            final JSONObject binding,
            final Cms.Video fallbackVideo,
            final Callback<EnrichedMeta> callback) {
        if (a == null || binding == null || callback == null) return;
        final int ticket = a.generation;
        final TvSearchContext scope = new TvSearchContext(a.config, a.privateMode, a.engineEpoch);
        if (!isAllowedForArtwork(a)) {
            postStrictDetail(a, ticket, scope, callback, null);
            return;
        }
        final String boundKind = binding.optString("kind", "").trim();
        final boolean boundIsTv = !"movie".equals(boundKind);
        final String boundTitle =
                binding.optString(
                        "title",
                        fallbackVideo != null && fallbackVideo.title != null
                                ? fallbackVideo.title
                                : "");
        final String boundYear = binding.optString("year", "").trim();
        final int explicitSeason = binding.optInt("season", 0);
        final SeasonParser.SeasonMeta sMeta =
                SeasonParser.parseSeasonMeta(
                        fallbackVideo != null && fallbackVideo.title != null
                                ? fallbackVideo.title
                                : boundTitle);
        final int targetSeason =
                Math.max(1, explicitSeason > 0 ? explicitSeason : sMeta.seasonNumber);
        final int explicitTmdbId = boundTmdbId(binding);
        if (explicitTmdbId > 0) {
            final MobileWebsiteMetadata profile = website(a);
            final String lang = profile.language;
            a.submitPage(
                    () -> {
                        try {
                            if (a.isFinishing()
                                    || ticket != a.generation
                                    || !scope.matchesSession(a.config, a.privateMode)) {
                                return;
                            }
                            EnrichedMeta meta =
                                    fetchEnrichedMetaSync(
                                            a,
                                            explicitTmdbId,
                                            boundIsTv,
                                            targetSeason,
                                            lang,
                                            null,
                                            profile,
                                            callback);
                            postStrictDetail(a, ticket, scope, callback, meta);
                        } catch (Exception e) {
                            postStrictDetail(a, ticket, scope, callback, null);
                        }
                    });
            return;
        }
        SeasonParser.SeasonMeta boundMeta = SeasonParser.parseSeasonMeta(boundTitle);
        String cleanTitle =
                boundMeta.explicit && !boundMeta.baseTitle.isEmpty()
                        ? boundMeta.baseTitle
                        : EpisodeNameCleaner.cleanSearchTitle(boundTitle);
        if (cleanTitle.isEmpty()) {
            postStrictDetail(a, ticket, scope, callback, null);
            return;
        }
        String prefType = "movie".equals(boundKind) ? "movie" : "tv";
        SmartDetailQuery smart =
                new SmartDetailQuery(cleanTitle, "", prefType, boundYear, targetSeason);
        enrichDetailAsync(a, boundTitle, targetSeason, callback, null, smart, scope);
    }

    // Only explicitly typed provider fields are IDs. A CMS vod_id is site-local.
    static JSONObject ratingBinding(
            Cms.Video target, Cms.Video listing, boolean sameSite, JSONObject manual) {
        if (manual != null || target == null) return manual;
        Cms.Video source = target;
        if (parsePositiveInt(target.tmdbMovieId) == 0
                && parsePositiveInt(target.tmdbSeriesId) == 0
                && sameSite
                && listing != null
                && listing.id != null
                && listing.id.equals(target.id)
                && !Cms.Site.isGenericPlaceholderVodId(listing.id)) source = listing;
        int movie = parsePositiveInt(source.tmdbMovieId);
        int series = parsePositiveInt(source.tmdbSeriesId);
        if ((movie > 0) == (series > 0)) return null;
        try {
            return new JSONObject()
                    .put("provider", "tmdb")
                    .put("id", movie > 0 ? movie : series)
                    .put("kind", movie > 0 ? "movie" : "tv");
        } catch (org.json.JSONException invalid) {
            return null;
        }
    }

    static int boundTmdbId(JSONObject binding) {
        if (binding == null) return 0;
        return "tmdb".equalsIgnoreCase(binding.optString("provider"))
                ? parsePositiveInt(binding.optString("id"))
                : parsePositiveInt(binding.optString("tmdbId"));
    }

    private static int parsePositiveInt(String raw) {
        if (raw == null || raw.trim().isEmpty()) return 0;
        try {
            int n = Integer.parseInt(raw.trim());
            return n > 0 ? n : 0;
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    static JSONObject fetchDetailSync(MainActivity a, int tmdbId, boolean isTv, String lang) {
        if (!isAllowedForArtwork(a) || tmdbId <= 0) return null;
        String safeLang = (lang == null || lang.trim().isEmpty()) ? "zh-CN" : lang.trim();
        try {
            return getJson(
                    a,
                    (isTv ? "/tv/" : "/movie/")
                            + tmdbId
                            + "?language="
                            + URLEncoder.encode(safeLang, "UTF-8")
                            + "&append_to_response=credits",
                    86400_000L);
        } catch (Exception e) {
            AppLog.w("TmdbService", "fetchDetailSync failed", e);
            return null;
        }
    }

    private static final Pattern GENERIC_EPISODE_TITLE =
            Pattern.compile(
                    "(?i)^(?:第\\s*[一二两三四五六七八九十百零〇0-9]+\\s*[集话期]|Episode\\s*\\d+|EP?\\s*0*\\d+|\\d+)$");

    static boolean isGenericEpisodeTitle(String raw) {
        if (raw == null) return true;
        String s = raw.trim();
        return s.isEmpty()
                || "null".equalsIgnoreCase(s)
                || GENERIC_EPISODE_TITLE.matcher(s).matches();
    }

    static String mergeEpisodeTitleText(String current, String fallback) {
        String cur = current == null ? "" : current.trim();
        String fb = fallback == null ? "" : fallback.trim();
        if (!isGenericEpisodeTitle(cur)) return cur;
        if (!isGenericEpisodeTitle(fb)) return fb;
        return !cur.isEmpty() ? cur : fb;
    }

    private static boolean needsEpisodeBackfill(Map<Integer, EpisodeStill> map) {
        if (map == null || map.isEmpty()) return false;
        for (EpisodeStill ep : map.values()) {
            if (ep == null) continue;
            if (ep.stillUrl == null
                    || ep.stillUrl.trim().isEmpty()
                    || ep.overview == null
                    || ep.overview.trim().isEmpty()
                    || isGenericEpisodeTitle(ep.name)) {
                return true;
            }
        }
        return false;
    }

    private static void mergeBackfillEpisodes(
            MainActivity a, Map<Integer, EpisodeStill> out, JSONArray fallbackEps) {
        if (out == null || fallbackEps == null) return;
        for (int i = 0; i < fallbackEps.length(); i++) {
            JSONObject fbObj = fallbackEps.optJSONObject(i);
            if (fbObj == null) continue;
            int epNum = fbObj.optInt("episode_number", i + 1);
            EpisodeStill cur = out.get(epNum);
            String fbStill = imageUrl(a, Cms.optSafeString(fbObj, "still_path", ""), "w300");
            String fbName = Cms.optSafeString(fbObj, "name", "").trim();
            String fbOverview = Cms.optSafeString(fbObj, "overview", "").trim();
            String fbAirDate = Cms.optSafeString(fbObj, "air_date", "").trim();
            int fbRuntime = fbObj.optInt("runtime", 0);
            if (cur == null) {
                out.put(
                        epNum,
                        new EpisodeStill(epNum, fbName, fbOverview, fbStill, fbAirDate, fbRuntime));
            } else {
                String mergedStill =
                        cur.stillUrl != null && !cur.stillUrl.isEmpty() ? cur.stillUrl : fbStill;
                String mergedName = mergeEpisodeTitleText(cur.name, fbName);
                String mergedOverview =
                        cur.overview != null && !cur.overview.isEmpty() ? cur.overview : fbOverview;
                String mergedAirDate =
                        cur.airDate != null && !cur.airDate.isEmpty() ? cur.airDate : fbAirDate;
                int mergedRuntime = cur.runtimeMinutes > 0 ? cur.runtimeMinutes : fbRuntime;
                out.put(
                        epNum,
                        new EpisodeStill(
                                epNum,
                                mergedName,
                                mergedOverview,
                                mergedStill,
                                mergedAirDate,
                                mergedRuntime));
            }
        }
    }

    static Map<Integer, EpisodeStill> fetchSeasonEpisodesSync(
            MainActivity a, int tmdbId, int targetSeason, String lang) {
        return fetchSeasonEpisodesSync(a, tmdbId, targetSeason, lang, website(a));
    }

    private static Map<Integer, EpisodeStill> fetchSeasonEpisodesSync(
            MainActivity a,
            int tmdbId,
            int targetSeason,
            String lang,
            MobileWebsiteMetadata profile) {
        Map<Integer, EpisodeStill> out = new HashMap<>();
        if (!isAllowedForArtwork(a) || tmdbId <= 0) return out;
        String safeLang = (lang == null || lang.trim().isEmpty()) ? "zh-CN" : lang.trim();
        int usedSeason = Math.max(1, targetSeason);
        try {
            JSONObject seasonJson =
                    getJson(
                            a,
                            profile,
                            "/tv/"
                                    + tmdbId
                                    + "/season/"
                                    + usedSeason
                                    + "?language="
                                    + URLEncoder.encode(safeLang, "UTF-8"),
                            86400_000L);
            JSONArray eps = seasonJson == null ? null : seasonJson.optJSONArray("episodes");
            if (eps == null || eps.length() == 0) return out;

            for (int i = 0; i < eps.length(); i++) {
                JSONObject epObj = eps.optJSONObject(i);
                if (epObj == null) continue;
                int epNum = epObj.optInt("episode_number", i + 1);
                String epName = Cms.optSafeString(epObj, "name", "").trim();
                String epOverview = Cms.optSafeString(epObj, "overview", "").trim();
                String stillPath = Cms.optSafeString(epObj, "still_path", "").trim();
                String airDate = Cms.optSafeString(epObj, "air_date", "").trim();
                out.put(
                        epNum,
                        new EpisodeStill(
                                epNum,
                                epName,
                                epOverview,
                                imageUrl(a, stillPath, "w300"),
                                airDate,
                                epObj.optInt("runtime", 0)));
            }
            // Only backfill missing fields (never overwriting non-empty zh-CN text):
            // 1) zh-TW for Chinese works missing Simplified episode overviews/titles;
            // 2) en-US for remaining missing stills, titles, or overviews.
            if (needsEpisodeBackfill(out)
                    && safeLang.toLowerCase(Locale.ROOT).startsWith("zh")
                    && !"zh-TW".equalsIgnoreCase(safeLang)) {
                try {
                    JSONObject twSeason =
                            getJson(
                                    a,
                                    profile,
                                    "/tv/" + tmdbId + "/season/" + usedSeason + "?language=zh-TW",
                                    86400_000L);
                    mergeBackfillEpisodes(
                            a, out, twSeason == null ? null : twSeason.optJSONArray("episodes"));
                } catch (Exception ignored) {
                }
            }
            if (needsEpisodeBackfill(out) && !"en-US".equalsIgnoreCase(safeLang)) {
                try {
                    JSONObject enSeason =
                            getJson(
                                    a,
                                    profile,
                                    "/tv/" + tmdbId + "/season/" + usedSeason + "?language=en-US",
                                    86400_000L);
                    mergeBackfillEpisodes(
                            a, out, enSeason == null ? null : enSeason.optJSONArray("episodes"));
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static EnrichedMeta fetchEnrichedMetaSync(
            MainActivity a,
            int id,
            boolean isTv,
            int targetSeason,
            String lang,
            JSONObject hit,
            MobileWebsiteMetadata profile,
            Callback<EnrichedMeta> callback)
            throws Exception {
        String safeLang = (lang == null || lang.trim().isEmpty()) ? "zh-CN" : lang.trim();
        JSONObject detail =
                getJson(
                        a,
                        profile,
                        (isTv ? "/tv/" : "/movie/")
                                + id
                                + "?language="
                                + URLEncoder.encode(safeLang, "UTF-8")
                                + "&append_to_response=credits",
                        86400_000L);
        if (detail != null && detail.optInt("id", id) != id) {
            return null;
        }
        if (detail == null) detail = hit;
        if (detail == null) return null;

        double vote = vote(detail);
        if (vote <= 0) vote = vote(hit);
        if (vote > 0) matched(a, callback, id, isTv, vote);
        if (callback instanceof DetailCallback && ((DetailCallback) callback).ratingsOnly)
            return null;
        String title =
                detail.optString(
                        isTv ? "name" : "title",
                        hit != null ? hit.optString(isTv ? "name" : "title", "") : "");
        String originalTitle =
                detail.optString(
                        isTv ? "original_name" : "original_title",
                        hit != null
                                ? hit.optString(isTv ? "original_name" : "original_title", "")
                                : "");
        String originalLanguage =
                detail.optString(
                        "original_language",
                        hit != null ? hit.optString("original_language", "") : "");
        List<String> originCountries = extractOriginCountries(detail, hit);
        String overview = detail.optString("overview", "").trim();
        if (overview.isEmpty() && !"en-US".equalsIgnoreCase(safeLang)) {
            try {
                JSONObject enDetail =
                        getJson(
                                a,
                                profile,
                                (isTv ? "/tv/" : "/movie/") + id + "?language=en-US",
                                86400_000L);
                if (enDetail != null) {
                    overview = enDetail.optString("overview", "").trim();
                }
            } catch (Exception ignored) {
            }
        }
        String poster = imageUrl(a, detail.optString("poster_path", ""), "w780");
        String backdrop = imageUrl(a, detail.optString("backdrop_path", ""), "w1280");
        String date = detail.optString(isTv ? "first_air_date" : "release_date", "");
        String year = date.length() >= 4 ? date.substring(0, 4) : "";

        StringBuilder genreSb = new StringBuilder();
        JSONArray genresArr = detail.optJSONArray("genres");
        if (genresArr != null) {
            for (int i = 0; i < Math.min(3, genresArr.length()); i++) {
                String g = genresArr.getJSONObject(i).optString("name", "");
                if (!g.isEmpty()) {
                    if (genreSb.length() > 0) genreSb.append(" · ");
                    genreSb.append(g);
                }
            }
        }

        StringBuilder castSb = new StringBuilder();
        JSONObject credits = detail.optJSONObject("credits");
        JSONArray castArr = credits == null ? null : credits.optJSONArray("cast");
        if (castArr != null) {
            for (int i = 0; i < Math.min(5, castArr.length()); i++) {
                String c = castArr.getJSONObject(i).optString("name", "");
                if (!c.isEmpty()) {
                    if (castSb.length() > 0) castSb.append(" / ");
                    castSb.append(c);
                }
            }
        }

        EnrichedMeta meta =
                new EnrichedMeta(
                        id,
                        isTv,
                        title,
                        originalTitle,
                        originalLanguage,
                        originCountries,
                        overview,
                        poster,
                        backdrop,
                        vote,
                        year,
                        genreSb.toString(),
                        castSb.toString());
        if (isTv) {
            meta.episodes.putAll(fetchSeasonEpisodesSync(a, id, targetSeason, safeLang, profile));
        }
        return meta;
    }

    private static JSONObject searchSmartHitSync(
            MainActivity a, SmartDetailQuery smart, String lang, MobileWebsiteMetadata profile)
            throws Exception {
        if (smart == null || smart.title.isEmpty()) return null;
        String safeLang = (lang == null || lang.trim().isEmpty()) ? "zh-CN" : lang.trim();
        String endpoint =
                "tv".equals(smart.preferredType)
                        ? "/search/tv"
                        : ("movie".equals(smart.preferredType) ? "/search/movie" : "/search/multi");
        String forcedType =
                "tv".equals(smart.preferredType)
                        ? "tv"
                        : ("movie".equals(smart.preferredType) ? "movie" : "");
        String path =
                endpoint
                        + "?language="
                        + URLEncoder.encode(safeLang, "UTF-8")
                        + "&include_adult=false&query="
                        + URLEncoder.encode(smart.title, "UTF-8");
        JSONObject json = getJson(a, profile, path, 86400_000L);
        JSONArray results = json == null ? null : json.optJSONArray("results");
        JSONObject hit = pickSmartDetailHit(smart, results, forcedType);
        if (hit != null) {
            if (!hit.has("media_type") && !forcedType.isEmpty()) {
                hit.put("media_type", forcedType);
            }
            return hit;
        }
        if (!smart.fallbackTitle.isEmpty() && !smart.fallbackTitle.equals(smart.title)) {
            String fbPath =
                    endpoint
                            + "?language="
                            + URLEncoder.encode(safeLang, "UTF-8")
                            + "&include_adult=false&query="
                            + URLEncoder.encode(smart.fallbackTitle, "UTF-8");
            JSONObject fbJson = getJson(a, profile, fbPath, 86400_000L);
            JSONArray fbResults = fbJson == null ? null : fbJson.optJSONArray("results");
            hit = pickSmartDetailHit(smart, fbResults, forcedType);
            if (hit != null) {
                if (!hit.has("media_type") && !forcedType.isEmpty()) {
                    hit.put("media_type", forcedType);
                }
                return hit;
            }
        }
        if (!"/search/multi".equals(endpoint)) {
            JSONObject multiJson =
                    getJson(a, profile, multiPath(safeLang, smart.title), 86400_000L);
            JSONArray multiResults = multiJson == null ? null : multiJson.optJSONArray("results");
            hit = pickSmartDetailHit(smart, multiResults, "");
            if (hit != null) return hit;
        }
        return null;
    }

    private static void postStrictDetail(
            MainActivity a,
            int ticket,
            TvSearchContext scope,
            Callback<EnrichedMeta> callback,
            EnrichedMeta meta) {
        a.ui.post(
                () -> {
                    if (!a.isFinishing()
                            && !a.isDestroyed()
                            && ticket == a.generation
                            && scope.matchesSession(a.config, a.privateMode)) {
                        callback.onResult(meta);
                    }
                });
    }

    static void enrichDetailAsync(
            final MainActivity a,
            final String rawTitle,
            final int seasonNumber,
            final Callback<EnrichedMeta> callback) {
        enrichDetailAsync(a, rawTitle, seasonNumber, callback, null, null, null);
    }

    private static void enrichDetailAsync(
            final MainActivity a,
            final String rawTitle,
            final int seasonNumber,
            final Callback<EnrichedMeta> callback,
            final StrictDetailQuery strict,
            final SmartDetailQuery smart,
            final TvSearchContext scope) {
        if (a == null
                || a.privateMode
                || !isConfigured(a)
                || rawTitle == null
                || callback == null) {
            return;
        }
        final int ticket = a.generation;
        final SeasonParser.SeasonMeta sMeta = SeasonParser.parseSeasonMeta(rawTitle);
        final String query =
                strict != null
                        ? strict.title
                        : (smart != null && !smart.title.isEmpty()
                                ? smart.title
                                : EpisodeNameCleaner.cleanSearchTitle(sMeta.baseTitle));
        if (query.isEmpty()) return;
        int parsedSafeSeason =
                (sMeta.explicit && sMeta.seasonNumber >= 1 && sMeta.seasonNumber <= 99)
                        ? sMeta.seasonNumber
                        : 1;
        final int targetSeason = Math.max(1, seasonNumber > 0 ? seasonNumber : parsedSafeSeason);
        final MobileWebsiteMetadata profile = website(a);
        final String lang = profile.language;
        final String wantYear = extractDelimitedReleaseYear(rawTitle);
        final String wantType = (seasonNumber > 1 || parsedSafeSeason > 1) ? "tv" : "";

        a.submitPage(
                () -> {
                    try {
                        String searchPath = multiPath(lang, query);
                        JSONObject hit = null;
                        JSONArray candidates = null;
                        if (strict != null) {
                            candidates =
                                    fetchStrictSearch(
                                            page -> {
                                                if (a.isFinishing()
                                                        || ticket != a.generation
                                                        || (scope != null
                                                                && !scope.matchesSession(
                                                                        a.config, a.privateMode)))
                                                    return null;
                                                return getJson(
                                                        a,
                                                        profile,
                                                        page == 1
                                                                ? searchPath
                                                                : searchPath + "&page=" + page,
                                                        86400_000L);
                                            });
                            hit = pickStrictDetailHit(strict, candidates);
                        }
                        if (hit == null && smart != null) {
                            if (a.isFinishing()
                                    || ticket != a.generation
                                    || (scope != null
                                            && !scope.matchesSession(a.config, a.privateMode)))
                                return;
                            // A complete multi-search already contains both namespaces.
                            hit =
                                    candidates != null && query.equals(smart.title)
                                            ? pickSmartDetailHit(smart, candidates, "")
                                            : searchSmartHitSync(a, smart, lang, profile);
                        }
                        if (hit == null && strict == null && smart == null) {
                            JSONObject searchJson = getJson(a, profile, searchPath, 86400_000L);
                            JSONArray results =
                                    searchJson == null ? null : searchJson.optJSONArray("results");
                            if (results == null || results.length() == 0) return;
                            int bestScore = Integer.MIN_VALUE;
                            for (int i = 0; i < results.length(); i++) {
                                JSONObject item = results.optJSONObject(i);
                                if (item == null) continue;
                                String mediaType = item.optString("media_type", "");
                                if (!"movie".equals(mediaType) && !"tv".equals(mediaType)) continue;
                                boolean itemIsTv = "tv".equals(mediaType);
                                String candTitle = item.optString(itemIsTv ? "name" : "title", "");
                                String candOrig =
                                        item.optString(
                                                itemIsTv ? "original_name" : "original_title", "");
                                String candDate =
                                        item.optString(
                                                itemIsTv ? "first_air_date" : "release_date", "");
                                String candYear =
                                        MobileClearLogoAudit.extractFourDigitYear(candDate);
                                int score =
                                        MobileClearLogoAudit.scoreTmdbWorkMatch(
                                                query, wantYear, wantType, candTitle, candOrig,
                                                candYear, mediaType);
                                if (score >= 45 && score > bestScore) {
                                    bestScore = score;
                                    hit = item;
                                }
                            }
                        }
                        if (hit == null) {
                            if (scope != null) {
                                postStrictDetail(a, ticket, scope, callback, null);
                            }
                            return;
                        }
                        if (scope != null && !scope.matchesSession(a.config, a.privateMode)) return;

                        boolean isTv = "tv".equals(hit.optString("media_type", "tv"));
                        int id = hit.optInt("id", 0);
                        if (id <= 0) {
                            if (scope != null) {
                                postStrictDetail(a, ticket, scope, callback, null);
                            }
                            return;
                        }
                        matched(a, callback, id, isTv, vote(hit));
                        if (callback instanceof DetailCallback
                                && ((DetailCallback) callback).ratingsOnly
                                && !profile.tmdb) {
                            postStrictDetail(a, ticket, scope, callback, null);
                            return;
                        }
                        final EnrichedMeta meta =
                                fetchEnrichedMetaSync(
                                        a, id, isTv, targetSeason, lang, hit, profile, callback);
                        if (scope != null) {
                            postStrictDetail(a, ticket, scope, callback, meta);
                            return;
                        }
                        if (meta == null) return;
                        a.ui.post(
                                () -> {
                                    if (!a.isFinishing() && ticket == a.generation) {
                                        callback.onResult(meta);
                                    }
                                });
                    } catch (Exception ignored) {
                        // Provider errors may include the authenticated request URI.
                        if (scope != null) postStrictDetail(a, ticket, scope, callback, null);
                    }
                });
    }

    /**
     * Parses TheIntroDB v4 (array-based {@code intro[]}/{@code credits[]} in milliseconds) and
     * legacy v1/v2 single-object responses into normalized millisecond {@link TimeRange} lists.
     *
     * <ul>
     *   <li>{@code intro[]}: {@code start_ms == null} defaults to {@code 0}; {@code end_ms == null}
     *       or {@code end_ms <= start_ms} is skipped (unskippable).
     *   <li>{@code credits[]}: {@code start_ms == null} or {@code <= 0} is skipped; {@code end_ms
     *       == null} means until EOF ({@code -1L}).
     * </ul>
     */
    static IntroTimestamps parseIntroDbResponse(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        try {
            JSONObject obj = new JSONObject(raw);
            String kind = obj.optString("kind", "").trim();
            if (!kind.isEmpty() && !"media".equalsIgnoreCase(kind)) {
                return null;
            }
            List<TimeRange> intros = new ArrayList<>();
            List<TimeRange> credits = new ArrayList<>();

            // Official v4 arrays: intro[], credits[]
            parseRanges(obj.optJSONArray("intro"), true, intros);
            if (intros.isEmpty()) {
                parseSingleRange(obj.optJSONObject("intro"), true, intros);
            }
            parseRanges(obj.optJSONArray("credits"), false, credits);
            if (credits.isEmpty()) {
                parseRanges(obj.optJSONArray("outro"), false, credits);
            }
            if (credits.isEmpty()) {
                parseSingleRange(obj.optJSONObject("credits"), false, credits);
            }
            if (credits.isEmpty()) {
                parseSingleRange(obj.optJSONObject("outro"), false, credits);
            }

            if (intros.isEmpty() && credits.isEmpty()) {
                return null;
            }
            return new IntroTimestamps(intros, credits);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void parseRanges(JSONArray arr, boolean isIntro, List<TimeRange> dest) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            parseSingleRange(arr.optJSONObject(i), isIntro, dest);
        }
    }

    private static void parseSingleRange(JSONObject item, boolean isIntro, List<TimeRange> dest) {
        if (item == null) return;
        long startMs = readTimestampMs(item, "start_ms", "start");
        long endMs = readTimestampMs(item, "end_ms", "end");
        if (isIntro) {
            long effStart = startMs < 0L ? 0L : startMs;
            if (endMs <= effStart) {
                return;
            }
            dest.add(new TimeRange(effStart, endMs));
        } else {
            if (startMs <= 0L) {
                return;
            }
            long effEnd = endMs < 0L ? -1L : endMs;
            if (effEnd >= 0L && effEnd <= startMs) {
                return;
            }
            dest.add(new TimeRange(startMs, effEnd));
        }
    }

    private static long readTimestampMs(JSONObject obj, String msKey, String secKey) {
        if (obj.has(msKey) && !obj.isNull(msKey)) {
            long v = obj.optLong(msKey, -1L);
            return v >= 0L ? v : -1L;
        }
        if (obj.has(secKey) && !obj.isNull(secKey)) {
            double sec = obj.optDouble(secKey, -1.0);
            if (!Double.isNaN(sec) && !Double.isInfinite(sec) && sec >= 0.0) {
                return Math.round(sec * 1000.0);
            }
        }
        return -1L;
    }

    /** Queries TheIntroDB v4 for community intro/credits timestamps using a matched TMDB ID. */
    static void lookupIntroDbAsync(
            final MainActivity a,
            final int tmdbId,
            final boolean isTv,
            final int season,
            final int episode,
            final Callback<IntroTimestamps> callback) {
        if (a == null
                || a.isTvDevice()
                || tmdbId <= 0
                || callback == null
                || !a.mobilePrefs().getBoolean(Prefs.THEINTRODB_AUTO_SKIP, true)) {
            return;
        }
        final int ticket = a.generation;
        a.worker.execute(
                () -> {
                    try {
                        String query =
                                "?tmdb_id="
                                        + tmdbId
                                        + (isTv
                                                ? ("&season="
                                                        + Math.max(1, season)
                                                        + "&episode="
                                                        + Math.max(1, episode))
                                                : "");
                        String v4Url = "https://api.theintrodb.org/v4/media" + query;
                        String cacheKey = "introdb_v4_" + sha256(v4Url);
                        String raw = readCache(a, cacheKey, 7L * 86400_000L);
                        if (raw == null) {
                            try {
                                raw = httpGet(v4Url, Collections.emptyMap());
                            } catch (Exception v4Err) {
                                // Fallback to frozen legacy v2 wrapper if v4 endpoint rejects query
                                try {
                                    raw =
                                            httpGet(
                                                    "https://api.theintrodb.org/v2/media" + query,
                                                    Collections.emptyMap());
                                } catch (Exception ignored) {
                                    raw = null;
                                }
                            }
                            if (raw != null && !raw.isEmpty()) writeCache(a, cacheKey, raw);
                        }
                        final IntroTimestamps ts = parseIntroDbResponse(raw);
                        if (ts != null && !ts.isEmpty()) {
                            a.ui.post(
                                    () -> {
                                        if (!a.isFinishing()
                                                && !a.isDestroyed()
                                                && ticket == a.generation) {
                                            callback.onResult(ts);
                                        }
                                    });
                        }
                    } catch (Exception ignored) {
                    }
                });
    }

    private static void parseCardList(
            MainActivity a, JSONObject json, boolean defaultTv, List<MediaCard> dest) {
        if (json == null) return;
        JSONArray arr = json.optJSONArray("results");
        if (arr == null) return;
        for (int i = 0; i < Math.min(18, arr.length()); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String mt = o.optString("media_type", defaultTv ? "tv" : "movie");
            if (!"tv".equals(mt) && !"movie".equals(mt)) continue;
            boolean tv = "tv".equals(mt);
            String title = o.optString(tv ? "name" : "title", "").trim();
            if (title.isEmpty()) continue;
            String date = o.optString(tv ? "first_air_date" : "release_date", "");
            dest.add(
                    new MediaCard(
                            o.optInt("id", 0),
                            tv,
                            title,
                            imageUrl(a, o.optString("poster_path", ""), "w342"),
                            imageUrl(a, o.optString("backdrop_path", ""), "w780"),
                            date.length() >= 4 ? date.substring(0, 4) : "",
                            o.optDouble("vote_average", 0.0),
                            o.optString("overview", "")));
        }
    }

    private static volatile okhttp3.OkHttpClient tmdbOkClient;

    private static final Map<String, String> ISO_COUNTRY_ZH = buildIsoCountryZhMap();

    private static Map<String, String> buildIsoCountryZhMap() {
        Map<String, String> m = new HashMap<>();
        m.put("CN", "中国大陆");
        m.put("HK", "中国香港");
        m.put("TW", "中国台湾");
        m.put("MO", "中国澳门");
        m.put("US", "美国");
        m.put("GB", "英国");
        m.put("UK", "英国");
        m.put("JP", "日本");
        m.put("KR", "韩国");
        m.put("KP", "朝鲜");
        m.put("FR", "法国");
        m.put("DE", "德国");
        m.put("IT", "意大利");
        m.put("ES", "西班牙");
        m.put("CA", "加拿大");
        m.put("AU", "澳大利亚");
        m.put("NZ", "新西兰");
        m.put("IN", "印度");
        m.put("TH", "泰国");
        m.put("RU", "俄罗斯");
        m.put("SU", "苏联");
        m.put("SE", "瑞典");
        m.put("DK", "丹麦");
        m.put("NO", "挪威");
        m.put("FI", "芬兰");
        m.put("NL", "荷兰");
        m.put("BE", "比利时");
        m.put("CH", "瑞士");
        m.put("AT", "奥地利");
        m.put("IE", "爱尔兰");
        m.put("PL", "波兰");
        m.put("CZ", "捷克");
        m.put("MX", "墨西哥");
        m.put("BR", "巴西");
        m.put("AR", "阿根廷");
        m.put("CO", "哥伦比亚");
        m.put("CL", "智利");
        m.put("SG", "新加坡");
        m.put("MY", "马来西亚");
        m.put("ID", "印度尼西亚");
        m.put("PH", "菲律宾");
        m.put("VN", "越南");
        m.put("TR", "土耳其");
        m.put("IR", "伊朗");
        m.put("IL", "以色列");
        m.put("ZA", "南非");
        m.put("EG", "埃及");
        m.put("UA", "乌克兰");
        m.put("PT", "葡萄牙");
        m.put("GR", "希腊");
        m.put("HU", "匈牙利");
        m.put("RO", "罗马尼亚");
        m.put("IS", "冰岛");
        m.put("SA", "沙特阿拉伯");
        m.put("AE", "阿联酋");
        m.put("NG", "尼日利亚");
        return Collections.unmodifiableMap(m);
    }

    /** Localizes a TMDB ISO 3166-1 alpha-2 country code (e.g. {@code "US"} -&gt; {@code "美国"}). */
    static String localizeCountryCode(String rawCode) {
        if (rawCode == null) return "";
        String clean = rawCode.trim();
        if (clean.isEmpty() || "null".equalsIgnoreCase(clean)) return "";
        String upper = clean.toUpperCase(Locale.ROOT);
        String mapped = ISO_COUNTRY_ZH.get(upper);
        if (mapped != null) return mapped;
        if (upper.length() == 2
                && upper.charAt(0) >= 'A'
                && upper.charAt(0) <= 'Z'
                && upper.charAt(1) >= 'A'
                && upper.charAt(1) <= 'Z') {
            String display = new Locale("", upper).getDisplayCountry(Locale.SIMPLIFIED_CHINESE);
            if (display != null && !display.trim().isEmpty() && !display.equalsIgnoreCase(upper)) {
                return display.trim();
            }
        }
        return clean;
    }

    /** Joins localized country/region names from ISO codes or comma-separated country tokens. */
    static String localizeOriginCountries(List<String> codes, int maxCount) {
        if (codes == null || codes.isEmpty()) return "";
        int limit = Math.max(1, maxCount);
        Set<String> seen = new LinkedHashSet<>();
        StringBuilder sb = new StringBuilder();
        for (String code : codes) {
            String loc = localizeCountryCode(code);
            if (loc.isEmpty() || !seen.add(loc)) continue;
            if (sb.length() > 0) sb.append(" / ");
            sb.append(loc);
            if (seen.size() >= limit) break;
        }
        return sb.toString();
    }

    static String localizeOriginCountryCsv(String csv, int maxCount) {
        if (csv == null || csv.trim().isEmpty()) return "";
        String[] parts = csv.split("[,/，、;；]+");
        List<String> list = new ArrayList<>(parts.length);
        for (String part : parts) {
            if (part != null && !part.trim().isEmpty()) list.add(part.trim());
        }
        return localizeOriginCountries(list, maxCount);
    }

    private static List<String> extractOriginCountries(JSONObject detail, JSONObject fallback) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        collectCountryCodes(detail, out);
        if (out.isEmpty() && fallback != null && fallback != detail) {
            collectCountryCodes(fallback, out);
        }
        return out.isEmpty() ? Collections.<String>emptyList() : new ArrayList<>(out);
    }

    private static void collectCountryCodes(JSONObject obj, Set<String> dest) {
        if (obj == null) return;
        JSONArray origin = obj.optJSONArray("origin_country");
        if (origin != null) {
            for (int i = 0; i < origin.length(); i++) {
                String c = origin.optString(i, "").trim().toUpperCase(Locale.ROOT);
                if (!c.isEmpty() && !"NULL".equals(c)) dest.add(c);
            }
        }
        if (dest.isEmpty()) {
            JSONArray prod = obj.optJSONArray("production_countries");
            if (prod != null) {
                for (int i = 0; i < prod.length(); i++) {
                    JSONObject item = prod.optJSONObject(i);
                    if (item == null) continue;
                    String iso = item.optString("iso_3166_1", "").trim().toUpperCase(Locale.ROOT);
                    if (!iso.isEmpty() && !"NULL".equals(iso)) dest.add(iso);
                }
            }
        }
    }

    private static boolean shouldUseDohForHost(String host) {
        if (host == null || host.isEmpty()) return false;
        String lower = host.toLowerCase(Locale.ROOT);
        return lower.equals("api.themoviedb.org")
                || lower.equals("image.tmdb.org")
                || lower.endsWith(".themoviedb.org")
                || lower.endsWith(".tmdb.org");
    }

    private static okhttp3.OkHttpClient getTmdbOkHttpClient() {
        okhttp3.OkHttpClient existing = tmdbOkClient;
        if (existing != null) return existing;
        synchronized (TmdbService.class) {
            if (tmdbOkClient != null) return tmdbOkClient;
            Cms.ensureApi23RootTrust();
            okhttp3.Dns dohDns =
                    hostname -> {
                        if (shouldUseDohForHost(hostname)) {
                            List<InetAddress> doh = Cms.resolveViaGlobalDoh(hostname);
                            if (doh != null && !doh.isEmpty()) {
                                return doh;
                            }
                        }
                        return okhttp3.Dns.SYSTEM.lookup(hostname);
                    };
            okhttp3.OkHttpClient.Builder b =
                    new okhttp3.OkHttpClient.Builder()
                            .dns(dohDns)
                            .connectTimeout(3500, TimeUnit.MILLISECONDS)
                            .readTimeout(10000, TimeUnit.MILLISECONDS)
                            .writeTimeout(6000, TimeUnit.MILLISECONDS)
                            .followRedirects(true)
                            .followSslRedirects(true)
                            .retryOnConnectionFailure(true)
                            .connectionPool(new okhttp3.ConnectionPool(6, 3, TimeUnit.MINUTES));
            int sdk = 0;
            try {
                sdk = Class.forName("android.os.Build$VERSION").getField("SDK_INT").getInt(null);
            } catch (Throwable ignored) {
            }
            if (sdk >= 14 && sdk < 24) {
                try {
                    SSLSocketFactory compat = Cms.buildCompositeIsrgSocketFactory();
                    if (compat != null) {
                        TrustManagerFactory tmf =
                                TrustManagerFactory.getInstance(
                                        TrustManagerFactory.getDefaultAlgorithm());
                        tmf.init((java.security.KeyStore) null);
                        for (TrustManager tm : tmf.getTrustManagers()) {
                            if (tm instanceof X509TrustManager) {
                                b.sslSocketFactory(compat, (X509TrustManager) tm);
                                break;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            tmdbOkClient = b.build();
            return tmdbOkClient;
        }
    }

    private static JSONObject getJson(MainActivity a, String pathAndQuery, long maxAgeMs)
            throws Exception {
        return getJson(a, website(a), pathAndQuery, maxAgeMs);
    }

    static boolean usableJson(String path, JSONObject data, boolean cached) {
        if (data == null
                || data.length() == 0
                || !data.optBoolean("success", true)
                || data.has("status_code")
                || data.has("error")) return false;
        if (path.startsWith("/search/")) {
            JSONArray results = data.optJSONArray("results");
            return results != null && (!cached || results.length() > 0);
        }
        String route = path.split("\\?", 2)[0];
        if (route.matches("/(movie|tv)/[0-9]+")) {
            int expected = parsePositiveInt(route.substring(route.lastIndexOf('/') + 1));
            if (expected == 0 || data.optInt("id") != expected) return false;
            if (cached && !(vote(data) > 0)) return false;
        }
        return true;
    }

    static double vote(JSONObject data) {
        double v = data == null ? 0 : data.optDouble("vote_average", 0);
        return v > 0 && v <= 10 ? v : 0;
    }

    private static JSONObject getJson(
            MainActivity a, MobileWebsiteMetadata profile, String pathAndQuery, long maxAgeMs)
            throws Exception {
        Endpoint endpoint = new Endpoint(profile);
        if (endpoint.key.isEmpty() || website(a) != profile) return null;

        String key = providerCacheKey(a, profile, endpoint.base + "\n" + pathAndQuery);
        if (key.isEmpty()) return null;
        String cacheKey = "tmdb_" + key;
        // Homepage artwork and the direct watch page may request the same
        // first page concurrently. Share bytes, never mutable JSON objects.
        String raw =
                providerFlights.get(
                        cacheKey,
                        () ->
                                readProviderJson(
                                        a, profile, endpoint, pathAndQuery, maxAgeMs, cacheKey));
        return raw != null && website(a) == profile ? new JSONObject(raw) : null;
    }

    private static final SingleFlight<String> providerFlights = new SingleFlight<>();

    private static String readProviderJson(
            MainActivity a,
            MobileWebsiteMetadata profile,
            Endpoint endpoint,
            String pathAndQuery,
            long maxAgeMs,
            String cacheKey)
            throws Exception {
        String apiKey = endpoint.key;
        String cached = readCache(a, cacheKey, maxAgeMs);
        if (cached != null) {
            try {
                JSONObject data = new JSONObject(cached);
                if (usableJson(pathAndQuery, data, true) && website(a) == profile) return cached;
            } catch (org.json.JSONException malformed) {
                // Never let a truncated previous download suppress the next request.
            }
        }
        if (website(a) != profile) return null;

        String base = endpoint.base;
        Map<String, String> headers = new HashMap<>();
        String fullUrl;
        if (apiKey.length() > 64 || apiKey.startsWith("eyJ")) {
            // TMDB v4 Read Access Bearer Token
            fullUrl = base + pathAndQuery;
            headers.put("Authorization", "Bearer " + apiKey);
        } else {
            String sep = pathAndQuery.contains("?") ? "&" : "?";
            fullUrl = base + pathAndQuery + sep + "api_key=" + URLEncoder.encode(apiKey, "UTF-8");
        }
        String body = httpGet(fullUrl, headers);
        if (body == null || body.isEmpty()) return null;
        JSONObject parsed = new JSONObject(body);
        if (website(a) != profile || !usableJson(pathAndQuery, parsed, false)) return null;
        if (usableJson(pathAndQuery, parsed, true)) writeCache(a, cacheKey, body);
        return body;
    }

    static String httpGet(String urlStr, Map<String, String> headers) throws Exception {
        URL u = new URL(urlStr);
        if (shouldUseDohForHost(u.getHost())) {
            okhttp3.Request.Builder rb =
                    new okhttp3.Request.Builder()
                            .url(u)
                            .header("Accept", "application/json")
                            .header("User-Agent", Cms.USER_AGENT);
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        rb.header(e.getKey(), e.getValue());
                    }
                }
            }
            okhttp3.OkHttpClient client = getTmdbOkHttpClient();
            if (urlStr.contains("api_key=")
                    || (headers != null && headers.containsKey("Authorization")))
                client =
                        client.newBuilder()
                                .followRedirects(false)
                                .followSslRedirects(false)
                                .build();
            okhttp3.Call call = client.newCall(rb.build());
            Runnable cancelHook = call::cancel;
            RequestScope.onCancel(cancelHook);
            try (okhttp3.Response resp = call.execute()) {
                int code = resp.code();
                if (code < 200 || code >= 300) {
                    throw new IOException("HTTP " + code);
                }
                okhttp3.ResponseBody rbBody = resp.body();
                if (rbBody == null) return "";
                byte[] bytes = rbBody.bytes();
                if (bytes.length > 1024 * 1024) {
                    throw new IOException("Response too large");
                }
                return new String(bytes, StandardCharsets.UTF_8);
            } finally {
                RequestScope.offCancel(cancelHook);
            }
        }
        Cms.ensureApi23RootTrust();
        HttpURLConnection conn = ProxyAddress.openHttpConnection(u);
        if (urlStr.contains("api_key=")
                || (headers != null && headers.containsKey("Authorization")))
            conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("User-Agent", Cms.USER_AGENT);
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                conn.setRequestProperty(e.getKey(), e.getValue());
            }
        }
        RequestScope.attach(conn);
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("HTTP " + code);
            }
            try (InputStream in = conn.getInputStream()) {
                return Cms.read(in, 512 * 1024);
            }
        } finally {
            RequestScope.detach(conn);
            conn.disconnect();
        }
    }

    /**
     * Fetches image bytes with TMDB DoH + API 23 TLS support via OkHttp3, or general HTTP(S)
     * redirect & artwork header support for direct CMS/Emby URLs. Returns {@code null} on
     * definitive HTTP 404/410; throws {@link IOException} on transient network/timeout errors.
     */
    static byte[] fetchImageBytesSync(
            MainActivity a, String rawUrl, int connectMs, int readMs, int maxBytes)
            throws IOException {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return null;
        Cms.ImageRequest source = Cms.imageRequest(rawUrl.trim());
        String resolvedUrl;
        try {
            resolvedUrl = Cms.normalizeHttp(source.url);
        } catch (Exception e) {
            throw new IOException("Invalid image URL", e);
        }
        if (resolvedUrl.startsWith("//")) resolvedUrl = "https:" + resolvedUrl;
        if (a != null) resolvedUrl = rewriteImageUrl(a, resolvedUrl);
        if (a != null && resolvedUrl.startsWith("catpaw://")) {
            try {
                resolvedUrl = new com.pilipala.catpaw.CatPawHost(a).resolve(resolvedUrl);
            } catch (Exception e) {
                throw new IOException("catpaw resolve failed", e);
            }
        }
        if (!Cms.isHttp(resolvedUrl)) return null;

        URL initialUrl = new URL(resolvedUrl);
        if (shouldUseDohForHost(initialUrl.getHost())) {
            okhttp3.OkHttpClient client =
                    getTmdbOkHttpClient()
                            .newBuilder()
                            .connectTimeout(connectMs, TimeUnit.MILLISECONDS)
                            .readTimeout(readMs, TimeUnit.MILLISECONDS)
                            .build();
            okhttp3.Request.Builder rb =
                    new okhttp3.Request.Builder()
                            .url(initialUrl)
                            .header("Accept", "image/png,image/webp,image/jpeg,*/*;q=0.8")
                            .header("User-Agent", Cms.USER_AGENT);
            for (Map.Entry<String, String> h : source.headers.entrySet()) {
                if (h.getKey() != null && h.getValue() != null) {
                    rb.header(h.getKey(), h.getValue());
                }
            }
            okhttp3.Call call = client.newCall(rb.build());
            Runnable cancelHook = call::cancel;
            RequestScope.onCancel(cancelHook);
            try (okhttp3.Response resp = call.execute()) {
                int code = resp.code();
                if (code == 404 || code == 410) return null;
                if (code < 200 || code >= 300) {
                    throw new IOException("HTTP " + code);
                }
                okhttp3.ResponseBody body = resp.body();
                if (body == null) return null;
                try (InputStream in = body.byteStream()) {
                    return readBoundedBytes(in, maxBytes);
                }
            } finally {
                RequestScope.offCancel(cancelHook);
            }
        }

        Cms.ensureApi23RootTrust();
        String currentUrl = resolvedUrl;
        for (int hop = 0; hop < 4; hop++) {
            HttpURLConnection conn = null;
            try {
                URL u = new URL(currentUrl);
                conn = ProxyAddress.openHttpConnection(u);
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(connectMs);
                conn.setReadTimeout(readMs);
                conn.setRequestProperty("Accept", "image/png,image/webp,image/jpeg,*/*;q=0.8");
                conn.setRequestProperty("User-Agent", Cms.USER_AGENT);
                for (Map.Entry<String, String> h : source.headers.entrySet()) {
                    if (h.getKey() != null && h.getValue() != null) {
                        conn.setRequestProperty(h.getKey(), h.getValue());
                    }
                }
                String fragment = u.getRef();
                if (a != null && fragment != null && fragment.startsWith("mm-emby=")) {
                    try {
                        MobileEmbyLibrary library =
                                MobileEmbyAccounts.open(
                                        a, "emby://account/" + fragment.substring(8));
                        for (Map.Entry<String, String> h :
                                library.imageHeaders(currentUrl).entrySet()) {
                            conn.setRequestProperty(h.getKey(), h.getValue());
                        }
                    } catch (Throwable ignored) {
                    }
                }
                ImageLoader.applyArtworkHeaders(conn, currentUrl, source.headers);
                RequestScope.attach(conn);
                int code = conn.getResponseCode();
                if (code >= 300 && code < 400 && code != 304) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null || loc.trim().isEmpty()) return null;
                    currentUrl = new URL(u, loc.trim()).toString();
                    continue;
                }
                if (code == 404 || code == 410) return null;
                if (code < 200 || code >= 300) {
                    throw new IOException("HTTP " + code);
                }
                try (InputStream in = conn.getInputStream()) {
                    return readBoundedBytes(in, maxBytes);
                }
            } finally {
                if (conn != null) {
                    RequestScope.detach(conn);
                    conn.disconnect();
                }
            }
        }
        return null;
    }

    static byte[] fetchImageBytesWithDoh(String urlStr, Map<String, String> headers, int maxBytes) {
        try {
            URL url = new URL(urlStr);
            if (!isOfficialTmdbHost(url.getHost())) return null;
            List<InetAddress> dohIps =
                    Cms.selectDohRaceCandidates(Cms.resolveViaGlobalDoh(url.getHost()), 2);
            for (InetAddress ip : dohIps) {
                HttpURLConnection conn = null;
                try {
                    conn = Cms.openConnectionWithOverride(url, ip, false);
                    conn.setConnectTimeout(4500);
                    conn.setReadTimeout(6000);
                    conn.setRequestProperty("User-Agent", Cms.USER_AGENT);
                    if (headers != null) {
                        for (Map.Entry<String, String> e : headers.entrySet()) {
                            conn.setRequestProperty(e.getKey(), e.getValue());
                        }
                    }
                    RequestScope.attach(conn);
                    if (conn.getResponseCode() != 200) continue;
                    try (InputStream in = conn.getInputStream()) {
                        ByteArrayOutputStream out = new ByteArrayOutputStream();
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            RequestScope.checkCurrent();
                            if (out.size() + n > maxBytes) return null;
                            out.write(buf, 0, n);
                        }
                        byte[] bytes = out.toByteArray();
                        if (bytes.length > 128) return bytes;
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (conn != null) {
                        RequestScope.detach(conn);
                        conn.disconnect();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static byte[] readBoundedBytes(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) {
            RequestScope.checkCurrent();
            if (out.size() + n > maxBytes) {
                throw new IOException("Image exceeds max size");
            }
            out.write(buf, 0, n);
        }
        byte[] data = out.toByteArray();
        return data.length > 0 ? data : null;
    }

    private static File cacheDir(MainActivity a) {
        File d = new File(a.getCacheDir(), "tmdb_cache_v1");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static String readCache(MainActivity a, String key, long maxAgeMs) {
        File f = new File(cacheDir(a), key + ".json");
        if (!f.exists() || System.currentTimeMillis() - f.lastModified() > maxAgeMs) return null;
        try (InputStream in = new FileInputStream(f)) {
            return Cms.read(in, 512 * 1024);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void writeCache(MainActivity a, String key, String data) {
        if (a == null || a.privateMode || data == null) return;
        File dir = cacheDir(a);
        File target = new File(dir, key + ".json");
        File tmp = new File(dir, key + "." + Thread.currentThread().getId() + ".tmp");
        try (OutputStream out = new FileOutputStream(tmp)) {
            out.write(data.getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (Exception ignored) {
            try {
                tmp.delete();
            } catch (Throwable ignored2) {
            }
            return;
        }
        if (!tmp.renameTo(target)) {
            try (OutputStream out = new FileOutputStream(target)) {
                out.write(data.getBytes(StandardCharsets.UTF_8));
            } catch (Exception ignored) {
            } finally {
                try {
                    tmp.delete();
                } catch (Throwable ignored2) {
                }
            }
        }
    }

    static long cacheBytes(MainActivity a) {
        File d = new File(a.getCacheDir(), "tmdb_cache_v1");
        File[] files = d.listFiles();
        long sum = 0;
        if (files != null) for (File f : files) sum += f.length();
        return sum;
    }

    static void clearCache(MainActivity a) {
        File d = new File(a.getCacheDir(), "tmdb_cache_v1");
        File[] files = d.listFiles();
        if (files != null) for (File f : files) f.delete();
    }

    private static String sha256(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder(32);
            for (int i = 0; i < 16; i++) {
                sb.append(String.format(Locale.US, "%02x", d[i] & 0xff));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }
}
