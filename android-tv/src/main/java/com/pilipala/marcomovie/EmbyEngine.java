package com.pilipala.marcomovie;

import android.content.Context;

import com.pilipala.emby.*;

import org.json.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

final class EmbyEngine implements SourceEngine {
    private static final int DV_PROBE_CACHE_MAX = 256;
    private static final int EPISODE_VERSIONS_CACHE_MAX = 512;
    private static final int DETAIL_PAGE_LIMIT = 100;
    private static final int DETAIL_MAX_BYTES = 8 * 1024 * 1024;
    private static final Pattern DV_P5_TEXT_PATTERN =
            Pattern.compile(
                    "(?:dvhe|dvh1)\\.0?5\\b|\\bprofile\\s*5\\b|\\bdv\\s*p5\\b",
                    Pattern.CASE_INSENSITIVE);
    private static final ConcurrentHashMap<String, Boolean> DV_P5_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, List<EmbyMediaSourcePicker.SourceVariant>>
            EPISODE_VERSIONS_CACHE = new ConcurrentHashMap<>();

    private static final class EmbySession {
        final String base;
        final String user;
        final String token;
        final String device;
        final String account;
        final String userAgent;

        EmbySession(
                String base,
                String user,
                String token,
                String device,
                String account,
                String userAgent) {
            this.base = base;
            this.user = user;
            this.token = token;
            this.device = device;
            this.account = account;
            this.userAgent = sanitizeEmbyUserAgent(userAgent);
        }

        String effectiveUserAgent() {
            return userAgent.isEmpty() ? "MarcoMovie/1.0" : userAgent;
        }

        String authHeader() {
            return buildEmbyAuthHeader(userAgent, device, token);
        }
    }

    static String sanitizeEmbyUserAgent(String rawUa) {
        if (rawUa == null) return "";
        String cleaned = rawUa.replace('\r', ' ').replace('\n', ' ').replace('"', '\'').trim();
        if (cleaned.length() > 256) cleaned = cleaned.substring(0, 256).trim();
        return cleaned;
    }

    private static String sanitizeEmbyHeaderAttr(String raw) {
        if (raw == null) return "";
        String cleaned =
                raw.replace('\r', ' ')
                        .replace('\n', ' ')
                        .replace('"', '\'')
                        .replace("\\", "")
                        .trim();
        if (cleaned.length() > 256) cleaned = cleaned.substring(0, 256).trim();
        return cleaned;
    }

    static String deriveEmbyClientName(String userAgent) {
        String ua = sanitizeEmbyUserAgent(userAgent);
        if (ua.isEmpty()) return "Marco Movie";
        String lower = ua.toLowerCase(Locale.ROOT);
        if (lower.contains("senplayer")) return "SenPlayer";
        if (lower.contains("infuse")) return "Infuse-Direct";
        if (lower.contains("vidhub")) return "VidHub";
        if (lower.contains("forward")) return "Forward";
        if (lower.contains("afusekt")) return "AfuseKt";
        if (lower.contains("yamby")) return "Yamby";
        if (lower.contains("hills")) return "Hills";
        if (lower.contains("fileball")) return "Fileball";
        int slash = ua.indexOf('/');
        String head = sanitizeEmbyHeaderAttr(slash > 0 ? ua.substring(0, slash) : ua);
        if (head.length() >= 2
                && head.length() <= 40
                && !head.toLowerCase(Locale.ROOT).startsWith("mozilla")) {
            return head;
        }
        return "Marco Movie";
    }

    static String buildEmbyAuthHeader(String userAgent, String device, String token) {
        String client = sanitizeEmbyHeaderAttr(deriveEmbyClientName(userAgent));
        if (client.isEmpty()) client = "Marco Movie";
        String dev = sanitizeEmbyHeaderAttr(device);
        if (dev.isEmpty()) dev = "marco-tv";
        String tok = sanitizeEmbyHeaderAttr(token);
        return "MediaBrowser Client=\""
                + client
                + "\", Device=\"Android\", DeviceId=\""
                + dev
                + "\", Version=\"1.0.0\""
                + (tok.isEmpty() ? "" : ", Token=\"" + tok + "\"");
    }

    static JSONObject loginWithOptionalUserAgent(
            String address, String name, String password, String device, String rawUserAgent)
            throws Exception {
        String customUa = sanitizeEmbyUserAgent(rawUserAgent);
        if (customUa.isEmpty()) {
            return EmbyLibrary.login(address, name, password, device);
        }
        String trimmed = address == null ? "" : address.trim().replaceAll("/+$", "");
        if (trimmed.isEmpty()) throw new IOException("请输入 Emby 服务器地址");
        boolean rawHasScheme = trimmed.matches("^[a-zA-Z][a-zA-Z0-9+.-]*://.*");
        String bareRoot = rawHasScheme ? trimmed : ("http://" + trimmed);
        int webIdx = bareRoot.toLowerCase(Locale.US).indexOf("/web/");
        if (webIdx > 0) bareRoot = bareRoot.substring(0, webIdx).replaceAll("/+$", "");
        else if (bareRoot.toLowerCase(Locale.US).endsWith("/web")) {
            bareRoot = bareRoot.substring(0, bareRoot.length() - 4).replaceAll("/+$", "");
        }
        boolean userSpecifiedEmby = bareRoot.toLowerCase(Locale.US).endsWith("/emby");
        List<String> candidates = new ArrayList<>();
        if (userSpecifiedEmby) {
            candidates.add(bareRoot);
        } else {
            candidates.add(bareRoot + "/emby");
            candidates.add(bareRoot);
        }
        URL bareUrl = new URL(bareRoot);
        if (!rawHasScheme
                && bareUrl.getPort() < 0
                && "http".equalsIgnoreCase(bareUrl.getProtocol())) {
            String host8096 =
                    new URL("http", bareUrl.getHost(), 8096, bareUrl.getPath())
                            .toExternalForm()
                            .replaceAll("/+$", "");
            if (!userSpecifiedEmby) candidates.add(host8096 + "/emby");
            candidates.add(host8096);
        }
        JSONObject authBody =
                new JSONObject()
                        .put("Username", name == null ? "" : name)
                        .put("Pw", password == null ? "" : password);
        String activeBase = candidates.get(0);
        JSONObject response = null;
        Exception lastErr = null;
        for (int i = 0; i < candidates.size(); i++) {
            String cand = candidates.get(i);
            try {
                response =
                        executeEmbyJsonRequest(
                                cand + "/Users/AuthenticateByName",
                                customUa,
                                device,
                                "",
                                authBody,
                                1024 * 1024);
                activeBase = cand;
                break;
            } catch (Exception err) {
                lastErr = err;
                String msg = err.getMessage();
                if (msg != null && msg.contains("拒绝访问")) throw err;
            }
        }
        if (response == null) {
            if (lastErr != null) throw lastErr;
            throw new IOException("无法连接到 Emby 服务器");
        }
        String token = response.optString("AccessToken", "").trim();
        if (token.isEmpty()) throw new IOException("Emby 未返回登录凭据");
        JSONObject userObj = response.optJSONObject("User");
        String userId = validateSegment(userObj == null ? "" : userObj.optString("Id", ""));
        return new JSONObject()
                .put("base", activeBase)
                .put("bareRoot", !activeBase.toLowerCase(Locale.US).endsWith("/emby"))
                .put("token", token)
                .put("device", device)
                .put("user", userId)
                .put("userAgent", customUa);
    }

