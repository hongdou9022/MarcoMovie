package com.cloud.movie.tv;

import java.io.*;
import java.net.*;
import java.nio.charset.Charset;
import java.util.*;
import java.util.regex.*;
import java.util.zip.GZIPInputStream;
import org.json.*;

/** Parses operator-supplied live lists. A parsed stream is not a playback success. */
public final class LiveCatalog {
    private LiveCatalog() {}

    public static final int MAX_BYTES = 8 * 1024 * 1024, MAX_CHANNELS = 12000, MAX_LINES = 60000;

    public static final class Source {
        public String name = "直播", url = "", origin = "";
        public String owner = "当前订阅";
        private String feedKey = "";
        private String websiteKey = "";
        Cms.Config subscription;
        String playlistDigest = "";

        // The explicit website selection survives an edit. A confirmed tune belongs to one
        // playlist.
        String playbackKey() {
            return playlistDigest.isEmpty() ? selectionKey() : playlistDigest;
        }

        public String selectionKey() {
            return websiteKey.isEmpty() ? legacySelectionKey() : websiteKey;
        }

        String legacySelectionKey() {
            return feedKey.isEmpty() ? url : feedKey;
        }

        public int timeoutMs = 15000;
        public Object inline;
        public Cms.Site plugin;
        public final Map<String, String> headers = new LinkedHashMap<>(),
                options = new LinkedHashMap<>();

        public boolean isLocalProxy() {
            if (liveDirectoryQuery(url) != null) return false;
            return ProxyAddress.isSourceProxy(url);
        }

        public Source copy() {
            Source c = new Source();
            c.name = name;
            c.url = url;
            c.origin = origin;
            c.owner = owner;
            c.feedKey = feedKey;
            c.websiteKey = websiteKey;
            c.subscription = subscription;
            c.playlistDigest = playlistDigest;
            c.timeoutMs = timeoutMs;
            c.inline = inline;
            c.plugin = plugin;
            c.headers.putAll(headers);
            c.options.putAll(options);
            return c;
        }
    }

    // A website key identifies a configured source, even for a shared playlist URL.
    // Only unique legacy values may be restored. Never redirect a retired key to a sibling.
    static int findSourceIndex(List<Source> sources, String requested) {
        if (sources == null || requested == null || requested.trim().isEmpty()) return -1;
        String wanted = requested.trim();
        int match = -1;
        for (int i = 0; i < sources.size(); i++) {
            Source source = sources.get(i);
            if (source == null) continue;
            if (wanted.equals(source.selectionKey())
                    || wanted.equals(source.legacySelectionKey())
                    || (!wanted.startsWith("ct_") && wanted.equals(source.url))) {
                if (match >= 0) return -1;
                match = i;
            }
        }
        return match;
    }

    public interface PluginLoader {
        String load(Cms.Site site, String url) throws Exception;
    }

    public static final class Catalog {
        int missingSources;
        final Map<String, String> epgHeaders = new LinkedHashMap<>();
        public String origin = "";
        public boolean mergedSingleSource = false;
        public final List<Group> groups = new ArrayList<>();
        public final Map<String, String> options = new LinkedHashMap<>();
        public final List<String> warnings = new ArrayList<>();

        public int channelCount() {
            int n = 0;
            for (Group g : groups) n += g.channels.size();
            return n;
        }

        public int streamCount() {
            int n = 0;
            for (Group g : groups) for (Channel c : g.channels) n += c.streams.size();
            return n;
        }
    }

    public static final class Group {
        public String name;
        public final List<Channel> channels = new ArrayList<>();
    }

    private static final String[] EPG_OPTION_KEYS = {
        "x-tvg-url", "url-tvg", "tvg-url", "epg", "epg-url", "epg_url", "tvg-epg"
    };

    static String declaredEpgUrl(Catalog catalog) {
        List<String> urls = declaredEpgUrls(catalog);
        return urls.isEmpty() ? "" : urls.get(0);
    }

    static List<String> declaredEpgUrls(Catalog catalog) {
        if (catalog == null || catalog.options.isEmpty()) return Collections.emptyList();
        LinkedHashSet<String> urls = new LinkedHashSet<>();
        for (String wantedKey : EPG_OPTION_KEYS) {
            for (Map.Entry<String, String> entry : catalog.options.entrySet()) {
                if (entry.getKey() == null
                        || !entry.getKey().equalsIgnoreCase(wantedKey)
                        || entry.getValue() == null) continue;
                collectEpgUrls(entry.getValue(), catalog.origin, urls);
            }
        }
        return urls.isEmpty() ? Collections.emptyList() : new ArrayList<>(urls);
    }

    private static void collectEpgUrls(String raw, String origin, Set<String> out) {
        if (raw == null || raw.trim().isEmpty()) return;
        // A catalogue can also name a relative mirror after a comma.
        for (String part : raw.split("(?i),\\s*(?=https?://|\\.{0,2}/)|\\s+")) {
            String candidate = part.trim();
            if (candidate.isEmpty()) continue;
            if (!Cms.isHttp(candidate)
                    && (candidate.startsWith("//")
                            || candidate.startsWith("./")
                            || candidate.startsWith("../")
                            || candidate.startsWith("/"))) {
                candidate = resolveEpgUrl(origin, candidate);
            }
            if (Cms.isHttp(candidate)) out.add(candidate);
        }
    }

    private static String resolveEpgUrl(String origin, String raw) {
        if (raw == null) return "";
        String value = raw.trim();
        if (value.isEmpty()) return "";
        if (value.startsWith("//")) {
            String scheme =
                    origin != null && origin.regionMatches(true, 0, "https:", 0, 6)
                            ? "https:"
                            : "http:";
            return scheme + value;
        }
        if (Cms.isHttp(value)) return value;
        if (origin == null || !Cms.isHttp(origin)) return value;
        String safe = value.replace("{", "__LBRACE__").replace("}", "__RBRACE__");
        String resolved = resolve(origin, safe);
        return resolved.replace("__LBRACE__", "{").replace("__RBRACE__", "}");
    }

    private static Catalog inheritSourceEpg(Catalog catalog, Source source) {
        if (catalog == null || source == null || source.options.isEmpty()) return catalog;
        LinkedHashSet<String> sourceEpgs = new LinkedHashSet<>();
        for (String wantedKey : EPG_OPTION_KEYS) {
            for (Map.Entry<String, String> entry : source.options.entrySet()) {
                if (entry.getKey() == null
                        || !entry.getKey().equalsIgnoreCase(wantedKey)
                        || entry.getValue() == null) continue;
                collectEpgUrls(entry.getValue(), source.origin, sourceEpgs);
            }
        }
        if (!sourceEpgs.isEmpty()) {
            LinkedHashSet<String> merged = new LinkedHashSet<>(declaredEpgUrls(catalog));
            merged.addAll(sourceEpgs);
            StringBuilder joined = new StringBuilder();
            for (String u : merged) {
                if (joined.length() > 0) joined.append(',');
                joined.append(u);
            }
            catalog.options.put("x-tvg-url", joined.toString());
        }
        return catalog;
    }

    public static final class Channel {
        public String name = "", id = "", logo = "";
        public String mergeKey = "", sourceGroup = "";
        public String sourceScopeDigest = "";
        public boolean hasIdConflict = false;
        public boolean hasDuplicateRawRow = false;
        public boolean isUnmergedRow = false;
        public boolean hasLegacyNameAmbiguity = false;
        public boolean hasLegacyIdAmbiguity = false;
        public boolean hasLegacyGroupAmbiguity = false;
        public final List<Stream> streams = new ArrayList<>();
        public final Map<String, String> options = new LinkedHashMap<>();
        public final List<String> mergedRawOrderKeys = new ArrayList<>(0);
        public final List<String> mergedRawFavoriteKeys = new ArrayList<>(0);
        public final List<String> legacySingleLineFavoriteKeys = new ArrayList<>(0);
        public final List<String> mergedRawIds = new ArrayList<>(0);
    }

