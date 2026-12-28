package com.pilipala.marcomovie;

import android.content.Context;
import com.pilipala.catpaw.CatPawHost;
import com.pilipala.emby.CheckedScript;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/** Only synthetic, inert bytes. Intercepts HTTP(S) and loopback without opening real sockets. */
public final class TvCatPawImportChecks {
    private static final String BUNDLE =
            "const catServerFactory = {}; module.exports = { start: () => {} };";
    private static final String OBFUSCATED_BUNDLE = buildObfuscatedLargeBundle();
    private static final String HOST = "bundle.test";
    private static final String CDN_HOST = "cdn.test";
    private static final String BASE = "https://" + HOST;
    private static final String AUTH =
            "Basic "
                    + Base64.getEncoder()
                            .encodeToString(
                                    "fixture+p:demo@value".getBytes(StandardCharsets.UTF_8));
    private static final String HTTP_ENTRY =
            "http://" + "fixture%2Bp:demo%40value" + "@" + HOST + "/httpcdn/index.js.md5";
    private static final List<String> calls = new ArrayList<>();
    private static int checks;
    private static String hash, obfHash, md5, obfMd5;

    private static String buildObfuscatedLargeBundle() {
        StringBuilder sb = new StringBuilder(2 * 1024 * 1024 + 256);
        String pad = "// tv synthetic obfuscated bundle padding 0123456789abcdef01234567\n";
        while (sb.length() < 2 * 1024 * 1024 + 64) sb.append(pad);
        sb.append("async function start(){} async function stop(){}");
        sb.append("module['expor'+'ts']={'start':start,'stop':stop};");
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
                        "only verified bundle installed");
                body =
                        "{\"sites\":[{\"name\":\"SyntheticTv\",\"key\":\"fixture\",\"api\":\"catpaw://"
                                + activeHash
                                + "/api/spider/%E5%B0%91%E5%84%BF%E6%95%99%E8%82%B2/3\"}]}";
                return 200;
            }
            if (CDN_HOST.equals(url.getHost())) {
                check(
                        getRequestProperty("Authorization") == null,
                        "Authorization stripped on cross-origin CDN redirect");
                if (path.equals("/thd_file/bundle.jpg")) {
                    body = BUNDLE;
                    return 200;
                }
                if (path.equals("/thd_file/tampered.jpg")) {
                    body = "tampered";
                    return 200;
                }
                return 404;
            }
            check(HOST.equals(url.getHost()), "only original host or CDN");
            if (path.equals("/obf/index.js.md5")) {
                body = obfMd5;
                return 200;
            }
            if (path.equals("/obf/index.js")) {
                body = OBFUSCATED_BUNDLE;
                return 200;
            }
            if (path.equals("/cfg/index.js.md5")) {
                body = md5;
                return 200;
            }
            if (path.equals("/cfg/index.js")) {
                body = BUNDLE;
                return 200;
            }
            if (path.equals("/direct/index.js")) {
                body = BUNDLE;
                return 200;
            }
            if (path.equals("/foreign/index.js.md5")) {
                location = "https://other.test/index.js.md5";
                return 302;
            }
            if (path.equals("/denied/index.js.md5")) {
                return 401;
            }
            check(AUTH.equals(getRequestProperty("Authorization")), "auth scoped to original host");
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
            return 404;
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

    private static void reject(Context context, String url, int expectedCalls) {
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
                    "TV error must not leak credentials or host");
        } catch (Exception other) {
            throw new AssertionError("unexpected exception: " + other);
        }
        check(
                calls.size() == expectedCalls,
                "expected " + expectedCalls + " calls, got " + calls.size());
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
        Field endpoint = CatPawHost.class.getDeclaredField("endpoint");
        endpoint.setAccessible(true);
        endpoint.set(null, "http://127.0.0.1:9445/local");
        Context context = Context.class.getDeclaredConstructor().newInstance();

        // Obfuscated >2 MB CatPaw bundle on TV
        calls.clear();
        String obfCfg = SourceController.fetchImport(context, BASE + "/obf/index.js.md5");
        Cms.Config obfParsed = Cms.parseConfig(obfCfg, "");
        check(
                obfParsed.sites.size() == 1
                        && obfParsed
                                .sites
                                .get(0)
                                .api
                                .equals(
                                        "catpaw://"
                                                + obfHash
                                                + "/api/spider/%E5%B0%91%E5%84%BF%E6%95%99%E8%82%B2/3"),
                "TV imports obfuscated >2 MB CatPaw bundle and percent-encoded Chinese spider API");

        // HTTP Basic Auth + cross-origin CDN redirect on TV
        calls.clear();
        String httpCfg = SourceController.fetchImport(context, HTTP_ENTRY);
        check(
                SourceController.importOrigin(HTTP_ENTRY).isEmpty(),
                "TV never persists credentialed URL in importOrigin");
        String directCred = "fixture:demo@";
        check(
                SourceController.importOrigin("http://" + directCred + HOST + "/direct/index.js")
                        .isEmpty(),
                "TV never persists direct HTTP credentialed URL in importOrigin");
        check(
                calls.size() == 4
                        && calls.get(0).equals(HOST + "/httpcdn/index.js.md5")
                        && calls.get(1).equals(HOST + "/httpcdn/index.js")
                        && calls.get(2).equals(CDN_HOST + "/thd_file/bundle.jpg"),
                "TV follows cross-origin CDN redirect with stripped Authorization");
        check(
                !httpCfg.contains("demo") && !httpCfg.contains(HOST) && !httpCfg.contains(AUTH),
                "TV config persists no credentials");
        Cms.Config httpParsed = Cms.parseConfig(httpCfg, "");
        check(
                httpParsed.sites.size() == 1
                        && httpParsed.sites.get(0).api.startsWith("catpaw://" + hash + "/api/"),
                "TV HTTP Basic Auth CatPaw bundle installs cleanly");

        // TV companion index.config.js and direct index.js parity
        check(CheckedScript.isConfigJs(BASE + "/cfg/index.config.js"), "isConfigJs matches on TV");
        String compCfg = SourceController.fetchImport(context, BASE + "/cfg/index.config.js");
        check(
                Cms.parseConfig(compCfg, "").sites.get(0).api.startsWith("catpaw://" + hash + "/"),
                "TV resolves index.config.js companion bundle");
        // TV direct index.js via real TvDualStackHttp (OkHttp) against a loopback HTTP fixture
        HttpServer loopback = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        loopback.createContext(
                "/direct/index.js",
                exchange -> {
                    byte[] out = BUNDLE.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders()
                            .add("Content-Type", "application/javascript; charset=utf-8");
                    exchange.sendResponseHeaders(200, out.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(out);
                    }
                });
        loopback.start();
        try {
            String directUrl =
                    "http://127.0.0.1:" + loopback.getAddress().getPort() + "/direct/index.js";
            String directCfg = SourceController.fetchImport(context, directUrl);
            check(
                    Cms.parseConfig(directCfg, "")
                            .sites
                            .get(0)
                            .api
                            .startsWith("catpaw://" + hash + "/"),
                    "TV installs direct CatPaw bundle JS");
            check(
                    SourceController.importOrigin(directUrl).equals(directUrl),
                    "TV retains clean origin for unauthenticated direct index.js");
        } finally {
            loopback.stop(0);
        }

        // Adversarial rejections
        reject(context, HTTP_ENTRY.replace("/httpcdn/", "/httpcdn-badmd5/"), 3);
        reject(context, BASE + "/foreign/index.js.md5", 1);
        reject(context, BASE + "/denied/index.js.md5", 1);

        System.out.println("PASS TV CatPaw authenticated & CDN import: " + checks + " checks");
    }
}
