package com.pilipala.marcomovie;

import com.pilipala.emby.EmbyLibrary;
import com.sun.net.httpserver.HttpServer;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Behavioral regression checks for P1.2 TV Emby unified QR + manual configuration experience.
 */
public final class TvEmbyConnectChecks {
    private static int checks;

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError("FAIL: " + label);
        checks++;
        System.out.println("PASS " + label);
    }

    private static final class HttpResp {
        final int code;
        final String body;
        final String cacheControl;

        HttpResp(int code, String body, String cacheControl) {
            this.code = code;
            this.body = body;
            this.cacheControl = cacheControl == null ? "" : cacheControl;
        }
    }

    private static HttpResp httpGet(String urlStr) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(urlStr).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(5000);
        try {
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String body = readAll(in);
            return new HttpResp(code, body, c.getHeaderField("Cache-Control"));
        } finally {
            c.disconnect();
        }
    }

    private static HttpResp httpPostJson(
            String urlStr, String json, String nonce, String origin, String secFetch)
            throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(urlStr).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(5000);
        c.setRequestMethod("POST");
        c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        if (nonce != null) c.setRequestProperty("X-Emby-Session", nonce);
        if (origin != null) c.setRequestProperty("Origin", origin);
        if (secFetch != null) c.setRequestProperty("Sec-Fetch-Site", secFetch);
        c.setDoOutput(true);
        byte[] payload = json.getBytes(StandardCharsets.UTF_8);
        try (OutputStream os = c.getOutputStream()) {
            os.write(payload);
        }
        try {
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            return new HttpResp(code, readAll(in), c.getHeaderField("Cache-Control"));
        } finally {
            c.disconnect();
        }
    }

    private static String readAll(InputStream in) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String extractNonce(String html) {
        Matcher m = Pattern.compile("const NONCE=\"([0-9a-f]+)\"").matcher(html);
        return m.find() ? m.group(1) : "";
    }

    private static void verifyReachability(
            String label,
            Map<Integer, TvEmbyConnectDialog.FocusLinks> graph,
            List<Integer> expectedIds,
            int startId) {
        Set<Integer> expectedSet = new LinkedHashSet<>(expectedIds);
        check(graph.keySet().equals(expectedSet), label + ": graph covers all control IDs");
        check(expectedSet.contains(startId), label + ": initial focus is a valid control");
        for (Map.Entry<Integer, TvEmbyConnectDialog.FocusLinks> e : graph.entrySet()) {
            TvEmbyConnectDialog.FocusLinks l = e.getValue();
            check(
                    expectedSet.contains(l.up)
                            && expectedSet.contains(l.down)
                            && expectedSet.contains(l.left)
                            && expectedSet.contains(l.right),
                    label
                            + ": all 4 focus links valid for node "
                            + Integer.toHexString(e.getKey()));
        }
        Set<Integer> visited = new HashSet<>();
        Deque<Integer> q = new ArrayDeque<>();
        visited.add(startId);
        q.add(startId);
        while (!q.isEmpty()) {
            int cur = q.poll();
            TvEmbyConnectDialog.FocusLinks l = graph.get(cur);
            for (int nxt : new int[] {l.up, l.down, l.left, l.right}) {
                if (visited.add(nxt)) q.add(nxt);
            }
        }
        check(
                visited.equals(expectedSet),
                label + ": 100% of controls reachable via D-pad from initial focus");
    }

    public static void main(String[] args) throws Exception {
        Path root = Paths.get(args.length > 0 ? args[0] : ".").toAbsolutePath().normalize();

        // 1. Smart URL paste parsing + EmbyLibrary.composeServerAddress parity
        {
            TvEmbyConnectServer.ParsedAddress p1 =
                    TvEmbyConnectServer.parseServerInput(
                            "https://nas.example.invalid:8920/media/web/index.html#!/home", false);
            check(
                    p1 != null
                            && p1.useHttps
                            && "nas.example.invalid".equals(p1.host)
                            && "8920".equals(p1.port)
                            && "media".equals(p1.path),
                    "parseServerInput splits full HTTPS URL with port, path and /web suffix");

            TvEmbyConnectServer.ParsedAddress p2 =
                    TvEmbyConnectServer.parseServerInput("http：//media.example：8096／emby", true);
            check(
                    p2 != null
                            && !p2.useHttps
                            && "media.example".equals(p2.host)
                            && "8096".equals(p2.port)
                            && "emby".equals(p2.path),
                    "parseServerInput normalizes full-width punctuation and detects HTTP");

            TvEmbyConnectServer.ParsedAddress p3 =
                    TvEmbyConnectServer.parseServerInput("media.example", false);
            check(p3 == null, "plain host keeps manual protocol toggle intact");

            String composedDefaultHttp =
                    EmbyLibrary.composeServerAddress(false, "media.example", "", "");
            check(
                    "http://media.example:8096".equals(composedDefaultHttp),
                    "HTTP default port 8096 rule preserved");
            String composedDefaultHttps =
                    EmbyLibrary.composeServerAddress(true, "emby.example.invalid", "", "sub");
            check(
                    "https://emby.example.invalid/sub".equals(composedDefaultHttps),
                    "HTTPS default port + optional path rule preserved");
        }

        // 2. Reconnect prefill never leaks password or token
        {
            JSONObject existingSession =
                    new JSONObject()
                            .put("base", "https://media.example.invalid:8920/myemby/emby")
                            .put("bareRoot", false)
                            .put("token", "SECRET_EMBY_TOKEN_987654")
                            .put("device", "dev-1")
                            .put("user", "uid_42")
                            .put("username", "alice");
            TvEmbyConnectServer.Prefill pre =
                    TvEmbyConnectServer.Prefill.fromExisting("客厅 Emby", existingSession.toString());
            check(
                    pre.reconnectMode
                            && pre.useHttps
                            && "media.example.invalid".equals(pre.host)
                            && "8920".equals(pre.port)
                            && "myemby".equals(pre.path)
                            && "alice".equals(pre.username)
                            && "客厅 Emby".equals(pre.displayName),
                    "reconnect Prefill extracts non-secret protocol, host, port, path, username and name");
            check(
                    TvEmbyConnectDialog.initialManualFocusId(pre)
                            == TvEmbyConnectDialog.ID_MANUAL_PASS,
                    "reconnect mode starts manual focus directly on password field when host+user prefilled");
            check(
                    TvEmbyConnectDialog.initialManualFocusId(TvEmbyConnectServer.Prefill.empty())
                            == TvEmbyConnectDialog.ID_MANUAL_HOST,
                    "new source mode starts manual focus on server host field");
        }

        // 3. Real local mock Emby server + real TvEmbyConnectServer end-to-end flow
        final String expectedSecretPw = "MySuperSecret!Pass#2026";
        final String mockAccessToken = "LIVE_ACCESS_TOKEN_XYZ_999";
        final AtomicInteger embyAuthCalls = new AtomicInteger(0);
        final CountDownLatch slowAuthEntered = new CountDownLatch(1);
        final CountDownLatch releaseSlowAuth = new CountDownLatch(1);
        final AtomicBoolean enableSlowAuth = new AtomicBoolean(false);

        HttpServer mockEmby = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockEmby.createContext(
                "/emby/Users/AuthenticateByName",
                ex -> {
                    embyAuthCalls.incrementAndGet();
                    if (enableSlowAuth.get()) {
                        slowAuthEntered.countDown();
                        try {
                            releaseSlowAuth.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException ignored) {
                        }
                    }
                    String body = readAll(ex.getRequestBody());
                    int status;
                    String resp;
                    try {
                        JSONObject req = new JSONObject(body);
                        String u = req.optString("Username", "");
                        String p = req.optString("Pw", "");
                        if ("alice".equals(u) && expectedSecretPw.equals(p)) {
                            status = 200;
                            resp =
                                    new JSONObject()
                                            .put("AccessToken", mockAccessToken)
                                            .put(
                                                    "User",
                                                    new JSONObject().put("Id", "user_alice_01"))
                                            .toString();
                        } else {
                            status = 401;
                            resp = "{\"error\":\"invalid_credentials\"}";
                        }
                    } catch (Exception err) {
                        status = 400;
                        resp = "{\"error\":\"bad_json\"}";
                    }
                    byte[] bytes = resp.getBytes(StandardCharsets.UTF_8);
                    ex.getResponseHeaders().set("Content-Type", "application/json");
                    ex.sendResponseHeaders(status, bytes.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(bytes);
                    }
                });
        java.util.concurrent.ExecutorService mockPool =
                java.util.concurrent.Executors.newCachedThreadPool(
                        r -> {
                            Thread t = new Thread(r, "mock-emby-worker");
                            t.setDaemon(true);
                            return t;
                        });
        mockEmby.setExecutor(mockPool);
        mockEmby.start();
        final int mockEmbyPort = mockEmby.getAddress().getPort();

        try {
            AtomicBoolean pairedNotified = new AtomicBoolean(false);
            AtomicReference<String> previewPasswordSeen = new AtomicReference<>("UNSET");
            AtomicReference<JSONObject> savedSession = new AtomicReference<>(null);
            // Seed existing account to verify failed reconnect never overwrites it
            JSONObject originalAccount =
                    new JSONObject().put("token", "EXISTING_VALID_TOKEN").put("user", "old_user");
            savedSession.set(originalAccount);

            TvEmbyConnectServer.Prefill reconnectPre =
                    TvEmbyConnectServer.Prefill.fromExisting(
                            "书房 Emby",
                            new JSONObject()
                                    .put("base", "http://127.0.0.1:" + mockEmbyPort + "/emby")
                                    .put("bareRoot", false)
                                    .put("token", "EXISTING_VALID_TOKEN")
                                    .put("username", "alice")
                                    .toString());

            try (TvEmbyConnectServer srv =
                    new TvEmbyConnectServer(
                            "127.0.0.1",
                            reconnectPre,
                            new TvEmbyConnectServer.Delegate() {
                                @Override
                                public void onPhonePaired() {
                                    pairedNotified.set(true);
                                }

                                @Override
                                public void onVerificationStarted(
                                        TvEmbyConnectServer.FormSubmission safePreview) {
                                    previewPasswordSeen.set(safePreview.password);
                                }

                                @Override
                                public TvEmbyConnectServer.ConnectResult verifyAndSave(
                                        TvEmbyConnectServer.FormSubmission sub) {
                                    try {
                                        String addr =
                                                EmbyLibrary.composeServerAddress(
                                                        sub.useHttps, sub.host, sub.port, sub.path);
                                        JSONObject sess =
                                                EmbyLibrary.login(
                                                        addr,
                                                        sub.username,
                                                        sub.password,
                                                        "tv-dev-1");
                                        savedSession.set(sess);
                                        String name =
                                                TvEmbyConnectDialog.resolveDisplayName(
                                                        sub.displayName,
                                                        reconnectPre.displayName,
                                                        sub.username);
                                        return TvEmbyConnectServer.ConnectResult.success(
                                                name, "已保存");
                                    } catch (Throwable ex) {
                                        return TvEmbyConnectServer.ConnectResult.failure(
                                                TvEmbyConnectServer.sanitizeSecret(
                                                        ex.getMessage(), sub.password, ""));
                                    }
                                }
                            })) {
                String qrUrl = srv.url();
                String expectedPrefix = "http://127.0.0.1:" + srv.port() + "/emby/";
                check(
                        qrUrl.startsWith(expectedPrefix)
                                && qrUrl.substring(expectedPrefix.length()).matches("[0-9a-f]{32}"),
                        "QR URL carries only LAN host/port and 128-bit random pairing token: "
                                + qrUrl);
                check(
                        !qrUrl.contains("?")
                                && !qrUrl.contains("alice")
                                && !qrUrl.contains("EXISTING_VALID_TOKEN")
                                && !qrUrl.contains(expectedSecretPw),
                        "QR URL never exposes query params, credentials, or tokens");

                // Reject POST before pairing GET
                HttpResp unBoundPost =
                        httpPostJson(
                                qrUrl + "/api/connect",
                                "{\"host\":\"127.0.0.1\",\"username\":\"alice\"}",
                                "deadbeef",
                                "http://127.0.0.1:" + srv.port(),
                                "same-origin");
                check(unBoundPost.code == 403, "POST before QR bind rejected with 403");

                // First GET binds pairing session & returns HTML without secrets
                HttpResp firstGet = httpGet(qrUrl);
                check(
                        firstGet.code == 200
                                && firstGet.cacheControl.contains("no-store")
                                && pairedNotified.get()
                                && srv.isBound(),
                        "first GET binds pairing session once with Cache-Control: no-store");
                check(
                        firstGet.body.contains("书房 Emby")
                                && firstGet.body.contains("alice")
                                && !firstGet.body.contains("EXISTING_VALID_TOKEN")
                                && !firstGet.body.contains(expectedSecretPw),
                        "HTML prefills non-secret fields and never leaks existing token or password");

                String nonce = extractNonce(firstGet.body);
                check(nonce.matches("[0-9a-f]{32}"), "bound page receives 128-bit session nonce");

                // Second GET on same pairing URL rejected (single-bind pairing!)
                HttpResp secondGet = httpGet(qrUrl);
                check(
                        secondGet.code == 410,
                        "second GET on same pairing QR rejected with 410 Gone");

                // CSRF / Origin / bad nonce rejections
                String origin = "http://127.0.0.1:" + srv.port();
                HttpResp badNonce =
                        httpPostJson(
                                qrUrl + "/api/connect", "{}", "00000000", origin, "same-origin");
                check(badNonce.code == 403, "wrong session nonce rejected with 403");
                HttpResp badOrigin =
                        httpPostJson(
                                qrUrl + "/api/connect",
                                "{}",
                                nonce,
                                "http://evil.invalid",
                                "same-origin");
                check(badOrigin.code == 403, "mismatched Origin rejected with 403");
                HttpResp crossSite =
                        httpPostJson(qrUrl + "/api/connect", "{}", nonce, origin, "cross-site");
                check(crossSite.code == 403, "cross-site Sec-Fetch-Site rejected with 403");

                // Wrong password fails cleanly, preserves existing valid account, keeps session
                // alive!
                String wrongPayload =
                        new JSONObject()
                                .put("displayName", "书房 Emby")
                                .put("useHttps", false)
                                .put("host", "127.0.0.1")
                                .put("port", String.valueOf(mockEmbyPort))
                                .put("path", "")
                                .put("username", "alice")
                                .put("password", "WrongPassword#999")
                                .toString();
                HttpResp wrongResp =
                        httpPostJson(
                                qrUrl + "/api/connect", wrongPayload, nonce, origin, "same-origin");
                JSONObject wrongJson = new JSONObject(wrongResp.body);
                check(
                        wrongResp.code == 200
                                && !wrongJson.optBoolean("ok", true)
                                && !wrongResp.body.contains("WrongPassword#999")
                                && "".equals(previewPasswordSeen.get()),
                        "wrong password returns error without leaking password or sending it to UI preview");
                check(
                        !srv.isConsumed() && savedSession.get() == originalAccount,
                        "failed reconnect keeps session alive for in-place retry and preserves existing valid config");

                // Concurrent duplicate submit rejected with 409 Conflict while verification is in
                // flight
                enableSlowAuth.set(true);
                String rightPayload =
                        new JSONObject()
                                .put("displayName", "书房 Emby")
                                .put("useHttps", false)
                                .put("host", "127.0.0.1")
                                .put("port", String.valueOf(mockEmbyPort))
                                .put("path", "")
                                .put("username", "alice")
                                .put("password", expectedSecretPw)
                                .toString();
                AtomicReference<HttpResp> firstSubmitResp = new AtomicReference<>();
                Thread t1 =
                        new Thread(
                                () -> {
                                    try {
                                        firstSubmitResp.set(
                                                httpPostJson(
                                                        qrUrl + "/api/connect",
                                                        rightPayload,
                                                        nonce,
                                                        origin,
                                                        "same-origin"));
                                    } catch (Throwable ignored) {
                                    }
                                });
                t1.start();
                check(
                        slowAuthEntered.await(4, TimeUnit.SECONDS),
                        "first verify entered mock Emby auth");
                HttpResp dupInFlight =
                        httpPostJson(
                                qrUrl + "/api/connect", rightPayload, nonce, origin, "same-origin");
                check(
                        dupInFlight.code == 409,
                        "concurrent duplicate submit rejected with 409 Conflict");
                releaseSlowAuth.countDown();
                t1.join(5000);
                enableSlowAuth.set(false);

                HttpResp okResp = firstSubmitResp.get();
                JSONObject okJson = new JSONObject(okResp.body);
                check(
                        okResp.code == 200
                                && okJson.optBoolean("ok", false)
                                && "书房 Emby".equals(okJson.optString("name"))
                                && !okResp.body.contains(mockAccessToken)
                                && !okResp.body.contains(expectedSecretPw),
                        "in-place retry with corrected password succeeds without re-scanning or leaking secrets");
                check(
                        srv.isConsumed()
                                && savedSession.get() != null
                                && mockAccessToken.equals(savedSession.get().optString("token")),
                        "successful login saves new Emby token and marks pairing session consumed");

                // Post-success replay rejected with 410 Gone
                HttpResp replayResp =
                        httpPostJson(
                                qrUrl + "/api/connect", rightPayload, nonce, origin, "same-origin");
                check(replayResp.code == 410, "replay submit after success rejected with 410 Gone");
            }

            // 4. Short-TTL expiry test
            try (TvEmbyConnectServer shortSrv =
                    new TvEmbyConnectServer(
                            "127.0.0.1", TvEmbyConnectServer.Prefill.empty(), null, 120L)) {
                Thread.sleep(180L);
                HttpResp expiredResp = httpGet(shortSrv.url());
                check(expiredResp.code == 410, "expired QR pairing session rejected with 410 Gone");
            }
        } finally {
            mockEmby.stop(0);
            mockPool.shutdownNow();
        }

        // 5. Sanitizer check
        check(
                "err *** and ***"
                        .equals(
                                TvEmbyConnectServer.sanitizeSecret(
                                        "err Pass123 and TokABC999", "Pass123", "TokABC999")),
                "sanitizeSecret scrubs passwords and tokens from diagnostic messages");

        // 6. Focus graph 100% reachability in QR mode and Manual mode (HTTP & HTTPS, new &
        // reconnect)
        verifyReachability(
                "QR mode",
                TvEmbyConnectDialog.qrFocusGraph(),
                TvEmbyConnectDialog.allQrControlIds(),
                TvEmbyConnectDialog.initialQrFocusId());
        verifyReachability(
                "Manual HTTP new",
                TvEmbyConnectDialog.manualFocusGraph(false),
                TvEmbyConnectDialog.allManualControlIds(),
                TvEmbyConnectDialog.initialManualFocusId(TvEmbyConnectServer.Prefill.empty()));
        verifyReachability(
                "Manual HTTPS reconnect",
                TvEmbyConnectDialog.manualFocusGraph(true),
                TvEmbyConnectDialog.allManualControlIds(),
                TvEmbyConnectDialog.initialManualFocusId(
                        new TvEmbyConnectServer.Prefill(
                                true, "Home", true, "nas.invalid", "8920", "", "alice")));

        // 7. Source invariants: zero per-field QR in TvEmbyConnectDialog; unified add & reconnect
        String dialogSrc =
                new String(
                        Files.readAllBytes(
                                root.resolve(
                                        "android-tv/src/main/java/com/pilipala/marcomovie/TvEmbyConnectDialog.java")),
                        StandardCharsets.UTF_8);
        check(
                !dialogSrc.contains("TvQrInputHelper.wrap")
                        && !dialogSrc.contains("RemoteInputServer")
                        && dialogSrc.contains("TvQrInputHelper.renderQrBitmap"),
                "TvEmbyConnectDialog removes per-field QR wrapping and uses single complete-config QR");

        String engineSrc =
                new String(
                        Files.readAllBytes(
                                root.resolve(
                                        "android-tv/src/main/java/com/pilipala/marcomovie/EmbyEngine.java")),
                        StandardCharsets.UTF_8);
        String pickerSrc =
                new String(
                        Files.readAllBytes(
                                root.resolve(
                                        "android-tv/src/main/java/com/pilipala/marcomovie/TvMediaLibraryPicker.java")),
                        StandardCharsets.UTF_8);
        check(
                engineSrc.contains("TvEmbyConnectDialog.show(a, null, null)")
                        && engineSrc.contains(
                                "TvEmbyConnectDialog.show(a, existingSite, onConnected)")
                        && pickerSrc.contains("EmbyEngine.reconnect(")
                        && pickerSrc.contains("EmbyEngine.connect(a)"),
                "add new source and reconnect existing source both unify onto TvEmbyConnectDialog");

        // Ensure TvQrInputHelper.wrap remains intact for other screens (e.g. AlistAccounts,
        // CloudSyncDialog)
        String alistSrc =
                new String(
                        Files.readAllBytes(
                                root.resolve(
                                        "android-tv/src/main/java/com/pilipala/marcomovie/AlistAccounts.java")),
                        StandardCharsets.UTF_8);
        check(
                alistSrc.contains("TvQrInputHelper.wrap("),
                "other TV dialogs retain existing TvQrInputHelper per-field QR support");

        System.out.println("ALL PASS (" + checks + " P1.2 TV Emby connect checks)");
    }
}