    public static final class Stream {
        public String url = "", label = "";
        public String sourceName = "", rawChannelName = "", rawChannelId = "";
        public boolean hasOwnChannelMeta = false;
        public final Map<String, String> headers = new LinkedHashMap<>(),
                options = new LinkedHashMap<>(),
                channelOptions = new LinkedHashMap<>(0);

        public boolean isHttp() {
            return Cms.isHttp(url);
        }
    }

    public static List<Source> sourcesFor(
            String configRaw, String configOrigin, String customUrl, String customName) {
        return sourcesFor(configRaw, configOrigin, "", customUrl, customName);
    }

    public static List<Source> sourcesFor(
            String configRaw,
            String configOrigin,
            String customSourcesJson,
            String customUrl,
            String customName) {
        List<Source> out = new ArrayList<>();
        List<LiveQualityPolicy.CustomLiveSource> customs =
                LiveQualityPolicy.parseCustomSources(customSourcesJson, customUrl, customName);
        for (LiveQualityPolicy.CustomLiveSource item : customs) {
            if (item.url.isEmpty()) continue;
            Source custom = new Source();
            custom.owner = "手动导入";
            custom.name = item.name.isEmpty() ? "自定义直播源" : item.name;
            custom.url = item.url;
            custom.origin = item.url;
            custom.headers.put("User-Agent", Cms.USER_AGENT);
            out.add(custom);
        }
        if (configRaw != null && !configRaw.isEmpty()) {
            try {
                out.addAll(sources(configRaw, configOrigin));
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    public static void appendSubscriptionFeeds(
            JSONArray merged, Object lives, String owner, String origin, String spider)
            throws Exception {
        if (lives == null || lives == JSONObject.NULL) return;
        JSONArray entries =
                lives instanceof JSONArray ? (JSONArray) lives : new JSONArray().put(lives);
        for (int i = 0; i < entries.length(); i++) {
            Object raw = entries.opt(i);
            if (!(raw instanceof JSONObject || raw instanceof String)) continue;
            JSONObject feed =
                    raw instanceof JSONObject
                            ? new JSONObject(raw.toString())
                            : new JSONObject().put("url", raw).put("name", "直播 " + (i + 1));
            if (!feed.has("_mmLiveOwner")) feed.put("_mmLiveOwner", owner);
            if (!feed.has("_mmLiveBase")) feed.put("_mmLiveBase", origin);
            if (!feed.optString("api").isEmpty() && feed.optString("jar").isEmpty())
                feed.put("jar", spider == null ? "" : spider);
            merged.put(feed);
        }
    }

    public static List<Source> sources(String configJson, String origin) throws Exception {
        if (configJson == null || configJson.length() > MAX_BYTES)
            throw new IOException("直播配置为空或超过大小限制");
        Object root =
                new JSONTokener(Cms.withoutComments(configJson.replaceFirst("^\\uFEFF", "")))
                        .nextValue();
        Object value = root instanceof JSONObject ? ((JSONObject) root).opt("lives") : root;
        if (value == null || value == JSONObject.NULL) return Collections.emptyList();
        JSONArray list =
                value instanceof JSONArray ? (JSONArray) value : new JSONArray().put(value);
        String rootEpg = "";
        if (root instanceof JSONObject) {
            JSONObject rootObj = (JSONObject) root;
            for (String key : EPG_OPTION_KEYS) {
                String v = rootObj.optString(key, "").trim();
                if (!v.isEmpty()) {
                    rootEpg = v;
                    break;
                }
            }
        }
        List<Source> out = new ArrayList<>();
        for (int i = 0; i < list.length(); i++) {
            Object item = list.opt(i);
            Source s = new Source();
            s.origin = origin == null ? "" : origin;
            if (item instanceof String) {
                s.name = "直播 " + (i + 1);
                s.url = resolve(origin, (String) item);
                if (!rootEpg.isEmpty()) s.options.put("epg", rootEpg);
            } else if (item instanceof JSONObject) {
                JSONObject j = (JSONObject) item;
                s.name = j.optString("name", "直播 " + (i + 1));
                String key = j.optString("key", "").trim();
                if (key.startsWith("ct_") && key.length() > 3) s.websiteKey = key;
                s.origin = j.optString("_mmLiveBase", s.origin);
                s.owner = j.optString("_mmLiveOwner", s.owner);
                if (s.owner.trim().isEmpty()) s.owner = "当前订阅";
                s.feedKey =
                        "feed:"
                                + UUID.nameUUIDFromBytes(
                                        (s.origin + "\n" + j.toString()).getBytes("UTF-8"));
                s.options.putAll(attributes(j));
                s.options.remove("_mmLiveOwner");
                s.options.remove("_mmLiveBase");
                if (!rootEpg.isEmpty()
                        && !s.options.containsKey("epg")
                        && !s.options.containsKey("x-tvg-url")
                        && !s.options.containsKey("url-tvg")) {
                    s.options.put("epg", rootEpg);
                }
                copyHeaders(s.headers, j.opt("headers"));
                copyHeaders(s.headers, j.opt("header"));
                header(s.headers, "User-Agent", j.optString("ua", ""));
                header(s.headers, "Referer", j.optString("referer", ""));
                header(s.headers, "Origin", j.optString("origin", ""));
                int seconds = j.optInt("timeout", 15);
                s.timeoutMs = Math.max(1000, Math.min(30000, seconds * 1000));
                s.url = resolve(s.origin, j.optString("url", ""));
                if (!j.optString("api", "").trim().isEmpty()) {
                    // liveContent owns this argument; it may be an opaque ID, not a URL.
                    s.url = j.optString("url", "");
                    JSONObject definition = new JSONObject(j.toString());
                    String identity = s.origin + "\n" + i + "\n" + j.toString();
                    definition.put(
                            "key",
                            "live-plugin:" + UUID.nameUUIDFromBytes(identity.getBytes("UTF-8")));
                    definition.put("type", 3);
                    definition.put("header", new JSONObject(s.headers));
                    if (!definition.has("jar") || definition.optString("jar").isEmpty())
                        definition.put(
                                "jar",
                                root instanceof JSONObject
                                        ? ((JSONObject) root).optString("spider", "")
                                        : "");
                    s.plugin =
                            Cms.parseConfig(
                                            new JSONObject()
                                                    .put("sites", new JSONArray().put(definition))
                                                    .toString(),
                                            s.origin)
                                    .sites
                                    .get(0);
                    if (s.plugin.ext instanceof String) {
                        String ext = (String) s.plugin.ext;
                        if (ext.startsWith("./") || ext.startsWith("../"))
                            s.plugin.ext = Cms.resolve(s.origin, ext);
                    }
                }
                if (j.has("groups") || j.has("channels")) {
                    JSONArray groups = j.optJSONArray("groups"),
                            channels = j.optJSONArray("channels");
                    if (s.plugin == null
                            || (groups != null && groups.length() > 0)
                            || (channels != null && channels.length() > 0)) s.inline = j;
                }
            } else continue;
            if (!s.headers.containsKey("User-Agent")) s.headers.put("User-Agent", Cms.USER_AGENT);
            if (s.inline != null && s.plugin == null)
                s.inline = separateDirectories(s.inline, s, out, 0);
            if (s.inline != null || !s.url.isEmpty() || s.plugin != null) out.add(s);
            if (out.size() > MAX_CHANNELS) throw new IOException("直播目录数量过多");
        }
        return out;
    }

    public static String unwrapProxyExtUrl(String url) {
        try {
            String dirUrl = liveDirectoryUrl(url, "");
            if (dirUrl != null && !dirUrl.equals(url) && Cms.isHttp(dirUrl)) return dirUrl;
        } catch (Exception ignored) {
        }
        return "";
    }

    // Public notices must not include request URLs, tokens or provider response bodies.
    static String loadFailure(Throwable failure) {
        for (int i = 0; failure != null && i < 6; i++, failure = failure.getCause()) {
            String message = failure.getMessage();
            if (message != null && message.matches("直播列表返回 HTTP [1-5][0-9]{2}"))
                return message + "，请稍后重试或切换直播源";
            if (failure instanceof java.net.UnknownHostException) return "无法解析直播源域名，请检查网络";
            if (failure instanceof java.net.SocketTimeoutException) return "请求直播列表超时，请重试或切换直播源";
            if (failure instanceof javax.net.ssl.SSLException) return "直播源安全连接失败，请检查设备时间和证书";
            if (failure instanceof java.net.ConnectException) return "无法连接直播源，请检查地址和端口";
            if ("响应只包含部分内容".equals(message)) return "直播源只返回部分内容，请刷新重试";
            if ("频道地址缺失".equals(message)) return "直播列表缺少频道播放地址，请刷新或检查来源";
            if (failure instanceof java.nio.charset.CharacterCodingException
                    || "直播列表字符编码不受支持".equals(message)) return "直播列表字符编码无效，请检查来源";
            if (failure instanceof NoResponse) return "收到直播源响应前连接已中断，请重试或切换直播源";
            if (isShortResponse(failure)) return "直播源返回的列表不完整，请刷新重试";
            if (failure instanceof java.util.zip.ZipException) return "直播列表压缩格式错误或数据不完整，请刷新重试";
            if (failure instanceof java.net.ProtocolException) return "直播源响应协议异常，请检查来源";
            if (failure instanceof java.io.InterruptedIOException) return "读取直播列表中断，请刷新重试";
            if (failure instanceof java.net.SocketException) return "直播源连接中断，请稍后重试";
            if ("直播列表返回网页，未读取到频道".equals(message)
                    || "此地址返回 HLS 播放清单，不是直播频道目录".equals(message)
                    || "直播列表没有可识别的频道".equals(message)
                    || "请先启用来源扩展".equals(message)
                    || "直播列表超过 8 MB".equals(message)) return message;
            if (failure instanceof org.json.JSONException) return "无法解析直播列表，请检查格式";
        }
        return "请检查网络或直播源配置，也可以切换到其他源。";
    }

    // No Android dependency for the standalone playlist and XMLTV readers. Check DEBUG
    // at emission time, including after the operator restores the original tag level.
    static final class Diagnostics {
        private static final String TAG = "CloudTVLive";
        private static final java.lang.reflect.Method enabled, debug;

        static {
            java.lang.reflect.Method check = null, print = null;
            try {
                Class<?> log = Class.forName("android.util.Log");
                check = log.getMethod("isLoggable", String.class, int.class);
                print = log.getMethod("d", String.class, String.class);
            } catch (ReflectiveOperationException unavailable) {
                // Pure Java host; keep diagnostics off.
            }
            enabled = check;
            debug = print;
        }

        static boolean active() {
            try {
                return debug != null && Boolean.TRUE.equals(enabled.invoke(null, TAG, 3));
            } catch (ReflectiveOperationException unavailable) {
                return false;
            }
        }

        private static void write(String message) {
            try {
                debug.invoke(null, TAG, message);
            } catch (ReflectiveOperationException unavailable) {
                // A broken platform logger cannot turn a valid response into a failed load.
            }
        }

        enum GuideState {
            UNCONFIGURED,
            REQUEST,
            TEMPLATE,
            CACHE,
            PREVIEW,
            EMPTY,
            INVALID_ROWS,
            OUTSIDE_WINDOW,
            PARSED,
            UNMATCHED,
            NO_CURRENT,
            CURRENT,
            FAILED,
            DAY_EMPTY,
            DAY_MATCH,
            REFUSED,
            PARTIAL,
            FORMAT
        }

        static void guide(
                GuideState state,
                int mirrors,
                int rows,
                int kept,
                int channels,
                int checked,
                int matched,
                int current) {
            if (active())
                write(
                        "kind=EPG state="
                                + state
                                + " mirrors="
                                + mirrors
                                + " rows="
                                + rows
                                + " kept="
                                + kept
                                + " channels="
                                + channels
                                + " checked="
                                + checked
                                + " matched="
                                + matched
                                + " current="
                                + current);
        }

        static void fallback(int channels) {
            if (active()) write("kind=LIST stage=FALLBACK channels=" + channels);
        }
    }

    static final class NoResponse extends IOException {
        NoResponse(IOException cause) {
            super("未收到直播源响应", cause);
        }
    }

    enum Phase {
        STATUS,
        HTTP,
        REDIRECT,
        RANGE,
        LENGTH,
        BODY,
        HTTP_GZIP,
        FILE_GZIP,
        DECODE_WAIT,
        ARCHIVE,
        CHARSET,
        FORMAT,
        COMPLETE
    }

    enum Failure {
        NONE,
        TLS,
        DNS,
        CONNECT,
        TIMEOUT,
        CANCELLED,
        EOF,
        SOCKET,
        PROTOCOL,
        COMPRESSION,
        INVALID,
        IO
    }

    // OkHttp can wrap a status-line EOF in IOException. Inspect the cause chain only
    // for classification. Never pass an exception, response or address to the logger.
    static Failure classify(Throwable failure) {
        if (failure == null) return Failure.NONE;
        Failure kind = Failure.IO;
        for (int depth = 0; failure != null && depth < 8; depth++, failure = failure.getCause()) {
            if (failure instanceof javax.net.ssl.SSLException) return Failure.TLS;
            if (failure instanceof UnknownHostException) return Failure.DNS;
            if (failure instanceof ConnectException) return Failure.CONNECT;
            if (failure instanceof SocketTimeoutException) return Failure.TIMEOUT;
            if (failure instanceof InterruptedIOException) return Failure.CANCELLED;
            if (failure instanceof java.util.zip.ZipException) return Failure.COMPRESSION;
            if (failure instanceof JSONException
                    || failure instanceof java.nio.charset.CharacterCodingException)
                return Failure.INVALID;
            if (isShortResponse(failure)) return Failure.EOF;
            if (failure instanceof ProtocolException) kind = Failure.PROTOCOL;
            if (failure instanceof SocketException) kind = Failure.SOCKET;
        }
        return kind;
    }

    static final class Exchange {
        enum Kind {
            LIST,
            XMLTV,
            DAY
        }

        final Kind kind;
        final long deadline;
        final long start = System.nanoTime();
        Phase phase = Phase.STATUS;
        int status, layers, decoded, channels;
        int retry, hop;
        long expected = -1, bytes;
        boolean chunked, httpGzip;

        Exchange(Kind kind, long deadline, int retry, int hop) {
            this.kind = kind;
            this.deadline = deadline;
            this.retry = retry;
            this.hop = hop;
        }

        // A socket timeout limits a single read. A peer can keep a request alive by
        // dribbling bytes. Close only this attempt at the shared absolute deadline.
        private static final java.util.concurrent.ScheduledThreadPoolExecutor TIMER =
                new java.util.concurrent.ScheduledThreadPoolExecutor(
                        1,
                        r -> {
                            Thread thread = new Thread(r, "tv-live-deadline");
                            thread.setDaemon(true);
                            return thread;
                        });

        static {
            TIMER.setRemoveOnCancelPolicy(true);
        }

        java.util.concurrent.Future<?> watch(HttpURLConnection connection) {
            return TIMER.schedule(
                    connection::disconnect,
                    deadline - System.nanoTime(),
                    java.util.concurrent.TimeUnit.NANOSECONDS);
        }

        int budget() throws IOException {
            RequestScope.checkCurrent();
            long ms = (deadline - System.nanoTime()) / 1000000L;
            if (ms <= 0) throw new SocketTimeoutException("直播请求超时");
            return (int) ms;
        }

        boolean retryable(Failure failure) {
            return failure == Failure.EOF
                    || failure == Failure.COMPRESSION
                    || ((phase == Phase.STATUS || phase == Phase.BODY)
                            && (failure == Failure.SOCKET || failure == Failure.TIMEOUT));
        }

        void finish(Throwable failure) {
            if (!Diagnostics.active()) return;
            Diagnostics.write(
                    "kind="
                            + kind
                            + " stage="
                            + phase
                            + " reason="
                            + classify(failure)
                            + " status="
                            + status
                            + " retry="
                            + retry
                            + " hop="
                            + hop
                            + " bytes="
                            + bytes
                            + " expected="
                            + expected
                            + " chunked="
                            + chunked
                            + " decoded="
                            + decoded
                            + " layers="
                            + layers
                            + " channels="
                            + channels
                            + " wrapped="
                            + (failure != null && failure.getCause() != null)
                            + " ms="
                            + (System.nanoTime() - start) / 1000000L);
        }
    }

    public static Catalog load(Source source) throws Exception {
        return load(source, null);
    }

    public static Catalog load(Source source, PluginLoader loader) throws Exception {
        if (source.inline != null)
            return inheritSourceEpg(
                    parse(source.inline.toString(), source.origin, source.headers), source);
        if (source.plugin != null) {
            if (loader == null) throw new IOException("此直播目录需要来源扩展引擎");
            return inheritSourceEpg(
                    parse(loader.load(source.plugin, source.url), source.origin, source.headers),
                    source);
        }
        String sourceUrl = liveDirectoryUrl(source.url, source.origin);
        if (sourceUrl != null && sourceUrl.startsWith("file://")) {
            File localFile = new File(URI.create(sourceUrl));
            try (InputStream in = new FileInputStream(localFile)) {
                return inheritSourceEpg(
                        parse(Cms.read(in, MAX_BYTES), sourceUrl, source.headers), source);
            }
        }
        if (!Cms.isHttp(sourceUrl)) throw new IOException("直播列表地址不是 HTTP(S)");
        URL next = new URL(Cms.normalizeHttp(sourceUrl));
        long deadline = System.nanoTime() + source.timeoutMs * 1000000L;
        Map<String, String> requestHeaders = new LinkedHashMap<>(source.headers);
        boolean forceDirect = false;
        boolean freshGet = false;
        for (int hop = 0; hop < 6; hop++) {
            Exchange attempt = new Exchange(Exchange.Kind.LIST, deadline, freshGet ? 1 : 0, hop);
            int remaining = attempt.budget();
            boolean canFallbackDirect = !freshGet && ProxyAddress.hasActiveHttpProxy(next);
            HttpURLConnection connection =
                    Cms.openDualStackConnection(next, null, false, forceDirect);
            connection.setConnectTimeout((int) Math.min(remaining, 12000));
            connection.setReadTimeout((int) Math.min(remaining, 12000));
            connection.setInstanceFollowRedirects(false);
            Map<String, String> outgoing =
                    ProxyAddress.requestHeaders(next.toString(), requestHeaders);
            for (Map.Entry<String, String> h : outgoing.entrySet()) {
                String key = h.getKey().toLowerCase(Locale.ROOT);
                if (key.equals("accept-encoding")) continue;
                if (freshGet
                        && (key.equals("range")
                                || key.equals("if-range")
                                || key.equals("cache-control")
                                || key.equals("connection"))) continue;
                connection.setRequestProperty(h.getKey(), h.getValue());
            }
            connection.setRequestProperty("Accept-Encoding", freshGet ? "identity" : "gzip");
            if (freshGet) {
                connection.setRequestProperty("Connection", "close");
                connection.setRequestProperty("Cache-Control", "no-cache, no-transform");
                connection.setUseCaches(false);
            }
            java.util.concurrent.Future<?> timer = attempt.watch(connection);
            try {
                RequestScope.attach(connection);
                int status = attempt.status = connection.getResponseCode();
                if (status < 0) throw new EOFException("未收到直播源响应");
                attempt.phase = Phase.HTTP;
                if (canFallbackDirect && ProxyAddress.shouldRetryDirectAfterStatus(status)) {
                    attempt.finish(null);
                    forceDirect = true;
                    freshGet = true;
                    hop--;
                    continue;
                }
                if (status == 301
                        || status == 302
                        || status == 303
                        || status == 307
                        || status == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) throw new IOException("直播列表重定向没有地址");
                    URL target = new URL(next, location);
                    if (!Cms.isHttp(target.toString())) throw new IOException("直播列表重定向协议不受支持");
                    if (!sameOrigin(next, target)) {
                        Iterator<String> keys = requestHeaders.keySet().iterator();
                        while (keys.hasNext()) {
                            String key = keys.next();
                            if (key.equalsIgnoreCase("Cookie")
                                    || key.equalsIgnoreCase("Authorization")) keys.remove();
                        }
                    }
                    attempt.phase = Phase.REDIRECT;
                    attempt.finish(null);
                    next = target;
                    continue;
                }
                if (status < 200 || status >= 300) throw new IOException("直播列表返回 HTTP " + status);
                String mime = connection.getContentType();
                byte[] bytes;
                try (ResponseInput response = responseInput(connection, attempt)) {
                    bytes = readPlaylist(response, deadline);
                    response.verifyComplete();
                }
                String coding = connection.getContentEncoding();
                if (coding != null
                        && !coding.trim().isEmpty()
                        && !"identity".equalsIgnoreCase(coding)) {
                    attempt.phase = Phase.HTTP_GZIP;
                    attempt.layers++;
                    if (!"gzip".equalsIgnoreCase(coding) && !"x-gzip".equalsIgnoreCase(coding))
                        throw new java.util.zip.ZipException("未知压缩格式");
                    bytes = unzipPlaylist(bytes, deadline);
                }
                String explicitCharset = null;
                if (mime != null) {
                    Matcher m =
                            Pattern.compile(
                                            "charset\\s*=\\s*[\"']?([A-Za-z0-9_-]+)",
                                            Pattern.CASE_INSENSITIVE)
                                    .matcher(mime);
                    if (m.find()) explicitCharset = m.group(1);
                }
                String text;
                try {
                    text = decodePayloadBytes(bytes, explicitCharset, attempt);
                } catch (java.nio.charset.UnsupportedCharsetException
                        | java.nio.charset.IllegalCharsetNameException e) {
                    throw new IOException("直播列表字符编码不受支持", e);
                }
                attempt.phase = Phase.FORMAT;
                Catalog result =
                        inheritSourceEpg(parse(text, next.toString(), requestHeaders), source);
                attempt.budget();
                attempt.phase = Phase.COMPLETE;
                attempt.channels = result.channelCount();
                attempt.finish(null);
                return result;
            } catch (Exception error) {
                attempt.finish(error);
                RequestScope.checkCurrent();
                if (!(error instanceof IOException)) throw error;
                Failure kind = classify(error);
                boolean noStatus = attempt.phase == Phase.STATUS;
                boolean proxyFailure =
                        noStatus
                                && canFallbackDirect
                                && (kind == Failure.CONNECT || kind == Failure.TIMEOUT);
                if (deadline <= System.nanoTime()) {
                    SocketTimeoutException timeout = new SocketTimeoutException("直播列表请求超时");
                    timeout.initCause(error);
                    throw timeout;
                }
                if (!proxyFailure && (freshGet || !attempt.retryable(kind))) {
                    if (noStatus && (kind == Failure.EOF || kind == Failure.SOCKET))
                        throw new NoResponse((IOException) error);
                    throw error;
                }
                // Never concatenate responses. A single fresh GET shares the first call's
                // deadline and redirect limit, even for an EOF before the status line.
                if (canFallbackDirect) forceDirect = true;
                freshGet = true;
                hop--;
            } finally {
                timer.cancel(false);
                RequestScope.detach(connection);
                connection.disconnect();
            }
        }
        throw new IOException("直播列表重定向次数过多");
    }

    private static boolean isShortResponse(Throwable error) {
        if (error instanceof EOFException) return true;
        if (!(error instanceof IOException) || error.getMessage() == null) return false;
        String detail = error.getMessage().toLowerCase(Locale.ROOT);
        return detail.startsWith("unexpected end") || detail.startsWith("premature eof");
    }

    // HTTP readers may report a clean EOF for a closed, short fixed-length body. Validate the
    // wire bytes before decompression so a valid first channel cannot replace a complete list.
    // Transfer-Encoding owns framing when present; its decoder reports truncated chunks itself.
    static ResponseInput responseInput(HttpURLConnection connection, Exchange tx)
            throws IOException {
        tx.phase = Phase.RANGE;
        if (tx.status == 206 || connection.getHeaderField("Content-Range") != null)
            throw new EOFException("响应只包含部分内容");
        tx.phase = Phase.LENGTH;
        String transfer = connection.getHeaderField("Transfer-Encoding");
        tx.chunked = transfer != null && !transfer.trim().isEmpty();
        if (!tx.chunked) {
            String length = connection.getHeaderField("Content-Length");
            if (length != null) {
                try {
                    tx.expected = Long.parseLong(length.trim());
                } catch (NumberFormatException invalid) {
                    throw new ProtocolException("响应长度无效");
                }
                if (tx.expected < 0) throw new ProtocolException("响应长度无效");
            }
        }
        tx.phase = Phase.BODY;
        return new ResponseInput(connection.getInputStream(), tx);
    }

    static final class ResponseInput extends FilterInputStream {
        private final Exchange tx;

        ResponseInput(InputStream input, Exchange tx) {
            super(input);
            this.tx = tx;
        }

        @Override
        public int read() throws IOException {
            int value = in.read();
            if (value < 0) verifyComplete();
            else tx.bytes++;
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int size = in.read(buffer, offset, length);
            if (size < 0) verifyComplete();
            else {
                tx.bytes += size;
                tx.budget();
            }
            return size;
        }

        void verifyComplete() throws EOFException {
            if (tx.expected >= 0 && tx.bytes != tx.expected) {
                tx.phase = Phase.LENGTH;
                throw new EOFException("响应内容不完整");
            }
        }
    }

    private static byte[] readPlaylist(InputStream stream, long deadline) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] block = new byte[8192];
        for (int n; (n = stream.read(block)) != -1; ) {
            RequestScope.checkCurrent();
            if (System.nanoTime() > deadline) throw new SocketTimeoutException("直播列表请求超时");
            if (n > MAX_BYTES - buffer.size()) throw new IOException("直播列表超过 8 MB");
            buffer.write(block, 0, n);
        }
        return buffer.toByteArray();
    }

