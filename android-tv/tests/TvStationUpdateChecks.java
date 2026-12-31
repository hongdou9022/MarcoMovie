// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import okhttp3.*;
import org.json.JSONArray;
import org.json.JSONObject;

public final class TvStationUpdateChecks {
    private static final String ABI = System.getProperty("abi");
    private static final int SDK = android.os.Build.VERSION.SDK_INT;
    private static final String REPO = "fixture-tv/Client";
    private static final String URL = UpdatePolicy.artifact(REPO, "1.0.140", false, ABI);
    private static final long NOW = System.currentTimeMillis();
    private static KeyPair pair;
    private static String publicKey;
    private static byte[] apk;
    private static String sha;
    private static int passed;

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        passed++;
    }

    interface Action {
        void run() throws Exception;
    }

    static void reject(Action action, String label) {
        try {
            action.run();
            throw new AssertionError("accepted " + label);
        } catch (Exception expected) {
            passed++;
        }
    }

    private static JSONObject index() throws Exception {
        JSONObject asset =
                new JSONObject().put("size", apk.length).put("sha256", sha).put("url", URL);
        JSONObject r =
                new JSONObject()
                        .put("platform", "android-tv")
                        .put("build", 140)
                        .put("versionName", "1.0.140")
                        .put("minOS", 23)
                        .put("channel", "stable")
                        .put("notes", "电视更新 🎬")
                        .put("artifacts", new JSONObject().put(ABI, asset));
        return new JSONObject()
                .put("schema", 1)
                .put("serial", 9)
                .put("repository", REPO)
                .put("issuedAt", NOW - 1000)
                .put("expiresAt", NOW + 3600000)
                .put("releases", new JSONArray().put(r));
    }

    private static JSONObject item(JSONObject index) throws Exception {
        return index.getJSONArray("releases").getJSONObject(0);
    }

    private static JSONObject envelope(JSONObject index) throws Exception {
        // Include whitespace so any attempt to reserialize the signed JSON before verification
        // fails.
        byte[] payload = (" \n" + index.toString(2) + "\n").getBytes(StandardCharsets.UTF_8);
        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(pair.getPrivate());
        signer.update(payload);
        return new JSONObject()
                .put("state", "available")
                .put("repository", "Fixture-TV/client")
                .put("channel", "stable")
                .put(
                        "proxies",
                        new JSONArray()
                                .put("https://a.example.org/gh/")
                                .put("https://b.example.org/"))
                .put(
                        "manifest",
                        new JSONObject()
                                .put("schema", 1)
                                .put("payload", Base64.getEncoder().encodeToString(payload))
                                .put(
                                        "signature",
                                        Base64.getEncoder().encodeToString(signer.sign())));
    }

    private static UpdateManager.Release verify(JSONObject reply) throws Exception {
        return TvUpdateManifest.verify(reply, "preview", 139, SDK, ABI, NOW, publicKey);
    }

    private static void manifest() throws Exception {
        JSONObject good = envelope(index());
        UpdateManager.Release r = verify(good);
        check(
                r.code == 140 && !r.preview && r.url.equals(URL) && r.abi.equals(ABI),
                "stable promotion on preview channel");
        check(
                Arrays.equals(
                        r.downloads,
                        new String[] {
                            "https://a.example.org/gh/" + URL, "https://b.example.org/" + URL, URL
                        }),
                "exact ordered routes");
        reject(
                () -> TvUpdateManifest.verify(good, "preview", 139, SDK, ABI, NOW),
                "untrusted temporary publisher at production pin");
        reject(
                () -> verify(new JSONObject(good.toString()).put("spki", publicKey)),
                "station key injection");
        reject(
                () -> verify(new JSONObject(good.toString()).put("repository", "other/Repo")),
                "foreign repo");
        reject(
                () -> TvUpdateManifest.verify(good, "preview", 140, SDK, ABI, NOW, publicKey),
                "same integer build");
        reject(
                () -> TvUpdateManifest.verify(good, "preview", 141, SDK, ABI, NOW, publicKey),
                "lower build");
        reject(
                () -> TvUpdateManifest.verify(good, "preview", 139, SDK, "x86", NOW, publicKey),
                "wrong architecture");
        reject(
                () -> TvUpdateManifest.verify(good, "preview", 139, 22, ABI, NOW, publicKey),
                "system too old");
        JSONObject tampered = new JSONObject(good.toString());
        tampered.getJSONObject("manifest")
                .put(
                        "payload",
                        Base64.getEncoder().encodeToString(index().toString().getBytes("UTF-8")));
        reject(() -> verify(tampered), "reserialized payload");
        JSONObject preview = index();
        item(preview).put("channel", "preview");
        JSONObject reply = envelope(preview).put("channel", "preview");
        check(verify(reply).preview, "authorized preview");
        reject(
                () -> TvUpdateManifest.verify(reply, "stable", 139, SDK, ABI, NOW, publicKey),
                "unauthorized preview");
        for (String field : new String[] {"build", "versionName", "minOS", "platform", "notes"}) {
            JSONObject doc = index();
            item(doc)
                    .put(
                            field,
                            field.equals("build")
                                    ? "140"
                                    : field.equals("platform")
                                            ? "android-mobile"
                                            : field.equals("notes")
                                                    ? new String(new char[2001]).replace('\0', 'a')
                                                    : field.equals("versionName")
                                                            ? "1.2.3-beta"
                                                            : 0);
            reject(() -> verify(envelope(doc)), field);
        }
        for (String field : new String[] {"url", "sha256", "size"}) {
            JSONObject doc = index();
            item(doc)
                    .getJSONObject("artifacts")
                    .getJSONObject(ABI)
                    .put(
                            field,
                            field.equals("url")
                                    ? URL + "?override=1"
                                    : field.equals("size") ? 134217729 : sha.toUpperCase());
            reject(() -> verify(envelope(doc)), field);
        }
        JSONObject duplicate = index();
        duplicate.getJSONArray("releases").put(item(duplicate));
        reject(() -> verify(envelope(duplicate)), "duplicate platform channel");
        JSONObject multiple = index();
        JSONObject app = new JSONObject().put("url", "https://apps.apple.com/cn/app/fixture/id123");
        multiple.getJSONArray("releases")
                .put(
                        item(index())
                                .put("platform", "ios")
                                .put("artifacts", new JSONObject().put("arm64", app)));
        check(verify(envelope(multiple)).url.equals(URL), "TV in mixed manifest");
        app.put("url", "https://testflight.apple.com/join/Test123");
        check(verify(envelope(multiple)).url.equals(URL), "TV alongside TestFlight");
        app.put("url", app.getString("url") + "?redirect");
        reject(() -> verify(envelope(multiple)), "malformed companion artifact");
        reject(() -> verify(envelope(index().put("serial", 0))), "invalid serial");
        reject(() -> verify(envelope(index().put("expiresAt", NOW))), "expired");
        reject(() -> verify(envelope(index().put("issuedAt", NOW + 300001))), "future");
        reject(
                () -> verify(envelope(index().put("expiresAt", NOW + 366L * 86400000))),
                "overlong lifetime");
        reject(
                () ->
                        verify(
                                new JSONObject(good.toString())
                                        .put(
                                                "proxies",
                                                new JSONArray()
                                                        .put("https://a.example.org/")
                                                        .put("https://a.example.org/"))),
                "duplicate proxy");
    }

    private static void transport() throws Exception {
        for (String bad :
                new String[] {
                    "https://localhost/",
                    "https://user@a.org/",
                    "https://a.org:443/",
                    "https://127.0.0.1/",
                    "https://a.org/x/../",
                    "https://a.org/%2e/",
                    "https://a.org/?x",
                    "https://a.org//",
                    "http://a.org/",
                    "https://github.com/",
                    "https://a.internal/",
                    "https://a.invalid/",
                    "https://a.org/#"
                }) check(!TvUpdateManifest.proxy(bad), "proxy origin");
        for (String bad :
                new String[] {
                    "127.0.0.1",
                    "192.168.1.3",
                    "100.64.1.1",
                    "192.0.0.1",
                    "192.0.2.1",
                    "169.254.169.254",
                    "0.0.0.0",
                    "::1",
                    "fc01::1",
                    "fe80::a",
                    "2001:db8::1",
                    "3fff::1"
                })
            reject(
                    () ->
                            TvUpdateTransport.publicAnswers(
                                    new InetAddress[] {
                                        InetAddress.getByName("8.8.8.8"), InetAddress.getByName(bad)
                                    }),
                    "mixed DNS");
        check(
                TvUpdateTransport.publicAnswers(
                                        new InetAddress[] {InetAddress.getByName("192.0.3.1")})
                                .size()
                        == 1,
                "do not exclude adjacent public /24");
        for (String bad :
                new String[] {
                    "http://objects.githubusercontent.com/tag",
                    "https://a.example.org/path",
                    "https://objects.githubusercontent.com:443/path",
                    "https://release-assets.githubusercontent.com@a.org/path",
                    "https://objects.githubusercontent.com/a/../b",
                    "https://127.0.0.1/"
                }) check(!TvUpdateTransport.redirect(bad), "redirect allowlist");
        check(
                TvUpdateTransport.redirect(
                        "https://release-assets.githubusercontent.com/path?id=1"),
                "GitHub CDN");
        String route = "https://a.example.org/gh/" + URL;
        reject(
                () -> TvUpdateTransport.open("https://127.0.0.1/" + URL, 0),
                "numeric proxy before DNS");
        reject(
                () -> TvUpdateTransport.open("http://a.example.org/" + URL, 0),
                "HTTP proxy before DNS");
        TvUpdateTransport.open(route, 0).disconnect();
        check(
                TvDualStackHttp.requests.get(0).url().toString().equals(route),
                "real OkHttp preserves nested scheme");
        for (Request req : TvDualStackHttp.requests)
            check(
                    req.header("Cookie") == null
                            && req.header("Authorization") == null
                            && req.header("Proxy-Authorization") == null,
                    "no identity");
    }

    static void idle(UpdateManager manager) throws Exception {
        manager.worker.submit(() -> {}).get(10, TimeUnit.SECONDS);
        manager.worker.submit(() -> {}).get(10, TimeUnit.SECONDS);
        check(!manager.busy, "worker complete");
    }

    static final class Site implements UpdateManager.Website {
        volatile boolean current = true;
        final UpdateManager.Release release;
        final String name;
        List<String> urls = new ArrayList<>();
        int queries;
        boolean disabled;
        int faults;
        Context target;
        CountDownLatch entered, resume;

        Site(String name) throws Exception {
            this.name = name;
            release = verify(envelope(index()));
        }

        public String scope() {
            return name;
        }

        public boolean current() {
            return current;
        }

        public UpdateManager.Answer query(String channel, int installed, int sdk, String abi)
                throws Exception {
            check(
                    installed == 139 && sdk == SDK && ABI.equals(abi) && channel.equals("preview"),
                    "process ABI and installed build");
            queries++;
            if (entered != null) {
                entered.countDown();
                resume.await(5, TimeUnit.SECONDS);
            }
            return new UpdateManager.Answer(
                    disabled ? null : release, disabled ? "disabled" : "available");
        }

        public HttpURLConnection open(String address, long offset) throws Exception {
            check(offset == 0, "never resume across proxies");
            urls.add(address);
            int n = urls.size();
            byte[] body = faults == 0 && n == 1 ? Arrays.copyOf(apk, apk.length / 2) : apk.clone();
            if (faults == 0 && n == 2) body[50] ^= 1;
            if (faults == 2)
                target.pm.candidate.packageName = n == 1 ? "fixture.wrong" : target.packageName;
            return new HttpURLConnection(new URL(address)) {
                public void connect() {}

                public void disconnect() {}

                public boolean usingProxy() {
                    return false;
                }

                public int getResponseCode() {
                    return 200;
                }

                public int getContentLength() {
                    return -1;
                }

                public String getHeaderField(String name) {
                    if (faults == 1 && n == 1 && name.equals("Content-Type")) return "text/html";
                    if (faults == 1 && n == 2 && name.equals("Content-Length"))
                        return "99999999999";
                    return null;
                }

                public InputStream getInputStream() {
                    return new ByteArrayInputStream(body);
                }
            };
        }
    }

    static void manager() throws Exception {
        Context ctx = new Context();
        ctx.packageName = "com.cloud.movie.tv";
        for (PackageInfo info : new PackageInfo[] {ctx.pm.current, ctx.pm.candidate}) {
            info.packageName = ctx.packageName;
            info.applicationInfo.metaData.put(ctx.packageName + ".EDITION", "tv");
            info.sign("fixture-signature");
        }
        ctx.pm.current.versionCode = 139;
        ctx.pm.candidate.versionCode = 140;
        ctx.pm.candidate.versionName = "1.0.140";
        SharedPreferences prefs = ctx.getSharedPreferences("ct145", 0);
        UpdateManager m =
                new UpdateManager(
                        ctx,
                        prefs,
                        (url, off) -> {
                            throw new AssertionError("unscoped network");
                        });
        try {
            CloudTvTvStation station = new CloudTvTvStation();
            TvUpdateStation.watch(station, m);
            idle(m);
            check(
                    station.calls == 1 && m.offer() == null && m.message.contains("关闭"),
                    "connected auto policy");
            int before = TvDualStackHttp.requests.size();
            for (String state :
                    new String[] {
                        "disabled", "current", "empty", "unavailable", "incompatible", "other"
                    }) {
                station.state = state;
                m.check(true);
                idle(m);
                check(
                        m.offer() == null && TvDualStackHttp.requests.size() == before,
                        "no fallback " + state);
            }
            for (int status : new int[] {403, 429, 500, 503, 302}) {
                station.status = status;
                m.check(true);
                idle(m);
                check(
                        m.offer() == null && TvDualStackHttp.requests.size() == before,
                        "no fallback on status " + status);
            }
            station.status = 200;
            station.state = "current";
            int lastCheck = station.calls;
            m.reconnected();
            idle(m);
            check(
                    station.calls == lastCheck + 1 && m.message.contains("最新"),
                    "recover after unavailable site");
            station.status = 404;
            m.check(true);
            idle(m);
            check(
                    TvDualStackHttp.requests.size() == before + 1 && m.offer() != null,
                    "404 only legacy path");
            station.status = 200;
            station.state = "disabled";
            m.download();
            idle(m);
            check(
                    m.offer() == null && TvDualStackHttp.requests.size() == before + 1,
                    "no prior 404 bypass");
            station.epoch++;
            Site site = new Site("member-a");
            m.bind(site);
            idle(m);
            check(
                    !m.consumeNotice(false) && m.consumeNotice(true) && !m.consumeNotice(true),
                    "defer while playing, later once per session");
            m.skip(m.offer());
            m.check(false);
            idle(m);
            check(!m.consumeNotice(true), "skip automatic version");
            m.check(true);
            idle(m);
            check(m.offer() == site.release, "manual ignores skip");
            m.download();
            idle(m);
            check(
                    m.ready() && site.urls.equals(Arrays.asList(site.release.downloads)),
                    "short, corrupt then good direct");
            check(m.verifiedDownload(site.release).isFile(), "verify before installation");
            site.urls.clear();
            site.faults = 1;
            m.download();
            idle(m);
            check(m.ready() && site.urls.size() == 3, "HTML and false length force fresh routes");
            site.urls.clear();
            site.faults = 2;
            site.target = ctx;
            m.download();
            idle(m);
            check(
                    m.ready() && site.urls.size() == 2,
                    "wrong package rejected, second proxy succeeds");
            check(
                    m.folder().list((f, n) -> n.endsWith(".part")).length == 0,
                    "all route files discarded");
            site.disabled = true;
            reject(() -> m.verifiedDownload(site.release), "station withdrawal before install");
            check(!m.ready() && m.offer() == null, "withdrawal clears offer");
            site.disabled = false;
            site.entered = new CountDownLatch(1);
            site.resume = new CountDownLatch(1);
            m.check(true);
            check(site.entered.await(5, TimeUnit.SECONDS), "old owner in flight");
            site.current = false;
            Site next = new Site("member-b");
            m.bind(next);
            site.resume.countDown();
            idle(m);
            check(
                    m.offer() == next.release && !m.ready() && m.consumeNotice(true),
                    "account switch rejects stale callback and skip");
            check(next.queries == 1 && !m.apk().exists(), "new owner fetches independently");
            check(m.beginAction(site.release, "stale") == null, "old confirmation rejected");
            UpdateManager.Website pending = m.beginAction(next.release, "checking");
            check(pending == next && m.busy, "pending UI callback");
            next.current = false;
            Site third = new Site("member-c");
            m.bind(third);
            m.worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
            check(m.busy && third.queries == 0, "first check deferred until action returns");
            check(!m.finishAction(pending), "old install callback ignored");
            idle(m);
            check(third.queries == 1 && m.offer() == third.release, "deferred owner checked once");
            check(
                    m.finishAction(m.beginAction(third.release, "checking")),
                    "current action accepted");
        } finally {
            m.worker.shutdownNow();
        }
    }

    public static void main(String[] args) throws Exception {
        apk = Files.readAllBytes(Paths.get("candidate.apk"));
        sha = UpdateManager.sha(new File("candidate.apk"));
        KeyPairGenerator keys = KeyPairGenerator.getInstance("RSA");
        keys.initialize(3072);
        pair = keys.generateKeyPair();
        publicKey = Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
        manifest();
        transport();
        manager();
        System.out.println("PASS TV CT-145 " + SDK + " " + ABI + " " + passed + " checks");
    }
}

