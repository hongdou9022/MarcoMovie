package com.pilipala.marcomovie;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;

public final class CastSearchAndPickerChecks {
    private static int passed;

    private static void check(boolean ok, String label) {
        if (!ok) {
            throw new AssertionError("FAIL: " + label);
        }
        passed++;
    }

    private static String rawHttp(int port, String rawRequest) throws Exception {
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.setSoTimeout(5000);
            OutputStream out = s.getOutputStream();
            out.write(rawRequest.getBytes(StandardCharsets.UTF_8));
            out.flush();
            InputStream in = s.getInputStream();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) != -1) {
                buf.write(b, 0, n);
            }
            return new String(buf.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void testSourcePickerEdits() throws Exception {
        String rawCfg =
                "{\"sites\":["
                        + "{\"key\":\"alpha\",\"name\":\"一号源\",\"type\":1,\"api\":\"https://alpha.example/api.php/provide/vod/\",\"searchable\":1},"
                        + "{\"key\":\"beta\",\"name\":\"二号源\",\"type\":1,\"api\":\"https://beta.example/api.php/provide/vod/\",\"searchable\":1},"
                        + "{\"key\":\"legacy_jar\",\"name\":\"未兼容插件\",\"type\":3,\"api\":\"csp_LegacyJar\",\"searchable\":1}"
                        + "]}";
        Cms.Config cfg = Cms.parseConfig(rawCfg, "https://sub.example/config.json");
        check(cfg.sites.size() == 3, "initial parsed sites count == 3");

        String alphaId = cfg.sites.get(0).siteId();
        String betaId = cfg.sites.get(1).siteId();
        String jarId = cfg.sites.get(2).siteId();

        JSONObject saved = new JSONObject();
        JSONObject overrides = new JSONObject();
        overrides.put(alphaId, new JSONObject().put("group", "主力4K"));
        overrides.put(
                jarId,
                new JSONObject()
                        .put("name", "修复直连源")
                        .put("group", "备用源")
                        .put("api", "https://repaired.example/api.php/provide/vod/")
                        .put("playUrl", "https://parser.example/?url=")
                        .put("ext", "{\"token\":\"xyz\"}")
                        .put("searchable", false));
        saved.put("overrides", overrides);
        saved.put("removed", new JSONArray().put(betaId));
        saved.put("order", new JSONArray().put(jarId).put(alphaId));

        SourcePicker.applyEditsToConfig(cfg, saved);
        check(cfg.sites.size() == 2, "removed site filtered out");
        Cms.Site first = cfg.sites.get(0);
        Cms.Site second = cfg.sites.get(1);
        check("修复直连源".equals(first.name), "edited site moved first and renamed");
        check("备用源".equals(first.group), "edited site custom group applied");
        check(
                "https://repaired.example/api.php/provide/vod/".equals(first.api),
                "edited site api applied");
        check(
                "csp_LegacyJar".equals(first.originalApi),
                "originalApi preserved for stable identity");
        check(first.siteId().equals(jarId), "siteId remains stable after api override");
        check(first.type == 1, "http JSON CMS api override upgrades site type to 1");
        check(
                "https://parser.example/?url=".equals(first.playUrl) && first.requiresParser,
                "playUrl override applied");
        check(
                first.ext instanceof JSONObject && !first.searchable,
                "JSON ext and searchable override applied");
        check("主力4K".equals(second.group), "alpha group override applied");

        // Re-parse fresh subscription and re-apply same saved profile -> edits survive subscription
        // refresh
        Cms.Config refreshed = Cms.parseConfig(rawCfg, "https://sub.example/config.json");
        SourcePicker.applyEditsToConfig(refreshed, saved);
        check(
                refreshed.sites.size() == 2
                        && "修复直连源".equals(refreshed.sites.get(0).name)
                        && "主力4K".equals(refreshed.sites.get(1).group),
                "overrides and deletions survive subscription refresh");
    }

    private static void testSearchInputServer() throws Exception {
        final AtomicReference<String> pushedKw = new AtomicReference<>("");
        final AtomicBoolean pushedSubmit = new AtomicBoolean(false);
        try (SearchInputServer srv =
                new SearchInputServer(
                        new SearchInputServer.Listener() {
                            @Override
                            public void onKeyword(String keyword, boolean submitNow) {
                                pushedKw.set(keyword);
                                pushedSubmit.set(submitNow);
                            }

                            @Override
                            public List<String> recentKeywords() {
                                return Arrays.asList("流浪地球", "三体");
                            }

                            @Override
                            public String currentKeyword() {
                                return "初始词";
                            }
                        },
                        60000L,
                        new InetSocketAddress("127.0.0.1", 0))) {
            int port = srv.port();
            String host = "127.0.0.1:" + port;

            // 1. Wrong token -> 404
            String r404 =
                    rawHttp(port, "GET /search/wrongtoken HTTP/1.1\r\nHost: " + host + "\r\n\r\n");
            check(
                    r404.startsWith("HTTP/1.1 404 "),
                    "SearchInputServer rejects wrong token with 404");

            // 2. Wrong Host header (DNS rebinding guard) -> 403
            String rBadHost =
                    rawHttp(port, "GET " + srv.path + " HTTP/1.1\r\nHost: evil.example\r\n\r\n");
            check(
                    rBadHost.startsWith("HTTP/1.1 403 "),
                    "SearchInputServer blocks DNS rebinding Host with 403");

            // 3. Valid GET page & state
            String rPage =
                    rawHttp(port, "GET " + srv.path + " HTTP/1.1\r\nHost: " + host + "\r\n\r\n");
            check(
                    rPage.startsWith("HTTP/1.1 200 ") && rPage.contains("流浪地球"),
                    "SearchInputServer renders mobile input HTML with history chips");

            // 4. Cross-site POST blocked by Sec-Fetch-Site & Origin
            String body = "{\"keyword\":\"黑客帝国\",\"submit\":true}";
            byte[] bodyBytes = body.getBytes(StandardCharsets.UTF_8);
            String rCsrf =
                    rawHttp(
                            port,
                            "POST "
                                    + srv.path
                                    + "/push HTTP/1.1\r\nHost: "
                                    + host
                                    + "\r\nSec-Fetch-Site: cross-site\r\nContent-Type: application/json\r\nContent-Length: "
                                    + bodyBytes.length
                                    + "\r\n\r\n"
                                    + body);
            check(rCsrf.startsWith("HTTP/1.1 403 "), "SearchInputServer blocks cross-site POST");

            // 5. Valid same-origin JSON push + 80-codepoint truncation
            StringBuilder longKw = new StringBuilder();
            for (int i = 0; i < 100; i++) longKw.append("剧");
            String okBody =
                    new JSONObject()
                            .put("keyword", longKw.toString())
                            .put("submit", true)
                            .toString();
            byte[] okBytes = okBody.getBytes(StandardCharsets.UTF_8);
            String rPush =
                    rawHttp(
                            port,
                            "POST "
                                    + srv.path
                                    + "/push HTTP/1.1\r\nHost: "
                                    + host
                                    + "\r\nOrigin: http://"
                                    + host
                                    + "\r\nSec-Fetch-Site: same-origin\r\nContent-Type: application/json\r\nContent-Length: "
                                    + okBytes.length
                                    + "\r\n\r\n"
                                    + okBody);
            check(
                    rPush.startsWith("HTTP/1.1 200 "),
                    "SearchInputServer accepts valid same-origin push");
            check(
                    pushedKw.get().codePointCount(0, pushedKw.get().length()) == 80
                            && pushedSubmit.get(),
                    "SearchInputServer caps keyword to 80 codepoints and triggers submit");
        }

        // 6. Expired session -> 410 Gone
        try (SearchInputServer expired =
                new SearchInputServer(
                        (kw, sub) -> {}, -1000L, new InetSocketAddress("127.0.0.1", 0))) {
            int p = expired.port();
            String resp =
                    rawHttp(
                            p,
                            "GET "
                                    + expired.path
                                    + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                    + p
                                    + "\r\n\r\n");
            check(resp.startsWith("HTTP/1.1 410 "), "Expired SearchInputServer returns 410 Gone");
        }
    }

    private static void testCastServiceDlnaAndWeb() throws Exception {
        final AtomicReference<String> openedUrl = new AtomicReference<>("");
        final AtomicReference<String> openedTitle = new AtomicReference<>("");
        final AtomicReference<Map<String, String>> openedHeaders =
                new AtomicReference<>(Collections.emptyMap());
        final AtomicReference<String> transport = new AtomicReference<>("STOPPED");
        final AtomicInteger positionMs = new AtomicInteger(12000);
        final AtomicInteger volumePct = new AtomicInteger(60);
        final AtomicBoolean muted = new AtomicBoolean(false);

        CastService.Bridge bridge =
                new CastService.Bridge() {
                    @Override
                    public void openMedia(
                            String url, String title, Map<String, String> headers, int startMs) {
                        openedUrl.set(url);
                        openedTitle.set(title);
                        openedHeaders.set(headers);
                        transport.set("PLAYING");
                    }

                    @Override
                    public void resume() {
                        transport.set("PLAYING");
                    }

                    @Override
                    public void pause() {
                        transport.set("PAUSED_PLAYBACK");
                    }

                    @Override
                    public void stop() {
                        transport.set("STOPPED");
                    }

                    @Override
                    public void seekTo(int posMs) {
                        positionMs.set(posMs);
                    }

                    @Override
                    public int positionMs() {
                        return positionMs.get();
                    }

                    @Override
                    public int durationMs() {
                        return 3600000;
                    }

                    @Override
                    public String transportState() {
                        return transport.get();
                    }

                    @Override
                    public int getVolumePercent() {
                        return volumePct.get();
                    }

                    @Override
                    public void setVolumePercent(int percent) {
                        volumePct.set(percent);
                    }

                    @Override
                    public boolean isMuted() {
                        return muted.get();
                    }

                    @Override
                    public void setMuted(boolean m) {
                        muted.set(m);
                    }
                };

        try (CastService cast =
                new CastService(
                        "12345678-1234-1234-1234-123456789abc",
                        "客厅测试电视",
                        "10.0.0.8",
                        bridge,
                        false,
                        new InetSocketAddress("127.0.0.1", 0))) {
            int port = cast.httpSocket.getLocalPort();
            String host = "127.0.0.1:" + port;

            // 1. DLNA device description XML
            String devXml =
                    rawHttp(port, "GET /dlna/device.xml HTTP/1.1\r\nHost: " + host + "\r\n\r\n");
            check(
                    devXml.startsWith("HTTP/1.1 200 ")
                            && devXml.contains("客厅测试电视")
                            && devXml.contains("urn:schemas-upnp-org:device:MediaRenderer:1"),
                    "DLNA device.xml exposes MediaRenderer:1 and friendlyName");

            // 2. Browser cross-origin UPnP request blocked with 403
            String dlnaBrowserBlocked =
                    rawHttp(
                            port,
                            "GET /dlna/device.xml HTTP/1.1\r\nHost: "
                                    + host
                                    + "\r\nOrigin: https://evil.example\r\n\r\n");
            check(
                    dlnaBrowserBlocked.startsWith("HTTP/1.1 403 "),
                    "DLNA blocks browser Origin header to prevent LAN UPnP CSRF");

            // 3. XXE DOCTYPE / ENTITY payload rejected with 400
            String xxeSoap =
                    "<?xml version=\"1.0\"?><!DOCTYPE foo [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]>"
                            + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body>&xxe;</s:Body></s:Envelope>";
            byte[] xxeBytes = xxeSoap.getBytes(StandardCharsets.UTF_8);
            String rXxe =
                    rawHttp(
                            port,
                            "POST /dlna/control/AVTransport HTTP/1.1\r\nHost: "
                                    + host
                                    + "\r\nSOAPAction: \"urn:schemas-upnp-org:service:AVTransport:1#Stop\""
                                    + "\r\nContent-Type: text/xml\r\nContent-Length: "
                                    + xxeBytes.length
                                    + "\r\n\r\n"
                                    + xxeSoap);
            check(rXxe.startsWith("HTTP/1.1 400 "), "DLNA SOAP parser blocks XXE DOCTYPE payloads");

            // 4. SSRF loopback / file:// URI rejected in SetAVTransportURI
            String ssrfSoap =
                    "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                            + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\">"
                            + "<s:Body><u:SetAVTransportURI xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">"
                            + "<InstanceID>0</InstanceID><CurrentURI>http://127.0.0.1:8080/secret.m3u8</CurrentURI>"
                            + "<CurrentURIMetaData></CurrentURIMetaData></u:SetAVTransportURI></s:Body></s:Envelope>";
            byte[] ssrfBytes = ssrfSoap.getBytes(StandardCharsets.UTF_8);
            String rSsrf =
                    rawHttp(
                            port,
                            "POST /dlna/control/AVTransport HTTP/1.1\r\nHost: "
                                    + host
                                    + "\r\nSOAPAction: \"urn:schemas-upnp-org:service:AVTransport:1#SetAVTransportURI\""
                                    + "\r\nContent-Type: text/xml\r\nContent-Length: "
                                    + ssrfBytes.length
                                    + "\r\n\r\n"
                                    + ssrfSoap);
            check(
                    rSsrf.startsWith("HTTP/1.1 500 "),
                    "DLNA SetAVTransportURI rejects loopback SSRF URL");

            // 5. Valid DLNA SetAVTransportURI with DIDL-Lite metadata + Play + Seek +
            // GetPositionInfo + SetVolume
            String didl =
                    "&lt;DIDL-Lite xmlns:dc=&quot;http://dc.example/elements/1.1/&quot;&gt;"
                            + "&lt;item&gt;&lt;dc:title&gt;星际穿越 4K&lt;/dc:title&gt;&lt;/item&gt;&lt;/DIDL-Lite&gt;";
            String setUriSoap =
                    "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                            + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\">"
                            + "<s:Body><u:SetAVTransportURI xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">"
                            + "<InstanceID>0</InstanceID>"
                            + "<CurrentURI>https://cdn.example/interstellar/master.m3u8</CurrentURI>"
                            + "<CurrentURIMetaData>"
                            + didl
                            + "</CurrentURIMetaData></u:SetAVTransportURI></s:Body></s:Envelope>";
            byte[] setUriBytes = setUriSoap.getBytes(StandardCharsets.UTF_8);
            String rSetUri =
                    rawHttp(
                            port,
                            "POST /dlna/control/AVTransport HTTP/1.1\r\nHost: "
                                    + host
                                    + "\r\nSOAPAction: \"urn:schemas-upnp-org:service:AVTransport:1#SetAVTransportURI\""
                                    + "\r\nContent-Type: text/xml\r\nContent-Length: "
                                    + setUriBytes.length
                                    + "\r\n\r\n"
                                    + setUriSoap);
            check(
                    rSetUri.startsWith("HTTP/1.1 200 ")
                            && "https://cdn.example/interstellar/master.m3u8"
                                    .equals(openedUrl.get())
                            && "星际穿越 4K".equals(openedTitle.get()),
                    "DLNA SetAVTransportURI extracts DIDL title and opens stream");

            String seekSoap =
                    "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                            + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\">"
                            + "<s:Body><u:Seek xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">"
                            + "<InstanceID>0</InstanceID><Unit>REL_TIME</Unit><Target>00:15:30</Target>"
                            + "</u:Seek></s:Body></s:Envelope>";
            byte[] seekBytes = seekSoap.getBytes(StandardCharsets.UTF_8);
            String rSeek =
                    rawHttp(
                            port,
                            "POST /dlna/control/AVTransport HTTP/1.1\r\nHost: "
                                    + host
                                    + "\r\nSOAPAction: \"urn:schemas-upnp-org:service:AVTransport:1#Seek\""
                                    + "\r\nContent-Type: text/xml\r\nContent-Length: "
                                    + seekBytes.length
                                    + "\r\n\r\n"
                                    + seekSoap);
            check(
                    rSeek.startsWith("HTTP/1.1 200 ") && positionMs.get() == 930000,
                    "DLNA Seek REL_TIME 00:15:30 seeks to 930000ms");

            String posSoap =
                    "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                            + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\">"
                            + "<s:Body><u:GetPositionInfo xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">"
                            + "<InstanceID>0</InstanceID></u:GetPositionInfo></s:Body></s:Envelope>";
            byte[] posBytes = posSoap.getBytes(StandardCharsets.UTF_8);
            String rPos =
                    rawHttp(
                            port,
                            "POST /dlna/control/AVTransport HTTP/1.1\r\nHost: "
                                    + host
                                    + "\r\nSOAPAction: \"urn:schemas-upnp-org:service:AVTransport:1#GetPositionInfo\""
                                    + "\r\nContent-Type: text/xml\r\nContent-Length: "
                                    + posBytes.length
                                    + "\r\n\r\n"
                                    + posSoap);
            check(
                    rPos.contains("<RelTime>00:15:30</RelTime>")
                            && rPos.contains("<TrackDuration>01:00:00</TrackDuration>"),
                    "DLNA GetPositionInfo reports formatted RelTime and TrackDuration");

            // 6. Token-scoped QR Web Cast push + headers + volume control
            String webPlayJson =
                    new JSONObject()
                            .put("action", "play")
                            .put("url", "https://live.example/channel1.m3u8")
                            .put("title", "网页直投测试")
                            .put("referer", "https://live.example/")
                            .toString();
            byte[] webPlayBytes = webPlayJson.getBytes(StandardCharsets.UTF_8);
            String rWebPlay =
                    rawHttp(
                            port,
                            "POST "
                                    + cast.webCastPath
                                    + "/api HTTP/1.1\r\nHost: "
                                    + host
                                    + "\r\nOrigin: http://"
                                    + host
                                    + "\r\nSec-Fetch-Site: same-origin\r\nContent-Type: application/json\r\nContent-Length: "
                                    + webPlayBytes.length
                                    + "\r\n\r\n"
                                    + webPlayJson);
            check(
                    rWebPlay.startsWith("HTTP/1.1 200 ")
                            && "https://live.example/channel1.m3u8".equals(openedUrl.get())
                            && "网页直投测试".equals(openedTitle.get())
                            && "https://live.example/".equals(openedHeaders.get().get("Referer")),
                    "QR Web Cast API pushes URL, title, and Referer header to bridge");
        }
    }

    private static void testWallpaperUploadServer() throws Exception {
        java.util.concurrent.atomic.AtomicReference<byte[]> receivedBytes =
                new java.util.concurrent.atomic.AtomicReference<>();
        try (WallpaperUploadServer server =
                new WallpaperUploadServer(
                        bytes -> receivedBytes.set(bytes),
                        60_000L,
                        new java.net.InetSocketAddress("127.0.0.1", 0))) {
            int port = server.socket.getLocalPort();
            String path = server.path;
            String host = "127.0.0.1:" + port;

            String html = rawHttp(port, "GET " + path + " HTTP/1.1\r\nHost: " + host + "\r\n\r\n");
            check(
                    html.startsWith("HTTP/1.1 200 ") && html.contains("Marco Movie"),
                    "WallpaperUploadServer serves mobile upload page for valid token");

            String wrongTok =
                    rawHttp(
                            port,
                            "GET /wallpaper/00000000000000000000000000000000 HTTP/1.1\r\nHost: "
                                    + host
                                    + "\r\n\r\n");
            check(
                    wrongTok.startsWith("HTTP/1.1 404 "),
                    "WallpaperUploadServer rejects wrong token with 404");

            String notImgStr = "not-an-image-payload-0123456789";
            byte[] notImg = notImgStr.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            String badOrigin =
                    rawHttp(
                            port,
                            "POST "
                                    + path
                                    + " HTTP/1.1\r\nHost: "
                                    + host
                                    + "\r\nOrigin: http://evil.invalid\r\nContent-Length: "
                                    + notImg.length
                                    + "\r\n\r\n"
                                    + notImgStr);
            check(
                    badOrigin.startsWith("HTTP/1.1 403 "),
                    "WallpaperUploadServer rejects cross-origin POST with 403");

            String tooSmall =
                    rawHttp(
                            port,
                            "POST "
                                    + path
                                    + " HTTP/1.1\r\nHost: "
                                    + host
                                    + "\r\nOrigin: http://"
                                    + host
                                    + "\r\nContent-Length: 5\r\n\r\nhello");
            check(
                    tooSmall.startsWith("HTTP/1.1 413 "),
                    "WallpaperUploadServer rejects tiny payload with 413");

            String badMagic =
                    rawHttp(
                            port,
                            "POST "
                                    + path
                                    + " HTTP/1.1\r\nHost: "
                                    + host
                                    + "\r\nOrigin: http://"
                                    + host
                                    + "\r\nContent-Length: "
                                    + notImg.length
                                    + "\r\n\r\n"
                                    + notImgStr);
            check(
                    badMagic.startsWith("HTTP/1.1 415 "),
                    "WallpaperUploadServer rejects non-image magic bytes with 415");

            byte[] pngPayload =
                    new byte[] {
                        (byte) 0x89,
                        0x50,
                        0x4E,
                        0x47,
                        0x0D,
                        0x0A,
                        0x1A,
                        0x0A,
                        0x00,
                        0x00,
                        0x00,
                        0x0D,
                        0x49,
                        0x48,
                        0x44,
                        0x52,
                        0x00,
                        0x00,
                        0x00,
                        0x01
                    };
            try (java.net.Socket s = new java.net.Socket("127.0.0.1", port)) {
                s.setSoTimeout(3000);
                java.io.OutputStream os = s.getOutputStream();
                String hdr =
                        "POST "
                                + path
                                + " HTTP/1.1\r\nHost: "
                                + host
                                + "\r\nOrigin: http://"
                                + host
                                + "\r\nContent-Type: image/png\r\nContent-Length: "
                                + pngPayload.length
                                + "\r\nConnection: close\r\n\r\n";
                os.write(hdr.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                os.write(pngPayload);
                os.flush();
                java.io.ByteArrayOutputStream resp = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[1024];
                int n;
                while ((n = s.getInputStream().read(buf)) != -1) resp.write(buf, 0, n);
                String ok = resp.toString("UTF-8");
                check(
                        ok.startsWith("HTTP/1.1 200 ")
                                && receivedBytes.get() != null
                                && receivedBytes.get().length == pngPayload.length,
                        "WallpaperUploadServer accepts valid PNG upload and delivers bytes");
            }
        }
    }

    public static void main(String[] args) throws Exception {
        // Frozen 55799fd backup/reset contract, plus reviewed V17 & TV background/live preferences.
        // Compare identities, not just a count: a removed legacy key must fail too.
        List<String> expectedKeys =
                Arrays.asList(
                        "ui_scale_percent",
                        "nav_scale_percent",
                        "tv_dock_position",
                        "tv_player_style",
                        "startup_animation",
                        "show_hero_banner",
                        "home_ambient",
                        "home_columns",
                        "home_rows",
                        "home_sections",
                        "wallpaper_enabled",
                        "wallpaper_dim",
                        "reduced",
                        "reduced_transparency",
                        "player_engine",
                        "video_output",
                        "decoder_mode",
                        "software_audio",
                        "prefer_aac",
                        "tunneled_playback",
                        "aspect",
                        "buffer_seconds",
                        "play_speed",
                        "auto_next",
                        "repeat_mode",
                        "skip_intro",
                        "skip_outro",
                        "subtitle_size",
                        "subtitle_bottom",
                        "subtitle_style",
                        "subtitle_weight",
                        "subtitle_offset_x",
                        "danmaku_default",
                        "picture_effect",
                        "audio_effect",
                        "search_threads",
                        "search_timeout",
                        "episodes_descending",
                        "tv_navigation_mode",
                        "tv_ambient_percent",
                        "tv_bg_mode",
                        "tv_glow_preset",
                        "tv_glow_color_left",
                        "tv_glow_color_right",
                        "live_high_quality",
                        "live_merge_sources");
        java.util.Set<String> actualKeys = new java.util.HashSet<>(Arrays.asList(Prefs.KEYS));
        check(actualKeys.size() == Prefs.KEYS.length, "preference export/reset keys are unique");
        check(
                actualKeys.equals(new java.util.HashSet<>(expectedKeys)),
                "legacy preference identities preserved with reviewed V17, TV glow, and Live HD additions");
        testSourcePickerEdits();
        testSearchInputServer();
        testWallpaperUploadServer();
        testCastServiceDlnaAndWeb();
        testLanCastMediaRelayAndPrepareTarget();
        testDlnaDiscoverySoapAndRelayHardening();
        System.out.println(
                "PASS " + passed + " Cast, Search QR, Wallpaper QR & SourcePicker checks");
    }

    private static void testLanCastMediaRelayAndPrepareTarget() throws Exception {
        final byte[] videoBytes = new byte[4096];
        for (int i = 0; i < videoBytes.length; i++) {
            videoBytes[i] = (byte) (i & 0xFF);
        }
        final byte[] segBytes =
                "MPEGTS-SEGMENT-PAYLOAD-1234567890".getBytes(StandardCharsets.UTF_8);
        final byte[] keyBytes = "1234567890abcdef".getBytes(StandardCharsets.UTF_8);
        final java.util.concurrent.atomic.AtomicReference<String> seenReferer =
                new java.util.concurrent.atomic.AtomicReference<>("");
        final java.util.concurrent.atomic.AtomicReference<String> seenCookie =
                new java.util.concurrent.atomic.AtomicReference<>("");

        com.sun.net.httpserver.HttpServer upstream =
                com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        final int upPort = upstream.getAddress().getPort();
        upstream.createContext(
                "/",
                ex -> {
                    try {
                        String path = ex.getRequestURI().getPath();
                        String ref = ex.getRequestHeaders().getFirst("Referer");
                        String cookie = ex.getRequestHeaders().getFirst("Cookie");
                        if (ref != null) seenReferer.set(ref);
                        if (cookie != null) seenCookie.set(cookie);

                        if ("/protected.mp4".equals(path)) {
                            if (!"https://auth.example/".equals(ref) || !"sid=ok".equals(cookie)) {
                                ex.sendResponseHeaders(403, -1);
                                return;
                            }
                            ex.getResponseHeaders().set("Content-Type", "video/mp4");
                            String rng = ex.getRequestHeaders().getFirst("Range");
                            if (rng != null && rng.startsWith("bytes=10-25")) {
                                ex.getResponseHeaders()
                                        .set("Content-Range", "bytes 10-25/" + videoBytes.length);
                                ex.sendResponseHeaders(206, 16);
                                try (OutputStream os = ex.getResponseBody()) {
                                    os.write(videoBytes, 10, 16);
                                }
                                return;
                            }
                            if ("HEAD".equalsIgnoreCase(ex.getRequestMethod())) {
                                ex.getResponseHeaders()
                                        .set("Content-Length", String.valueOf(videoBytes.length));
                                ex.sendResponseHeaders(200, -1);
                                return;
                            }
                            ex.sendResponseHeaders(200, videoBytes.length);
                            try (OutputStream os = ex.getResponseBody()) {
                                os.write(videoBytes);
                            }
                            return;
                        }
                        if ("/local/master.m3u8".equals(path)) {
                            String m3u =
                                    "#EXTM3U\n"
                                            + "#EXT-X-VERSION:3\n"
                                            + "#EXT-X-KEY:METHOD=AES-128,URI=\"http://127.0.0.1:"
                                            + upPort
                                            + "/local/enc.key\"\n"
                                            + "#EXTINF:5.0,\n"
                                            + "seg0.ts\n"
                                            + "#EXT-X-ENDLIST\n";
                            byte[] m3uBytes = m3u.getBytes(StandardCharsets.UTF_8);
                            ex.getResponseHeaders()
                                    .set("Content-Type", "application/vnd.apple.mpegurl");
                            ex.sendResponseHeaders(200, m3uBytes.length);
                            try (OutputStream os = ex.getResponseBody()) {
                                os.write(m3uBytes);
                            }
                            return;
                        }
                        if ("/local/enc.key".equals(path)) {
                            ex.sendResponseHeaders(200, keyBytes.length);
                            try (OutputStream os = ex.getResponseBody()) {
                                os.write(keyBytes);
                            }
                            return;
                        }
                        if ("/local/seg0.ts".equals(path)) {
                            ex.getResponseHeaders().set("Content-Type", "video/mp2t");
                            ex.sendResponseHeaders(200, segBytes.length);
                            try (OutputStream os = ex.getResponseBody()) {
                                os.write(segBytes);
                            }
                            return;
                        }
                        ex.sendResponseHeaders(404, -1);
                    } finally {
                        ex.close();
                    }
                });
        upstream.start();

        java.io.File tempDir = java.nio.file.Files.createTempDirectory("cast-relay-test-").toFile();
        java.io.File localMp4 = new java.io.File(tempDir, "offline.mp4");
        try (java.io.FileOutputStream fos = new java.io.FileOutputStream(localMp4)) {
            fos.write(videoBytes);
        }

        try (LanCastMediaRelay relay =
                new LanCastMediaRelay(new InetSocketAddress("127.0.0.1", 0), true)) {
            int relayPort = relay.getPort();
            String lanIp = "10.20.30.40";

            // 1. Direct header-free remote URL stays direct (not relayed)
            DlnaCastClient.CastTarget direct =
                    DlnaCastClient.prepareCastTarget(
                            "https://cdn.example.test/movie.mp4",
                            "",
                            Collections.emptyMap(),
                            "video/mp4",
                            "10.20.30.40",
                            relay);
            check(
                    !direct.relayed && "https://cdn.example.test/movie.mp4".equals(direct.url),
                    "Direct header-free HTTP URL casts directly without relay");

            // 2. Empty LAN IP returns clear Wi-Fi prompt when relay is required
            DlnaCastClient.CastTarget noWifi =
                    DlnaCastClient.prepareCastTarget(
                            "http://127.0.0.1:" + upPort + "/protected.mp4",
                            "",
                            Collections.emptyMap(),
                            "video/mp4",
                            "",
                            relay);
            check(
                    noWifi.url.isEmpty() && noWifi.errorMessage.contains("Wi-Fi"),
                    "Missing LAN Wi-Fi IP returns actionable prompt");

            // 3. Header-protected stream is relayed with headers + Range 206 + HEAD + revoke
            Map<String, String> authHeaders = new java.util.LinkedHashMap<>();
            authHeaders.put("Referer", "https://auth.example/");
            authHeaders.put("Cookie", "sid=ok");
            DlnaCastClient.CastTarget protectedCast =
                    DlnaCastClient.prepareCastTarget(
                            "https://cdn.example.test/protected.mp4",
                            "",
                            authHeaders,
                            "video/mp4",
                            lanIp,
                            relay);
            check(
                    protectedCast.relayed && LanCastMediaRelay.isRelayUrl(protectedCast.url),
                    "Header-protected remote URL uses LanCastMediaRelay");

            // Publish loopback protected.mp4 directly through relay for live HTTP roundtrip checks
            String relayedMp4 =
                    relay.publish(
                            lanIp,
                            "http://127.0.0.1:" + upPort + "/protected.mp4",
                            authHeaders,
                            "video/mp4");
            java.net.URI mp4Uri = java.net.URI.create(relayedMp4);
            String rangeResp =
                    rawHttp(
                            relayPort,
                            "GET "
                                    + mp4Uri.getRawPath()
                                    + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                    + relayPort
                                    + "\r\nRange: bytes=10-25\r\n\r\n");
            check(
                    rangeResp.startsWith("HTTP/1.1 206 ")
                            && "https://auth.example/".equals(seenReferer.get())
                            && "sid=ok".equals(seenCookie.get()),
                    "Relay forwards protected headers and streams 206 Partial Content");

            String wrongTok =
                    rawHttp(
                            relayPort,
                            "GET /cast-media/00000000000000000000000000000000/stream.mp4 HTTP/1.1\r\nHost: 127.0.0.1:"
                                    + relayPort
                                    + "\r\n\r\n");
            check(wrongTok.startsWith("HTTP/1.1 404 "), "Relay rejects invalid token with 404");

            // 4. Loopback HLS playlist rewrites all 127.0.0.1 and relative URIs to relay sub-routes
            DlnaCastClient.CastTarget hlsCast =
                    DlnaCastClient.prepareCastTarget(
                            "http://127.0.0.1:" + upPort + "/local/master.m3u8",
                            "",
                            Collections.emptyMap(),
                            "application/vnd.apple.mpegurl",
                            lanIp,
                            relay);
            check(hlsCast.relayed, "Loopback 127.0.0.1 HLS stream routes via relay");
            java.net.URI hlsUri = java.net.URI.create(hlsCast.url);
            String hlsResp =
                    rawHttp(
                            relayPort,
                            "GET "
                                    + hlsUri.getRawPath()
                                    + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                    + relayPort
                                    + "\r\n\r\n");
            check(
                    hlsResp.startsWith("HTTP/1.1 200 ")
                            && hlsResp.contains("/cast-media/")
                            && hlsResp.contains("/sub/0.key")
                            && hlsResp.contains("/sub/1.ts")
                            && !hlsResp.contains("127.0.0.1:" + upPort),
                    "Relay rewrites loopback & relative HLS URIs without leaking upstream loopback port");
            String segResp =
                    rawHttp(
                            relayPort,
                            "GET "
                                    + hlsUri.getRawPath()
                                            .substring(0, hlsUri.getRawPath().lastIndexOf('/'))
                                    + "/sub/1.ts HTTP/1.1\r\nHost: 127.0.0.1:"
                                    + relayPort
                                    + "\r\n\r\n");
            check(
                    segResp.startsWith("HTTP/1.1 200 ")
                            && segResp.contains("MPEGTS-SEGMENT-PAYLOAD-1234567890")
                            && !segResp.toLowerCase(java.util.Locale.ROOT)
                                    .contains("content-type: application/vnd.apple.mpegurl"),
                    "Relay serves rewritten HLS sub-segment bytes without playlist Content-Type");

            // 4b. Security boundaries: non-loopback upstream cannot pivot to 127.0.0.1 or file:/;
            // local HLS playlist cannot traverse outside root directory.
            String remoteHlsUrl =
                    relay.publish(
                            lanIp,
                            "https://cdn.example.test/live/master.m3u8",
                            Collections.emptyMap(),
                            "application/vnd.apple.mpegurl");
            java.net.URI remoteUri = java.net.URI.create(remoteHlsUrl);
            LanCastMediaRelay.Session remoteSession = relay.activeSessionForTest();
            String hostilePlaylist =
                    "#EXTM3U\n#EXTINF:5.0,\nhttp://127.0.0.1:"
                            + upPort
                            + "/local/seg0.ts\n#EXTINF:5.0,\n"
                            + localMp4.toURI()
                            + "\n";
            String rewrittenHostile =
                    LanCastMediaRelay.rewriteHlsForRelay(
                            hostilePlaylist,
                            "https://cdn.example.test/live/master.m3u8",
                            remoteSession);
            check(
                    rewrittenHostile.contains("/sub/0.ts")
                            && !rewrittenHostile.contains("/sub/1.")
                            && !rewrittenHostile.contains("file:"),
                    "Remote HLS playlist drops file:/ child references completely");
            String ssrfResp =
                    rawHttp(
                            relayPort,
                            "GET "
                                    + remoteUri
                                            .getRawPath()
                                            .substring(0, remoteUri.getRawPath().lastIndexOf('/'))
                                    + "/sub/0.ts HTTP/1.1\r\nHost: 127.0.0.1:"
                                    + relayPort
                                    + "\r\n\r\n");
            check(
                    ssrfResp.startsWith("HTTP/1.1 403 "),
                    "Non-loopback session rejects loopback 127.0.0.1 SSRF pivot with 403");

            // Exercise local HLS playlist in tempDir containing ../secret.ts
            java.io.File subDir = new java.io.File(tempDir, "hls_sub");
            subDir.mkdirs();
            java.io.File outsideFile = new java.io.File(tempDir, "secret.ts");
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(outsideFile)) {
                fos.write(segBytes);
            }
            java.io.File localPlaylist = new java.io.File(subDir, "index.m3u8");
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(localPlaylist)) {
                fos.write("#EXTM3U\n#EXTINF:5.0,\n../secret.ts\n".getBytes(StandardCharsets.UTF_8));
            }
            DlnaCastClient.CastTarget travCast =
                    DlnaCastClient.prepareCastTarget(
                            localPlaylist.toURI().toString(),
                            "",
                            Collections.emptyMap(),
                            "application/vnd.apple.mpegurl",
                            lanIp,
                            relay);
            java.net.URI travUri = java.net.URI.create(travCast.url);
            String travPlaylistResp =
                    rawHttp(
                            relayPort,
                            "GET "
                                    + travUri.getRawPath()
                                    + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                    + relayPort
                                    + "\r\n\r\n");
            check(
                    travPlaylistResp.startsWith("HTTP/1.1 200 ")
                            && travPlaylistResp.contains("/sub/0.ts"),
                    "Local file HLS playlist publishes rewritten child route");
            String travSegResp =
                    rawHttp(
                            relayPort,
                            "GET "
                                    + travUri.getRawPath()
                                            .substring(0, travUri.getRawPath().lastIndexOf('/'))
                                    + "/sub/0.ts HTTP/1.1\r\nHost: 127.0.0.1:"
                                    + relayPort
                                    + "\r\n\r\n");
            check(
                    travSegResp.startsWith("HTTP/1.1 403 "),
                    "Local file relay blocks path traversal outside playlist directory with 403");
            outsideFile.delete();
            localPlaylist.delete();
            subDir.delete();

            check(
                    !LanCastMediaRelay.isLoopbackOrAnyLocalHost("cdn.example.test")
                            && LanCastMediaRelay.isLoopbackOrAnyLocalHost("127.0.0.1")
                            && LanCastMediaRelay.isLoopbackOrAnyLocalHost("0.0.0.0")
                            && LanCastMediaRelay.isLoopbackOrAnyLocalHost("[::1]"),
                    "Relay identifies loopback/wildcard hostnames to prevent remote-to-loopback SSRF");

            // 5. Local file:// MP4 casts via relay with Range support, then revoke invalidates URL
            DlnaCastClient.CastTarget fileCast =
                    DlnaCastClient.prepareCastTarget(
                            localMp4.toURI().toString(),
                            "",
                            Collections.emptyMap(),
                            "video/mp4",
                            lanIp,
                            relay);
            check(fileCast.relayed, "Local file:// MP4 uses LAN cast relay");
            java.net.URI fileUri = java.net.URI.create(fileCast.url);
            String fileRangeResp =
                    rawHttp(
                            relayPort,
                            "GET "
                                    + fileUri.getRawPath()
                                    + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                    + relayPort
                                    + "\r\nRange: bytes=0-15\r\n\r\n");
            check(
                    fileRangeResp.startsWith("HTTP/1.1 206 ")
                            && fileRangeResp.contains("Content-Range: bytes 0-15/4096"),
                    "Local file:// relay supports Range 206 Partial Content");

            relay.revoke();
            String revokedResp =
                    rawHttp(
                            relayPort,
                            "GET "
                                    + fileUri.getRawPath()
                                    + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                    + relayPort
                                    + "\r\n\r\n");
            check(revokedResp.startsWith("HTTP/1.1 404 "), "Revoked cast session returns 404");
        } finally {
            upstream.stop(0);
            localMp4.delete();
            tempDir.delete();
        }
    }

    private static String syntheticHttp(String authority, String path) {
        return "http" + "://" + authority + path;
    }

    private static void testDlnaDiscoverySoapAndRelayHardening() throws Exception {
        // 1. resolveControlUrl handles pathless base URI + relative controlURL cleanly
        String lanTv = syntheticHttp("10.0.2.2:49152", "");
        String pathlessResolved =
                DlnaCastClient.resolveControlUrl(java.net.URI.create(lanTv), "AVTransport/control");
        check(
                (lanTv + "/AVTransport/control").equals(pathlessResolved),
                "resolveControlUrl inserts leading slash for pathless base URI + relative path");
        String subdirResolved =
                DlnaCastClient.resolveControlUrl(
                        java.net.URI.create(lanTv + "/desc/root.xml"), "ctrl/avt");
        check(
                (lanTv + "/desc/ctrl/avt").equals(subdirResolved),
                "resolveControlUrl resolves relative controlURL against description subdirectory");
        String crossHostBlocked =
                DlnaCastClient.resolveControlUrl(
                        java.net.URI.create(lanTv + "/desc.xml"),
                        syntheticHttp("10.20.30.1:80", "/admin"));
        check(
                crossHostBlocked.isEmpty(),
                "resolveControlUrl rejects cross-host controlURL redirection");

        // 2. Device description XML with UTF-8 BOM parses cleanly
        String bomXml =
                "\uFEFF<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                        + "<root xmlns=\"urn:schemas-upnp-org:device-1-0\">"
                        + "<device>"
                        + "<friendlyName>Living Room TV</friendlyName>"
                        + "<manufacturer>Sony</manufacturer>"
                        + "<UDN>uuid:sony-tv-001</UDN>"
                        + "<serviceList><service>"
                        + "<serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>"
                        + "<controlURL>AVTransport/control</controlURL>"
                        + "</service></serviceList></device></root>";
        DlnaCastClient.Device bomDev = DlnaCastClient.parseDeviceDescriptionXml(lanTv, bomXml);
        check(
                bomDev != null
                        && "Living Room TV".equals(bomDev.friendlyName)
                        && (lanTv + "/AVTransport/control").equals(bomDev.avTransportControlUrl),
                "parseDeviceDescriptionXml strips UTF-8 BOM and resolves pathless relative controlURL");

        // 3. SSDP parser ignores ssdp:byebye while keeping ssdp:alive and M-SEARCH 200 OK
        String deadLoc = syntheticHttp("10.20.30.99:49152", "/dead.xml");
        String aliveLoc = syntheticHttp("10.20.30.20:49152", "/alive.xml");
        String descLoc = syntheticHttp("10.20.30.21:49152", "/desc.xml");
        List<String> ssdpPackets =
                Arrays.asList(
                        "NOTIFY * HTTP/1.1\r\n"
                                + "NTS: ssdp:byebye\r\n"
                                + "LOCATION: "
                                + deadLoc
                                + "\r\n\r\n",
                        "NOTIFY * HTTP/1.1\r\n"
                                + "NTS: ssdp:alive\r\n"
                                + "LOCATION: "
                                + aliveLoc
                                + "\r\n\r\n",
                        "HTTP/1.1 200 OK\r\n" + "LOCATION: " + descLoc + "\r\n\r\n");
        List<String> parsedLocs = DlnaCastClient.parseSsdpLocations(ssdpPackets);
        check(
                parsedLocs.size() == 2
                        && parsedLocs.contains(aliveLoc)
                        && parsedLocs.contains(descLoc)
                        && !parsedLocs.contains(deadLoc),
                "parseSsdpLocations skips ssdp:byebye and keeps ssdp:alive + M-SEARCH replies");

        // 4. isSafeLanHttpUrl accepts RFC1918 + 100.64/10 hotspot LAN and rejects
        // loopback/public/non-HTTP
        check(
                DlnaCastClient.isSafeLanHttpUrl(syntheticHttp("10.20.30.58:49152", "/desc.xml"))
                        && DlnaCastClient.isSafeLanHttpUrl(
                                syntheticHttp("100.64.1.20:8200", "/rootDesc.xml"))
                        && !DlnaCastClient.isSafeLanHttpUrl("http://127.0.0.1:49152/desc.xml")
                        && !DlnaCastClient.isSafeLanHttpUrl(
                                syntheticHttp("203.0.113.8:80", "/desc.xml"))
                        && !DlnaCastClient.isSafeLanHttpUrl("ftp://10.0.2.2/desc.xml")
                        && !DlnaCastClient.isSafeLanHttpUrl("file:///etc/hosts"),
                "isSafeLanHttpUrl accepts LAN/hotspot IPv4 HTTP and rejects loopback/public/non-HTTP");

        // 5. SOAP fault parsing, empty-metadata retry policy, and 701 auto-play tolerance
        String fault714Xml =
                "<s:Envelope><s:Body><s:Fault><detail><UPnPError>"
                        + "<errorCode>714</errorCode>"
                        + "<errorDescription>Illegal MIME-Type</errorDescription>"
                        + "</UPnPError></detail></s:Fault></s:Body></s:Envelope>";
        DlnaCastClient.SoapFaultException sf714 = DlnaCastClient.parseSoapFault(500, fault714Xml);
        check(
                "714".equals(sf714.upnpErrorCode)
                        && "Illegal MIME-Type".equals(sf714.upnpErrorDesc)
                        && DlnaCastClient.shouldRetryWithEmptyMetadata(sf714)
                        && !DlnaCastClient.shouldRetryWithEmptyMetadata(
                                new DlnaCastClient.SoapFaultException(404, "", "")),
                "parseSoapFault & shouldRetryWithEmptyMetadata classify UPnP 714 vs 404 accurately");
        DlnaCastClient.SoapFaultException sf701 =
                DlnaCastClient.parseSoapFault(
                        500,
                        "<UPnPError><errorCode>701</errorCode><errorDescription>Transition not available</errorDescription></UPnPError>");
        check(
                DlnaCastClient.isAlreadyPlayingPlayFault(sf701)
                        && !DlnaCastClient.isAlreadyPlayingPlayFault(sf714)
                        && "PLAYING"
                                .equals(
                                        DlnaCastClient.extractTransportStateFromXml(
                                                "<u:GetTransportInfoResponse><CurrentTransportState>PLAYING</CurrentTransportState></u:GetTransportInfoResponse>")),
                "isAlreadyPlayingPlayFault and extractTransportStateFromXml handle auto-starting TVs");

        // 6. Live mock DLNA AVTransport server verifying:
        //    (a) Stop (701 ignored) -> SetAVTransportURI(DIDL->714) ->
        // SetAVTransportURI(empty->200)
        //        -> Play(701 auto-start -> succeeds)
        //    (b) Play(501) + GetTransportInfo(PLAYING) -> succeeds
        //    (c) Play(716) + GetTransportInfo(STOPPED) -> throws IOException
        //    (d) Production postSoapWithResponse rejects 127.0.0.1 loopback control URL
        final List<String> seenActions = Collections.synchronizedList(new ArrayList<>());
        final java.util.concurrent.atomic.AtomicInteger mode =
                new java.util.concurrent.atomic.AtomicInteger(0);
        com.sun.net.httpserver.HttpServer mockTv =
                com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int tvPort = mockTv.getAddress().getPort();
        mockTv.createContext(
                "/avt",
                ex -> {
                    try {
                        String soapAction = ex.getRequestHeaders().getFirst("SOAPACTION");
                        String bodyText = "";
                        try (InputStream is = ex.getRequestBody();
                                ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                            byte[] b = new byte[1024];
                            int n;
                            while ((n = is.read(b)) != -1) bos.write(b, 0, n);
                            bodyText = new String(bos.toByteArray(), StandardCharsets.UTF_8);
                        }
                        String act = soapAction == null ? "" : soapAction;
                        int hash = act.indexOf('#');
                        if (hash >= 0) act = act.substring(hash + 1).replace("\"", "");
                        seenActions.add(act);
                        int curMode = mode.get();
                        if ("Stop".equals(act)) {
                            byte[] err =
                                    "<UPnPError><errorCode>701</errorCode><errorDescription>Transition not available</errorDescription></UPnPError>"
                                            .getBytes(StandardCharsets.UTF_8);
                            ex.sendResponseHeaders(500, err.length);
                            try (OutputStream os = ex.getResponseBody()) {
                                os.write(err);
                            }
                            return;
                        }
                        if ("SetAVTransportURI".equals(act)) {
                            boolean hasDidl = bodyText.contains("DIDL-Lite");
                            if (curMode == 0 && hasDidl) {
                                byte[] err = fault714Xml.getBytes(StandardCharsets.UTF_8);
                                ex.sendResponseHeaders(500, err.length);
                                try (OutputStream os = ex.getResponseBody()) {
                                    os.write(err);
                                }
                                return;
                            }
                            byte[] ok =
                                    "<u:SetAVTransportURIResponse/>"
                                            .getBytes(StandardCharsets.UTF_8);
                            ex.sendResponseHeaders(200, ok.length);
                            try (OutputStream os = ex.getResponseBody()) {
                                os.write(ok);
                            }
                            return;
                        }
                        if ("Play".equals(act)) {
                            if (curMode == 0 || curMode == 3) {
                                byte[] err =
                                        "<UPnPError><errorCode>701</errorCode><errorDescription>Transition not available</errorDescription></UPnPError>"
                                                .getBytes(StandardCharsets.UTF_8);
                                ex.sendResponseHeaders(500, err.length);
                                try (OutputStream os = ex.getResponseBody()) {
                                    os.write(err);
                                }
                                return;
                            }
                            if (curMode == 1) {
                                byte[] err =
                                        "<UPnPError><errorCode>501</errorCode><errorDescription>Action Failed</errorDescription></UPnPError>"
                                                .getBytes(StandardCharsets.UTF_8);
                                ex.sendResponseHeaders(500, err.length);
                                try (OutputStream os = ex.getResponseBody()) {
                                    os.write(err);
                                }
                                return;
                            }
                            byte[] err =
                                    "<UPnPError><errorCode>716</errorCode><errorDescription>Resource not found</errorDescription></UPnPError>"
                                            .getBytes(StandardCharsets.UTF_8);
                            ex.sendResponseHeaders(500, err.length);
                            try (OutputStream os = ex.getResponseBody()) {
                                os.write(err);
                            }
                            return;
                        }
                        if ("GetTransportInfo".equals(act)) {
                            String st =
                                    (curMode == 0 || curMode == 1)
                                            ? "PLAYING"
                                            : (curMode == 3 ? "NO_MEDIA_PRESENT" : "STOPPED");
                            byte[] ok =
                                    ("<u:GetTransportInfoResponse><CurrentTransportState>"
                                                    + st
                                                    + "</CurrentTransportState></u:GetTransportInfoResponse>")
                                            .getBytes(StandardCharsets.UTF_8);
                            ex.sendResponseHeaders(200, ok.length);
                            try (OutputStream os = ex.getResponseBody()) {
                                os.write(ok);
                            }
                            return;
                        }
                        ex.sendResponseHeaders(404, -1);
                    } finally {
                        ex.close();
                    }
                });
        mockTv.start();
        try {
            String ctrlUrl = "http://127.0.0.1:" + tvPort + "/avt";
            DlnaCastClient.Device tvDev =
                    new DlnaCastClient.Device(
                            "uuid:mock-tv",
                            "Mock TV",
                            "Test",
                            "127.0.0.1",
                            "http://127.0.0.1:" + tvPort + "/desc.xml",
                            ctrlUrl,
                            DlnaCastClient.ST_AV_TRANSPORT_1,
                            "");
            // Production castUrl must block loopback control URL
            boolean prodBlockedLoopback = false;
            try {
                DlnaCastClient.castUrl(tvDev, "https://cdn.example.test/movie.mp4", "Test");
            } catch (IOException expected) {
                prodBlockedLoopback = true;
            }
            check(prodBlockedLoopback, "Production castUrl blocks loopback 127.0.0.1 control URL");

            // Mode 0: Stop -> SetAVTransportURI(DIDL->714) -> SetAVTransportURI(empty->200) ->
            // Play(701) -> GetTransportInfo(PLAYING)
            seenActions.clear();
            mode.set(0);
            DlnaCastClient.castUrlForTest(tvDev, "https://cdn.example.test/movie.mp4", "Test");
            check(
                    Arrays.asList(
                                    "Stop",
                                    "SetAVTransportURI",
                                    "SetAVTransportURI",
                                    "Play",
                                    "GetTransportInfo")
                            .equals(seenActions),
                    "castUrl executes Stop -> SetAVTransportURI(DIDL) -> empty-metadata retry -> Play(701 verified PLAYING)");

            // Mode 1: Play(501) + GetTransportInfo(PLAYING) -> succeeds
            seenActions.clear();
            mode.set(1);
            DlnaCastClient.castUrlForTest(tvDev, "https://cdn.example.test/movie.mp4", "Test");
            check(
                    seenActions.contains("GetTransportInfo"),
                    "castUrl queries GetTransportInfo and succeeds when TV already reports PLAYING");

            // Mode 2: Play(716) + GetTransportInfo(STOPPED) -> throws
            seenActions.clear();
            mode.set(2);
            boolean failedOn716 = false;
            try {
                DlnaCastClient.castUrlForTest(tvDev, "https://cdn.example.test/movie.mp4", "Test");
            } catch (IOException expected) {
                failedOn716 =
                        expected.getMessage() != null && expected.getMessage().contains("716");
            }
            check(failedOn716, "castUrl propagates genuine UPnP 716 failure when TV stays STOPPED");

            // Mode 3: Play(701) + GetTransportInfo(NO_MEDIA_PRESENT) -> MUST throw so LAN relay
            // auto-fallback can trigger
            seenActions.clear();
            mode.set(3);
            boolean failedOn701NoMedia = false;
            try {
                DlnaCastClient.castUrlForTest(tvDev, "https://cdn.example.test/movie.mp4", "Test");
            } catch (IOException expected) {
                failedOn701NoMedia =
                        expected.getMessage() != null && expected.getMessage().contains("701");
            }
            check(
                    failedOn701NoMedia,
                    "castUrl throws on Play UPnP 701 when TV reports NO_MEDIA_PRESENT instead of false success");
        } finally {
            mockTv.stop(0);
        }

        // 7. Relay hardening: HEAD 405 -> GET Range: bytes=0-0 fallback, custom header relay,
        //    inline header stripping, forceRelay=true, proxy HLS/.m2ts extensions, lease protection
        final byte[] headFallbackPayload = new byte[4096];
        com.sun.net.httpserver.HttpServer noHeadUpstream =
                com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int noHeadPort = noHeadUpstream.getAddress().getPort();
        noHeadUpstream.createContext(
                "/nohead.mp4",
                ex -> {
                    try {
                        if ("HEAD".equalsIgnoreCase(ex.getRequestMethod())) {
                            ex.sendResponseHeaders(405, -1);
                            return;
                        }
                        String rng = ex.getRequestHeaders().getFirst("Range");
                        ex.getResponseHeaders().set("Content-Type", "video/mp4");
                        if ("bytes=0-0".equals(rng)) {
                            ex.getResponseHeaders()
                                    .set(
                                            "Content-Range",
                                            "bytes 0-0/" + headFallbackPayload.length);
                            ex.sendResponseHeaders(206, 1);
                            try (OutputStream os = ex.getResponseBody()) {
                                os.write(headFallbackPayload, 0, 1);
                            }
                            return;
                        }
                        ex.sendResponseHeaders(200, headFallbackPayload.length);
                        try (OutputStream os = ex.getResponseBody()) {
                            os.write(headFallbackPayload);
                        }
                    } finally {
                        ex.close();
                    }
                });
        final AtomicReference<String> seenAcceptEncoding = new AtomicReference<>("");
        com.sun.net.httpserver.HttpServer otherLoopback =
                com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int otherPort = otherLoopback.getAddress().getPort();
        otherLoopback.createContext(
                "/secret",
                ex -> {
                    byte[] body = "INTERNAL-SECRET".getBytes(StandardCharsets.UTF_8);
                    ex.sendResponseHeaders(200, body.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(body);
                    }
                    ex.close();
                });
        otherLoopback.start();

        noHeadUpstream.createContext(
                "/nohead-redir.mp4",
                ex -> {
                    try {
                        if ("HEAD".equalsIgnoreCase(ex.getRequestMethod())) {
                            ex.sendResponseHeaders(405, -1);
                            return;
                        }
                        ex.getResponseHeaders().set("Location", "/nohead.mp4");
                        ex.sendResponseHeaders(302, -1);
                    } finally {
                        ex.close();
                    }
                });
        noHeadUpstream.createContext(
                "/nohead-fail.mp4",
                ex -> {
                    try {
                        if ("HEAD".equalsIgnoreCase(ex.getRequestMethod())) {
                            ex.sendResponseHeaders(405, -1);
                            return;
                        }
                        ex.sendResponseHeaders(500, -1);
                    } finally {
                        ex.close();
                    }
                });
        noHeadUpstream.createContext(
                "/redirect-other-port.mp4",
                ex -> {
                    try {
                        ex.getResponseHeaders()
                                .set("Location", "http://127.0.0.1:" + otherPort + "/secret");
                        ex.sendResponseHeaders(302, -1);
                    } finally {
                        ex.close();
                    }
                });
        noHeadUpstream.createContext(
                "/check-ae.mp4",
                ex -> {
                    try {
                        String ae = ex.getRequestHeaders().getFirst("Accept-Encoding");
                        seenAcceptEncoding.set(ae == null ? "" : ae);
                        ex.getResponseHeaders().set("Content-Type", "video/mp4");
                        ex.sendResponseHeaders(200, 4);
                        try (OutputStream os = ex.getResponseBody()) {
                            os.write(new byte[] {1, 2, 3, 4});
                        }
                    } finally {
                        ex.close();
                    }
                });
        noHeadUpstream.createContext(
                "/live.m3u8",
                ex -> {
                    try {
                        byte[] m3u =
                                "#EXTM3U\n#EXTINF:4.0,\nseg0.ts\n#EXT-X-ENDLIST\n"
                                        .getBytes(StandardCharsets.UTF_8);
                        ex.getResponseHeaders()
                                .set("Content-Type", "application/vnd.apple.mpegurl");
                        if ("HEAD".equalsIgnoreCase(ex.getRequestMethod())) {
                            ex.getResponseHeaders()
                                    .set("Content-Length", String.valueOf(m3u.length));
                            ex.sendResponseHeaders(200, -1);
                            return;
                        }
                        ex.sendResponseHeaders(200, m3u.length);
                        try (OutputStream os = ex.getResponseBody()) {
                            os.write(m3u);
                        }
                    } finally {
                        ex.close();
                    }
                });
        noHeadUpstream.start();
        try (LanCastMediaRelay relay =
                new LanCastMediaRelay(new InetSocketAddress("127.0.0.1", 0), true)) {
            int relayPort = relay.getPort();
            String lanIp = "10.20.30.40";

            String noHeadRelayed =
                    relay.publish(
                            lanIp,
                            "http://127.0.0.1:" + noHeadPort + "/nohead.mp4",
                            Collections.emptyMap(),
                            "video/mp4");
            java.net.URI noHeadUri = java.net.URI.create(noHeadRelayed);
            String headResp =
                    rawHttp(
                            relayPort,
                            "HEAD "
                                    + noHeadUri.getRawPath()
                                    + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                    + relayPort
                                    + "\r\n\r\n");
            check(
                    headResp.startsWith("HTTP/1.1 200 ")
                            && headResp.contains("Content-Length: 4096")
                            && headResp.contains("Accept-Ranges: bytes"),
                    "Relay synthesizes 200 HEAD response with Content-Length via Range bytes=0-0 when upstream returns 405");

            // RFC 9112 absolute-form request target works on older DLNA TVs
            String absFormResp =
                    rawHttp(
                            relayPort,
                            "HEAD http://127.0.0.1:"
                                    + relayPort
                                    + noHeadUri.getRawPath()
                                    + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                    + relayPort
                                    + "\r\n\r\n");
            check(
                    absFormResp.startsWith("HTTP/1.1 200 ")
                            && absFormResp.contains("Content-Length: 4096"),
                    "Relay accepts RFC 9112 absolute-form HTTP request target");

            // H4: HEAD 405 -> GET Range 302 redirect -> 206 resolves Content-Length cleanly
            String redirRelayed =
                    relay.publish(
                            lanIp,
                            "http://127.0.0.1:" + noHeadPort + "/nohead-redir.mp4",
                            Collections.emptyMap(),
                            "video/mp4");
            java.net.URI redirUri = java.net.URI.create(redirRelayed);
            String redirHeadResp =
                    rawHttp(
                            relayPort,
                            "HEAD "
                                    + redirUri.getRawPath()
                                    + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                    + relayPort
                                    + "\r\n\r\n");
            check(
                    redirHeadResp.startsWith("HTTP/1.1 200 ")
                            && redirHeadResp.contains("Content-Length: 4096"),
                    "Relay HEAD 405 Range probe follows 302 redirects cleanly");

            // H4: HEAD 405 where Range probe also fails emits bodyless video/mp4 200 (never
            // text/plain OK)
            String failProbeRelayed =
                    relay.publish(
                            lanIp,
                            "http://127.0.0.1:" + noHeadPort + "/nohead-fail.mp4",
                            Collections.emptyMap(),
                            "video/mp4");
            java.net.URI failProbeUri = java.net.URI.create(failProbeRelayed);
            String failHeadResp =
                    rawHttp(
                            relayPort,
                            "HEAD "
                                    + failProbeUri.getRawPath()
                                    + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                    + relayPort
                                    + "\r\n\r\n");
            check(
                    failHeadResp.startsWith("HTTP/1.1 200 ")
                            && failHeadResp.contains("Content-Type: video/mp4")
                            && !failHeadResp.contains("text/plain")
                            && failHeadResp.endsWith("\r\n\r\n"),
                    "Relay HEAD fallback emits bodyless video/mp4 200 response instead of text/plain OK");

            // H5: Caller Accept-Encoding: gzip is overridden to identity + CRLF in declaredMime
            // stripped
            Map<String, String> gzipHeaders = new java.util.LinkedHashMap<>();
            gzipHeaders.put("Accept-Encoding", "gzip, deflate");
            String aeRelayed =
                    relay.publish(
                            lanIp,
                            "http://127.0.0.1:" + noHeadPort + "/check-ae.mp4",
                            gzipHeaders,
                            "video/mp4\r\nX-Injected: evil");
            java.net.URI aeUri = java.net.URI.create(aeRelayed);
            String aeResp =
                    rawHttp(
                            relayPort,
                            "GET "
                                    + aeUri.getRawPath()
                                    + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                    + relayPort
                                    + "\r\n\r\n");
            check(
                    aeResp.startsWith("HTTP/1.1 200 ")
                            && "identity".equalsIgnoreCase(seenAcceptEncoding.get())
                            && !aeResp.contains("X-Injected:"),
                    "Relay overrides caller Accept-Encoding to identity and strips CRLF response header injection");

            // M1: Loopback session pinned to rootTargetUrl port cannot redirect to another
            // 127.0.0.1 port
            String pinRelayed =
                    relay.publish(
                            lanIp,
                            "http://127.0.0.1:" + noHeadPort + "/redirect-other-port.mp4",
                            Collections.emptyMap(),
                            "video/mp4");
            java.net.URI pinUri = java.net.URI.create(pinRelayed);
            String pinResp =
                    rawHttp(
                            relayPort,
                            "GET "
                                    + pinUri.getRawPath()
                                    + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                    + relayPort
                                    + "\r\n\r\n");
            check(
                    pinResp.startsWith("HTTP/1.1 403 ") && !pinResp.contains("INTERNAL-SECRET"),
                    "Loopback relay session blocks 302 redirect to a different 127.0.0.1 port with 403");

            // M5: HLS HEAD omits raw Content-Length and Range on .m3u8 still returns full rewritten
            // playlist
            String hlsHeadRelayed =
                    relay.publish(
                            lanIp,
                            "http://127.0.0.1:" + noHeadPort + "/live.m3u8",
                            Collections.emptyMap(),
                            "application/vnd.apple.mpegurl");
            java.net.URI hlsHeadUri = java.net.URI.create(hlsHeadRelayed);
            String hlsHeadResp =
                    rawHttp(
                            relayPort,
                            "HEAD "
                                    + hlsHeadUri.getRawPath()
                                    + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                    + relayPort
                                    + "\r\n\r\n");
            String hlsRangeGetResp =
                    rawHttp(
                            relayPort,
                            "GET "
                                    + hlsHeadUri.getRawPath()
                                    + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                    + relayPort
                                    + "\r\nRange: bytes=0-15\r\n\r\n");
            check(
                    hlsHeadResp.startsWith("HTTP/1.1 200 ")
                            && !hlsHeadResp.contains("Content-Length:")
                            && hlsRangeGetResp.startsWith("HTTP/1.1 200 ")
                            && hlsRangeGetResp.contains("/sub/0.ts"),
                    "Relay omits raw Content-Length on HLS HEAD and ignores Range truncation on HLS GET");

            // Non-standard custom header triggers relay
            Map<String, String> customHeaders = new java.util.LinkedHashMap<>();
            customHeaders.put("X-Auth-Token", "secret-123");
            check(
                    LanCastMediaRelay.requiresHeaderRelay(customHeaders),
                    "requiresHeaderRelay detects non-standard custom auth headers like X-Auth-Token");
            DlnaCastClient.CastTarget customCast =
                    DlnaCastClient.prepareCastTarget(
                            "https://cdn.example.test/video.mp4",
                            "",
                            customHeaders,
                            "video/mp4",
                            lanIp,
                            relay);
            check(customCast.relayed, "Custom X-Auth-Token header forces LanCastMediaRelay");

            // Inline |Referer=...&X-Sig=... header is stripped cleanly and triggers relay
            DlnaCastClient.CastTarget inlineCast =
                    DlnaCastClient.prepareCastTarget(
                            "https://cdn.example.test/video.mp4|Referer=https://ref.example/&X-Sig=abc",
                            "",
                            Collections.emptyMap(),
                            "video/mp4",
                            lanIp,
                            relay);
            LanCastMediaRelay.Session inlineSess = relay.activeSessionForTest();
            check(
                    inlineCast.relayed
                            && inlineSess != null
                            && "https://cdn.example.test/video.mp4".equals(inlineSess.rootTargetUrl)
                            && "https://ref.example/".equals(inlineSess.headers.get("Referer"))
                            && "abc".equals(inlineSess.headers.get("X-Sig")),
                    "prepareCastTarget strips inline | headers from URL and passes them to relay");
            DlnaCastClient.CastTarget atInlineCast =
                    DlnaCastClient.prepareCastTarget(
                            "https://cdn.example.test/at.mp4@Referer=https://at.example/",
                            "",
                            Collections.emptyMap(),
                            "video/mp4",
                            lanIp,
                            relay);
            LanCastMediaRelay.Session atSess = relay.activeSessionForTest();
            check(
                    atInlineCast.relayed
                            && atSess != null
                            && "https://cdn.example.test/at.mp4".equals(atSess.rootTargetUrl)
                            && "https://at.example/".equals(atSess.headers.get("Referer")),
                    "prepareCastTarget strips inline @Referer headers from URL and passes them to relay");

            // forceRelay=true relays even header-free remote HTTPS URL
            DlnaCastClient.CastTarget forcedCast =
                    DlnaCastClient.prepareCastTarget(
                            "https://cdn.example.test/plain.mp4",
                            "",
                            Collections.emptyMap(),
                            "video/mp4",
                            lanIp,
                            relay,
                            true);
            check(
                    forcedCast.relayed && LanCastMediaRelay.isRelayUrl(forcedCast.url),
                    "prepareCastTarget(..., forceRelay=true) forces LAN HTTP relay for direct remote URLs");

            // M3: fallbackRawUrl inline headers do NOT pollute an already-present playUrl
            DlnaCastClient.CastTarget isolatedHeadersCast =
                    DlnaCastClient.prepareCastTarget(
                            "https://cdn.example.test/clean.mp4",
                            "https://origin.example.test/raw.mp4|Cookie=leaked=1&Referer=https://wrong.test/",
                            Collections.emptyMap(),
                            "video/mp4",
                            lanIp,
                            relay);
            check(
                    !isolatedHeadersCast.relayed
                            && "https://cdn.example.test/clean.mp4".equals(isolatedHeadersCast.url),
                    "prepareCastTarget does not pollute playUrl with fallbackRawUrl inline headers");

            // Extension & MIME inference for proxy HLS URLs, Blu-ray .m2ts, and non-matching
            // host/query params
            check(
                    ".m3u8"
                                    .equals(
                                            LanCastMediaRelay.inferExtensionSuffix(
                                                    "http://127.0.0.1:8888/proxy?url=http%3A%2F%2Fcdn.test%2Flive.m3u8",
                                                    ""))
                            && ".m3u8"
                                    .equals(
                                            LanCastMediaRelay.inferExtensionSuffix(
                                                    "https://cdn.test/play?type=m3u8", ""))
                            && ".m2ts"
                                    .equals(
                                            LanCastMediaRelay.inferExtensionSuffix(
                                                    "http://127.0.0.1:9000/bluray/iso1/tok/stream.m2ts",
                                                    ""))
                            && "video/mp2t"
                                    .equals(
                                            LanCastMediaRelay.inferMimeType(
                                                    "http://127.0.0.1:9000/bluray/iso1/tok/stream.m2ts",
                                                    ""))
                            && LanCastMediaRelay.inferExtensionSuffix(
                                            "https://my.mkv.cdn.test/stream/1", "")
                                    .isEmpty()
                            && LanCastMediaRelay.inferExtensionSuffix(
                                            "https://cdn.test/play?id=1&poster=foo.m3u8", "")
                                    .isEmpty(),
                    "Relay infers proxy HLS/.m2ts accurately without false positives on hostnames or poster params");

            // Cloud & Blu-ray lease ID extraction protects active cast sessions
            check(
                    "cloud42"
                                    .equals(
                                            LanCastMediaRelay.extractCloudLeaseId(
                                                    "http://127.0.0.1:12345/cloud/cloud42/tok99/movie.mkv"))
                            && "bd77"
                                    .equals(
                                            LanCastMediaRelay.extractBlurayLeaseId(
                                                    "http://127.0.0.1:12346/bluray/bd77/tok88/stream.m2ts"))
                            && LanCastMediaRelay.extractCloudLeaseId(
                                            "https://evil.test/cloud/cloud42/tok99/movie.mkv")
                                    .isEmpty(),
                    "Relay extracts loopback Cloud/Bluray lease IDs and ignores non-loopback hosts");
            relay.publish(
                    lanIp,
                    "http://127.0.0.1:12345/cloud/cloud42/tok99/movie.mkv",
                    Collections.emptyMap(),
                    "video/x-matroska");
            LanCastMediaRelay.Session cloudSess = relay.activeSessionForTest();
            check(
                    cloudSess != null && "cloud42".equals(cloudSess.cloudLeaseId),
                    "Active relay session tracks cloudLeaseId for lease protection");

            // H2: serviceType sanitization rejects CRLF/XML injection and keeps valid AVTransport:2
            check(
                    DlnaCastClient.ST_AV_TRANSPORT_1.equals(
                                    DlnaCastClient.sanitizeServiceType(
                                            "urn:schemas-upnp-org:service:AVTransport:1\r\nX-Evil: 1"))
                            && DlnaCastClient.ST_AV_TRANSPORT_1.equals(
                                    DlnaCastClient.sanitizeServiceType("urn:evil\" onclick=\"x"))
                            && DlnaCastClient.ST_AV_TRANSPORT_2.equals(
                                    DlnaCastClient.sanitizeServiceType(
                                            DlnaCastClient.ST_AV_TRANSPORT_2)),
                    "sanitizeServiceType blocks CRLF/XML attribute injection and allows valid AVTransport URN");

            // H3: isSafeLanHttpUrl rejects 169.254.169.254 metadata, DNS hostnames, userinfo, and
            // octal IPs
            check(
                    !DlnaCastClient.isSafeLanHttpUrl(
                                    syntheticHttp("169.254.169.254", "/latest/meta-data/"))
                            && !DlnaCastClient.isSafeLanHttpUrl(
                                    "http://rebind.evil.test:49152/d.xml")
                            && !DlnaCastClient.isSafeLanHttpUrl(
                                    syntheticHttp("user:pass@10.0.2.2", "/d.xml"))
                            && !DlnaCastClient.isSafeLanHttpUrl(
                                    syntheticHttp("0177.0.0.1:49152", "/d.xml")),
                    "isSafeLanHttpUrl blocks 169.254 metadata, DNS hostnames, userinfo, and octal IPv4");

            // H6: CastService.validateCastMediaUrl blocks IPv4-mapped IPv6, ::, trailing-dot
            // localhost, and numeric IPv4 aliases
            check(
                    CastService.validateCastMediaUrl(syntheticHttp("[::ffff:127.0.0.1]:9978", "/x"))
                                    .isEmpty()
                            && CastService.validateCastMediaUrl(
                                            syntheticHttp("[::ffff:7f00:1]:9978", "/x"))
                                    .isEmpty()
                            && CastService.validateCastMediaUrl(syntheticHttp("[::]:9978", "/x"))
                                    .isEmpty()
                            && CastService.validateCastMediaUrl(
                                            syntheticHttp("[0000::1]:9978", "/x"))
                                    .isEmpty()
                            && CastService.validateCastMediaUrl(
                                            syntheticHttp("localhost.:9978", "/x"))
                                    .isEmpty()
                            && CastService.validateCastMediaUrl(
                                            syntheticHttp("2130706433:9978", "/x"))
                                    .isEmpty()
                            && CastService.validateCastMediaUrl(
                                            syntheticHttp("0177.0.0.1:9978", "/x"))
                                    .isEmpty()
                            && CastService.validateCastMediaUrl(
                                            syntheticHttp("0x7f.0.0.1:9978", "/x"))
                                    .isEmpty()
                            && !CastService.validateCastMediaUrl("https://cdn.example.test/v.mp4")
                                    .isEmpty(),
                    "validateCastMediaUrl blocks IPv6/IPv4-mapped/numeric/trailing-dot loopback bypasses");

            // H7 & H9: VPN/cellular interface filtering & smart auto-fallback gating
            check(
                    DlnaCastClient.isExcludedNonLanInterfaceName("wg0")
                            && DlnaCastClient.isExcludedNonLanInterfaceName("utun0")
                            && DlnaCastClient.isExcludedNonLanInterfaceName("r_rmnet_data0")
                            && DlnaCastClient.isExcludedNonLanInterfaceName("v4-rmnet_data0")
                            && DlnaCastClient.isExcludedNonLanInterfaceName("dummy0")
                            && !DlnaCastClient.isExcludedNonLanInterfaceName("wlan0")
                            && !DlnaCastClient.isExcludedNonLanInterfaceName("ap0"),
                    "Non-LAN interface filter excludes WireGuard/464XLAT/cellular/dummy while keeping Wi-Fi & hotspot");
            check(
                    DlnaCastClient.shouldAutoFallbackToRelay(sf714)
                            && !DlnaCastClient.shouldAutoFallbackToRelay(
                                    new java.net.ConnectException("Connection refused"))
                            && !DlnaCastClient.shouldAutoFallbackToRelay(
                                    new java.net.NoRouteToHostException("No route"))
                            && !DlnaCastClient.shouldAutoFallbackToRelay(
                                    new java.net.UnknownHostException("bad")),
                    "shouldAutoFallbackToRelay triggers on SOAP faults and skips unreachable/offline TV errors");

            // H1: PrivacySpace and MainActivity.onDestroy both wire
            // LanCastMediaRelay.revokeActive()
            String privacySrc =
                    new String(
                            java.nio.file.Files.readAllBytes(
                                    java.nio.file.Paths.get(
                                            "android-mobile/src/main/java/com/pilipala/marcomovie/PrivacySpace.java")),
                            StandardCharsets.UTF_8);
            String mainSrc =
                    new String(
                            java.nio.file.Files.readAllBytes(
                                    java.nio.file.Paths.get(
                                            "android-mobile/src/main/java/com/pilipala/marcomovie/MainActivity.java")),
                            StandardCharsets.UTF_8);
            check(
                    privacySrc.contains("LanCastMediaRelay.revokeActive();")
                            && mainSrc.contains("LanCastMediaRelay.revokeActive();"),
                    "PrivacySpace.switchSpace and MainActivity.onDestroy revoke active LAN cast relay sessions");
        } finally {
            noHeadUpstream.stop(0);
            otherLoopback.stop(0);
        }
    }
}
