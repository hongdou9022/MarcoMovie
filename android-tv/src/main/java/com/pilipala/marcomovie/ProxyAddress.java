package com.pilipala.marcomovie;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.IDN;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Pure URL routing and request validation for the reserved source proxy endpoint. */
final class ProxyAddress {
    static volatile int port = 9978;
    static volatile String token = "";

    static String base() {
        return "http://127.0.0.1:" + port;
    }

    /** Recognize only the source endpoint that rewrite() can route to this listener. */
    static boolean isSourceProxy(String address) {
        return isListenerAddress(rewrite(address));
    }

    /**
     * Recognizes ONLY this app's active in-process local media/HLS proxy endpoints (matching the
     * actual bound loopback listener port and exact parsed route path), never external URLs that
     * merely contain "/kcache/" or "/hls?sid=" in their path or query parameters.
     */
    static boolean isInProcessMediaProxy(String address) {
        return isInProcessMediaProxy(address, port);
    }

    static boolean isInProcessMediaProxy(String address, int activePort) {
        if (address == null || address.trim().isEmpty() || activePort <= 0) return false;
        try {
            URI uri = new URI(address.trim());
            if (!"http".equalsIgnoreCase(uri.getScheme())) return false;
            if (!isLoopbackHost(uri.getHost())) return false;
            if (uri.getPort() != activePort) return false;
            String path = uri.getPath();
            if (path == null || path.isEmpty()) return false;
            if (path.startsWith("/kcache/") && path.length() > "/kcache/".length()) {
                return true;
            }
            if ("/hls".equals(path) || "/hls.m3u8".equals(path)) {
                String rawQuery = uri.getRawQuery();
                if (rawQuery != null && !rawQuery.isEmpty()) {
                    for (String pair : rawQuery.split("&")) {
                        int eq = pair.indexOf('=');
                        if (eq > 0
                                && "sid".equals(pair.substring(0, eq))
                                && eq + 1 < pair.length()) {
                            return true;
                        }
                    }
                }
            }
            return false;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean isListenerAddress(String address) {
        try {
            URI uri = new URI(address);
            return "http".equalsIgnoreCase(uri.getScheme())
                    && isLoopbackHost(uri.getHost())
                    && uri.getPort() == port
                    && "/proxy".equals(uri.getPath());
        } catch (Exception ignored) {
            return false;
        }
    }

    /** A source's Origin/Host are upstream metadata, not the local HTTP authority. */
    static Map<String, String> requestHeaders(String address, Map<String, String> original) {
        Map<String, String> out = new LinkedHashMap<>(original);
        if (!isListenerAddress(address) || token.isEmpty()) return out;
        try {
            String query = new URI(address).getRawQuery();
            int matches = 0;
            if (query != null)
                for (String pair : query.split("&")) {
                    String[] parts = pair.split("=", 2);
                    if ("_mm_token".equalsIgnoreCase(URLDecoder.decode(parts[0], "UTF-8"))) {
                        if (parts.length != 2
                                || !token.equals(URLDecoder.decode(parts[1], "UTF-8"))) return out;
                        matches++;
                    }
                }
            if (matches != 1) return out;
        } catch (Exception ignored) {
            return out;
        }
        String origin = null, host = null;
        for (java.util.Iterator<Map.Entry<String, String>> it = out.entrySet().iterator();
                it.hasNext(); ) {
            Map.Entry<String, String> header = it.next();
            String name = header.getKey();
            if ("Origin".equalsIgnoreCase(name)) {
                origin = header.getValue();
                it.remove();
            } else if ("Host".equalsIgnoreCase(name)) {
                host = header.getValue();
                it.remove();
            } else if ("X-Movie-Origin".equalsIgnoreCase(name)
                    || "X-Movie-Host".equalsIgnoreCase(name)) it.remove();
        }
        if (origin != null && !origin.isEmpty()) out.put("X-Movie-Origin", origin);
        if (host != null && !host.isEmpty()) out.put("X-Movie-Host", host);
        return out;
    }

    static String rewrite(String value) {
        return rewrite(value, port, token);
    }

    static String rewrite(String value, int port) {
        return rewrite(value, port, "");
    }

    static String rewrite(String value, int port, String sessionToken) {
        if (value == null || port < 1 || port > 65535) return value;
        try {
            String trimmed = value.trim();
            if (trimmed.regionMatches(true, 0, "proxy://", 0, 8)) {
                String rest = trimmed.substring(8);
                while (rest.startsWith("/") || rest.startsWith("?")) rest = rest.substring(1);
                trimmed = "http://127.0.0.1:9978/proxy" + (rest.isEmpty() ? "" : "?" + rest);
            }
            String candidate =
                    trimmed.replace("http://127.0.0.1:-1/", "http://127.0.0.1:9978/")
                            .replace("http://localhost:-1/", "http://localhost:9978/")
                            .replace("http://127.0.0.1:0/", "http://127.0.0.1:9978/")
                            .replace("http://localhost:0/", "http://localhost:9978/");
            URI uri = new URI(sanitizePathAndQuery(candidate));
            String host = uri.getHost();
            int original = uri.getPort();
            boolean validPort =
                    original == port || original == 0 || (original >= 9978 && original <= 9999);
            if (!"http".equalsIgnoreCase(uri.getScheme())
                    || !isLoopbackHost(host)
                    || !"/proxy".equals(uri.getPath())
                    || !validPort) return value;
            String query = uri.getRawQuery();
            if (sessionToken != null
                    && !sessionToken.isEmpty()
                    && (query == null || !query.contains("_mm_token="))) {
                query =
                        (query == null || query.isEmpty() ? "" : query + "&")
                                + "_mm_token="
                                + sessionToken;
            }
            return "http://127.0.0.1:"
                    + port
                    + uri.getRawPath()
                    + (query == null ? "" : "?" + query)
                    + (uri.getRawFragment() == null ? "" : "#" + uri.getRawFragment());
        } catch (Exception ignored) {
            return value;
        }
    }

    static String sanitizePathAndQuery(String url) {
        if (url == null) return "";
        int schemeEnd = url.indexOf("://");
        if (schemeEnd < 0) return url;
        int pathStart = url.indexOf('/', schemeEnd + 3);
        if (pathStart < 0) return url;
        String prefix = url.substring(0, pathStart);
        String tail =
                url.substring(pathStart)
                        .replace("[", "%5B")
                        .replace("]", "%5D")
                        .replace("|", "%7C")
                        .replace("{", "%7B")
                        .replace("}", "%7D")
                        .replace("\"", "%22")
                        .replace("<", "%3C")
                        .replace(">", "%3E")
                        .replace("\\", "%5C")
                        .replace("^", "%5E")
                        .replace("`", "%60")
                        .replace(" ", "%20");
        return prefix + tail;
    }

    static String normalizeMediaHttpUrl(String rawUrl) {
        if (rawUrl == null) return "";
        String trimmed = rawUrl.trim();
        if (trimmed.isEmpty()) return "";
        if (trimmed.startsWith("//")) {
            trimmed = "https:" + trimmed;
        }
        int schemeEnd = trimmed.indexOf("://");
        if (schemeEnd <= 0) return trimmed;
        String scheme = trimmed.substring(0, schemeEnd).toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) return trimmed;

        int afterScheme = schemeEnd + 3;
        int authorityEnd = trimmed.length();
        for (int i = afterScheme; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                authorityEnd = i;
                break;
            }
        }
        String authority = trimmed.substring(afterScheme, authorityEnd);
        String tail = trimmed.substring(authorityEnd);

        int at = authority.lastIndexOf('@');
        String userInfoPart = at >= 0 ? authority.substring(0, at + 1) : "";
        String hostPort = at >= 0 ? authority.substring(at + 1) : authority;
        String host;
        String portPart = "";
        if (hostPort.startsWith("[")) {
            int close = hostPort.indexOf(']');
            if (close >= 0) {
                host = hostPort.substring(0, close + 1);
                portPart = hostPort.substring(close + 1);
            } else {
                host = hostPort;
            }
        } else {
            int colon = hostPort.indexOf(':');
            if (colon >= 0) {
                host = hostPort.substring(0, colon);
                portPart = hostPort.substring(colon);
            } else {
                host = hostPort;
            }
        }
        if (!host.isEmpty() && !host.startsWith("[")) {
            try {
                host = IDN.toASCII(host);
            } catch (IllegalArgumentException ignored) {
            }
        }

        StringBuilder out = new StringBuilder(trimmed.length() + 16);
        out.append(scheme).append("://").append(userInfoPart).append(host).append(portPart);
        for (int i = 0; i < tail.length(); ) {
            char c = tail.charAt(i);
            if (c == '%'
                    && i + 2 < tail.length()
                    && Character.digit(tail.charAt(i + 1), 16) >= 0
                    && Character.digit(tail.charAt(i + 2), 16) >= 0) {
                out.append(tail, i, i + 3);
                i += 3;
                continue;
            }
            int cp = tail.codePointAt(i);
            int count = Character.charCount(cp);
            if (cp > 0x7F || cp == '%' || isUnsafeMediaUrlChar(cp)) {
                byte[] utf8 = tail.substring(i, i + count).getBytes(StandardCharsets.UTF_8);
                for (byte b : utf8) {
                    int v = b & 0xFF;
                    out.append('%');
                    out.append(Character.toUpperCase(Character.forDigit((v >>> 4) & 0xF, 16)));
                    out.append(Character.toUpperCase(Character.forDigit(v & 0xF, 16)));
                }
            } else {
                out.append(c);
            }
            i += count;
        }
        return out.toString();
    }

