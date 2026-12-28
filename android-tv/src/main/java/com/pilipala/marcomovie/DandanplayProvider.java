// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * Clean-room Dandanplay Open API v2 compatible segmented/full-episode {@link DanmuProvider}.
 *
 * <p>Default server list is strictly empty (zero hardcoded third-party domains or API keys). Uses
 * built-in zero-dependency RFC 4648 Base64/Base64url and SHA-256 helpers for Android API 23 and
 * pure-JVM compatibility.
 */
public final class DandanplayProvider implements DanmuProvider {

    public static final String DEFAULT_SERVER_URLS = "";
    public static final int MAX_SERVERS = 8;
    public static final int DEFAULT_MAX_CONCURRENCY = 4;
    public static final int CONNECT_TIMEOUT_MS = 8000;
    public static final int READ_TIMEOUT_MS = 25000;
    public static final long DEFAULT_MIN_REQUEST_INTERVAL_MS = 200L;
    public static final long DEFAULT_RETRY_AFTER_MS = 2000L;
    public static final int WINDOW_DURATION_MS = 30000;
    public static final int MAX_WINDOW_ITEMS = 1500;
    public static final int MAX_FULL_EPISODE_ITEMS = 100000;
    public static final int MAX_RAW_PARSE_ITEMS = 400000;
    public static final int MAX_PAYLOAD_BYTES = 32 * 1024 * 1024;
    public static final int MAX_TEXT_LENGTH = 180;
    public static final String BOUND_URI_PREFIX = "mmdanmu://v1?";

    public static final class ProbeResult {
        public final boolean ok;
        public final String normalizedOrigin;
        public final int httpStatus;
        public final long latencyMs;
        public final int sampleHits;
        public final String detail;

        public ProbeResult(
                boolean ok,
                String normalizedOrigin,
                int httpStatus,
                long latencyMs,
                int sampleHits,
                String detail) {
            this.ok = ok;
            this.normalizedOrigin = normalizedOrigin == null ? "" : normalizedOrigin;
            this.httpStatus = httpStatus;
            this.latencyMs = latencyMs;
            this.sampleHits = sampleHits;
            this.detail = detail == null ? "" : detail;
        }
    }

    interface RawCommentSink {
        void accept(String id, long timeMs, int mode, int rgbColor, String text);
    }

    private static final Charset UTF_8 = Charset.forName("UTF-8");
    private static final char[] B64_STD =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();
    private static final char[] B64_URL =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray();
    private static final int[] B64_URL_DEC = new int[128];

    static {
        for (int i = 0; i < B64_URL_DEC.length; i++) B64_URL_DEC[i] = -1;
        for (int i = 0; i < B64_URL.length; i++) B64_URL_DEC[B64_URL[i]] = i;
    }

    public static final class BoundEpisode {
        public final String origin;
        public final String rawEpisodeId;

        public BoundEpisode(String origin, String rawEpisodeId) {
            this.origin = origin;
            this.rawEpisodeId = rawEpisodeId;
        }
    }

    public static final Comparator<DanmuItem> ITEM_ORDER =
            new Comparator<DanmuItem>() {
                @Override
                public int compare(DanmuItem a, DanmuItem b) {
                    if (a.timeMs != b.timeMs) {
                        return a.timeMs < b.timeMs ? -1 : 1;
                    }
                    return a.id.compareTo(b.id);
                }
            };

    private final List<String> configuredOrigins;
    private final Set<String> originWhitelist;
    private final String appId;
    private final String appSecret;
    private final int maxConcurrency;
    private final long minRequestIntervalMs;
    private final ConcurrentHashMap<String, Long> domainNextAllowedMs = new ConcurrentHashMap<>();

    public DandanplayProvider() {
        this(DEFAULT_SERVER_URLS, "", "", DEFAULT_MAX_CONCURRENCY, DEFAULT_MIN_REQUEST_INTERVAL_MS);
    }

    public DandanplayProvider(String multilineServerUrls, String appId, String appSecret) {
        this(
                multilineServerUrls,
                appId,
                appSecret,
                DEFAULT_MAX_CONCURRENCY,
                DEFAULT_MIN_REQUEST_INTERVAL_MS);
    }

    public DandanplayProvider(
            String multilineServerUrls,
            String appId,
            String appSecret,
            int maxConcurrency,
            long minRequestIntervalMs) {
        this.configuredOrigins = parseConfiguredOrigins(multilineServerUrls);
        this.originWhitelist = Collections.unmodifiableSet(new LinkedHashSet<>(configuredOrigins));
        this.appId = appId == null ? "" : appId.trim();
        this.appSecret = appSecret == null ? "" : appSecret.trim();
        this.maxConcurrency = Math.max(1, Math.min(5, maxConcurrency));
        this.minRequestIntervalMs = Math.max(0L, minRequestIntervalMs);
    }

    public List<String> getConfiguredOrigins() {
        return configuredOrigins;
    }

    // -------------------------------------------------------------------------
    // Zero-dependency RFC 4648 Base64 / Base64url (no padding) & SHA-256
    // -------------------------------------------------------------------------

    public static String base64UrlEncodeNoPad(byte[] input) {
        return encodeBase64(input, B64_URL, false);
    }

    public static String base64Encode(byte[] input) {
        return encodeBase64(input, B64_STD, true);
    }

    private static String encodeBase64(byte[] input, char[] alphabet, boolean pad) {
        if (input == null || input.length == 0) return "";
        StringBuilder out = new StringBuilder(((input.length + 2) / 3) * 4);
        int i = 0;
        while (i < input.length) {
            int b0 = input[i++] & 0xFF;
            boolean hasB1 = i < input.length;
            int b1 = hasB1 ? (input[i++] & 0xFF) : 0;
            boolean hasB2 = i < input.length;
            int b2 = hasB2 ? (input[i++] & 0xFF) : 0;
            int triple = (b0 << 16) | (b1 << 8) | b2;
            out.append(alphabet[(triple >>> 18) & 0x3F]);
            out.append(alphabet[(triple >>> 12) & 0x3F]);
            if (hasB1) {
                out.append(alphabet[(triple >>> 6) & 0x3F]);
            } else if (pad) {
                out.append('=');
            }
            if (hasB2) {
                out.append(alphabet[triple & 0x3F]);
            } else if (pad) {
                out.append('=');
            }
        }
        return out.toString();
    }

    public static byte[] base64UrlDecode(String encoded) throws IOException {
        if (encoded == null || encoded.isEmpty()) return new byte[0];
        int len = encoded.length();
        int rem = len % 4;
        if (rem == 1) {
            throw new IOException("Invalid base64url length");
        }
        int outLen = (len / 4) * 3 + (rem == 2 ? 1 : (rem == 3 ? 2 : 0));
        byte[] out = new byte[outLen];
        int outPos = 0;
        int i = 0;
        while (i < len) {
            int c0 = decodeB64UrlChar(encoded.charAt(i++));
            int c1 = decodeB64UrlChar(encoded.charAt(i++));
            int c2 = (i < len) ? decodeB64UrlChar(encoded.charAt(i++)) : -1;
            int c3 = (i < len) ? decodeB64UrlChar(encoded.charAt(i++)) : -1;
            out[outPos++] = (byte) ((c0 << 2) | (c1 >>> 4));
            if (c2 >= 0 && outPos < outLen) {
                out[outPos++] = (byte) (((c1 & 0x0F) << 4) | (c2 >>> 2));
            }
            if (c3 >= 0 && outPos < outLen) {
                out[outPos++] = (byte) (((c2 & 0x03) << 6) | c3);
            }
        }
        return out;
    }

    private static int decodeB64UrlChar(char ch) throws IOException {
        if (ch >= 128 || B64_URL_DEC[ch] < 0) {
            throw new IOException("Invalid base64url character: " + ch);
        }
        return B64_URL_DEC[ch];
    }

    public static byte[] sha256(byte[] input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return digest.digest(input == null ? new byte[0] : input);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static String computeOpenApiSignature(
            String appId, long timestampSec, String urlPath, String appSecret) {
        String path = (urlPath == null || urlPath.isEmpty()) ? "/" : urlPath;
        String payload = appId + timestampSec + path + appSecret;
        return base64Encode(sha256(payload.getBytes(UTF_8)));
    }

    // -------------------------------------------------------------------------
    // Origin Normalization, Percent Encoding & SourceBoundEpisodeId (SSRF Guard)
    // -------------------------------------------------------------------------

    public static List<String> parseConfiguredOrigins(String multilineUrls) {
        if (multilineUrls == null || multilineUrls.trim().isEmpty()) {
            return Collections.emptyList();
        }
        LinkedHashSet<String> set = new LinkedHashSet<>();
        String[] lines = multilineUrls.split("\\r?\\n");
        for (String line : lines) {
            if (set.size() >= MAX_SERVERS) break;
            String normalized = normalizeOriginOrNull(line);
            if (normalized != null) {
                set.add(normalized);
            }
        }
        return Collections.unmodifiableList(new ArrayList<>(set));
    }

    public static String normalizeOriginOrNull(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return null;
        while (trimmed.endsWith("/")
                || (trimmed.endsWith("?") && trimmed.indexOf('?') == trimmed.length() - 1)
                || (trimmed.endsWith("#") && trimmed.indexOf('#') == trimmed.length() - 1)) {
            trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
        }
        if (trimmed.isEmpty()) return null;
        try {
            URI uri = URI.create(trimmed);
            String scheme = uri.getScheme();
            if (scheme == null) return null;
            String lowerScheme = scheme.toLowerCase(Locale.ROOT);
            if (!"http".equals(lowerScheme) && !"https".equals(lowerScheme)) {
                return null;
            }
            if (uri.getRawUserInfo() != null) return null;
            if (uri.getRawQuery() != null || uri.getRawFragment() != null) return null;
            String host = uri.getHost();
            if (host == null || host.isEmpty()) return null;
            int port = uri.getPort();
            String path = uri.getRawPath();
            if (path == null) path = "";
            while (path.endsWith("/")) {
                path = path.substring(0, path.length() - 1);
            }
            // Strip accidental Open API v2 suffix (e.g. /api/v2, /{TOKEN}/api/v2,
            // /{TOKEN}/api/v2/match) while preserving /{TOKEN} prefix and bare /api paths.
            String lowerPath = path.toLowerCase(Locale.ROOT);
            int searchFrom = 0;
            while (searchFrom < lowerPath.length()) {
                int apiV2Idx = lowerPath.indexOf("/api/v2", searchFrom);
                if (apiV2Idx < 0) break;
                if (apiV2Idx + 7 == lowerPath.length() || lowerPath.charAt(apiV2Idx + 7) == '/') {
                    path = path.substring(0, apiV2Idx);
                    while (path.endsWith("/")) {
                        path = path.substring(0, path.length() - 1);
                    }
                    break;
                }
                searchFrom = apiV2Idx + 7;
            }
            StringBuilder sb = new StringBuilder();
            sb.append(lowerScheme).append("://").append(host.toLowerCase(Locale.ROOT));
            if (port != -1
                    && !(("http".equals(lowerScheme) && port == 80)
                            || ("https".equals(lowerScheme) && port == 443))) {
                sb.append(':').append(port);
            }
            sb.append(path);
            return sb.toString();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public static String percentEncode(String value) {
        if (value == null || value.isEmpty()) return "";
        byte[] bytes = value.getBytes(UTF_8);
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            int v = b & 0xFF;
            if ((v >= 'A' && v <= 'Z')
                    || (v >= 'a' && v <= 'z')
                    || (v >= '0' && v <= '9')
                    || v == '-'
                    || v == '_'
                    || v == '.'
                    || v == '~') {
                sb.append((char) v);
            } else {
                sb.append('%');
                sb.append(Character.toUpperCase(Character.forDigit((v >>> 4) & 0xF, 16)));
                sb.append(Character.toUpperCase(Character.forDigit(v & 0xF, 16)));
            }
        }
        return sb.toString();
    }

    public static String percentDecode(String encoded) throws IOException {
        if (encoded == null || encoded.isEmpty()) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream(encoded.length());
        int len = encoded.length();
        for (int i = 0; i < len; i++) {
            char ch = encoded.charAt(i);
            if (ch == '%') {
                if (i + 2 >= len) throw new IOException("Truncated percent escape");
                int hi = Character.digit(encoded.charAt(i + 1), 16);
                int lo = Character.digit(encoded.charAt(i + 2), 16);
                if (hi < 0 || lo < 0) throw new IOException("Invalid percent escape");
                out.write((hi << 4) | lo);
                i += 2;
            } else {
                byte[] utf8 = String.valueOf(ch).getBytes(UTF_8);
                out.write(utf8, 0, utf8.length);
            }
        }
        return new String(out.toByteArray(), UTF_8);
    }

    public static String encodeBoundEpisodeId(String origin, String rawEpisodeId)
            throws IOException {
        String normOrigin = normalizeOriginOrNull(origin);
        if (normOrigin == null) {
            throw new IOException("无效弹幕服务地址: " + origin);
        }
        if (rawEpisodeId == null || rawEpisodeId.trim().isEmpty()) {
            throw new IOException("剧集弹幕标识不能为空");
        }
        String src = base64UrlEncodeNoPad(normOrigin.getBytes(UTF_8));
        String ep = percentEncode(rawEpisodeId.trim());
        return BOUND_URI_PREFIX + "src=" + src + "&ep=" + ep;
    }

    public static BoundEpisode decodeBoundEpisodeId(
            String boundEpisodeId, Collection<String> allowedOrigins) throws IOException {
        if (boundEpisodeId == null || !boundEpisodeId.startsWith(BOUND_URI_PREFIX)) {
            throw new IOException("非法的来源绑定弹幕标识");
        }
        String query = boundEpisodeId.substring(BOUND_URI_PREFIX.length());
        String srcParam = null;
        String epParam = null;
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            String k = pair.substring(0, eq);
            String v = pair.substring(eq + 1);
            if ("src".equals(k)) srcParam = v;
            else if ("ep".equals(k)) epParam = v;
        }
        if (srcParam == null || srcParam.isEmpty() || epParam == null || epParam.isEmpty()) {
            throw new IOException("来源绑定弹幕标识缺少 src 或 ep 参数");
        }
        String decodedOrigin = new String(base64UrlDecode(srcParam), UTF_8);
        String normOrigin = normalizeOriginOrNull(decodedOrigin);
        if (normOrigin == null) {
            throw new IOException("弹幕来源地址协议非法: " + decodedOrigin);
        }
        if (allowedOrigins == null || !allowedOrigins.contains(normOrigin)) {
            throw new IOException("弹幕来源地址不在用户白名单内: " + normOrigin);
        }
        String rawEp = percentDecode(epParam);
        if (rawEp.trim().isEmpty()) {
            throw new IOException("弹幕剧集标识为空");
        }
        return new BoundEpisode(normOrigin, rawEp);
    }

    private String validateSegmentUrl(String rawUrl, String boundOrigin) throws IOException {
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            throw new IOException("分片弹幕地址为空");
        }
        String candidate = rawUrl.trim();
        URI resolved;
        try {
            URI base = URI.create(boundOrigin + "/");
            resolved = base.resolve(candidate);
        } catch (IllegalArgumentException e) {
            throw new IOException("无效分片地址: " + candidate, e);
        }
        String scheme = resolved.getScheme();
        if (scheme == null
                || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
            throw new IOException("不支持的分片协议: " + scheme);
        }
        if (resolved.getRawUserInfo() != null) {
            throw new IOException("分片地址禁止携带登录凭据");
        }
        if (!isUrlOriginAllowed(resolved, boundOrigin)) {
            throw new IOException("分片地址不在已配置服务白名单内: " + resolved.getHost());
        }
        return resolved.toString();
    }

