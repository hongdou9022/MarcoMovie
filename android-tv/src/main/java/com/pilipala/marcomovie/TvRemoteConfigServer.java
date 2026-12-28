// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/**
 * Persistent LAN HTTP server hosting the Unified Android TV WeChat/Mobile Web Configuration
 * Center.
 *
 * <p>Runs continuously in the background while the TV app stays alive (never auto-expires and never
 * disconnects when the QR modal on TV is dismissed), until the user manually stops/rotates the
 * token, switches to Privacy Space, or exits the TV app.
 *
 * <p>Security posture: random ephemeral port, 128-bit hex path token, LAN-peer restriction, strict
 * Host/Origin &amp; Sec-Fetch-Site CSRF validation, route-scoped payload caps, strict CSP header,
 * and zero external web assets.
 */
final class TvRemoteConfigServer implements Closeable {
    static final long TTL_MS = 15 * 60 * 1000L;
    private static final int MAX_BODY = 512 * 1024;
    private static final int MAX_LIVE_BODY = 12 * 1024 * 1024;
    private static final int MAX_WALLPAPER_BODY = 16 * 1024 * 1024;
    private static final int MAX_BACKUP_BODY = 64 * 1024 * 1024;
    private static final String CSP =
            "default-src 'none'; img-src 'self' data: blob:; style-src 'unsafe-inline'; "
                    + "script-src 'unsafe-inline'; connect-src 'self'; frame-ancestors 'none'";

    static final class BinaryPayload {
        final String contentType;
        final String fileName;
        final byte[] bytes;
        final File tempFile;

        BinaryPayload(String contentType, String fileName, byte[] bytes, File tempFile) {
            this.contentType = contentType;
            this.fileName = fileName;
            this.bytes = bytes;
            this.tempFile = tempFile;
        }
    }

    interface AdminDelegate {
        JSONObject buildStateJson() throws Exception;

        JSONObject handleNavAction(JSONObject body) throws Exception;

        JSONObject handleSubsAction(JSONObject body) throws Exception;

        JSONObject handleSitesAction(JSONObject body) throws Exception;

        JSONObject handleVerifyAction(JSONObject body) throws Exception;

        JSONObject getVerifyStatusJson() throws Exception;

        JSONObject handleCleanAction(JSONObject body) throws Exception;

        JSONObject handleSettingsSave(JSONObject body) throws Exception;

        JSONObject handleTmdbTest(JSONObject body) throws Exception;

        default JSONObject handleHomeAction(JSONObject body) throws Exception {
            return new JSONObject().put("ok", false).put("error", "not_supported");
        }

        default JSONObject handleNetdiskAction(JSONObject body) throws Exception {
            return new JSONObject().put("ok", false).put("error", "not_supported");
        }

        default JSONObject handleDanmuAction(JSONObject body) throws Exception {
            return new JSONObject().put("ok", false).put("error", "not_supported");
        }

        default JSONObject handleSubtitleAction(JSONObject body) throws Exception {
            return new JSONObject().put("ok", false).put("error", "not_supported");
        }

        default JSONObject handleLiveAction(JSONObject body) throws Exception {
            return new JSONObject().put("ok", false).put("error", "not_supported");
        }

        default JSONObject handleWallpaperAction(JSONObject body) throws Exception {
            return new JSONObject().put("ok", false).put("error", "not_supported");
        }

        default JSONObject handleBackupImport(String rawJsonBody) throws Exception {
            return new JSONObject().put("ok", false).put("error", "not_supported");
        }

        default JSONObject handleBackupImportFile(File tempFile) throws Exception {
            if (tempFile == null || !tempFile.isFile()) {
                return handleBackupImport("");
            }
            if (tempFile.length() > 4 * 1024 * 1024L) {
                throw new IOException("backup_file_too_large_for_memory_fallback");
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream((int) tempFile.length());
            byte[] buf = new byte[16384];
            try (FileInputStream fis = new FileInputStream(tempFile)) {
                int n;
                while ((n = fis.read(buf)) != -1) bos.write(buf, 0, n);
            }
            return handleBackupImport(new String(bos.toByteArray(), StandardCharsets.UTF_8));
        }

        default BinaryPayload handleBackupExport() throws Exception {
            return null;
        }

        default BinaryPayload handleWallpaperPreview() throws Exception {
            return null;
        }

        default JSONObject handleSyncAction(JSONObject body) throws Exception {
            return new JSONObject().put("ok", false).put("error", "not_supported");
        }

        default JSONObject handleGroupsAction(JSONObject body) throws Exception {
            return new JSONObject().put("ok", false).put("error", "not_supported");
        }
    }

