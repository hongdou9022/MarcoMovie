package com.pilipala.marcomovie;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Ephemeral, single-bind, short-lived LAN HTTP server for TV Emby phone-QR complete configuration.
 *
 * <p>Security invariants:
 * <ul>
 *   <li>QR URL carries ONLY {@code http://<lan-ip>:<port>/emby/<pairToken>} — never passwords,
 *       usernames, tokens, or server URLs.
 *   <li>The pairing URL binds at most ONCE: the first GET issues an in-page {@code sessionNonce}
 *       for that phone browser; a second GET on the same pairing URL is rejected with HTTP 410.
 *   <li>While bound, failed connection attempts keep the session alive so the phone page retains
 *       all filled fields and can edit &amp; resubmit in place without re-scanning.
 *   <li>On successful verification &amp; save, cancel, expiry, or close, the session is permanently
 *       consumed/invalidated and duplicate or late submissions are rejected.
 *   <li>Never logs passwords, access tokens, or raw POST bodies.
 * </ul>
 */
final class TvEmbyConnectServer implements Closeable {
    static final long DEFAULT_TTL_MS = 5L * 60L * 1000L;
    private static final int MAX_BODY = 16 * 1024;

    static final class FormSubmission {
        final String displayName;
        final boolean useHttps;
        final String host;
        final String port;
        final String path;
        final String username;
        final String password;
        final String userAgent;

        FormSubmission(
                String displayName,
                boolean useHttps,
                String host,
                String port,
                String path,
                String username,
                String password) {
            this(displayName, useHttps, host, port, path, username, password, "");
        }

        FormSubmission(
                String displayName,
                boolean useHttps,
                String host,
                String port,
                String path,
                String username,
                String password,
                String userAgent) {
            this.displayName = displayName == null ? "" : displayName.trim();
            this.useHttps = useHttps;
            this.host = host == null ? "" : host.trim();
            this.port = port == null ? "" : port.trim();
            this.path = path == null ? "" : path.trim();
            this.username = username == null ? "" : username.trim();
            this.password = password == null ? "" : password;
            this.userAgent = EmbyEngine.sanitizeEmbyUserAgent(userAgent);
        }
    }

    static final class Prefill {
        final boolean reconnectMode;
        final String displayName;
        final boolean useHttps;
        final String host;
        final String port;
        final String path;
        final String username;
        final String userAgent;

        Prefill(
                boolean reconnectMode,
                String displayName,
                boolean useHttps,
                String host,
                String port,
                String path,
                String username) {
            this(reconnectMode, displayName, useHttps, host, port, path, username, "");
        }

        Prefill(
                boolean reconnectMode,
                String displayName,
                boolean useHttps,
                String host,
                String port,
                String path,
                String username,
                String userAgent) {
            this.reconnectMode = reconnectMode;
            this.displayName = displayName == null ? "" : displayName.trim();
            this.useHttps = useHttps;
            this.host = host == null ? "" : host.trim();
            this.port = port == null ? "" : port.trim();
            this.path = path == null ? "" : path.trim();
            this.username = username == null ? "" : username.trim();
            this.userAgent = EmbyEngine.sanitizeEmbyUserAgent(userAgent);
        }

        static Prefill empty() {
            return new Prefill(false, "", false, "", "", "", "");
        }

        /**
         * Extracts non-secret server/account prefill from an existing site and optional saved
         * {@code emby.accounts} session JSON. Never reads or exposes passwords or tokens.
         */
        static Prefill fromExisting(String siteName, String sessionJsonRaw) {
            String cleanName = siteName == null ? "" : siteName.trim();
            boolean https = false;
            String host = "";
            String port = "";
            String path = "";
            String username = "";
            String userAgent = "";
            if (sessionJsonRaw != null && !sessionJsonRaw.trim().isEmpty()) {
                try {
                    JSONObject obj = new JSONObject(sessionJsonRaw);
                    String base = obj.optString("base", "").trim();
                    boolean bareRoot = obj.optBoolean("bareRoot", false);
                    if (!base.isEmpty()) {
                        ParsedAddress parsed = parseServerInput(base, false);
                        if (parsed != null) {
                            https = parsed.useHttps;
                            host = parsed.host;
                            port = parsed.port;
                            path = parsed.path;
                            if (!bareRoot) {
                                if ("emby".equalsIgnoreCase(path)) {
                                    path = "";
                                } else if (path.toLowerCase(Locale.ROOT).endsWith("/emby")) {
                                    path = path.substring(0, path.length() - 5);
                                }
                            }
                        }
                    }
                    username = obj.optString("username", "").trim();
                    userAgent = EmbyEngine.sanitizeEmbyUserAgent(obj.optString("userAgent", ""));
                } catch (Throwable ignored) {
                }
            }
            if (username.isEmpty() && cleanName.startsWith("Emby · ")) {
                username = cleanName.substring("Emby · ".length()).trim();
            }
            return new Prefill(true, cleanName, https, host, port, path, username, userAgent);
        }
    }

    static final class ParsedAddress {
        final boolean useHttps;
        final String host;
        final String port;
        final String path;

        ParsedAddress(boolean useHttps, String host, String port, String path) {
            this.useHttps = useHttps;
            this.host = host;
            this.port = port;
            this.path = path;
        }
    }

    /**
     * Parses a pasted full server URL (e.g. {@code https://emby.example.invalid:8920/media/web/index.html})
     * into explicit protocol, host, port, and optional base path fields. Returns {@code null} when
     * the text is a plain hostname/IP without a scheme so user toggle choices are preserved.
     */
    static ParsedAddress parseServerInput(String rawInput, boolean currentHttps) {
        if (rawInput == null) return null;
        String cleaned =
                rawInput.replaceAll("[\\u200B-\\u200D\\uFEFF]", "")
                        .replace('\uFF1A', ':')
                        .replace('\uFF0F', '/')
                        .trim();
        if (cleaned.isEmpty()) return null;
        boolean hasScheme = cleaned.matches("^[a-zA-Z][a-zA-Z0-9+.-]*://.*");
        if (!hasScheme) {
            // Also detect host:port or host/path paste without scheme when port or path is present.
            if (!cleaned.contains("/") && cleaned.indexOf(':') < 0) return null;
            // Avoid misinterpreting bare IPv6 literal without brackets
            if (cleaned.indexOf(':') != cleaned.lastIndexOf(':') && !cleaned.startsWith("[")) {
                return null;
            }
        }
        String candidate =
                hasScheme ? cleaned : ((currentHttps ? "https://" : "http://") + cleaned);
        try {
            URL u = new URL(candidate);
            String proto = u.getProtocol().toLowerCase(Locale.ROOT);
            if (!"http".equals(proto) && !"https".equals(proto)) return null;
            String host = u.getHost();
            if (host == null || host.trim().isEmpty()) return null;
            boolean https = hasScheme ? "https".equals(proto) : currentHttps;
            int p = u.getPort();
            String portStr = p > 0 ? String.valueOf(p) : "";
            String pathStr = u.getPath() == null ? "" : u.getPath().trim();
            String lowerPath = pathStr.toLowerCase(Locale.ROOT);
            int webIdx = lowerPath.indexOf("/web/");
            if (webIdx >= 0) {
                pathStr = pathStr.substring(0, webIdx);
            } else if (lowerPath.endsWith("/web")) {
                pathStr = pathStr.substring(0, pathStr.length() - 4);
            }
            pathStr = pathStr.replaceAll("^/+", "").replaceAll("/+$", "");
            return new ParsedAddress(https, host, portStr, pathStr);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static final class ConnectResult {
        final boolean ok;
        final String message;
        final String savedName;

        private ConnectResult(boolean ok, String message, String savedName) {
            this.ok = ok;
            this.message = message == null ? "" : message;
            this.savedName = savedName == null ? "" : savedName;
        }

        static ConnectResult success(String savedName, String message) {
            return new ConnectResult(true, message, savedName);
        }

        static ConnectResult failure(String message) {
            return new ConnectResult(false, message, "");
        }
    }

    interface Delegate {
        void onPhonePaired();

        void onVerificationStarted(FormSubmission safePreview);

        ConnectResult verifyAndSave(FormSubmission submission);
    }

    static String sanitizeSecret(String message, String password, String token) {
        String out = message == null ? "" : message;
        if (password != null && !password.isEmpty() && out.contains(password)) {
            out = out.replace(password, "***");
        }
        if (token != null && token.length() >= 6 && out.contains(token)) {
            out = out.replace(token, "***");
        }
        return out;
    }

    private final String host;
    private final String pairToken;
    private final String sessionNonce;
    private final long expiresAtNanos;
    private final Prefill prefill;
    private final Delegate delegate;
    private final ServerSocket server;
    private final int port;
    private final ExecutorService workers =
            Executors.newCachedThreadPool(
                    r -> {
                        Thread t = new Thread(r, "tv-emby-connect-worker");
                        t.setDaemon(true);
                        return t;
                    });
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicBoolean bound = new AtomicBoolean(false);
    private final AtomicBoolean inFlight = new AtomicBoolean(false);
    private final AtomicBoolean consumed = new AtomicBoolean(false);

    TvEmbyConnectServer(String lanHost, Prefill prefill, Delegate delegate) throws IOException {
        this(lanHost, prefill, delegate, DEFAULT_TTL_MS);
    }

    TvEmbyConnectServer(String lanHost, Prefill prefill, Delegate delegate, long ttlMs)
            throws IOException {
        this.host = (lanHost == null || lanHost.trim().isEmpty()) ? "127.0.0.1" : lanHost.trim();
        this.prefill = prefill == null ? Prefill.empty() : prefill;
        this.delegate = delegate;
        this.pairToken = randomHex(16);
        this.sessionNonce = randomHex(16);
        long safeTtl = Math.max(100L, ttlMs);
        this.expiresAtNanos = System.nanoTime() + safeTtl * 1_000_000L;
        this.server = new ServerSocket();
        this.server.setReuseAddress(true);
        this.server.bind(new InetSocketAddress(0));
        this.port = this.server.getLocalPort();

        Thread accept =
                new Thread(
                        () -> {
                            while (!closed.get()) {
                                try {
                                    final Socket client = server.accept();
                                    workers.execute(() -> handle(client));
                                } catch (IOException ignored) {
                                    if (closed.get()) break;
                                }
                            }
                        },
                        "tv-emby-connect");
        accept.setDaemon(true);
        accept.start();
    }

    private static String randomHex(int bytes) {
        byte[] raw = new byte[bytes];
        new SecureRandom().nextBytes(raw);
        StringBuilder sb = new StringBuilder(bytes * 2);
        for (byte b : raw) sb.append(String.format(Locale.US, "%02x", b & 0xff));
        return sb.toString();
    }

    String url() {
        return "http://" + host + ":" + port + "/emby/" + pairToken;
    }

    int port() {
        return port;
    }

    String basePath() {
        return "/emby/" + pairToken;
    }

    boolean isBound() {
        return bound.get();
    }

    boolean isConsumed() {
        return consumed.get();
    }

    boolean isExpired() {
        return System.nanoTime() > expiresAtNanos;
    }

    boolean isClosed() {
        return closed.get();
    }

    private void handle(Socket client) {
        try (Socket s = client) {
            s.setSoTimeout(30_000);
            if (!ConfigTransferServer.isAllowedLanPeer(s.getInetAddress())) {
                writeJson(s.getOutputStream(), 403, "{\"ok\":false,\"error\":\"仅允许同一局域网设备访问\"}");
                return;
            }
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            String requestLine = ConfigTransferServer.line(in, 2048);
            if (requestLine == null || requestLine.isEmpty()) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                writeJson(out, 400, "{\"ok\":false,\"error\":\"请求格式无效\"}");
                return;
            }
            String method = parts[0].trim();
            String rawPath = parts[1].trim();
            // Reject credentials passed in query strings defensively
            int q = rawPath.indexOf('?');
            String path = q >= 0 ? rawPath.substring(0, q) : rawPath;

            Map<String, String> headers = new HashMap<>();
            for (int i = 0; i < 64; i++) {
                String h = ConfigTransferServer.line(in, 4096);
                if (h == null || h.isEmpty()) break;
                int colon = h.indexOf(':');
                if (colon > 0) {
                    headers.put(
                            h.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                            h.substring(colon + 1).trim());
                }
            }

            if (closed.get() || consumed.get()) {
                writeJson(out, 410, "{\"ok\":false,\"error\":\"配对会话已完成或已关闭\"}");
                return;
            }
            if (isExpired()) {
                writeJson(out, 410, "{\"ok\":false,\"error\":\"二维码已过期，请在电视端点击刷新二维码\"}");
                return;
            }

            String expectedHost = host + ":" + port;
            String reqHost = headers.get("host");
            if (reqHost != null
                    && !reqHost.equalsIgnoreCase(expectedHost)
                    && !reqHost.equalsIgnoreCase("127.0.0.1:" + port)
                    && !reqHost.equalsIgnoreCase("localhost:" + port)) {
                writeJson(out, 403, "{\"ok\":false,\"error\":\"非法访问主机\"}");
                return;
            }

            String base = basePath();
            if ("GET".equals(method) && (base.equals(path) || (base + "/").equals(path))) {
                if (!bound.compareAndSet(false, true)) {
                    writeHtml(
                            out,
                            410,
                            buildErrorHtml(
                                    "配对二维码已被使用", "此一次性配对码已绑定到另一部手机或标签页。如需重新配置，请在电视端点击「刷新二维码」。"));
                    return;
                }
                if (delegate != null) {
                    try {
                        delegate.onPhonePaired();
                    } catch (Throwable ignored) {
                    }
                }
                writeHtml(out, 200, buildFormHtml(base, sessionNonce, prefill));
                return;
            }

            if ("POST".equals(method) && (base + "/api/connect").equals(path)) {
                if (!bound.get()) {
                    writeJson(out, 403, "{\"ok\":false,\"error\":\"配对会话尚未建立，请重新扫码\"}");
                    return;
                }
                String nonceHeader = headers.get("x-emby-session");
                if (nonceHeader == null || !constantTimeEquals(sessionNonce, nonceHeader)) {
                    writeJson(out, 403, "{\"ok\":false,\"error\":\"会话校验失败，请刷新电视二维码重扫\"}");
                    return;
                }
                String secFetch = headers.get("sec-fetch-site");
                if (secFetch != null
                        && !"same-origin".equalsIgnoreCase(secFetch)
                        && !"none".equalsIgnoreCase(secFetch)) {
                    writeJson(out, 403, "{\"ok\":false,\"error\":\"拒绝跨站请求\"}");
                    return;
                }
                String origin = headers.get("origin");
                if (origin != null
                        && !origin.equalsIgnoreCase("http://" + expectedHost)
                        && !origin.equalsIgnoreCase("http://127.0.0.1:" + port)
                        && !origin.equalsIgnoreCase("http://localhost:" + port)) {
                    writeJson(out, 403, "{\"ok\":false,\"error\":\"请求来源不匹配\"}");
                    return;
                }
                if (headers.containsKey("transfer-encoding")) {
                    writeJson(out, 400, "{\"ok\":false,\"error\":\"不支持分块传输\"}");
                    return;
                }
                int len = 0;
                try {
                    String cl = headers.get("content-length");
                    if (cl != null) len = Integer.parseInt(cl.trim());
                } catch (NumberFormatException ignored) {
                    writeJson(out, 400, "{\"ok\":false,\"error\":\"请求长度无效\"}");
                    return;
                }
                if (len <= 0 || len > MAX_BODY) {
                    writeJson(out, 413, "{\"ok\":false,\"error\":\"请求体超出限制\"}");
                    return;
                }
                String rawBody = readExact(in, len);
                JSONObject req;
                try {
                    req = new JSONObject(rawBody);
                } catch (Exception badJson) {
                    writeJson(out, 400, "{\"ok\":false,\"error\":\"提交数据格式无效\"}");
                    return;
                }

                if (!inFlight.compareAndSet(false, true)) {
                    writeJson(out, 409, "{\"ok\":false,\"error\":\"正在验证连接中，请勿重复提交\"}");
                    return;
                }
                try {
                    if (closed.get() || consumed.get()) {
                        writeJson(out, 410, "{\"ok\":false,\"error\":\"配对会话已完成或已关闭\"}");
                        return;
                    }
                    if (isExpired()) {
                        writeJson(out, 410, "{\"ok\":false,\"error\":\"二维码已过期，请在电视端刷新重试\"}");
                        return;
                    }
                    String displayName = req.optString("displayName", "");
                    boolean useHttps = req.optBoolean("useHttps", false);
                    String srvHost = req.optString("host", "");
                    String srvPort = req.optString("port", "");
                    String srvPath = req.optString("path", "");
                    String username = req.optString("username", "");
                    String password = req.optString("password", "");
                    String userAgent = req.optString("userAgent", "");
                    FormSubmission sub =
                            new FormSubmission(
                                    displayName,
                                    useHttps,
                                    srvHost,
                                    srvPort,
                                    srvPath,
                                    username,
                                    password,
                                    userAgent);
                    if (delegate != null) {
                        try {
                            // Never pass password to preview notifications
                            delegate.onVerificationStarted(
                                    new FormSubmission(
                                            sub.displayName,
                                            sub.useHttps,
                                            sub.host,
                                            sub.port,
                                            sub.path,
                                            sub.username,
                                            "",
                                            sub.userAgent));
                        } catch (Throwable ignored) {
                        }
                    }
                    ConnectResult result =
                            delegate != null
                                    ? delegate.verifyAndSave(sub)
                                    : ConnectResult.failure("电视配置服务未就绪");
                    if (result != null && result.ok) {
                        consumed.set(true);
                        JSONObject resp = new JSONObject();
                        try {
                            resp.put("ok", true)
                                    .put("name", result.savedName)
                                    .put(
                                            "message",
                                            result.message.isEmpty()
                                                    ? "已连接并保存到电视"
                                                    : result.message);
                        } catch (Exception ignored) {
                        }
                        writeJson(out, 200, resp.toString());
                    } else {
                        String errMsg =
                                sanitizeSecret(
                                        result == null || result.message.isEmpty()
                                                ? "连接 Emby 服务器失败，请检查配置后重试"
                                                : result.message,
                                        sub.password,
                                        "");
                        JSONObject resp = new JSONObject();
                        try {
                            resp.put("ok", false).put("error", errMsg);
                        } catch (Exception ignored) {
                        }
                        writeJson(out, 200, resp.toString());
                    }
                } finally {
                    inFlight.set(false);
                }
                return;
            }

            writeJson(out, 404, "{\"ok\":false,\"error\":\"无效的配对地址\"}");
        } catch (Throwable ignored) {
        }
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null || a.length() != b.length()) return false;
        int diff = 0;
        for (int i = 0; i < a.length(); i++) {
            diff |= a.charAt(i) ^ b.charAt(i);
        }
        return diff == 0;
    }

    private static String readExact(InputStream in, int length) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(length);
        byte[] buf = new byte[Math.min(4096, length)];
        int remaining = length;
        while (remaining > 0) {
            int n = in.read(buf, 0, Math.min(buf.length, remaining));
            if (n < 0) break;
            out.write(buf, 0, n);
            remaining -= n;
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String statusText(int code) {
        switch (code) {
            case 200:
                return "OK";
            case 400:
                return "Bad Request";
            case 403:
                return "Forbidden";
            case 404:
                return "Not Found";
            case 409:
                return "Conflict";
            case 410:
                return "Gone";
            case 413:
                return "Payload Too Large";
            default:
                return "Error";
        }
    }

    private static void writeHtml(OutputStream out, int code, String html) throws IOException {
        byte[] data = html.getBytes(StandardCharsets.UTF_8);
        String head =
                "HTTP/1.1 "
                        + code
                        + " "
                        + statusText(code)
                        + "\r\n"
                        + "Content-Type: text/html; charset=utf-8\r\n"
                        + "Cache-Control: no-store, no-cache, must-revalidate\r\n"
                        + "Pragma: no-cache\r\n"
                        + "X-Content-Type-Options: nosniff\r\n"
                        + "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'; form-action 'self'; frame-ancestors 'none'\r\n"
                        + "Content-Length: "
                        + data.length
                        + "\r\n"
                        + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(data);
        out.flush();
    }

    private static void writeJson(OutputStream out, int code, String json) throws IOException {
        byte[] data = json.getBytes(StandardCharsets.UTF_8);
        String head =
                "HTTP/1.1 "
                        + code
                        + " "
                        + statusText(code)
                        + "\r\n"
                        + "Content-Type: application/json; charset=utf-8\r\n"
                        + "Cache-Control: no-store, no-cache, must-revalidate\r\n"
                        + "Pragma: no-cache\r\n"
                        + "X-Content-Type-Options: nosniff\r\n"
                        + "Content-Length: "
                        + data.length
                        + "\r\n"
                        + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(data);
        out.flush();
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        try {
            server.close();
        } catch (IOException ignored) {
        }
        workers.shutdownNow();
    }

    private static String escHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    private static String escJs(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "")
                .replace("<", "\\u003c");
    }

    private static String buildErrorHtml(String title, String detail) {
        return "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>"
                + escHtml(title)
                + "</title>"
                + "<style>body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;"
                + "background:#0e1118;color:#f5f5f7;font-family:-apple-system,BlinkMacSystemFont,sans-serif;padding:24px;}"
                + ".card{max-width:420px;width:100%;background:#1a1f2b;border:1px solid rgba(255,255,255,.12);"
                + "border-radius:18px;padding:24px;text-align:center;}h1{font-size:20px;margin:0 0 12px;}"
                + "p{font-size:14px;line-height:1.6;color:#b8c0d0;margin:0;}</style></head>"
                + "<body><div class=\"card\"><h1>"
                + escHtml(title)
                + "</h1><p>"
                + escHtml(detail)
                + "</p></div></body></html>";
    }

    private static String buildFormHtml(String base, String nonce, Prefill pre) {
        String title = pre.reconnectMode ? "重新连接 Emby 媒体库" : "连接 Emby 媒体库";
        String sub =
                pre.reconnectMode
                        ? "已自动带出原服务器非敏感配置，请核对并输入密码以重新连接。验证失败将保留已填内容可直接修正。"
                        : "一次填写全部服务器与账号信息，点击提交后电视自动验证并保存。支持直接粘贴完整服务器网址自动识别。";
        return "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,maximum-scale=1\">"
                + "<title>"
                + escHtml(title)
                + " · Marco Movie</title>"
                + "<style>"
                + "*{box-sizing:border-box}"
                + "body{margin:0;background:#0d1017;color:#f5f5f7;font-family:-apple-system,BlinkMacSystemFont,'PingFang SC',sans-serif;padding:20px 16px 36px;}"
                + ".wrap{max-width:480px;margin:0 auto;}"
                + ".card{background:#181d28;border:1px solid rgba(255,255,255,.12);border-radius:20px;padding:20px;box-shadow:0 16px 40px rgba(0,0,0,.35);}"
                + "h1{font-size:20px;margin:0 0 6px;font-weight:700;}"
                + ".sub{font-size:13px;line-height:1.55;color:#9da7ba;margin:0 0 16px;}"
                + ".sec{margin-bottom:13px;}"
                + "label{display:block;font-size:12.5px;color:#c7cfde;margin-bottom:6px;font-weight:600;}"
                + "input{width:100%;height:44px;border-radius:12px;border:1px solid rgba(255,255,255,.16);background:#232938;color:#fff;padding:0 13px;font-size:15px;outline:none;}"
                + "input:focus{border-color:#0a84ff;background:#283044;}"
                + ".seg{display:flex;gap:8px;}"
                + ".seg button{flex:1;height:40px;border-radius:12px;border:1px solid rgba(255,255,255,.16);background:#232938;color:#cfd6e6;font-size:14px;font-weight:700;cursor:pointer;}"
                + ".seg button.on{background:#0a84ff;border-color:#0a84ff;color:#fff;}"
                + ".row2{display:flex;gap:10px;}.row2>.sec{flex:1;}"
                + ".btn{width:100%;height:46px;border:0;border-radius:13px;background:#0a84ff;color:#fff;font-size:16px;font-weight:700;cursor:pointer;margin-top:6px;}"
                + ".btn:disabled{opacity:.55;cursor:not-allowed;}"
                + ".msg{display:none;border-radius:12px;padding:11px 13px;font-size:13.5px;line-height:1.5;margin:12px 0 4px;}"
                + ".msg.info{display:block;background:rgba(10,132,255,.16);border:1px solid rgba(10,132,255,.4);color:#b7dcff;}"
                + ".msg.err{display:block;background:rgba(255,69,58,.16);border:1px solid rgba(255,69,58,.45);color:#ffb3ae;}"
                + ".msg.ok{display:block;background:rgba(48,209,88,.18);border:1px solid rgba(48,209,88,.45);color:#aef5be;}"
                + ".hint{font-size:11.5px;color:#8590a6;margin-top:12px;line-height:1.5;}"
                + "</style></head><body><div class=\"wrap\"><div class=\"card\">"
                + "<h1>"
                + escHtml(title)
                + "</h1><p class=\"sub\">"
                + escHtml(sub)
                + "</p>"
                + "<form id=\"f\" autocomplete=\"off\">"
                + "<div class=\"sec\"><label>连接协议</label><div class=\"seg\">"
                + "<button type=\"button\" id=\"bHttp\">HTTP</button>"
                + "<button type=\"button\" id=\"bHttps\">HTTPS</button>"
                + "</div></div>"
                + "<div class=\"sec\"><label for=\"host\">服务器地址（域名、IP 或粘贴完整网址）</label>"
                + "<input id=\"host\" type=\"text\" inputmode=\"url\" autocapitalize=\"none\" autocorrect=\"off\" placeholder=\"如 nas.example 或局域网 IP\" value=\""
                + escHtml(pre.host)
                + "\"></div>"
                + "<div class=\"row2\">"
                + "<div class=\"sec\"><label for=\"port\">端口（选填）</label>"
                + "<input id=\"port\" type=\"text\" inputmode=\"numeric\" placeholder=\"8096\" value=\""
                + escHtml(pre.port)
                + "\"></div>"
                + "<div class=\"sec\"><label for=\"path\">路径前缀（选填）</label>"
                + "<input id=\"path\" type=\"text\" autocapitalize=\"none\" autocorrect=\"off\" placeholder=\"如 emby\" value=\""
                + escHtml(pre.path)
                + "\"></div></div>"
                + "<div class=\"sec\"><label for=\"user\">用户名</label>"
                + "<input id=\"user\" type=\"text\" autocapitalize=\"none\" autocorrect=\"off\" placeholder=\"Emby 用户名\" value=\""
                + escHtml(pre.username)
                + "\"></div>"
                + "<div class=\"sec\"><label for=\"pass\">密码（选填，仅局域网提交给电视验证）</label>"
                + "<input id=\"pass\" type=\"password\" placeholder=\"如服务器无密码可留空\"></div>"
                + "<div class=\"sec\"><label for=\"name\">媒体库显示名称（选填）</label>"
                + "<input id=\"name\" type=\"text\" placeholder=\"留空则自动使用 Emby · 用户名\" value=\""
                + escHtml(pre.displayName)
                + "\"></div>"
                + "<div class=\"sec\"><label for=\"ua\">客户端 User-Agent（选填，适配限制客户端白名单的公益/私服 Emby）</label>"
                + "<input id=\"ua\" type=\"text\" autocapitalize=\"none\" autocorrect=\"off\" placeholder=\"留空默认，或如 SenPlayer/5.6.0、Infuse-Direct/8.0\" value=\""
                + escHtml(pre.userAgent)
                + "\">"
                + "<div class=\"seg\" style=\"margin-top:6px;flex-wrap:wrap\">"
                + "<button type=\"button\" onclick=\"document.getElementById('ua').value=''\">默认</button>"
                + "<button type=\"button\" onclick=\"document.getElementById('ua').value='SenPlayer/5.6.0'\">SenPlayer</button>"
                + "<button type=\"button\" onclick=\"document.getElementById('ua').value='Infuse-Direct/8.0'\">Infuse</button>"
                + "<button type=\"button\" onclick=\"document.getElementById('ua').value='VidHub/1.7.10'\">VidHub</button>"
                + "<button type=\"button\" onclick=\"document.getElementById('ua').value='AfuseKt/2.5.0'\">AfuseKt</button>"
                + "</div></div>"
                + "<div id=\"msg\" class=\"msg\"></div>"
                + "<button id=\"submitBtn\" class=\"btn\" type=\"submit\">验证并保存到电视</button>"
                + "<div class=\"hint\">一次性安全配对会话：密码仅通过本地局域网 POST 发送给电视验证，不写入二维码、URL 或日志。连接失败时已填内容将保留，可直接修改重试。</div>"
                + "</form></div></div>"
                + "<script>"
                + "const BASE=\""
                + escJs(base)
                + "\";const NONCE=\""
                + escJs(nonce)
                + "\";let useHttps="
                + (pre.useHttps ? "true" : "false")
                + ";let busy=false;let done=false;"
                + "const bHttp=document.getElementById('bHttp'),bHttps=document.getElementById('bHttps');"
                + "const hostEl=document.getElementById('host'),portEl=document.getElementById('port'),pathEl=document.getElementById('path');"
                + "const userEl=document.getElementById('user'),passEl=document.getElementById('pass'),nameEl=document.getElementById('name'),uaEl=document.getElementById('ua');"
                + "const msgEl=document.getElementById('msg'),btn=document.getElementById('submitBtn');"
                + "function syncProto(){bHttp.className=useHttps?'':'on';bHttps.className=useHttps?'on':'';portEl.placeholder=useHttps?'留空（默认 443）':'8096';}"
                + "bHttp.onclick=()=>{useHttps=false;syncProto();};bHttps.onclick=()=>{useHttps=true;syncProto();};syncProto();"
                + "function trySplitUrl(){const raw=hostEl.value.trim().replace(/：/g,':').replace(/／/g,'/');"
                + "if(!/^[a-zA-Z][a-zA-Z0-9+.-]*:\\/\\//.test(raw))return;"
                + "try{const u=new URL(raw);if(u.protocol!=='http:'&&u.protocol!=='https:')return;"
                + "useHttps=u.protocol==='https:';hostEl.value=u.hostname;"
                + "if(u.port)portEl.value=u.port;"
                + "let p=(u.pathname||'').replace(/\\/web(\\/.*)?$/i,'').replace(/^\\/+|\\/+$/g,'');"
                + "if(p)pathEl.value=p;syncProto();}catch(e){}}"
                + "hostEl.addEventListener('blur',trySplitUrl);"
                + "hostEl.addEventListener('paste',()=>setTimeout(trySplitUrl,10));"
                + "function showMsg(kind,text){msgEl.className='msg '+kind;msgEl.textContent=text;}"
                + "document.getElementById('f').addEventListener('submit',async(ev)=>{"
                + "ev.preventDefault();if(busy||done)return;trySplitUrl();"
                + "if(!hostEl.value.trim()){showMsg('err','请输入 Emby 服务器地址');hostEl.focus();return;}"
                + "if(!userEl.value.trim()){showMsg('err','请输入 Emby 用户名');userEl.focus();return;}"
                + "busy=true;btn.disabled=true;btn.textContent='正在连接验证…';showMsg('info','电视正在连接并验证 Emby 服务器，请稍候…');"
                + "try{const res=await fetch(BASE+'/api/connect',{method:'POST',headers:{'Content-Type':'application/json','X-Emby-Session':NONCE},"
                + "body:JSON.stringify({useHttps,host:hostEl.value.trim(),port:portEl.value.trim(),path:pathEl.value.trim(),username:userEl.value.trim(),password:passEl.value,displayName:nameEl.value.trim(),userAgent:uaEl.value.trim()})});"
                + "const data=await res.json().catch(()=>({ok:false,error:'电视响应异常'}));"
                + "if(data&&data.ok){done=true;passEl.value='';btn.textContent='已保存并连接';showMsg('ok','连接成功：'+(data.name||'Emby')+' 已保存到电视，可关闭此页面。');return;}"
                + "showMsg('err',(data&&data.error)||'连接失败，请检查地址、端口、账号或密码后重试');btn.disabled=false;btn.textContent='重新验证并保存';"
                + "}catch(e){showMsg('err','无法联系电视（会话可能已关闭或超时），请确认手机与电视在同一 Wi-Fi 后重试');btn.disabled=false;btn.textContent='重新验证并保存';}"
                + "finally{busy=false;}});"
                + "</script></body></html>";
    }
}