// Station HTTP itself is exercised by the separate localhost HTTPS client-flow suite.
final class CloudTvTvStation {
    Runnable updateIdentityListener;
    String state = "disabled";
    int status = 200, calls;
    long epoch = 1;

    long generation() {
        return epoch;
    }

    String accountScope() {
        return "fixture";
    }

    String name() {
        return "fixture";
    }

    void assertGeneration(long g) throws Exception {
        if (g != epoch) throw new IOException();
    }

    static final class R {
        int code;
        String raw;

        JSONObject object() throws Exception {
            return new JSONObject(raw);
        }
    }

    R api(long g, String path, String method, JSONObject body, String tag) throws Exception {
        assertGeneration(g);
        String expected =
                "me/updates?build=139&abi="
                        + System.getProperty("abi")
                        + "&os="
                        + System.getProperty("sdk")
                        + "&channel=preview";
        if (!expected.equals(path) || !"GET".equals(method) || body != null || tag != null)
            throw new AssertionError("wrong request");
        calls++;
        R r = new R();
        r.code = status;
        r.raw = new JSONObject().put("state", state).toString();
        return r;
    }
}

final class TvDualStackHttp {
    static final List<Request> requests = new ArrayList<>();

    static OkHttpClient.Builder newClientBuilder(
            Dispatcher dispatcher, Dns dns, ConnectionPool pool) {
        return new OkHttpClient.Builder()
                .dns(dns)
                .addInterceptor(
                        chain -> {
                            Request req = chain.request();
                            requests.add(req);
                            byte[] bytes =
                                    req.url().host().equals("raw.githubusercontent.com")
                                            ? Files.readAllBytes(Paths.get("old.json"))
                                            : new byte[] {1};
                            return new Response.Builder()
                                    .protocol(Protocol.HTTP_1_1)
                                    .request(req)
                                    .code(200)
                                    .message("fixture")
                                    .body(ResponseBody.create(null, bytes))
                                    .build();
                        });
    }
}