    private final ServerSocket socket;
    private final String host;
    private final int port;
    private final String token;
    private final boolean persistent;
    private volatile long expiresAtNanos;
    private final AdminDelegate delegate;
    private final ExecutorService workers;
    private volatile boolean closed;

    /** Starts a persistent LAN configuration server that never auto-expires while running. */
    TvRemoteConfigServer(String lanHost, AdminDelegate delegate) throws IOException {
        this(lanHost, delegate, 0L);
    }

    /**
     * Starts a LAN configuration server. Pass {@code ttlMs <= 0} for persistent unexpired mode, or a
     * positive duration for bounded TTL mode.
     */
    TvRemoteConfigServer(String lanHost, AdminDelegate delegate, long ttlMs) throws IOException {
        this.host = lanHost == null || lanHost.trim().isEmpty() ? "127.0.0.1" : lanHost.trim();
        this.delegate = delegate;
        byte[] rawToken = new byte[16];
        new SecureRandom().nextBytes(rawToken);
        StringBuilder tok = new StringBuilder(32);
        for (byte b : rawToken) tok.append(String.format(Locale.US, "%02x", b & 0xff));
        this.token = tok.toString();
        this.persistent = ttlMs <= 0L;
        this.expiresAtNanos =
                this.persistent
                        ? Long.MAX_VALUE
                        : System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ttlMs);
        this.socket = new ServerSocket(0, 24, InetAddress.getByName("0.0.0.0"));
        this.port = this.socket.getLocalPort();
        this.workers =
                new ThreadPoolExecutor(
                        0,
                        8,
                        20L,
                        TimeUnit.SECONDS,
                        new SynchronousQueue<Runnable>(),
                        r -> {
                            Thread t = new Thread(r, "tv-remote-admin-http");
                            t.setDaemon(true);
                            return t;
                        });
        Thread accept =
                new Thread(
                        () -> {
                            while (!closed) {
                                try {
                                    Socket client = socket.accept();
                                    try {
                                        workers.execute(() -> handle(client));
                                    } catch (RejectedExecutionException busy) {
                                        try {
                                            client.close();
                                        } catch (IOException ignored) {
                                        }
                                    }
                                } catch (IOException ignored) {
                                    break;
                                }
                            }
                        },
                        "tv-remote-admin-accept");
        accept.setDaemon(true);
        accept.start();
    }

    String url() {
        return "http://" + host + ":" + port + "/admin/" + token;
    }

    String urlForTab(String tab) {
        if (tab == null || tab.trim().isEmpty()) return url();
        return url() + "#tab=" + tab.trim();
    }

    String host() {
        return host;
    }

    int port() {
        return port;
    }

    String token() {
        return token;
    }

    String basePath() {
        return "/admin/" + token;
    }

    boolean isPersistent() {
        return persistent;
    }

    boolean isRunning() {
        return !closed && !socket.isClosed();
    }

    private boolean expired() {
        return !persistent && System.nanoTime() > expiresAtNanos;
    }

    private static int maxBodyForRoute(String route) {
        if ("live".equals(route)) return MAX_LIVE_BODY;
        if ("wallpaper".equals(route)) return MAX_WALLPAPER_BODY;
        if ("backup/import".equals(route)) return MAX_BACKUP_BODY;
        return MAX_BODY;
    }

