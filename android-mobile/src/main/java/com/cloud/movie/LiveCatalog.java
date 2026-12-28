package com.cloud.movie;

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

    private static final Pattern CHARSET_PATTERN =
            Pattern.compile("charset\\s*=\\s*[\"']?([A-Za-z0-9_-]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern EMPTY_HTTP = Pattern.compile("(?i)https?:/{0,2}");
    private static final Pattern MULTI_STREAM_SPLIT =
            Pattern.compile("#(?=[A-Za-z][A-Za-z0-9+.-]*://)");
    private static final Pattern INLINE_HEADER_TOKEN =
            Pattern.compile("@(?i:User-Agent|Referer|Cookie|Origin)=");
    private static final Pattern HOST_PORT_PATH = Pattern.compile("^[A-Za-z0-9.-]+:\\d+/.*");
    private static final Pattern SCHEME_URL = Pattern.compile("^[A-Za-z][A-Za-z0-9+.-]*://.*");
    private static final Pattern PSEUDO_SCHEME_URL =
            Pattern.compile("^(?i:magnet|content|file|javascript):.*");

    public static final class Source {
        public String name = "直播", url = "", origin = "";
        private String websiteKey = "";
        Cms.Config subscription;
        String channelMemoryKey = "";

        public String selectionKey() {
            return websiteKey.isEmpty() ? (url == null ? "" : url) : websiteKey;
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
            c.websiteKey = websiteKey;
            c.subscription = subscription;
            c.channelMemoryKey = channelMemoryKey;
            c.origin = origin;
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
        public String origin = "";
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

    public static final class Channel {
        public String name = "", id = "", logo = "";
        public final List<Stream> streams = new ArrayList<>();
        public final Map<String, String> options = new LinkedHashMap<>();
    }

    public static final class Stream {
        public String url = "", label = "";
        public final Map<String, String> headers = new LinkedHashMap<>(),
                options = new LinkedHashMap<>();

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

    public static List<Source> sources(String configJson, String origin) throws Exception {
        if (configJson == null || configJson.length() > MAX_BYTES)
            throw new IOException("直播配置为空或超过大小限制");
        Object root =
                new JSONTokener(Cms.withoutComments(configJson.replaceFirst("^\\uFEFF", "")))
                        .nextValue();
        Object value = root instanceof JSONObject ? ((JSONObject) root).opt("lives") : root;
        if (value == null || value == JSONObject.NULL) return Collections.emptyList();
        String rootGuide =
                root instanceof JSONObject && ((JSONObject) root).has("lives")
                        ? guideSpec(attributes((JSONObject) root), origin)
                        : "";
        JSONArray list =
                value instanceof JSONArray ? (JSONArray) value : new JSONArray().put(value);
        List<Source> out = new ArrayList<>();
        for (int i = 0; i < list.length(); i++) {
            Object item = list.opt(i);
            Source s = new Source();
            s.origin = origin == null ? "" : origin;
            if (item instanceof String) {
                s.name = "直播 " + (i + 1);
                s.url = resolve(origin, (String) item);
            } else if (item instanceof JSONObject) {
                JSONObject j = (JSONObject) item;
                s.name = j.optString("name", "直播 " + (i + 1));
                String key = j.optString("key", "").trim();
                if (key.startsWith("ct_") && key.length() > 3) s.websiteKey = key;
                s.options.putAll(attributes(j));
                copyHeaders(s.headers, j.opt("headers"));
                copyHeaders(s.headers, j.opt("header"));
                header(s.headers, "User-Agent", j.optString("ua", ""));
                header(s.headers, "Referer", j.optString("referer", ""));
                header(s.headers, "Origin", j.optString("origin", ""));
                int seconds = j.optInt("timeout", 15);
                s.timeoutMs = Math.max(1000, Math.min(30000, seconds * 1000));
                s.url = resolve(origin, j.optString("url", ""));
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
            if (!rootGuide.isEmpty() && guideSpec(s.options, s.origin).isEmpty())
                s.options.put("x-tvg-url", rootGuide);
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
            if ("频道缺少播放地址".equals(message)) return "直播列表缺少频道播放地址，请刷新或检查来源";
            if ("直播列表字符编码不受支持".equals(message)
                    || failure instanceof java.nio.charset.CharacterCodingException)
                return "直播列表字符编码无效，请检查来源";
            if ("直播列表只返回部分内容".equals(message)) return "直播源只返回部分内容，请刷新重试";
            if (failure instanceof StatusEof) return "收到直播源响应前连接已中断，请重试或切换直播源";
            if (earlyEof(failure)) return "直播源返回的列表不完整，请刷新重试";
            if (failure instanceof java.util.zip.ZipException) return "直播列表压缩数据损坏或格式不受支持，请刷新重试";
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

    public static Catalog load(Source source) throws Exception {
        return load(source, null);
    }

    // Resolve each declaration before aggregation changes the base URL. Channel-level
    // "epg" is a programme title and is never passed to this catalogue-only helper.
    static String guideSpec(Map<String, String> options, String origin) {
        Set<String> urls = new LinkedHashSet<>();
        for (String key :
                new String[] {
                    "x-tvg-url", "url-tvg", "tvg-url", "epg", "epg-url", "epg_url", "tvg-epg"
                }) {
            for (Map.Entry<String, String> entry : options.entrySet()) {
                if (!key.equalsIgnoreCase(entry.getKey()) || entry.getValue() == null) continue;
                for (String url : entry.getValue().split("(?i),\\s*(?=https?://|\\.{0,2}/)|\\s+")) {
                    if (url.startsWith("/") || url.startsWith("./") || url.startsWith("../"))
                        url = resolve(origin, url);
                    if (Cms.isHttp(url)) urls.add(url);
                }
            }
        }
        return joinGuides(urls);
    }

    static String joinGuides(Collection<String> urls) {
        StringBuilder joined = new StringBuilder();
        for (String url : urls) {
            if (url.isEmpty()) continue;
            if (joined.length() > 0) joined.append(',');
            joined.append(url);
        }
        return joined.toString();
    }

    public static Catalog load(Source source, PluginLoader loader) throws Exception {
        Catalog loaded = loadDirectory(source, loader);
        String inherited = guideSpec(source.options, source.origin);
        if (!inherited.isEmpty()) {
            String own = guideSpec(loaded.options, loaded.origin);
            loaded.options.put("x-tvg-url", own.isEmpty() ? inherited : own + "," + inherited);
        }
        return loaded;
    }

    // The parser also runs without the Android runtime in the host checks. Resolve only
    // the public Log API, and recheck log.tag.CloudTVLive on every event (no saved flag).
    static final class Trace {
        private static final String TAG = "CloudTVLive";
        private static final java.lang.reflect.Method CHECK = method("isLoggable", int.class);
        private static final java.lang.reflect.Method PRINT = method("d", String.class);

        private static java.lang.reflect.Method method(String name, Class<?> argument) {
            try {
                return Class.forName("android.util.Log").getMethod(name, String.class, argument);
            } catch (ReflectiveOperationException unavailable) {
                return null;
            }
        }

        static boolean enabled() {
            try {
                return CHECK != null
                        && PRINT != null
                        && Boolean.TRUE.equals(CHECK.invoke(null, TAG, 3));
            } catch (ReflectiveOperationException unavailable) {
                return false;
            }
        }

        private static void print(String event) {
            try {
                PRINT.invoke(null, TAG, event);
            } catch (ReflectiveOperationException unavailable) {
                // An unavailable host Log stub must not change the network result.
            }
        }

        enum GuideState {
            UNCONFIGURED,
            UNSUPPORTED,
            REQUEST,
            CACHE,
            EMPTY,
            INVALID_ROWS,
            OUTSIDE_WINDOW,
            PARSED,
            UNMATCHED,
            NO_CURRENT,
            CURRENT,
            FAILED,
            COOLDOWN,
            PARTIAL,
            REFUSED,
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
            if (enabled())
                print(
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
            if (enabled()) print("kind=LIST stage=FALLBACK channels=" + channels);
        }
    }

    static final class StatusEof extends IOException {
        StatusEof(IOException cause) {
            super("未收到直播源响应", cause);
        }
    }

    static final class Transfer {
        enum Stage {
            STATUS,
            HTTP,
            REDIRECT,
            RANGE,
            LENGTH,
            BODY,
            HTTP_GZIP,
            FILE_GZIP,
            CHARSET,
            FORMAT,
            COMPLETE
        }

        enum Fault {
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

        final boolean epg;
        final long started = System.nanoTime();
        final long deadline;
        int retry, hop, status, bytes, decoded, layers, channels;
        long expected = -1;
        boolean chunked;
        Stage stage = Stage.STATUS;

        Transfer(boolean epg, long deadline) {
            this.epg = epg;
            this.deadline = deadline;
        }

        // A socket timeout limits a single read. A peer can keep a request alive by
        // dribbling bytes. Close only this attempt at the shared absolute deadline.
        private static final java.util.concurrent.ScheduledThreadPoolExecutor TIMER =
                new java.util.concurrent.ScheduledThreadPoolExecutor(
                        1,
                        r -> {
                            Thread thread = new Thread(r, "live-http-deadline");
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

        int remaining() throws IOException {
            RequestScope.checkCurrent();
            long left = (deadline - System.nanoTime()) / 1000000L;
            if (left <= 0) throw new SocketTimeoutException("直播请求超时");
            return (int) left;
        }

        static Fault fault(Throwable error) {
            if (error == null) return Fault.NONE;
            Fault result = Fault.IO;
            for (int i = 0; error != null && i < 8; i++, error = error.getCause()) {
                if (error instanceof javax.net.ssl.SSLException) return Fault.TLS;
                if (error instanceof UnknownHostException) return Fault.DNS;
                if (error instanceof ConnectException) return Fault.CONNECT;
                if (error instanceof SocketTimeoutException) return Fault.TIMEOUT;
                if (error instanceof InterruptedIOException) return Fault.CANCELLED;
                if (error instanceof java.util.zip.ZipException) return Fault.COMPRESSION;
                if (error instanceof JSONException
                        || error instanceof java.nio.charset.CharacterCodingException)
                    return Fault.INVALID;
                if (earlyEof(error)) return Fault.EOF;
                if (error instanceof ProtocolException) result = Fault.PROTOCOL;
                if (error instanceof SocketException) result = Fault.SOCKET;
            }
            return result;
        }

        boolean recoverable(Fault reason) {
            if (reason == Fault.EOF || reason == Fault.COMPRESSION) return true;
            return (stage == Stage.STATUS || stage == Stage.BODY)
                    && (reason == Fault.SOCKET || reason == Fault.TIMEOUT);
        }

        void report(Throwable error) {
            if (!Trace.enabled()) return;
            Trace.print(
                    "kind="
                            + (epg ? "XMLTV" : "LIST")
                            + " stage="
                            + stage
                            + " reason="
                            + fault(error)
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
                            + (error != null && error.getCause() != null)
                            + " ms="
                            + (System.nanoTime() - started) / 1000000L);
        }

        byte[] read(HttpURLConnection connection, int limit) throws IOException {
            stage = Stage.RANGE;
            if (status == 206 || connection.getHeaderField("Content-Range") != null)
                throw new EOFException(epg ? "EPG 响应只包含部分内容" : "直播列表只返回部分内容");
            stage = Stage.LENGTH;
            String transfer = connection.getHeaderField("Transfer-Encoding");
            chunked = transfer != null && !transfer.trim().isEmpty();
            String length = connection.getHeaderField("Content-Length");
            if (!chunked && length != null) {
                try {
                    expected = Long.parseLong(length.trim());
                } catch (NumberFormatException invalid) {
                    throw new ProtocolException("响应长度无效");
                }
                if (expected < 0) throw new ProtocolException("响应长度无效");
            }
            stage = Stage.BODY;
            try (InputStream in = connection.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                for (int n; (n = in.read(buf)) != -1; ) {
                    bytes += n;
                    remaining();
                    if (bytes > limit) throw new IOException(epg ? "EPG 文件超过大小限制" : "直播列表超过 8 MB");
                    out.write(buf, 0, n);
                }
                if (expected >= 0 && expected != bytes) {
                    stage = Stage.LENGTH;
                    throw new EOFException("响应传输提前结束");
                }
                remaining();
                return out.toByteArray();
            }
        }
    }

    private static Catalog loadDirectory(Source source, PluginLoader loader) throws Exception {
        if (source.inline != null)
            return parse(source.inline.toString(), source.origin, source.headers);
        if (source.plugin != null) {
            if (loader == null) throw new IOException("此直播目录需要来源扩展引擎");
            return parse(loader.load(source.plugin, source.url), source.origin, source.headers);
        }
        String sourceUrl = liveDirectoryUrl(source.url, source.origin);
        if (sourceUrl != null && sourceUrl.startsWith("file://")) {
            File localFile = new File(URI.create(sourceUrl));
            try (InputStream in = new FileInputStream(localFile)) {
                return parse(Cms.read(in, MAX_BYTES), sourceUrl, source.headers);
            }
        }
        if (!Cms.isHttp(sourceUrl)) throw new IOException("直播列表地址不是 HTTP(S)");
        URL next = new URL(Cms.normalizeHttp(sourceUrl));
        long deadline = System.nanoTime() + source.timeoutMs * 1000000L;
        Map<String, String> requestHeaders = new LinkedHashMap<>(source.headers);
        boolean forceDirect = false;
        boolean retried = false;
        for (int hop = 0; hop < 6; hop++) {
            Transfer tx = new Transfer(false, deadline);
            tx.hop = hop;
            tx.retry = retried ? 1 : 0;
            int remaining = tx.remaining();
            boolean canFallbackDirect = !retried && ProxyAddress.hasActiveHttpProxy(next);
            HttpURLConnection connection = ProxyAddress.openHttpConnection(next, forceDirect);
            connection.setConnectTimeout((int) Math.min(remaining, 8000));
            connection.setReadTimeout((int) Math.min(remaining, 10000));
            connection.setInstanceFollowRedirects(false);
            for (Map.Entry<String, String> h :
                    ProxyAddress.requestHeaders(next.toString(), requestHeaders).entrySet()) {
                String key = h.getKey();
                if ("Accept-Encoding".equalsIgnoreCase(key)) continue;
                if (retried
                        && ("Range".equalsIgnoreCase(key)
                                || "If-Range".equalsIgnoreCase(key)
                                || "Connection".equalsIgnoreCase(key)
                                || "Cache-Control".equalsIgnoreCase(key))) continue;
                connection.setRequestProperty(key, h.getValue());
            }
            connection.setRequestProperty("Accept-Encoding", retried ? "identity" : "gzip");
            if (retried) {
                connection.setUseCaches(false);
                connection.setRequestProperty("Connection", "close");
                connection.setRequestProperty("Cache-Control", "no-cache, no-transform");
            }
            java.util.concurrent.Future<?> timer = tx.watch(connection);
            try {
                RequestScope.attach(connection);
                int status = tx.status = connection.getResponseCode();
                if (status < 0) throw new EOFException("未收到直播源响应");
                tx.stage = Transfer.Stage.HTTP;
                if (canFallbackDirect && ProxyAddress.shouldRetryDirectAfterStatus(status)) {
                    tx.report(null);
                    forceDirect = true;
                    retried = true;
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
                    tx.stage = Transfer.Stage.REDIRECT;
                    tx.report(null);
                    next = target;
                    continue;
                }
                if (status < 200 || status >= 300) throw new IOException("直播列表返回 HTTP " + status);
                String mime = connection.getContentType();
                byte[] bytes = tx.read(connection, MAX_BYTES);
                String encoding = connection.getContentEncoding();
                if (encoding != null
                        && !encoding.trim().isEmpty()
                        && !"identity".equalsIgnoreCase(encoding)) {
                    tx.stage = Transfer.Stage.HTTP_GZIP;
                    if (!"gzip".equalsIgnoreCase(encoding) && !"x-gzip".equalsIgnoreCase(encoding))
                        throw new java.util.zip.ZipException("直播列表压缩格式不受支持");
                    tx.layers++;
                    bytes = inflateList(bytes, deadline);
                }
                String explicitCharset = null;
                if (mime != null) {
                    Matcher m = CHARSET_PATTERN.matcher(mime);
                    if (m.find()) explicitCharset = m.group(1);
                }
                String text;
                try {
                    text = decodePayloadBytes(bytes, explicitCharset, tx);
                } catch (java.nio.charset.UnsupportedCharsetException
                        | java.nio.charset.IllegalCharsetNameException e) {
                    throw new IOException("直播列表字符编码不受支持", e);
                }
                tx.stage = Transfer.Stage.FORMAT;
                Catalog result = parse(text, next.toString(), requestHeaders);
                tx.remaining();
                tx.stage = Transfer.Stage.COMPLETE;
                tx.channels = result.channelCount();
                tx.report(null);
                return result;
            } catch (Exception failure) {
                tx.report(failure);
                RequestScope.checkCurrent();
                if (!(failure instanceof IOException)) throw failure;
                Transfer.Fault fault = Transfer.fault(failure);
                boolean beforeStatus = tx.stage == Transfer.Stage.STATUS;
                boolean proxyFallback =
                        beforeStatus
                                && canFallbackDirect
                                && (fault == Transfer.Fault.CONNECT
                                        || fault == Transfer.Fault.TIMEOUT);
                if (deadline <= System.nanoTime()) {
                    SocketTimeoutException timeout = new SocketTimeoutException("直播列表请求超时");
                    timeout.initCause(failure);
                    throw timeout;
                }
                if (!proxyFallback && (retried || !tx.recoverable(fault))) {
                    if (beforeStatus
                            && (fault == Transfer.Fault.EOF || fault == Transfer.Fault.SOCKET))
                        throw new StatusEof((IOException) failure);
                    throw failure;
                }
                if (canFallbackDirect) forceDirect = true;
                retried = true;
                hop--;
            } finally {
                timer.cancel(false);
                RequestScope.detach(connection);
                connection.disconnect();
            }
        }
        throw new IOException("直播列表重定向次数过多");
    }

    private static boolean earlyEof(Throwable failure) {
        if (failure instanceof EOFException) return true;
        if (!(failure instanceof IOException) || failure.getMessage() == null) return false;
        String detail = failure.getMessage().toLowerCase(Locale.ROOT);
        return detail.startsWith("unexpected end") || detail.startsWith("premature eof");
    }

    private static byte[] readListBytes(InputStream in, long deadline) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) {
            RequestScope.checkCurrent();
            if (System.nanoTime() > deadline) throw new SocketTimeoutException("直播列表请求超时");
            if (out.size() + n > MAX_BYTES) throw new IOException("直播列表超过 8 MB");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static byte[] inflateList(byte[] bytes, long deadline) throws IOException {
        try (InputStream stream = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
            return readListBytes(stream, deadline);
        } catch (EOFException truncated) {
            java.util.zip.ZipException failure = new java.util.zip.ZipException("压缩数据不完整");
            failure.initCause(truncated);
            throw failure;
        }
    }

    public static String decodePayloadBytes(byte[] bytes, String explicitCharset)
            throws IOException {
        return decodePayloadBytes(bytes, explicitCharset, null);
    }

    private static String decodePayloadBytes(byte[] bytes, String explicitCharset, Transfer tx)
            throws IOException {
        if (bytes == null || bytes.length == 0) return "";
        boolean gzipMagic =
                bytes.length >= 2 && (bytes[0] & 0xff) == 0x1f && (bytes[1] & 0xff) == 0x8b;
        if (gzipMagic) {
            if (tx != null) {
                tx.stage = Transfer.Stage.FILE_GZIP;
                tx.layers++;
            }
            bytes = inflateList(bytes, tx == null ? Long.MAX_VALUE : tx.deadline);
        }
        if (tx != null) {
            tx.stage = Transfer.Stage.CHARSET;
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
        if (utf16Bom) explicitCharset = "UTF-16";
        if (bytes.length >= 3
                && (bytes[0] & 255) == 239
                && (bytes[1] & 255) == 187
                && (bytes[2] & 255) == 191) explicitCharset = "UTF-8";
        if (explicitCharset != null && !explicitCharset.trim().isEmpty())
            return decodeList(bytes, explicitCharset.trim());
        try {
            return decodeList(bytes, "UTF-8");
        } catch (java.nio.charset.CharacterCodingException invalidUtf8) {
            return decodeList(bytes, Charset.isSupported("GB18030") ? "GB18030" : "GBK");
        }
    }

    private static String decodeList(byte[] bytes, String charset) throws IOException {
        return Charset.forName(charset)
                .newDecoder()
                .decode(java.nio.ByteBuffer.wrap(bytes))
                .toString();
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
            JSONTokener parser = new JSONTokener(Cms.withoutComments(text));
            Object root = parser.nextValue();
            if (parser.nextClean() != 0) throw new JSONException("直播列表包含未解析内容");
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
            String guides = guideSpec(attributes(j), out.origin);
            if (!guides.isEmpty() && !out.options.containsKey("x-tvg-url"))
                out.options.put("x-tvg-url", guides);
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
                // A pre-EXTINF VLC option block may follow a discarded placeholder entry.
                if (pending != null && opts.isEmpty()) throw new EOFException("频道缺少播放地址");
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
                if (EMPTY_HTTP.matcher(line).matches()) throw new EOFException("频道缺少播放地址");
                pending.streams.addAll(streams(line, out.origin, hs));
                if (pending.streams.isEmpty()) throw new EOFException("频道缺少播放地址");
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
                if (address.isEmpty() || EMPTY_HTTP.matcher(address).matches())
                    throw new EOFException("频道缺少播放地址");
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
        if (pending != null) throw new EOFException("频道缺少播放地址");
    }

    private static List<Stream> streams(
            String value, String origin, Map<String, String> inherited) {
        List<Stream> out = new ArrayList<>();
        if (value == null) return out;
        // A fragment is not automatically an alternative stream: split only before a scheme.
        for (String part : MULTI_STREAM_SPLIT.split(value.trim())) {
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
            Matcher headers = INLINE_HEADER_TOKEN.matcher(part);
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
        if (HOST_PORT_PATH.matcher(value).matches()) {
            return "http://" + value;
        }
        if (SCHEME_URL.matcher(value).matches() || PSEUDO_SCHEME_URL.matcher(value).matches()) {
            return value;
        }
        try {
            return Cms.resolve(origin, value);
        } catch (Exception ignored) {
            return value;
        }
    }

    /**
     * Compact pure-Java JSON snapshot serializer for instant (<50 ms) cold-start Live TV catalog
     * hydration before background network refresh completes.
     */
    public static String toSnapshotJson(Catalog catalog, int maxChannels) {
        if (catalog == null) return "";
        try {
            int cap = Math.max(1, Math.min(MAX_CHANNELS, maxChannels));
            if (catalog.missingSources > 0 || catalog.channelCount() > cap)
                return ""; // Never persist a bounded prefix.
            JSONObject root = new JSONObject();
            root.put("v", 1);
            root.put("lineReplay", true);
            root.put("origin", catalog.origin == null ? "" : catalog.origin);
            if (!catalog.options.isEmpty()) {
                root.put("opt", new JSONObject(catalog.options));
            }
            JSONArray groupsArr = new JSONArray();
            int written = 0;
            for (Group g : catalog.groups) {
                if (g == null || g.channels.isEmpty() || written >= cap) continue;
                JSONObject gObj = new JSONObject();
                gObj.put("n", g.name == null ? "" : g.name);
                JSONArray chArr = new JSONArray();
                for (Channel ch : g.channels) {
                    if (ch == null || ch.streams.isEmpty()) continue;
                    if (written >= cap) break;
                    JSONObject cObj = new JSONObject();
                    cObj.put("n", ch.name == null ? "" : ch.name);
                    if (ch.id != null && !ch.id.isEmpty()) cObj.put("i", ch.id);
                    if (ch.logo != null && !ch.logo.isEmpty()) cObj.put("l", ch.logo);
                    if (!ch.options.isEmpty()) {
                        JSONObject chOpts = new JSONObject();
                        for (Map.Entry<String, String> entry : ch.options.entrySet()) {
                            String k = entry.getKey();
                            if (k == null || "epg".equals(k) || "_epg_xmltv".equals(k)) continue;
                            chOpts.put(k, entry.getValue());
                        }
                        if (chOpts.length() > 0) cObj.put("o", chOpts);
                    }
                    JSONArray stArr = new JSONArray();
                    int stCap = ch.streams.size();
                    if (stCap > 12) return ""; // Keep the previous complete snapshot.
                    for (int si = 0; si < stCap; si++) {
                        Stream st = ch.streams.get(si);
                        if (st == null || st.url == null || st.url.isEmpty()) continue;
                        JSONObject sObj = new JSONObject();
                        sObj.put("u", st.url);
                        if (st.label != null && !st.label.isEmpty()) sObj.put("l", st.label);
                        if (!st.headers.isEmpty()) sObj.put("h", new JSONObject(st.headers));
                        if (!st.options.isEmpty()) sObj.put("o", new JSONObject(st.options));
                        stArr.put(sObj);
                    }
                    if (stArr.length() == 0) continue;
                    cObj.put("s", stArr);
                    chArr.put(cObj);
                    written++;
                }
                if (chArr.length() > 0) {
                    gObj.put("c", chArr);
                    groupsArr.put(gObj);
                }
            }
            root.put("g", groupsArr);
            return root.toString();
        } catch (Exception ignored) {
            return "";
        }
    }

    public static Catalog fromSnapshotJson(String rawJson) {
        if (rawJson == null || rawJson.trim().isEmpty()) return null;
        try {
            JSONObject root = new JSONObject(rawJson);
            if (root.optInt("v", 0) != 1) return null;
            Catalog cat = new Catalog();
            cat.origin = root.optString("origin", "");
            JSONObject optObj = root.optJSONObject("opt");
            if (optObj != null) {
                Iterator<String> keys = optObj.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    cat.options.put(k, optObj.optString(k, ""));
                }
            }
            JSONArray groupsArr = root.optJSONArray("g");
            if (groupsArr == null) return null;
            int total = 0;
            for (int gi = 0; gi < groupsArr.length() && total < MAX_CHANNELS; gi++) {
                JSONObject gObj = groupsArr.optJSONObject(gi);
                if (gObj == null) continue;
                JSONArray chArr = gObj.optJSONArray("c");
                if (chArr == null || chArr.length() == 0) continue;
                Group grp = new Group();
                grp.name = gObj.optString("n", "默认");
                for (int ci = 0; ci < chArr.length() && total < MAX_CHANNELS; ci++) {
                    JSONObject cObj = chArr.optJSONObject(ci);
                    if (cObj == null) continue;
                    JSONArray stArr = cObj.optJSONArray("s");
                    if (stArr == null || stArr.length() == 0) continue;
                    Channel ch = new Channel();
                    ch.name = cObj.optString("n", "");
                    ch.id = cObj.optString("i", "");
                    ch.logo = cObj.optString("l", "");
                    JSONObject chOpt = cObj.optJSONObject("o");
                    if (chOpt != null) {
                        Iterator<String> ck = chOpt.keys();
                        while (ck.hasNext()) {
                            String k = ck.next();
                            ch.options.put(k, chOpt.optString(k, ""));
                        }
                    }
                    for (int si = 0; si < stArr.length(); si++) {
                        JSONObject sObj = stArr.optJSONObject(si);
                        if (sObj == null) continue;
                        String u = sObj.optString("u", "").trim();
                        if (u.isEmpty()) continue;
                        Stream st = new Stream();
                        st.url = u;
                        st.label = sObj.optString("l", "");
                        JSONObject hObj = sObj.optJSONObject("h");
                        if (hObj != null) {
                            Iterator<String> hk = hObj.keys();
                            while (hk.hasNext()) {
                                String k = hk.next();
                                st.headers.put(k, hObj.optString(k, ""));
                            }
                        }
                        JSONObject soObj = sObj.optJSONObject("o");
                        if (soObj != null) {
                            Iterator<String> ok = soObj.keys();
                            while (ok.hasNext()) {
                                String k = ok.next();
                                st.options.put(k, soObj.optString(k, ""));
                            }
                        }
                        ch.streams.add(st);
                    }
                    if (!root.optBoolean("lineReplay") && ch.streams.size() > 1) {
                        // Older merged snapshots lost which row supplied the archive template.
                        // Keep the live lines, but wait for a new list before offering that replay.
                        Iterator<String> keys = ch.options.keySet().iterator();
                        while (keys.hasNext()) {
                            String key = keys.next();
                            if ("catchup".equalsIgnoreCase(key)
                                    || "catchup-source".equalsIgnoreCase(key)
                                    || "catchup-days".equalsIgnoreCase(key)) keys.remove();
                        }
                    }
                    if (!ch.streams.isEmpty()) {
                        grp.channels.add(ch);
                        total++;
                    }
                }
                if (!grp.channels.isEmpty()) {
                    cat.groups.add(grp);
                }
            }
            return cat.channelCount() > 0 ? cat : null;
        } catch (Exception ignored) {
            return null;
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
        Matcher m =
                Pattern.compile("([A-Za-z0-9_-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s]+))")
                        .matcher(value);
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