    private final Context appContext;
    private final String siteApi;
    private final EmbyLibrary library;
    private final JSONObject overrideSession;

    EmbyEngine(MainActivity activity, Cms.Site site) throws Exception {
        this.appContext = activity.getApplicationContext();
        this.siteApi = site != null && site.api != null ? site.api : "";
        this.overrideSession = null;
        library = EmbyAccounts.open(activity, site.api);
    }

    /** Pure-JVM constructor for automated tests with a pre-built Emby session JSON. */
    EmbyEngine(String siteApi, JSONObject sessionJson) throws Exception {
        this.appContext = null;
        this.siteApi = siteApi == null ? "" : siteApi;
        this.overrideSession = sessionJson;
        this.library = new EmbyLibrary(sessionJson);
    }

    static void connect(MainActivity a) {
        TvEmbyConnectDialog.show(a, null, null);
    }

    static void reconnect(
            MainActivity a, Cms.Site existingSite, MainActivity.Done<Cms.Site> onConnected) {
        TvEmbyConnectDialog.show(a, existingSite, onConnected);
    }

    public String home() throws Exception {
        EmbySession sess = loadSession();
        if (sess != null && !sess.userAgent.isEmpty()) {
            JSONArray views =
                    fetchEmbyJson(sess, "/Users/" + sess.user + "/Views", 2 * 1024 * 1024)
                            .optJSONArray("Items");
            JSONArray groups = new JSONArray();
            if (views != null) {
                for (int i = 0; i < views.length(); i++) {
                    JSONObject row = views.optJSONObject(i);
                    if (row == null) continue;
                    String id = row.optString("Id", "").trim();
                    if (id.isEmpty()) continue;
                    groups.put(
                            new JSONObject()
                                    .put("type_id", id)
                                    .put("type_name", row.optString("Name")));
                }
            }
            return new JSONObject().put("class", groups).put("list", new JSONArray()).toString();
        }
        return library.home().toString();
    }

    public String homeVideos() throws Exception {
        EmbySession sess = loadSession();
        if (sess != null && !sess.userAgent.isEmpty()) {
            return listWithSession(sess, "", "", 1).toString();
        }
        return library.list("", "", 1).toString();
    }

    public String category(String id, int page) throws Exception {
        EmbySession sess = loadSession();
        if (sess != null && !sess.userAgent.isEmpty()) {
            return listWithSession(sess, id == null ? "" : id, "", page).toString();
        }
        return library.list(id, "", page).toString();
    }

    public String search(String term, int page) throws Exception {
        EmbySession sess = loadSession();
        if (sess != null && !sess.userAgent.isEmpty()) {
            return listWithSession(sess, "", term == null ? "" : term, page).toString();
        }
        return library.list("", term, page).toString();
    }

    private static JSONObject listWithSession(
            EmbySession sess, String parent, String query, int page) throws Exception {
        final int pageSize = 40;
        int safePage = Math.max(1, page);
        int start = (safePage - 1) * pageSize;
        String path =
                "/Users/"
                        + sess.user
                        + "/Items?Recursive=true&IncludeItemTypes=Movie,Series,Video&Fields=Overview,ProductionYear,CommunityRating&Limit="
                        + pageSize
                        + "&StartIndex="
                        + start;
        if (parent != null && !parent.isEmpty()) {
            path += "&ParentId=" + validateSegment(parent);
        }
        if (query != null && !query.isEmpty()) {
            path += "&SearchTerm=" + URLEncoder.encode(query, "UTF-8");
        }
        JSONObject response = fetchEmbyJson(sess, path, 4 * 1024 * 1024);
        JSONArray rows = response.optJSONArray("Items");
        JSONArray cards = new JSONArray();
        int rowLen = rows == null ? 0 : rows.length();
        for (int i = 0; i < rowLen; i++) {
            JSONObject r = rows.optJSONObject(i);
            if (r != null) cards.put(buildCard(r, sess));
        }
        return new JSONObject()
                .put("list", cards)
                .put("page", safePage)
                .put(
                        "pagecount",
                        Math.max(
                                safePage,
                                (response.optInt("TotalRecordCount", start + rowLen) + pageSize - 1)
                                        / pageSize));
    }