    private void handle(Socket client) {
        try (Socket s = client) {
            s.setSoTimeout(45_000);
            if (!ConfigTransferServer.isAllowedLanPeer(s.getInetAddress())) {
                writeJson(s.getOutputStream(), 403, "{\"ok\":false,\"error\":\"lan_only\"}");
                return;
            }
            InputStream in = new BufferedInputStream(s.getInputStream(), 8192);
            OutputStream out = s.getOutputStream();
            String requestLine = ConfigTransferServer.line(in, 2048);
            if (requestLine == null || requestLine.isEmpty()) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                writeJson(out, 400, "{\"ok\":false,\"error\":\"bad_request\"}");
                return;
            }
            String method = parts[0].trim();
            String fullPath = parts[1].trim();
            String path = fullPath;
            String query = "";
            int q = fullPath.indexOf('?');
            if (q >= 0) {
                path = fullPath.substring(0, q);
                query = fullPath.substring(q + 1);
            }

            Map<String, String> headers = new HashMap<>();
            boolean sawHeaderEnd = false;
            for (int i = 0; i < 64; i++) {
                String h = ConfigTransferServer.line(in, 4096);
                if (h == null || h.isEmpty()) {
                    sawHeaderEnd = true;
                    break;
                }
                int colon = h.indexOf(':');
                if (colon > 0) {
                    String k = h.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                    String v = h.substring(colon + 1).trim();
                    if (("host".equals(k)
                                    || "origin".equals(k)
                                    || "content-length".equals(k)
                                    || "sec-fetch-site".equals(k))
                            && headers.containsKey(k)) {
                        writeJson(out, 400, "{\"ok\":false,\"error\":\"duplicate_header\"}");
                        return;
                    }
                    headers.put(k, v);
                }
            }
            if (!sawHeaderEnd) {
                writeJson(out, 400, "{\"ok\":false,\"error\":\"too_many_headers\"}");
                return;
            }

            if (expired()) {
                writeJson(out, 410, "{\"ok\":false,\"error\":\"expired\"}");
                return;
            }

            String expectedHost = host + ":" + port;
            String reqHost = headers.get("host");
            if (reqHost == null || reqHost.trim().isEmpty()) {
                writeJson(out, 403, "{\"ok\":false,\"error\":\"missing_host\"}");
                return;
            }
            if (!reqHost.equalsIgnoreCase(expectedHost)) {
                if (!reqHost.equalsIgnoreCase("127.0.0.1:" + port)
                        && !reqHost.equalsIgnoreCase("localhost:" + port)) {
                    writeJson(out, 403, "{\"ok\":false,\"error\":\"host_mismatch\"}");
                    return;
                }
            }

            String base = basePath();
            if ("GET".equals(method) && (base.equals(path) || (base + "/").equals(path))) {
                writeHtml(out, 200, buildConsoleHtml(base));
                return;
            }
            if ("GET".equals(method) && (base + "/api/ping").equals(path)) {
                JSONObject pong = new JSONObject();
                try {
                    pong.put("ok", true)
                            .put("alive", true)
                            .put("persistent", persistent)
                            .put("ts", System.currentTimeMillis());
                } catch (Exception ignored) {
                }
                writeJson(out, 200, pong.toString());
                return;
            }
            if ("GET".equals(method) && (base + "/api/state").equals(path)) {
                try {
                    JSONObject st = delegate != null ? delegate.buildStateJson() : new JSONObject();
                    st.put("persistent", persistent);
                    writeJson(out, 200, wrapOk(st));
                } catch (Throwable err) {
                    writeErrJson(out, err);
                }
                return;
            }
            if ("GET".equals(method) && (base + "/api/verify/status").equals(path)) {
                try {
                    JSONObject vs =
                            delegate != null ? delegate.getVerifyStatusJson() : new JSONObject();
                    writeJson(out, 200, wrapOk(vs));
                } catch (Throwable err) {
                    writeJson(out, 200, "{\"ok\":false,\"error\":\"verify_status_error\"}");
                }
                return;
            }
            if ("GET".equals(method) && (base + "/api/wallpaper/preview").equals(path)) {
                BinaryPayload payload = null;
                try {
                    payload = delegate != null ? delegate.handleWallpaperPreview() : null;
                    if (payload == null) {
                        writeJson(out, 404, "{\"ok\":false,\"error\":\"no_wallpaper\"}");
                    } else {
                        writeBinary(out, payload, false);
                    }
                } catch (Throwable err) {
                    writeJson(out, 404, "{\"ok\":false,\"error\":\"wallpaper_read_error\"}");
                } finally {
                    cleanupPayload(payload);
                }
                return;
            }
            if ("GET".equals(method) && (base + "/api/backup/export").equals(path)) {
                BinaryPayload payload = null;
                try {
                    payload = delegate != null ? delegate.handleBackupExport() : null;
                    if (payload == null) {
                        writeJson(out, 404, "{\"ok\":false,\"error\":\"backup_unavailable\"}");
                    } else {
                        boolean inline = query.contains("inline=1");
                        writeBinary(out, payload, !inline);
                    }
                } catch (Throwable err) {
                    writeErrJson(out, err);
                } finally {
                    cleanupPayload(payload);
                }
                return;
            }
            if ("POST".equals(method) && path.startsWith(base + "/api/")) {
                String secFetch = headers.get("sec-fetch-site");
                if (secFetch != null
                        && !"same-origin".equalsIgnoreCase(secFetch)
                        && !"none".equalsIgnoreCase(secFetch)) {
                    writeJson(out, 403, "{\"ok\":false,\"error\":\"cross_site\"}");
                    return;
                }
                String origin = headers.get("origin");
                if (origin != null
                        && !origin.equalsIgnoreCase("http://" + expectedHost)
                        && !origin.equalsIgnoreCase("http://127.0.0.1:" + port)
                        && !origin.equalsIgnoreCase("http://localhost:" + port)) {
                    writeJson(out, 403, "{\"ok\":false,\"error\":\"origin_mismatch\"}");
                    return;
                }
                if (headers.containsKey("transfer-encoding")) {
                    writeJson(out, 400, "{\"ok\":false,\"error\":\"chunked_not_supported\"}");
                    return;
                }
                String route = path.substring((base + "/api/").length());
                int maxAllowed = maxBodyForRoute(route);
                int len = 0;
                try {
                    String cl = headers.get("content-length");
                    if (cl != null) len = Integer.parseInt(cl.trim());
                } catch (NumberFormatException ignored) {
                    writeJson(out, 400, "{\"ok\":false,\"error\":\"bad_length\"}");
                    return;
                }
                if (len < 0 || len > maxAllowed) {
                    writeJson(out, 413, "{\"ok\":false,\"error\":\"payload_too_large\"}");
                    try {
                        s.shutdownOutput();
                    } catch (IOException ignored) {
                    }
                    return;
                }
                if ("backup/import".equals(route)) {
                    File staged = null;
                    try {
                        staged = streamExactToTempFile(in, len);
                        JSONObject res =
                                delegate != null
                                        ? delegate.handleBackupImportFile(staged)
                                        : new JSONObject()
                                                .put("ok", false)
                                                .put("error", "no_delegate");
                        writeJson(out, 200, res.toString());
                    } catch (EOFException eof) {
                        writeJson(out, 400, "{\"ok\":false,\"error\":\"incomplete_body\"}");
                    } catch (Throwable err) {
                        writeErrJson(out, err);
                    } finally {
                        if (staged != null) {
                            try {
                                staged.delete();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                    return;
                }
                String rawBody;
                try {
                    rawBody = readExact(in, len);
                } catch (EOFException eof) {
                    writeJson(out, 400, "{\"ok\":false,\"error\":\"incomplete_body\"}");
                    return;
                }
                JSONObject reqJson;
                try {
                    reqJson = rawBody.trim().isEmpty() ? new JSONObject() : new JSONObject(rawBody);
                } catch (Exception badJson) {
                    writeJson(out, 400, "{\"ok\":false,\"error\":\"invalid_json\"}");
                    return;
                }
                try {
                    JSONObject res = dispatchPost(route, reqJson);
                    if (res == null) {
                        writeJson(out, 404, "{\"ok\":false,\"error\":\"not_found\"}");
                    } else {
                        writeJson(out, 200, res.toString());
                    }
                } catch (Throwable err) {
                    writeErrJson(out, err);
                }
                return;
            }
            writeJson(out, 404, "{\"ok\":false,\"error\":\"not_found\"}");
        } catch (Throwable ignored) {
        }
    }

    private JSONObject dispatchPost(String route, JSONObject req) throws Exception {
        if (delegate == null) {
            return new JSONObject().put("ok", false).put("error", "no_delegate");
        }
        if ("nav".equals(route)) return delegate.handleNavAction(req);
        if ("home".equals(route)) return delegate.handleHomeAction(req);
        if ("netdisk".equals(route)) return delegate.handleNetdiskAction(req);
        if ("danmu".equals(route)) return delegate.handleDanmuAction(req);
        if ("subtitle".equals(route)) return delegate.handleSubtitleAction(req);
        if ("live".equals(route)) return delegate.handleLiveAction(req);
        if ("wallpaper".equals(route)) return delegate.handleWallpaperAction(req);
        if ("sync".equals(route)) return delegate.handleSyncAction(req);
        if ("subs".equals(route)) return delegate.handleSubsAction(req);
        if ("sites".equals(route)) return delegate.handleSitesAction(req);
        if ("groups".equals(route)) return delegate.handleGroupsAction(req);
        if ("verify".equals(route)) return delegate.handleVerifyAction(req);
        if ("clean".equals(route)) return delegate.handleCleanAction(req);
        if ("settings".equals(route)) return delegate.handleSettingsSave(req);
        if ("tmdb/test".equals(route)) return delegate.handleTmdbTest(req);
        return null;
    }

    private static void cleanupPayload(BinaryPayload payload) {
        if (payload != null && payload.tempFile != null) {
            try {
                payload.tempFile.delete();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void writeErrJson(OutputStream out, Throwable err) throws IOException {
        String msg = err == null ? "internal_error" : err.getMessage();
        if (msg == null || msg.trim().isEmpty()) {
            msg = err == null ? "internal_error" : err.getClass().getSimpleName();
        }
        JSONObject errObj = new JSONObject();
        try {
            errObj.put("ok", false).put("error", msg);
        } catch (Exception ignored) {
        }
        writeJson(out, 200, errObj.toString());
    }

    private static String wrapOk(JSONObject data) {
        try {
            return new JSONObject().put("ok", true).put("data", data).toString();
        } catch (Exception ignored) {
            return "{\"ok\":true,\"data\":{}}";
        }
    }

    private static String readExact(InputStream in, int length) throws IOException {
        if (length <= 0) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(length, 65536));
        byte[] buf = new byte[Math.min(16384, length)];
        int remaining = length;
        while (remaining > 0) {
            int n = in.read(buf, 0, Math.min(buf.length, remaining));
            if (n < 0) throw new EOFException("incomplete_body");
            out.write(buf, 0, n);
            remaining -= n;
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static File streamExactToTempFile(InputStream in, int length) throws IOException {
        File tmp = File.createTempFile("tv-remote-backup-", ".json");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            byte[] buf = new byte[16384];
            int remaining = length;
            while (remaining > 0) {
                int n = in.read(buf, 0, Math.min(buf.length, remaining));
                if (n < 0) throw new EOFException("incomplete_body");
                fos.write(buf, 0, n);
                remaining -= n;
            }
            fos.flush();
            return tmp;
        } catch (IOException err) {
            tmp.delete();
            throw err;
        }
    }

    private static void writeHtml(OutputStream out, int code, String html) throws IOException {
        byte[] data = html.getBytes(StandardCharsets.UTF_8);
        String head =
                "HTTP/1.1 "
                        + code
                        + " OK\r\n"
                        + "Content-Type: text/html; charset=utf-8\r\n"
                        + "Content-Length: "
                        + data.length
                        + "\r\n"
                        + "Cache-Control: no-store\r\n"
                        + "Content-Security-Policy: "
                        + CSP
                        + "\r\n"
                        + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.US_ASCII));
        out.write(data);
        out.flush();
    }

    private static void writeBinary(OutputStream out, BinaryPayload payload, boolean attachment)
            throws IOException {
        long len =
                payload.tempFile != null
                        ? payload.tempFile.length()
                        : (payload.bytes != null ? payload.bytes.length : 0);
        String safeFile =
                payload.fileName == null
                        ? "download.bin"
                        : payload.fileName.replaceAll("[^A-Za-z0-9._-]", "_");
        StringBuilder head = new StringBuilder();
        head.append("HTTP/1.1 200 OK\r\n");
        head.append("Content-Type: ")
                .append(
                        payload.contentType == null
                                ? "application/octet-stream"
                                : payload.contentType)
                .append("\r\n");
        head.append("Content-Length: ").append(len).append("\r\n");
        if (attachment) {
            head.append("Content-Disposition: attachment; filename=\"")
                    .append(safeFile)
                    .append("\"\r\n");
        }
        head.append("Cache-Control: no-store\r\n");
        head.append("X-Content-Type-Options: nosniff\r\n");
        head.append("Content-Security-Policy: ").append(CSP).append("\r\n");
        head.append("Connection: close\r\n\r\n");
        out.write(head.toString().getBytes(StandardCharsets.US_ASCII));
        if (payload.tempFile != null) {
            byte[] buf = new byte[16384];
            try (FileInputStream fis = new FileInputStream(payload.tempFile)) {
                int n;
                while ((n = fis.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
            }
        } else if (payload.bytes != null) {
            out.write(payload.bytes);
        }
        out.flush();
    }

    private static void writeJson(OutputStream out, int code, String json) throws IOException {
        byte[] data = json.getBytes(StandardCharsets.UTF_8);
        String status =
                code == 200
                        ? "OK"
                        : code == 403
                                ? "Forbidden"
                                : code == 404
                                        ? "Not Found"
                                        : code == 410
                                                ? "Gone"
                                                : code == 413 ? "Payload Too Large" : "Bad Request";
        String head =
                "HTTP/1.1 "
                        + code
                        + " "
                        + status
                        + "\r\n"
                        + "Content-Type: application/json; charset=utf-8\r\n"
                        + "Content-Length: "
                        + data.length
                        + "\r\n"
                        + "Cache-Control: no-store\r\n"
                        + "Content-Security-Policy: "
                        + CSP
                        + "\r\n"
                        + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.US_ASCII));
        out.write(data);
        out.flush();
    }

    static String buildConsoleHtml(String basePath) {
        return TvRemoteConsoleHtml.buildHtml(basePath);
    }

    @Override
    public void close() {
        closed = true;
        try {
            socket.close();
        } catch (IOException ignored) {
        }
        workers.shutdownNow();
    }
}
