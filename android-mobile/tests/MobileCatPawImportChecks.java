package com.cloud.movie;

import android.content.Context;
import com.pilipala.catpaw.CatPawHost;
import com.pilipala.emby.CheckedScript;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.json.JSONObject;

/** Only synthetic, inert bytes. The HTTP and loopback handlers never open a socket or run JS. */
public final class MobileCatPawImportChecks {
    private static final String BUNDLE =
            "const catServerFactory = {}; module.exports = { start: () => {} };";
    private static final String RULE = "module.exports = { home: () => ({}) };";
    private static final String HOST = "bundle.test";
    private static final String BASE = "https://" + HOST;
    private static final String AUTH =
            "Basic "
                    + Base64.getEncoder()
                            .encodeToString(
                                    "fixture+p:demo@value".getBytes(StandardCharsets.UTF_8));
    private static final String ENTRY =
            "https://" + "fixture%2Bp:demo%40value" + "@" + HOST + "/s/index.js.md5";
    private static final List<String> calls = new ArrayList<>();
    private static int checks;
    private static String hash, md5, ruleMd5;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }

    private static String digest(String algorithm, String value) throws Exception {
        byte[] bytes =
                MessageDigest.getInstance(algorithm).digest(value.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder();
        for (byte b : bytes) hex.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        return hex.toString();
    }

    private static final class Fixture extends HttpURLConnection {
        String body = "";
        String location;

        Fixture(URL u) {
            super(u);
            check(
                    u.getUserInfo() == null && u.getRef() == null,
                    "no plaintext credentials in transport URL");
            calls.add(u.getFile());
        }

        @Override
        public void disconnect() {}

        @Override
        public void connect() {}

        @Override
        public boolean usingProxy() {
            return false;
        }

        @Override
        public int getResponseCode() {
            check(!getInstanceFollowRedirects(), "no implicit redirect forwarding");
            String path = url.getPath();
            if ("127.0.0.1".equals(url.getHost())) {
                check(
                        getRequestProperty("Authorization") == null,
                        "no Basic sent to local runtime");
                check(path.equals("/local/" + hash + "/t4"), "only verified bundle is installed");
                body =
                        "{\"sites\":[{\"name\":\"Synthetic\",\"key\":\"fixture\",\"api\":\"catpaw://"
                                + hash
                                + "/api/video\"}],"
                                + "\"danmaku\":\"https://dm.example.test/api?url={url}\","
                                + "\"parses\":[{\"name\":\"P1\",\"type\":1,\"url\":\"https://parse.example.test/?url=\"}]}";
                return 200;
            }
            check(
                    HOST.equals(url.getHost()) && "https".equals(url.getProtocol()),
                    "only original authority");
            if (path.startsWith("/rule.")) {
                check(
                        getRequestProperty("Authorization") == null,
                        "no authorization cached on later import");
                body = path.endsWith(".md5") ? ruleMd5 : RULE;
                return 200;
            }
            if (path.equals("/cjs/index.cjs.md5")) {
                body = md5 + "  index.cjs\n";
                return 200;
            }
            if (path.equals("/cjs/index.cjs")) {
                body = BUNDLE;
                return 200;
            }
            if (path.equals("/direct/index.js")) {
                body = BUNDLE;
                return 200;
            }
            if (path.equals("/cfg/index.js.md5")) {
                body = "{\"file\":\"index.js\",\"md5\":\"" + md5 + "\"}";
                return 200;
            }
            if (path.equals("/cfg/index.js")) {
                body = BUNDLE;
                return 200;
            }
            if (path.equals("/broken/index.js.md5")) {
                body = md5;
                return 200;
            }
            if (path.equals("/broken/index.js")) {
                body = "tampered";
                return 200;
            }
            if (path.equals("/foreign/index.js.md5")) {
                location = "https://other.test/index.js.md5";
                return 302;
            }
            if (path.equals("/denied/index.js.md5")) {
                return 401;
            }
            check(
                    AUTH.equals(getRequestProperty("Authorization")),
                    "auth scoped to explicit source");
            if (path.equals("/s/index.js.md5")) {
                location = "/real/index.js.md5";
                return 302;
            }
            if (path.equals("/real/index.js.md5")) body = "MD5 (index.js) = " + md5 + "\n";
            else if (path.equals("/real/index.js")) body = BUNDLE;
            else return 404;
            return 200;
        }

        @Override
        public String getHeaderField(String name) {
            if ("Location".equalsIgnoreCase(name)) return location;
            if ("Content-Type".equalsIgnoreCase(name)) return "application/octet-stream";
            return null;
        }

        @Override
        public InputStream getInputStream() {
            return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public InputStream getErrorStream() {
            return new ByteArrayInputStream(new byte[0]);
        }
    }

    private static String verifiedFixture(Context context, String address) throws Exception {
        CheckedScript script = CheckedScript.read(address);
        java.lang.reflect.Method install =
                SourceController.class.getDeclaredMethod(
                        "installOrWrapCheckedScript", Context.class, CheckedScript.class);
        install.setAccessible(true);
        return (String) install.invoke(null, context, script);
    }

    private static void reject(String url, int requests) {
        calls.clear();
        try {
            CheckedScript.read(url);
            throw new AssertionError("expected rejection");
        } catch (IOException expected) {
            String message = expected.getMessage();
            check(
                    message != null
                            && !message.contains(HOST)
                            && !message.contains("fixture")
                            && !message.contains("demo")
                            && !message.contains(AUTH),
                    "error must not include userinfo or auth");
        } catch (Exception other) {
            throw new AssertionError("unexpected exception type: " + other);
        }
        check(calls.size() == requests, "no request beyond rejection");
    }

    public static void main(String[] args) throws Exception {
        check(CheckedScript.isBundle(BUNDLE), "classic factory bundle");
        check(
                CheckedScript.isBundle("module['ex' + 'ports'] = {['st'+'art']: f, ['stop']: g};"),
                "bracketed lifecycle exports");
        check(
                CheckedScript.isBundle("const catServerFactory = {}; module.exports['start'] = f;"),
                "factory and bracket start");
        check(
                !CheckedScript.isBundle("module.exports = {start:f}; const stop = g;")
                        && !CheckedScript.isBundle("module.exports = {restart:f,stop:g};")
                        && !CheckedScript.isBundle("module.exports = {nested:{start:f,stop:g}};")
                        && !CheckedScript.isBundle(RULE),
                "ordinary scripts do not expose the bundle lifecycle");
        URL.setURLStreamHandlerFactory(
                protocol -> {
                    if (!"https".equals(protocol) && !"http".equals(protocol)) return null;
                    return new URLStreamHandler() {
                        @Override
                        protected URLConnection openConnection(URL url) {
                            return new Fixture(url);
                        }

                        @Override
                        protected URLConnection openConnection(URL url, Proxy p) {
                            return new Fixture(url);
                        }
                    };
                });
        hash = digest("SHA-256", BUNDLE);
        md5 = digest("MD5", BUNDLE);
        ruleMd5 = digest("MD5", RULE);
        Field endpoint = CatPawHost.class.getDeclaredField("endpoint");
        endpoint.setAccessible(true);
        endpoint.set(null, "http://127.0.0.1:9444/local");
        Context context = Context.class.getDeclaredConstructor().newInstance();

        check(
                "脚本源链接".equals(UiWidgets.classifyImportCandidate(ENTRY + "?name=other.zip")),
                "checked script path takes precedence over suffixes in query");
        check(
                "脚本源链接".equals(UiWidgets.classifyImportCandidate(BASE + "/cfg/index.config.js")),
                "index.config.js classified as script source");
        check(
                "地址已隐藏".equals(UiWidgets.importPreview(ENTRY)),
                "credentialed URL not shown in clipboard preview");
        check(
                UiWidgets.importPreview(BASE + "/normal.json").equals(BASE + "/normal.json"),
                "ordinary URL preview unchanged");
        String scriptUrl = Cms.normalizeHttp(ENTRY + "#private");
        try {
            SourceController.fetchImport(context, scriptUrl);
            throw new AssertionError("website-only CloudTV accepted a direct subscription");
        } catch (IOException expected) {
            check(
                    calls.isEmpty() && expected.getMessage().contains("登录网站"),
                    "direct subscription blocked before network access");
        }
        String config = verifiedFixture(context, scriptUrl);
        String origin = SourceController.importOrigin(scriptUrl);
        check(origin.isEmpty(), "do not remember authenticated URL");
        check(
                calls.size() == 4 && calls.get(2).equals("/real/index.js"),
                "script follows final digest directory");
        check(
                !config.contains("demo") && !config.contains(HOST) && !config.contains(AUTH),
                "no auth persisted");
        Cms.Config parsed = Cms.parseConfig(config, origin);
        check(
                parsed.sites.size() == 1
                        && parsed.sites.get(0).api.equals("catpaw://" + hash + "/api/video"),
                "mobile import produces local CatPaw route");
        check(
                "paw_fixture".equals(parsed.sites.get(0).key),
                "existing CatPaw station keeps the favorite lookup key");
        check(
                parsed.danmakuUrls.contains("https://dm.example.test/api?url={url}")
                        && parsed.parses.size() == 1,
                "CatPaw install preserves danmaku and parses alongside sites");
        Path installed =
                context.getFilesDir().toPath().resolve("catpaw").resolve(hash).resolve("index.cjs");
        check(
                java.util.Arrays.equals(
                        Files.readAllBytes(installed), BUNDLE.getBytes(StandardCharsets.UTF_8)),
                "only verified payload staged");

        // .cjs.md5 with GNU checksum format
        String cjsCfg = verifiedFixture(context, BASE + "/cjs/index.cjs.md5");
        check(
                Cms.parseConfig(cjsCfg, "")
                        .sites
                        .get(0)
                        .api
                        .equals("catpaw://" + hash + "/api/video"),
                ".cjs.md5 with GNU digest installs CatPaw bundle");

        // index.config.js resolves companion index.js.md5 (JSON digest format)
        check(CheckedScript.isConfigJs(BASE + "/cfg/index.config.js"), "isConfigJs matches");
        String companionCfg =
                verifiedFixture(
                        context,
                        CheckedScript.companionBundleCandidates(BASE + "/cfg/index.config.js")[0]);
        check(
                Cms.parseConfig(companionCfg, "")
                        .sites
                        .get(0)
                        .api
                        .equals("catpaw://" + hash + "/api/video"),
                "index.config.js resolves companion bundle via JSON digest");

        // Direct unauthenticated index.js CatPaw bundle (without .md5)
        String directCfg =
                new CatPawHost(context).install(Cms.fetchImport(BASE + "/direct/index.js"));
        check(
                Cms.parseConfig(directCfg, "")
                        .sites
                        .get(0)
                        .api
                        .equals("catpaw://" + hash + "/api/video"),
                "direct CatPaw bundle JS installs to local CatPaw host");
        check(
                SourceController.importOrigin(BASE + "/direct/index.js")
                        .equals(BASE + "/direct/index.js"),
                "unauthenticated direct index.js retains clean origin");
        String directCred = "fixture:demo@";
        check(
                SourceController.importOrigin("https://" + directCred + HOST + "/direct/index.js")
                        .isEmpty(),
                "authenticated direct index.js never persists credentials in origin");

        // Plain JS spider stays on JS route
        String plain = verifiedFixture(context, BASE + "/rule.js.md5");
        check(
                new JSONObject(plain)
                        .getJSONArray("sites")
                        .getJSONObject(0)
                        .getString("api")
                        .equals(BASE + "/rule.js"),
                "plain checked scripts stay on JS route");
        check(
                SourceController.importOrigin(BASE + "/config.json").equals(BASE + "/config.json"),
                "normal subscription retains origin");

        // CatVodOpen config_open.json (video.sites + video.parses + video.danmaku)
        String openJson =
                "{\"video\":{\"sites\":[{\"key\":\"open_cat\",\"name\":\"OpenCat\",\"type\":3,"
                        + "\"api\":\"https://open.example.test/spider.js\","
                        + "\"danmaku\":\"https://dm-site.example.test/api?url={url}\"}],"
                        + "\"parses\":[{\"name\":\"OpenP\",\"type\":1,\"url\":\"https://p.example.test/?url=\"}],"
                        + "\"danmaku\":\"https://dm-global.example.test/api?url={url}\"}}";
        Cms.Config openCfg =
                Cms.parseConfig(openJson, "https://open.example.test/config_open.json");
        check(
                openCfg.sites.size() == 1
                        && "open_cat".equals(openCfg.sites.get(0).key)
                        && "https://dm-site.example.test/api?url={url}"
                                .equals(openCfg.sites.get(0).danmakuUrl)
                        && openCfg.danmakuUrls.contains(
                                "https://dm-global.example.test/api?url={url}")
                        && openCfg.parses.size() == 1,
                "CatVodOpen config_open.json video.sites/parses/danmaku parsed cleanly");

        reject(ENTRY.replace("/s/", "/broken/"), 2);
        reject(ENTRY.replace("/s/", "/foreign/"), 1);
        reject(ENTRY.replace("/s/", "/denied/"), 1);
        reject(ENTRY.replace("https:", "http:"), 0);
        System.out.println(
                "PASS mobile CatPaw authenticated & CatVodOpen import: " + checks + " checks");
    }
}