    public String detail(String id) throws Exception {
        EmbySession sess = loadSession();
        if (sess == null) {
            return library.detail(id).toString();
        }
        String safeId = validateSegment(id);
        JSONObject item =
                fetchEmbyJson(
                        sess,
                        "/Users/"
                                + sess.user
                                + "/Items/"
                                + safeId
                                + "?Fields=MediaSources,MediaStreams,Overview",
                        4 * 1024 * 1024);
        JSONObject video = buildCard(item, sess);
        boolean isSeries = "Series".equals(item.optString("Type"));
        List<EmbyMediaSourcePicker.EpisodeRecord> records = new ArrayList<>();
        if (isSeries) {
            int start = 0;
            while (start < 10000) {
                JSONObject page =
                        fetchEmbyJson(
                                sess,
                                "/Shows/"
                                        + safeId
                                        + "/Episodes?UserId="
                                        + sess.user
                                        + "&Fields=MediaSources,MediaStreams&Limit="
                                        + DETAIL_PAGE_LIMIT
                                        + "&StartIndex="
                                        + start,
                                DETAIL_MAX_BYTES);
                JSONArray episodes = page.optJSONArray("Items");
                if (episodes == null || episodes.length() == 0) break;
                for (int i = 0; i < episodes.length(); i++) {
                    JSONObject ep = episodes.optJSONObject(i);
                    if (ep == null) continue;
                    String epId = ep.optString("Id", "").trim();
                    if (epId.isEmpty() || !epId.matches("[a-zA-Z0-9_-]+")) continue;
                    List<EmbyMediaSourcePicker.SourceVariant> variants =
                            EmbyMediaSourcePicker.extractVariants(ep, sess.base);
                    cacheItemMetadata(ep, variants);
                    records.add(
                            new EmbyMediaSourcePicker.EpisodeRecord(
                                    epId, EmbyMediaSourcePicker.formatEpisodeLabel(ep), variants));
                }
                start += episodes.length();
                if (start >= page.optInt("TotalRecordCount", start)) break;
            }
        } else {
            List<EmbyMediaSourcePicker.SourceVariant> variants =
                    EmbyMediaSourcePicker.extractVariants(item, sess.base);
            cacheItemMetadata(item, variants);
            records.add(
                    new EmbyMediaSourcePicker.EpisodeRecord(
                            safeId, EmbyMediaSourcePicker.formatEpisodeLabel(item), variants));
        }

        List<EmbyMediaSourcePicker.BuiltLine> builtLines =
                EmbyMediaSourcePicker.buildDetailLines(isSeries, records);
        String[] encoded = EmbyMediaSourcePicker.encodePlayFromAndUrl(builtLines);
        JSONArray serverItemOrder = new JSONArray();
        java.util.LinkedHashSet<String> seenOrderIds = new java.util.LinkedHashSet<>();
        for (EmbyMediaSourcePicker.EpisodeRecord rec : records) {
            if (rec == null || rec.itemId == null || rec.itemId.isEmpty()) continue;
            if (rec.variants == null || rec.variants.isEmpty()) continue;
            if (seenOrderIds.add(rec.itemId)) serverItemOrder.put(rec.itemId);
        }
        video.put("vod_play_from", encoded[0]).put("vod_play_url", encoded[1]);
        if (serverItemOrder.length() > 0) {
            video.put("marco_emby_item_order", serverItemOrder);
        }
        return new JSONObject().put("list", new JSONArray().put(video)).toString();
    }