    // Only decompress once the TV transport adapter has checked the complete encoded entity.
    private static byte[] unzipPlaylist(byte[] raw, long deadline) throws IOException {
        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(raw))) {
            return readPlaylist(gzip, deadline);
        } catch (EOFException incomplete) {
            java.util.zip.ZipException invalid = new java.util.zip.ZipException("压缩文件残缺");
            invalid.initCause(incomplete);
            throw invalid;
        }
    }

    public static String decodePayloadBytes(byte[] bytes, String explicitCharset)
            throws IOException {
        return decodePayloadBytes(bytes, explicitCharset, null);
    }

    private static String decodePayloadBytes(byte[] bytes, String explicitCharset, Exchange tx)
            throws IOException {
        if (bytes == null || bytes.length == 0) return "";
        boolean gzipMagic =
                bytes.length >= 2 && (bytes[0] & 0xff) == 0x1f && (bytes[1] & 0xff) == 0x8b;
        if (gzipMagic) {
            if (tx != null) {
                tx.phase = Phase.FILE_GZIP;
                tx.layers++;
            }
            bytes = unzipPlaylist(bytes, tx != null ? tx.deadline : Long.MAX_VALUE);
        }
        if (tx != null) {
            tx.phase = Phase.CHARSET;
            tx.decoded = bytes.length;
        }
        boolean utf16Bom =
                bytes.length >= 2
                        && (((bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xfe)
                                || ((bytes[0] & 0xff) == 0xfe && (bytes[1] & 0xff) == 0xff));
        boolean imageCarrier =
                (bytes.length >= 2 && (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xd8)
                        || (bytes.length >= 4
                                && (bytes[0] & 0xff) == 0x89
                                && bytes[1] == 'P'
                                && bytes[2] == 'N'
                                && bytes[3] == 'G')
                        || (bytes.length >= 4
                                && bytes[0] == 'G'
                                && bytes[1] == 'I'
                                && bytes[2] == 'F'
                                && bytes[3] == '8');
        if (imageCarrier) return Cms.document(bytes);
        String label = explicitCharset == null ? "" : explicitCharset.trim();
        if (utf16Bom) label = "UTF-16";
        else if (bytes.length >= 3
                && (bytes[0] & 255) == 0xef
                && (bytes[1] & 255) == 0xbb
                && (bytes[2] & 255) == 0xbf) label = "UTF-8";
        java.nio.ByteBuffer payload = java.nio.ByteBuffer.wrap(bytes);
        if (!label.isEmpty()) return Charset.forName(label).newDecoder().decode(payload).toString();
        try {
            return Charset.forName("UTF-8").newDecoder().decode(payload).toString();
        } catch (java.nio.charset.CharacterCodingException legacy) {
            Charset fallback = Charset.forName(Charset.isSupported("GB18030") ? "GB18030" : "GBK");
            return fallback.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        }
    }

    public static Catalog parse(String text, String origin, Map<String, String> inheritedHeaders)
            throws Exception {
        if (text == null || text.length() > MAX_BYTES) throw new IOException("直播列表为空或超过大小限制");
        text = text.replaceFirst("^\\uFEFF", "").trim();
        if (text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
            try {
                Object unwrapped = new JSONTokener(text).nextValue();
                if (unwrapped instanceof String) {
                    text = ((String) unwrapped).replaceFirst("^\\uFEFF", "").trim();
                }
            } catch (Exception ignored) {
            }
        }
        if (!text.startsWith("{")
                && !text.startsWith("[")
                && !text.startsWith("#EXTM3U")
                && !text.startsWith("<")
                && !text.contains("#EXTINF:")
                && !text.contains(",#genre#")
                && (!text.contains("://") || text.contains("**"))) {
            try {
                String doc =
                        Cms.document(text.getBytes("UTF-8")).replaceFirst("^\\uFEFF", "").trim();
                if (!doc.equals(text)
                        && (doc.startsWith("{")
                                || doc.startsWith("[")
                                || doc.startsWith("#EXTM3U")
                                || doc.contains("#EXTINF:")
                                || doc.contains("://"))) {
                    text = doc;
                } else {
                    String candidate = text;
                    int star = candidate.lastIndexOf("**");
                    if (star >= 0 && star + 2 < candidate.length()) {
                        candidate = candidate.substring(star + 2).trim();
                    }
                    String encoded =
                            candidate.replaceAll("\\s+", "").replace('-', '+').replace('_', '/');
                    String alphabet =
                            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
                    ByteArrayOutputStream decoded = new ByteArrayOutputStream();
                    int bits = 0, count = 0;
                    for (int i = 0; i < encoded.length() && encoded.charAt(i) != '='; i++) {
                        int v = alphabet.indexOf(encoded.charAt(i));
                        if (v < 0) break;
                        bits = (bits << 6) | v;
                        count += 6;
                        if (count >= 8) {
                            count -= 8;
                            decoded.write((bits >> count) & 255);
                        }
                    }
                    String str =
                            new String(decoded.toByteArray(), "UTF-8")
                                    .replaceFirst("^\\uFEFF", "")
                                    .trim();
                    if (str.startsWith("#EXTM3U")
                            || str.contains("#EXTINF:")
                            || str.contains(",#genre#")
                            || str.contains("://")
                            || str.startsWith("{")
                            || str.startsWith("[")) {
                        text = str;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        Catalog out = new Catalog();
        out.origin = origin == null ? "" : origin;
        String lower = text.substring(0, Math.min(100, text.length())).toLowerCase(Locale.ROOT);
        if (lower.startsWith("<!doctype html") || lower.startsWith("<html"))
            throw new IOException("直播列表返回网页，未读取到频道");
        if (text.startsWith("{") || text.startsWith("[")) {
            JSONTokener tokener = new JSONTokener(Cms.withoutComments(text));
            Object root = tokener.nextValue();
            if (tokener.nextClean() != 0) throw new JSONException("直播列表包含未解析内容");
            parseJson(root, "默认", out, inheritedHeaders, 0);
        } else {
            if (text.contains("#EXT-X-TARGETDURATION:")
                    || text.contains("#EXT-X-STREAM-INF:")
                    || text.contains("#EXT-X-MEDIA-SEQUENCE:"))
                throw new IOException("此地址返回 HLS 播放清单，不是直播频道目录");
            parseText(text, out, inheritedHeaders);
        }
        if (out.channelCount() == 0) throw new IOException("直播列表没有可识别的频道");
        return out;
    }

    private static void parseJson(
            Object item, String group, Catalog out, Map<String, String> inherited, int depth)
            throws Exception {
        if (depth > 8) throw new IOException("直播分组层级过深");
        if (item instanceof JSONArray) {
            JSONArray a = (JSONArray) item;
            for (int i = 0; i < a.length(); i++)
                parseJson(a.opt(i), group, out, inherited, depth + 1);
            return;
        }
        if (!(item instanceof JSONObject)) return;
        JSONObject j = (JSONObject) item;
        Map<String, String> headers = new LinkedHashMap<>();
        if (inherited != null) headers.putAll(inherited);
        copyHeaders(headers, j.opt("headers"));
        copyHeaders(headers, j.opt("header"));
        header(headers, "User-Agent", j.optString("ua", ""));
        header(headers, "Referer", j.optString("referer", ""));
        header(headers, "Origin", j.optString("origin", ""));
        if (j.has("lives") || j.has("groups") || j.has("channels")) {
            for (String epgKey : EPG_OPTION_KEYS) {
                String val = j.optString(epgKey, "").trim();
                if (!val.isEmpty() && !out.options.containsKey(epgKey)) {
                    out.options.put(epgKey, val);
                }
            }
        }
        if (j.has("lives")) {
            parseJson(j.opt("lives"), group, out, headers, depth + 1);
            return;
        }
        if (j.has("groups")) {
            parseJson(j.opt("groups"), group, out, headers, depth + 1);
            return;
        }
        if (j.has("channels")) {
            parseJson(
                    j.opt("channels"),
                    j.optString("name", j.optString("group", group)),
                    out,
                    headers,
                    depth + 1);
            return;
        }
        Channel channel = new Channel();
        channel.name = j.optString("name", j.optString("title", "未命名频道"));
        channel.logo = resolve(out.origin, j.optString("logo", j.optString("tvg-logo", "")));
        channel.id = j.optString("id", j.optString("tvg-id", ""));
        channel.options.putAll(attributes(j));
        Object urls = j.has("urls") ? j.opt("urls") : j.opt("url");
        JSONArray a = urls instanceof JSONArray ? (JSONArray) urls : new JSONArray().put(urls);
        for (int i = 0; i < a.length(); i++) {
            Object u = a.opt(i);
            if (u == null || u == JSONObject.NULL) continue;
            if (u instanceof JSONObject) {
                JSONObject value = (JSONObject) u;
                Map<String, String> hs = new LinkedHashMap<>(headers);
                copyHeaders(hs, value.opt("headers"));
                copyHeaders(hs, value.opt("header"));
                List<Stream> streams = streams(value.optString("url"), out.origin, hs);
                for (Stream stream : streams) {
                    stream.label = value.optString("name", stream.label);
                    stream.options.putAll(attributes(value));
                }
                channel.streams.addAll(streams);
            } else channel.streams.addAll(streams(u.toString(), out.origin, headers));
        }
        add(out, j.optString("group", j.optString("group-title", group)), channel);
    }

    private static void parseText(String text, Catalog out, Map<String, String> inherited)
            throws Exception {
        String[] lines = text.split("\\r\\n?|\\n");
        if (lines.length > MAX_LINES) throw new IOException("直播列表行数过多");
        boolean m3u = text.startsWith("#EXTM3U") || text.contains("#EXTINF:");
        String group = "默认";
        Channel pending = null;
        Map<String, String> local = new LinkedHashMap<>();
        Map<String, String> opts = new LinkedHashMap<>();
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXTM3U")) {
                out.options.putAll(attrs(line));
                continue;
            }
            if (line.startsWith("#EXTINF:")) {
                // Preserve VLC directives supplied before the actual channel metadata.
                if (pending != null && opts.isEmpty()) throw new EOFException("频道地址缺失");
                int comma = unquotedComma(line);
                String metadata = comma < 0 ? line : line.substring(0, comma);
                Map<String, String> attrs = attrs(metadata);
                pending = new Channel();
                pending.options.putAll(attrs);
                String tvgName = attrs.get("tvg-name");
                String trailing = comma < 0 ? "" : line.substring(comma + 1).trim();
                pending.name =
                        !trailing.isEmpty()
                                ? trailing
                                : (tvgName != null && !tvgName.trim().isEmpty()
                                        ? tvgName.trim()
                                        : "未命名频道");
                String tvgLogo = attrs.get("tvg-logo");
                pending.logo = resolve(out.origin, tvgLogo != null ? tvgLogo : "");
                String tvgId = attrs.get("tvg-id");
                pending.id = tvgId != null ? tvgId : "";
                String grp = attrs.get("group-title");
                group = grp != null ? grp : "默认";
                continue;
            }
            if (line.startsWith("#EXTGRP:")) {
                group = line.substring(8).trim();
                continue;
            }
            if (line.startsWith("#EXTVLCOPT:")) {
                String option = line.substring(11);
                int eq = option.indexOf('=');
                if (eq > 0) {
                    String key = option.substring(0, eq).trim(),
                            value = option.substring(eq + 1).trim();
                    opts.put(key, value);
                    if (key.equalsIgnoreCase("http-user-agent")) header(local, "User-Agent", value);
                    if (key.equalsIgnoreCase("http-referrer")
                            || key.equalsIgnoreCase("http-referer"))
                        header(local, "Referer", value);
                    if (key.equalsIgnoreCase("http-cookie")) header(local, "Cookie", value);
                }
                continue;
            }
            if (line.startsWith("#KODIPROP:")) {
                String option = line.substring(10);
                int eq = option.indexOf('=');
                if (eq > 0) opts.put(option.substring(0, eq), option.substring(eq + 1));
                continue;
            }
            if (line.startsWith("#")) continue;
            Map<String, String> hs = new LinkedHashMap<>();
            if (inherited != null) hs.putAll(inherited);
            if (m3u && pending != null) {
                header(hs, "User-Agent", pending.options.get("http-user-agent"));
                header(hs, "Referer", pending.options.get("http-referrer"));
            }
            hs.putAll(local);
            if (m3u) {
                if (pending == null) {
                    pending = new Channel();
                    pending.name = "频道 " + (out.channelCount() + 1);
                }
                if (INCOMPLETE_HTTP.matcher(line).matches()) throw new EOFException("频道地址缺失");
                pending.streams.addAll(streams(line, out.origin, hs));
                if (pending.streams.isEmpty()) throw new EOFException("频道地址缺失");
                for (Stream s : pending.streams) s.options.putAll(opts);
                add(out, group, pending);
                pending = null;
                local.clear();
                opts.clear();
            } else {
                int comma = line.indexOf(',');
                if (comma <= 0) continue;
                String name = line.substring(0, comma).trim(),
                        address = line.substring(comma + 1).trim();
                if (address.isEmpty() || INCOMPLETE_HTTP.matcher(address).matches())
                    throw new EOFException("频道地址缺失");
                if (address.equalsIgnoreCase("#genre#")) {
                    group = name;
                    continue;
                }
                Channel channel = new Channel();
                channel.name = name;
                channel.streams.addAll(streams(address, out.origin, hs));
                add(out, group, channel);
            }
        }
        if (pending != null) throw new EOFException("频道地址缺失");
    }

    private static final Pattern INCOMPLETE_HTTP = Pattern.compile("(?i)https?:/{0,2}");
    private static final Pattern ALTERNATIVE_STREAM =
            Pattern.compile("#(?=[A-Za-z][A-Za-z0-9+.-]*://)");
    private static final Pattern INLINE_HEADER =
            Pattern.compile("@(?i:User-Agent|Referer|Cookie|Origin)=");
    private static final Pattern BARE_HOST_PORT = Pattern.compile("^[A-Za-z0-9.-]+:\\d+/.*");
    private static final Pattern ABSOLUTE_STREAM = Pattern.compile("^[A-Za-z][A-Za-z0-9+.-]*://.*");
    private static final Pattern LOCAL_STREAM =
            Pattern.compile("^(?i:magnet|content|file|javascript):.*");
    private static final Pattern ATTRIBUTES =
            Pattern.compile("([A-Za-z0-9_-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s]+))");

    private static List<Stream> streams(
            String value, String origin, Map<String, String> inherited) {
        List<Stream> out = new ArrayList<>();
        if (value == null) return out;
        // A fragment is not automatically an alternative stream: split only before a scheme.
        for (String part : ALTERNATIVE_STREAM.split(value.trim())) {
            if (part.isEmpty()) continue;
            Stream s = new Stream();
            if (inherited != null) s.headers.putAll(inherited);
            int pipe = part.indexOf('|');
            if (pipe >= 0) {
                String query = part.substring(pipe + 1);
                part = part.substring(0, pipe);
                for (String pair : query.split("&")) {
                    int eq = pair.indexOf('=');
                    if (eq > 0) {
                        String k = decode(pair.substring(0, eq)),
                                v = decode(pair.substring(eq + 1));
                        s.options.put(k, v);
                        header(s.headers, k, v);
                    }
                }
            }
            Matcher headers = INLINE_HEADER.matcher(part);
            int first = -1, start = 0;
            String key = null;
            while (headers.find()) {
                if (first < 0) first = headers.start();
                if (key != null) header(s.headers, key, part.substring(start, headers.start()));
                key = part.substring(headers.start() + 1, headers.end() - 1);
                start = headers.end();
            }
            if (key != null) {
                header(s.headers, key, part.substring(start));
                part = part.substring(0, first);
            }
            int dollar = part.lastIndexOf('$');
            int schemeSep = part.indexOf("://");
            if (dollar > (schemeSep >= 0 ? schemeSep + 3 : 0)
                    && dollar + 1 < part.length()
                    && part.charAt(dollar + 1) != '{') {
                String tail = part.substring(dollar + 1).trim();
                boolean hasQuery = part.indexOf('?') >= 0 && dollar > part.indexOf('?');
                boolean looksLikeLabel =
                        !hasQuery
                                ? tail.matches("[^/?=&$]{1,40}")
                                : (tail.matches("[^/?=&$#]{1,32}")
                                        && (!tail.matches("[\\x00-\\x7F]+")
                                                || tail.matches(
                                                        "(?i).*(?:hd|sd|fhd|uhd|4k|8k|ipv[46]|line|bak|flv|hls|m3u8|\\d+p).*")));
                if (looksLikeLabel) {
                    s.label = tail;
                    part = part.substring(0, dollar);
                }
            }
            s.url = resolve(origin, part.trim());
            if (!s.url.isEmpty()) out.add(s);
        }
        return out;
    }

    private static void add(Catalog out, String group, Channel channel) throws IOException {
        if (channel.streams.isEmpty()) return;
        if (out.channelCount() >= MAX_CHANNELS) throw new IOException("直播频道超过 12000 个");
        Group target = null;
        for (Group g : out.groups)
            if (g.name.equals(group)) {
                target = g;
                break;
            }
        if (target == null) {
            target = new Group();
            target.name = group == null || group.isEmpty() ? "默认" : group;
            out.groups.add(target);
        }
        target.channels.add(channel);
    }

    private static String resolve(String origin, String value) {
        if (value == null || value.trim().isEmpty()) return "";
        value = value.trim();
        if (value.startsWith("//")) {
            String scheme =
                    origin != null && origin.regionMatches(true, 0, "https:", 0, 6)
                            ? "https:"
                            : "http:";
            return scheme + value;
        }
        if (BARE_HOST_PORT.matcher(value).matches()) {
            return "http://" + value;
        }
        if (ABSOLUTE_STREAM.matcher(value).matches() || LOCAL_STREAM.matcher(value).matches()) {
            return value;
        }
        try {
            return Cms.resolve(origin, value);
        } catch (Exception ignored) {
            return value;
        }
    }

    /** TVBox's do=live&type=txt wrapper points at a catalogue, not a video or JAR. */
    private static Map<String, String> liveDirectoryQuery(String value) {
        if (value == null || value.length() > 16384) return null;
        String query;
        if (value.startsWith("proxy://")) {
            query = value.substring(8);
            if (query.startsWith("?")) query = query.substring(1);
        } else {
            try {
                URL url = new URL(value);
                if (!(url.getProtocol().equals("http") || url.getProtocol().equals("https"))
                        || !(url.getHost().equals("127.0.0.1")
                                || url.getHost().equals("localhost")
                                || url.getHost().equals("[::1]"))
                        || !url.getPath().equals("/proxy")) return null;
                query = url.getQuery();
            } catch (Exception e) {
                return null;
            }
        }
        if (query == null) return null;
        Map<String, String> values = new LinkedHashMap<>();
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq < 0) continue;
            String key = decode(pair.substring(0, eq));
            // URI query '+' is literal: standard Base64 can contain it.
            String decoded = decode(pair.substring(eq + 1).replace("+", "%2B"));
            if (values.containsKey(key)) values.put("duplicate", "true");
            values.put(key, decoded);
        }
        return "live".equals(values.get("do")) && "txt".equals(values.get("type")) ? values : null;
    }

    private static String liveDirectoryUrl(String value, String origin) throws IOException {
        Map<String, String> query = liveDirectoryQuery(value);
        if (query == null) return value;
        String ext = query.get("ext");
        if (ext == null || ext.trim().isEmpty() || query.containsKey("duplicate"))
            throw new IOException("直播目录包装地址缺少有效 ext 参数");
        ext = ext.trim();
        if (!(Cms.isHttp(ext)
                || ext.startsWith("file://")
                || ext.startsWith("./")
                || ext.startsWith("../"))) {
            // Keep API 23 compatibility: java.util.Base64 requires Android API 26.
            String encoded = ext.replaceAll("\\s", "").replace('-', '+').replace('_', '/');
            if (!encoded.matches("[A-Za-z0-9+/]+={0,2}")
                    || encoded.length() % 4 == 1
                    || (encoded.contains("=") && encoded.length() % 4 != 0))
                throw new IOException("直播目录 ext 不是有效的地址或 Base64");
            ByteArrayOutputStream decoded = new ByteArrayOutputStream();
            String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
            int bits = 0, count = 0;
            for (int i = 0; i < encoded.length() && encoded.charAt(i) != '='; i++) {
                bits = (bits << 6) | alphabet.indexOf(encoded.charAt(i));
                count += 6;
                if (count >= 8) {
                    count -= 8;
                    decoded.write((bits >> count) & 255);
                }
            }
            ext = new String(decoded.toByteArray(), "UTF-8").trim();
        }
        String target = resolve(origin, ext);
        if (Cms.isHttp(target)) return target;
        if (target.startsWith("file://") && origin != null && origin.startsWith("file://"))
            return target;
        throw new IOException("直播目录 ext 必须指向 HTTP(S) 或本地包内的列表");
    }

    /** Split directory placeholders from ordinary inline channels without discarding either. */
    private static Object separateDirectories(
            Object item, Source parent, List<Source> directories, int depth) throws Exception {
        if (depth > 8) throw new IOException("直播分组层级过深");
        if (item instanceof JSONArray) {
            JSONArray remaining = new JSONArray();
            JSONArray items = (JSONArray) item;
            for (int i = 0; i < items.length(); i++) {
                Object next = separateDirectories(items.opt(i), parent, directories, depth + 1);
                if (next != null) remaining.put(next);
            }
            return remaining.length() == 0 ? null : remaining;
        }
        if (!(item instanceof JSONObject)) return item;
        JSONObject object = new JSONObject(item.toString());
        Source scoped = new Source();
        scoped.name = object.optString("name", object.optString("group", parent.name));
        scoped.origin = parent.origin;
        scoped.owner = parent.owner;
        scoped.feedKey = parent.selectionKey();
        scoped.timeoutMs =
                object.has("timeout")
                        ? Math.max(1000, Math.min(30000, object.optInt("timeout", 15) * 1000))
                        : parent.timeoutMs;
        scoped.headers.putAll(parent.headers);
        scoped.options.putAll(parent.options);
        scoped.options.putAll(attributes(object));
        copyHeaders(scoped.headers, object.opt("headers"));
        copyHeaders(scoped.headers, object.opt("header"));
        header(scoped.headers, "User-Agent", object.optString("ua", ""));
        header(scoped.headers, "Referer", object.optString("referer", ""));
        header(scoped.headers, "Origin", object.optString("origin", ""));
        String children =
                object.has("groups") ? "groups" : object.has("channels") ? "channels" : "";
        if (!children.isEmpty()) {
            Object remaining =
                    separateDirectories(object.opt(children), scoped, directories, depth + 1);
            if (remaining == null) return null;
            object.put(children, remaining);
            return object;
        }
        Object urls = object.has("urls") ? object.opt("urls") : object.opt("url");
        JSONArray entries =
                urls instanceof JSONArray ? (JSONArray) urls : new JSONArray().put(urls);
        JSONArray remaining = new JSONArray();
        boolean extracted = false;
        for (int i = 0; i < entries.length(); i++) {
            Object entry = entries.opt(i);
            String url =
                    entry instanceof JSONObject
                            ? ((JSONObject) entry).optString("url", "")
                            : entry instanceof String ? (String) entry : "";
            if (liveDirectoryQuery(url) == null) {
                remaining.put(entry);
                continue;
            }
            Source directory = new Source();
            directory.name = scoped.name;
            directory.url = url;
            directory.origin = scoped.origin;
            directory.owner = scoped.owner;
            directory.feedKey =
                    "dir:"
                            + UUID.nameUUIDFromBytes(
                                    (scoped.selectionKey() + "\n" + entry.toString())
                                            .getBytes("UTF-8"));
            directory.timeoutMs = scoped.timeoutMs;
            directory.headers.putAll(scoped.headers);
            directory.options.putAll(scoped.options);
            if (entry instanceof JSONObject) {
                JSONObject definition = (JSONObject) entry;
                directory.name = definition.optString("name", directory.name);
                copyHeaders(directory.headers, definition.opt("headers"));
                copyHeaders(directory.headers, definition.opt("header"));
            }
            directories.add(directory);
            if (directories.size() > MAX_CHANNELS) throw new IOException("直播目录数量过多");
            extracted = true;
        }
        if (!extracted) return object;
        if (remaining.length() == 0) return null;
        object.remove("url");
        object.put("urls", remaining);
        return object;
    }

    private static Map<String, String> attrs(String value) {
        Map<String, String> out = new LinkedHashMap<>();
        Matcher m = ATTRIBUTES.matcher(value);
        while (m.find())
            out.put(
                    m.group(1).toLowerCase(Locale.ROOT),
                    m.group(2) != null ? m.group(2) : m.group(3) != null ? m.group(3) : m.group(4));
        return out;
    }

    private static int unquotedComma(String value) {
        char quote = 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
            } else if (c == '\"' || c == '\'') quote = c;
            else if (c == ',') return i;
        }
        return -1;
    }

    private static Map<String, String> attributes(JSONObject object) {
        Map<String, String> out = new LinkedHashMap<>();
        Iterator<String> keys = object.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            Object value = object.opt(key);
            if (value != null
                    && value != JSONObject.NULL
                    && !(value instanceof JSONObject)
                    && !(value instanceof JSONArray)) out.put(key, String.valueOf(value));
        }
        return out;
    }

    private static void copyHeaders(Map<String, String> target, Object value) {
        if (value instanceof String)
            try {
                value = new JSONObject((String) value);
            } catch (Exception ignored) {
                return;
            }
        if (value instanceof JSONObject) {
            JSONObject j = (JSONObject) value;
            Iterator<String> keys = j.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                header(target, key, j.optString(key));
            }
        }
    }

    private static void header(Map<String, String> target, String key, String value) {
        if (key == null
                || value == null
                || value.isEmpty()
                || !key.matches("[A-Za-z0-9_-]+")
                || value.contains("\r")
                || value.contains("\n")) return;
        String canonical = key;
        for (String known :
                new String[] {"User-Agent", "Referer", "Cookie", "Origin", "Authorization"})
            if (key.equalsIgnoreCase(known)) canonical = known;
        target.put(canonical, value);
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value, "UTF-8");
        } catch (Exception ignored) {
            return value;
        }
    }

    private static boolean sameOrigin(URL a, URL b) {
        return a.getProtocol().equalsIgnoreCase(b.getProtocol())
                && a.getHost().equalsIgnoreCase(b.getHost())
                && a.getPort() == b.getPort();
    }
}
