package com.pilipala.marcomovie;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Pure-JVM HTTP client for fnOS built-in media service ({@code trim.media} / 飞牛影视).
 *
 * <p>Implements the {@code /v/api/v1/*} endpoints with {@code Authx} MD5 request signing, automatic
 * single retry on transient {@code code == -2}, direct Range playback URLs, STRM direct links,
 * external subtitle downloads, and playback progress / watched-state reporting.
 */
final class FnosClient {
    static final String API_KEY = "NDzZTVxnRKP8Z0jXg1VAMonaG8akvh";
    static final String API_SECRET = "16CCEB3D-AB42-077D-36A1-F355324E4237";
    static final int DEFAULT_PORT = 5666;
    static final String CLIENT_TYPE = "web";
    static final String CLIENT_VERSION = "608";
    static final String COOKIE_RELAY = "mode=relay";
    static final String IMAGE_ACCOUNT_FRAGMENT = "mm-fnos=";
    private static final int MAX_JSON_BYTES = 8 * 1024 * 1024;
    private static final Random RNG = new SecureRandom();

    private static volatile SSLSocketFactory lanTrustAllFactory;
    private static final HostnameVerifier LAN_TRUST_HOST = (hostname, session) -> true;

    private FnosClient() {}

    static final class MediaDb {
        final String guid;
        final String title;
        final String poster;
        final String category;
        final int viewType;

        MediaDb(String guid, String title, String poster, String category, int viewType) {
            this.guid = guid;
            this.title = title;
            this.poster = poster;
            this.category = category;
            this.viewType = viewType;
        }
    }

    static final class MediaItem {
        final String guid;
        final String title;
        final String tvTitle;
        final String type;
        final String poster;
        final String backdrop;
        final String overview;
        final String voteAverage;
        final String airDate;
        final String ancestorName;
        final String parentGuid;
        final String mediaGuid;
        final String videoGuid;
        final String audioGuid;
        final String subtitleGuid;
        final int seasonNumber;
        final int episodeNumber;
        final int numberOfSeasons;
        final int numberOfEpisodes;
        final int watched;
        final int isFavorite;
        final long tsSeconds;
        final long durationSeconds;
        final int posterWidth;
        final int posterHeight;

        MediaItem(
                String guid,
                String title,
                String tvTitle,
                String type,
                String poster,
                String backdrop,
                String overview,
                String voteAverage,
                String airDate,
                String ancestorName,
                String parentGuid,
                String mediaGuid,
                String videoGuid,
                String audioGuid,
                String subtitleGuid,
                int seasonNumber,
                int episodeNumber,
                int numberOfSeasons,
                int numberOfEpisodes,
                int watched,
                int isFavorite,
                long tsSeconds,
                long durationSeconds,
                int posterWidth,
                int posterHeight) {
            this.guid = guid;
            this.title = title;
            this.tvTitle = tvTitle;
            this.type = type;
            this.poster = poster;
            this.backdrop = backdrop;
            this.overview = overview;
            this.voteAverage = voteAverage;
            this.airDate = airDate;
            this.ancestorName = ancestorName;
            this.parentGuid = parentGuid;
            this.mediaGuid = mediaGuid;
            this.videoGuid = videoGuid;
            this.audioGuid = audioGuid;
            this.subtitleGuid = subtitleGuid;
            this.seasonNumber = seasonNumber;
            this.episodeNumber = episodeNumber;
            this.numberOfSeasons = numberOfSeasons;
            this.numberOfEpisodes = numberOfEpisodes;
            this.watched = watched;
            this.isFavorite = isFavorite;
            this.tsSeconds = tsSeconds;
            this.durationSeconds = durationSeconds;
            this.posterWidth = posterWidth;
            this.posterHeight = posterHeight;
        }

        String displayTitle() {
            if (!tvTitle.isEmpty()) {
                if (episodeNumber > 0) {
                    return tvTitle + " 第" + episodeNumber + "集";
                }
                return tvTitle;
            }
            return title;
        }

        boolean isFolder() {
            return "Directory".equalsIgnoreCase(type) || "Folder".equalsIgnoreCase(type);
        }

        boolean isSeries() {
            return "TV".equalsIgnoreCase(type);
        }

        boolean isSeason() {
            return "Season".equalsIgnoreCase(type);
        }

        boolean isEpisode() {
            return "Episode".equalsIgnoreCase(type);
        }
    }

    static final class ItemPage {
        final List<MediaItem> items;
        final int total;

        ItemPage(List<MediaItem> items, int total) {
            this.items = items;
            this.total = total;
        }
    }

    static final class PlayInfo {
        final String guid;
        final String type;
        final String parentGuid;
        final String mediaGuid;
        final String videoGuid;
        final String audioGuid;
        final String subtitleGuid;
        final long tsSeconds;
        final long durationSeconds;
        final String title;
        final String tvTitle;
        final String overview;
        final String poster;
        final String backdrop;
        final int watched;
        final int isFavorite;
        final int seasonNumber;
        final int episodeNumber;
        final JSONObject rawItem;

        PlayInfo(
                String guid,
                String type,
                String parentGuid,
                String mediaGuid,
                String videoGuid,
                String audioGuid,
                String subtitleGuid,
                long tsSeconds,
                long durationSeconds,
                String title,
                String tvTitle,
                String overview,
                String poster,
                String backdrop,
                int watched,
                int isFavorite,
                int seasonNumber,
                int episodeNumber,
                JSONObject rawItem) {
            this.guid = guid;
            this.type = type;
            this.parentGuid = parentGuid;
            this.mediaGuid = mediaGuid;
            this.videoGuid = videoGuid;
            this.audioGuid = audioGuid;
            this.subtitleGuid = subtitleGuid;
            this.tsSeconds = tsSeconds;
            this.durationSeconds = durationSeconds;
            this.title = title;
            this.tvTitle = tvTitle;
            this.overview = overview;
            this.poster = poster;
            this.backdrop = backdrop;
            this.watched = watched;
            this.isFavorite = isFavorite;
            this.seasonNumber = seasonNumber;
            this.episodeNumber = episodeNumber;
            this.rawItem = rawItem;
        }
    }

    static final class SubtitleTrack {
        final String guid;
        final String title;
        final String language;
        final String codecName;
        final boolean external;
        final boolean isDefault;

        SubtitleTrack(
                String guid,
                String title,
                String language,
                String codecName,
                boolean external,
                boolean isDefault) {
            this.guid = guid;
            this.title = title;
            this.language = language;
            this.codecName = codecName;
            this.external = external;
            this.isDefault = isDefault;
        }
    }

    static final class StreamMeta {
        final String directLinkUrl;
        final boolean isStrm;
        final boolean isM3u8;
        final String resolution;
        final int bitrate;
        final long durationSeconds;
        final String fileName;
        final String cookieHeader;
        final List<SubtitleTrack> externalSubtitles;

        StreamMeta(
                String directLinkUrl,
                boolean isStrm,
                boolean isM3u8,
                String resolution,
                int bitrate,
                long durationSeconds,
                String fileName,
                String cookieHeader,
                List<SubtitleTrack> externalSubtitles) {
            this.directLinkUrl = directLinkUrl;
            this.isStrm = isStrm;
            this.isM3u8 = isM3u8;
            this.resolution = resolution;
            this.bitrate = bitrate;
            this.durationSeconds = durationSeconds;
            this.fileName = fileName;
            this.cookieHeader = cookieHeader;
            this.externalSubtitles = externalSubtitles;
        }
    }

    static String md5Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest =
                    md.digest((input == null ? "" : input).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                int v = b & 0xFF;
                if (v < 16) sb.append('0');
                sb.append(Integer.toHexString(v));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    static String generateNonce() {
        return String.valueOf(100000 + RNG.nextInt(900000));
    }

    static String genAuthx(String urlPath, String bodyOrQuery) {
        return genAuthx(urlPath, bodyOrQuery, generateNonce(), System.currentTimeMillis());
    }

    static String genAuthx(String urlPath, String bodyOrQuery, String nonce, long timestampMs) {
        String path = urlPath == null ? "" : urlPath;
        String dataMd5 = md5Hex(bodyOrQuery == null ? "" : bodyOrQuery);
        String ts = String.valueOf(timestampMs);
        String signStr =
                API_KEY + "_" + path + "_" + nonce + "_" + ts + "_" + dataMd5 + "_" + API_SECRET;
        return "nonce=" + nonce + "&timestamp=" + ts + "&sign=" + md5Hex(signStr);
    }

    /** Detects whether an address input is a bare fnOS FN ID (e.g. {@code myfnnas123}). */
    static boolean isFnId(String input) {
        if (input == null) return false;
        String trimmed = input.trim();
        int len = trimmed.length();
        if (len < 6 || len > 30) return false;
        for (int i = 0; i < len; i++) {
            char c = trimmed.charAt(i);
            boolean ok =
                    (c >= 'a' && c <= 'z')
                            || (c >= 'A' && c <= 'Z')
                            || (c >= '0' && c <= '9')
                            || c == '_'
                            || c == '-';
            if (!ok) return false;
        }
        return true;
    }

    /**
     * Extracts a bare lowercase FN ID from inputs such as {@code myfnid}, {@code 5ddd.com/myfnid},
     * or {@code myfnid.fnos.net}. Returns {@code ""} if the input is a LAN IP or custom domain
     * rather than an FN ID relay address.
     */
    static String extractFnId(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";
        if (isFnId(s)) return s.toLowerCase(Locale.ROOT);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= 0x20 || c == 0x7F) return "";
        }
        String candidate = s;
        String lower = candidate.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            if (candidate.contains("://")) return "";
            candidate = "https://" + candidate;
        }
        try {
            URI u = URI.create(candidate);
            if (u.getRawUserInfo() != null) return "";
            String rawAuth = u.getRawAuthority();
            if (rawAuth != null && rawAuth.indexOf('@') >= 0) return "";
            String host = u.getHost();
            int port = u.getPort();
            String path = u.getPath();
            if (host == null) {
                URL fallback = new URL(candidate);
                if (fallback.getUserInfo() != null) return "";
                host = fallback.getHost();
                port = fallback.getPort();
                path = fallback.getPath();
            }
            if (host == null || host.isEmpty()) return "";
            String hLow = host.toLowerCase(Locale.ROOT);
            if ("5ddd.com".equals(hLow) || hLow.endsWith(".5ddd.com")) {
                if (path != null && !path.contains("..")) {
                    String seg = path.replace('/', ' ').trim();
                    int sp = seg.indexOf(' ');
                    if (sp > 0) seg = seg.substring(0, sp).trim();
                    if (isFnId(seg)) return seg.toLowerCase(Locale.ROOT);
                }
                return "";
            }
            if (hLow.endsWith(".fnos.net") && port < 0) {
                String sub = host.substring(0, host.length() - ".fnos.net".length());
                if (isFnId(sub)) return sub.toLowerCase(Locale.ROOT);
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    static String fnIdRelayBaseUrl(String fnId) {
        if (!isFnId(fnId)) return "";
        return "https://" + fnId.trim().toLowerCase(Locale.ROOT) + ".fnos.net";
    }

    static boolean isFnosRelayHost(String host) {
        if (host == null) return false;
        String h = host.trim().toLowerCase(Locale.ROOT);
        return "fnos.net".equals(h) || h.endsWith(".fnos.net");
    }

    /** Strips CR/LF/NUL control characters to prevent HTTP header injection. */
    static String sanitizeHeaderValue(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        StringBuilder sb = null;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\r' || c == '\n' || c == '\0') {
                if (sb == null) {
                    sb = new StringBuilder(raw.length());
                    sb.append(raw, 0, i);
                }
            } else if (sb != null) {
                sb.append(c);
            }
        }
        return (sb != null ? sb.toString() : raw).trim();
    }

    /** Validates a fnOS item/media/subtitle GUID against path traversal and header injection. */
    static boolean isValidGuid(String guid) {
        if (guid == null) return false;
        String clean = guid.trim();
        if (clean.isEmpty() || clean.length() > 160 || clean.contains("..")) return false;
        for (int i = 0; i < clean.length(); i++) {
            char c = clean.charAt(i);
            if (c <= 0x20 || c == 0x7F || c == '/' || c == '\\' || c == '?' || c == '#' || c == '%'
                    || c == '@') {
                return false;
            }
        }
        return true;
    }

    /**
     * Normalizes a user-provided fnOS server address into {@code scheme://host[:port]} without
     * trailing {@code /} or {@code /v}. Bare LAN host/IP inputs default to {@code
     * http://<host>:5666}.
     */
    static String normalizeBaseUrl(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= 0x20 || c == 0x7F) return "";
        }
        String lower = s.toLowerCase(Locale.ROOT);
        boolean hadScheme = lower.startsWith("http://") || lower.startsWith("https://");
        if (!hadScheme) {
            if (s.contains("://")
                    || lower.startsWith("javascript:")
                    || lower.startsWith("file:")
                    || lower.startsWith("data:")
                    || lower.startsWith("content:")
                    || lower.startsWith("intent:")) {
                return "";
            }
            if (isFnId(s)) {
                return fnIdRelayBaseUrl(s);
            }
            String extractedFnId = extractFnId(s);
            if (!extractedFnId.isEmpty()
                    && (lower.startsWith("5ddd.com/") || lower.contains(".5ddd.com/"))) {
                return fnIdRelayBaseUrl(extractedFnId);
            }
            String hostProbe = s;
            int slash = hostProbe.indexOf('/');
            if (slash > 0) hostProbe = hostProbe.substring(0, slash);
            boolean relayDomain = !hostProbe.contains(":") && isFnosRelayHost(hostProbe);
            s = (relayDomain ? "https://" : "http://") + s;
            if (relayDomain) hadScheme = true;
        } else {
            String extractedFnId = extractFnId(s);
            if (!extractedFnId.isEmpty()
                    && (lower.contains("://5ddd.com/") || lower.contains(".5ddd.com/"))) {
                return fnIdRelayBaseUrl(extractedFnId);
            }
        }
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.toLowerCase(Locale.ROOT).endsWith("/v/api/v1")) {
            s = s.substring(0, s.length() - "/v/api/v1".length());
        } else if (s.toLowerCase(Locale.ROOT).endsWith("/v")) {
            s = s.substring(0, s.length() - 2);
        }
        try {
            URI uri = URI.create(s);
            if (uri.getRawUserInfo() != null) return "";
            String rawAuth = uri.getRawAuthority();
            if (rawAuth != null && rawAuth.indexOf('@') >= 0) return "";
            String scheme =
                    uri.getScheme() == null ? "http" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme)) return "";
            String host = uri.getHost();
            int port = uri.getPort();
            if (host == null || host.trim().isEmpty()) {
                URL fallback = new URL(s);
                if (fallback.getUserInfo() != null) return "";
                host = fallback.getHost();
                port = fallback.getPort();
            }
            if (host == null || host.trim().isEmpty()) return "";
            if (port > 65535) return "";
            if (port < 0 && !hadScheme) {
                port = DEFAULT_PORT;
            }
            String hostPart =
                    host.contains(":") && !host.startsWith("[") ? ("[" + host + "]") : host;
            return port > 0
                    ? (scheme + "://" + hostPart + ":" + port)
                    : (scheme + "://" + hostPart);
        } catch (Exception ignored) {
            return "";
        }
    }

    static Map<String, String> buildSignedHeaders(
            String token, String urlPath, String bodyOrQuery, String referer) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json");
        headers.put("Authx", genAuthx(urlPath, bodyOrQuery));
        headers.put("Cookie", COOKIE_RELAY);
        headers.put("x-trim-client", CLIENT_TYPE);
        headers.put("x-trim-client-version", CLIENT_VERSION);
        String cleanToken = sanitizeHeaderValue(token);
        if (!cleanToken.isEmpty()) {
            headers.put("Authorization", cleanToken);
        }
        String cleanReferer = sanitizeHeaderValue(referer);
        if (!cleanReferer.isEmpty()) {
            headers.put("Referer", cleanReferer);
        }
        return headers;
    }

    static String buildImageUrl(String baseUrl, String imagePath, int width, String accountId) {
        if (imagePath == null || imagePath.trim().isEmpty()) return "";
        String trimmed = sanitizeHeaderValue(imagePath);
        if (trimmed.isEmpty()) return "";
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return trimmed;
        }
        if (trimmed.contains("..")) return "";
        String cleanBase = normalizeBaseUrl(baseUrl);
        if (cleanBase.isEmpty()) return "";
        String p = trimmed.startsWith("/") ? trimmed : ("/" + trimmed);
        StringBuilder sb = new StringBuilder();
        sb.append(cleanBase).append("/v/api/v1/sys/img").append(p);
        if (width > 0) {
            sb.append(p.contains("?") ? "&w=" : "?w=").append(width);
        }
        String cleanAcct = sanitizeHeaderValue(accountId);
        if (!cleanAcct.isEmpty()) {
            sb.append('#').append(IMAGE_ACCOUNT_FRAGMENT).append(cleanAcct);
        }
        return sb.toString();
    }

    static String buildStreamRangeUrl(String baseUrl, String mediaGuid) {
        String cleanBase = normalizeBaseUrl(baseUrl);
        if (cleanBase.isEmpty() || !isValidGuid(mediaGuid)) return "";
        return cleanBase + "/v/api/v1/media/range/" + mediaGuid.trim();
    }

    static String buildSubtitleDownloadUrl(String baseUrl, String subtitleGuid) {
        String cleanBase = normalizeBaseUrl(baseUrl);
        if (cleanBase.isEmpty() || !isValidGuid(subtitleGuid)) return "";
        return cleanBase + "/v/api/v1/subtitle/dl/" + subtitleGuid.trim();
    }

    static final class LoginSession {
        final String baseUrl;
        final String token;

        LoginSession(String baseUrl, String token) {
            this.baseUrl = baseUrl == null ? "" : baseUrl;
            this.token = token == null ? "" : token;
        }
    }

    static String login(String baseUrl, String username, String password) throws IOException {
        return loginSession(baseUrl, username, password).token;
    }

    static LoginSession loginSession(String baseUrl, String username, String password)
            throws IOException {
        try {
            String cleanBase = normalizeBaseUrl(baseUrl);
            if (cleanBase.isEmpty()) throw new IOException("飞牛影视服务器地址无效");
            JSONObject body = new JSONObject();
            body.put("app_name", "trimemedia-web");
            body.put("username", username == null ? "" : username.trim());
            body.put("password", password == null ? "" : password);
            body.put("nonce", generateNonce());
            String[] resolvedBaseOut = new String[] {cleanBase};
            Object data =
                    requestDataWithBaseOut(
                            "POST",
                            cleanBase,
                            "/v/api/v1/login",
                            null,
                            body.toString(),
                            null,
                            null,
                            resolvedBaseOut);
            if (data instanceof JSONObject) {
                String token = ((JSONObject) data).optString("token", "").trim();
                if (!token.isEmpty()) {
                    String finalBase = normalizeBaseUrl(resolvedBaseOut[0]);
                    return new LoginSession(finalBase.isEmpty() ? cleanBase : finalBase, token);
                }
            }
            throw new IOException("飞牛影视登录未返回有效 Token");
        } catch (IOException io) {
            throw io;
        } catch (Exception e) {
            throw new IOException("飞牛影视登录失败：" + e.getMessage(), e);
        }
    }

    /**
     * Direct API login for fnOS FN IDs without requiring Android WebView or JS form autofill.
     * Connects directly to the {@code <fnid>.fnos.net} relay endpoint with {@code Cookie:
     * mode=relay} and {@code Authx} request signing.
     */
    static LoginSession loginFnId(String fnId, String username, String password)
            throws IOException {
        String cleanFnId = extractFnId(fnId);
        if (cleanFnId.isEmpty()) {
            throw new IOException("FN ID 格式无效");
        }
        String primaryBase = fnIdRelayBaseUrl(cleanFnId);
        return loginSession(primaryBase, username, password);
    }

    static String authWithCode(String baseUrl, String code) throws IOException {
        try {
            JSONObject body = new JSONObject();
            body.put("code", code == null ? "" : code.trim());
            Object data =
                    requestData(
                            "POST", baseUrl, "/v/api/v1/auth", null, body.toString(), null, null);
            if (data instanceof JSONObject) {
                String token = ((JSONObject) data).optString("token", "").trim();
                if (!token.isEmpty()) return token;
            }
            throw new IOException("飞牛影视 OAuth 认证未返回 Token");
        } catch (IOException io) {
            throw io;
        } catch (Exception e) {
            throw new IOException("飞牛影视 OAuth 认证失败：" + e.getMessage(), e);
        }
    }

    static List<MediaDb> listMediaDbs(String baseUrl, String token) throws IOException {
        Object data =
                requestData("GET", baseUrl, "/v/api/v1/mediadb/list", null, null, token, null);
        List<MediaDb> out = new ArrayList<>();
        if (data instanceof JSONArray) {
            JSONArray arr = (JSONArray) data;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String guid = safeStr(o, "guid");
                if (guid.isEmpty()) continue;
                String title = safeStr(o, "title");
                if (title.isEmpty()) title = "媒体库 " + (out.size() + 1);
                String poster = safeStr(o, "poster");
                if (poster.isEmpty()) {
                    JSONArray posters = o.optJSONArray("posters");
                    if (posters != null && posters.length() > 0) {
                        poster = safeArrStr(posters, 0);
                    }
                }
                out.add(
                        new MediaDb(
                                guid,
                                title,
                                poster,
                                safeStr(o, "category"),
                                o.optInt("view_type", 0)));
            }
        }
        return out;
    }

    static ItemPage listItems(
            String baseUrl,
            String token,
            String ancestorGuid,
            String parentGuid,
            List<String> types,
            boolean excludeGrouped,
            String sortColumn,
            String sortType,
            int page,
            int pageSize)
            throws IOException {
        try {
            JSONObject body = new JSONObject();
            if (ancestorGuid != null && !ancestorGuid.trim().isEmpty()) {
                body.put("ancestor_guid", ancestorGuid.trim());
            }
            if (parentGuid != null && !parentGuid.trim().isEmpty()) {
                body.put("parent_guid", parentGuid.trim());
            }
            JSONArray typeArr = new JSONArray();
            if (types != null && !types.isEmpty()) {
                for (String t : types) {
                    if (t != null && !t.isEmpty()) typeArr.put(t);
                }
            } else {
                typeArr.put("Movie").put("TV").put("Directory").put("Video");
            }
            body.put("tags", new JSONObject().put("type", typeArr));
            body.put("exclude_grouped_video", excludeGrouped ? 1 : 0);
            body.put(
                    "sort_column",
                    sortColumn == null || sortColumn.isEmpty() ? "create_time" : sortColumn);
            body.put("sort_type", sortType == null || sortType.isEmpty() ? "DESC" : sortType);
            body.put("page", Math.max(1, page));
            body.put("page_size", Math.max(1, Math.min(200, pageSize)));
            Object data =
                    requestData(
                            "POST",
                            baseUrl,
                            "/v/api/v1/item/list",
                            null,
                            body.toString(),
                            token,
                            null);
            List<MediaItem> items = new ArrayList<>();
            int total = 0;
            if (data instanceof JSONObject) {
                JSONObject obj = (JSONObject) data;
                total = obj.optInt("total", 0);
                JSONArray arr = obj.optJSONArray("list");
                parseMediaItemArray(arr, items);
                if (total <= 0) total = items.size();
            } else if (data instanceof JSONArray) {
                parseMediaItemArray((JSONArray) data, items);
                total = items.size();
            }
            return new ItemPage(items, total);
        } catch (IOException io) {
            throw io;
        } catch (Exception e) {
            throw new IOException("获取飞牛影视条目列表失败：" + e.getMessage(), e);
        }
    }

    static JSONObject getItem(String baseUrl, String token, String guid) throws IOException {
        String cleanGuid = requireGuid(guid);
        Object data =
                requestData("GET", baseUrl, "/v/api/v1/item/" + cleanGuid, null, null, token, null);
        return data instanceof JSONObject ? (JSONObject) data : new JSONObject();
    }

    static List<MediaItem> listSeasons(String baseUrl, String token, String tvGuid)
            throws IOException {
        String cleanGuid = requireGuid(tvGuid);
        Object data =
                requestData(
                        "GET",
                        baseUrl,
                        "/v/api/v1/season/list/" + cleanGuid,
                        null,
                        null,
                        token,
                        null);
        List<MediaItem> out = new ArrayList<>();
        if (data instanceof JSONArray) {
            parseMediaItemArray((JSONArray) data, out);
        } else if (data instanceof JSONObject) {
            parseMediaItemArray(((JSONObject) data).optJSONArray("list"), out);
        }
        return out;
    }

    static List<MediaItem> listEpisodes(String baseUrl, String token, String seasonGuid)
            throws IOException {
        String cleanGuid = requireGuid(seasonGuid);
        Object data =
                requestData(
                        "GET",
                        baseUrl,
                        "/v/api/v1/episode/list/" + cleanGuid,
                        null,
                        null,
                        token,
                        null);
        List<MediaItem> out = new ArrayList<>();
        if (data instanceof JSONArray) {
            parseMediaItemArray((JSONArray) data, out);
        } else if (data instanceof JSONObject) {
            parseMediaItemArray(((JSONObject) data).optJSONArray("list"), out);
        }
        return out;
    }

    static List<MediaItem> listContinueWatching(String baseUrl, String token) throws IOException {
        Object data = requestData("GET", baseUrl, "/v/api/v1/play/list", null, null, token, null);
        List<MediaItem> out = new ArrayList<>();
        if (data instanceof JSONArray) {
            parseMediaItemArray((JSONArray) data, out);
        } else if (data instanceof JSONObject) {
            parseMediaItemArray(((JSONObject) data).optJSONArray("list"), out);
        }
        return out;
    }

    static List<MediaItem> listFavorites(String baseUrl, String token, int page, int pageSize)
            throws IOException {
        try {
            JSONObject body = new JSONObject();
            body.put("page", Math.max(1, page));
            body.put("page_size", Math.max(1, Math.min(200, pageSize)));
            Object data =
                    requestData(
                            "POST",
                            baseUrl,
                            "/v/api/v1/favorite/list",
                            null,
                            body.toString(),
                            token,
                            null);
            List<MediaItem> out = new ArrayList<>();
            if (data instanceof JSONObject) {
                parseMediaItemArray(((JSONObject) data).optJSONArray("list"), out);
            } else if (data instanceof JSONArray) {
                parseMediaItemArray((JSONArray) data, out);
            }
            return out;
        } catch (IOException io) {
            throw io;
        } catch (Exception e) {
            throw new IOException("获取飞牛影视收藏失败：" + e.getMessage(), e);
        }
    }

    static boolean setFavorite(String baseUrl, String token, String itemGuid, boolean favorite)
            throws IOException {
        try {
            JSONObject body = new JSONObject().put("item_guid", requireGuid(itemGuid));
            requestData(
                    favorite ? "PUT" : "DELETE",
                    baseUrl,
                    "/v/api/v1/item/favorite",
                    null,
                    body.toString(),
                    token,
                    null);
            return true;
        } catch (IOException io) {
            throw io;
        } catch (Exception e) {
            throw new IOException("更新飞牛影视收藏失败：" + e.getMessage(), e);
        }
    }

    static List<MediaItem> search(String baseUrl, String token, String query) throws IOException {
        String kw = query == null ? "" : query.trim();
        if (kw.isEmpty()) return Collections.emptyList();
        String encoded = URLEncoder.encode(kw, "UTF-8").replace("+", "%20");
        Object data =
                requestData(
                        "GET", baseUrl, "/v/api/v1/search/list", "q=" + encoded, null, token, null);
        List<MediaItem> out = new ArrayList<>();
        if (data instanceof JSONArray) {
            parseMediaItemArray((JSONArray) data, out);
        } else if (data instanceof JSONObject) {
            parseMediaItemArray(((JSONObject) data).optJSONArray("list"), out);
        }
        return out;
    }

    static PlayInfo getPlayInfo(String baseUrl, String token, String itemGuid) throws IOException {
        try {
            JSONObject body = new JSONObject().put("item_guid", requireGuid(itemGuid));
            Object data =
                    requestData(
                            "POST",
                            baseUrl,
                            "/v/api/v1/play/info",
                            null,
                            body.toString(),
                            token,
                            null);
            if (!(data instanceof JSONObject)) {
                throw new IOException("飞牛影视未返回播放信息");
            }
            JSONObject obj = (JSONObject) data;
            JSONObject item = obj.optJSONObject("item");
            String poster = "";
            String backdrop = "";
            String title = "";
            String tvTitle = "";
            String overview = "";
            long duration = 0L;
            int watched = 0;
            int isFav = 0;
            int seasonNum = 0;
            int epNum = 0;
            if (item != null) {
                poster =
                        firstNonEmpty(
                                safeStr(item, "posters"),
                                safeStr(item, "poster"),
                                safeStr(item, "still_path"));
                backdrop = firstNonEmpty(safeStr(item, "backdrops"), poster);
                title = safeStr(item, "title");
                tvTitle = safeStr(item, "tv_title");
                overview = safeStr(item, "overview");
                duration = item.optLong("duration", 0L);
                if (duration <= 0L) duration = item.optInt("runtime", 0) * 60L;
                watched = item.optInt("watched", 0);
                isFav = item.optInt("is_favorite", 0);
                seasonNum = item.optInt("season_number", 0);
                epNum = item.optInt("episode_number", 0);
            }
            return new PlayInfo(
                    firstNonEmpty(safeStr(obj, "guid"), itemGuid),
                    safeStr(obj, "type"),
                    safeStr(obj, "parent_guid"),
                    safeStr(obj, "media_guid"),
                    safeStr(obj, "video_guid"),
                    safeStr(obj, "audio_guid"),
                    safeStr(obj, "subtitle_guid"),
                    obj.optLong("ts", 0L),
                    duration,
                    title,
                    tvTitle,
                    overview,
                    poster,
                    backdrop,
                    watched,
                    isFav,
                    seasonNum,
                    epNum,
                    item);
        } catch (IOException io) {
            throw io;
        } catch (Exception e) {
            throw new IOException("获取飞牛影视播放信息失败：" + e.getMessage(), e);
        }
    }

    static StreamMeta getStream(String baseUrl, String token, String mediaGuid, String username)
            throws IOException {
        try {
            JSONObject body = new JSONObject();
            JSONObject hdr = new JSONObject();
            hdr.put(
                    "User-Agent",
                    new JSONArray()
                            .put("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"));
            body.put("header", hdr);
            body.put("level", 1);
            body.put("media_guid", requireGuid(mediaGuid));
            body.put("ip", md5Hex(username == null || username.isEmpty() ? "video" : username));
            body.put("nonce", generateNonce());
            Object data =
                    requestData(
                            "POST",
                            baseUrl,
                            "/v/api/v1/stream",
                            null,
                            body.toString(),
                            token,
                            null);
            if (!(data instanceof JSONObject)) {
                return new StreamMeta(
                        "",
                        false,
                        false,
                        "",
                        0,
                        0L,
                        "",
                        "",
                        Collections.<SubtitleTrack>emptyList());
            }
            JSONObject obj = (JSONObject) data;
            JSONObject vs = obj.optJSONObject("video_stream");
            JSONObject fs = obj.optJSONObject("file_stream");
            int bitrate = vs != null ? vs.optInt("bps", 0) : 0;
            int width = vs != null ? vs.optInt("width", 0) : 0;
            int height = vs != null ? vs.optInt("height", 0) : 0;
            long duration = vs != null ? vs.optLong("duration", 0L) : 0L;
            String fileName = fs != null ? safeStr(fs, "file_name") : "";
            String filePath = fs != null ? safeStr(fs, "path") : "";
            if (duration <= 0L && fs != null) duration = fs.optLong("duration", 0L);
            boolean isStrm =
                    filePath.toLowerCase(Locale.ROOT).endsWith(".strm")
                            || fileName.toLowerCase(Locale.ROOT).endsWith(".strm");
            String resolution =
                    height > 0
                            ? (height >= 2000 ? "4K" : height + "p")
                            : (width > 0 ? width + "w" : "");

            String directUrl = "";
            boolean isM3u8 = false;
            JSONArray dlqs = obj.optJSONArray("direct_link_qualities");
            if (isStrm && dlqs != null && dlqs.length() > 0) {
                for (int i = 0; i < dlqs.length(); i++) {
                    JSONObject q = dlqs.optJSONObject(i);
                    if (q == null) continue;
                    String u = sanitizeHeaderValue(safeStr(q, "url").replace("\\u0026", "&"));
                    if (u.startsWith("http://") || u.startsWith("https://")) {
                        directUrl = u;
                        isM3u8 = q.optBoolean("is_m3u8", false) || u.contains(".m3u8");
                        String qRes = safeStr(q, "resolution");
                        if (!qRes.isEmpty()) resolution = qRes;
                        if (bitrate <= 0) bitrate = q.optInt("bitrate", 0);
                        break;
                    }
                }
            }

            String cookieHeader = "";
            JSONObject respHeader = obj.optJSONObject("header");
            if (respHeader != null) {
                JSONArray cookies = respHeader.optJSONArray("Cookie");
                if (cookies != null && cookies.length() > 0) {
                    StringBuilder cb = new StringBuilder();
                    for (int i = 0; i < cookies.length(); i++) {
                        String c = sanitizeHeaderValue(safeArrStr(cookies, i));
                        if (!c.isEmpty()) {
                            if (cb.length() > 0) cb.append("; ");
                            cb.append(c);
                        }
                    }
                    cookieHeader = cb.toString();
                }
            }

            List<SubtitleTrack> extSubs = new ArrayList<>();
            JSONArray subs = obj.optJSONArray("subtitle_streams");
            if (subs != null) {
                for (int i = 0; i < subs.length(); i++) {
                    JSONObject s = subs.optJSONObject(i);
                    if (s == null) continue;
                    String sGuid = safeStr(s, "guid");
                    boolean external = s.optInt("is_external", 0) == 1;
                    if (!sGuid.isEmpty() && external) {
                        extSubs.add(
                                new SubtitleTrack(
                                        sGuid,
                                        safeStr(s, "title"),
                                        safeStr(s, "language"),
                                        safeStr(s, "codec_name"),
                                        true,
                                        s.optInt("is_default", 0) == 1));
                    }
                }
            }

            return new StreamMeta(
                    directUrl,
                    isStrm,
                    isM3u8,
                    resolution,
                    bitrate,
                    duration,
                    fileName,
                    cookieHeader,
                    extSubs);
        } catch (IOException io) {
            throw io;
        } catch (Exception e) {
            throw new IOException("获取飞牛影视流信息失败：" + e.getMessage(), e);
        }
    }

    static void recordPlayStatus(
            String baseUrl,
            String token,
            String itemGuid,
            String mediaGuid,
            String videoGuid,
            String audioGuid,
            String subtitleGuid,
            String resolution,
            int bitrate,
            long tsSeconds,
            long durationSeconds)
            throws IOException {
        try {
            String cleanBase = normalizeBaseUrl(baseUrl);
            String cleanItemGuid = requireGuid(itemGuid);
            String cleanMediaGuid = sanitizeHeaderValue(mediaGuid);
            JSONObject body = new JSONObject();
            body.put("item_guid", cleanItemGuid);
            body.put("media_guid", cleanMediaGuid);
            body.put("video_guid", videoGuid == null ? "" : videoGuid);
            body.put("audio_guid", audioGuid == null ? "" : audioGuid);
            body.put(
                    "subtitle_guid",
                    subtitleGuid == null || subtitleGuid.isEmpty() ? "_no_display_" : subtitleGuid);
            body.put("resolution", resolution == null ? "" : resolution);
            body.put("bitrate", Math.max(0, bitrate));
            body.put("ts", Math.max(0L, tsSeconds));
            body.put("duration", Math.max(0L, durationSeconds));
            String referer =
                    cleanBase + "/v/video/" + cleanItemGuid + "?media_guid=" + cleanMediaGuid;
            requestData(
                    "POST",
                    cleanBase,
                    "/v/api/v1/play/record",
                    null,
                    body.toString(),
                    token,
                    referer);
        } catch (IOException io) {
            throw io;
        } catch (Exception e) {
            throw new IOException("同步飞牛影视进度失败：" + e.getMessage(), e);
        }
    }

    static void setWatched(String baseUrl, String token, String itemGuid, boolean watched)
            throws IOException {
        try {
            JSONObject body = new JSONObject();
            body.put("item_guid", requireGuid(itemGuid));
            body.put("watched", watched ? 1 : 0);
            requestData(
                    "POST", baseUrl, "/v/api/v1/item/watched", null, body.toString(), token, null);
        } catch (IOException io) {
            throw io;
        } catch (Exception e) {
            throw new IOException("更新飞牛影视已看状态失败：" + e.getMessage(), e);
        }
    }

    static final class ServiceBusinessException extends IOException {
        final int errorCode;

        ServiceBusinessException(int errorCode, String message) {
            super(message);
            this.errorCode = errorCode;
        }
    }

    static Object requestData(
            String method,
            String baseUrl,
            String urlPath,
            String rawQuery,
            String jsonBody,
            String token,
            String referer)
            throws IOException {
        return requestDataWithBaseOut(
                method, baseUrl, urlPath, rawQuery, jsonBody, token, referer, null);
    }

    private static Object requestDataWithBaseOut(
            String method,
            String baseUrl,
            String urlPath,
            String rawQuery,
            String jsonBody,
            String token,
            String referer,
            String[] resolvedBaseOut)
            throws IOException {
        String cleanBase = normalizeBaseUrl(baseUrl);
        if (cleanBase.isEmpty()) throw new IOException("飞牛影视服务器地址无效");
        String path = urlPath.startsWith("/") ? urlPath : ("/" + urlPath);
        String signData = jsonBody != null ? jsonBody : (rawQuery != null ? rawQuery : "");

        IOException lastErr = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            String rawResp =
                    executeSignedHttpWithRedirects(
                            method,
                            cleanBase,
                            path,
                            rawQuery,
                            jsonBody,
                            signData,
                            token,
                            referer,
                            resolvedBaseOut);
            if (rawResp == null || rawResp.trim().isEmpty()) {
                return null;
            }
            try {
                JSONObject env = new JSONObject(rawResp);
                int code = env.optInt("code", 0);
                if (code == -2 && attempt == 0) {
                    continue;
                }
                if (code != 0) {
                    String msg = safeStr(env, "msg");
                    throw new ServiceBusinessException(
                            code, msg.isEmpty() ? ("飞牛影视服务返回错误（code=" + code + "）") : msg);
                }
                return env.opt("data");
            } catch (IOException io) {
                lastErr = io;
                break;
            } catch (Exception parseErr) {
                throw new IOException("飞牛影视返回格式异常", parseErr);
            }
        }
        throw lastErr != null ? lastErr : new IOException("飞牛影视请求失败");
    }

    private static String executeSignedHttpWithRedirects(
            String method,
            String initialBaseUrl,
            String initialPath,
            String initialRawQuery,
            String jsonBody,
            String initialSignData,
            String token,
            String referer,
            String[] resolvedBaseOut)
            throws IOException {
        String curMethod = method;
        String curBase = initialBaseUrl;
        String curPath = initialPath;
        String curQuery = initialRawQuery;
        String curBody = jsonBody;
        String curSignData = initialSignData;

        for (int hop = 0; hop <= 5; hop++) {
            String fullUrl =
                    curBase
                            + curPath
                            + (curQuery != null && !curQuery.isEmpty() ? ("?" + curQuery) : "");
            Map<String, String> headers = buildSignedHeaders(token, curPath, curSignData, referer);
            URL url = new URL(fullUrl);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            if (conn instanceof HttpsURLConnection
                    && BlurayIsoProxy.HttpRangeIsoReader.isPrivateOrLoopbackHost(url.getHost())) {
                applyLanTrust((HttpsURLConnection) conn);
            }
            conn.setConnectTimeout(10_000);
            conn.setReadTimeout(15_000);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod(curMethod);
            for (Map.Entry<String, String> e : headers.entrySet()) {
                String k = sanitizeHeaderValue(e.getKey());
                String v = sanitizeHeaderValue(e.getValue());
                if (!k.isEmpty() && !v.isEmpty()) {
                    conn.setRequestProperty(k, v);
                }
            }
            RequestScope.attach(conn);
            try {
                if (curBody != null
                        && ("POST".equals(curMethod)
                                || "PUT".equals(curMethod)
                                || "DELETE".equals(curMethod))) {
                    conn.setDoOutput(true);
                    byte[] payload = curBody.getBytes(StandardCharsets.UTF_8);
                    conn.setFixedLengthStreamingMode(payload.length);
                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(payload);
                    }
                }
                int status = conn.getResponseCode();
                if (status == 301
                        || status == 302
                        || status == 303
                        || status == 307
                        || status == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null || loc.trim().isEmpty() || hop == 5) {
                        throw new IOException("飞牛影视重定向无效（HTTP " + status + "）");
                    }
                    URL target = new URL(url, loc.trim());
                    String proto =
                            target.getProtocol() == null
                                    ? ""
                                    : target.getProtocol().toLowerCase(Locale.ROOT);
                    if ((!"http".equals(proto) && !"https".equals(proto))
                            || target.getUserInfo() != null) {
                        throw new IOException("飞牛影视重定向地址不受信任");
                    }
                    if ("https".equalsIgnoreCase(url.getProtocol()) && !"https".equals(proto)) {
                        throw new IOException("飞牛影视重定向禁止从 HTTPS 降级至 HTTP");
                    }
                    String targetHost = target.getHost();
                    String targetHostLower =
                            targetHost == null ? "" : targetHost.toLowerCase(Locale.ROOT);
                    String sourceFnId = extractFnId(curBase);
                    boolean sameHost =
                            targetHost != null && targetHost.equalsIgnoreCase(url.getHost());
                    boolean trustedFnosRedirect =
                            sameHost
                                    || ("https".equals(proto)
                                            && !sourceFnId.isEmpty()
                                            && isFnosRelayHost(url.getHost())
                                            && isFnosRelayHost(targetHostLower)
                                            && (targetHostLower.equals(sourceFnId + ".fnos.net")
                                                    || targetHostLower.startsWith(
                                                            sourceFnId + ".")));
                    if (!trustedFnosRedirect && token != null && !token.isEmpty()) {
                        throw new IOException("飞牛影视跨域名重定向已拦截（" + targetHost + "）");
                    }
                    int tp = target.getPort();
                    curBase = proto + "://" + targetHost + (tp > 0 ? (":" + tp) : "");
                    String tpPath = target.getPath();
                    if (tpPath == null
                            || tpPath.isEmpty()
                            || "/".equals(tpPath)
                            || "/v".equals(tpPath)
                            || "/v/".equals(tpPath)) {
                        // Entry relay redirected root/gateway to the target fnOS origin; keep API
                        // path & method
                    } else {
                        curPath = tpPath;
                        curQuery = target.getQuery();
                        if (status == 303) {
                            curMethod = "GET";
                            curBody = null;
                        }
                        curSignData =
                                curBody != null ? curBody : (curQuery != null ? curQuery : "");
                    }
                    if (resolvedBaseOut != null && resolvedBaseOut.length > 0) {
                        resolvedBaseOut[0] = curBase;
                    }
                    continue;
                }
                if (status == 401 || status == 403) {
                    throw new AuthExpiredException("飞牛影视登录已过期或无权限（HTTP " + status + "）");
                }
                InputStream stream =
                        status >= 200 && status < 300
                                ? conn.getInputStream()
                                : conn.getErrorStream();
                String text = readStreamUtf8(stream, MAX_JSON_BYTES);
                if (status < 200 || status >= 300) {
                    throw new IOException("飞牛影视请求失败（HTTP " + status + "）");
                }
                if (resolvedBaseOut != null && resolvedBaseOut.length > 0) {
                    resolvedBaseOut[0] = curBase;
                }
                return text;
            } finally {
                RequestScope.detach(conn);
                conn.disconnect();
            }
        }
        throw new IOException("飞牛影视重定向次数过多");
    }

    static final class AuthExpiredException extends IOException {
        AuthExpiredException(String msg) {
            super(msg);
        }
    }

    private static String readStreamUtf8(InputStream in, int maxBytes) throws IOException {
        if (in == null) return "";
        try (InputStream src = in;
                ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            int total = 0;
            while ((n = src.read(buf)) >= 0) {
                total += n;
                if (total > maxBytes) throw new IOException("飞牛影视响应过大");
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void applyLanTrust(HttpsURLConnection conn) {
        try {
            SSLSocketFactory factory = lanTrustAllFactory;
            if (factory == null) {
                TrustManager[] trustAll =
                        new TrustManager[] {
                            new X509TrustManager() {
                                @Override
                                public void checkClientTrusted(
                                        X509Certificate[] chain, String authType) {}

                                @Override
                                public void checkServerTrusted(
                                        X509Certificate[] chain, String authType) {}

                                @Override
                                public X509Certificate[] getAcceptedIssuers() {
                                    return new X509Certificate[0];
                                }
                            }
                        };
                SSLContext sc = SSLContext.getInstance("TLS");
                sc.init(null, trustAll, new SecureRandom());
                factory = sc.getSocketFactory();
                lanTrustAllFactory = factory;
            }
            conn.setSSLSocketFactory(factory);
            conn.setHostnameVerifier(LAN_TRUST_HOST);
        } catch (Throwable ignored) {
        }
    }

    static void parseMediaItemArray(JSONArray arr, List<MediaItem> out) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            MediaItem item = parseMediaItem(o);
            if (item != null) out.add(item);
        }
    }

    static MediaItem parseMediaItem(JSONObject o) {
        if (o == null) return null;
        String guid = safeStr(o, "guid");
        if (guid.isEmpty()) return null;
        String poster =
                firstNonEmpty(
                        safeStr(o, "poster"), safeStr(o, "posters"), safeStr(o, "still_path"));
        String backdrop = firstNonEmpty(safeStr(o, "backdrops"), safeStr(o, "backdrop"), poster);
        long dur = o.optLong("duration", 0L);
        if (dur <= 0L) dur = o.optInt("runtime", 0) * 60L;
        return new MediaItem(
                guid,
                safeStr(o, "title"),
                safeStr(o, "tv_title"),
                safeStr(o, "type"),
                poster,
                backdrop,
                safeStr(o, "overview"),
                safeStr(o, "vote_average"),
                firstNonEmpty(safeStr(o, "air_date"), safeStr(o, "release_date")),
                firstNonEmpty(safeStr(o, "ancestor_name"), safeStr(o, "parent_title")),
                safeStr(o, "parent_guid"),
                safeStr(o, "media_guid"),
                safeStr(o, "video_guid"),
                safeStr(o, "audio_guid"),
                safeStr(o, "subtitle_guid"),
                o.optInt("season_number", 0),
                o.optInt("episode_number", 0),
                o.optInt("number_of_seasons", o.optInt("local_number_of_seasons", 0)),
                o.optInt("number_of_episodes", o.optInt("local_number_of_episodes", 0)),
                o.optInt("watched", 0),
                o.optInt("is_favorite", 0),
                o.optLong("ts", 0L),
                dur,
                o.optInt("poster_width", 0),
                o.optInt("poster_height", 0));
    }

    private static String requireGuid(String guid) throws IOException {
        if (!isValidGuid(guid)) {
            throw new IOException("飞牛影视资源编号无效");
        }
        return guid.trim();
    }

    static String safeStr(JSONObject obj, String key) {
        if (obj == null || key == null || obj.isNull(key)) return "";
        Object val = obj.opt(key);
        if (val == null || val == JSONObject.NULL) return "";
        String s = String.valueOf(val).trim();
        return "null".equalsIgnoreCase(s) ? "" : s;
    }

    private static String safeArrStr(JSONArray arr, int idx) {
        if (arr == null || idx < 0 || idx >= arr.length() || arr.isNull(idx)) return "";
        Object val = arr.opt(idx);
        if (val == null || val == JSONObject.NULL) return "";
        String s = String.valueOf(val).trim();
        return "null".equalsIgnoreCase(s) ? "" : s;
    }

    static String firstNonEmpty(String... values) {
        if (values == null) return "";
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return "";
    }
}