    private EmbySession loadSession() {
        try {
            JSONObject sess = overrideSession;
            if (sess == null) {
                if (appContext == null || siteApi.isEmpty()) return null;
                String rawSession =
                        appContext.getSharedPreferences("emby.accounts", 0).getString(siteApi, "");
                if (rawSession == null || rawSession.trim().isEmpty()) return null;
                sess = new JSONObject(rawSession);
            }
            String rawBase = sess.optString("base", "").trim().replaceAll("/+$", "");
            boolean bareRoot = sess.optBoolean("bareRoot", false);
            String base =
                    (!bareRoot && !rawBase.toLowerCase(Locale.US).endsWith("/emby"))
                            ? (rawBase + "/emby")
                            : rawBase;
            String user = sess.optString("user", "").trim();
            String token = sess.optString("token", "").trim();
            String device = sess.optString("device", "marco-tv").trim();
            if (device.isEmpty()) device = "marco-tv";
            if (base.isEmpty()
                    || user.isEmpty()
                    || token.isEmpty()
                    || !user.matches("[a-zA-Z0-9_-]+")) {
                return null;
            }
            String account =
                    library != null && library.accountId() != null && !library.accountId().isEmpty()
                            ? library.accountId()
                            : EmbyLibrary.accountKey(sess);
            String ua = sess.optString("userAgent", "").trim();
            return new EmbySession(base, user, token, device, account, ua);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String validateSegment(String value) throws IOException {
        if (value == null || !value.matches("[a-zA-Z0-9_-]+")) {
            throw new IOException("Emby 媒体或账户编号无效");
        }
        return value;
    }

    private static int effectivePort(URI uri) {
        int port = uri.getPort();
        if (port > 0) return port;
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private static boolean isAllowedRedirect(URI origin, URI next) {
        if (origin == null || next == null) return false;
        String s1 = origin.getScheme(), s2 = next.getScheme();
        String h1 = origin.getHost(), h2 = next.getHost();
        if (s1 == null || s2 == null || h1 == null || h2 == null) return false;
        if (!("http".equalsIgnoreCase(s2) || "https".equalsIgnoreCase(s2))) return false;
        if (!h1.equalsIgnoreCase(h2)) return false;
        if (s1.equalsIgnoreCase(s2)) {
            return effectivePort(origin) == effectivePort(next);
        }
        return "http".equalsIgnoreCase(s1) && "https".equalsIgnoreCase(s2);
    }

    private static JSONObject fetchEmbyJson(EmbySession sess, String path, int maxBytes)
            throws Exception {
        return executeEmbyJsonRequest(
                sess.base + path, sess.userAgent, sess.device, sess.token, null, maxBytes);
    }

    private static JSONObject executeEmbyJsonRequest(
            String initialUrl,
            String customUserAgent,
            String device,
            String token,
            JSONObject postBody,
            int maxBytes)
            throws Exception {
        String currentUrl = initialUrl;
        URI originUri = new URI(currentUrl);
        String authHeader = buildEmbyAuthHeader(customUserAgent, device, token);
        String uaHeader =
                sanitizeEmbyUserAgent(customUserAgent).isEmpty()
                        ? "MarcoMovie/1.0"
                        : sanitizeEmbyUserAgent(customUserAgent);
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(currentUrl).openConnection();
            try {
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(15000);
                conn.setRequestProperty("Authorization", authHeader);
                conn.setRequestProperty("X-Emby-Authorization", authHeader);
                conn.setRequestProperty("User-Agent", uaHeader);
                if (token != null && !token.isEmpty()) {
                    conn.setRequestProperty("X-Emby-Token", token);
                }
                conn.setRequestProperty("Accept", "application/json");
                if (postBody != null) {
                    conn.setRequestMethod("POST");
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    conn.setDoOutput(true);
                    try (java.io.OutputStream os = conn.getOutputStream()) {
                        os.write(postBody.toString().getBytes("UTF-8"));
                    }
                }
                int status = conn.getResponseCode();
                if (status == 301
                        || status == 302
                        || status == 303
                        || status == 307
                        || status == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null || loc.trim().isEmpty()) {
                        throw new IOException("Emby 重定向地址缺失（HTTP " + status + "）");
                    }
                    URL nextUrl = new URL(new URL(currentUrl), loc.trim());
                    if (!isAllowedRedirect(originUri, nextUrl.toURI())) {
                        throw new IOException("Emby 拒绝跨源或降级重定向，请检查服务器地址");
                    }
                    currentUrl = nextUrl.toExternalForm();
                    continue;
                }
                if (status == 401 || status == 403) {
                    throw new IOException("Emby 拒绝访问，请检查账号、密码或客户端 User-Agent 白名单");
                }
                if (status < 200 || status >= 300) {
                    throw new IOException("Emby 请求失败（HTTP " + status + "）");
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                try (InputStream in = conn.getInputStream()) {
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        if (out.size() + n > maxBytes) throw new IOException("Emby 响应过大");
                        out.write(buf, 0, n);
                    }
                }
                return out.size() == 0 ? new JSONObject() : new JSONObject(out.toString("UTF-8"));
            } finally {
                conn.disconnect();
            }
        }
        throw new IOException("Emby 重定向次数过多");
    }

    private static JSONObject buildCard(JSONObject item, EmbySession sess) throws Exception {
        String id = validateSegment(item.getString("Id"));
        String tag =
                item.optJSONObject("ImageTags") == null
                        ? ""
                        : item.getJSONObject("ImageTags").optString("Primary");
        JSONObject out =
                new JSONObject()
                        .put("vod_id", id)
                        .put("vod_name", item.optString("Name"))
                        .put("vod_year", item.optString("ProductionYear"))
                        .put("vod_content", item.optString("Overview"))
                        .put(
                                "vod_pic",
                                sess.base
                                        + "/Items/"
                                        + id
                                        + "/Images/Primary?maxWidth=500&tag="
                                        + URLEncoder.encode(tag, "UTF-8")
                                        + "#mm-emby="
                                        + sess.account);
        double rating = item.optDouble("CommunityRating", 0.0);
        if (rating >= 2.0 && rating <= 9.9) {
            out.put("vod_douban_score", String.format(Locale.US, "%.1f", rating));
        }
        return out;
    }

    private void cacheItemMetadata(
            JSONObject item, List<EmbyMediaSourcePicker.SourceVariant> variants) {
        if (item == null || siteApi.isEmpty()) return;
        String itemId = item.optString("Id", "").trim();
        if (itemId.isEmpty()) return;
        if (variants != null && !variants.isEmpty()) {
            if (EPISODE_VERSIONS_CACHE.size() >= EPISODE_VERSIONS_CACHE_MAX) {
                EPISODE_VERSIONS_CACHE.clear();
            }
            EPISODE_VERSIONS_CACHE.put(
                    siteApi + "|" + itemId,
                    Collections.unmodifiableList(new ArrayList<>(variants)));
        }
        JSONArray sources = item.optJSONArray("MediaSources");
        if (sources == null) return;
        for (int i = 0; i < sources.length(); i++) {
            JSONObject src = sources.optJSONObject(i);
            if (src == null) continue;
            JSONArray streams = src.optJSONArray("MediaStreams");
            if (!hasVideoMediaStream(streams)) continue;
            String sid = src.optString("Id", "").trim();
            if (sid.isEmpty()) sid = itemId;
            boolean dv5 = isMediaSourceDolbyVisionProfile5(src);
            if (DV_P5_CACHE.size() >= DV_PROBE_CACHE_MAX) {
                DV_P5_CACHE.clear();
            }
            DV_P5_CACHE.put(siteApi + "|" + itemId + "|" + sid, Boolean.valueOf(dv5));
        }
    }

    private static boolean hasVideoMediaStream(JSONArray streams) {
        if (streams == null || streams.length() == 0) return false;
        for (int i = 0; i < streams.length(); i++) {
            JSONObject st = streams.optJSONObject(i);
            if (st != null
                    && "Video".equalsIgnoreCase(st.optString("Type", "").trim())
                    && !st.optBoolean("IsAttachedPic", false)) {
                return true;
            }
        }
        return false;
    }

    private List<EmbyMediaSourcePicker.SourceVariant> getOrFetchEpisodeVariants(String itemId) {
        if (siteApi.isEmpty() || itemId == null || itemId.isEmpty()) {
            return Collections.emptyList();
        }
        String key = siteApi + "|" + itemId;
        List<EmbyMediaSourcePicker.SourceVariant> cached = EPISODE_VERSIONS_CACHE.get(key);
        if (cached != null) return cached;
        EmbySession sess = loadSession();
        if (sess == null) return Collections.emptyList();
        try {
            JSONObject item =
                    fetchEmbyJson(
                            sess,
                            "/Users/"
                                    + sess.user
                                    + "/Items/"
                                    + validateSegment(itemId)
                                    + "?Fields=MediaSources,MediaStreams",
                            2 * 1024 * 1024);
            List<EmbyMediaSourcePicker.SourceVariant> variants =
                    EmbyMediaSourcePicker.extractVariants(item, sess.base);
            cacheItemMetadata(item, variants);
            return variants;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private JSONObject attachEmbyVersions(JSONObject resp, String episodeUrl) {
        if (resp == null) return null;
        String[] parsed = extractEmbyItemAndSourceId(episodeUrl);
        if (parsed == null) return resp;
        try {
            List<EmbyMediaSourcePicker.SourceVariant> variants =
                    getOrFetchEpisodeVariants(parsed[0]);
            if (variants != null && variants.size() > 1) {
                JSONArray arr = EmbyMediaSourcePicker.toVersionsJson(variants);
                if (arr.length() > 1) {
                    resp.put("_embyVersions", arr);
                    resp.put(
                            "_embyVersionIdx",
                            EmbyMediaSourcePicker.findVersionIndex(variants, parsed[1]));
                }
            }
        } catch (Throwable ignored) {
        }
        return resp;
    }

    /**
     * Parses {@code [itemId, mediaSourceId]} from an Emby {@code /Videos/{itemId}/stream?...}
     * episode URL, or returns {@code null} when {@code rawUrl} is not an Emby video stream URL.
     */
    static String[] extractEmbyItemAndSourceId(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return null;
        try {
            URI uri = new URI(rawUrl.trim());
            String path = uri.getPath();
            if (path == null) return null;
            int idx = path.indexOf("/Videos/");
            if (idx < 0) return null;
            String rest = path.substring(idx + "/Videos/".length());
            int slash = rest.indexOf('/');
            if (slash < 1) return null;
            String itemId = rest.substring(0, slash).trim();
            if (!itemId.matches("[a-zA-Z0-9_-]+")) return null;
            String sourceId = itemId;
            String query = uri.getRawQuery();
            if (query != null && !query.isEmpty()) {
                for (String pair : query.split("&")) {
                    int eq = pair.indexOf('=');
                    if (eq <= 0) continue;
                    String k = URLDecoder.decode(pair.substring(0, eq), "UTF-8");
                    if ("MediaSourceId".equalsIgnoreCase(k)) {
                        String v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8").trim();
                        if (!v.isEmpty()) sourceId = v;
                        break;
                    }
                }
            }
            return new String[] {itemId, sourceId};
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Returns whether an Emby/Jellyfin {@code MediaStreams} entry describes a Dolby Vision Profile
     * 5 (IPT-PQ-C2, no HDR10/HLG/SDR compatible base layer) video stream.
     */
    static boolean isEmbyVideoStreamDolbyVisionProfile5(JSONObject stream) {
        if (stream == null) return false;
        String type = stream.optString("Type", "").trim();
        if (!type.isEmpty() && !"Video".equalsIgnoreCase(type)) return false;

        int dvProfile = stream.optInt("DvProfile", -1);
        if (dvProfile < 0) dvProfile = stream.optInt("DolbyVisionProfile", -1);
        if (dvProfile < 0) dvProfile = stream.optInt("VideoDoViProfile", -1);
        if (dvProfile == 5) return true;
        if (dvProfile > 0) return false;

        String extSub =
                stream.optString("ExtendedVideoSubType", "").trim().toUpperCase(Locale.ROOT);
        if (!extSub.isEmpty()) {
            if (extSub.contains("DOVIPROFILE5")
                    || extSub.contains("PROFILE5")
                    || "DOVI5".equals(extSub)) {
                return true;
            }
            if (extSub.contains("DOVIPROFILE7")
                    || extSub.contains("DOVIPROFILE8")
                    || extSub.contains("DOVIPROFILE4")
                    || extSub.contains("HDR10")
                    || extSub.contains("HLG")
                    || extSub.contains("SDR")) {
                return false;
            }
        }

        int compatId = stream.optInt("DvBlSignalCompatibilityId", -1);
        if (compatId == 1 || compatId == 2 || compatId == 4) {
            // Explicit HDR10 / SDR / HLG base-layer compatibility (Profile 8.1/8.2/8.4).
            return false;
        }

        String rangeType = stream.optString("VideoRangeType", "").trim().toUpperCase(Locale.ROOT);
        if (!rangeType.isEmpty()) {
            if ("DOVI".equals(rangeType)
                    || "DOLBYVISION".equals(rangeType)
                    || "DV".equals(rangeType)) {
                return true;
            }
            if (rangeType.contains("HDR10")
                    || rangeType.contains("HLG")
                    || rangeType.contains("SDR")
                    || rangeType.contains("WITH")) {
                return false;
            }
        }

        StringBuilder meta = new StringBuilder();
        for (String key :
                new String[] {
                    "VideoDoViTitle",
                    "DisplayTitle",
                    "Title",
                    "CodecTag",
                    "Profile",
                    "ExtendedVideoType",
                    "ExtendedVideoSubTypeDescription"
                }) {
            String val = stream.optString(key, "").trim();
            if (!val.isEmpty()) meta.append(' ').append(val);
        }
        String joined = meta.toString();
        String joinedLower = joined.toLowerCase(Locale.ROOT);
        if (DV_P5_TEXT_PATTERN.matcher(joined).find()) {
            return true;
        }
        if (joinedLower.contains("hdr10")
                || joinedLower.contains("hlg")
                || joinedLower.contains("profile 8")
                || joinedLower.contains("profile 7")
                || joinedLower.contains("profile 4")) {
            return false;
        }

        String codec = stream.optString("Codec", "").trim().toLowerCase(Locale.ROOT);
        String range = stream.optString("VideoRange", "").trim().toUpperCase(Locale.ROOT);
        String codecTag = stream.optString("CodecTag", "").trim().toLowerCase(Locale.ROOT);
        String colorTransfer =
                stream.optString("ColorTransfer", "").trim().toLowerCase(Locale.ROOT);
        String colorSpace = stream.optString("ColorSpace", "").trim().toLowerCase(Locale.ROOT);
        boolean mentionsDolbyVision =
                "DOVI".equals(range)
                        || "DOLBYVISION".equals(range)
                        || "DOLBY VISION".equals(range)
                        || joinedLower.contains("dolby vision");
        boolean hasHdrBaseVui =
                colorTransfer.contains("smpte2084")
                        || colorTransfer.contains("arib-std-b67")
                        || colorTransfer.contains("hlg")
                        || colorSpace.contains("bt2020");
        boolean hevcOrDvCodec =
                codec.isEmpty()
                        || "hevc".equals(codec)
                        || "h265".equals(codec)
                        || codecTag.startsWith("dvhe")
                        || codecTag.startsWith("dvh1");
        // Emby 4.x emits VideoRange="DolbyVision" with empty CodecTag/ColorSpace/ColorTransfer
        // for IPT-PQ-C2 Profile 5 HEVC tracks (no HDR10/BT.2020 VUI).
        return mentionsDolbyVision && !hasHdrBaseVui && hevcOrDvCodec;
    }

    static boolean isMediaSourceDolbyVisionProfile5(JSONObject source) {
        if (source == null) return false;
        JSONArray streams = source.optJSONArray("MediaStreams");
        if (streams == null) return false;
        for (int i = 0; i < streams.length(); i++) {
            JSONObject stream = streams.optJSONObject(i);
            if (isEmbyVideoStreamDolbyVisionProfile5(stream)) return true;
        }
        return false;
    }

    private boolean probeDolbyVisionProfile5(String episodeUrl) {
        if (siteApi.isEmpty()) return false;
        String[] parsed = extractEmbyItemAndSourceId(episodeUrl);
        if (parsed == null) return false;
        String itemId = parsed[0];
        String wantedSourceId = parsed[1];
        String cacheKey = siteApi + "|" + itemId + "|" + wantedSourceId;
        Boolean cached = DV_P5_CACHE.get(cacheKey);
        if (cached != null) return cached.booleanValue();

        EmbySession sess = loadSession();
        if (sess == null) return false;

        boolean isDv5 = false;
        boolean probeCompleted = false;
        for (int attempt = 0; attempt < 2 && !probeCompleted; attempt++) {
            try {
                JSONObject item =
                        fetchEmbyJson(
                                sess,
                                "/Users/"
                                        + sess.user
                                        + "/Items/"
                                        + validateSegment(itemId)
                                        + "?Fields=MediaSources,MediaStreams",
                                2 * 1024 * 1024);
                List<EmbyMediaSourcePicker.SourceVariant> variants =
                        EmbyMediaSourcePicker.extractVariants(item, sess.base);
                cacheItemMetadata(item, variants);

                JSONArray sources = item.optJSONArray("MediaSources");
                JSONObject matched = null;
                if (sources != null) {
                    for (int i = 0; i < sources.length(); i++) {
                        JSONObject cand = sources.optJSONObject(i);
                        if (cand != null && wantedSourceId.equals(cand.optString("Id"))) {
                            matched = cand;
                            break;
                        }
                    }
                    if (matched == null && sources.length() > 0) {
                        matched = sources.optJSONObject(0);
                    }
                }
                isDv5 = isMediaSourceDolbyVisionProfile5(matched);
                probeCompleted = true;
                if (matched != null) {
                    JSONArray streams = matched.optJSONArray("MediaStreams");
                    if (streams != null) {
                        for (int i = 0; i < streams.length(); i++) {
                            JSONObject st = streams.optJSONObject(i);
                            if (st != null && "Video".equalsIgnoreCase(st.optString("Type"))) {
                                AppLog.i(
                                        "EmbyEngine",
                                        "videoProbe item="
                                                + itemId
                                                + " codec="
                                                + st.optString("Codec")
                                                + " tag="
                                                + st.optString("CodecTag")
                                                + " range="
                                                + st.optString("VideoRange")
                                                + " rangeType="
                                                + st.optString("VideoRangeType")
                                                + " ext="
                                                + st.optString("ExtendedVideoType")
                                                + "/"
                                                + st.optString("ExtendedVideoSubType")
                                                + " dvProf="
                                                + st.optInt(
                                                        "DvProfile",
                                                        st.optInt("DolbyVisionProfile", -1))
                                                + " color="
                                                + st.optString("ColorSpace")
                                                + "/"
                                                + st.optString("ColorTransfer")
                                                + " dv5="
                                                + isDv5);
                                break;
                            }
                        }
                    }
                }
            } catch (Throwable err) {
                if (attempt == 1) {
                    AppLog.w("EmbyEngine", "videoProbe skipped: " + err.getClass().getSimpleName());
                    return false;
                }
            }
        }
        if (!probeCompleted) return false;
        if (DV_P5_CACHE.size() >= DV_PROBE_CACHE_MAX) {
            DV_P5_CACHE.clear();
        }
        DV_P5_CACHE.put(cacheKey, Boolean.valueOf(isDv5));
        return isDv5;
    }

    private JSONObject resolveForcedTranscode(String episodeUrl) throws Exception {
        if (siteApi.isEmpty()) return null;
        String[] parsed = extractEmbyItemAndSourceId(episodeUrl);
        if (parsed == null) return null;
        String itemId = parsed[0];
        String wantedSourceId = parsed[1];
        EmbySession sess = loadSession();
        if (sess == null) return null;
        String base = sess.base;
        String user = sess.user;
        String token = sess.token;
        String device = sess.device;

        JSONObject profile =
                new JSONObject()
                        .put("Name", "Marco Movie TV SDR")
                        .put("MaxStreamingBitrate", 40000000)
                        .put("DirectPlayProfiles", new JSONArray())
                        .put(
                                "TranscodingProfiles",
                                new JSONArray()
                                        .put(
                                                new JSONObject()
                                                        .put("Type", "Video")
                                                        .put("Container", "ts")
                                                        .put("Protocol", "hls")
                                                        .put("VideoCodec", "h264")
                                                        .put("AudioCodec", "aac")
                                                        .put("Context", "Streaming")
                                                        .put("MaxAudioChannels", "2")
                                                        .put("MinSegments", 1)));
        JSONObject body =
                new JSONObject()
                        .put("UserId", user)
                        .put("IsPlayback", true)
                        .put("AutoOpenLiveStream", false)
                        .put("EnableDirectPlay", false)
                        .put("EnableDirectStream", false)
                        .put("EnableTranscoding", true)
                        .put("AllowVideoStreamCopy", false)
                        .put("MaxStreamingBitrate", 40000000)
                        .put("DeviceProfile", profile);
        if (!wantedSourceId.equals(itemId)) body.put("MediaSourceId", wantedSourceId);

        String endpoint = base + "/Items/" + itemId + "/PlaybackInfo";
        String authHeader = sess.authHeader();
        HttpURLConnection conn = (HttpURLConnection) new URL(endpoint).openConnection();
        try {
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(10000);
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Authorization", authHeader);
            conn.setRequestProperty("X-Emby-Authorization", authHeader);
            conn.setRequestProperty("User-Agent", sess.effectiveUserAgent());
            conn.setRequestProperty("X-Emby-Token", token);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setDoOutput(true);
            try (java.io.OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes("UTF-8"));
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                AppLog.i("EmbyEngine", "dv5 forced-transcode http=" + code);
                return null;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            try (InputStream in = conn.getInputStream()) {
                int n;
                while ((n = in.read(buf)) != -1 && out.size() < 1024 * 1024) {
                    out.write(buf, 0, n);
                }
            }
            JSONObject info = new JSONObject(out.toString("UTF-8"));
            JSONArray sources = info.optJSONArray("MediaSources");
            JSONObject source = null;
            if (sources != null) {
                for (int i = 0; i < sources.length(); i++) {
                    JSONObject cand = sources.optJSONObject(i);
                    if (cand != null && wantedSourceId.equals(cand.optString("Id"))) {
                        source = cand;
                        break;
                    }
                }
                if (source == null && sources.length() > 0) source = sources.optJSONObject(0);
            }
            if (source == null) return null;
            boolean supportsTranscode = source.optBoolean("SupportsTranscoding", false);
            String transRel = source.optString("TranscodingUrl", "").trim();
            String playSessionId = info.optString("PlaySessionId", "").trim();
            String sourceId = source.optString("Id", wantedSourceId).trim();
            AppLog.i(
                    "EmbyEngine",
                    "dv5 forced-transcode supportsTranscode="
                            + supportsTranscode
                            + " hasUrl="
                            + !transRel.isEmpty());
            if (!supportsTranscode || transRel.isEmpty() || playSessionId.isEmpty()) {
                return null;
            }
            URI server = new URI(base);
            URI target = new URL(new URL(base + "/"), transRel).toURI().normalize();
            String prefix = server.getPath() + "/Videos/";
            if (!server.getScheme().equalsIgnoreCase(target.getScheme())
                    || !server.getAuthority().equalsIgnoreCase(target.getAuthority())
                    || target.getUserInfo() != null
                    || !target.getPath().startsWith(prefix)) {
                return null;
            }
            java.util.Map<String, String> params = new java.util.LinkedHashMap<>();
            String rawQuery = target.getRawQuery();
            if (rawQuery != null && !rawQuery.isEmpty()) {
                for (String entry : rawQuery.split("&")) {
                    String[] pair = entry.split("=", 2);
                    String k = URLDecoder.decode(pair[0], "UTF-8");
                    if (k.equalsIgnoreCase("api_key") || k.equalsIgnoreCase("x-emby-token")) {
                        continue;
                    }
                    params.put(k, pair.length == 2 ? URLDecoder.decode(pair[1], "UTF-8") : "");
                }
            }
            params.put("MediaSourceId", sourceId);
            params.put("PlaySessionId", playSessionId);
            params.put("DeviceId", device);
            StringBuilder qs = new StringBuilder();
            for (java.util.Map.Entry<String, String> e : params.entrySet()) {
                if (qs.length() > 0) qs.append('&');
                qs.append(java.net.URLEncoder.encode(e.getKey(), "UTF-8"))
                        .append('=')
                        .append(java.net.URLEncoder.encode(e.getValue(), "UTF-8"));
            }
            String cleanBase =
                    new URI(target.getScheme(), target.getAuthority(), target.getPath(), null, null)
                            .toString();
            String finalUrl = cleanBase + "?" + qs;
            JSONObject metadata =
                    new JSONObject()
                            .put("ItemId", itemId)
                            .put("MediaSourceId", sourceId)
                            .put("PlaySessionId", playSessionId)
                            .put("PlayMethod", "Transcode")
                            .put("CanSeek", true);
            JSONObject hdr = new JSONObject().put("X-Emby-Token", token);
            if (!sess.userAgent.isEmpty()) {
                hdr.put("User-Agent", sess.userAgent);
                hdr.put("X-Emby-Authorization", sess.authHeader());
            }
            return new JSONObject()
                    .put("parse", 0)
                    .put("url", finalUrl)
                    .put("header", hdr)
                    .put("embySession", metadata);
        } finally {
            conn.disconnect();
        }
    }

    private JSONObject resolvePlayback(String id, boolean legacyPlayer) throws Exception {
        EmbySession sess = loadSession();
        if (sess == null || sess.userAgent.isEmpty()) {
            return library.resolve(id, legacyPlayer);
        }
        String[] parsed = extractEmbyItemAndSourceId(id);
        if (parsed == null) {
            throw new IOException("Emby 播放地址与账户不匹配");
        }
        URI original = new URI(id);
        String prefix = new URI(sess.base).getPath() + "/Videos/";
        if (!id.startsWith(sess.base + "/Videos/") || !original.getPath().startsWith(prefix)) {
            throw new IOException("Emby 播放地址与账户不匹配");
        }
        String itemId = validateSegment(parsed[0]);
        String wanted = parsed[1];
        JSONObject profile =
                new JSONObject()
                        .put("Name", deriveEmbyClientName(sess.userAgent))
                        .put("MaxStreamingBitrate", 80000000)
                        .put(
                                "DirectPlayProfiles",
                                new JSONArray()
                                        .put(
                                                new JSONObject()
                                                        .put("Type", "Video")
                                                        .put(
                                                                "Container",
                                                                legacyPlayer
                                                                        ? "mp4,m4v"
                                                                        : "mp4,m4v,mkv,mov,ts,m2ts,webm,avi,flv")
                                                        .put(
                                                                "VideoCodec",
                                                                legacyPlayer
                                                                        ? "h264"
                                                                        : "h264,hevc,h265,vp9,av1,mpeg4,mpeg2video,vc1")
                                                        .put(
                                                                "AudioCodec",
                                                                legacyPlayer
                                                                        ? "aac,mp3"
                                                                        : "aac,mp3,ac3,eac3,dts,truehd,flac,opus,vorbis,pcm,alac")))
                        .put(
                                "TranscodingProfiles",
                                new JSONArray()
                                        .put(
                                                new JSONObject()
                                                        .put("Type", "Video")
                                                        .put("Container", "ts")
                                                        .put("Protocol", "hls")
                                                        .put("VideoCodec", "h264")
                                                        .put("AudioCodec", "aac")
                                                        .put("Context", "Streaming")
                                                        .put("MaxAudioChannels", "2")
                                                        .put("MinSegments", 1)));
        JSONObject body =
                new JSONObject()
                        .put("UserId", sess.user)
                        .put("IsPlayback", true)
                        .put("AutoOpenLiveStream", false)
                        .put("EnableDirectPlay", !legacyPlayer)
                        .put("EnableDirectStream", true)
                        .put("EnableTranscoding", true)
                        .put("MaxStreamingBitrate", 80000000)
                        .put("DeviceProfile", profile);
        if (!wanted.equals(itemId)) body.put("MediaSourceId", wanted);
        JSONObject info =
                executeEmbyJsonRequest(
                        sess.base + "/Items/" + itemId + "/PlaybackInfo",
                        sess.userAgent,
                        sess.device,
                        sess.token,
                        body,
                        1024 * 1024);
        if (!info.optString("ErrorCode").isEmpty()) {
            throw new IOException("Emby 无法为当前账号或设备提供播放方案");
        }
        JSONArray sources = info.optJSONArray("MediaSources");
        JSONObject source = null;
        if (sources != null) {
            for (int i = 0; i < sources.length(); i++) {
                JSONObject candidate = sources.optJSONObject(i);
                if (candidate != null && wanted.equals(candidate.optString("Id"))) {
                    source = candidate;
                    break;
                }
            }
        }
        if (source == null && wanted.equals(itemId) && sources != null && sources.length() > 0) {
            source = sources.optJSONObject(0);
        }
        if (source == null || source.optString("Id").isEmpty()) {
            throw new IOException("Emby 未返回所选媒体版本");
        }
        if (source.optBoolean("RequiresOpening")) {
            throw new IOException("当前 Emby 资源需要实时流打开协议");
        }
        String playSessionId = info.optString("PlaySessionId", "").trim();
        String sourceId = source.getString("Id");
        if (playSessionId.isEmpty()) throw new IOException("Emby 播放会话缺失");
        boolean direct =
                source.optBoolean("SupportsDirectStream")
                        || source.optBoolean("SupportsDirectPlay");
        java.util.Map<String, String> params = new java.util.LinkedHashMap<>();
        String stream;
        if (direct) {
            stream = sess.base + "/Videos/" + itemId + "/stream";
            params.put("Static", "true");
        } else {
            if (!source.optBoolean("SupportsTranscoding")
                    || source.optString("TranscodingUrl").isEmpty()) {
                throw new IOException("Emby 没有可用的直连或转码方案");
            }
            URI target =
                    new URL(new URL(sess.base + "/"), source.getString("TranscodingUrl"))
                            .toURI()
                            .normalize();
            URI server = new URI(sess.base);
            if (!server.getScheme().equalsIgnoreCase(target.getScheme())
                    || !server.getAuthority().equalsIgnoreCase(target.getAuthority())
                    || target.getUserInfo() != null
                    || !target.getPath().startsWith(prefix)) {
                throw new IOException("Emby 转码地址与服务器不匹配");
            }
            String rawQuery = target.getRawQuery();
            if (rawQuery != null && !rawQuery.isEmpty()) {
                for (String entry : rawQuery.split("&")) {
                    String[] pair = entry.split("=", 2);
                    String k = URLDecoder.decode(pair[0], "UTF-8");
                    if (k.equalsIgnoreCase("api_key") || k.equalsIgnoreCase("x-emby-token")) {
                        continue;
                    }
                    params.put(k, pair.length == 2 ? URLDecoder.decode(pair[1], "UTF-8") : "");
                }
            }
            stream =
                    new URI(target.getScheme(), target.getAuthority(), target.getPath(), null, null)
                            .toString();
        }
        params.put("MediaSourceId", sourceId);
        params.put("PlaySessionId", playSessionId);
        params.put("DeviceId", sess.device);
        StringBuilder qs = new StringBuilder();
        for (java.util.Map.Entry<String, String> e : params.entrySet()) {
            if (qs.length() > 0) qs.append('&');
            qs.append(URLEncoder.encode(e.getKey(), "UTF-8"))
                    .append('=')
                    .append(URLEncoder.encode(e.getValue(), "UTF-8"));
        }
        JSONObject metadata =
                new JSONObject()
                        .put("ItemId", itemId)
                        .put("MediaSourceId", sourceId)
                        .put("PlaySessionId", playSessionId)
                        .put("PlayMethod", direct ? "DirectStream" : "Transcode")
                        .put("CanSeek", true);
        JSONObject headers =
                new JSONObject()
                        .put("X-Emby-Token", sess.token)
                        .put("User-Agent", sess.userAgent)
                        .put("X-Emby-Authorization", sess.authHeader());
        return new JSONObject()
                .put("parse", 0)
                .put("url", stream + "?" + qs)
                .put("header", headers)
                .put("embySession", metadata);
    }

    public String player(String flag, String id) throws Exception {
        boolean lacksNativeDv5 =
                appContext != null
                        && !DecoderRenderersFactory.hasNativeDolbyVisionProfile5Decoder(appContext);
        if (lacksNativeDv5 && probeDolbyVisionProfile5(id)) {
            try {
                JSONObject forced = resolveForcedTranscode(id);
                if (forced != null) {
                    forced.put("_dvProfile5Detected", true);
                    forced.put("_embyTranscodeFallback", true);
                    forced.put("_mpvFallback", true);
                    return attachEmbyVersions(forced, id).toString();
                }
            } catch (Throwable err) {
                AppLog.w("EmbyEngine", "dv5 forced transcode failed", err);
            }
            try {
                JSONObject legacy = resolvePlayback(id, true);
                JSONObject session = legacy.optJSONObject("embySession");
                String method = session != null ? session.optString("PlayMethod", "") : "";
                AppLog.i("EmbyEngine", "dv5 pre-route legacy PlayMethod=" + method);
                if ("Transcode".equalsIgnoreCase(method)) {
                    legacy.put("_dvProfile5Detected", true);
                    legacy.put("_embyTranscodeFallback", true);
                    legacy.put("_mpvFallback", true);
                    return attachEmbyVersions(legacy, id).toString();
                }
            } catch (Throwable err) {
                AppLog.w("EmbyEngine", "dv5 legacy transcode unavailable", err);
            }
            JSONObject direct = resolvePlayback(id, false);
            direct.put("_dvProfile5Detected", true);
            direct.put("_embyTranscodeUnavailable", true);
            direct.put("_dvGlToneMap", true);
            return attachEmbyVersions(direct, id).toString();
        }
        return attachEmbyVersions(resolvePlayback(id, false), id).toString();
    }

    String playerLegacy(String id) throws Exception {
        try {
            JSONObject forced = resolveForcedTranscode(id);
            if (forced != null) return attachEmbyVersions(forced, id).toString();
        } catch (Throwable err) {
            AppLog.w("EmbyEngine", "playerLegacy forced transcode failed", err);
        }
        return attachEmbyVersions(resolvePlayback(id, true), id).toString();
    }

    public boolean requiresExternalRuntime() {
        return false;
    }
}