    private static boolean isUnsafeMediaUrlChar(int cp) {
        return cp <= 0x20
                || cp == 0x7F
                || cp == '['
                || cp == ']'
                || cp == '{'
                || cp == '}'
                || cp == '|'
                || cp == '"'
                || cp == '<'
                || cp == '>'
                || cp == '\\'
                || cp == '^'
                || cp == '`';
    }

    static Map<String, String> sanitizeLoopbackHeaders(
            String host, Map<String, String> sourceHeaders) {
        Map<String, String> out =
                sourceHeaders == null
                        ? new LinkedHashMap<String, String>()
                        : new LinkedHashMap<String, String>(sourceHeaders);
        if (isLoopbackHost(host)) {
            String capturedOrigin = null;
            String capturedHost = null;
            for (java.util.Iterator<Map.Entry<String, String>> it = out.entrySet().iterator();
                    it.hasNext(); ) {
                Map.Entry<String, String> e = it.next();
                String k = e.getKey();
                if ("Origin".equalsIgnoreCase(k)) {
                    String v = e.getValue();
                    it.remove();
                    if (capturedOrigin == null && v != null && !v.isEmpty()) capturedOrigin = v;
                } else if ("Host".equalsIgnoreCase(k)) {
                    String v = e.getValue();
                    it.remove();
                    if (capturedHost == null && v != null && !v.isEmpty()) capturedHost = v;
                }
            }
            if (capturedOrigin != null) out.put("X-Movie-Origin", capturedOrigin);
            if (capturedHost != null) out.put("X-Movie-Host", capturedHost);
        }
        return out;
    }

