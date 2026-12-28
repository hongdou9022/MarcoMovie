package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.text.InputType;
import android.util.LruCache;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tier-1 TMDB v3/v4 artwork & ClearLogo resolver.
 *
 * <p>Stores user-supplied TMDB API key and optional API/image proxy domains in its own {@code
 * tv_tmdb_artwork} SharedPreferences file (keeping {@link Prefs#KEYS} strictly untouched at 46
 * keys, with empty first-run defaults and zero hardcoded secrets). Delegates DNS-over-HTTPS
 * resolution to {@link Cms#resolveViaDoh(String)} and API 23 ISRG Root X1 trust to {@link
 * Cms#ensureApi23RootTrust()}.
 */
final class TvTmdbArtworkClient {
    static final String PREF_FILE = "tv_tmdb_artwork";
    static final String KEY_API_KEY = "tmdb_api_key";
    static final String KEY_API_PROXY = "tmdb_api_proxy";
    static final String KEY_IMAGE_PROXY = "tmdb_image_proxy";

    private static final String DEFAULT_API_BASE = "https://api.themoviedb.org";
    private static final String ALTERNATE_API_BASE = TmdbArtwork.alternateApiOrigin();
    static final String DEFAULT_IMAGE_BASE = "https://image.tmdb.org";
    private static final long CACHE_TTL_MS = 30L * 60L * 1000L;
    private static final long NEGATIVE_TTL_MS = 5L * 60L * 1000L;

    static final class ArtworkResult {
        final String tmdbId;
        final String mediaType;
        final String backdropUrl;
        final String backdropOriginalUrl;
        final String logoUrl;
        final String posterUrl;
        final String posterOriginalUrl;
        final boolean textlessPoster;
        final String localizedWebLogoTitle;
        final boolean simplifiedLogo;
        final boolean chineseLogo;
        final int width;
        final int height;
        final long fetchedAtMs;

        ArtworkResult(
                String tmdbId,
                String mediaType,
                String backdropUrl,
                String backdropOriginalUrl,
                String logoUrl,
                String localizedWebLogoTitle,
                boolean simplifiedLogo,
                int width,
                int height,
                long fetchedAtMs) {
            this(
                    tmdbId,
                    mediaType,
                    backdropUrl,
                    backdropOriginalUrl,
                    logoUrl,
                    "",
                    "",
                    false,
                    localizedWebLogoTitle,
                    simplifiedLogo,
                    simplifiedLogo,
                    width,
                    height,
                    fetchedAtMs);
        }

        ArtworkResult(
                String tmdbId,
                String mediaType,
                String backdropUrl,
                String backdropOriginalUrl,
                String logoUrl,
                String localizedWebLogoTitle,
                boolean simplifiedLogo,
                boolean chineseLogo,
                int width,
                int height,
                long fetchedAtMs) {
            this(
                    tmdbId,
                    mediaType,
                    backdropUrl,
                    backdropOriginalUrl,
                    logoUrl,
                    "",
                    "",
                    false,
                    localizedWebLogoTitle,
                    simplifiedLogo,
                    chineseLogo,
                    width,
                    height,
                    fetchedAtMs);
        }

        ArtworkResult(
                String tmdbId,
                String mediaType,
                String backdropUrl,
                String backdropOriginalUrl,
                String logoUrl,
                String posterUrl,
                String posterOriginalUrl,
                boolean textlessPoster,
                String localizedWebLogoTitle,
                boolean simplifiedLogo,
                boolean chineseLogo,
                int width,
                int height,
                long fetchedAtMs) {
            this.tmdbId = tmdbId == null ? "" : tmdbId;
            this.mediaType = mediaType == null ? "" : mediaType;
            this.backdropUrl = backdropUrl == null ? "" : backdropUrl;
            this.backdropOriginalUrl = backdropOriginalUrl == null ? "" : backdropOriginalUrl;
            this.logoUrl = logoUrl == null ? "" : logoUrl;
            this.posterUrl = posterUrl == null ? "" : posterUrl;
            this.posterOriginalUrl = posterOriginalUrl == null ? "" : posterOriginalUrl;
            this.textlessPoster = textlessPoster;
            this.localizedWebLogoTitle = localizedWebLogoTitle;
            this.simplifiedLogo = simplifiedLogo;
            this.chineseLogo = chineseLogo || simplifiedLogo;
            this.width = width;
            this.height = height;
            this.fetchedAtMs = fetchedAtMs;
        }

        boolean hasBackdrop() {
            return !backdropUrl.isEmpty();
        }

        boolean hasLogo() {
            return !logoUrl.isEmpty();
        }

        boolean hasPoster() {
            return !posterUrl.isEmpty();
        }

        boolean hasAnyArtwork() {
            return hasBackdrop() || hasLogo() || hasPoster();
        }

        ArtworkResult withLogo(String url, boolean simplified) {
            return new ArtworkResult(
                    tmdbId,
                    mediaType,
                    backdropUrl,
                    backdropOriginalUrl,
                    url,
                    posterUrl,
                    posterOriginalUrl,
                    textlessPoster,
                    localizedWebLogoTitle,
                    simplified,
                    simplified,
                    width,
                    height,
                    fetchedAtMs);
        }
    }

    private static final LruCache<String, ArtworkResult> ARTWORK_CACHE = new LruCache<>(128);
    private static final LruCache<ArtworkResult, ArtworkResult> LOCALIZED_LOGOS =
            new LruCache<>(128);
    private static final SingleFlight<ArtworkResult> LOCALE_FLIGHT = new SingleFlight<>();
    private static final ConcurrentHashMap<String, Long> NEGATIVE_CACHE_UNTIL =
            new ConcurrentHashMap<>();
    private static final SingleFlight<FetchOutcome> IN_FLIGHT = new SingleFlight<>();
    private static final ConcurrentHashMap<String, InetAddress> GOOD_HOST_IP =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, InetAddress> LAST_HOST_IP =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Long> BAD_HOST_IP_UNTIL =
            new ConcurrentHashMap<>();
    private static final long BAD_IP_TTL_MS = 10L * 60L * 1000L;
    private static volatile String lastProbeError = "";
    private static volatile okhttp3.OkHttpClient tmdbOkClient;

    static okhttp3.OkHttpClient getTmdbOkHttpClient() {
        okhttp3.OkHttpClient existing = tmdbOkClient;
        if (existing != null) return existing;
        synchronized (TvTmdbArtworkClient.class) {
            if (tmdbOkClient != null) return tmdbOkClient;
            Cms.ensureApi23RootTrust();
            okhttp3.Dns dohDns =
                    hostname -> {
                        if (shouldUseDohForHost(hostname)) {
                            List<InetAddress> doh = Cms.resolveViaDoh(hostname);
                            if (doh != null && !doh.isEmpty()) {
                                List<InetAddress> ordered = new ArrayList<>();
                                Set<String> seen = new LinkedHashSet<>();
                                String lower = hostname.toLowerCase(Locale.ROOT);
                                long now = System.currentTimeMillis();
                                InetAddress good = GOOD_HOST_IP.get(lower);
                                if (good != null
                                        && !isBadIp(lower, good, now)
                                        && seen.add(good.getHostAddress())) {
                                    ordered.add(good);
                                }
                                for (InetAddress ip : doh) {
                                    if (ip != null
                                            && !isBadIp(lower, ip, now)
                                            && seen.add(ip.getHostAddress())) {
                                        ordered.add(ip);
                                    }
                                }
                                if (ordered.isEmpty()) {
                                    ordered.addAll(doh);
                                }
                                return Cms.orderDualStackAddresses(ordered);
                            }
                        }
                        return TvDualStackHttp.dualStackSystemDns().lookup(hostname);
                    };
            java.util.concurrent.ThreadPoolExecutor okExec =
                    new java.util.concurrent.ThreadPoolExecutor(
                            0,
                            8,
                            30L,
                            java.util.concurrent.TimeUnit.SECONDS,
                            new java.util.concurrent.SynchronousQueue<Runnable>(),
                            r -> {
                                Thread t = new Thread(r, "tmdb-okhttp");
                                t.setDaemon(true);
                                return t;
                            });
            okhttp3.Dispatcher dispatcher = new okhttp3.Dispatcher(okExec);
            dispatcher.setMaxRequests(16);
            dispatcher.setMaxRequestsPerHost(8);
            okhttp3.OkHttpClient.Builder b =
                    new okhttp3.OkHttpClient.Builder()
                            .dispatcher(dispatcher)
                            .dns(dohDns)
                            .proxySelector(TvDualStackHttp.dynamicProxySelector())
                            .connectionSpecs(TvDualStackHttp.tlsConnectionSpecs())
                            .connectTimeout(3200, java.util.concurrent.TimeUnit.MILLISECONDS)
                            .readTimeout(4200, java.util.concurrent.TimeUnit.MILLISECONDS)
                            .writeTimeout(3200, java.util.concurrent.TimeUnit.MILLISECONDS)
                            .followRedirects(true)
                            .followSslRedirects(true)
                            .retryOnConnectionFailure(true)
                            .fastFallback(true)
                            .connectionPool(
                                    new okhttp3.ConnectionPool(
                                            6, 3, java.util.concurrent.TimeUnit.MINUTES));
            TvDualStackHttp.applyApi23TrustIfNeeded(b);
            tmdbOkClient = b.build();
            return tmdbOkClient;
        }
    }

    static String getLastProbeError() {
        return lastProbeError == null ? "" : lastProbeError;
    }

    private static final Pattern VALID_TMDB_RASTER_PATH =
            Pattern.compile("/[A-Za-z0-9_-]{1,120}\\.(?i:jpg|jpeg|png|webp)");
    private static final Pattern VALID_TMDB_LOGO_PATH =
            Pattern.compile("/[A-Za-z0-9_-]{1,120}\\.(?i:jpg|jpeg|png|webp|svg)");

    static boolean isValidTmdbImagePath(String fp, boolean allowSvg) {
        if (fp == null || fp.isEmpty()) return false;
        return (allowSvg ? VALID_TMDB_LOGO_PATH : VALID_TMDB_RASTER_PATH).matcher(fp).matches();
    }

    private TvTmdbArtworkClient() {}

    static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
    }

    static String sanitizeApiKey(String raw) {
        if (raw == null) return "";
        String s = raw.replace("\r", "").replace("\n", "").replace("\t", "").trim();
        boolean changed = true;
        while (changed && !s.isEmpty()) {
            changed = false;
            while ((s.startsWith("\"") && s.endsWith("\"") && s.length() >= 2)
                    || (s.startsWith("'") && s.endsWith("'") && s.length() >= 2)) {
                s = s.substring(1, s.length() - 1).trim();
                changed = true;
            }
            if (s.regionMatches(true, 0, "Bearer ", 0, 7)) {
                s = s.substring(7).trim();
                changed = true;
            } else if (s.regionMatches(true, 0, "api_key=", 0, 8)) {
                s = s.substring(8).trim();
                changed = true;
            }
        }
        return s;
    }

    static String getApiKey(Context ctx) {
        if (ctx == null) return "";
        String direct = sanitizeApiKey(prefs(ctx).getString(KEY_API_KEY, ""));
        if (direct.length() >= 16) return direct;
        String legacy = sanitizeApiKey(TmdbArtwork.readStoredCredential(ctx));
        return legacy.length() >= 16 ? legacy : direct;
    }

    static boolean hasValidApiKey(Context ctx) {
        return getApiKey(ctx).length() >= 16;
    }

    static String getApiProxy(Context ctx) {
        if (ctx == null) return "";
        return normalizeProxyBase(prefs(ctx).getString(KEY_API_PROXY, ""));
    }

    static String getImageProxy(Context ctx) {
        if (ctx == null) return "";
        return normalizeProxyBase(prefs(ctx).getString(KEY_IMAGE_PROXY, ""));
    }

    static String getApiBaseUrl(Context ctx) {
        String proxy = getApiProxy(ctx);
        return proxy.isEmpty() ? DEFAULT_API_BASE : proxy;
    }

    static String getImageBaseUrl(Context ctx) {
        String proxy = getImageProxy(ctx);
        return proxy.isEmpty() ? DEFAULT_IMAGE_BASE : proxy;
    }

    static String normalizeProxyBase(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= 0x20 || c == 0x7F) return "";
        }
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://")) {
            s = "http://" + s.substring(7);
        } else if (lower.startsWith("https://")) {
            s = "https://" + s.substring(8);
        } else if (s.contains("://") || s.indexOf('@') >= 0) {
            return "";
        } else {
            int slashIdx = s.indexOf('/');
            String authority = slashIdx >= 0 ? s.substring(0, slashIdx) : s;
            if (!authority.startsWith("[")) {
                int colonIdx = authority.indexOf(':');
                if (colonIdx >= 0) {
                    String hostCand = authority.substring(0, colonIdx).toLowerCase(Locale.ROOT);
                    String portCand = authority.substring(colonIdx + 1);
                    if (hostCand.isEmpty()
                            || "javascript".equals(hostCand)
                            || "vbscript".equals(hostCand)
                            || "data".equals(hostCand)
                            || "mailto".equals(hostCand)
                            || "file".equals(hostCand)
                            || "content".equals(hostCand)
                            || "intent".equals(hostCand)
                            || "about".equals(hostCand)
                            || !portCand.matches("\\d{1,5}")) {
                        return "";
                    }
                    int portNum = Integer.parseInt(portCand);
                    if (portNum <= 0 || portNum > 65535) return "";
                }
            }
            s = "https://" + s;
        }
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        try {
            URL u = new URL(s);
            if (u.getHost() == null || u.getHost().trim().isEmpty()) return "";
            StringBuilder out =
                    new StringBuilder()
                            .append(u.getProtocol().toLowerCase(Locale.ROOT))
                            .append("://")
                            .append(u.getHost().trim());
            if (u.getPort() > 0 && u.getPort() != u.getDefaultPort()) {
                out.append(':').append(u.getPort());
            }
            String path = u.getPath();
            if (path != null && !path.isEmpty() && !"/".equals(path)) {
                while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
                String lowerPath = path.toLowerCase(Locale.ROOT);
                if (lowerPath.endsWith("/3/configuration")) {
                    path = path.substring(0, path.length() - "/3/configuration".length());
                } else if (lowerPath.endsWith("/3")) {
                    path = path.substring(0, path.length() - 2);
                }
                while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
                if (!path.isEmpty() && !"/".equals(path)) {
                    out.append(path);
                }
            }
            return out.toString();
        } catch (Exception ignored) {
            return "";
        }
    }

    static void saveConfig(Context ctx, String apiKey, String apiProxy, String imageProxy) {
        if (ctx == null) return;
        String cleanKey = sanitizeApiKey(apiKey);
        String cleanApiProxy = normalizeProxyBase(apiProxy);
        String cleanImgProxy = normalizeProxyBase(imageProxy);
        prefs(ctx)
                .edit()
                .putString(KEY_API_KEY, cleanKey)
                .putString(KEY_API_PROXY, cleanApiProxy)
                .putString(KEY_IMAGE_PROXY, cleanImgProxy)
                .apply();
        TmdbArtwork.configureBestEffort(ctx, cleanKey);
        clearCache();
    }

    static void clearCache() {
        ARTWORK_CACHE.evictAll();
        LOCALIZED_LOGOS.evictAll();
        NEGATIVE_CACHE_UNTIL.clear();
        GOOD_HOST_IP.clear();
        LAST_HOST_IP.clear();
        BAD_HOST_IP_UNTIL.clear();
        ImmersivePoster.clearBundleCache();
        ImmersivePoster.clearArtworkCaches();
    }

    static String statusSummary(Context ctx) {
        if (ctx == null || !hasValidApiKey(ctx)) {
            return "未配置 Key（可选：配置后直出官方剧照与透明艺术字 ClearLogo，内置 DoH 防污染）";
        }
        String key = getApiKey(ctx);
        String masked =
                key.length() > 8
                        ? key.substring(0, 4) + "****" + key.substring(key.length() - 4)
                        : "已配置";
        String apiProxy = getApiProxy(ctx);
        String imgProxy = getImageProxy(ctx);
        if (!apiProxy.isEmpty() || !imgProxy.isEmpty()) {
            return "已启用（Key: " + masked + " · 已配置反代域名）";
        }
        return "已启用（Key: " + masked + " · 直连 + DoH 防污染）";
    }

    static String rewriteImageUrl(Context ctx, String urlStr) {
        if (urlStr == null || urlStr.trim().isEmpty()) return "";
        String trimmed = urlStr.trim();
        if (ctx == null) return trimmed;
        String proxy = getImageProxy(ctx);
        if (proxy.isEmpty()) return trimmed;
        if (trimmed.startsWith(DEFAULT_IMAGE_BASE + "/")) {
            return proxy + trimmed.substring(DEFAULT_IMAGE_BASE.length());
        }
        return trimmed;
    }

    private static final class ApiJsonResponse {
        final int statusCode;
        final String body;
        final boolean transientFailure;
        final boolean interrupted;

        ApiJsonResponse(int statusCode, String body, boolean transientFailure) {
            this(statusCode, body, transientFailure, false);
        }

        ApiJsonResponse(
                int statusCode, String body, boolean transientFailure, boolean interrupted) {
            this.statusCode = statusCode;
            this.body = body;
            this.transientFailure = transientFailure;
            this.interrupted = interrupted;
        }

        boolean isSuccessJson() {
            return !transientFailure && statusCode >= 200 && statusCode < 300 && body != null;
        }

        boolean isDefinitiveNotFound() {
            return !transientFailure && statusCode == 404;
        }
    }

    private static final class FetchOutcome {
        final ArtworkResult result;
        final boolean definitiveEmpty;
        final boolean interrupted;

        FetchOutcome(ArtworkResult result, boolean definitiveEmpty, boolean interrupted) {
            this.result = result;
            this.definitiveEmpty = definitiveEmpty;
            this.interrupted = interrupted;
        }
    }

    static ArtworkResult resolveArtwork(
            Context ctx, String cleanTitle, String cleanYear, boolean likelyTvSeries) {
        return resolveArtwork(ctx, cleanTitle, cleanYear, likelyTvSeries, null);
    }

    static ArtworkResult resolveArtwork(
            Context ctx,
            String cleanTitle,
            String cleanYear,
            boolean likelyTvSeries,
            List<String> altTitles) {
        if (ctx == null || !hasValidApiKey(ctx)) return null;
        ArtworkResult metadata =
                resolveMetadataWithConfig(
                        getApiKey(ctx),
                        getApiBaseUrl(ctx),
                        getImageBaseUrl(ctx),
                        cleanTitle,
                        cleanYear,
                        likelyTvSeries,
                        altTitles);
        return preferSimplifiedLogo(
                metadata,
                cleanTitle,
                TvPublicLogoGallery::findSimplifiedLogoById,
                TvClearLogoResolver::probeSimplifiedLogo);
    }

    interface SimplifiedLogoProbe {
        String find(String title);
    }

    interface GalleryLogoProbe {
        String find(String mediaType, String tmdbId);
    }

    static ArtworkResult preferSimplifiedLogo(
            ArtworkResult metadata, String displayTitle, SimplifiedLogoProbe probe) {
        return preferSimplifiedLogo(metadata, displayTitle, (kind, id) -> "", probe);
    }

    static ArtworkResult preferSimplifiedLogo(
            ArtworkResult metadata,
            String displayTitle,
            GalleryLogoProbe gallery,
            SimplifiedLogoProbe web) {
        if (metadata == null || metadata.simplifiedLogo) return metadata;
        ArtworkResult cached = LOCALIZED_LOGOS.get(metadata);
        if (cached != null) return cached;
        String query =
                metadata.localizedWebLogoTitle.isEmpty()
                        ? displayTitle
                        : metadata.localizedWebLogoTitle;
        try {
            return LOCALE_FLIGHT.get(
                    metadata.mediaType
                            + "#"
                            + metadata.tmdbId
                            + "#"
                            + query
                            + "#"
                            + metadata.logoUrl,
                    () -> {
                        ArtworkResult done = LOCALIZED_LOGOS.get(metadata);
                        if (done != null) return done;
                        String replacement = gallery.find(metadata.mediaType, metadata.tmdbId);
                        if (isCallerCancelled(RequestScope.current())) return null;
                        boolean galleryUnavailable = replacement == null;
                        if (galleryUnavailable || replacement.isEmpty()) {
                            try {
                                replacement = web.find(query);
                            } catch (RuntimeException unavailable) {
                                replacement = null;
                            }
                        }
                        if (isCallerCancelled(RequestScope.current())) return null;
                        boolean noReplacement = replacement == null || replacement.isEmpty();
                        if (galleryUnavailable && noReplacement) {
                            // If TMDB API already returned a Chinese ClearLogo, keep it usable
                            // while www.themoviedb.org is unreachable (without sealing it in
                            // LOCALIZED_LOGOS so a later recovery can still upgrade to zh-CN).
                            if (metadata.hasLogo() && metadata.chineseLogo) {
                                return metadata;
                            }
                            // A temporary outage cannot make an English or regionless logo the
                            // persisted selection. Keep the backdrop and allow the next lookup.
                            return metadata.hasLogo() ? metadata.withLogo("", false) : metadata;
                        }
                        if (replacement == null) return metadata;
                        ArtworkResult selected =
                                noReplacement ? metadata : metadata.withLogo(replacement, true);
                        LOCALIZED_LOGOS.put(metadata, selected);
                        return selected;
                    });
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception unavailable) {
            return metadata.hasLogo() ? metadata.withLogo("", false) : metadata;
        }
    }

    static ArtworkResult resolveArtworkWithConfig(
            String rawApiKey,
            String rawApiBase,
            String rawImageBase,
            String cleanTitle,
            String cleanYear,
            boolean likelyTvSeries) {
        return resolveArtworkWithConfig(
                rawApiKey, rawApiBase, rawImageBase, cleanTitle, cleanYear, likelyTvSeries, null);
    }

    static ArtworkResult resolveArtworkWithConfig(
            String rawApiKey,
            String rawApiBase,
            String rawImageBase,
            String cleanTitle,
            String cleanYear,
            boolean likelyTvSeries,
            List<String> altTitles) {
        ArtworkResult result =
                resolveMetadataWithConfig(
                        rawApiKey,
                        rawApiBase,
                        rawImageBase,
                        cleanTitle,
                        cleanYear,
                        likelyTvSeries,
                        altTitles);
        return result != null && result.hasAnyArtwork() ? result : null;
    }

    static ArtworkResult resolveMetadataWithConfig(
            String rawApiKey,
            String rawApiBase,
            String rawImageBase,
            String cleanTitle,
            String cleanYear,
            boolean likelyTvSeries,
            List<String> altTitles) {
        final String apiKey = sanitizeApiKey(rawApiKey);
        if (apiKey.length() < 16) return null;
        if (cleanTitle == null || cleanTitle.trim().isEmpty()) return null;
        String cleanApiBase = normalizeProxyBase(rawApiBase);
        final String apiBase = cleanApiBase.isEmpty() ? DEFAULT_API_BASE : cleanApiBase;
        String cleanImageBase = normalizeProxyBase(rawImageBase);
        final String imageBase = cleanImageBase.isEmpty() ? DEFAULT_IMAGE_BASE : cleanImageBase;
        final String title = ImmersivePoster.normalizeTitleForBackdrop(cleanTitle);
        if (title.isEmpty()) return null;
        final String year = ImmersivePoster.extractYearFallback(cleanYear, cleanTitle);
        final List<String> sanitizedAlts = sanitizeAltTitles(title, altTitles);
        final String altSig = sanitizedAlts.isEmpty() ? "" : ("#" + sanitizedAlts.get(0));
        final String cacheKey =
                (title + "#" + year + "#" + (likelyTvSeries ? "tv" : "mv") + altSig)
                        .toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        ArtworkResult cached = ARTWORK_CACHE.get(cacheKey);
        if (isFresh(cached, now)) {
            return cached;
        }
        Long negUntil = NEGATIVE_CACHE_UNTIL.get(cacheKey);
        if (negUntil != null && negUntil > now) {
            return null;
        }
        final RequestScope callerScope = RequestScope.current();
        if (isCallerCancelled(callerScope)) {
            return null;
        }
        try {
            FetchOutcome outcome =
                    executeInFlight(
                            cacheKey,
                            apiBase,
                            imageBase,
                            apiKey,
                            title,
                            year,
                            likelyTvSeries,
                            sanitizedAlts);
            if (outcome != null && outcome.result != null) {
                return outcome.result;
            }
            if (outcome != null && outcome.interrupted && !isCallerCancelled(callerScope)) {
                FetchOutcome retry =
                        executeInFlight(
                                cacheKey,
                                apiBase,
                                imageBase,
                                apiKey,
                                title,
                                year,
                                likelyTvSeries,
                                sanitizedAlts);
                if (retry != null && retry.result != null) {
                    return retry.result;
                }
            }
            return null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static List<String> sanitizeAltTitles(String primaryTitle, List<String> raw) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return out;
        String normPrimary = ImmersivePoster.normalizeForStrictCompare(primaryTitle);
        Set<String> seen = new LinkedHashSet<>();
        if (!normPrimary.isEmpty()) seen.add(normPrimary);
        for (String item : raw) {
            if (item == null) continue;
            String clean = item.trim();
            if (clean.length() < 2 || clean.length() > 96) continue;
            String norm = ImmersivePoster.normalizeForStrictCompare(clean);
            if (norm.length() < 2 || !seen.add(norm)) continue;
            out.add(clean);
            if (out.size() >= 3) break;
        }
        return out;
    }

    static String extractColonPrefix(String title) {
        if (title == null) return "";
        String t = title.trim();
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '：' || c == ':') {
                String prefix = t.substring(0, i).trim();
                return prefix.length() >= 2 ? prefix : "";
            }
        }
        return "";
    }

    private static FetchOutcome executeInFlight(
            String cacheKey,
            String apiBase,
            String imageBase,
            String apiKey,
            String title,
            String year,
            boolean likelyTvSeries,
            List<String> altTitles)
            throws Exception {
        return IN_FLIGHT.get(
                cacheKey,
                () -> {
                    ArtworkResult recheck = ARTWORK_CACHE.get(cacheKey);
                    long cur = System.currentTimeMillis();
                    if (isFresh(recheck, cur)) {
                        return new FetchOutcome(recheck, false, false);
                    }
                    Long neg = NEGATIVE_CACHE_UNTIL.get(cacheKey);
                    if (neg != null && neg > cur) {
                        return new FetchOutcome(null, false, false);
                    }
                    final RequestScope flightScope = RequestScope.current();
                    if (isCallerCancelled(flightScope)) {
                        return new FetchOutcome(null, false, true);
                    }
                    FetchOutcome fetched =
                            fetchArtworkUncached(
                                    apiBase,
                                    imageBase,
                                    apiKey,
                                    title,
                                    year,
                                    likelyTvSeries,
                                    altTitles);
                    if (fetched != null
                            && fetched.result != null
                            && !isCallerCancelled(flightScope)) {
                        ARTWORK_CACHE.put(cacheKey, fetched.result);
                        NEGATIVE_CACHE_UNTIL.remove(cacheKey);
                        return fetched;
                    }
                    if (fetched != null
                            && fetched.definitiveEmpty
                            && !fetched.interrupted
                            && !isCallerCancelled(flightScope)) {
                        if (NEGATIVE_CACHE_UNTIL.size() > 256) NEGATIVE_CACHE_UNTIL.clear();
                        NEGATIVE_CACHE_UNTIL.put(cacheKey, cur + NEGATIVE_TTL_MS);
                    }
                    return fetched != null
                            ? fetched
                            : new FetchOutcome(null, false, isCallerCancelled(flightScope));
                });
    }

    private static boolean isFresh(ArtworkResult result, long now) {
        // A confirmed identity with no API artwork is still usable for the regional gallery.
        return result != null
                && now - result.fetchedAtMs
                        < (result.hasAnyArtwork() ? CACHE_TTL_MS : NEGATIVE_TTL_MS);
    }

    private static boolean isCallerCancelled(RequestScope scope) {
        return Thread.currentThread().isInterrupted() || (scope != null && scope.cancelled);
    }

    private static boolean hasValidTmdbSearchResults(String json) {
        if (json == null) return false;
        String trimmed = json.trim();
        if (!trimmed.startsWith("{")) return false;
        try {
            return new JSONObject(trimmed).optJSONArray("results") != null;
        } catch (JSONException ignored) {
            return false;
        }
    }

    private static boolean hasValidTmdbDetailJson(String json) {
        if (json == null) return false;
        String trimmed = json.trim();
        if (!trimmed.startsWith("{")) return false;
        try {
            JSONObject root = new JSONObject(trimmed);
            return root.has("id") && !root.isNull("id") && root.optJSONObject("images") != null;
        } catch (JSONException ignored) {
            return false;
        }
    }

    private static FetchOutcome fetchArtworkUncached(
            String apiBase,
            String imageBase,
            String apiKey,
            String title,
            String year,
            boolean likelyTvSeries,
            List<String> altTitles) {
        final RequestScope callerScope = RequestScope.current();
        boolean bearer = isBearerToken(apiKey);
        try {
            String searchUrl =
                    apiBase
                            + "/3/search/multi?query="
                            + URLEncoder.encode(title, "UTF-8")
                            + "&language=zh-CN&include_adult=false"
                            + (bearer ? "" : "&api_key=" + URLEncoder.encode(apiKey, "UTF-8"));
            ApiJsonResponse searchRes =
                    httpGetApiJsonDetailed(searchUrl, bearer ? apiKey : "", 2200, 2600);
            if (searchRes.transientFailure) {
                return new FetchOutcome(
                        null, false, searchRes.interrupted || isCallerCancelled(callerScope));
            }
            if (searchRes.isDefinitiveNotFound()) {
                boolean intr = isCallerCancelled(callerScope);
                return new FetchOutcome(null, !intr, intr);
            }
            if (!searchRes.isSuccessJson() || !hasValidTmdbSearchResults(searchRes.body)) {
                return new FetchOutcome(null, false, isCallerCancelled(callerScope));
            }
            String[] best = parseTmdbSearchBest(searchRes.body, title, year, likelyTvSeries);
            if (best == null) {
                // Retry with simplified sequel/season-stripped base title and verified alternative
                // titles (Douban sub_title / English filename). Do NOT blindly chop a movie
                // subtitle at space/colon and score against the truncated franchise prefix
                // (e.g. "哈利波特：魔法石" must not match generic "哈利波特").
                Set<String> altQueries = new LinkedHashSet<>();
                String sequelPrefix = ImmersivePoster.extractSequelPrefixBeforeSubtitle(title);
                if (sequelPrefix != null
                        && !sequelPrefix.isEmpty()
                        && !sequelPrefix.equals(title)) {
                    altQueries.add(sequelPrefix);
                }
                String strippedBase = stripSeasonQualifier(title);
                if (!strippedBase.isEmpty() && !strippedBase.equals(title)) {
                    altQueries.add(strippedBase);
                }
                if (altTitles != null) {
                    for (String altTitle : altTitles) {
                        if (altTitle != null && !altTitle.trim().isEmpty()) {
                            altQueries.add(altTitle.trim());
                        }
                    }
                }
                int triedAlts = 0;
                for (String alt : altQueries) {
                    if (triedAlts >= 4) break;
                    triedAlts++;
                    if (isCallerCancelled(callerScope)) {
                        return new FetchOutcome(null, false, true);
                    }
                    String altUrl =
                            apiBase
                                    + "/3/search/multi?query="
                                    + URLEncoder.encode(alt, "UTF-8")
                                    + "&language=zh-CN&include_adult=false"
                                    + (bearer
                                            ? ""
                                            : "&api_key=" + URLEncoder.encode(apiKey, "UTF-8"));
                    ApiJsonResponse altRes =
                            httpGetApiJsonDetailed(altUrl, bearer ? apiKey : "", 1800, 2200);
                    if (altRes.transientFailure) {
                        return new FetchOutcome(
                                null, false, altRes.interrupted || isCallerCancelled(callerScope));
                    }
                    if (!altRes.isDefinitiveNotFound()) {
                        if (!altRes.isSuccessJson() || !hasValidTmdbSearchResults(altRes.body)) {
                            return new FetchOutcome(null, false, isCallerCancelled(callerScope));
                        }
                        best = parseTmdbSearchBest(altRes.body, title, year, likelyTvSeries);
                        if (best == null) {
                            best = parseTmdbSearchBest(altRes.body, alt, year, likelyTvSeries);
                        }
                        if (best != null) break;
                    }
                }
            }
            if (best == null) {
                boolean intr = isCallerCancelled(callerScope);
                return new FetchOutcome(null, !intr, intr);
            }
            String mediaType = best[0];
            String tmdbId = best[1];
            String detailUrl =
                    apiBase
                            + "/3/"
                            + mediaType
                            + "/"
                            + tmdbId
                            // The detail language also filters appended images. Prioritize null/xx
                            // textless posters & backdrops first, plus Chinese and English artwork.
                            + "?language=zh-CN&append_to_response=images,translations"
                            + "&include_image_language=zh,en,null,cn"
                            + (best[3].isEmpty() ? "" : "," + best[3])
                            + ",xx"
                            + (bearer ? "" : "&api_key=" + URLEncoder.encode(apiKey, "UTF-8"));
            ApiJsonResponse detailRes =
                    httpGetApiJsonDetailed(detailUrl, bearer ? apiKey : "", 2800, 3600);
            if (detailRes.transientFailure) {
                return new FetchOutcome(
                        null, false, detailRes.interrupted || isCallerCancelled(callerScope));
            }
            if (detailRes.isDefinitiveNotFound()) {
                boolean intr = isCallerCancelled(callerScope);
                return new FetchOutcome(null, !intr, intr);
            }
            if (!detailRes.isSuccessJson() || !hasValidTmdbDetailJson(detailRes.body)) {
                return new FetchOutcome(null, false, isCallerCancelled(callerScope));
            }
            ArtworkResult parsed =
                    parseTmdbDetailsJson(
                            tmdbId, mediaType, detailRes.body, imageBase, title, best[2]);
            boolean intr = isCallerCancelled(callerScope);
            return new FetchOutcome(intr ? null : parsed, false, intr);
        } catch (Exception e) {
            boolean intr =
                    isCallerCancelled(callerScope)
                            || (e instanceof java.io.InterruptedIOException
                                    && !(e instanceof java.net.SocketTimeoutException));
            return new FetchOutcome(null, false, intr);
        }
    }

    static boolean isBearerToken(String apiKey) {
        return apiKey != null && apiKey.length() > 40 && apiKey.contains(".");
    }

    private static final Pattern CN_SEASON_QUALIFIER =
            Pattern.compile("[\\s·:：\\-—]*第\\s*[一二三四五六七八九十百零〇\\d]+\\s*[季部]");
    private static final Pattern EN_SEASON_QUALIFIER =
            Pattern.compile("(?i)[\\s·:：\\-—]*(?:\\bSeason\\s*\\d+\\b|\\bS0?\\d{1,2}\\b)");
    private static final Pattern CN_SEQUEL_SEASON_GT1 =
            Pattern.compile("第\\s*(?:[二三四五六七八九十]|[2-9]|\\d{2,})\\s*[季部]");
    private static final Pattern EN_SEQUEL_SEASON_GT1 =
            Pattern.compile("(?i)\\b(?:Season\\s*(?:[2-9]|\\d{2,})|S0?(?:[2-9]|\\d{2,}))\\b");
    private static final Pattern TRAILING_SEQUEL_NUM =
            Pattern.compile(
                    "^([\\u4e00-\\u9fa5A-Za-z][\\u4e00-\\u9fa5A-Za-z\\s·:：\\-—]{0,28}?[\\u4e00-\\u9fa5A-Za-z])\\s*(?:([2-9])|(VIII|VII|III|IX|IV|VI|II|V))\\s*$");

    static String stripSeasonQualifier(String title) {
        if (title == null) return "";
        String trimmed = title.trim();
        if (trimmed.isEmpty()) return "";
        String working = SearchVariants.normalizeUnicodeRoman(trimmed);
        working = CN_SEASON_QUALIFIER.matcher(working).replaceAll(" ");
        working = EN_SEASON_QUALIFIER.matcher(working).replaceAll(" ");
        working = working.replaceAll("[\\s·:：\\-—]+$", "").replaceAll("\\s{2,}", " ").trim();
        Matcher trail = TRAILING_SEQUEL_NUM.matcher(working);
        if (trail.matches()) {
            String candidateBase = trail.group(1).replaceAll("[\\s·:：\\-—]+$", "").trim();
            if (candidateBase.length() >= 2
                    && !candidateBase.matches("(?i).*(?:1080|720|2160|4k)$")) {
                working = candidateBase;
            }
        }
        return working.length() >= 2 ? working : trimmed;
    }

    static boolean hasSequelOrSeasonQualifier(String title) {
        if (title == null || title.trim().isEmpty()) return false;
        String norm = SearchVariants.normalizeUnicodeRoman(title.trim());
        if (CN_SEQUEL_SEASON_GT1.matcher(norm).find()
                || EN_SEQUEL_SEASON_GT1.matcher(norm).find()) {
            return true;
        }
        String withoutFirstSeason =
                norm.replaceAll("[\\s·:：\\-—]*第\\s*[一1]\\s*[季部]", "")
                        .replaceAll("(?i)[\\s·:：\\-—]*(?:\\bSeason\\s*0*1\\b|\\bS0*1\\b)", "")
                        .trim();
        String stripped = stripSeasonQualifier(withoutFirstSeason);
        return !stripped.isEmpty() && !stripped.equalsIgnoreCase(withoutFirstSeason);
    }

    static boolean containsCjk(String text) {
        if (text == null || text.isEmpty()) return false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch >= '\u4e00' && ch <= '\u9fff') return true;
        }
        return false;
    }

    static String[] parseTmdbSearchBest(
            String json, String targetTitle, String targetYear, boolean likelyTvSeries) {
        if (json == null || !json.trim().startsWith("{")) return null;
        try {
            JSONObject root = new JSONObject(json);
            JSONArray results = root.optJSONArray("results");
            if (results == null || results.length() == 0) return null;
            String normTarget = ImmersivePoster.normalizeForStrictCompare(targetTitle);
            String normAlt =
                    ImmersivePoster.normalizeForStrictCompare(
                            ImmersivePoster.extractSequelPrefixBeforeSubtitle(targetTitle));
            String strippedBase = stripSeasonQualifier(targetTitle);
            String normBase = ImmersivePoster.normalizeForStrictCompare(strippedBase);
            boolean targetIsSequel = hasSequelOrSeasonQualifier(targetTitle);
            int wantYear = parseYearInt(targetYear);

            String bestType = "";
            String bestId = "";
            String localizedTitle = "";
            String backdropLanguage = "";
            int bestScore = Integer.MIN_VALUE;

            for (int i = 0; i < Math.min(12, results.length()); i++) {
                JSONObject item = results.optJSONObject(i);
                if (item == null) continue;
                String mediaType = item.optString("media_type", "").trim();
                if (!"tv".equals(mediaType) && !"movie".equals(mediaType)) {
                    if (item.has("first_air_date") || item.has("name")) mediaType = "tv";
                    else if (item.has("release_date") || item.has("title")) mediaType = "movie";
                    else continue;
                }
                long idNum = item.optLong("id", 0L);
                if (idNum <= 0L) continue;

                String name =
                        "tv".equals(mediaType)
                                ? item.optString("name", "")
                                : item.optString("title", "");
                String origName =
                        "tv".equals(mediaType)
                                ? item.optString("original_name", "")
                                : item.optString("original_title", "");
                String normName = ImmersivePoster.normalizeForStrictCompare(name);
                String normOrig = ImmersivePoster.normalizeForStrictCompare(origName);
                String normNameBase =
                        ImmersivePoster.normalizeForStrictCompare(stripSeasonQualifier(name));
                String normOrigBase =
                        ImmersivePoster.normalizeForStrictCompare(stripSeasonQualifier(origName));

                int score = 0;
                boolean matchedViaBaseTitle = false;
                if (!normTarget.isEmpty()
                        && (normTarget.equals(normName) || normTarget.equals(normOrig))) {
                    score += 120;
                } else if (!normAlt.isEmpty()
                        && (normAlt.equals(normName) || normAlt.equals(normOrig))) {
                    score += 95;
                } else if (!normBase.isEmpty()
                        && !normBase.equals(normTarget)
                        && (normBase.equals(normName)
                                || normBase.equals(normOrig)
                                || normBase.equals(normNameBase)
                                || normBase.equals(normOrigBase))) {
                    score += 95;
                    matchedViaBaseTitle = true;
                } else if (!normTarget.isEmpty()
                        && ((normNameBase.length() >= 2 && normTarget.equals(normNameBase))
                                || (normOrigBase.length() >= 2
                                        && normTarget.equals(normOrigBase)))) {
                    score += 90;
                    matchedViaBaseTitle = true;
                } else if (!normTarget.isEmpty()
                        && !normName.isEmpty()
                        && (normName.contains(normTarget) || normTarget.contains(normName))) {
                    // Reject loose partial substring matches on short 1-3 char titles and require
                    // >= 75% length overlap so franchise titles ("哈利波特") never collide with
                    // specific installments ("哈利波特与魔法石" / "哈利波特与密室").
                    int minLen = Math.min(normTarget.length(), normName.length());
                    int maxLen = Math.max(normTarget.length(), normName.length());
                    if (minLen < 4 || minLen * 100 < maxLen * 75) {
                        continue;
                    }
                    score += 50;
                    if (!normBase.isEmpty()
                            && !normBase.equals(normTarget)
                            && normBase.equals(normName)) {
                        matchedViaBaseTitle = true;
                    }
                } else if (i == 0
                        && results.length() <= 3
                        && containsCjk(targetTitle)
                        && !containsCjk(name)
                        && !containsCjk(origName)
                        && !item.optString("backdrop_path", "").trim().isEmpty()) {
                    // TMDB's search index matched our Chinese query via its internal
                    // alternative_titles/translations table even though zh-CN `name` isn't filled.
                    String candDate =
                            "tv".equals(mediaType)
                                    ? item.optString("first_air_date", "")
                                    : item.optString("release_date", "");
                    int candYear =
                            candDate.length() >= 4 ? parseYearInt(candDate.substring(0, 4)) : 0;
                    boolean yearVerified =
                            (wantYear > 0 && candYear > 0 && Math.abs(wantYear - candYear) <= 1)
                                    || (wantYear == 0 && results.length() == 1);
                    if (!yearVerified) {
                        continue;
                    }
                    score += 60;
                } else {
                    continue;
                }

                String date =
                        "tv".equals(mediaType)
                                ? item.optString("first_air_date", "")
                                : item.optString("release_date", "");
                int itemYear = date.length() >= 4 ? parseYearInt(date.substring(0, 4)) : 0;
                if (wantYear > 0 && itemYear > 0) {
                    int diff = Math.abs(wantYear - itemYear);
                    if (diff == 0) {
                        score += 45;
                    } else if (diff == 1) {
                        score += 20;
                    } else if ("tv".equals(mediaType)
                            && (targetIsSequel || matchedViaBaseTitle)
                            && wantYear > itemYear
                            && (wantYear - itemYear) <= 12) {
                        // Valid parent TV series premiere date for a later season (e.g. 2019 -> S2
                        // 2024)
                        score += 15;
                    } else if (itemYear > wantYear + 2) {
                        // Future remake/reboot cannot be the parent series of an earlier release
                        score -= 110;
                    } else if (diff >= 3) {
                        score -= 60;
                    }
                }
                if (likelyTvSeries && "tv".equals(mediaType)) score += 30;
                else if (!likelyTvSeries && "movie".equals(mediaType)) score += 30;
                else if (!likelyTvSeries && "tv".equals(mediaType) && !targetIsSequel) score -= 15;
                if (!item.optString("backdrop_path", "").trim().isEmpty()) score += 10;

                if (score > bestScore) {
                    bestScore = score;
                    bestType = mediaType;
                    bestId = String.valueOf(idNum);
                    localizedTitle = name;
                    String originalLanguage = safeIso(item.optString("original_language", ""));
                    backdropLanguage =
                            originalLanguage.matches("[a-z]{2,3}")
                                            && !originalLanguage.matches("zh|en|cn")
                                    ? originalLanguage
                                    : "";
                }
            }
            if (bestScore < 45 || bestId.isEmpty()) return null;
            return new String[] {bestType, bestId, localizedTitle, backdropLanguage};
        } catch (Exception ignored) {
            return null;
        }
    }

    static final class TmdbSearchCandidate {
        final String tmdbId;
        final String mediaType;
        final String title;
        final String originalTitle;
        final String year;
        final double score;
        final String posterUrl;
        final String backdropUrl;
        final String overview;

        TmdbSearchCandidate(
                String tmdbId,
                String mediaType,
                String title,
                String originalTitle,
                String year,
                double score,
                String posterUrl,
                String backdropUrl,
                String overview) {
            this.tmdbId = tmdbId;
            this.mediaType = mediaType;
            this.title = title;
            this.originalTitle = originalTitle;
            this.year = year;
            this.score = score;
            this.posterUrl = posterUrl;
            this.backdropUrl = backdropUrl;
            this.overview = overview;
        }
    }

    static List<TmdbSearchCandidate> parseTmdbSearchCandidates(String json, String imageBase) {
        List<TmdbSearchCandidate> out = new ArrayList<>();
        if (json == null || !json.trim().startsWith("{")) return out;
        String base =
                (imageBase == null || imageBase.trim().isEmpty())
                        ? DEFAULT_IMAGE_BASE
                        : normalizeProxyBase(imageBase);
        if (base.isEmpty()) base = DEFAULT_IMAGE_BASE;
        try {
            JSONObject root = new JSONObject(json);
            JSONArray results = root.optJSONArray("results");
            if (results == null) return out;
            for (int i = 0; i < results.length() && out.size() < 10; i++) {
                JSONObject item = results.optJSONObject(i);
                if (item == null) continue;
                String mediaType = item.optString("media_type", "").trim();
                if (!"movie".equals(mediaType) && !"tv".equals(mediaType)) continue;
                long idNum = item.optLong("id", 0L);
                if (idNum <= 0L) continue;
                String title =
                        "tv".equals(mediaType)
                                ? item.optString("name", "").trim()
                                : item.optString("title", "").trim();
                String orig =
                        "tv".equals(mediaType)
                                ? item.optString("original_name", "").trim()
                                : item.optString("original_title", "").trim();
                if (title.isEmpty()) title = orig;
                if (title.isEmpty()) continue;
                String date =
                        "tv".equals(mediaType)
                                ? item.optString("first_air_date", "")
                                : item.optString("release_date", "");
                String year = date.length() >= 4 ? date.substring(0, 4) : "";
                double vote = item.optDouble("vote_average", 0.0);
                if (Double.isNaN(vote)) vote = 0.0;
                String posterPath = item.optString("poster_path", "").trim();
                String backdropPath = item.optString("backdrop_path", "").trim();
                String posterUrl =
                        isValidTmdbImagePath(posterPath, false)
                                ? (base + "/t/p/w500" + posterPath)
                                : "";
                String backdropUrl =
                        isValidTmdbImagePath(backdropPath, false)
                                ? (base + "/t/p/w1280" + backdropPath)
                                : "";
                String overview = item.optString("overview", "").trim();
                out.add(
                        new TmdbSearchCandidate(
                                String.valueOf(idNum),
                                mediaType,
                                title,
                                orig,
                                year,
                                vote,
                                posterUrl,
                                backdropUrl,
                                overview));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    static List<TmdbSearchCandidate> searchMediaCandidates(Context ctx, String query) {
        List<TmdbSearchCandidate> empty = java.util.Collections.emptyList();
        if (ctx == null || query == null || query.trim().isEmpty()) return empty;
        String apiKey = getApiKey(ctx);
        if (apiKey.length() < 16) return empty;
        try {
            boolean bearer = isBearerToken(apiKey);
            String url =
                    getApiBaseUrl(ctx)
                            + "/3/search/multi?query="
                            + URLEncoder.encode(query.trim(), "UTF-8")
                            + "&language=zh-CN&include_adult=false"
                            + (bearer ? "" : "&api_key=" + URLEncoder.encode(apiKey, "UTF-8"));
            ApiJsonResponse res = httpGetApiJsonDetailed(url, bearer ? apiKey : "", 2600, 3200);
            if (!res.isSuccessJson()) return empty;
            return parseTmdbSearchCandidates(res.body, getImageBaseUrl(ctx));
        } catch (Exception ignored) {
            return empty;
        }
    }

    static ArtworkResult resolveArtworkById(
            Context ctx, String mediaType, String tmdbId, String displayedTitle) {
        if (ctx == null
                || !("movie".equals(mediaType) || "tv".equals(mediaType))
                || tmdbId == null
                || !tmdbId.matches("[1-9][0-9]{0,9}")) return null;
        String apiKey = getApiKey(ctx);
        if (apiKey.length() < 16) return null;
        try {
            boolean bearer = isBearerToken(apiKey);
            String detailUrl =
                    getApiBaseUrl(ctx)
                            + "/3/"
                            + mediaType
                            + "/"
                            + tmdbId
                            + "?language=zh-CN&append_to_response=images,translations"
                            + "&include_image_language=null,xx,zh,en,cn"
                            + (bearer ? "" : "&api_key=" + URLEncoder.encode(apiKey, "UTF-8"));
            ApiJsonResponse res =
                    httpGetApiJsonDetailed(detailUrl, bearer ? apiKey : "", 2800, 3600);
            if (!res.isSuccessJson() || !hasValidTmdbDetailJson(res.body)) return null;
            return parseTmdbDetailsJson(
                    tmdbId, mediaType, res.body, getImageBaseUrl(ctx), displayedTitle, "");
        } catch (Exception ignored) {
            return null;
        }
    }

    static List<TvPublicLogoGallery.LogoChoice> parseLogoChoicesFromImagesJson(
            String json, String imageBase) {
        List<TvPublicLogoGallery.LogoChoice> out = new ArrayList<>();
        if (json == null || !json.trim().startsWith("{")) return out;
        String base =
                (imageBase == null || imageBase.trim().isEmpty())
                        ? DEFAULT_IMAGE_BASE
                        : normalizeProxyBase(imageBase);
        if (base.isEmpty()) base = DEFAULT_IMAGE_BASE;
        try {
            JSONObject root = new JSONObject(json);
            JSONObject images = root.optJSONObject("images");
            JSONArray logos =
                    images != null ? images.optJSONArray("logos") : root.optJSONArray("logos");
            if (logos == null) return out;
            Set<String> seen = new LinkedHashSet<>();
            for (int i = 0; i < logos.length(); i++) {
                JSONObject l = logos.optJSONObject(i);
                if (l == null) continue;
                String fp = l.optString("file_path", "").trim();
                if (l.isNull("file_path") || !isValidTmdbImagePath(fp, true)) continue;
                if (fp.toLowerCase(Locale.ROOT).endsWith(".svg")) continue;
                String lang = safeIso(l.optString("iso_639_1", ""));
                String region = l.optString("iso_3166_1", "").trim().toUpperCase(Locale.ROOT);
                int w = l.optInt("width", 0);
                int h = l.optInt("height", 0);
                String url = base + "/t/p/w500" + fp;
                if (!seen.add(url)) continue;
                int rank = TvPublicLogoGallery.computeChoiceRank(lang, region);
                out.add(new TvPublicLogoGallery.LogoChoice(url, lang, region, w, h, rank));
            }
            java.util.Collections.sort(
                    out,
                    (a, b) -> {
                        int r = Integer.compare(b.rank, a.rank);
                        if (r != 0) return r;
                        return Integer.compare(b.width, a.width);
                    });
        } catch (Exception ignored) {
        }
        return out;
    }

    static List<TvPublicLogoGallery.LogoChoice> fetchLogoCandidatesById(
            Context ctx, String mediaType, String tmdbId) {
        List<TvPublicLogoGallery.LogoChoice> merged = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        if (ctx != null
                && ("movie".equals(mediaType) || "tv".equals(mediaType))
                && tmdbId != null
                && tmdbId.matches("[1-9][0-9]{0,9}")) {
            String apiKey = getApiKey(ctx);
            if (apiKey.length() >= 16) {
                try {
                    boolean bearer = isBearerToken(apiKey);
                    String url =
                            getApiBaseUrl(ctx)
                                    + "/3/"
                                    + mediaType
                                    + "/"
                                    + tmdbId
                                    + "/images?include_image_language=zh,cn,en,null,xx"
                                    + (bearer
                                            ? ""
                                            : "&api_key=" + URLEncoder.encode(apiKey, "UTF-8"));
                    ApiJsonResponse res =
                            httpGetApiJsonDetailed(url, bearer ? apiKey : "", 2600, 3200);
                    if (res.isSuccessJson()) {
                        for (TvPublicLogoGallery.LogoChoice c :
                                parseLogoChoicesFromImagesJson(res.body, getImageBaseUrl(ctx))) {
                            if (seen.add(c.url)) merged.add(c);
                        }
                    }
                } catch (Exception ignored) {
                }
            }
        }
        // Supplement / fallback with TMDB public gallery (carries CN/TW/HK regional tags!)
        for (TvPublicLogoGallery.LogoChoice c :
                TvPublicLogoGallery.listLogoCandidatesById(mediaType, tmdbId)) {
            if (seen.add(c.url)) merged.add(c);
        }
        java.util.Collections.sort(
                merged,
                (a, b) -> {
                    int r = Integer.compare(b.rank, a.rank);
                    if (r != 0) return r;
                    return Integer.compare(b.width, a.width);
                });
        return merged;
    }

    static ArtworkResult parseTmdbDetailsJson(
            String tmdbId, String mediaType, String detailJson, String imageBase) {
        return parseTmdbDetailsJson(tmdbId, mediaType, detailJson, imageBase, "", "");
    }

    static ArtworkResult parseTmdbDetailsJson(
            String tmdbId,
            String mediaType,
            String detailJson,
            String imageBase,
            String displayedTitle,
            String localizedTitle) {
        if (detailJson == null || !detailJson.trim().startsWith("{")) return null;
        String base =
                (imageBase == null || imageBase.trim().isEmpty())
                        ? DEFAULT_IMAGE_BASE
                        : normalizeProxyBase(imageBase);
        if (base.isEmpty()) base = DEFAULT_IMAGE_BASE;
        try {
            JSONObject root = new JSONObject(detailJson);
            JSONObject images = root.optJSONObject("images");
            if (!root.has("id") || root.isNull("id") || images == null) {
                return null;
            }
            String bestBackdropPath = "";
            int bestBackdropW = 0;
            int bestBackdropH = 0;
            double bestBackdropScore = Double.NEGATIVE_INFINITY;

            if (images != null) {
                JSONArray backdrops = images.optJSONArray("backdrops");
                if (backdrops != null) {
                    for (int i = 0; i < backdrops.length(); i++) {
                        JSONObject b = backdrops.optJSONObject(i);
                        if (b == null) continue;
                        String fp = b.optString("file_path", "").trim();
                        if (b.isNull("file_path") || !isValidTmdbImagePath(fp, false)) continue;
                        int w = b.optInt("width", 0);
                        int h = b.optInt("height", 0);
                        double ar = h > 0 ? ((double) w / h) : b.optDouble("aspect_ratio", 0.0);
                        if (w > 0 && w < 960) continue;
                        if (ar < 1.45d || ar > 2.45d) continue;

                        String lang = safeIso(b.optString("iso_639_1", ""));
                        double score = 0.0;
                        if (lang.isEmpty()) {
                            score +=
                                    w >= 1280
                                            ? 90.0
                                            : 15.0; // strictly prioritize verified HD textless
                            // backdrop
                        } else if ("zh".equals(lang) || "cn".equals(lang)) score += 32.0;
                        else if ("en".equals(lang)) score += 20.0;
                        else score += 5.0;

                        if (w >= 1920) score += 30.0;
                        else if (w >= 1280) score += 22.0;
                        else if (w >= 960) score += 10.0;

                        double arDiff = Math.abs(ar - 1.778d);
                        if (arDiff <= 0.08d) score += 15.0;
                        score += Math.min(20.0, b.optDouble("vote_average", 0.0) * 2.0);
                        score += Math.min(10.0, b.optInt("vote_count", 0) * 0.5);

                        if (score > bestBackdropScore) {
                            bestBackdropScore = score;
                            bestBackdropPath = fp;
                            bestBackdropW = w;
                            bestBackdropH = h;
                        }
                    }
                }
            }
            if (bestBackdropPath.isEmpty()) {
                String rootBackdrop = root.optString("backdrop_path", "").trim();
                if (!root.isNull("backdrop_path") && isValidTmdbImagePath(rootBackdrop, false)) {
                    bestBackdropPath = rootBackdrop;
                    bestBackdropW = 1280;
                    bestBackdropH = 720;
                }
            }

            String bestPosterPath = "";
            boolean bestPosterTextless = false;
            double bestPosterScore = Double.NEGATIVE_INFINITY;
            if (images != null) {
                JSONArray posters = images.optJSONArray("posters");
                if (posters != null) {
                    for (int i = 0; i < posters.length(); i++) {
                        JSONObject p = posters.optJSONObject(i);
                        if (p == null) continue;
                        String fp = p.optString("file_path", "").trim();
                        if (p.isNull("file_path") || !isValidTmdbImagePath(fp, false)) continue;
                        int w = p.optInt("width", 0);
                        int h = p.optInt("height", 0);
                        double ar = h > 0 ? ((double) w / h) : p.optDouble("aspect_ratio", 0.0);
                        if (w > 0 && w < 500) continue;
                        if (ar > 0.0 && (ar < 0.52d || ar > 0.82d)) continue;

                        String lang = safeIso(p.optString("iso_639_1", ""));
                        boolean isTextless = lang.isEmpty();
                        double score = 0.0;
                        if (isTextless) {
                            score +=
                                    w >= 500
                                            ? 120.0
                                            : 15.0; // strictly prioritize verified HD textless
                            // poster
                        } else if ("zh".equals(lang) || "cn".equals(lang)) score += 35.0;
                        else if ("en".equals(lang)) score += 20.0;
                        else score += 5.0;

                        if (w >= 1400) score += 35.0;
                        else if (w >= 1000) score += 28.0;
                        else if (w >= 680) score += 16.0;

                        if (ar > 0.0 && Math.abs(ar - 0.6667d) <= 0.05d) score += 12.0;
                        score += Math.min(20.0, p.optDouble("vote_average", 0.0) * 2.0);
                        score += Math.min(10.0, p.optInt("vote_count", 0) * 0.5);

                        if (score > bestPosterScore) {
                            bestPosterScore = score;
                            bestPosterPath = fp;
                            bestPosterTextless = isTextless;
                        }
                    }
                }
            }
            if (bestPosterPath.isEmpty()) {
                String rootPoster = root.optString("poster_path", "").trim();
                if (!root.isNull("poster_path") && isValidTmdbImagePath(rootPoster, false)) {
                    bestPosterPath = rootPoster;
                }
            }

            String bestLogoPath = "";
            String titleField = "tv".equals(mediaType) ? "name" : "title";
            JSONObject translations = root.optJSONObject("translations");
            JSONArray rows =
                    translations == null ? null : translations.optJSONArray("translations");
            String mainlandTitle =
                    mainlandReleaseTitle(
                            rows, titleField, localizedTitle, titleValue(root, titleField));
            boolean allowEnglish =
                    usesOriginalEnglishTitle(
                            displayedTitle,
                            mainlandTitle,
                            titleValue(root, "original_" + titleField),
                            root.optString("original_language", ""));
            if (!allowEnglish && !englishTitleKey(displayedTitle).isEmpty()) {
                // Some non-English-language productions use their official English release
                // name in mainland China. A verified English translation supplies that name.
                for (int i = 0; rows != null && i < rows.length(); i++) {
                    JSONObject row = rows.optJSONObject(i);
                    JSONObject data = row == null ? null : row.optJSONObject("data");
                    if (data != null
                            && usesOriginalEnglishTitle(
                                    displayedTitle,
                                    mainlandTitle,
                                    titleValue(data, titleField),
                                    row.optString("iso_639_1", ""))) {
                        allowEnglish = true;
                        break;
                    }
                }
            }
            int bestLogoW = 0;
            int bestLogoLanguage = -1;
            double bestLogoScore = Double.NEGATIVE_INFINITY;
            if (images != null) {
                JSONArray logos = images.optJSONArray("logos");
                if (logos != null) {
                    for (int i = 0; i < logos.length(); i++) {
                        JSONObject l = logos.optJSONObject(i);
                        if (l == null) continue;
                        String fp = l.optString("file_path", "").trim();
                        if (l.isNull("file_path") || !isValidTmdbImagePath(fp, true)) continue;
                        int w = l.optInt("width", 0);
                        int h = l.optInt("height", 0);
                        double ar = h > 0 ? ((double) w / h) : l.optDouble("aspect_ratio", 0.0);

                        int language = logoLanguageRank(l, allowEnglish);
                        if (language == 0 || language < bestLogoLanguage) continue;
                        boolean isZh = language != LOGO_ENGLISH;
                        // Chinese dramas frequently have official vertical/square brush calligraphy
                        // ClearLogos (e.g. 《宝珠》 835x1080, ar=0.77). Allow zh logos down to 0.35
                        // while keeping non-Chinese logos horizontal (>= 0.85).
                        if (isZh) {
                            if (ar > 0.0 && ar < 0.35d) continue;
                        } else {
                            if (ar > 0.0 && ar < 0.85d) continue;
                        }

                        double score = 0.0;
                        if (fp.toLowerCase(Locale.ROOT).endsWith(".png")) score += 12.0;
                        if (w >= 400) score += 8.0;
                        if (ar >= 1.75d && ar <= 5.5d) score += 16.0;
                        else if (ar >= 1.35d && ar < 1.75d) score += 10.0;
                        else if (ar >= 0.85d && ar < 1.35d) score += 4.0;
                        score +=
                                Math.max(
                                        0.0,
                                        Math.min(15.0, l.optDouble("vote_average", 0.0) * 1.5));
                        score += Math.max(0.0, Math.min(6.0, l.optInt("vote_count", 0) * 0.4));

                        if (language > bestLogoLanguage || score > bestLogoScore) {
                            bestLogoLanguage = language;
                            bestLogoScore = score;
                            // TMDB serves a PNG rendition of an SVG at the same path stem.
                            bestLogoPath =
                                    fp.toLowerCase(Locale.ROOT).endsWith(".svg")
                                            ? fp.substring(0, fp.length() - 4) + ".png"
                                            : fp;
                            bestLogoW = w;
                        }
                    }
                }
            }

            String backdropUrl =
                    bestBackdropPath.isEmpty() ? "" : (base + "/t/p/w1280" + bestBackdropPath);
            String backdropOrigUrl =
                    bestBackdropPath.isEmpty() ? "" : (base + "/t/p/original" + bestBackdropPath);
            String posterUrl =
                    bestPosterPath.isEmpty() ? "" : (base + "/t/p/w780" + bestPosterPath);
            String posterOrigUrl =
                    bestPosterPath.isEmpty() ? "" : (base + "/t/p/original" + bestPosterPath);
            String logoUrl =
                    bestLogoPath.isEmpty()
                            ? ""
                            : (base
                                    + "/t/p/"
                                    + (bestLogoW > 0 && bestLogoW <= 1200 ? "original" : "w500")
                                    + bestLogoPath);
            return new ArtworkResult(
                    tmdbId,
                    mediaType,
                    backdropUrl,
                    backdropOrigUrl,
                    logoUrl,
                    posterUrl,
                    posterOrigUrl,
                    bestPosterTextless,
                    allowEnglish || containsCjk(mainlandTitle) ? mainlandTitle : "",
                    bestLogoLanguage == LOGO_SIMPLIFIED,
                    bestLogoLanguage == LOGO_GENERIC_CHINESE || bestLogoLanguage == LOGO_SIMPLIFIED,
                    bestBackdropW,
                    bestBackdropH,
                    System.currentTimeMillis());
        } catch (Exception ignored) {
            return null;
        }
    }

    private static final int LOGO_TRADITIONAL = 1;
    private static final int LOGO_ENGLISH = 2;
    private static final int LOGO_GENERIC_CHINESE = 3;
    private static final int LOGO_SIMPLIFIED = 4;

    private static String titleValue(JSONObject object, String field) {
        return object == null || object.isNull(field) ? "" : object.optString(field, "").trim();
    }

    private static String mainlandReleaseTitle(
            JSONArray rows, String titleField, String searchTitle, String detailTitle) {
        String mainland = "";
        for (int i = 0; rows != null && i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null
                    || !"zh".equals(safeIso(row.optString("iso_639_1")))
                    || !"cn".equals(safeIso(row.optString("iso_3166_1")))) continue;
            String title = titleValue(row.optJSONObject("data"), titleField);
            if (containsCjk(title)) return title;
            if (mainland.isEmpty()) mainland = title;
        }
        // TMDB can populate an untranslated zh-CN field with the original title. An actual
        // translated name from either zh-CN response takes precedence over that fallback.
        if (containsCjk(searchTitle)) return searchTitle;
        if (containsCjk(detailTitle)) return detailTitle;
        if (!mainland.isEmpty()) return mainland;
        return searchTitle == null || searchTitle.trim().isEmpty()
                ? detailTitle
                : searchTitle.trim();
    }

    static boolean usesOriginalEnglishTitle(
            String displayed, String localized, String original, String originalLanguage) {
        if (!"en".equals(safeIso(originalLanguage))) return false;
        String originalKey = englishTitleKey(original);
        return !originalKey.isEmpty()
                && originalKey.equals(englishTitleKey(localized))
                && originalKey.equals(englishTitleKey(displayed));
    }

    private static String englishTitleKey(String title) {
        if (title == null) return "";
        String normalized = java.text.Normalizer.normalize(title, java.text.Normalizer.Form.NFKD);
        normalized = CN_SEASON_QUALIFIER.matcher(normalized).replaceAll(" ");
        normalized = EN_SEASON_QUALIFIER.matcher(normalized).replaceAll(" ");
        // Preserve numerically named releases such as 1883 and distinguish 2:22 from 222.
        if (normalized.trim().matches("[0-9][0-9 :./-]*")) return normalized.trim();
        String key = normalized.toLowerCase(Locale.ROOT).replaceAll("[\\p{M}\\p{P}\\p{S}\\s]+", "");
        return key.matches("[a-z0-9]*[a-z][a-z0-9]*") && !"null".equals(key) ? key : "";
    }

    private static int logoLanguageRank(JSONObject logo, boolean allowEnglish) {
        String lang = safeIso(logo.optString("iso_639_1", "")).replace('_', '-');
        String[] tags = lang.split("-", -1);
        String primary = tags[0];
        if ("en".equals(primary)) return allowEnglish ? LOGO_ENGLISH : 0;
        if ("tw".equals(primary) || "hk".equals(primary)) return LOGO_TRADITIONAL;
        if (!"zh".equals(primary) && !"cn".equals(primary) && !"yue".equals(primary)) {
            return 0;
        }

        String region = safeIso(logo.optString("iso_3166_1", ""));
        for (int i = 1; i < tags.length; i++) {
            if ("hans".equals(tags[i])) return LOGO_SIMPLIFIED;
            if ("hant".equals(tags[i])) return LOGO_TRADITIONAL;
            if (tags[i].length() == 2) region = tags[i];
        }
        if ("cn".equals(region) || "sg".equals(region)) return LOGO_SIMPLIFIED;
        if ("tw".equals(region) || "hk".equals(region) || "mo".equals(region))
            return LOGO_TRADITIONAL;
        // A bare zh/cn/yue tag does not identify the script printed in the logo.
        return LOGO_GENERIC_CHINESE;
    }

    private static String safeIso(String raw) {
        if (raw == null) return "";
        String s = raw.trim().toLowerCase(Locale.ROOT);
        return ("null".equals(s) || "und".equals(s) || "xx".equals(s)) ? "" : s;
    }

    private static int parseYearInt(String raw) {
        if (raw == null || raw.isEmpty()) return 0;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static String badIpKey(String host, InetAddress ip) {
        return (host == null ? "" : host.toLowerCase(Locale.ROOT))
                + "|"
                + (ip == null ? "sys" : ip.getHostAddress());
    }

    private static boolean isBadIp(String host, InetAddress ip, long now) {
        if (host == null || ip == null) return false;
        Long until = BAD_HOST_IP_UNTIL.get(badIpKey(host, ip));
        if (until == null) return false;
        if (until.longValue() > now) return true;
        BAD_HOST_IP_UNTIL.remove(badIpKey(host, ip), until);
        return false;
    }

    private static void markHostIpGood(String host, InetAddress ip) {
        if (host == null || host.isEmpty() || ip == null) return;
        String lower = host.toLowerCase(Locale.ROOT);
        GOOD_HOST_IP.put(lower, ip);
        BAD_HOST_IP_UNTIL.remove(badIpKey(lower, ip));
    }

    static void markHostIpFailed(String host, InetAddress ip) {
        if (host == null || host.isEmpty() || ip == null) return;
        String lower = host.toLowerCase(Locale.ROOT);
        GOOD_HOST_IP.remove(lower, ip);
        if (BAD_HOST_IP_UNTIL.size() > 128) BAD_HOST_IP_UNTIL.clear();
        BAD_HOST_IP_UNTIL.put(
                badIpKey(lower, ip), Long.valueOf(System.currentTimeMillis() + BAD_IP_TTL_MS));
    }

    static void markLastHostIpFailed(String host) {
        if (host == null || host.isEmpty()) return;
        InetAddress last = LAST_HOST_IP.get(host.toLowerCase(Locale.ROOT));
        if (last != null) {
            markHostIpFailed(host, last);
        }
    }

    private static List<InetAddress> resolveCandidateIps(String host, boolean useDoh) {
        List<InetAddress> out = new ArrayList<>();
        if (!useDoh || host == null || host.isEmpty()) {
            out.add(null);
            return out;
        }
        String lower = host.toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        Set<String> seen = new LinkedHashSet<>();
        InetAddress good = GOOD_HOST_IP.get(lower);
        if (good != null && !isBadIp(lower, good, now)) {
            if (seen.add(good.getHostAddress())) {
                out.add(good);
            }
        }
        List<InetAddress> resolved = Cms.resolveViaDoh(host);
        if (resolved != null) {
            for (InetAddress ip : resolved) {
                if (ip == null || isBadIp(lower, ip, now)) continue;
                if (seen.add(ip.getHostAddress())) {
                    out.add(ip);
                    if (out.size() >= 3) break;
                }
            }
        }
        // Always include system DNS fallback last (supports router/LAN proxy DNS).
        out.add(null);
        return out;
    }

    /**
     * Opens an HTTP/HTTPS connection with built-in DoH resolution (delegated to {@link
     * Cms#resolveViaDoh(String)}) and API 23 ISRG Root X1 trust support via OkHttp custom {@link
     * okhttp3.Dns} ({@link TvDualStackHttp}). Keeps the original HTTPS URL, hostname, and port
     * intact so TLS SNI and certificate hostname verification always operate on the real domain.
     */
    static HttpURLConnection openDohConnection(
            URL url, boolean preferDohFirst, int connectMs, int readMs) throws IOException {
        Cms.ensureApi23RootTrust();
        String host = url.getHost();
        List<InetAddress> dohCandidates = java.util.Collections.emptyList();
        if (preferDohFirst && host != null && !host.isEmpty()) {
            String lower = host.toLowerCase(Locale.ROOT);
            long now = System.currentTimeMillis();
            List<InetAddress> ordered = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            InetAddress good = GOOD_HOST_IP.get(lower);
            if (good != null && !isBadIp(lower, good, now) && seen.add(good.getHostAddress())) {
                ordered.add(good);
            }
            List<InetAddress> resolved = Cms.resolveViaDoh(host);
            if (resolved != null) {
                for (InetAddress ip : resolved) {
                    if (ip != null && !isBadIp(lower, ip, now) && seen.add(ip.getHostAddress())) {
                        ordered.add(ip);
                    }
                }
                if (ordered.isEmpty()) {
                    for (InetAddress ip : resolved) {
                        if (ip != null && seen.add(ip.getHostAddress())) {
                            ordered.add(ip);
                        }
                    }
                }
            }
            if (!ordered.isEmpty()) {
                dohCandidates = Cms.orderDualStackAddresses(ordered);
                LAST_HOST_IP.put(lower, dohCandidates.get(0));
            }
        }
        HttpURLConnection conn =
                TvDualStackHttp.openConnection(url, dohCandidates, !dohCandidates.isEmpty(), false);
        conn.setConnectTimeout(connectMs);
        conn.setReadTimeout(readMs);
        return conn;
    }

    static boolean shouldUseDohForHost(String host) {
        if (host == null || host.isEmpty()) return false;
        String lower = host.toLowerCase(Locale.ROOT);
        return lower.equals("api.themoviedb.org")
                || lower.equals("image.tmdb.org")
                || lower.endsWith(".themoviedb.org")
                || lower.endsWith(".tmdb.org");
    }

    /** Relative paths are produced by the TV episode metadata resolver, never by a source. */
    static JSONObject requestEpisodeMetadata(Context ctx, String relativePath, String language)
            throws Exception {
        String key = getApiKey(ctx);
        if (key.length() < 16) return null;
        boolean bearer = isBearerToken(key);
        String address =
                getApiBaseUrl(ctx)
                        + "/3"
                        + relativePath
                        + (relativePath.contains("?") ? "&" : "?")
                        + "language="
                        + ("en-US".equals(language) ? "en-US" : "zh-CN")
                        + (bearer ? "" : "&api_key=" + URLEncoder.encode(key, "UTF-8"));
        ApiJsonResponse response = httpGetApiJsonDetailed(address, bearer ? key : "", 2200, 2800);
        if (response.isDefinitiveNotFound()) return new JSONObject();
        return response.isSuccessJson() ? new JSONObject(response.body) : null;
    }

    private static String httpGetApiJson(
            String urlStr, String bearerToken, int connectMs, int readMs) {
        ApiJsonResponse res = httpGetApiJsonDetailed(urlStr, bearerToken, connectMs, readMs);
        return res.isSuccessJson() ? res.body : null;
    }

    private static ApiJsonResponse httpGetApiJsonDetailed(
            String urlStr, String bearerToken, int connectMs, int readMs) {
        ApiJsonResponse primary = httpGetApiJsonSingle(urlStr, bearerToken, connectMs, readMs);
        if (!primary.interrupted
                && primary.transientFailure
                && (primary.statusCode == 0 || primary.statusCode >= 500)
                && urlStr != null
                && urlStr.startsWith(DEFAULT_API_BASE + "/")) {
            String altUrl = ALTERNATE_API_BASE + urlStr.substring(DEFAULT_API_BASE.length());
            ApiJsonResponse alt = httpGetApiJsonSingle(altUrl, bearerToken, connectMs, readMs);
            if (!alt.transientFailure || alt.statusCode > 0) {
                return alt;
            }
        }
        return primary;
    }

    private static ApiJsonResponse httpGetApiJsonSingle(
            String urlStr, String bearerToken, int connectMs, int readMs) {
        final RequestScope callerScope = RequestScope.current();
        if (isCallerCancelled(callerScope)) {
            return new ApiJsonResponse(0, null, true, true);
        }
        URL u;
        try {
            u = new URL(urlStr);
        } catch (Exception e) {
            lastProbeError = "bad_url:" + e.getMessage();
            return new ApiJsonResponse(0, null, true, false);
        }
        // Use OkHttp3 with custom DoH Dns so the real hostname stays in the URL (preserving exact
        // TLS SNI on Android 9+ where HttpsURLConnection strips SNI for IP-literal URLs!).
        okhttp3.Call activeCall = null;
        Runnable cancelHook = null;
        try {
            okhttp3.OkHttpClient client =
                    getTmdbOkHttpClient()
                            .newBuilder()
                            .connectTimeout(connectMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                            .readTimeout(readMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                            .build();
            okhttp3.Request.Builder rb =
                    new okhttp3.Request.Builder()
                            .url(u)
                            .header("Accept", "application/json")
                            .header("User-Agent", Cms.USER_AGENT);
            if (bearerToken != null && !bearerToken.isEmpty()) {
                rb.header("Authorization", "Bearer " + bearerToken);
            }
            activeCall = client.newCall(rb.build());
            final okhttp3.Call callRef = activeCall;
            cancelHook = callRef::cancel;
            RequestScope.onCancel(cancelHook);
            final java.util.concurrent.CountDownLatch latch =
                    new java.util.concurrent.CountDownLatch(1);
            final java.util.concurrent.atomic.AtomicReference<okhttp3.Response> respRef =
                    new java.util.concurrent.atomic.AtomicReference<>();
            final java.util.concurrent.atomic.AtomicReference<IOException> errRef =
                    new java.util.concurrent.atomic.AtomicReference<>();
            callRef.enqueue(
                    new okhttp3.Callback() {
                        @Override
                        public void onFailure(okhttp3.Call c, IOException e) {
                            errRef.set(e);
                            latch.countDown();
                        }

                        @Override
                        public void onResponse(okhttp3.Call c, okhttp3.Response r) {
                            respRef.set(r);
                            latch.countDown();
                        }
                    });
            try {
                latch.await();
            } catch (InterruptedException ie) {
                callRef.cancel();
                Thread.currentThread().interrupt();
                return new ApiJsonResponse(0, null, true, true);
            }
            IOException err = errRef.get();
            if (err != null) {
                throw err;
            }
            try (okhttp3.Response resp = respRef.get()) {
                if (resp == null) {
                    return new ApiJsonResponse(0, null, true, isCallerCancelled(callerScope));
                }
                int code = resp.code();
                if (isCallerCancelled(callerScope)) {
                    return new ApiJsonResponse(code, null, true, true);
                }
                if (code == 404) {
                    lastProbeError = "http_404";
                    return new ApiJsonResponse(404, null, false, false);
                }
                if (code < 200 || code >= 300) {
                    lastProbeError = "http_" + code;
                    return new ApiJsonResponse(code, null, true, false);
                }
                okhttp3.ResponseBody rbBody = resp.body();
                if (rbBody == null) {
                    lastProbeError = "empty_body";
                    return new ApiJsonResponse(code, null, true, false);
                }
                if (rbBody.contentLength() > 2L * 1024 * 1024
                        || rbBody.source().request(2L * 1024 * 1024 + 1)) {
                    lastProbeError = "body_too_large";
                    return new ApiJsonResponse(code, null, true, false);
                }
                byte[] bytes = rbBody.bytes();
                String body = new String(bytes, StandardCharsets.UTF_8);
                String trimmed = body.trim();
                if (!trimmed.startsWith("{")) {
                    lastProbeError = "non_json_body";
                    return new ApiJsonResponse(code, null, true, false);
                }
                try {
                    new JSONObject(trimmed);
                } catch (JSONException ignored) {
                    lastProbeError = "invalid_json";
                    return new ApiJsonResponse(code, null, true, false);
                }
                lastProbeError = "";
                return new ApiJsonResponse(code, body, false, false);
            }
        } catch (Exception e) {
            boolean wasInterrupted =
                    isCallerCancelled(callerScope)
                            || (e instanceof java.io.InterruptedIOException
                                    && !(e instanceof java.net.SocketTimeoutException));
            lastProbeError = e.getClass().getSimpleName() + ":" + e.getMessage();
            return new ApiJsonResponse(0, null, true, wasInterrupted);
        } finally {
            if (cancelHook != null) {
                RequestScope.offCancel(cancelHook);
            }
            if (activeCall != null && isCallerCancelled(callerScope)) {
                activeCall.cancel();
            }
        }
    }

    static byte[] fetchImageBytes(Context ctx, String rawUrl, int connectMs, int readMs) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return null;
        String currentUrl = rewriteImageUrl(ctx, rawUrl);
        if (currentUrl.startsWith("//")) currentUrl = "https:" + currentUrl;
        try {
            URL u = new URL(currentUrl);
            if (shouldUseDohForHost(u.getHost())) {
                okhttp3.OkHttpClient client =
                        getTmdbOkHttpClient()
                                .newBuilder()
                                .connectTimeout(
                                        connectMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                                .readTimeout(readMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                                .build();
                okhttp3.Request req =
                        new okhttp3.Request.Builder()
                                .url(u)
                                .header("Accept", "image/webp,image/png,image/jpeg,*/*;q=0.8")
                                .header("User-Agent", Cms.USER_AGENT)
                                .build();
                try (okhttp3.Response resp = client.newCall(req).execute()) {
                    if (!resp.isSuccessful() || resp.body() == null) return null;
                    byte[] data = resp.body().bytes();
                    return (data != null && data.length > 0 && data.length <= 8 * 1024 * 1024)
                            ? data
                            : null;
                }
            }
        } catch (Exception ignored) {
            return null;
        }
        // Non-TMDB URLs (e.g. Emby / local server): use standard HttpURLConnection with headers
        for (int hop = 0; hop < 4; hop++) {
            HttpURLConnection conn = null;
            try {
                URL u = new URL(currentUrl);
                conn = ProxyAddress.openHttpConnection(u);
                conn.setConnectTimeout(connectMs);
                conn.setReadTimeout(readMs);
                RequestScope.attach(conn);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("Accept", "image/webp,image/png,image/jpeg,*/*;q=0.8");
                conn.setRequestProperty("User-Agent", Cms.USER_AGENT);
                Map<String, String> embyHeaders =
                        ImageLoader.resolveEmbyImageHeaders(ctx, currentUrl);
                for (Map.Entry<String, String> h : embyHeaders.entrySet()) {
                    conn.setRequestProperty(h.getKey(), h.getValue());
                }
                ImageLoader.applyArtworkHeaders(conn, currentUrl, embyHeaders);
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null || loc.trim().isEmpty()) return null;
                    currentUrl = new URL(u, loc.trim()).toString();
                    continue;
                }
                if (code < 200 || code >= 300) return null;
                try (InputStream in = conn.getInputStream();
                        ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        if (out.size() + n > 8 * 1024 * 1024) return null;
                        out.write(buf, 0, n);
                    }
                    return out.toByteArray();
                }
            } catch (Exception ignored) {
                return null;
            } finally {
                if (conn != null) {
                    RequestScope.detach(conn);
                    conn.disconnect();
                }
            }
        }
        return null;
    }

    static boolean testConnectivity(String apiKey, String apiProxy) {
        String k = sanitizeApiKey(apiKey);
        if (k.isEmpty()) return false;
        String ap = normalizeProxyBase(apiProxy);
        String base = ap.isEmpty() ? DEFAULT_API_BASE : ap;
        boolean bearer = isBearerToken(k);
        String probeUrl =
                base + "/3/configuration" + (bearer ? "" : "?api_key=" + safeUrlEncode(k));
        String res = httpGetApiJson(probeUrl, bearer ? k : "", 4500, 5500);
        return res != null && res.contains("\"images\"") && res.contains("secure_base_url");
    }

    static void showSettingsDialog(MainActivity a) {
        showSettingsDialog(a, null);
    }

    static void showSettingsDialog(final MainActivity a, final Runnable onSaved) {
        if (a == null || a.isFinishing()) return;
        LinearLayout body = a.vertical();
        body.setClipChildren(false);
        body.setClipToPadding(false);
        body.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));

        TextView desc =
                a.text(
                        "配置个人 TMDB v3 API Key（或 v4 Token）后，首页与详情页将优先拉取官方高清横版剧照与透明艺术字（ClearLogo）。内置"
                                + " DoH 防 DNS 污染，反代域名可选留空。",
                        13.5f,
                        0xffcbd5e1);
        desc.setLineSpacing(a.dp(3), 1.05f);
        body.addView(desc);
        a.gap(body, 12);

        TextView keyLabel = a.text("TMDB API Key / Bearer Token", 13f, MainActivity.WHITE);
        keyLabel.setTypeface(null, Typeface.BOLD);
        body.addView(keyLabel);
        a.gap(body, 6);

        final EditText keyInput = buildField(a, getApiKey(a), "留空则停用 TMDB（使用豆瓣/B站免 Key 竞速）", true);
        body.addView(
                TvQrInputHelper.wrap(a, keyInput, "TMDB API Key", false, true, false, null),
                new LinearLayout.LayoutParams(-1, -2));
        a.gap(body, 12);

        TextView apiProxyLabel = a.text("可选：TMDB API 反代域名", 13f, MainActivity.WHITE);
        apiProxyLabel.setTypeface(null, Typeface.BOLD);
        body.addView(apiProxyLabel);
        a.gap(body, 6);

        final EditText apiProxyInput = buildField(a, getApiProxy(a), "留空直连官方接口（内置 DoH 解析）", false);
        body.addView(
                TvQrInputHelper.wrap(a, apiProxyInput, "TMDB API 反代域名"),
                new LinearLayout.LayoutParams(-1, -2));
        a.gap(body, 12);

        TextView imgProxyLabel = a.text("可选：TMDB 图片反代域名", 13f, MainActivity.WHITE);
        imgProxyLabel.setTypeface(null, Typeface.BOLD);
        body.addView(imgProxyLabel);
        a.gap(body, 6);

        final EditText imgProxyInput =
                buildField(a, getImageProxy(a), "留空直连官方图床（内置 DoH 解析）", false);
        body.addView(
                TvQrInputHelper.wrap(a, imgProxyInput, "TMDB 图片反代域名"),
                new LinearLayout.LayoutParams(-1, -2));
        a.gap(body, 10);

        final TextView testStatus = a.text("", 12.5f, 0xff93c5fd);
        testStatus.setVisibility(View.GONE);
        body.addView(testStatus);

        final Button testBtn =
                a.button(
                        "测试连接与 DoH 解析",
                        "tmdb-test-conn",
                        () -> {
                            String k = sanitizeApiKey(keyInput.getText().toString());
                            String ap = normalizeProxyBase(apiProxyInput.getText().toString());
                            if (k.isEmpty()) {
                                testStatus.setText("请先输入 TMDB API Key 再测试");
                                testStatus.setTextColor(0xfffca5a5);
                                testStatus.setVisibility(View.VISIBLE);
                                return;
                            }
                            testStatus.setText("正在通过 DoH / 双节点测试 TMDB 连通性…");
                            testStatus.setTextColor(0xff93c5fd);
                            testStatus.setVisibility(View.VISIBLE);
                            final int gen = a.generation;
                            a.worker.execute(
                                    () -> {
                                        final boolean ok = testConnectivity(k, ap);
                                        final String errDetail = getLastProbeError();
                                        a.ui.post(
                                                () -> {
                                                    if (a.isFinishing() || gen != a.generation)
                                                        return;
                                                    testStatus.setText(
                                                            ok
                                                                    ? "✓ 连接成功！TMDB"
                                                                            + " 配置接口响应正常（优先匹配高清无字海报）"
                                                                    : "✕ 连接失败或 Key 无效"
                                                                            + (errDetail.isEmpty()
                                                                                    ? ""
                                                                                    : "（"
                                                                                            + errDetail
                                                                                            + "）")
                                                                            + "，请检查 Key 或配置反代域名");
                                                    testStatus.setTextColor(
                                                            ok ? 0xff86efac : 0xfffca5a5);
                                                    testStatus.setVisibility(View.VISIBLE);
                                                });
                                    });
                        });
        LinearLayout.LayoutParams testLp = new LinearLayout.LayoutParams(-2, a.dp(40));
        testLp.topMargin = a.dp(4);
        body.addView(testBtn, testLp);

        new AppDialog.Builder(a)
                .setTitle("TMDB 高清剧照与官方艺术字")
                .setWide(true)
                .setView(body)
                .setPositiveButton(
                        "保存",
                        (d, w) -> {
                            saveConfig(
                                    a,
                                    keyInput.getText().toString(),
                                    apiProxyInput.getText().toString(),
                                    imgProxyInput.getText().toString());
                            a.toast(
                                    hasValidApiKey(a)
                                            ? "已保存 TMDB 高清剧照与 ClearLogo 配置"
                                            : "已保存（当前未启用 TMDB Key）");
                            if (onSaved != null) onSaved.run();
                        })
                .setNeutralButton(
                        "清空配置",
                        (d, w) -> {
                            saveConfig(a, "", "", "");
                            a.toast("已清空 TMDB 配置");
                            if (onSaved != null) onSaved.run();
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    private static EditText buildField(
            MainActivity a, String value, String hint, boolean password) {
        EditText et = new EditText(a);
        et.setSingleLine(true);
        et.setTextColor(MainActivity.WHITE);
        et.setHintTextColor(0x88ffffff);
        et.setTextSize(14f);
        et.setHint(hint);
        if (password) {
            et.setInputType(
                    InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        } else {
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        }
        et.setPadding(a.dp(12), a.dp(9), a.dp(12), a.dp(9));
        et.setBackground(a.bg(0x28ffffff, 10));
        if (value != null && !value.isEmpty()) {
            et.setText(value);
            et.setSelection(value.length());
        }
        return et;
    }

    private static String safeUrlEncode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception ignored) {
            return "";
        }
    }
}