    private boolean isUrlOriginAllowed(URI uri, String boundOrigin) {
        String host = uri.getHost();
        if (host == null || host.isEmpty()) return false;
        String targetScheme = uri.getScheme().toLowerCase(Locale.ROOT);
        int targetPort = effectivePort(targetScheme, uri.getPort());
        String targetHost = host.toLowerCase(Locale.ROOT);
        if (matchesOriginHostPort(boundOrigin, targetScheme, targetHost, targetPort)) {
            return true;
        }
        for (String allowed : originWhitelist) {
            if (matchesOriginHostPort(allowed, targetScheme, targetHost, targetPort)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesOriginHostPort(
            String normalizedOrigin, String scheme, String host, int port) {
        if (normalizedOrigin == null || normalizedOrigin.isEmpty()) return false;
        URI o = URI.create(normalizedOrigin);
        String oScheme = o.getScheme().toLowerCase(Locale.ROOT);
        String oHost = o.getHost().toLowerCase(Locale.ROOT);
        int oPort = effectivePort(oScheme, o.getPort());
        return oScheme.equals(scheme) && oHost.equals(host) && oPort == port;
    }

    private static int effectivePort(String scheme, int port) {
        if (port > 0) return port;
        return "https".equalsIgnoreCase(scheme) ? 443 : 80;
    }

    // -------------------------------------------------------------------------
    // DanmuProvider 3-Stage Protocol
    // -------------------------------------------------------------------------

    private static final class OriginMatchOutcome {
        final List<Candidate> candidates;
        final IOException error;
        final boolean succeeded;

        OriginMatchOutcome(List<Candidate> candidates, IOException error, boolean succeeded) {
            this.candidates = candidates == null ? Collections.<Candidate>emptyList() : candidates;
            this.error = error;
            this.succeeded = succeeded;
        }
    }

    private static int errorPriority(IOException e) {
        if (e == null) return 0;
        if (e instanceof HttpStatusException) {
            int code = ((HttpStatusException) e).statusCode;
            if (code == 401 || code == 403) return 4;
            if (code == 429) return 3;
            return 2;
        }
        return 1;
    }

    private static final ExecutorService MATCH_POOL = createMatchPool();

    private static ExecutorService createMatchPool() {
        java.util.concurrent.ThreadPoolExecutor pool =
                new java.util.concurrent.ThreadPoolExecutor(
                        4,
                        4,
                        20L,
                        java.util.concurrent.TimeUnit.SECONDS,
                        new java.util.concurrent.LinkedBlockingQueue<Runnable>(),
                        new java.util.concurrent.ThreadFactory() {
                            @Override
                            public Thread newThread(Runnable r) {
                                Thread t = new Thread(r, "dandan-match");
                                t.setDaemon(true);
                                return t;
                            }
                        });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    @Override
    public List<Candidate> matchOrSearch(final MatchQuery query, final CancellationToken token)
            throws IOException {
        if (token != null) token.throwIfCancelled();
        if (configuredOrigins.isEmpty() || query == null) {
            return Collections.emptyList();
        }
        final ExecutorService pool = MATCH_POOL;
        List<Future<OriginMatchOutcome>> futures = new ArrayList<>();
        try {
            for (final String origin : configuredOrigins) {
                futures.add(
                        pool.submit(
                                new Callable<OriginMatchOutcome>() {
                                    @Override
                                    public OriginMatchOutcome call() {
                                        try {
                                            return new OriginMatchOutcome(
                                                    matchOrSearchSingleOrigin(origin, query, token),
                                                    null,
                                                    true);
                                        } catch (CancelledException cancelled) {
                                            return new OriginMatchOutcome(null, cancelled, false);
                                        } catch (IOException ioErr) {
                                            return new OriginMatchOutcome(null, ioErr, false);
                                        } catch (Exception other) {
                                            return new OriginMatchOutcome(
                                                    null, new IOException("弹幕匹配异常", other), false);
                                        }
                                    }
                                }));
            }
            List<Candidate> merged = new ArrayList<>();
            Set<String> seenBoundIds = new LinkedHashSet<>();
            boolean anySucceeded = false;
            IOException prioritizedError = null;
            for (Future<OriginMatchOutcome> future : futures) {
                if (token != null && token.isCancelled()) {
                    future.cancel(true);
                    continue;
                }
                try {
                    OriginMatchOutcome outcome = future.get();
                    if (outcome == null) continue;
                    if (outcome.error instanceof CancelledException) {
                        throw (CancelledException) outcome.error;
                    }
                    if (outcome.succeeded) {
                        anySucceeded = true;
                        for (Candidate c : outcome.candidates) {
                            if (seenBoundIds.add(c.boundEpisodeId)) {
                                merged.add(c);
                            }
                        }
                    } else if (outcome.error != null) {
                        if (prioritizedError == null
                                || errorPriority(outcome.error) > errorPriority(prioritizedError)) {
                            prioritizedError = outcome.error;
                        }
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new CancelledException("matchOrSearch interrupted");
                } catch (ExecutionException e) {
                    if (prioritizedError == null) {
                        prioritizedError = new IOException("弹幕匹配执行失败", e.getCause());
                    }
                }
            }
            if (token != null) token.throwIfCancelled();
            if (!merged.isEmpty()) {
                Collections.sort(
                        merged,
                        new Comparator<Candidate>() {
                            @Override
                            public int compare(Candidate a, Candidate b) {
                                return Double.compare(b.confidence, a.confidence);
                            }
                        });
                return merged;
            }
            if (!anySucceeded && prioritizedError != null) {
                throw prioritizedError;
            }
            return Collections.emptyList();
        } finally {
            for (Future<OriginMatchOutcome> f : futures) {
                if (f != null && !f.isDone()) {
                    f.cancel(true);
                }
            }
        }
    }

    private List<Candidate> matchOrSearchSingleOrigin(
            String origin, MatchQuery query, CancellationToken token) throws IOException {
        if (token != null) token.throwIfCancelled();
        if (query != null
                && !query.boundAnimeId.isEmpty()
                && (query.boundOrigin.isEmpty()
                        || origin.equalsIgnoreCase(normalizeOriginOrNull(query.boundOrigin)))) {
            try {
                List<Candidate> direct = listEpisodes(origin, query.boundAnimeId, token);
                Candidate picked = pickBoundAnimeEpisode(direct, query);
                if (picked != null) {
                    return Collections.singletonList(picked);
                }
            } catch (CancelledException e) {
                throw e;
            } catch (HttpStatusException e) {
                if (e.statusCode != 404 && e.statusCode != 405) {
                    throw e;
                }
            } catch (IOException ignored) {
            }
        }
        boolean anyEndpointResponded = false;
        HttpStatusException deferredNotFound = null;
        List<Candidate> matched;
        try {
            matched = tryMatchEndpoint(origin, query, token);
            anyEndpointResponded = true;
        } catch (HttpStatusException e) {
            if (e.statusCode == 404
                    || e.statusCode == 405
                    || e.statusCode == 400
                    || e.statusCode == 501) {
                deferredNotFound = e;
                matched = Collections.emptyList();
            } else {
                throw e;
            }
        }
        if (!matched.isEmpty()) return matched;

        List<Candidate> searched;
        try {
            searched = trySearchEpisodesEndpoint(origin, query, token);
            anyEndpointResponded = true;
        } catch (HttpStatusException e) {
            if (e.statusCode == 404
                    || e.statusCode == 405
                    || e.statusCode == 400
                    || e.statusCode == 501) {
                if (deferredNotFound == null) deferredNotFound = e;
                searched = Collections.emptyList();
            } else {
                throw e;
            }
        }
        if (!searched.isEmpty()) return searched;

        try {
            List<Candidate> bangumiMatched = trySearchAnimeThenBangumi(origin, query, token);
            anyEndpointResponded = true;
            return bangumiMatched;
        } catch (HttpStatusException e) {
            if (e.statusCode == 404
                    || e.statusCode == 405
                    || e.statusCode == 400
                    || e.statusCode == 501) {
                if (!anyEndpointResponded) {
                    throw deferredNotFound != null ? deferredNotFound : e;
                }
                return Collections.emptyList();
            }
            throw e;
        }
    }

    static Candidate pickBoundAnimeEpisode(List<Candidate> episodes, MatchQuery query) {
        if (episodes == null || episodes.isEmpty()) return null;
        if (query == null) return null;
        if (query.isMovie) {
            for (Candidate c : episodes) {
                if (c == null) continue;
                if (isSpecialEpisodeTitle(c.episodeTitle)) continue;
                int candEp = extractEpisodeNum(c.episodeTitle);
                if (candEp <= 1) {
                    return c;
                }
            }
            return null;
        }
        int reqEp = effectiveRequestedEpisode(query);
        boolean querySpecial = isSpecialEpisodeTitle(query.episodeTitle);
        if (reqEp > 0) {
            for (Candidate c : episodes) {
                if (c == null) continue;
                boolean candSpecial = isSpecialEpisodeTitle(c.episodeTitle);
                if (candSpecial && !querySpecial) continue;
                int candEp = extractEpisodeNum(c.episodeTitle);
                if (candEp == reqEp) {
                    return c;
                }
            }
            return null;
        }
        String reqTitleNorm = normalizeCompact(query.episodeTitle);
        if (!reqTitleNorm.isEmpty()) {
            for (Candidate c : episodes) {
                if (c == null) continue;
                if (reqTitleNorm.equals(normalizeCompact(c.episodeTitle))) {
                    return c;
                }
            }
        }
        return null;
    }

    private List<Candidate> tryMatchEndpoint(
            String origin, MatchQuery query, CancellationToken token) throws IOException {
        String fileName = buildCleanFileName(query);
        if (fileName.isEmpty()) return Collections.emptyList();
        JSONObject payload = new JSONObject();
        try {
            payload.put("fileName", fileName);
            payload.put("fileHash", "");
            payload.put("fileSize", 0);
            payload.put("videoDuration", query.durationSec);
            payload.put("matchMode", "fileNameOnly");
        } catch (JSONException e) {
            throw new IOException("Failed to build match payload", e);
        }
        String response =
                executeHttp(origin, origin + "/api/v2/match", "POST", payload.toString(), token);
        try {
            JSONObject root = new JSONObject(response);
            JSONArray matches = root.optJSONArray("matches");
            if ((matches == null || matches.length() == 0) && root.has("episodeId")) {
                matches = new JSONArray().put(root);
            }
            if (matches == null || matches.length() == 0) return Collections.emptyList();
            boolean exact = root.optBoolean("isMatched", false);
            List<Candidate> out = new ArrayList<>();
            for (int i = 0; i < matches.length(); i++) {
                JSONObject m = matches.optJSONObject(i);
                if (m == null) continue;
                String epId = stringifyId(m.opt("episodeId"));
                if (epId.isEmpty()) continue;
                String animeId = stringifyId(m.opt("animeId"));
                String animeTitle = m.optString("animeTitle", "");
                // Never substitute query.episodeTitle as server evidence when server omits it.
                String epTitle = m.optString("episodeTitle", "");
                String rawEpNum = stringifyId(m.opt("episodeNumber"));
                if (!isCandidateCompatible(query, animeId, animeTitle, epTitle, rawEpNum, exact)) {
                    continue;
                }
                double conf =
                        m.has("confidence")
                                ? m.optDouble("confidence", exact ? 1.0 : 0.85)
                                : (exact ? 1.0 : 0.85);
                out.add(
                        new Candidate(
                                origin,
                                animeId,
                                animeTitle.isEmpty() ? query.title : animeTitle,
                                encodeBoundEpisodeId(origin, epId),
                                epTitle,
                                conf));
            }
            return out;
        } catch (JSONException e) {
            return Collections.emptyList();
        }
    }

    private List<Candidate> trySearchEpisodesEndpoint(
            String origin, MatchQuery query, CancellationToken token) throws IOException {
        String cleanTitle = cleanTitle(query.title);
        if (cleanTitle.isEmpty()) return Collections.emptyList();
        StringBuilder url =
                new StringBuilder(origin)
                        .append("/api/v2/search/episodes?anime=")
                        .append(percentEncode(cleanTitle));
        int reqEp = effectiveRequestedEpisode(query);
        if (!query.isMovie && reqEp > 0) {
            url.append("&episode=").append(reqEp);
        }
        String response = executeHttp(origin, url.toString(), "GET", null, token);
        try {
            JSONObject root = new JSONObject(response);
            JSONArray animes = root.optJSONArray("animes");
            if (animes == null) return Collections.emptyList();
            List<Candidate> out = new ArrayList<>();
            for (int i = 0; i < animes.length(); i++) {
                JSONObject anime = animes.optJSONObject(i);
                if (anime == null) continue;
                String animeId = stringifyId(anime.opt("animeId"));
                String animeTitle = anime.optString("animeTitle", "");
                JSONArray episodes = anime.optJSONArray("episodes");
                if (episodes == null) continue;
                for (int j = 0; j < episodes.length(); j++) {
                    JSONObject ep = episodes.optJSONObject(j);
                    if (ep == null) continue;
                    String epId = stringifyId(ep.opt("episodeId"));
                    if (epId.isEmpty()) continue;
                    String epTitle = ep.optString("episodeTitle", "");
                    String rawEpNum = stringifyId(ep.opt("episodeNumber"));
                    if (!isCandidateCompatible(
                            query, animeId, animeTitle, epTitle, rawEpNum, false)) {
                        continue;
                    }
                    double scoredConf =
                            scoreSearchCandidate(
                                    cleanTitle,
                                    effectiveRequestedSeason(query),
                                    reqEp,
                                    animeTitle,
                                    epTitle);
                    out.add(
                            new Candidate(
                                    origin,
                                    animeId,
                                    animeTitle,
                                    encodeBoundEpisodeId(origin, epId),
                                    epTitle,
                                    scoredConf));
                }
            }
            return out;
        } catch (JSONException e) {
            return Collections.emptyList();
        }
    }

    /**
     * Stage-3 two-step fallback ({@code GET /api/v2/search/anime?keyword=...} followed by {@code
     * GET /api/v2/bangumi/{animeId}}) for custom danmaku servers such as {@code huangxd-/danmu_api}
     * that do not implement {@code /api/v2/match} or {@code /api/v2/search/episodes}.
     */
    private List<Candidate> trySearchAnimeThenBangumi(
            String origin, MatchQuery query, CancellationToken token) throws IOException {
        if (query == null) return Collections.emptyList();
        String primary = cleanTitle(query.title);
        if (primary.isEmpty() && query.episodeTitle != null) {
            primary = cleanTitle(query.episodeTitle);
        }
        if (primary.isEmpty()) return Collections.emptyList();

        LinkedHashSet<String> keywords = new LinkedHashSet<>();
        keywords.add(primary);
        String strippedSeason =
                SEASON_TAG_PAT.matcher(primary).replaceAll(" ").replaceAll("\\s+", " ").trim();
        if (strippedSeason.length() >= 2 && !strippedSeason.equals(primary)) {
            keywords.add(strippedSeason);
        }
        int firstSpace = primary.indexOf(' ');
        if (firstSpace >= 2) {
            String head = primary.substring(0, firstSpace).trim();
            if (head.length() >= 2) {
                keywords.add(head);
            }
        }

        final int reqSeason = effectiveRequestedSeason(query);
        final int reqEp = effectiveRequestedEpisode(query);
        boolean sawValidJson = false;
        HttpStatusException lastNotFound = null;

        for (String kw : keywords) {
            if (token != null) token.throwIfCancelled();
            String animeUrl = origin + "/api/v2/search/anime?keyword=" + percentEncode(kw);
            String response;
            try {
                response = executeHttp(origin, animeUrl, "GET", null, token);
            } catch (HttpStatusException e) {
                if (e.statusCode == 404
                        || e.statusCode == 405
                        || e.statusCode == 400
                        || e.statusCode == 501) {
                    lastNotFound = e;
                    continue;
                }
                throw e;
            }
            JSONArray animes;
            try {
                JSONObject root = new JSONObject(response);
                sawValidJson = true;
                animes = root.optJSONArray("animes");
                if (animes == null) animes = root.optJSONArray("data");
            } catch (JSONException ignored) {
                continue;
            }
            if (animes == null || animes.length() == 0) continue;

            final class ScoredAnime {
                final String animeId;
                final String animeTitle;
                final double score;

                ScoredAnime(String animeId, String animeTitle, double score) {
                    this.animeId = animeId;
                    this.animeTitle = animeTitle;
                    this.score = score;
                }
            }
            List<ScoredAnime> rankedAnimes = new ArrayList<>();
            String kwCompact = normalizeCompact(kw);
            String primaryBaseCompact = stripSeasonCompact(primary);
            for (int i = 0; i < animes.length(); i++) {
                JSONObject aObj = animes.optJSONObject(i);
                if (aObj == null) continue;
                String aid = stringifyId(aObj.opt("animeId"));
                String atitle = aObj.optString("animeTitle", "").trim();
                if (aid.isEmpty() || atitle.isEmpty()) continue;
                if (!query.boundAnimeId.isEmpty() && !query.boundAnimeId.equals(aid)) continue;
                if (!query.title.isEmpty() && isMotionComic(query.title) != isMotionComic(atitle)) {
                    continue;
                }
                int candSeason = extractSeasonNum(atitle);
                if (!query.isMovie && reqSeason > 0) {
                    if (candSeason > 0 && candSeason != reqSeason) continue;
                    if (reqSeason >= 2 && candSeason <= 0) {
                        String cBase = stripSeasonCompact(atitle);
                        if (!primaryBaseCompact.isEmpty() && primaryBaseCompact.equals(cBase)) {
                            continue;
                        }
                    }
                }
                String candClean = stripPlatformFromSuffix(atitle);
                String candCompact = normalizeCompact(candClean);
                double sc = scoreSearchCandidate(primary, reqSeason, 0, atitle, "");
                boolean related =
                        sc >= 0.56
                                || (!kwCompact.isEmpty()
                                        && !candCompact.isEmpty()
                                        && (candCompact.contains(kwCompact)
                                                || kwCompact.contains(candCompact)));
                if (!related) continue;
                rankedAnimes.add(new ScoredAnime(aid, atitle, sc));
            }
            Collections.sort(
                    rankedAnimes,
                    new Comparator<ScoredAnime>() {
                        @Override
                        public int compare(ScoredAnime a, ScoredAnime b) {
                            return Double.compare(b.score, a.score);
                        }
                    });

            List<Candidate> out = new ArrayList<>();
            int limit = Math.min(4, rankedAnimes.size());
            for (int i = 0; i < limit; i++) {
                if (token != null) token.throwIfCancelled();
                ScoredAnime hit = rankedAnimes.get(i);
                String bangumiUrl = origin + "/api/v2/bangumi/" + percentEncode(hit.animeId.trim());
                String bangumiBody;
                try {
                    bangumiBody = executeHttp(origin, bangumiUrl, "GET", null, token);
                } catch (CancelledException ce) {
                    throw ce;
                } catch (HttpStatusException hse) {
                    if (hse.statusCode == 401 || hse.statusCode == 403 || hse.statusCode == 429) {
                        throw hse;
                    }
                    continue;
                } catch (IOException ignored) {
                    continue;
                }
                try {
                    JSONObject bRoot = new JSONObject(bangumiBody);
                    JSONObject bangumi = bRoot.optJSONObject("bangumi");
                    String bTitle =
                            bangumi != null
                                    ? bangumi.optString("animeTitle", hit.animeTitle)
                                    : bRoot.optString("animeTitle", hit.animeTitle);
                    if (bTitle.isEmpty()) bTitle = hit.animeTitle;
                    JSONArray episodes =
                            bangumi != null
                                    ? bangumi.optJSONArray("episodes")
                                    : bRoot.optJSONArray("episodes");
                    if (episodes == null) continue;
                    for (int j = 0; j < episodes.length(); j++) {
                        JSONObject ep = episodes.optJSONObject(j);
                        if (ep == null) continue;
                        String epId = stringifyId(ep.opt("episodeId"));
                        if (epId.isEmpty()) continue;
                        String epTitle = ep.optString("episodeTitle", "");
                        String rawEpNum = stringifyId(ep.opt("episodeNumber"));
                        if (rawEpNum.isEmpty()) rawEpNum = stringifyId(ep.opt("episodeIndex"));
                        if (rawEpNum.isEmpty()) rawEpNum = stringifyId(ep.opt("sort"));
                        if (!isCandidateCompatible(
                                query, hit.animeId, bTitle, epTitle, rawEpNum, false)) {
                            continue;
                        }
                        String labeledEp = enrichServerEpisodeTitle(epTitle, rawEpNum);
                        double conf =
                                scoreSearchCandidate(primary, reqSeason, reqEp, bTitle, labeledEp);
                        out.add(
                                new Candidate(
                                        origin,
                                        hit.animeId,
                                        bTitle,
                                        encodeBoundEpisodeId(origin, epId),
                                        labeledEp,
                                        conf));
                    }
                } catch (JSONException ignored) {
                }
            }
            if (!out.isEmpty()) {
                Collections.sort(
                        out,
                        new Comparator<Candidate>() {
                            @Override
                            public int compare(Candidate a, Candidate b) {
                                return Double.compare(b.confidence, a.confidence);
                            }
                        });
                return out;
            }
        }
        if (!sawValidJson && lastNotFound != null) {
            throw lastNotFound;
        }
        return Collections.emptyList();
    }

    @Override
    public List<AnimeHit> searchAnimes(String keyword, CancellationToken token) throws IOException {
        if (token != null) token.throwIfCancelled();
        String raw = keyword == null ? "" : keyword.trim();
        String q = normalizeSearchKeywordPreservingPlatform(raw);
        if (q.isEmpty()) return Collections.emptyList();
        List<AnimeHit> hits = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        IOException lastError = null;
        for (String origin : originWhitelist) {
            if (token != null) token.throwIfCancelled();
            try {
                boolean anyFromSearchAnime = false;
                try {
                    String animeUrl = origin + "/api/v2/search/anime?keyword=" + percentEncode(q);
                    String body = executeHttp(origin, animeUrl, "GET", null, token);
                    JSONObject root = new JSONObject(body);
                    JSONArray animes = root.optJSONArray("animes");
                    if (animes != null) {
                        for (int i = 0; i < animes.length(); i++) {
                            JSONObject a = animes.optJSONObject(i);
                            if (a == null) continue;
                            String aid = stringifyId(a.opt("animeId"));
                            String atitle = a.optString("animeTitle", "").trim();
                            if (aid.isEmpty() || atitle.isEmpty()) continue;
                            if (!seen.add(origin + "|" + aid)) continue;
                            String typeDesc = a.optString("typeDescription", "").trim();
                            int epCount = Math.max(0, a.optInt("episodeCount", 0));
                            hits.add(new AnimeHit(origin, aid, atitle, typeDesc, epCount));
                            anyFromSearchAnime = true;
                        }
                    }
                } catch (CancelledException ce) {
                    throw ce;
                } catch (Exception ignored) {
                }
                if (!anyFromSearchAnime) {
                    String epUrl = origin + "/api/v2/search/episodes?anime=" + percentEncode(q);
                    String body = executeHttp(origin, epUrl, "GET", null, token);
                    JSONObject root = new JSONObject(body);
                    JSONArray animes = root.optJSONArray("animes");
                    if (animes != null) {
                        for (int i = 0; i < animes.length(); i++) {
                            JSONObject a = animes.optJSONObject(i);
                            if (a == null) continue;
                            String aid = stringifyId(a.opt("animeId"));
                            String atitle = a.optString("animeTitle", "").trim();
                            if (aid.isEmpty() || atitle.isEmpty()) continue;
                            if (!seen.add(origin + "|" + aid)) continue;
                            JSONArray eps = a.optJSONArray("episodes");
                            int epCount = eps == null ? 0 : eps.length();
                            String typeDesc = a.optString("typeDescription", "").trim();
                            hits.add(new AnimeHit(origin, aid, atitle, typeDesc, epCount));
                        }
                    }
                }
            } catch (CancelledException ce) {
                throw ce;
            } catch (IOException io) {
                lastError = io;
            } catch (Exception e) {
                lastError = new IOException(e);
            }
        }
        if (hits.isEmpty() && lastError != null) {
            throw lastError;
        }
        return hits;
    }

    /**
     * Probes a single configured Dandanplay Open API v2 / huangxd danmu_api server origin to verify
     * reachability, token path validity, and JSON response compatibility.
     */
    public ProbeResult testOriginConnection(String rawOrigin, CancellationToken token) {
        String normOrigin = normalizeOriginOrNull(rawOrigin);
        if (normOrigin == null) {
            return new ProbeResult(false, "", 0, 0L, 0, "地址格式无效，请填写 http:// 或 https:// 地址");
        }
        long startNs = System.nanoTime();
        String probeKw = percentEncode("庆余年");
        String[] paths =
                new String[] {
                    "/api/v2/search/anime?keyword=" + probeKw,
                    "/api/v2/search/episodes?anime=" + probeKw
                };
        HttpStatusException lastHttpErr = null;
        IOException lastIoErr = null;
        for (int i = 0; i < paths.length; i++) {
            try {
                String body = executeHttp(normOrigin, normOrigin + paths[i], "GET", null, token);
                long latencyMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
                String trimmed = body == null ? "" : body.trim();
                if (!trimmed.startsWith("{")) {
                    return new ProbeResult(
                            false,
                            normOrigin,
                            200,
                            latencyMs,
                            0,
                            "返回非 JSON（如使用 danmu_api 请确认路径是否包含 /{TOKEN}）");
                }
                JSONObject root = new JSONObject(trimmed);
                boolean apiOk = root.optBoolean("success", true);
                int apiErrCode = root.optInt("errorCode", 0);
                if (!apiOk || apiErrCode != 0) {
                    String apiErrMsg = root.optString("errorMessage", "").trim();
                    String detail =
                            !apiErrMsg.isEmpty()
                                    ? apiErrMsg
                                    : ("服务返回错误码 " + apiErrCode + "（danmu_api 请确认 /{TOKEN} 或凭据）");
                    return new ProbeResult(false, normOrigin, 200, latencyMs, 0, detail);
                }
                JSONArray animes = root.optJSONArray("animes");
                int hits = animes == null ? 0 : animes.length();
                if (animes != null || root.has("success") || root.has("errorCode")) {
                    return new ProbeResult(
                            true,
                            normOrigin,
                            200,
                            latencyMs,
                            hits,
                            "连接成功 · "
                                    + latencyMs
                                    + "ms"
                                    + (hits > 0 ? " · 命中 " + hits + " 条" : ""));
                }
                return new ProbeResult(
                        false, normOrigin, 200, latencyMs, 0, "响应不符合弹弹play v2 / danmu_api 规范");
            } catch (HttpStatusException hse) {
                lastHttpErr = hse;
                if (hse.statusCode == 404 || hse.statusCode == 405) {
                    continue;
                }
                break;
            } catch (IOException ioe) {
                lastIoErr = ioe;
                break;
            } catch (Exception e) {
                lastIoErr = new IOException(e);
                break;
            }
        }
        long latencyMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
        if (lastHttpErr != null) {
            int code = lastHttpErr.statusCode;
            String hint =
                    (code == 401 || code == 403 || code == 404)
                            ? "HTTP " + code + "（danmu_api 需在地址后附带 /{TOKEN}，或检查 AppId/Secret）"
                            : "HTTP " + code;
            return new ProbeResult(false, normOrigin, code, latencyMs, 0, hint);
        }
        String msg =
                lastIoErr != null && lastIoErr.getMessage() != null
                        ? lastIoErr.getMessage()
                        : "网络不可达";
        return new ProbeResult(false, normOrigin, 0, latencyMs, 0, msg);
    }

    static String normalizeSearchKeywordPreservingPlatform(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return "";
        Matcher m = Pattern.compile("^(.*?)(\\s+@[A-Za-z0-9_\\u4e00-\\u9fff-]+)$").matcher(trimmed);
        if (m.matches()) {
            String base = cleanTitle(m.group(1));
            String suffix = m.group(2).trim();
            String prefix = base.isEmpty() ? m.group(1).trim() : base;
            return prefix.isEmpty() ? suffix : (prefix + " " + suffix);
        }
        String cleaned = cleanTitle(trimmed);
        return !cleaned.isEmpty() ? cleaned : trimmed;
    }

    @Override
    public List<Candidate> listEpisodes(
            String sourceOrigin, String animeId, CancellationToken token) throws IOException {
        if (token != null) token.throwIfCancelled();
        String normOrigin = normalizeOriginOrNull(sourceOrigin);
        if (normOrigin == null || !originWhitelist.contains(normOrigin)) {
            throw new IOException("弹幕来源不在白名单内: " + sourceOrigin);
        }
        if (animeId == null || animeId.trim().isEmpty()) {
            return Collections.emptyList();
        }
        String url = normOrigin + "/api/v2/bangumi/" + percentEncode(animeId.trim());
        String response = executeHttp(normOrigin, url, "GET", null, token);
        try {
            JSONObject root = new JSONObject(response);
            JSONObject bangumi = root.optJSONObject("bangumi");
            String animeTitle =
                    bangumi != null
                            ? bangumi.optString("animeTitle", "")
                            : root.optString("animeTitle", "");
            JSONArray episodes =
                    bangumi != null
                            ? bangumi.optJSONArray("episodes")
                            : root.optJSONArray("episodes");
            if (episodes == null) return Collections.emptyList();
            List<Candidate> out = new ArrayList<>();
            for (int i = 0; i < episodes.length(); i++) {
                JSONObject ep = episodes.optJSONObject(i);
                if (ep == null) continue;
                String epId = stringifyId(ep.opt("episodeId"));
                if (epId.isEmpty()) continue;
                String epTitle = ep.optString("episodeTitle", "");
                String rawEpNum = stringifyId(ep.opt("episodeNumber"));
                String labeledTitle = enrichServerEpisodeTitle(epTitle, rawEpNum);
                out.add(
                        new Candidate(
                                normOrigin,
                                animeId.trim(),
                                animeTitle,
                                encodeBoundEpisodeId(normOrigin, epId),
                                labeledTitle,
                                1.0));
            }
            return out;
        } catch (JSONException e) {
            throw new IOException("解析剧集弹幕列表失败", e);
        }
    }

    @Override
    public EpisodeSession openSession(String boundEpisodeId, CancellationToken token)
            throws IOException {
        if (token != null) token.throwIfCancelled();
        BoundEpisode bound = decodeBoundEpisodeId(boundEpisodeId, originWhitelist);
        String url =
                bound.origin
                        + "/api/v2/comment/"
                        + percentEncode(bound.rawEpisodeId)
                        + "?withRelated=true&chConvert=0";
        String response = executeHttp(bound.origin, url, "GET", null, token);
        String trimmed = response == null ? "" : response.trim();
        response = null;
        if (trimmed.startsWith("{")) {
            // Stream-probe top-level "segments" WITHOUT building a giant JSONObject DOM over
            // 20k..100k "comments" (which would OOM 32-bit Android TV heaps).
            List<SegmentDescriptor> segments = extractSegmentsStreaming(trimmed, bound.origin);
            if (!segments.isEmpty()) {
                return new EpisodeSession(
                        boundEpisodeId, true, segments, Collections.<DanmuItem>emptyList());
            }
        }
        List<DanmuItem> full = parseDanmuPayload(trimmed, MAX_FULL_EPISODE_ITEMS);
        return new EpisodeSession(
                boundEpisodeId, false, Collections.<SegmentDescriptor>emptyList(), full);
    }

    private List<SegmentDescriptor> extractSegmentsStreaming(String json, String boundOrigin)
            throws IOException {
        if (json == null || !json.startsWith("{")) return Collections.emptyList();
        try {
            StreamingJsonReader r = new StreamingJsonReader(json, 0, json.length());
            r.skipWs();
            if (r.eof() || r.peek() != '{') return Collections.emptyList();
            r.expect('{');
            r.skipWs();
            if (r.consumeIf('}')) return Collections.emptyList();
            while (!r.eof()) {
                r.skipWs();
                if (r.peek() != '"') return Collections.emptyList();
                String key = r.readString();
                r.skipWs();
                r.expect(':');
                r.skipWs();
                if ("segments".equals(key) && !r.eof() && r.peek() == '[') {
                    return readSegmentDescriptorArray(r, boundOrigin);
                }
                r.skipValue();
                r.skipWs();
                if (r.consumeIf(',')) continue;
                if (r.consumeIf('}')) break;
                break;
            }
        } catch (IOException ioe) {
            if (ioe.getMessage() != null
                    && (ioe.getMessage().contains("白名单")
                            || ioe.getMessage().contains("分片")
                            || ioe.getMessage().contains("协议"))) {
                throw ioe;
            }
        }
        return Collections.emptyList();
    }

    private List<SegmentDescriptor> readSegmentDescriptorArray(
            StreamingJsonReader r, String boundOrigin) throws IOException {
        List<SegmentDescriptor> segments = new ArrayList<>();
        r.expect('[');
        r.skipWs();
        if (r.consumeIf(']')) return segments;
        while (!r.eof()) {
            r.skipWs();
            if (r.peek() == '{') {
                r.expect('{');
                r.skipWs();
                boolean hasStartMs = false;
                long startMs = 0L;
                boolean hasEndMs = false;
                long endMs = 0L;
                String rawSegUrl = "";
                if (!r.consumeIf('}')) {
                    while (!r.eof()) {
                        r.skipWs();
                        if (r.peek() != '"') break;
                        String k = r.readString();
                        r.skipWs();
                        r.expect(':');
                        r.skipWs();
                        if ("startMs".equals(k)) {
                            String v = r.readScalarAsString();
                            double d = parseDoubleLenient(v, Double.NaN);
                            if (!Double.isNaN(d) && !Double.isInfinite(d)) {
                                startMs = Math.round(d);
                                hasStartMs = true;
                            }
                        } else if ("startSec".equals(k) && !hasStartMs) {
                            String v = r.readScalarAsString();
                            double d = parseDoubleLenient(v, Double.NaN);
                            if (!Double.isNaN(d) && !Double.isInfinite(d)) {
                                startMs = Math.round(d * 1000.0);
                            }
                        } else if ("endMs".equals(k)) {
                            String v = r.readScalarAsString();
                            double d = parseDoubleLenient(v, Double.NaN);
                            if (!Double.isNaN(d) && !Double.isInfinite(d)) {
                                endMs = Math.round(d);
                                hasEndMs = true;
                            }
                        } else if ("endSec".equals(k) && !hasEndMs) {
                            String v = r.readScalarAsString();
                            double d = parseDoubleLenient(v, Double.NaN);
                            if (!Double.isNaN(d) && !Double.isInfinite(d)) {
                                endMs = Math.round(d * 1000.0);
                            }
                        } else if ("segmentUrl".equals(k)
                                || ("url".equals(k) && rawSegUrl.isEmpty())) {
                            String v = r.readScalarAsString();
                            if (v != null && !v.isEmpty()) rawSegUrl = v;
                        } else {
                            r.skipValue();
                        }
                        r.skipWs();
                        if (r.consumeIf(',')) continue;
                        if (r.consumeIf('}')) break;
                        break;
                    }
                }
                if (endMs > startMs && !rawSegUrl.isEmpty()) {
                    String validatedUrl = validateSegmentUrl(rawSegUrl, boundOrigin);
                    segments.add(new SegmentDescriptor(startMs, endMs, validatedUrl));
                }
            } else {
                r.skipValue();
            }
            r.skipWs();
            if (r.consumeIf(',')) continue;
            if (r.consumeIf(']')) break;
            break;
        }
        return segments;
    }

    @Override
    public List<DanmuItem> fetchWindow(
            EpisodeSession session, int windowIndex, CancellationToken token) throws IOException {
        if (token != null) token.throwIfCancelled();
        if (session == null) return Collections.emptyList();
        if (windowIndex < 0) {
            throw new IllegalArgumentException("windowIndex must be >= 0");
        }
        long windowStartMs = (long) windowIndex * WINDOW_DURATION_MS;
        long windowEndMs = windowStartMs + WINDOW_DURATION_MS;

        if (!session.segmented) {
            return sliceWindow(session.preloadComments, windowStartMs, windowEndMs);
        }

        BoundEpisode bound = decodeBoundEpisodeId(session.boundEpisodeId, originWhitelist);
        List<SegmentDescriptor> overlapping = new ArrayList<>();
        for (SegmentDescriptor seg : session.segments) {
            // Strict half-open intersection: [seg.startMs, seg.endMs) ∩ [windowStartMs,
            // windowEndMs)
            if (seg.startMs < windowEndMs && seg.endMs > windowStartMs) {
                overlapping.add(seg);
            }
        }
        if (overlapping.isEmpty()) {
            return Collections.emptyList();
        }
        List<DanmuItem> collected = new ArrayList<>();
        for (SegmentDescriptor seg : overlapping) {
            if (token != null) token.throwIfCancelled();
            String validUrl = validateSegmentUrl(seg.segmentUrl, bound.origin);
            String body = executeHttp(bound.origin, validUrl, "GET", null, token);
            List<DanmuItem> parsed = parseDanmuPayload(body, MAX_FULL_EPISODE_ITEMS);
            for (DanmuItem item : parsed) {
                if (item.timeMs >= windowStartMs && item.timeMs < windowEndMs) {
                    collected.add(item);
                }
            }
        }
        return sortDedupAndCap(collected, MAX_WINDOW_ITEMS);
    }

    private static List<DanmuItem> sliceWindow(
            List<DanmuItem> sortedComments, long windowStartMs, long windowEndMs) {
        if (sortedComments == null || sortedComments.isEmpty()) return Collections.emptyList();
        int lo = 0;
        int hi = sortedComments.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (sortedComments.get(mid).timeMs < windowStartMs) lo = mid + 1;
            else hi = mid;
        }
        int endIdx = lo;
        while (endIdx < sortedComments.size() && sortedComments.get(endIdx).timeMs < windowEndMs) {
            endIdx++;
        }
        int count = endIdx - lo;
        if (count <= 0) return Collections.emptyList();
        if (count <= MAX_WINDOW_ITEMS) {
            return new ArrayList<>(sortedComments.subList(lo, endIdx));
        }
        // Uniform timeline-stratified downsampling across the full 30s window prevents second-half
        // blackouts during ultra-dense climax scenes.
        List<DanmuItem> out = new ArrayList<>(MAX_WINDOW_ITEMS);
        double step = (double) count / (double) MAX_WINDOW_ITEMS;
        for (int i = 0; i < MAX_WINDOW_ITEMS; i++) {
            int idx = lo + Math.min(count - 1, (int) Math.floor(i * step));
            out.add(sortedComments.get(idx));
        }
        return out;
    }

    // -------------------------------------------------------------------------
    // HTTP Transport, Rate Limiting, Optional Signature & Cancellation
    // -------------------------------------------------------------------------

    private void awaitDomainRateLimit(String rateLimitKey, CancellationToken token)
            throws IOException {
        if (minRequestIntervalMs <= 0L && !domainNextAllowedMs.containsKey(rateLimitKey)) return;
        while (true) {
            if (token != null) token.throwIfCancelled();
            long now = System.currentTimeMillis();
            Long allowedAt = domainNextAllowedMs.get(rateLimitKey);
            long target = allowedAt == null ? 0L : allowedAt.longValue();
            if (now >= target) {
                long next = now + minRequestIntervalMs;
                if (allowedAt == null) {
                    if (domainNextAllowedMs.putIfAbsent(rateLimitKey, next) == null) {
                        return;
                    }
                } else if (domainNextAllowedMs.replace(rateLimitKey, allowedAt, next)) {
                    return;
                }
                continue;
            }
            long sleepMs = Math.min(target - now, 50L);
            try {
                Thread.sleep(Math.max(1L, sleepMs));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new CancelledException("Rate-limit wait interrupted");
            }
        }
    }

    private void recordBackoff(String rateLimitKey, long retryAfterMs) {
        long deadline = System.currentTimeMillis() + Math.max(minRequestIntervalMs, retryAfterMs);
        while (true) {
            Long prev = domainNextAllowedMs.get(rateLimitKey);
            if (prev == null) {
                if (domainNextAllowedMs.putIfAbsent(rateLimitKey, deadline) == null) return;
            } else if (prev.longValue() >= deadline) {
                return;
            } else if (domainNextAllowedMs.replace(rateLimitKey, prev, deadline)) {
                return;
            }
        }
    }

    private String executeHttp(
            String originKey,
            String urlString,
            String method,
            String jsonBody,
            CancellationToken token)
            throws IOException {
        if (token != null) token.throwIfCancelled();
        awaitDomainRateLimit(originKey, token);

        String currentUrlStr = urlString;
        for (int redirect = 0; redirect < 4; redirect++) {
            if (token != null) token.throwIfCancelled();
            URI uri;
            try {
                uri = URI.create(currentUrlStr);
            } catch (IllegalArgumentException e) {
                throw new IOException("非法请求地址: " + currentUrlStr, e);
            }
            final HttpURLConnection conn =
                    (HttpURLConnection) new URL(currentUrlStr).openConnection();
            Runnable cancelHook =
                    new Runnable() {
                        @Override
                        public void run() {
                            try {
                                conn.disconnect();
                            } catch (Throwable ignored) {
                            }
                        }
                    };
            if (token != null) token.onCancel(cancelHook);
            try {
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(READ_TIMEOUT_MS);
                conn.setRequestMethod(method);
                conn.setRequestProperty(
                        "Accept", "application/json, application/xml, text/xml, */*");
                conn.setRequestProperty("Accept-Encoding", "gzip, deflate");
                conn.setRequestProperty("User-Agent", "MarcoMovie-Danmu/1.0");
                if (!appId.isEmpty() && !appSecret.isEmpty()) {
                    long ts = System.currentTimeMillis() / 1000L;
                    String rawPath = uri.getRawPath();
                    String path = (rawPath == null || rawPath.isEmpty()) ? "/" : rawPath;
                    String sig = computeOpenApiSignature(appId, ts, path, appSecret);
                    conn.setRequestProperty("X-AppId", appId);
                    conn.setRequestProperty("X-Timestamp", String.valueOf(ts));
                    conn.setRequestProperty("X-Signature", sig);
                }
                if ("POST".equals(method) && jsonBody != null) {
                    byte[] payloadBytes = jsonBody.getBytes(UTF_8);
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                    conn.setFixedLengthStreamingMode(payloadBytes.length);
                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(payloadBytes);
                    }
                }
                int status = conn.getResponseCode();
                if (token != null) token.throwIfCancelled();

                if (status == 301
                        || status == 302
                        || status == 303
                        || status == 307
                        || status == 308) {
                    String location = conn.getHeaderField("Location");
                    if (location == null || location.trim().isEmpty()) {
                        throw new IOException("弹幕重定向缺少 Location");
                    }
                    currentUrlStr = validateSegmentUrl(location.trim(), originKey);
                    if (status == 303) {
                        method = "GET";
                        jsonBody = null;
                    }
                    continue;
                }
                if (status == 429) {
                    long retryAfterMs = parseRetryAfterMs(conn.getHeaderField("Retry-After"));
                    recordBackoff(originKey, retryAfterMs);
                    throw new HttpStatusException(429, "弹幕请求被限流 (HTTP 429)", retryAfterMs);
                }
                if (status == 410) {
                    throw new HttpStatusException(410, "弹幕分片已过期 (HTTP 410)");
                }
                if (status < 200 || status >= 300) {
                    throw new HttpStatusException(status, "弹幕服务返回 HTTP " + status);
                }
                try (InputStream in = conn.getInputStream()) {
                    return readDecodedBody(in, conn.getContentEncoding(), token);
                }
            } catch (IOException e) {
                if (token != null && token.isCancelled()) {
                    throw new CancelledException("Danmu HTTP request cancelled");
                }
                throw e;
            } finally {
                if (token != null) token.removeCancelHook(cancelHook);
                conn.disconnect();
            }
        }
        throw new IOException("弹幕重定向次数过多");
    }

    public static long parseRetryAfterMs(String headerValue) {
        if (headerValue == null || headerValue.trim().isEmpty()) {
            return DEFAULT_RETRY_AFTER_MS;
        }
        try {
            long sec = Long.parseLong(headerValue.trim());
            if (sec > 0) {
                return Math.min(60000L, sec * 1000L);
            }
        } catch (NumberFormatException ignored) {
        }
        return DEFAULT_RETRY_AFTER_MS;
    }

    private static String readDecodedBody(
            InputStream rawStream, String contentEncoding, CancellationToken token)
            throws IOException {
        byte[] raw = readBounded(rawStream, MAX_PAYLOAD_BYTES, token);
        if (raw.length == 0) return "";
        String enc = contentEncoding == null ? "" : contentEncoding.toLowerCase(Locale.ROOT);
        if (enc.contains("gzip")
                || (raw.length >= 2 && (raw[0] & 0xFF) == 0x1F && (raw[1] & 0xFF) == 0x8B)) {
            try (InputStream gz = new GZIPInputStream(new ByteArrayInputStream(raw))) {
                return new String(readBounded(gz, MAX_PAYLOAD_BYTES, token), UTF_8);
            } catch (IOException ignored) {
            }
        }
        if (enc.contains("deflate")) {
            for (boolean nowrap : new boolean[] {true, false}) {
                try (InputStream inf =
                        new InflaterInputStream(
                                new ByteArrayInputStream(raw), new Inflater(nowrap))) {
                    return new String(readBounded(inf, MAX_PAYLOAD_BYTES, token), UTF_8);
                } catch (IOException ignored) {
                }
            }
        }
        return new String(raw, UTF_8);
    }

    private static byte[] readBounded(InputStream in, int maxBytes, CancellationToken token)
            throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            if (token != null) token.throwIfCancelled();
            total += n;
            if (total > maxBytes) {
                throw new IOException("弹幕响应体积超过 " + (maxBytes / (1024 * 1024)) + " MB 上限");
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    // -------------------------------------------------------------------------
    // Standard Danmu Payload Normalization (Streaming JSON / Array / XML)
    // -------------------------------------------------------------------------

    public static List<DanmuItem> parseDanmuPayload(String body, int maxItems) throws IOException {
        if (body == null) return Collections.emptyList();
        if (body.length() > MAX_PAYLOAD_BYTES) {
            throw new IOException("弹幕内容超过 " + (MAX_PAYLOAD_BYTES / (1024 * 1024)) + " MB 上限");
        }
        final int effectiveCap = Math.max(1, maxItems);
        final List<DanmuItem> parsed = new ArrayList<>();
        streamDanmuPayload(
                body,
                MAX_RAW_PARSE_ITEMS,
                false,
                new RawCommentSink() {
                    @Override
                    public void accept(
                            String id, long timeMs, int mode, int rgbColor, String text) {
                        addNormalized(parsed, id, timeMs, mode, rgbColor, text);
                    }
                });
        return sortDedupAndCap(parsed, effectiveCap);
    }

    static int streamDanmuPayload(
            String body, int maxRawItems, boolean dplayerArrayFormat, RawCommentSink sink)
            throws IOException {
        if (body == null || sink == null) return 0;
        if (body.length() > MAX_PAYLOAD_BYTES) {
            throw new IOException("弹幕内容超过 " + (MAX_PAYLOAD_BYTES / (1024 * 1024)) + " MB 上限");
        }
        int start = skipBomAndWhitespace(body, 0);
        int end = trimTrailingWhitespace(body, start);
        if (start >= end) return 0;

        char first = body.charAt(start);
        if (first != '<' && first != '{' && first != '[') {
            int searchLimit = Math.min(end, start + 512);
            int xmlStart = findXmlStart(body, start, searchLimit);
            if (xmlStart >= 0) {
                start = xmlStart;
                first = '<';
            }
        }
        if (first == '<') {
            return streamXmlPayload(body, start, end, maxRawItems, sink);
        }
        return streamJsonPayload(body, start, end, maxRawItems, dplayerArrayFormat, sink);
    }

    private static int skipBomAndWhitespace(String s, int pos) {
        int len = s.length();
        while (pos < len) {
            char c = s.charAt(pos);
            if (c == '\uFEFF' || c <= ' ') pos++;
            else break;
        }
        return pos;
    }

    private static int trimTrailingWhitespace(String s, int start) {
        int end = s.length();
        while (end > start && s.charAt(end - 1) <= ' ') {
            end--;
        }
        return end;
    }

    private static int findXmlStart(String s, int start, int limit) {
        for (int i = start; i < limit; i++) {
            if (s.charAt(i) != '<') continue;
            if (regionMatchesIgnoreCase(s, i, "<?xml")
                    || regionMatchesIgnoreCase(s, i, "<i")
                    || regionMatchesIgnoreCase(s, i, "<d ")
                    || regionMatchesIgnoreCase(s, i, "<danmaku")) {
                return i;
            }
        }
        return -1;
    }

    private static boolean containsIgnoreCase(String s, int start, int end, String needle) {
        int nLen = needle.length();
        if (nLen == 0) return true;
        int limit = end - nLen;
        char firstLower = Character.toLowerCase(needle.charAt(0));
        char firstUpper = Character.toUpperCase(needle.charAt(0));
        for (int i = start; i <= limit; i++) {
            char c = s.charAt(i);
            if (c != firstLower && c != firstUpper) continue;
            if (s.regionMatches(true, i, needle, 0, nLen)) {
                return true;
            }
        }
        return false;
    }

    private static boolean regionMatchesIgnoreCase(String s, int offset, String literal) {
        return offset + literal.length() <= s.length()
                && s.regionMatches(true, offset, literal, 0, literal.length());
    }

    /**
     * Zero-DOM single-pass O(N) XML {@code <d p="...">...</d>} scanner. Avoids W3C DOM 25x memory
     * amplification (which OOMed 32-bit Android TV heaps above 20k danmaku) while strictly
     * rejecting {@code <!DOCTYPE} / {@code <!ENTITY}.
     */
    private static int streamXmlPayload(
            String content, int start, int end, int maxRawItems, RawCommentSink sink)
            throws IOException {
        if (containsIgnoreCase(content, start, end, "<!DOCTYPE")
                || containsIgnoreCase(content, start, end, "<!ENTITY")) {
            throw new IOException("弹幕 XML 禁止包含外部实体 (DOCTYPE/ENTITY)");
        }
        int emitted = 0;
        int pos = start;
        while (pos < end && emitted < maxRawItems) {
            int lt = content.indexOf('<', pos);
            if (lt < 0 || lt >= end) break;
            if (lt + 2 >= end) break;
            char c1 = content.charAt(lt + 1);
            if (c1 != 'd' && c1 != 'D') {
                pos = lt + 1;
                continue;
            }
            char c2 = content.charAt(lt + 2);
            if (c2 > ' ' && c2 != '>') {
                pos = lt + 2;
                continue;
            }
            // Locate end of <d ...> open tag while respecting quotes
            int tagEnd = findXmlTagEnd(content, lt + 2, end);
            if (tagEnd < 0) break;
            if (content.charAt(tagEnd - 1) == '/') {
                pos = tagEnd + 1;
                continue;
            }
            String pAttr = extractXmlAttribute(content, lt + 2, tagEnd, 'p');
            int bodyStart = tagEnd + 1;
            int closeTag = findXmlCloseD(content, bodyStart, end);
            if (closeTag < 0) break;
            if (pAttr != null && !pAttr.isEmpty()) {
                String rawText = unescapeXml(content.substring(bodyStart, closeTag));
                if (emitFromPAttr("", pAttr, rawText, sink)) {
                    emitted++;
                }
            }
            pos = closeTag + 4;
        }
        if (emitted == 0
                && !containsIgnoreCase(content, start, end, "<i")
                && !containsIgnoreCase(content, start, end, "<packet")
                && !containsIgnoreCase(content, start, end, "<danmaku")
                && !containsIgnoreCase(content, start, end, "<?xml")) {
            throw new IOException("无法解析 XML 弹幕内容");
        }
        return emitted;
    }

    private static int findXmlTagEnd(String s, int pos, int end) {
        char quote = 0;
        for (int i = pos; i < end; i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '>') {
                return i;
            }
        }
        return -1;
    }

    private static int findXmlCloseD(String s, int pos, int end) {
        int i = pos;
        while (i < end) {
            int lt = s.indexOf('<', i);
            if (lt < 0 || lt + 3 >= end) return -1;
            if (s.charAt(lt + 1) == '!' && regionMatchesIgnoreCase(s, lt, "<![CDATA[")) {
                int cdataEnd = s.indexOf("]]>", lt + 9);
                if (cdataEnd < 0 || cdataEnd >= end) return -1;
                i = cdataEnd + 3;
                continue;
            }
            if (s.charAt(lt + 1) == '/'
                    && (s.charAt(lt + 2) == 'd' || s.charAt(lt + 2) == 'D')
                    && s.charAt(lt + 3) == '>') {
                return lt;
            }
            i = lt + 1;
        }
        return -1;
    }

    private static String extractXmlAttribute(String s, int start, int end, char attrName) {
        char upper = Character.toUpperCase(attrName);
        char lower = Character.toLowerCase(attrName);
        int i = start;
        while (i < end) {
            while (i < end && s.charAt(i) <= ' ') i++;
            if (i >= end) break;
            int nameStart = i;
            while (i < end && s.charAt(i) > ' ' && s.charAt(i) != '=' && s.charAt(i) != '>') i++;
            int nameEnd = i;
            while (i < end && s.charAt(i) <= ' ') i++;
            if (i >= end || s.charAt(i) != '=') continue;
            i++;
            while (i < end && s.charAt(i) <= ' ') i++;
            if (i >= end) break;
            char q = s.charAt(i);
            int valStart;
            int valEnd;
            if (q == '"' || q == '\'') {
                valStart = i + 1;
                int closeQ = s.indexOf(q, valStart);
                if (closeQ < 0 || closeQ > end) break;
                valEnd = closeQ;
                i = closeQ + 1;
            } else {
                valStart = i;
                while (i < end && s.charAt(i) > ' ' && s.charAt(i) != '>') i++;
                valEnd = i;
            }
            if (nameEnd - nameStart == 1) {
                char ch = s.charAt(nameStart);
                if (ch == lower || ch == upper) {
                    return s.substring(valStart, valEnd);
                }
            }
        }
        return null;
    }

    /**
     * Parses Dandanplay 4-part {@code time,mode,color,[platform]} AND Bilibili 5..8-part {@code
     * time,mode,fontSize,color,ts,pool,uid,cid} {@code p} attributes cleanly without failing on hex
     * colors or non-numeric platform tags.
     */
    private static boolean emitFromPAttr(
            String explicitId, String pAttr, String rawText, RawCommentSink sink) {
        if (pAttr == null || rawText == null) return false;
        String[] p = pAttr.split(",");
        if (p.length < 3) return false;
        double sec = parseDoubleLenient(p[0], -1.0);
        if (sec < 0.0 || Double.isNaN(sec) || Double.isInfinite(sec)) return false;
        long timeMs = Math.round(sec * 1000.0);
        int mode = normalizeMode(parseModeLenient(p[1], 1, false));
        int color = resolveColorFromPParts(p);
        String id = explicitId;
        if ((id == null || id.isEmpty()) && p.length >= 8) {
            id = p[7].trim();
        }
        sink.accept(id == null ? "" : id, timeMs, mode, color, rawText);
        return true;
    }

    private static int resolveColorFromPParts(String[] p) {
        if (p.length >= 5) {
            // Bilibili XML / extended format: time,mode,fontSize(10..72),color,...
            int p2Int = parseIntLenient(p[2], -1);
            int p3Color = parseColorLenient(p[3], -1);
            if (p2Int >= 10 && p2Int <= 72 && p3Color >= 0) {
                return p3Color & 0xFFFFFF;
            }
            int p2Color = parseColorLenient(p[2], -1);
            if (p2Color >= 0) return p2Color & 0xFFFFFF;
            if (p3Color >= 0) return p3Color & 0xFFFFFF;
            return 0xFFFFFF;
        }
        if (p.length == 4) {
            // Could be Dandanplay / danmu_api "time,mode,color,[platform]" OR Bilibili 4-part
            // "time,mode,fontSize,color".
            int p3Color = parseColorLenient(p[3], -1);
            int p2Int = parseIntLenient(p[2], -1);
            if (p3Color >= 0 && p2Int >= 10 && p2Int <= 72) {
                return p3Color & 0xFFFFFF;
            }
            int p2Color = parseColorLenient(p[2], -1);
            if (p2Color >= 0) return p2Color & 0xFFFFFF;
            if (p3Color >= 0) return p3Color & 0xFFFFFF;
            return 0xFFFFFF;
        }
        if (p.length == 3) {
            int p2Color = parseColorLenient(p[2], -1);
            return p2Color >= 0 ? (p2Color & 0xFFFFFF) : 0xFFFFFF;
        }
        return 0xFFFFFF;
    }

    static double parseDoubleLenient(String raw, double fallback) {
        if (raw == null) return fallback;
        String s = raw.trim();
        if (s.isEmpty()) return fallback;
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    static int parseIntLenient(String raw, int fallback) {
        if (raw == null) return fallback;
        String s = raw.trim();
        if (s.isEmpty()) return fallback;
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException ignored) {
            try {
                return (int) Math.round(Double.parseDouble(s));
            } catch (NumberFormatException ignored2) {
                return fallback;
            }
        }
    }

    static int parseModeLenient(String raw, int fallback, boolean dplayerMapping) {
        if (raw == null) return fallback;
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty()) return fallback;
        if ("right".equals(s) || "scroll".equals(s) || "rtl".equals(s) || "normal".equals(s)) {
            return 1;
        }
        if ("top".equals(s)) return 5;
        if ("bottom".equals(s)) return 4;
        if ("left".equals(s) || "ltr".equals(s)) return 6;
        int n = parseIntLenient(s, Integer.MIN_VALUE);
        if (n == Integer.MIN_VALUE) return fallback;
        if (dplayerMapping) {
            if (n == 0) return 1;
            if (n == 1) return 5;
            if (n == 2) return 4;
        }
        return n <= 0 ? 1 : n;
    }

    static int parseColorLenient(String raw, int fallback) {
        if (raw == null) return fallback;
        String s = raw.trim();
        if (s.isEmpty()) return fallback;
        try {
            if (s.startsWith("#")) {
                String hex = s.substring(1).trim();
                if (hex.length() == 3) {
                    char r = hex.charAt(0), g = hex.charAt(1), b = hex.charAt(2);
                    hex = "" + r + r + g + g + b + b;
                } else if (hex.length() == 8) {
                    hex = hex.substring(2);
                }
                if (hex.length() == 6) {
                    return (int) (Long.parseLong(hex, 16) & 0xFFFFFFL);
                }
                return fallback;
            }
            if (s.startsWith("0x") || s.startsWith("0X")) {
                return (int) (Long.parseLong(s.substring(2), 16) & 0xFFFFFFL);
            }
            if (s.regionMatches(true, 0, "rgb(", 0, 4) && s.endsWith(")")) {
                String[] parts = s.substring(4, s.length() - 1).split(",");
                if (parts.length >= 3) {
                    int r = Math.max(0, Math.min(255, Integer.parseInt(parts[0].trim())));
                    int g = Math.max(0, Math.min(255, Integer.parseInt(parts[1].trim())));
                    int b = Math.max(0, Math.min(255, Integer.parseInt(parts[2].trim())));
                    return (r << 16) | (g << 8) | b;
                }
            }
            boolean allDigits = true;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c < '0' || c > '9') {
                    allDigits = false;
                    break;
                }
            }
            if (allDigits) {
                return (int) (Long.parseLong(s) & 0xFFFFFFL);
            }
            if (s.length() == 6) {
                boolean allHex = true;
                for (int i = 0; i < 6; i++) {
                    char c = s.charAt(i);
                    if (!((c >= '0' && c <= '9')
                            || (c >= 'a' && c <= 'f')
                            || (c >= 'A' && c <= 'F'))) {
                        allHex = false;
                        break;
                    }
                }
                if (allHex) {
                    return (int) (Long.parseLong(s, 16) & 0xFFFFFFL);
                }
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }

    /**
     * Zero-tree single-pass streaming JSON danmaku parser. Handles 100,000+ JSON comments in O(1)
     * extra memory without allocating per-comment {@link JSONObject} / {@link JSONArray} trees.
     */
    private static int streamJsonPayload(
            String content,
            int start,
            int end,
            int maxRawItems,
            boolean dplayerArrayFormat,
            RawCommentSink sink)
            throws IOException {
        StreamingJsonReader reader = new StreamingJsonReader(content, start, end);
        reader.skipWs();
        if (reader.eof()) return 0;
        char c = reader.peek();
        if (c == '[') {
            return readJsonCommentArray(reader, maxRawItems, dplayerArrayFormat, sink);
        }
        if (c == '{') {
            return readJsonRootObject(reader, maxRawItems, dplayerArrayFormat, sink, false);
        }
        throw new IOException("无法解析 JSON 弹幕内容");
    }

    private static int readJsonRootObject(
            StreamingJsonReader r,
            int maxRawItems,
            boolean dplayerArrayFormat,
            RawCommentSink sink,
            boolean insideData)
            throws IOException {
        r.expect('{');
        r.skipWs();
        if (r.consumeIf('}')) return 0;
        int emitted = 0;
        boolean foundArray = false;
        while (!r.eof()) {
            r.skipWs();
            if (r.peek() != '"') throw new IOException("JSON 键格式非法");
            String key = r.readString();
            r.skipWs();
            r.expect(':');
            r.skipWs();
            if (!foundArray && isDanmuArrayKey(key, insideData)) {
                char v = r.peek();
                if (v == '[') {
                    emitted = readJsonCommentArray(r, maxRawItems, dplayerArrayFormat, sink);
                    foundArray = true;
                } else if (!insideData && "data".equals(key) && v == '{') {
                    emitted = readJsonRootObject(r, maxRawItems, dplayerArrayFormat, sink, true);
                    if (emitted > 0) foundArray = true;
                } else {
                    r.skipValue();
                }
            } else {
                r.skipValue();
            }
            r.skipWs();
            if (r.consumeIf(',')) continue;
            if (r.consumeIf('}')) break;
            throw new IOException("JSON 对象分隔符非法");
        }
        return emitted;
    }

    private static boolean isDanmuArrayKey(String key, boolean insideData) {
        if ("comments".equals(key)
                || "danmuku".equals(key)
                || "danmaku".equals(key)
                || "danmu".equals(key)
                || "list".equals(key)) {
            return true;
        }
        return !insideData && "data".equals(key);
    }

    private static int readJsonCommentArray(
            StreamingJsonReader r, int maxRawItems, boolean dplayerArrayFormat, RawCommentSink sink)
            throws IOException {
        r.expect('[');
        r.skipWs();
        if (r.consumeIf(']')) return 0;
        int emitted = 0;
        while (!r.eof()) {
            r.skipWs();
            char ch = r.peek();
            if (emitted < maxRawItems) {
                if (ch == '{') {
                    if (readJsonCommentObject(r, sink)) emitted++;
                } else if (ch == '[') {
                    if (readJsonCommentTuple(r, dplayerArrayFormat, sink)) emitted++;
                } else {
                    r.skipValue();
                }
            } else {
                r.skipValue();
            }
            r.skipWs();
            if (r.consumeIf(',')) continue;
            if (r.consumeIf(']')) break;
            throw new IOException("JSON 数组分隔符非法");
        }
        return emitted;
    }

    private static boolean readJsonCommentObject(StreamingJsonReader r, RawCommentSink sink)
            throws IOException {
        r.expect('{');
        r.skipWs();
        if (r.consumeIf('}')) return false;
        String id = "";
        boolean hasTimeMs = false;
        boolean hasTime = false;
        long timeMs = -1L;
        int mode = 1;
        int color = 0xFFFFFF;
        String text = "";
        String pStr = null;

        while (!r.eof()) {
            r.skipWs();
            if (r.peek() != '"') throw new IOException("JSON 弹幕对象键非法");
            String key = r.readString();
            r.skipWs();
            r.expect(':');
            r.skipWs();
            if ("cid".equals(key) || ("id".equals(key) && id.isEmpty())) {
                String v = r.readScalarAsString();
                if (v != null && !v.isEmpty()) id = v;
            } else if ("timeMs".equals(key)) {
                String v = r.readScalarAsString();
                if (v != null) {
                    double msVal = parseDoubleLenient(v, Double.NaN);
                    hasTimeMs = true;
                    hasTime = true;
                    timeMs =
                            (Double.isNaN(msVal) || Double.isInfinite(msVal) || msVal < 0.0)
                                    ? -1L
                                    : Math.round(msVal);
                }
            } else if (!hasTimeMs
                    && ("time".equals(key) || "t".equals(key) || "timepoint".equals(key))) {
                String v = r.readScalarAsString();
                if (v != null) {
                    double sec = parseDoubleLenient(v, Double.NaN);
                    hasTime = true;
                    timeMs =
                            (Double.isNaN(sec) || Double.isInfinite(sec) || sec < 0.0)
                                    ? -1L
                                    : Math.round(sec * 1000.0);
                }
            } else if ("mode".equals(key) || "type".equals(key)) {
                String v = r.readScalarAsString();
                if (v != null) mode = normalizeMode(parseModeLenient(v, 1, false));
            } else if ("color".equals(key) || "rgbColor".equals(key)) {
                String v = r.readScalarAsString();
                if (v != null) color = parseColorLenient(v, 0xFFFFFF) & 0xFFFFFF;
            } else if ("m".equals(key)
                    || "text".equals(key)
                    || "content".equals(key)
                    || "txt".equals(key)
                    || "msg".equals(key)
                    || "v".equals(key)
                    || "body".equals(key)) {
                String v = r.readScalarAsString();
                if (v != null && !v.trim().isEmpty() && text.isEmpty()) {
                    text = v;
                }
            } else if ("p".equals(key)) {
                String v = r.readScalarAsString();
                if (v != null) pStr = v;
            } else {
                r.skipValue();
            }
            r.skipWs();
            if (r.consumeIf(',')) continue;
            if (r.consumeIf('}')) break;
            throw new IOException("JSON 弹幕对象分隔符非法");
        }

        if (pStr != null && !pStr.trim().isEmpty()) {
            String[] p = pStr.trim().split(",");
            if (p.length >= 1 && !p[0].trim().isEmpty()) {
                double pSec = parseDoubleLenient(p[0], Double.NaN);
                hasTime = true;
                timeMs =
                        (Double.isNaN(pSec) || Double.isInfinite(pSec) || pSec < 0.0)
                                ? -1L
                                : Math.round(pSec * 1000.0);
            }
            if (p.length >= 3) {
                // Support Dandanplay "time,mode,color[,uid]", Bilibili
                // "time,mode,fontSize,color,...", named modes ("top"/"bottom"/"scroll"), and
                // swapped "time,color,mode".
                String s1 = p[1].trim();
                String s2 = p[2].trim();
                boolean s1Named = isNamedModeToken(s1);
                boolean s2Named = isNamedModeToken(s2);
                boolean s1HexOrBig = !s1Named && (s1.startsWith("#") || s1.length() > 2);
                boolean s2HexOrBig = !s2Named && (s2.startsWith("#") || s2.length() > 2);
                if (s1HexOrBig && !s2HexOrBig) {
                    color = parseColorLenient(s1, color) & 0xFFFFFF;
                    mode = normalizeMode(parseModeLenient(s2, mode, false));
                } else {
                    mode = normalizeMode(parseModeLenient(s1, mode, false));
                    color = resolveColorFromPParts(p) & 0xFFFFFF;
                }
            } else if (p.length == 2) {
                String s1 = p[1].trim();
                if (!isNamedModeToken(s1) && (s1.startsWith("#") || s1.length() > 2)) {
                    color = parseColorLenient(s1, color) & 0xFFFFFF;
                } else {
                    mode = normalizeMode(parseModeLenient(s1, mode, false));
                }
            }
        }
        if (!hasTime || timeMs < 0L || text.trim().isEmpty()) return false;
        sink.accept(id, timeMs, mode, color, text);
        return true;
    }

    private static boolean isNamedModeToken(String raw) {
        if (raw == null || raw.isEmpty()) return false;
        String s = raw.trim().toLowerCase(Locale.ROOT);
        return "right".equals(s)
                || "scroll".equals(s)
                || "rtl".equals(s)
                || "normal".equals(s)
                || "top".equals(s)
                || "bottom".equals(s)
                || "left".equals(s)
                || "ltr".equals(s);
    }

    private static boolean readJsonCommentTuple(
            StreamingJsonReader r, boolean dplayerArrayFormat, RawCommentSink sink)
            throws IOException {
        r.expect('[');
        r.skipWs();
        if (r.consumeIf(']')) return false;
        String[] elems = new String[6];
        boolean[] wasNumber = new boolean[6];
        int count = 0;
        while (!r.eof()) {
            r.skipWs();
            if (count < elems.length) {
                char ch = r.peek();
                wasNumber[count] = (ch == '-' || (ch >= '0' && ch <= '9'));
                elems[count] = r.readScalarAsString();
            } else {
                r.skipValue();
            }
            count++;
            r.skipWs();
            if (r.consumeIf(',')) continue;
            if (r.consumeIf(']')) break;
            throw new IOException("JSON 弹幕元组分隔符非法");
        }
        if (count < 3) return false;
        double sec = parseDoubleLenient(elems[0], -1.0);
        if (sec < 0.0 || Double.isNaN(sec) || Double.isInfinite(sec)) return false;
        long timeMs = Math.round(sec * 1000.0);
        int mode;
        int color;
        String text;
        String id = "";
        if (dplayerArrayFormat && count >= 5) {
            mode = normalizeMode(parseModeLenient(elems[1], 1, wasNumber[1]));
            color = parseColorLenient(elems[2], 0xFFFFFF) & 0xFFFFFF;
            text = elems[4] != null ? elems[4] : "";
            if (text.trim().isEmpty() && elems[3] != null) text = elems[3];
        } else if (count >= 4) {
            mode = normalizeMode(parseModeLenient(elems[1], 1, false));
            color = parseColorLenient(elems[2], 0xFFFFFF) & 0xFFFFFF;
            text = elems[3] != null ? elems[3] : "";
            if (!dplayerArrayFormat && count >= 5 && elems[4] != null) id = elems[4];
        } else {
            mode = 1;
            color = parseColorLenient(elems[1], 0xFFFFFF) & 0xFFFFFF;
            text = elems[2] != null ? elems[2] : "";
        }
        if (text.trim().isEmpty()) return false;
        sink.accept(id, timeMs, mode, color, text);
        return true;
    }

    /** Compact streaming JSON cursor over a single CharSequence with reusable scratch buffer. */
    private static final class StreamingJsonReader {
        private final String s;
        private int pos;
        private final int end;
        private final StringBuilder scratch = new StringBuilder(128);

        StreamingJsonReader(String s, int start, int end) {
            this.s = s;
            this.pos = start;
            this.end = end;
        }

        boolean eof() {
            return pos >= end;
        }

        char peek() throws IOException {
            if (pos >= end) throw new IOException("JSON 意外结束");
            return s.charAt(pos);
        }

        void skipWs() {
            while (pos < end) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') pos++;
                else break;
            }
        }

        void expect(char ch) throws IOException {
            if (pos >= end || s.charAt(pos) != ch) {
                throw new IOException("JSON 缺少预期字符: " + ch);
            }
            pos++;
        }

        boolean consumeIf(char ch) {
            if (pos < end && s.charAt(pos) == ch) {
                pos++;
                return true;
            }
            return false;
        }

        String readString() throws IOException {
            expect('"');
            int plainStart = pos;
            while (pos < end) {
                char c = s.charAt(pos);
                if (c == '"') {
                    String out = s.substring(plainStart, pos);
                    pos++;
                    return out;
                }
                if (c == '\\') {
                    break;
                }
                pos++;
            }
            if (pos >= end) throw new IOException("JSON 字符串未闭合");
            scratch.setLength(0);
            scratch.append(s, plainStart, pos);
            while (pos < end) {
                char c = s.charAt(pos++);
                if (c == '"') return scratch.toString();
                if (c == '\\') {
                    if (pos >= end) throw new IOException("JSON 转义字符不完整");
                    char esc = s.charAt(pos++);
                    switch (esc) {
                        case '"':
                            scratch.append('"');
                            break;
                        case '\\':
                            scratch.append('\\');
                            break;
                        case '/':
                            scratch.append('/');
                            break;
                        case 'b':
                            scratch.append('\b');
                            break;
                        case 'f':
                            scratch.append('\f');
                            break;
                        case 'n':
                            scratch.append('\n');
                            break;
                        case 'r':
                            scratch.append('\r');
                            break;
                        case 't':
                            scratch.append('\t');
                            break;
                        case 'u':
                            if (pos + 4 > end) throw new IOException("JSON Unicode 转义不完整");
                            int code = 0;
                            for (int k = 0; k < 4; k++) {
                                int d = Character.digit(s.charAt(pos + k), 16);
                                if (d < 0) throw new IOException("JSON Unicode 转义非法");
                                code = (code << 4) | d;
                            }
                            pos += 4;
                            scratch.append((char) code);
                            break;
                        default:
                            scratch.append(esc);
                            break;
                    }
                } else {
                    scratch.append(c);
                }
            }
            throw new IOException("JSON 字符串未闭合");
        }

        String readScalarAsString() throws IOException {
            skipWs();
            char c = peek();
            if (c == '"') return readString();
            if (c == '{' || c == '[') {
                skipValue();
                return null;
            }
            int tokenStart = pos;
            while (pos < end) {
                char ch = s.charAt(pos);
                if (ch == ',' || ch == '}' || ch == ']' || ch <= ' ') break;
                pos++;
            }
            String token = s.substring(tokenStart, pos);
            return "null".equals(token) ? null : token;
        }

        void skipValue() throws IOException {
            skipWs();
            char c = peek();
            if (c == '"') {
                skipString();
                return;
            }
            if (c == '{' || c == '[') {
                int depth = 0;
                while (pos < end) {
                    char ch = s.charAt(pos);
                    if (ch == '"') {
                        skipString();
                        continue;
                    }
                    if (ch == '{' || ch == '[') {
                        depth++;
                    } else if (ch == '}' || ch == ']') {
                        depth--;
                        pos++;
                        if (depth == 0) return;
                        continue;
                    }
                    pos++;
                }
                throw new IOException("JSON 嵌套结构未闭合");
            }
            while (pos < end) {
                char ch = s.charAt(pos);
                if (ch == ',' || ch == '}' || ch == ']' || ch <= ' ') break;
                pos++;
            }
        }

        private void skipString() throws IOException {
            expect('"');
            while (pos < end) {
                char ch = s.charAt(pos++);
                if (ch == '\\') {
                    if (pos >= end) throw new IOException("JSON 转义字符不完整");
                    pos++;
                } else if (ch == '"') {
                    return;
                }
            }
            throw new IOException("JSON 字符串未闭合");
        }
    }

    private static void addNormalized(
            List<DanmuItem> out,
            String rawId,
            long timeMs,
            int mode,
            int rgbColor,
            String rawText) {
        if (timeMs < 0 || rawText == null) return;
        String clean = sanitizeText(rawText);
        if (clean.isEmpty()) return;
        String id =
                (rawId == null || rawId.trim().isEmpty())
                        ? syntheticId(timeMs, mode, rgbColor, clean)
                        : rawId.trim();
        out.add(new DanmuItem(id, timeMs, mode, rgbColor & 0xFFFFFF, clean));
    }

    private static String sanitizeText(String raw) {
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), MAX_TEXT_LENGTH));
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch < 0x20 || ch == 0x7F) {
                sb.append(' ');
            } else {
                sb.append(ch);
            }
            if (sb.length() >= MAX_TEXT_LENGTH) break;
        }
        String trimmed = sb.toString().trim();
        return trimmed.length() > MAX_TEXT_LENGTH ? trimmed.substring(0, MAX_TEXT_LENGTH) : trimmed;
    }

    private static String syntheticId(long timeMs, int mode, int color, String text) {
        return "h_"
                + timeMs
                + "_"
                + mode
                + "_"
                + (color & 0xFFFFFF)
                + "_"
                + Integer.toHexString(text.hashCode());
    }

    public static int normalizeMode(int mode) {
        if (mode == 4 || mode == 5) return mode;
        return 1;
    }

    public static List<DanmuItem> sortDedupAndCap(List<DanmuItem> items, int maxItems) {
        if (items == null || items.isEmpty() || maxItems <= 0) return Collections.emptyList();
        List<DanmuItem> sorted = new ArrayList<>(items);
        Collections.sort(sorted, ITEM_ORDER);
        List<DanmuItem> dedup = new ArrayList<>(Math.min(sorted.size(), maxItems));
        Set<String> seenIds = new HashSet<>(Math.min(sorted.size() * 2, 131072));
        for (int i = 0; i < sorted.size(); i++) {
            DanmuItem item = sorted.get(i);
            if (seenIds.add(item.id)) {
                dedup.add(item);
            }
        }
        if (dedup.size() <= maxItems) {
            return dedup;
        }
        // Uniform timeline-stratified downsampling preserves even coverage from 00:00 to episode
        // end instead of cutting off the tail of high-density (>maxItems) episodes.
        List<DanmuItem> sampled = new ArrayList<>(maxItems);
        double step = (double) dedup.size() / (double) maxItems;
        for (int i = 0; i < maxItems; i++) {
            int idx = Math.min(dedup.size() - 1, (int) Math.floor(i * step));
            sampled.add(dedup.get(idx));
        }
        return sampled;
    }

    static String buildCleanFileName(MatchQuery query) {
        if (query == null) return "";
        String t = cleanTitle(query.title);
        if (t.isEmpty()) return "";
        if (query.isMovie) {
            return t;
        }
        String seasonPrefix =
                query.seasonNumber > 1 && !containsSeasonTag(t)
                        ? (" S"
                                + (query.seasonNumber < 10
                                        ? "0" + query.seasonNumber
                                        : query.seasonNumber))
                        : "";
        if (query.episodeIndex > 0) {
            return t
                    + seasonPrefix
                    + " E"
                    + (query.episodeIndex < 10 ? "0" + query.episodeIndex : query.episodeIndex);
        }
        String ep = cleanTitle(query.episodeTitle);
        if (!ep.isEmpty() && !ep.equalsIgnoreCase(t)) {
            return t + seasonPrefix + " " + ep;
        }
        return t + seasonPrefix;
    }

    private static final Pattern SEASON_EP_PAT =
            Pattern.compile(
                    "(?i)(?:s|season\\s*)0*(\\d{1,2})\\s*[._\\-\\s]*e(?:p)?\\.?\\s*0*(\\d{1,4})(?:$|[^0-9])");
    private static final Pattern SEASON_TAG_PAT =
            Pattern.compile(
                    "(?i)(?:第\\s*0*(\\d{1,2})\\s*季|第\\s*([一二三四五六七八九十两兩]{1,3})\\s*季|season\\s*0*(\\d{1,2})|(?:^|[^a-z0-9])s0*(\\d{1,2})(?:$|[^a-z0-9]))");
    private static final Pattern SPECIAL_PAT =
            Pattern.compile(
                    "(?i)(?:第\\s*0+\\s*[集话話回期]|(?:^|[^a-z0-9])ep?\\.?\\s*0+(?:$|[^0-9])|(?:^|[^a-z0-9])s00e?\\d*(?:$|[^a-z0-9])|(?:^|[^a-z0-9])(?:sp|ova|oad|pv|cm|op|ed|ncop|nced|extra|bonus|trailer|preview|making)(?:\\s*\\d{0,3})(?:$|[^a-z0-9])|预告|先导|花絮|番外|特别篇|特典|总集篇|总集|幕后|彩蛋|片花|小剧场|抢先看)");
    private static final Pattern CN_ARABIC_EP_PAT =
            Pattern.compile("第\\s*0*(\\d{1,4})\\s*[集话話回期篇章]");
    private static final Pattern CN_NUM_EP_PAT =
            Pattern.compile("第\\s*([一二三四五六七八九十百千零〇两兩]{1,6})\\s*[集话話回期篇章]");
    private static final Pattern EXPLICIT_EP_PAT =
            Pattern.compile(
                    "(?i)(?:^|[^a-z0-9])(?:episode|ep|e)\\.?\\s*0*(\\d{1,4})(?:$|[^a-z0-9])");
    private static final Pattern BRACKET_EP_PAT =
            Pattern.compile("[\\[【(（]\\s*(?:第)?0*(\\d{1,4})(?:\\s*[集话話])?\\s*[\\]】)）]");
    private static final Pattern LOOSE_EP_PAT = Pattern.compile("(?<![0-9])0*(\\d{1,4})(?![0-9])");
    private static final Pattern TECH_NOISE_PAT =
            Pattern.compile(
                    "(?i)(?:\\d{3,4}\\s*[xX×]\\s*\\d{3,4}|(?:2160|1440|1080|720|576|480|360)[pi]|(?:2k|4k|8k)|(?:8|10|12)\\s*bit|(?:24|25|30|48|50|60|120)\\s*(?:fps|帧|hz)|h\\.?265|h\\.?264|x\\.?265|x\\.?264|5\\.1|7\\.1|2\\.0|(?:19[4-9]\\d|20[0-3]\\d))");

    private static boolean containsSeasonTag(String title) {
        if (title == null) return false;
        return SEASON_TAG_PAT.matcher(title).find();
    }

    private static int parseChineseSmallNumber(String raw) {
        if (raw == null || raw.isEmpty()) return -1;
        String s = raw.trim();
        if ("两".equals(s) || "兩".equals(s)) return 2;
        int total = 0;
        int cur = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int d = -1;
            switch (c) {
                case '零':
                case '〇':
                    d = 0;
                    break;
                case '一':
                    d = 1;
                    break;
                case '二':
                case '两':
                case '兩':
                    d = 2;
                    break;
                case '三':
                    d = 3;
                    break;
                case '四':
                    d = 4;
                    break;
                case '五':
                    d = 5;
                    break;
                case '六':
                    d = 6;
                    break;
                case '七':
                    d = 7;
                    break;
                case '八':
                    d = 8;
                    break;
                case '九':
                    d = 9;
                    break;
                case '十':
                    total += (cur == 0 ? 1 : cur) * 10;
                    cur = 0;
                    continue;
                case '百':
                    total += (cur == 0 ? 1 : cur) * 100;
                    cur = 0;
                    continue;
                case '千':
                    total += (cur == 0 ? 1 : cur) * 1000;
                    cur = 0;
                    continue;
                default:
                    return -1;
            }
            cur = d;
        }
        total += cur;
        return total > 0 ? total : -1;
    }

    static boolean isSpecialEpisodeTitle(String raw) {
        if (raw == null || raw.trim().isEmpty()) return false;
        return SPECIAL_PAT.matcher(raw.trim()).find();
    }

    static int extractSeasonNum(String raw) {
        if (raw == null || raw.trim().isEmpty()) return -1;
        Matcher se = SEASON_EP_PAT.matcher(raw);
        if (se.find()) {
            try {
                int v = Integer.parseInt(se.group(1));
                return v > 0 ? v : -1;
            } catch (NumberFormatException ignored) {
            }
        }
        Matcher m = SEASON_TAG_PAT.matcher(raw);
        if (m.find()) {
            if (m.group(2) != null) return parseChineseSmallNumber(m.group(2));
            String g =
                    m.group(1) != null
                            ? m.group(1)
                            : (m.group(3) != null ? m.group(3) : m.group(4));
            if (g != null) {
                try {
                    int v = Integer.parseInt(g);
                    return v > 0 ? v : -1;
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return -1;
    }

    private static final Pattern MOVIE_RELEASE_YEAR_SPEC_PAT =
            Pattern.compile(
                    "(?i)^.+[._\\s\\-](?:19\\d{2}|20\\d{2})[._\\s\\-]"
                            + "(?:2160p|1080p|720p|4k|8k|bluray|bdrip|remux|web-?dl|webrip|hdtv)\\b.*");

    static int extractEpisodeNum(String raw) {
        if (raw == null || raw.trim().isEmpty()) return -1;
        String trimmed = raw.trim();
        Matcher se = SEASON_EP_PAT.matcher(trimmed);
        if (se.find()) {
            try {
                int s = Integer.parseInt(se.group(1));
                if (s == 0) return -1;
                int v = Integer.parseInt(se.group(2));
                if (v > 0) return v;
            } catch (NumberFormatException ignored) {
            }
        }
        if (isSpecialEpisodeTitle(trimmed)) return -1;
        Matcher cnA = CN_ARABIC_EP_PAT.matcher(trimmed);
        if (cnA.find()) {
            try {
                int v = Integer.parseInt(cnA.group(1));
                if (v > 0) return v;
            } catch (NumberFormatException ignored) {
            }
        }
        Matcher cnN = CN_NUM_EP_PAT.matcher(trimmed);
        if (cnN.find()) {
            int v = parseChineseSmallNumber(cnN.group(1));
            if (v > 0) return v;
        }
        String cleaned =
                SEASON_TAG_PAT
                        .matcher(TECH_NOISE_PAT.matcher(trimmed).replaceAll(" "))
                        .replaceAll(" ");
        Matcher exp = EXPLICIT_EP_PAT.matcher(cleaned);
        if (exp.find()) {
            try {
                int v = Integer.parseInt(exp.group(1));
                if (v > 0) return v;
            } catch (NumberFormatException ignored) {
            }
        }
        Matcher br = BRACKET_EP_PAT.matcher(cleaned);
        if (br.find()) {
            try {
                int v = Integer.parseInt(br.group(1));
                if (v > 0 && v <= 2000) return v;
            } catch (NumberFormatException ignored) {
            }
        }
        if (MOVIE_RELEASE_YEAR_SPEC_PAT.matcher(trimmed).matches()) {
            return -1;
        }
        Matcher loose = LOOSE_EP_PAT.matcher(cleaned);
        int found = -1;
        int count = 0;
        while (loose.find()) {
            try {
                int v = Integer.parseInt(loose.group(1));
                if (v > 0 && v <= 2000) {
                    found = v;
                    count++;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return count == 1 ? found : -1;
    }

    private static int extractServerEpisodeNum(String epTitle, String rawEpNum) {
        if (rawEpNum != null && !rawEpNum.isEmpty()) {
            if (isSpecialEpisodeTitle(rawEpNum)) return -1;
            try {
                int v = Integer.parseInt(rawEpNum);
                if (v > 0) return v;
            } catch (NumberFormatException ignored) {
                int parsed = extractEpisodeNum(rawEpNum);
                if (parsed > 0) return parsed;
            }
        }
        return extractEpisodeNum(epTitle);
    }

    private static String enrichServerEpisodeTitle(String epTitle, String rawEpNum) {
        String title = epTitle == null ? "" : epTitle.trim();
        if (rawEpNum == null || rawEpNum.trim().isEmpty()) return title;
        String num = rawEpNum.trim();
        if (extractEpisodeNum(title) > 0 || isSpecialEpisodeTitle(title)) {
            return title;
        }
        if (num.matches("\\d+")) {
            return title.isEmpty() ? ("第" + num + "集") : ("第" + num + "集 " + title);
        }
        return title.isEmpty() ? num : (num + " " + title);
    }

    private static int effectiveRequestedEpisode(MatchQuery query) {
        if (query == null || query.isMovie) return 0;
        if (query.episodeIndex > 0) return query.episodeIndex;
        int fromEp = extractEpisodeNum(query.episodeTitle);
        if (fromEp > 0) return fromEp;
        return extractEpisodeNum(query.title);
    }

    private static int effectiveRequestedSeason(MatchQuery query) {
        if (query == null || query.isMovie) return -1;
        if (query.seasonNumber > 0) return query.seasonNumber;
        int s = extractSeasonNum(query.episodeTitle);
        if (s > 0) return s;
        return extractSeasonNum(query.title);
    }

    private static String normalizeCompact(String raw) {
        if (raw == null) return "";
        return raw.toLowerCase(Locale.ROOT).replaceAll("[\\s\\p{Punct}·•—–：:，,。！？【】（）《》「」『』]+", "");
    }

    private static String stripPlatformFromSuffix(String raw) {
        if (raw == null) return "";
        return raw.replaceAll("(?i)\\s+from\\s+[a-z0-9_\\u4e00-\\u9fff-]+$", "").trim();
    }

    private static String stripSeasonCompact(String raw) {
        if (raw == null) return "";
        String base = stripPlatformFromSuffix(raw);
        base =
                base.replaceAll(
                                "(?i)(?:[\\s\\[【(（]*(?:bilibili|b站|腾讯视频|腾讯|爱奇艺|优酷|芒果tv|芒果|netflix|disney\\+?|prime\\s*video|prime|hbo|apple\\s*tv\\+?)[\\s\\]】)）]*)+$",
                                "")
                        .trim();
        base = base.replaceAll("(?:(?:\\s+|[(\\[（【])(?:19|20)\\d{2}[)\\]）】]?\\s*)+$", "").trim();
        String stripped = SEASON_TAG_PAT.matcher(cleanTitle(base)).replaceAll(" ");
        base =
                stripped.replaceAll(
                                "(?i)(?:[\\s\\[【(（]*(?:bilibili|b站|腾讯视频|腾讯|爱奇艺|优酷|芒果tv|芒果|netflix|disney\\+?|prime\\s*video|prime|hbo|apple\\s*tv\\+?)[\\s\\]】)）]*)+$",
                                "")
                        .replaceAll("(?:(?:\\s+|[(\\[（【])(?:19|20)\\d{2}[)\\]）】]?\\s*)+$", "")
                        .trim();
        return normalizeCompact(base);
    }

    private static boolean isMotionComic(String title) {
        if (title == null) return false;
        String l = title.toLowerCase(Locale.ROOT);
        return l.contains("动态漫画") || l.contains("动态漫");
    }

    static boolean isCandidateCompatible(
            MatchQuery query,
            String candAnimeId,
            String candAnimeTitle,
            String candEpTitle,
            String rawEpNum,
            boolean exactMatchFlag) {
        if (query == null) return false;

        // 1. Respect bound anime ID if user/system bound a specific anime.
        boolean matchesBoundAnime = false;
        if (!query.boundAnimeId.isEmpty()) {
            if (candAnimeId != null && !candAnimeId.isEmpty()) {
                if (!query.boundAnimeId.equals(candAnimeId)) {
                    return false;
                }
                matchesBoundAnime = true;
            }
        }

        // 2. Reject explicit work-form mismatch (e.g. regular anime vs motion comic).
        if (!matchesBoundAnime
                && candAnimeTitle != null
                && !candAnimeTitle.isEmpty()
                && !query.title.isEmpty()
                && isMotionComic(query.title) != isMotionComic(candAnimeTitle)) {
            return false;
        }

        // 3. Validate season compatibility (e.g. S1 vs S2 both having E02).
        int reqSeason = effectiveRequestedSeason(query);
        if (!query.isMovie && reqSeason > 0) {
            int candSeason = extractSeasonNum(candEpTitle);
            if (candSeason <= 0) candSeason = extractSeasonNum(candAnimeTitle);
            if (candSeason > 0 && candSeason != reqSeason) {
                return false;
            }
            if (reqSeason >= 2 && candSeason <= 0 && !matchesBoundAnime) {
                String qBase = stripSeasonCompact(query.title);
                String cBase = stripSeasonCompact(candAnimeTitle);
                if (!qBase.isEmpty() && qBase.equals(cBase)) {
                    return false;
                }
            }
        }

        // 4. Validate episode / movie / special compatibility strictly from server evidence.
        boolean candSpecial =
                isSpecialEpisodeTitle(candEpTitle)
                        || (rawEpNum != null
                                && !rawEpNum.isEmpty()
                                && isSpecialEpisodeTitle(rawEpNum));
        int candEp = candSpecial ? -1 : extractServerEpisodeNum(candEpTitle, rawEpNum);

        if (query.isMovie) {
            if (candSpecial) return false;
            if (candEp > 1) return false;
            return true;
        }

        boolean querySpecial = isSpecialEpisodeTitle(query.episodeTitle);
        int reqEp = effectiveRequestedEpisode(query);
        if (reqEp > 0) {
            if (candSpecial && !querySpecial) return false;
            // Missing/unknown server episode number is NOT sufficient evidence for automatic match.
            if (candEp <= 0) return false;
            if (candEp != reqEp) return false;
            return true;
        }

        // Unnumbered / special episode query: require explicit title or special agreement.
        if (querySpecial) {
            if (!candSpecial) return false;
            String qNorm = normalizeCompact(query.episodeTitle);
            String cNorm = normalizeCompact(candEpTitle);
            return !qNorm.isEmpty()
                    && !cNorm.isEmpty()
                    && (cNorm.contains(qNorm) || qNorm.contains(cNorm));
        }
        String qNorm = normalizeCompact(query.episodeTitle);
        String cNorm = normalizeCompact(candEpTitle);
        if (!qNorm.isEmpty() && !cNorm.isEmpty()) {
            return cNorm.equals(qNorm);
        }
        return exactMatchFlag && !candSpecial;
    }

    static double scoreSearchCandidate(
            String cleanQueryTitle,
            int querySeason,
            int queryEp,
            String candAnimeTitle,
            String candEpTitle) {
        String qLower = cleanQueryTitle == null ? "" : cleanQueryTitle.toLowerCase(Locale.ROOT);
        String cLower =
                candAnimeTitle == null
                        ? ""
                        : candAnimeTitle
                                .toLowerCase(Locale.ROOT)
                                .replaceAll("\\s+from\\s+[a-z0-9_\\u4e00-\\u9fff-]+$", "")
                                .trim();
        boolean qMotion = isMotionComic(qLower);
        boolean cMotion = isMotionComic(cLower);
        double score = 0.55;
        if (qMotion != cMotion) score -= 0.30;
        String qNorm = normalizeCompact(qLower);
        String cNorm = normalizeCompact(cLower);
        if (!qNorm.isEmpty() && !cNorm.isEmpty()) {
            if (qNorm.equals(cNorm)) score += 0.25;
            else if (cNorm.contains(qNorm) || qNorm.contains(cNorm)) {
                score += Math.max(0.06, 0.18 - Math.abs(cNorm.length() - qNorm.length()) * 0.015);
            } else {
                score -= 0.10;
            }
        }
        int candSeason = extractSeasonNum(candEpTitle);
        if (candSeason <= 0) candSeason = extractSeasonNum(candAnimeTitle);
        if (querySeason > 1 && candSeason == querySeason) {
            score += 0.12;
        } else if (querySeason == 1 && (candSeason == 1 || candSeason <= 0)) {
            score += 0.05;
        }
        if (queryEp > 0 && candEpTitle != null && !candEpTitle.trim().isEmpty()) {
            int candEp = extractEpisodeNum(candEpTitle);
            if (candEp == queryEp) score += 0.10;
            else if (candEp > 0) score -= 0.15;
        }
        return Math.max(0.05, Math.min(0.95, score));
    }

    private static final Pattern FILE_SIZE_BRACKET_PAT =
            Pattern.compile("(?i)[\\[【(（]\\s*\\d+(?:\\.\\d+)?\\s*[kmgtp]i?b?\\s*[\\]】)）]");
    private static final Pattern CONTAINER_EXT_TAIL_PAT =
            Pattern.compile("(?i)\\.(?:mkv|mp4|avi|mov|ts|m2ts|flv|webm|rmvb|wmv|m4v|iso)\\s*$");
    private static final Pattern INLINE_S01_EP_TAIL_PAT =
            Pattern.compile("(?i)[._\\s\\-]+s0*1[._\\s\\-]*e(?:p)?\\.?\\s*\\d{1,4}\\b.*$");
    private static final Pattern INLINE_S2PLUS_EP_TAIL_PAT =
            Pattern.compile(
                    "(?i)[._\\s\\-]+s(0*[2-9]|[1-9]\\d)[._\\s\\-]*e(?:p)?\\.?\\s*\\d{1,4}(?:\\b|_|\\.|-|$).*$");
    private static final Pattern INLINE_BARE_EP_RELEASE_TAIL_PAT =
            Pattern.compile(
                    "(?i)[._\\s\\-]+(?:ep?\\.?\\s*\\d{1,4}|第\\s*[0-9一二三四五六七八九十百]+\\s*[集话話期])(?:[._\\s\\-]+(?:2160p|1080p|720p|4k|web-?dl|webrip|bluray|bdrip|remux|h\\.?26[45]|x26[45]|hevc|hdr|dovi|ddp|atmos|aac).*)?$");
    private static final Pattern RELEASE_SPECS_TAIL_PAT =
            Pattern.compile(
                    "(?i)[._\\s\\-]+(?:2160p|1080p|720p|4k|8k|web-?dl|webrip|bluray|bdrip|hdtv|remux|h\\.?26[45]|x26[45]|hevc|avc|hdr\\d*|dovi|dv|ddp?\\d(?:\\.\\d)?|atmos|truehd|dts(?:-hd)?|aac\\d*(?:\\.\\d)?)(?:[._\\s\\-].*)?$");

    static String cleanTitle(String raw) {
        if (raw == null) return "";
        String working = raw.replaceAll("[\\p{Cntrl}]+", " ").trim();
        if (working.isEmpty()) return "";
        working = CONTAINER_EXT_TAIL_PAT.matcher(working).replaceAll("");
        working = FILE_SIZE_BRACKET_PAT.matcher(working).replaceAll(" ");
        working =
                working.replaceAll(
                        "(?i)(?:[\\[【(（][^\\]】)）]*(?:4k|8k|2k|1080p|2160p|720p|hdr|杜比|蓝光|国语|粤语|中字|中英|双语|特效|更新|全\\d+集|完结|连载|hd|bd|web-?dl|bluray|remux)[^\\]】)）]*[\\]】)）]|更新至?\\s*\\d+\\s*[集话期]?|全\\s*\\d+\\s*[集话期])",
                        " ");
        Matcher s2m = INLINE_S2PLUS_EP_TAIL_PAT.matcher(working);
        if (s2m.find()) {
            String prefix = working.substring(0, s2m.start()).trim();
            if (!prefix.isEmpty()) {
                working = prefix + " 第" + Integer.parseInt(s2m.group(1)) + "季";
            }
        } else {
            String noS1 = INLINE_S01_EP_TAIL_PAT.matcher(working).replaceAll("").trim();
            if (!noS1.isEmpty()) working = noS1;
        }
        String noEpTail = INLINE_BARE_EP_RELEASE_TAIL_PAT.matcher(working).replaceAll("").trim();
        if (!noEpTail.isEmpty()) working = noEpTail;
        String noSpecs = RELEASE_SPECS_TAIL_PAT.matcher(working).replaceAll("").trim();
        if (!noSpecs.isEmpty()) working = noSpecs;
        String cleaned =
                working.replaceAll("^[._\\-\\s]+|[._\\-\\s]+$", "")
                        .replace('.', ' ')
                        .replaceAll("\\s+", " ")
                        .trim();
        return cleaned.isEmpty()
                ? raw.replaceAll("[\\p{Cntrl}]+", " ").replaceAll("\\s+", " ").trim()
                : cleaned;
    }

    private static String stringifyId(Object val) {
        if (val == null || val == JSONObject.NULL) return "";
        return String.valueOf(val).trim();
    }

    private static String unescapeXml(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String s = raw.trim();
        if (s.indexOf("<![CDATA[") < 0) {
            return unescapeXmlEntitiesOnly(s);
        }
        StringBuilder out = new StringBuilder(s.length());
        int pos = 0;
        int len = s.length();
        while (pos < len) {
            int cdataStart = s.indexOf("<![CDATA[", pos);
            if (cdataStart < 0) {
                out.append(unescapeXmlEntitiesOnly(s.substring(pos)));
                break;
            }
            if (cdataStart > pos) {
                out.append(unescapeXmlEntitiesOnly(s.substring(pos, cdataStart)));
            }
            int cdataEnd = s.indexOf("]]>", cdataStart + 9);
            if (cdataEnd < 0) {
                out.append(s, cdataStart + 9, len);
                break;
            }
            // CDATA content is strictly verbatim (never unescape &amp; / &lt; inside CDATA)
            out.append(s, cdataStart + 9, cdataEnd);
            pos = cdataEnd + 3;
        }
        return out.toString();
    }

    private static String unescapeXmlEntitiesOnly(String s) {
        if (s == null || s.isEmpty() || s.indexOf('&') < 0) return s == null ? "" : s;
        StringBuilder sb = new StringBuilder(s.length());
        int len = s.length();
        for (int i = 0; i < len; i++) {
            char ch = s.charAt(i);
            if (ch == '&') {
                int semi = s.indexOf(';', i + 1);
                if (semi > i && semi - i <= 10) {
                    String ent = s.substring(i + 1, semi);
                    if ("amp".equals(ent)) {
                        sb.append('&');
                        i = semi;
                        continue;
                    } else if ("lt".equals(ent)) {
                        sb.append('<');
                        i = semi;
                        continue;
                    } else if ("gt".equals(ent)) {
                        sb.append('>');
                        i = semi;
                        continue;
                    } else if ("quot".equals(ent)) {
                        sb.append('"');
                        i = semi;
                        continue;
                    } else if ("apos".equals(ent)) {
                        sb.append('\'');
                        i = semi;
                        continue;
                    } else if (ent.startsWith("#")) {
                        try {
                            int cp =
                                    (ent.length() > 1
                                                    && (ent.charAt(1) == 'x'
                                                            || ent.charAt(1) == 'X'))
                                            ? Integer.parseInt(ent.substring(2), 16)
                                            : Integer.parseInt(ent.substring(1));
                            if (Character.isValidCodePoint(cp)) {
                                sb.appendCodePoint(cp);
                                i = semi;
                                continue;
                            }
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
            }
            sb.append(ch);
        }
        return sb.toString();
    }
}