    static boolean isLoopbackHost(String host) {
        if (host == null || host.isEmpty()) return false;
        String bare = host.trim();
        if ("::1".equals(bare)) return true;
        if (bare.startsWith("[")) {
            int close = bare.indexOf(']');
            if (close < 0) return false;
            bare = bare.substring(0, close + 1);
        } else {
            int colon = bare.indexOf(':');
            if (colon >= 0) bare = bare.substring(0, colon);
        }
        return "127.0.0.1".equals(bare)
                || "localhost".equalsIgnoreCase(bare)
                || "[::1]".equals(bare);
    }

    static boolean shouldRetryDirectAfterStatus(int status) {
        return status == 502 || status == 503 || status == 504;
    }

    static boolean hasActiveHttpProxy(URL url) {
        if (url == null || isLoopbackHost(url.getHost())) return false;
        try {
            ProxySelector selector = ProxySelector.getDefault();
            if (selector == null) return false;
            List<Proxy> proxies = selector.select(url.toURI());
            if (proxies == null) return false;
            for (Proxy p : proxies) {
                if (p != null && p.type() != Proxy.Type.DIRECT) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    static HttpURLConnection openHttpConnection(URL url) throws IOException {
        return openHttpConnection(url, false);
    }

    static HttpURLConnection openHttpConnection(URL url, boolean forceDirect) throws IOException {
        if (forceDirect || isLoopbackHost(url.getHost())) {
            return (HttpURLConnection) url.openConnection(Proxy.NO_PROXY);
        }
        return (HttpURLConnection) url.openConnection();
    }

    static synchronized void ensureLoopbackDirectProxySelector() {
        ProxySelector current = ProxySelector.getDefault();
        if (current instanceof LoopbackDirectProxySelector) return;
        ProxySelector.setDefault(new LoopbackDirectProxySelector(current));
    }

    private static final class LoopbackDirectProxySelector extends ProxySelector {
        private final ProxySelector delegate;

        LoopbackDirectProxySelector(ProxySelector delegate) {
            this.delegate = delegate;
        }

        @Override
        public List<Proxy> select(URI uri) {
            if (uri != null && isLoopbackHost(uri.getHost())) {
                return Collections.singletonList(Proxy.NO_PROXY);
            }
            if (delegate != null) {
                List<Proxy> selected = delegate.select(uri);
                if (selected != null && !selected.isEmpty()) return selected;
            }
            return Collections.singletonList(Proxy.NO_PROXY);
        }

        @Override
        public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
            if (delegate != null && (uri == null || !isLoopbackHost(uri.getHost()))) {
                delegate.connectFailed(uri, sa, ioe);
            }
        }
    }

    /**
     * Rejects DNS-rebinding Host headers, cross-origin browser requests, and mismatched session
     * tokens.
     */
    static boolean isAllowedRequest(
            String hostHeader,
            String originHeader,
            String secFetchSite,
            String requestToken,
            String expectedToken,
            boolean requireToken) {
        if (hostHeader != null && !hostHeader.isEmpty() && !isLoopbackHost(hostHeader))
            return false;
        if (originHeader != null && !originHeader.isEmpty()) return false;
        if (secFetchSite != null
                && !secFetchSite.isEmpty()
                && !"none".equalsIgnoreCase(secFetchSite.trim())
                && !"same-origin".equalsIgnoreCase(secFetchSite.trim())) return false;
        if (expectedToken != null && !expectedToken.isEmpty()) {
            if (requireToken) return expectedToken.equals(requestToken);
            if (requestToken != null && !requestToken.isEmpty())
                return expectedToken.equals(requestToken);
        }
        return true;
    }
}
