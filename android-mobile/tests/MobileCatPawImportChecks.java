package com.pilipala.marcomovie;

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
    private static final String OBFUSCATED_BUNDLE = buildObfuscatedLargeBundle();
    private static final String OVERSIZED_NON_BUNDLE = buildOversizedNonBundle();
    private static final String RULE = "module.exports = { home: () => ({}) };";
    private static final String HOST = "bundle.test";
    private static final String CDN_HOST = "cdn.test";
    private static final String BASE = "https://" + HOST;
    private static final String HTTP_BASE = "http://" + HOST;
    private static final String AUTH =
            "Basic "
                    + Base64.getEncoder()
                            .encodeToString(
                                    "fixture+p:demo@value".getBytes(StandardCharsets.UTF_8));
    private static final String ENTRY =
            "https://" + "fixture%2Bp:demo%40value" + "@" + HOST + "/s/index.js.md5";
    private static final String HTTP_ENTRY =
            "http://" + "fixture%2Bp:demo%40value" + "@" + HOST + "/httpcdn/index.js.md5";
    private static final List<String> calls = new ArrayList<>();
    private static int checks;
    private static String hash, obfHash, md5, obfMd5, oversizedMd5, ruleMd5;

    private static String buildObfuscatedLargeBundle() {
        StringBuilder sb = new StringBuilder(2 * 1024 * 1024 + 256);
        sb.append("const _0x1=['demo'];");
        String pad = "// synthetic obfuscated padding 0123456789abcdef0123456789abcdef\n";
        while (sb.length() < 2 * 1024 * 1024 + 64) sb.append(pad);
        sb.append("async function start(){} async function stop(){}");
        sb.append("module['expor'+'ts']={'start':start,'stop':stop,'_test':{'SITES':[]}};");
        return sb.toString();
    }

    private static String buildOversizedNonBundle() {
        StringBuilder sb = new StringBuilder(2 * 1024 * 1024 + 256);
        String pad = "// synthetic non-bundle spider padding 0123456789abcdef0123456789\n";
        while (sb.length() < 2 * 1024 * 1024 + 64) sb.append(pad);
        sb.append("module.exports = { _nested: { start: 1, stop: 2 }, home: () => ({}) };");
        return sb.toString();
    }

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
            calls.add(u.getHost() + u.getFile());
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
                String activeHash = path.equals("/local/" + obfHash + "/t4") ? obfHash : hash;
                check(
                        path.equals("/local/" + hash + "/t4")
                                || path.equals("/local/" + obfHash + "/t4"),
                        "only verified bundle is installed");
                body =
                        "{\"sites\":[{\"name\":\"Synthetic\",\"key\":\"fixture\",\"api\":\"catpaw://"
                                + activeHash
                                + "/api/video\"}],"
                                + "\"danmaku\":\"https://dm.example.test/api?url={url}\","
                                + "\"parses\":[{\"name\":\"P1\",\"type\":1,\"url\":\"https://parse.example.test/?url=\"}]}";
                return 200;
            }
            if (CDN_HOST.equals(url.getHost())) {
                check(
                        getRequestProperty("Authorization") == null,
                        "Authorization MUST be stripped on cross-origin CDN redirect");
                if (path.equals("/thd_file/bundle.jpg")) {
                    body = BUNDLE;
                    return 200;
                }
                if (path.equals("/thd_file/tampered.jpg")) {
                    body = "tampered-cdn-bytes";
                    return 200;
                }
                if (path.equals("/thd_file/rule.jpg")) {
                    body = RULE;
                    return 200;
                }
                return 404;
            }
            check(HOST.equals(url.getHost()), "only original authority or explicit CDN");
            if (path.startsWith("/rule.")) {
                check(
                        getRequestProperty("Authorization") == null,
                        "no authorization cached on later import");
                body = path.endsWith(".md5") ? ruleMd5 : RULE;
                return 200;
            }
            if (path.equals("/rulecdn/rule.js.md5")) {
                body = ruleMd5;
                return 200;
            }
            if (path.equals("/rulecdn/rule.js")) {
                location = "http://" + CDN_HOST + "/thd_file/rule.jpg";
                return 302;
            }
            if (path.equals("/obf/index.js.md5")) {
                body = obfMd5 + "\n";
                return 200;
            }
            if (path.equals("/obf/index.js")) {
                body = OBFUSCATED_BUNDLE;
                return 200;
            }
            if (path.equals("/oversized/index.js.md5")) {
                body = oversizedMd5;
                return 200;
            }
            if (path.equals("/oversized/index.js")) {
                body = OVERSIZED_NON_BUNDLE;
                return 200;
            }
            if (path.equals("/ua403/index.js.md5")) {
                if ("okhttp/3.15".equals(getRequestProperty("User-Agent"))) return 403;
                body = md5;
                return 200;
            }
            if (path.equals("/ua403/index.js")) {
                body = BUNDLE;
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
            if (path.equals("/httpcdn/index.js.md5")) {
                body = md5;
                return 200;
            }
            if (path.equals("/httpcdn/index.js")) {
                location = "http://" + CDN_HOST + "/thd_file/bundle.jpg";
                return 302;
            }
            if (path.equals("/httpcdn-badmd5/index.js.md5")) {
                body = md5;
                return 200;
            }
            if (path.equals("/httpcdn-badmd5/index.js")) {
                location = "http://" + CDN_HOST + "/thd_file/tampered.jpg";
                return 302;
            }
            if (path.equals("/httpcdn-userinfo/index.js.md5")) {
                body = md5;
                return 200;
            }
            if (path.equals("/httpcdn-userinfo/index.js")) {
                String injected = "fixture:pw@";
                location = "http://" + injected + CDN_HOST + "/thd_file/bundle.jpg";
                return 302;
            }
            if (path.equals("/httpcdn-file/index.js.md5")) {
                body = md5;
                return 200;
            }
            if (path.equals("/httpcdn-file/index.js")) {
                location = "file:///etc/passwd";
                return 302;
            }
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

    private static void reject(Context context, String url, int requests) {
        calls.clear();
        try {
            SourceController.fetchImport(context, url);
            throw new AssertionError("expected rejection for " + url);
        } catch (IOException expected) {
            String message = expected.getMessage();
            check(
                    message != null
                            && !message.contains(HOST)
                            && !message.contains(CDN_HOST)
                            && !message.contains("fixture")
                            && !message.contains("demo")
                            && !message.contains(AUTH),
                    "error must not include userinfo or auth");
        } catch (Exception other) {
            throw new AssertionError("unexpected exception type: " + other);
        }
        check(calls.size() == requests, "expected " + requests + " calls, got " + calls.size());
    }

    public static void main(String[] args) throws Exception {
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
        obfHash = digest("SHA-256", OBFUSCATED_BUNDLE);
        md5 = digest("MD5", BUNDLE);
        obfMd5 = digest("MD5", OBFUSCATED_BUNDLE);
        oversizedMd5 = digest("MD5", OVERSIZED_NON_BUNDLE);
        ruleMd5 = digest("MD5", RULE);
        Field endpoint = CatPawHost.class.getDeclaredField("endpoint");
        endpoint.setAccessible(true);
        endpoint.set(null, "http://127.0.0.1:9444/local");
        Context context = Context.class.getDeclaredConstructor().newInstance();

        check(CheckedScript.isBundle(OBFUSCATED_BUNDLE), "obfuscated start/stop bundle recognized");
        check(
                !CheckedScript.isBundle(OVERSIZED_NON_BUNDLE),
                "nested start/stop inside plain spider is not misclassified as bundle");
        check(!CheckedScript.isBundle(RULE), "plain spider is not a bundle");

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
        String config = SourceController.fetchImport(context, scriptUrl);
        String origin = SourceController.importOrigin(scriptUrl);
        check(origin.isEmpty(), "do not remember authenticated URL");
        check(
                calls.size() == 4 && calls.get(2).equals(HOST + "/real/index.js"),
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
                parsed.danmakuUrls.contains("https://dm.example.test/api?url={url}")
                        && parsed.parses.size() == 1,
                "CatPaw install preserves danmaku and parses alongside sites");
        Path installed =
                context.getFilesDir().toPath().resolve("catpaw").resolve(hash).resolve("index.cjs");
        check(
                java.util.Arrays.equals(
                        Files.readAllBytes(installed), BUNDLE.getBytes(StandardCharsets.UTF_8)),
                "only verified payload staged");

        // Obfuscated >2 MB CatPaw bundle (without literal catServerFactory) imports cleanly
        calls.clear();
        String obfCfg = SourceController.fetchImport(context, BASE + "/obf/index.js.md5");
        check(
                Cms.parseConfig(obfCfg, "")
                        .sites
                        .get(0)
                        .api
                        .equals("catpaw://" + obfHash + "/api/video"),
                "obfuscated >2 MB CatPaw bundle installs to local CatPaw host");

        // HTTP Basic Auth + cross-origin CDN 302 redirect strips Authorization and verifies MD5
        calls.clear();
        String httpCdnUrl = Cms.normalizeHttp(HTTP_ENTRY);
        String httpCdnCfg = SourceController.fetchImport(context, httpCdnUrl);
        check(
                SourceController.importOrigin(httpCdnUrl).isEmpty(),
                "HTTP credentialed URL never persisted in origin");
        check(
                calls.size() == 4
                        && calls.get(0).equals(HOST + "/httpcdn/index.js.md5")
                        && calls.get(1).equals(HOST + "/httpcdn/index.js")
                        && calls.get(2).equals(CDN_HOST + "/thd_file/bundle.jpg"),
                "HTTP Basic Auth follows CDN payload redirect cleanly");
        check(
                !httpCdnCfg.contains("demo")
                        && !httpCdnCfg.contains(HOST)
                        && !httpCdnCfg.contains(CDN_HOST)
                        && !httpCdnCfg.contains(AUTH),
                "HTTP CDN import persists no auth or remote hosts");
        check(
                Cms.parseConfig(httpCdnCfg, "")
                        .sites
                        .get(0)
                        .api
                        .equals("catpaw://" + hash + "/api/video"),
                "HTTP Basic Auth CDN bundle installs to local CatPaw host");

        // HTTP 403 on okhttp UA retries with browser UA
        calls.clear();
        String uaCfg = SourceController.fetchImport(context, BASE + "/ua403/index.js.md5");
        check(
                Cms.parseConfig(uaCfg, "")
                        .sites
                        .get(0)
                        .api
                        .equals("catpaw://" + hash + "/api/video"),
                "HTTP 403 retries once with browser UA");

        // .cjs.md5 with GNU checksum format
        String cjsCfg = SourceController.fetchImport(context, BASE + "/cjs/index.cjs.md5");
        check(
                Cms.parseConfig(cjsCfg, "")
                        .sites
                        .get(0)
                        .api
                        .equals("catpaw://" + hash + "/api/video"),
                ".cjs.md5 with GNU digest installs CatPaw bundle");

        // index.config.js resolves companion index.js.md5 (JSON digest format)
        check(CheckedScript.isConfigJs(BASE + "/cfg/index.config.js"), "isConfigJs matches");
        String companionCfg = SourceController.fetchImport(context, BASE + "/cfg/index.config.js");
        check(
                Cms.parseConfig(companionCfg, "")
                        .sites
                        .get(0)
                        .api
                        .equals("catpaw://" + hash + "/api/video"),
                "index.config.js resolves companion bundle via JSON digest");

        // Direct unauthenticated index.js CatPaw bundle (without .md5)
        String directCfg = SourceController.fetchImport(context, BASE + "/direct/index.js");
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
        check(
                SourceController.importOrigin("http://" + directCred + HOST + "/direct/index.js")
                        .isEmpty(),
                "HTTP authenticated direct index.js never persists credentials in origin");

        // Plain JS spider stays on JS route (and cross-origin CDN redirect preserves logical base)
        String plain = SourceController.fetchImport(context, BASE + "/rule.js.md5");
        check(
                new JSONObject(plain)
                        .getJSONArray("sites")
                        .getJSONObject(0)
                        .getString("api")
                        .equals(BASE + "/rule.js"),
                "plain checked scripts stay on JS route");
        String plainCdn = SourceController.fetchImport(context, BASE + "/rulecdn/rule.js.md5");
        check(
                new JSONObject(plainCdn)
                        .getJSONArray("sites")
                        .getJSONObject(0)
                        .getString("api")
                        .equals(BASE + "/rulecdn/rule.js"),
                "cross-origin CDN payload redirect preserves logical script base");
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

        reject(context, ENTRY.replace("/s/", "/broken/"), 2);
        reject(context, ENTRY.replace("/s/", "/foreign/"), 1);
        reject(context, ENTRY.replace("/s/", "/denied/"), 1);
        reject(context, BASE + "/oversized/index.js.md5", 2);
        reject(context, HTTP_ENTRY.replace("/httpcdn/", "/httpcdn-badmd5/"), 3);
        reject(context, HTTP_ENTRY.replace("/httpcdn/", "/httpcdn-userinfo/"), 2);
        reject(context, HTTP_ENTRY.replace("/httpcdn/", "/httpcdn-file/"), 2);
        String badUser = "nocolon@";
        reject(context, "http://" + badUser + HOST + "/httpcdn/index.js.md5", 0);
        System.out.println(
                "PASS mobile CatPaw authenticated & CatVodOpen import: " + checks + " checks");
    }
}
