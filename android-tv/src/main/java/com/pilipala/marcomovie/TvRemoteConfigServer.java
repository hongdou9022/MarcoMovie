// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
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
 * Ephemeral LAN HTTP server hosting the All-in-One Android TV Mobile Web Admin Console.
 *
 * <p>Covers: top navigation bar customization (order, label, visibility, top/left mode),
 * multi-warehouse subscription management, source management, one-click source verification,
 * one-click cleanup (failed sources & caches), and all TV settings.
 *
 * <p>Security posture matches {@link NavCustomizeServer} and {@link ConfigTransferServer}: random
 * ephemeral port, 128-bit hex path token, bounded TTL, LAN-peer restriction, strict Host/Origin &
 * Sec-Fetch-Site CSRF validation, CSP header, and zero external web assets.
 */
final class TvRemoteConfigServer implements Closeable {
    static final long TTL_MS = 15 * 60 * 1000L;
    private static final int MAX_BODY = 256 * 1024;
    private static final String CSP =
            "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; "
                    + "connect-src 'self'; frame-ancestors 'none'";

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
    }

    private final ServerSocket socket;
    private final String host;
    private final int port;
    private final String token;
    private volatile long expiresAtNanos;
    private final AdminDelegate delegate;
    private final ExecutorService workers;
    private volatile boolean closed;

    TvRemoteConfigServer(String lanHost, AdminDelegate delegate) throws IOException {
        this.host = lanHost == null || lanHost.trim().isEmpty() ? "127.0.0.1" : lanHost.trim();
        this.delegate = delegate;
        byte[] rawToken = new byte[16];
        new SecureRandom().nextBytes(rawToken);
        StringBuilder tok = new StringBuilder(32);
        for (byte b : rawToken) tok.append(String.format(Locale.US, "%02x", b & 0xff));
        this.token = tok.toString();
        this.expiresAtNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TTL_MS);
        this.socket = new ServerSocket(0, 16, InetAddress.getByName("0.0.0.0"));
        this.port = this.socket.getLocalPort();
        this.workers =
                new ThreadPoolExecutor(
                        0,
                        6,
                        15L,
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

    int port() {
        return port;
    }

    String basePath() {
        return "/admin/" + token;
    }

    private boolean expired() {
        return System.nanoTime() > expiresAtNanos;
    }

    private void handle(Socket client) {
        try (Socket s = client) {
            s.setSoTimeout(30_000);
            if (!ConfigTransferServer.isAllowedLanPeer(s.getInetAddress())) {
                writeJson(s.getOutputStream(), 403, "{\"ok\":false,\"error\":\"lan_only\"}");
                return;
            }
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            String requestLine = ConfigTransferServer.line(in, 2048);
            if (requestLine == null || requestLine.isEmpty()) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                writeJson(out, 400, "{\"ok\":false,\"error\":\"bad_request\"}");
                return;
            }
            String method = parts[0].trim();
            String path = parts[1].trim();
            int q = path.indexOf('?');
            if (q >= 0) path = path.substring(0, q);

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

            if (expired()) {
                writeJson(out, 410, "{\"ok\":false,\"error\":\"expired\"}");
                return;
            }

            String expectedHost = host + ":" + port;
            String reqHost = headers.get("host");
            if (reqHost != null && !reqHost.equalsIgnoreCase(expectedHost)) {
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
            if ("GET".equals(method) && (base + "/api/state").equals(path)) {
                try {
                    JSONObject st = delegate != null ? delegate.buildStateJson() : new JSONObject();
                    for(String key:new String[]{"subs","sites","removedSites","currentSiteName","verify","config","depots"})st.remove(key);
                    JSONObject settings=st.optJSONObject("settings");if(settings!=null){settings.remove("subscription_auto_update");settings.remove("webdav_sync_subs");}
                    writeJson(out, 200, wrapOk(st));
                } catch (Throwable err) {
                    String msg = err.getMessage();
                    if (msg == null || msg.trim().isEmpty()) msg = err.getClass().getSimpleName();
                    JSONObject errObj = new JSONObject();
                    try {
                        errObj.put("ok", false).put("error", msg);
                    } catch (Exception ignored) {
                    }
                    writeJson(out, 200, errObj.toString());
                }
                return;
            }
            if ("GET".equals(method) && (base + "/api/verify/status").equals(path)) {
                writeJson(out,403,"{\"ok\":false,\"error\":\"website_managed\"}");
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
                int len = 0;
                try {
                    String cl = headers.get("content-length");
                    if (cl != null) len = Integer.parseInt(cl.trim());
                } catch (NumberFormatException ignored) {
                    writeJson(out, 400, "{\"ok\":false,\"error\":\"bad_length\"}");
                    return;
                }
                if (len < 0 || len > MAX_BODY) {
                    writeJson(out, 413, "{\"ok\":false,\"error\":\"payload_too_large\"}");
                    return;
                }
                String rawBody = readExact(in, len);
                JSONObject reqJson;
                try {
                    reqJson = rawBody.trim().isEmpty() ? new JSONObject() : new JSONObject(rawBody);
                } catch (Exception badJson) {
                    writeJson(out, 400, "{\"ok\":false,\"error\":\"invalid_json\"}");
                    return;
                }
                String route = path.substring((base + "/api/").length());
                try {
                    JSONObject res = dispatchPost(route, reqJson);
                    if (res == null) {
                        writeJson(out, 404, "{\"ok\":false,\"error\":\"not_found\"}");
                    } else {
                        writeJson(out, 200, res.toString());
                    }
                } catch (Throwable err) {
                    String msg = err.getMessage();
                    if (msg == null || msg.trim().isEmpty()) msg = err.getClass().getSimpleName();
                    JSONObject errObj = new JSONObject();
                    try {
                        errObj.put("ok", false).put("error", msg);
                    } catch (Exception ignored) {
                    }
                    writeJson(out, 200, errObj.toString());
                }
                return;
            }
            writeJson(out, 404, "{\"ok\":false,\"error\":\"not_found\"}");
        } catch (Throwable ignored) {
        }
    }

    private JSONObject dispatchPost(String route, JSONObject req) throws Exception {
        if ("subs".equals(route)||"sites".equals(route)||"verify".equals(route)) return new JSONObject().put("ok",false).put("error","website_managed");
        if ("clean".equals(route) && !java.util.Arrays.asList("caches","cachePolicy","searchHistory","resetSettings").contains(req.optString("action")))return new JSONObject().put("ok",false).put("error","website_managed");
        if ("settings".equals(route)){req.remove("subscription_auto_update");req.remove("webdav_sync_subs");}
        if (delegate == null) {
            return new JSONObject().put("ok", false).put("error", "no_delegate");
        }
        if ("nav".equals(route)) return delegate.handleNavAction(req);
        if ("clean".equals(route)) return delegate.handleCleanAction(req);
        if ("settings".equals(route)) return delegate.handleSettingsSave(req);
        if ("tmdb/test".equals(route)) return delegate.handleTmdbTest(req);
        return null;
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
        StringBuilder h = new StringBuilder(24 * 1024);
        h.append("<!doctype html><html lang='zh-CN'><head><meta charset='utf-8'/>")
                .append(
                        "<meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no'/>")
                .append("<title>Marco Movie 电视全能控制台</title><style>")
                .append("*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}")
                .append(
                        "body{margin:0;padding:0 0 88px;font-family:-apple-system,BlinkMacSystemFont,'PingFang SC','Microsoft YaHei',sans-serif;background:#0b0f17;color:#f3f6fc;min-height:100vh}")
                .append(
                        ".top{position:sticky;top:0;z-index:20;background:rgba(11,15,23,.94);backdrop-filter:blur(18px);border-bottom:1px solid rgba(255,255,255,.10);padding:12px 14px 10px}")
                .append(
                        ".brand{display:flex;align-items:center;justify-content:space-between;gap:8px;margin-bottom:10px}")
                .append(".bttl{font-size:18px;font-weight:800;letter-spacing:.2px}")
                .append(".bsub{font-size:11.5px;color:#8ea0b8}")
                .append(
                        ".tabs{display:flex;gap:6px;overflow-x:auto;-webkit-overflow-scrolling:touch;scrollbar-width:none}")
                .append(".tabs::-webkit-scrollbar{display:none}")
                .append(
                        ".tab{flex:0 0 auto;padding:7px 13px;border-radius:999px;border:1px solid rgba(255,255,255,.14);background:rgba(255,255,255,.06);color:#cbd6e6;font-size:13px;font-weight:700;cursor:pointer}")
                .append(".tab.on{background:#f5f7fb;color:#0e131d;border-color:#f5f7fb}")
                .append(".main{padding:14px;max-width:760px;margin:0 auto}")
                .append(".pane{display:none}.pane.on{display:block}")
                .append(
                        ".card{background:rgba(255,255,255,.055);border:1px solid rgba(255,255,255,.11);border-radius:16px;padding:14px;margin-bottom:12px}")
                .append(
                        ".cttl{font-size:15px;font-weight:700;margin:0 0 8px;display:flex;align-items:center;justify-content:space-between;gap:8px}")
                .append(".csub{font-size:12px;color:#93a3ba;margin:0 0 10px;line-height:1.45}")
                .append(
                        ".pv{display:flex;flex-wrap:wrap;gap:6px;padding:9px 11px;border-radius:12px;background:rgba(0,0,0,.32);margin-bottom:10px}")
                .append(
                        ".chip{padding:4px 10px;border-radius:999px;background:rgba(255,255,255,.11);font-size:12px;font-weight:600}")
                .append(".chip.first{background:#f5f7fb;color:#0e131d}")
                .append(
                        ".row{display:flex;align-items:center;gap:8px;padding:9px 10px;border-radius:12px;background:rgba(255,255,255,.05);border:1px solid rgba(255,255,255,.09);margin-bottom:8px}")
                .append(".row.dim{opacity:.54}")
                .append(".grow{flex:1;min-width:0}")
                .append(
                        ".inp,.sel,.ta{width:100%;padding:9px 11px;border-radius:10px;border:1px solid rgba(255,255,255,.16);background:rgba(6,10,16,.75);color:#fff;font-size:14px;outline:none}")
                .append(".inp:focus,.sel:focus,.ta:focus{border-color:#5ac8fa}")
                .append(".ta{min-height:82px;resize:vertical;font-family:inherit;line-height:1.45}")
                .append(
                        ".btn{height:36px;padding:0 12px;border-radius:10px;border:1px solid rgba(255,255,255,.14);background:rgba(255,255,255,.10);color:#eef4fc;font-size:13px;font-weight:700;cursor:pointer}")
                .append(".btn:active{opacity:.75}")
                .append(".btn.pri{background:#f5f7fb;color:#0d121c;border-color:#f5f7fb}")
                .append(".btn.acc{background:#1f6feb;color:#fff;border-color:#388bfd}")
                .append(
                        ".btn.ok{background:rgba(34,197,94,.22);border-color:rgba(74,222,128,.48);color:#86efac}")
                .append(
                        ".btn.warn{background:rgba(245,158,11,.20);border-color:rgba(251,191,36,.45);color:#fde68a}")
                .append(
                        ".btn.bad{background:rgba(239,68,68,.20);border-color:rgba(248,113,113,.45);color:#fca5a5}")
                .append(".btn.sm{height:30px;padding:0 9px;font-size:12px;border-radius:8px}")
                .append(".btns{display:flex;flex-wrap:wrap;gap:6px;align-items:center}")
                .append(
                        ".badge{display:inline-block;padding:2px 7px;border-radius:999px;font-size:11px;font-weight:700;margin-right:4px}")
                .append(".b-ok{background:rgba(34,197,94,.22);color:#86efac}")
                .append(".b-cur{background:rgba(56,189,248,.24);color:#7dd3fc}")
                .append(".b-pref{background:rgba(250,204,21,.22);color:#fde047}")
                .append(".b-bad{background:rgba(239,68,68,.22);color:#fca5a5}")
                .append(".b-mut{background:rgba(255,255,255,.10);color:#a9b8ce}")
                .append(".stitle{font-size:14px;font-weight:700;word-break:break-all}")
                .append(
                        ".smeta{font-size:11.5px;color:#8fa0b8;margin-top:2px;word-break:break-all}")
                .append(
                        ".fgrp{display:flex;flex-direction:column;gap:5px;padding:9px 0;border-bottom:1px solid rgba(255,255,255,.07)}")
                .append(".fgrp:last-child{border-bottom:0}")
                .append(
                        ".frow{display:flex;align-items:center;justify-content:space-between;gap:10px;padding:9px 0;border-bottom:1px solid rgba(255,255,255,.07)}")
                .append(".frow:last-child{border-bottom:0}")
                .append(".flbl{font-size:13.5px;font-weight:600}")
                .append(".fdesc{font-size:11.5px;color:#8fa0b8;margin-top:2px}")
                .append(
                        ".sw{position:relative;width:44px;height:25px;flex:0 0 44px;appearance:none;-webkit-appearance:none;background:rgba(255,255,255,.18);border-radius:999px;outline:none;cursor:pointer;transition:.16s}")
                .append(".sw:checked{background:#22c55e}")
                .append(
                        ".sw::after{content:'';position:absolute;top:2px;left:2px;width:21px;height:21px;border-radius:50%;background:#fff;transition:.16s}")
                .append(".sw:checked::after{left:21px}")
                .append(
                        ".prog{height:8px;border-radius:999px;background:rgba(255,255,255,.10);overflow:hidden;margin:8px 0}")
                .append(
                        ".prog>i{display:block;height:100%;background:linear-gradient(90deg,#38bdf8,#34d399);width:0%;transition:width .25s}")
                .append(
                        ".fbar{position:fixed;left:0;right:0;bottom:0;z-index:25;padding:10px 14px calc(10px + env(safe-area-inset-bottom));background:rgba(11,15,23,.95);backdrop-filter:blur(16px);border-top:1px solid rgba(255,255,255,.12);display:flex;gap:8px;justify-content:center}")
                .append(".fbar .btn{flex:1;max-width:340px;height:42px;font-size:14.5px}")
                .append(
                        ".toast{position:fixed;top:12px;left:50%;transform:translateX(-50%);z-index:99;padding:8px 16px;border-radius:999px;background:rgba(34,197,94,.95);color:#042012;font-size:13px;font-weight:700;opacity:0;pointer-events:none;transition:opacity .2s;max-width:92vw;text-align:center}")
                .append(".toast.show{opacity:1}")
                .append(
                        ".modal{position:fixed;inset:0;z-index:50;background:rgba(0,0,0,.72);display:none;align-items:center;justify-content:center;padding:14px}")
                .append(".modal.on{display:flex}")
                .append(
                        ".mbox{width:100%;max-width:480px;max-height:86vh;overflow:auto;background:#131a26;border:1px solid rgba(255,255,255,.16);border-radius:18px;padding:16px}")
                .append("</style></head><body>")
                .append("<div class='top'>")
                .append(
                        "<div class='brand'><div><div class='bttl'>Marco Movie 电视控制台</div><div class='bsub' id='hdrMeta'>正在同步电视状态…</div></div>")
                .append("<button class='btn sm' id='btnRefreshAll'>刷新</button></div>")
                .append("<div class='tabs' id='tabs'>")
                .append("<button class='tab on' data-tab='nav'>导航栏</button>")
                .append("<button class='tab' data-tab='health'>缓存与清理</button>")
                .append("<button class='tab' data-tab='settings'>全部设置</button>")
                .append("</div></div>")
                .append("<div class='main'>")
                // TAB 1: Navigation Bar
                .append("<section class='pane on' id='pane-nav'>")
                .append("<div class='card'><div class='cttl'>导航栏布局与板块显示</div>")
                .append("<p class='csub'>可切换顶部顶栏 / 左侧悬浮轨，并自由隐藏、显示、排序或重命名顶部导航板块（首页与设置常驻）。</p>")
                .append(
                        "<div class='frow'><div><div class='flbl'>首页导航栏位置</div><div class='fdesc'>修改后立即同步至电视首页</div></div>")
                .append(
                        "<select class='sel' id='navModeSel' style='width:168px'><option value='0'>顶部极简顶栏</option><option value='1'>左侧悬浮图标轨</option></select></div>")
                .append("<div class='pv' id='navPreview'></div>")
                .append("<div id='navList'></div>")
                .append(
                        "<div class='btns' style='margin-top:10px'><button class='btn pri' id='btnSaveNav'>保存导航配置</button><button class='btn' id='btnResetNav'>恢复默认导航</button></div>")
                .append("</div></section>")
                .append("<section class='pane' id='pane-health'><div class='card'><div class='cttl'>缓存与清理</div>")
                .append(
                        "<div class='frow'><div><div class='flbl'>缓存占用与手动清理</div><div class='fdesc' id='cacheDesc'>计算中…</div></div><button class='btn acc sm' id='btnCleanCache'>立即清理全部缓存</button></div>")
                .append(
                        "<div class='frow'><div><div class='flbl'>自动清理策略</div><div class='fdesc'>按上限自动 LRU 裁剪，或按启动/周期清理</div></div><select class='sel' style='width:185px' id='cacheAutoSel'><option value='0'>关闭自动清理</option><option value='1'>超限时自动清理（推荐）</option><option value='2'>每次启动自动清理</option><option value='3'>每 3 天自动清理</option><option value='4'>每 7 天自动清理</option></select></div>")
                .append(
                        "<div class='frow'><div><div class='flbl'>缓存空间上限</div><div class='fdesc'>超出上限后自动清理最久未使用的缓存文件</div></div><select class='sel' style='width:150px' id='cacheLimitSel'><option value='64'>64 MB</option><option value='128'>128 MB</option><option value='256'>256 MB（默认）</option><option value='512'>512 MB</option><option value='1024'>1024 MB</option><option value='0'>不限容量</option></select></div>")
                .append(
                        "<div class='frow'><div><div class='flbl'>清空全站搜索历史</div><div class='fdesc'>保留网盘登录与收藏记录</div></div><button class='btn sm' id='btnCleanSearch'>清空搜索记录</button></div>")
                .append(
                        "<div class='frow'><div><div class='flbl'>恢复播放与外观默认设置</div><div class='fdesc'>保留片源订阅、观看历史与网盘登录</div></div><button class='btn bad sm' id='btnResetSettings'>恢复默认</button></div>")
                .append("</div></section>")
                // TAB 5: All TV Settings
                .append("<section class='pane' id='pane-settings'>")
                .append("<div id='settingsHost'></div>")
                .append("</section>")
                .append("</div>")
                // Sticky bottom bar for Settings tab
                .append(
                        "<div class='fbar' id='settingsBar' style='display:none'><button class='btn pri' id='btnSaveSettings'>保存全部设置到电视</button></div>")
                .append("<div class='toast' id='toast'></div>")
                .append("<script>")
                .append("const BASE='")
                .append(basePath)
                .append("';")
                .append(buildConsoleJs())
                .append("</script></body></html>");
        return h.toString();
    }

    private static String buildConsoleJs() {
        return ""
                + "let ST=null,curTab='nav',siteGrp='全部',vFilter='all',vTimer=null,toastTm=null;\n"
                + "const $=id=>document.getElementById(id);\n"
                + "function esc(s){return String(s==null?'':s).replace(/[&<>\"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','\"':'&quot;',\"'\":'&#39;'}[c]));}\n"
                + "function toast(m,bad){const t=$('toast');t.textContent=m;t.style.background=bad?'rgba(248,113,113,.96)':'rgba(52,211,153,.96)';t.style.color=bad?'#2a0606':'#042012';t.classList.add('show');clearTimeout(toastTm);toastTm=setTimeout(()=>t.classList.remove('show'),2600);}\n"
                + "async function api(p,body){const opt=body===undefined?{method:'GET'}:{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)};const r=await fetch(BASE+'/api/'+p,opt);const j=await r.json();if(!j.ok)throw new Error(j.error||'操作失败');return j;}\n"
                + "function setTab(t){curTab=t;document.querySelectorAll('.tab').forEach(b=>b.classList.toggle('on',b.dataset.tab===t));document.querySelectorAll('.pane').forEach(p=>p.classList.toggle('on',p.id==='pane-'+t));$('settingsBar').style.display=t==='settings'?'flex':'none';}\n"
                + "document.querySelectorAll('.tab').forEach(b=>b.onclick=()=>setTab(b.dataset.tab));\n"
                + "async function loadState(){try{const r=await api('state');ST=r.data;renderAll();}catch(e){toast('同步失败：'+e.message,true);}}\n"
                + "function renderAll(){if(!ST)return;$('hdrMeta').textContent='v'+(ST.version||'');renderNav();renderHealth();renderSettings();}\n"
                // --- NAV ---
                + "function renderNavPreview(){const pv=$('navPreview');pv.innerHTML='';(ST.nav.items||[]).filter(x=>x.visible!==false).forEach((it,i)=>{const s=document.createElement('span');s.className='chip'+(i===0?' first':'');s.textContent=(it.label||'').trim()||it.defaultLabel;pv.appendChild(s);});}\n"
                + "function renderNav(){$('navModeSel').value=String(ST.nav.mode||0);const host=$('navList');host.innerHTML='';const items=ST.nav.items||[];items.forEach((it,idx)=>{const vis=it.visible!==false;const row=document.createElement('div');row.className='row'+(vis?'':' dim');\n"
                + "row.innerHTML=`<div style='width:22px;text-align:center;color:#8092ac;font-weight:700;font-size:12px'>${idx+1}</div><div class='grow'><input class='inp' maxlength='8' value='${esc(it.label)}' placeholder='${esc(it.defaultLabel)}'/><div class='smeta'>默认：${esc(it.defaultLabel)}${it.locked?' · 常驻板块':''}</div></div><div class='btns'>${it.locked?'<span class=\"badge b-mut\">常驻</span>':`<button class='btn sm ${vis?'ok':''}' data-act='vis'>${vis?'显示':'隐藏'}</button>`}<button class='btn sm' data-act='up'>↑</button><button class='btn sm' data-act='dn'>↓</button></div>`;\n"
                + "const inp=row.querySelector('input');inp.oninput=()=>{it.label=inp.value;renderNavPreview();};\n"
                + "const vb=row.querySelector('[data-act=vis]');if(vb)vb.onclick=()=>{it.visible=!vis;renderNav();};\n"
                + "row.querySelector('[data-act=up]').onclick=()=>{if(idx>0){[items[idx-1],items[idx]]=[items[idx],items[idx-1]];renderNav();}};\n"
                + "row.querySelector('[data-act=dn]').onclick=()=>{if(idx+1<items.length){[items[idx+1],items[idx]]=[items[idx],items[idx+1]];renderNav();}};\n"
                + "host.appendChild(row);});renderNavPreview();}\n"
                + "$('btnSaveNav').onclick=async()=>{try{const r=await api('nav',{mode:Number($('navModeSel').value),items:ST.nav.items.map(x=>({key:x.key,label:(x.label||'').trim()||x.defaultLabel,visible:x.visible!==false}))});toast(r.message||'导航栏已同步到电视 ✓');await loadState();}catch(e){toast(e.message,true);}};\n"
                + "$('btnResetNav').onclick=async()=>{try{const r=await api('nav',{reset:true});toast(r.message||'已恢复默认导航 ✓');await loadState();}catch(e){toast(e.message,true);}};\n"
                + "function renderHealth(){const cs=ST.cache||{};const cp=ST.cachePolicy||{};\n"
                + "$('cacheDesc').textContent=`已用 ${cs.totalLabel||'0 B'}（${cs.fileCount||0} 文件：海报 ${cs.posterLabel||'0 B'} · 剧照艺术字 ${cs.artworkLabel||'0 B'} · 快照 ${cs.snapshotLabel||'0 B'} · 临时 ${cs.mediaTempLabel||'0 B'}）`;\n"
                + "if(cp.autoMode!=null)$('cacheAutoSel').value=String(cp.autoMode);\n"
                + "if(cp.limitMb!=null)$('cacheLimitSel').value=String(cp.limitMb);}\n"
                + "$('btnCleanCache').onclick=async()=>{try{toast('正在清理缓存…');const r=await api('clean',{action:'caches',category:'all'});toast(r.message||'缓存已清理');await loadState();}catch(e){toast(e.message,true);}};\n"
                + "async function saveCachePolicy(){try{const r=await api('clean',{action:'cachePolicy',autoMode:Number($('cacheAutoSel').value),limitMb:Number($('cacheLimitSel').value)});toast(r.message||'缓存策略已保存 ✓');await loadState();}catch(e){toast(e.message,true);}}\n"
                + "$('cacheAutoSel').onchange=saveCachePolicy;\n"
                + "$('cacheLimitSel').onchange=saveCachePolicy;\n"
                + "$('btnCleanSearch').onclick=async()=>{try{const r=await api('clean',{action:'searchHistory'});toast(r.message||'搜索记录已清空');await loadState();}catch(e){toast(e.message,true);}};\n"
                + "$('btnResetSettings').onclick=async()=>{if(!confirm('确认恢复播放与外观默认设置？（片源、历史与网盘登录不受影响）'))return;try{const r=await api('clean',{action:'resetSettings'});toast(r.message||'已恢复默认设置');await loadState();}catch(e){toast(e.message,true);}};\n"
                // --- ALL SETTINGS ---
                + "const SECTIONS=[\n"
                + "{t:'🎬 片源、搜索与直播',f:[\n"
                + "  {k:'search_threads',l:'同时搜索的来源数',type:'sel',o:[[2,'2 个 · 轻量'],[4,'4 个 · 均衡'],[6,'6 个 · 快速']]},\n"
                + "  {k:'search_timeout',l:'单个来源等待时间',type:'sel',o:[[10,'10 秒'],[20,'20 秒'],[30,'30 秒']]},\n"
                + "  {k:'native_python_enabled',l:'内置 CPython 3.11 爬虫引擎',type:'bool'},\n"
                + "  {k:'webview_js_fallback',l:'异步 JS 源 WebView 兜底引擎',type:'bool'},\n"
                + "  {k:'experimental_csp',l:'启用来源扩展 (CSP/JAR)',type:'bool'},\n"
                + "  {k:'only_allow_https_plugins',l:'仅允许 HTTPS 插件',type:'bool'},\n"
                + "  {k:'live_epg_url',l:'直播节目单 (EPG) 地址',type:'text',ph:'留空默认读取直播源自带 x-tvg-url'},\n"
                + "  {k:'live_udpxy_url',l:'组播转单播网关 (udpxy)',type:'text',ph:'填写路由器 udpxy / rtp2httpd 地址'},\n"
                + "  {k:'live_high_quality',l:'直播优先最高画质与 IPv6',type:'bool'},\n"
                + "  {k:'live_merge_sources',l:'跨源同名频道智能聚合',type:'bool'}\n"
                + "]},\n"
                + "{t:'🖼 TMDB 高清剧照与官方艺术字',tmdb:true,f:[\n"
                + "  {k:'tmdb_api_key',l:'TMDB API Key / v4 Bearer Token',type:'text',ph:'留空则使用免 Key 豆瓣/B站/必应管线'},\n"
                + "  {k:'tmdb_api_proxy',l:'TMDB API 反代域名（可选）',type:'text',ph:'留空直连官方接口（内置 DoH）'},\n"
                + "  {k:'tmdb_image_proxy',l:'TMDB 图片反代域名（可选）',type:'text',ph:'留空直连官方图床（内置 DoH）'}\n"
                + "]},\n"
                + "{t:'▶ 播放与解码设置',f:[\n"
                + "  {k:'auto_next',l:'自动播放下一集',type:'bool'},\n"
                + "  {k:'aspect',l:'画面比例',type:'sel',o:[[0,'适应'],[1,'铺满'],[2,'16:9'],[3,'4:3'],[4,'裁切填充']]},\n"
                + "  {k:'player_skip_countdown',l:'跳过片头片尾 3 秒可取消倒计时',type:'bool'},\n"
                + "  {k:'repeat_mode',l:'循环播放',type:'sel',o:[[0,'关闭'],[1,'单集循环'],[2,'列表循环']]},\n"
                + "  {k:'audio_effect',l:'音效模式',type:'sel',o:[[0,'原声'],[1,'影院'],[2,'人声清晰'],[3,'柔和低音']]},\n"
                + "  {k:'loudness_boost',l:'人声与响度增益',type:'sel',o:[[0,'关闭'],[4,'+4 dB'],[8,'+8 dB'],[12,'+12 dB']]},\n"
                + "  {k:'picture_effect',l:'画面色彩',type:'sel',o:[[0,'原始'],[1,'明亮'],[2,'影院'],[3,'柔和']]},\n"
                + "  {k:'player_engine',l:'播放器内核',type:'sel',o:[[0,'Exo (Media3 · 默认)'],[3,'MPV 高画质 (libmpv)'],[2,'IJK 兼容模式'],[1,'系统播放器']]},\n"
                + "  {k:'decoder_mode',l:'解码方式',type:'sel',o:[[0,'自动'],[1,'硬件解码'],[2,'软件解码优先']]},\n"
                + "  {k:'video_output',l:'画面输出',type:'sel',o:[[0,'保真输出 · HDR 流畅优先'],[1,'兼容输出 · 支持调色']]},\n"
                + "  {k:'tunneled_playback',l:'4K HDR 隧道模式',type:'bool'},\n"
                + "  {k:'hdr_tone_mapping',l:'MPV HDR 自动峰值色调映射',type:'bool'},\n"
                + "  {k:'anime4k_enabled',l:'MPV Anime4K 实时超分滤镜',type:'bool'},\n"
                + "  {k:'hls_proxy_enabled',l:'HLS 伪装分片实时修正代理',type:'bool'},\n"
                + "  {k:'hls_ad_strip',l:'HLS 点播广告分段启发式过滤',type:'bool'},\n"
                + "  {k:'media_cache_mb',l:'直链本地分块缓存',type:'sel',o:[[0,'关闭'],[128,'128 MB'],[256,'256 MB（默认）'],[512,'512 MB'],[1024,'1024 MB']]},\n"
                + "  {k:'buffer_seconds',l:'网络缓冲时长',type:'sel',o:[[15,'15 秒 · 省内存'],[30,'30 秒 · 均衡'],[50,'50 秒 · 抗波动']]},\n"
                + "  {k:'software_audio',l:'优先使用兼容音频解码',type:'bool'},\n"
                + "  {k:'prefer_aac',l:'优先选择 AAC 音轨',type:'bool'}\n"
                + "]},\n"
                + "{t:'💬 字幕与弹幕设置',f:[\n"
                + "  {k:'danmaku_default',l:'自动加载片源自带弹幕',type:'bool'},\n"
                + "  {k:'danmu_enabled',l:'启用自定义弹幕服务匹配',type:'bool'},\n"
                + "  {k:'danmu_server_urls',l:'自定义弹幕服务地址（可留空）',type:'text',ph:'多个地址可用逗号或换行分隔'},\n"
                + "  {k:'danmu_display_area',l:'弹幕显示区域',type:'sel',o:[['0.25','1/4 屏'],['0.5','半屏'],['0.75','3/4 屏'],['1.0','全屏']]},\n"
                + "  {k:'danmu_font_size',l:'弹幕字号',type:'sel',o:[[20,'小 (20)'],[24,'标准 (24)'],[28,'大 (28)'],[32,'特大 (32)']]},\n"
                + "  {k:'danmu_opacity',l:'弹幕透明度',type:'sel',o:[['0.4','40%'],['0.65','65%'],['0.85','85%'],['1.0','100%']]},\n"
                + "  {k:'danmu_max_rows',l:'弹幕同屏上限行数',type:'sel',o:[[3,'3 行'],[5,'5 行'],[6,'6 行'],[8,'8 行']]},\n"
                + "  {k:'danmu_show_scroll',l:'显示滚动弹幕',type:'bool'},\n"
                + "  {k:'danmu_show_top',l:'显示顶部弹幕',type:'bool'},\n"
                + "  {k:'danmu_show_bottom',l:'显示底部弹幕',type:'bool'},\n"
                + "  {k:'subtitle_size',l:'字幕字号 (20~90)',type:'num',min:20,max:90},\n"
                + "  {k:'subtitle_bottom',l:'字幕底部高度 dp (0~120)',type:'num',min:0,max:120},\n"
                + "  {k:'subtitle_style',l:'字幕样式预设',type:'sel',o:[[0,'默认白字黑边'],[1,'半透明底框'],[2,'高对比黑底'],[3,'影院暖黄'],[4,'柔光浅灰'],[5,'极简无框'],[6,'大字清晰'],[7,'夜间低亮']]},\n"
                + "  {k:'audio_track_preference',l:'默认音轨偏好',type:'sel',o:[[0,'智能默认（避开解说音轨）'],[1,'优先中文 / 国语'],[2,'优先原声 / 片源默认']]}\n"
                + "]},\n"
                + "{t:'🎨 外观、背景与遥控设置',f:[\n"
                + "  {k:'tv_bg_mode',l:'首页背景模式',type:'sel',o:[[0,'影院动态柔光（推荐）'],[1,'深邃纯黑影院'],[2,'双色自定义柔光'],[3,'自定义壁纸']]},\n"
                + "  {k:'tv_glow_preset',l:'柔光主题预设',type:'sel',o:[[0,'深海极光'],[1,'琥珀暖金'],[2,'松霜墨绿'],[3,'暮霞紫韵'],[4,'星辰银灰'],[5,'自定义配色']]},\n"
                + "  {k:'tv_ambient_percent',l:'环境光氛围强度 % (0~100)',type:'num',min:0,max:100},\n"
                + "  {k:'tv_player_style',l:'播放界面样式',type:'sel',o:[[0,'极简无框影院（默认）'],[1,'专业双层仪表面板']]},\n"
                + "  {k:'ui_scale_percent',l:'全局界面大小',type:'sel',o:[[100,'标准 · 100%'],[110,'放大 · 110%'],[120,'更大 · 120%']]},\n"
                + "  {k:'nav_scale_percent',l:'导航栏字体与按钮大小',type:'sel',o:[[85,'紧凑 · 85%'],[100,'标准 · 100%'],[115,'偏大 · 115%'],[130,'大号 · 130%'],[140,'特大 · 140%']]},\n"
                + "  {k:'home_columns',l:'首页每行海报数量',type:'sel',o:[[5,'5 张 · 舒展'],[6,'6 张'],[7,'7 张'],[8,'8 张']]},\n"
                + "  {k:'tv_glass_tier',l:'界面毛玻璃质感分级',type:'sel',o:[[0,'自动推荐'],[1,'影院通透玻璃'],[2,'平衡柔光玻璃'],[3,'极简高对比（省电）']]},\n"
                + "  {k:'tv_focus_sound',l:'遥控焦点轻触音效',type:'bool'},\n"
                + "  {k:'reduced_transparency',l:'减少透明效果',type:'bool'},\n"
                + "  {k:'startup_animation',l:'开屏动画',type:'bool'},\n"
                + "  {k:'reduced',l:'减少动态效果',type:'bool'},\n"
                + "  {k:'tv_player_top_right_hud',l:'播放中右上角显示进度与时间',type:'bool'},\n"
                + "  {k:'player_slim_progress',l:'播放中底部细进度条',type:'bool'},\n"
                + "  {k:'player_start_spec_hud',l:'起播画质规格提示',type:'bool'}\n"
                + "]},\n"
                + "{t:'🧹 内置缓存管理、云同步与软件更新',f:[\n"
                + "  {k:'cache_auto_mode',l:'自动清理缓存策略',type:'sel',o:[[0,'关闭自动清理'],[1,'超限时自动清理（推荐）'],[2,'每次启动自动清理'],[3,'每 3 天自动清理'],[4,'每 7 天自动清理']]},\n"
                + "  {k:'cache_limit_mb',l:'缓存空间上限',type:'sel',o:[[64,'64 MB'],[128,'128 MB'],[256,'256 MB（默认）'],[512,'512 MB'],[1024,'1024 MB'],[0,'不限容量']]},\n"
                + "  {k:'webdav_url',l:'WebDAV 服务地址',type:'text',ph:'留空表示未启用 WebDAV 同步'},\n"
                + "  {k:'webdav_user',l:'WebDAV 用户名',type:'text',ph:'账号'},\n"
                + "  {k:'webdav_pass',l:'WebDAV 密码 / 应用专用密码',type:'pass',ph:'留空保持原密码不变'},\n"
                + "  {k:'webdav_auto',l:'自动云同步观看历史与收藏',type:'bool'},\n"
                + "  {k:'update_mode',l:'软件自动更新策略',type:'sel',o:[['notify','自动检查并提醒'],['download','自动下载后提醒'],['off','仅手动检查']]}\n"
                + "]}\n"
                + "];\n"
                + "function renderSettings(){const s=ST.settings||{};const host=$('settingsHost');host.innerHTML='';\n"
                + "SECTIONS.forEach(sec=>{const card=document.createElement('div');card.className='card';card.innerHTML=`<div class='cttl'>${esc(sec.t)}</div>`;\n"
                + "sec.f.forEach(f=>{const val=s[f.k];if(f.type==='bool'){const d=document.createElement('div');d.className='frow';d.innerHTML=`<div class='flbl'>${esc(f.l)}</div><input type='checkbox' class='sw' data-k='${f.k}' ${val?'checked':''}/>`;card.appendChild(d);}\n"
                + "else if(f.type==='sel'){const d=document.createElement('div');d.className='frow';const opts=f.o.map(([v,lbl])=>`<option value='${esc(v)}' ${String(val)===String(v)?'selected':''}>${esc(lbl)}</option>`).join('');d.innerHTML=`<div class='flbl'>${esc(f.l)}</div><select class='sel' style='width:180px' data-k='${f.k}'>${opts}</select>`;card.appendChild(d);}\n"
                + "else{const d=document.createElement('div');d.className='fgrp';const tp=f.type==='num'?'number':(f.type==='pass'?'password':'text');const vStr=f.type==='pass'?'':(val==null?'':String(val));d.innerHTML=`<label class='flbl'>${esc(f.l)}</label><input class='inp' type='${tp}' data-k='${f.k}' value='${esc(vStr)}' placeholder='${esc(f.ph||'')}' ${f.min!=null?'min=\"'+f.min+'\"':''} ${f.max!=null?'max=\"'+f.max+'\"':''}/>`;card.appendChild(d);}});\n"
                + "if(sec.tmdb){const row=document.createElement('div');row.className='btns';row.style.marginTop='10px';row.innerHTML=`<button class='btn acc sm' id='btnTestTmdb'>测试 TMDB 连接与 DoH 解析</button><span class='smeta' id='tmdbTestOut'></span>`;card.appendChild(row);\n"
                + "row.querySelector('#btnTestTmdb').onclick=async()=>{const k=card.querySelector('[data-k=tmdb_api_key]').value.trim();const p=card.querySelector('[data-k=tmdb_api_proxy]').value.trim();const out=row.querySelector('#tmdbTestOut');if(!k){out.textContent='请先填写 API Key';return;}out.textContent='测试中…';try{const r=await api('tmdb/test',{apiKey:k,apiProxy:p});out.textContent=r.connected?'✓ 连接正常':'✕ 连接失败，请检查 Key 或反代';toast(r.connected?'TMDB 连接成功 ✓':'TMDB 连接失败',!r.connected);}catch(e){out.textContent='✕ '+e.message;}};}\n"
                + "host.appendChild(card);});}\n"
                + "$('btnSaveSettings').onclick=async()=>{const payload={};document.querySelectorAll('#settingsHost [data-k]').forEach(el=>{const k=el.dataset.k;if(el.type==='checkbox')payload[k]=!!el.checked;else if(el.type==='password'){if(el.value)payload[k]=el.value;}else if(el.type==='number')payload[k]=Number(el.value);else payload[k]=el.value;});try{const r=await api('settings',payload);toast(r.message||'全部设置已保存到电视 ✓');await loadState();}catch(e){toast('保存失败：'+e.message,true);}};\n"
                + "$('btnRefreshAll').onclick=()=>loadState();\n"
                + "loadState();\n";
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
