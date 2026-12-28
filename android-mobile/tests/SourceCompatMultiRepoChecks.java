package com.cloud.movie;

import com.github.catvod.Proxy;
import com.github.catvod.crawler.Spider;
import com.sun.net.httpserver.HttpServer;
import com.thegrizzlylabs.sardineandroid.DavResource;
import com.thegrizzlylabs.sardineandroid.Sardine;
import com.thegrizzlylabs.sardineandroid.impl.OkHttpSardine;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import okhttp3.OkHttpClient;
import org.json.JSONObject;

/**
 * Pure-JVM regression checks for Android Mobile multi-repo source compatibility: Proxy ABI,
 * Sardine/SpiderDebug shims, CspEngine Unicode & asset-.so pinning, Cms URL encoding/ext
 * resolution/PG proxy fallback, and JsEngine/NativePythonEngine compatibility.
 */
public final class SourceCompatMultiRepoChecks {
    private static int checks;

    private static void check(boolean cond, String label) {
        if (!cond) throw new AssertionError("FAILED: " + label);
        checks++;
        System.out.println("PASS " + label);
    }

    private static File writeZip(File target, String... entryNames) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(target))) {
            for (String name : entryNames) {
                zos.putNextEntry(new ZipEntry(name));
                zos.write("fixture".getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        return target;
    }

    // Include malformed authorities as raw test data. No fixture makes a network request.
    private static String jarAt(String authority) {
        return "https://" + authority + "/p.jar";
    }

    private static void checkWebsiteJars() throws Exception {
        String md5 = ";md5;0123456789ABCDEF0123456789ABCDEF";
        String host = "cdn.测试域.example";
        String endpoint = "https://" + host + ":8443/插件/main.jar?rev=1";
        String unicodeJar = endpoint + md5;
        for (String api : Arrays.asList("csp_JPJGuard", "csp_JpysGuard", "csp_T4Guard")) {
            JSONObject entry =
                    new JSONObject()
                            .put("key", "ct_anon")
                            .put("name", "测试线路")
                            .put("type", 3)
                            .put("api", api)
                            .put("jar", unicodeJar);
            if ("csp_T4Guard".equals(api)) entry.put("ext", "fixture");
            String raw =
                    new JSONObject().put("sites", new org.json.JSONArray().put(entry)).toString();
            Cms.Site site = Cms.parseConfig(raw, "").sites.get(0);
            check(
                    MobileWebsiteSources.allowed(site)
                            && CloudTvManagedSites.csp(site)
                            && unicodeJar.equals(site.jar),
                    "IDN plug-in admitted without rewriting " + api);
        }
        Cms.Site site = new Cms.Site();
        site.type = 3;
        site.api = "csp_JPJGuard";
        for (String jar :
                Arrays.asList(
                        endpoint,
                        Cms.normalizeHttp(endpoint),
                        "http://" + host + "/p.jar" + md5,
                        jarAt("[2001:db8::1]"))) {
            site.jar = jar;
            check(MobileWebsiteSources.allowed(site), "valid remote plug-in remains selectable");
        }
        for (String jar :
                Arrays.asList(
                        "",
                        "file:///private/p.jar",
                        "https:///p.jar",
                        "http://" + host + "/p.jar",
                        endpoint + ";md5;123",
                        unicodeJar + md5,
                        jarAt("name@" + host),
                        jarAt("name@cdn.example"),
                        jarAt("bad_name." + host),
                        jarAt(host + ":-1"),
                        jarAt(host + ":65536"))) {
            site.jar = jar;
            String reason = MobileWebsiteSources.unavailableReason(site);
            check(
                    !CloudTvManagedSites.csp(site) && !reason.isEmpty() && !reason.contains(host),
                    "invalid plug-in rejected with a non-sensitive reason");
        }
    }

    public static void main(String[] args) throws Exception {
        checkWebsiteJars();
        // 1. Host Proxy ABI
        Proxy.set(9988);
        check(Proxy.getPort() == 9988, "Proxy.set/getPort updates port");
        check("http://127.0.0.1:9988/proxy".equals(Proxy.getUrl()), "Proxy.getUrl()");
        check(
                "http://127.0.0.1:9988/proxy".equals(Proxy.getUrl(true)),
                "Proxy.getUrl(boolean local=true)");
        check(
                Proxy.getUrl(false).endsWith(":9988/proxy")
                        && Proxy.getUrl(false).startsWith("http://"),
                "Proxy.getUrl(boolean local=false)");
        check(
                "http://127.0.0.1:9988/proxy?do=js&site=demo&a=1"
                        .equals(Proxy.getUrl("demo", "a=1")),
                "Proxy.getUrl(siteKey, param)");
        Proxy.set(9978);

        // 2. Sardine & SpiderDebug shims + OkHttp 5
        OkHttpClient client = Spider.client();
        check(client != null, "Spider.client() initializes on OkHttp 5");
        Sardine sardine = new OkHttpSardine(client);
        sardine.setCredentials("u", "p", true);
        boolean sardineGetThrew = false;
        try {
            sardine.get(
                    "https://example.test/file", Collections.singletonMap("Range", "bytes=0-1"));
        } catch (IOException expected) {
            sardineGetThrew = true;
        }
        check(
                sardineGetThrew,
                "Sardine.get(url, headers) overload compiles and throws IOException");
        check(new DavResource().getContentType() != null, "DavResource stub usable");
        com.github.catvod.spider.crawler.SpiderDebug.log("ok");

        // 3. Spider.preferIpv4First
        InetAddress v6 = InetAddress.getByName("2001:db8::1");
        InetAddress v4 = InetAddress.getByName("198.51.100.2");
        Method preferV4 = Spider.class.getDeclaredMethod("preferIpv4First", List.class);
        preferV4.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<InetAddress> ordered =
                (List<InetAddress>) preferV4.invoke(null, Arrays.asList(v6, v4));
        check(
                ordered.size() == 2 && ordered.get(0).equals(v4) && ordered.get(1).equals(v6),
                "Spider.preferIpv4First prioritizes IPv4 ahead of IPv6");

        // 4. CspEngine Unicode eligibility & asset-.so pinning
        Cms.Site unicodeSite = new Cms.Site();
        unicodeSite.type = 3;
        unicodeSite.api = "csp_光鸭社区";
        check(CspEngine.eligible(unicodeSite), "CspEngine.eligible accepts Unicode class names");
        unicodeSite.api = "csp_bad..name";
        check(!CspEngine.eligible(unicodeSite), "CspEngine.eligible rejects double dot");
        unicodeSite.api = "csp_4KZhinan";
        check(
                CspEngine.eligible(unicodeSite),
                "CspEngine.eligible accepts digit-leading class names");
        unicodeSite.api = "csp_bad/name";
        check(!CspEngine.eligible(unicodeSite), "CspEngine.eligible rejects path separators");

        File tmpDir = File.createTempFile("mm-src-compat-", "");
        tmpDir.delete();
        tmpDir.mkdirs();
        try {
            File assetSoJar =
                    writeZip(
                            new File(tmpDir, "asset-so.jar"),
                            "classes.dex",
                            "assets/FishGuard-v8.so");
            File assetSubSoJar =
                    writeZip(
                            new File(tmpDir, "asset-sub-so.jar"),
                            "classes.dex",
                            "assets/libs/arm64-v8a/libstub.so");
            File pureDexJar = writeZip(new File(tmpDir, "pure-dex.jar"), "classes.dex");
            check(
                    CspEngine.hasEmbeddedNativeLibraries(assetSoJar),
                    "CspEngine detects top-level assets/*.so for ClassLoader pinning");
            check(
                    CspEngine.hasEmbeddedNativeLibraries(assetSubSoJar),
                    "CspEngine detects nested assets/libs/*/*.so for ClassLoader pinning");
            check(
                    !CspEngine.hasEmbeddedNativeLibraries(pureDexJar),
                    "CspEngine does not pin pure-DEX JAR without .so");
        } finally {
            File[] files = tmpDir.listFiles();
            if (files != null) for (File f : files) f.delete();
            tmpDir.delete();
        }

        // 5. Cms URL normalization & query encoding (pipe, Chinese, spaces, brackets)
        String piped =
                Cms.query(
                        "http://example.test/wanpan.php?type=quark|uc|baidu&keep=a%2Bb",
                        "wd", "测试");
        check(
                piped.contains("type=quark%7Cuc%7Cbaidu")
                        && piped.contains("keep=a%2Bb")
                        && piped.contains("wd=%E6%B5%8B%E8%AF%95"),
                "Cms.query percent-encodes pipes while preserving existing %2B");
        String normCn = Cms.normalizeHttp("https://example.test/脚本/测试 [1].js?q=a|b");
        check(
                normCn.contains("%E8%84%9A%E6%9C%AC")
                        && normCn.contains("%5B1%5D")
                        && normCn.contains("q=a%7Cb"),
                "Cms.normalizeHttp encodes Chinese chars, spaces, brackets, and pipes");

        // 6. Cms.withoutComments escapes raw control characters inside JSON strings
        String multilineJson =
                "{\"sites\":[{\"key\":\"s1\",\"name\":\"第一行\n第二行\t测试\",\"type\":1,\"api\":\"https://example.test/api\"}]}";
        JSONObject parsedMultiline = new JSONObject(Cms.withoutComments(multilineJson));
        check(
                "第一行\n第二行\t测试"
                        .equals(
                                parsedMultiline
                                        .getJSONArray("sites")
                                        .getJSONObject(0)
                                        .getString("name")),
                "Cms.withoutComments escapes unescaped newlines/tabs inside JSON strings");

        // 7. Cms.parseConfig smart upstream base inference + $$$ ext resolution
        String mirroredJson =
                "{"
                        + "\"spider\":\"https://upstream.example.test/p/sp.jar\","
                        + "\"sites\":["
                        + "{\"key\":\"a1\",\"name\":\"A1\",\"type\":3,\"api\":\"https://upstream.example.test/p/lib/alist.min.js\",\"ext\":\"./lib/alist.json\"},"
                        + "{\"key\":\"w1\",\"name\":\"W1\",\"type\":3,\"api\":\"csp_Wogg\",\"ext\":\"https://upstream.example.test/p/lib/tokenm.json$$$https://mirror.example.test/$$$null$$$1$$$./lib/wogg.json$$$WOGG\"},"
                        + "{\"key\":\"d1\",\"name\":\"D1\",\"type\":3,\"api\":\"csp_Douban\",\"ext\":{\"json\":\"./lib/douban.json\",\"config\":\"../shared/cfg.json\"}}"
                        + "]}";
        Cms.Config mirroredCfg = Cms.parseConfig(mirroredJson, "https://proxy.example.test/tv/pg");
        check(
                "https://upstream.example.test/p/lib/alist.json"
                        .equals(mirroredCfg.sites.get(0).ext),
                "Mirrored config resolves ./lib/alist.json against upstream spider base");
        check(
                "https://upstream.example.test/p/lib/tokenm.json$$$https://mirror.example.test/$$$null$$$1$$$https://upstream.example.test/p/lib/wogg.json$$$WOGG"
                        .equals(mirroredCfg.sites.get(1).ext),
                "Mirrored config resolves ./lib/wogg.json inside $$$ ext segments");
        JSONObject d1Ext = (JSONObject) mirroredCfg.sites.get(2).ext;
        check(
                "https://upstream.example.test/p/lib/douban.json".equals(d1Ext.getString("json"))
                        && "https://upstream.example.test/shared/cfg.json"
                                .equals(d1Ext.getString("config")),
                "Mirrored config resolves relative JSONObject ext fields");

        // Ensure normal CDN-hosted spider still resolves ./ against origin
        String cdnSpiderJson =
                "{"
                        + "\"spider\":\"https://cdn.example.test/assets/sp.jar\","
                        + "\"sites\":["
                        + "{\"key\":\"r1\",\"name\":\"R1\",\"type\":3,\"api\":\"./lib/drpy.js\",\"ext\":\"./lib/rule.json\"}"
                        + "]}";
        Cms.Config cdnCfg =
                Cms.parseConfig(cdnSpiderJson, "https://repo.example.test/box/config.json");
        check(
                "https://repo.example.test/box/lib/drpy.js".equals(cdnCfg.sites.get(0).api)
                        && "https://repo.example.test/box/lib/rule.json"
                                .equals(cdnCfg.sites.get(0).ext),
                "Normal repo with CDN-hosted spider keeps origin-relative resolution");

        // 8. Cms.imageRequest @Headers JSON & pipe syntax
        Cms.ImageRequest img1 =
                Cms.imageRequest(
                        "https://img.example.test/a.jpg@Headers={\"Referer\":\"https://ref.example.test\",\"User-Agent\":\"DemoUA\"}");
        check(
                "https://img.example.test/a.jpg".equals(img1.url)
                        && "https://ref.example.test".equals(img1.headers.get("Referer"))
                        && "DemoUA".equals(img1.headers.get("User-Agent")),
                "Cms.imageRequest parses @Headers={...}");
        Cms.ImageRequest img2 =
                Cms.imageRequest(
                        "https://img.example.test/b.jpg|Referer="
                                + "https://r2.example.test"
                                + "|Cookie=a=1");
        check(
                "https://img.example.test/b.jpg".equals(img2.url)
                        && "https://r2.example.test".equals(img2.headers.get("Referer"))
                        && "a=1".equals(img2.headers.get("Cookie")),
                "Cms.imageRequest parses pipe-delimited headers");

        // 9. Local Go-proxy forwarding fallback (ConnectException & HTTP 500)
        HttpServer targetServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        HttpServer failingProxy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int closedPort;
        try (ServerSocket tmpSock = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            closedPort = tmpSock.getLocalPort();
        }
        try {
            targetServer.createContext(
                    "/api",
                    ex -> {
                        byte[] resp = "{\"code\":1,\"list\":[]}".getBytes(StandardCharsets.UTF_8);
                        ex.getResponseHeaders().set("Content-Type", "application/json");
                        ex.sendResponseHeaders(200, resp.length);
                        try (OutputStream out = ex.getResponseBody()) {
                            out.write(resp);
                        }
                    });
            failingProxy.createContext(
                    "/",
                    ex -> {
                        ex.sendResponseHeaders(500, -1);
                        ex.close();
                    });
            targetServer.start();
            failingProxy.start();
            String directTarget =
                    "http://127.0.0.1:" + targetServer.getAddress().getPort() + "/api?ac=list";
            String deadProxyUrl = "http://127.0.0.1:" + closedPort + "/p/0/proxy/" + directTarget;
            String err500ProxyUrl =
                    "http://127.0.0.1:"
                            + failingProxy.getAddress().getPort()
                            + "/p/0/proxy/"
                            + directTarget;
            check(
                    directTarget.equals(Cms.unwrapLocalProxyForwardUrl(deadProxyUrl)),
                    "Cms.unwrapLocalProxyForwardUrl extracts inner URL");
            check(
                    Cms.fetch(deadProxyUrl, Collections.emptyMap()).contains("\"code\":1"),
                    "Cms.fetch falls back to direct target when local Go-proxy refuses connection");
            check(
                    Cms.fetch(err500ProxyUrl, Collections.emptyMap()).contains("\"code\":1"),
                    "Cms.fetch falls back to direct target when local Go-proxy returns HTTP 500");
        } finally {
            targetServer.stop(0);
            failingProxy.stop(0);
        }

        // 10. JsEngine / NativePythonEngine detection & HTML selector upgrades
        check(
                JsEngine.looksLikeJavaScriptSource(
                        "const x=1;__JS_SPIDER__={init:()=>{},home:()=>{}};"),
                "JsEngine detects __JS_SPIDER__ JS inside .py-named files");
        check(
                JsEngine.looksLikeJavaScriptSource(
                        "import { a } from './b.js';\nexport default { init(){} };"),
                "JsEngine detects ES module JavaScript");
        check(
                !JsEngine.looksLikeJavaScriptSource(
                        "# coding=utf-8\nimport sys\nimport json\nfrom base.spider import Spider\nclass Spider(Spider):\n    def init(self, extend=''):\n        var_js = 'var a = 1;'\n        pass\n"),
                "JsEngine does not misclassify Python Spider with `import sys` as JavaScript");
        check(
                !JsEngine.looksLikeJavaScriptSource(
                        "import requests\nimport re\n\ndef fetch():\n    return requests.get('https://example.test')\n"),
                "JsEngine does not misclassify generic Python script with `import` as JavaScript");
        check(
                CspEngine.isValidSpiderClassName("4KZhinan"),
                "CspEngine.isValidSpiderClassName accepts digit-leading spider class like 4KZhinan");
        check(
                okhttp3.internal.http.HttpDate.parse("Wed, 21 Oct 2015 07:28:00 GMT") != null,
                "okhttp3.internal.http.HttpDate.parse parses RFC1123 HTTP dates for OkHttp 3 spiders");
        Cms.Site pyPrefixed = new Cms.Site();
        pyPrefixed.type = 3;
        pyPrefixed.api = "py_demo";
        pyPrefixed.ext = "https://example.test/demo.py";
        check(
                NativePythonEngine.eligible(pyPrefixed),
                "NativePythonEngine.eligible accepts py_ api with .py ext");

        Method htmlMethod =
                JsEngine.class.getDeclaredMethod("html", String.class, String.class, String.class);
        htmlMethod.setAccessible(true);
        String sampleHtml =
                "<div class='box'><p class='title'>剧名<em>广告</em></p><ul class='ep'><li>第1集</li><li>第2集:ID=9527</li></ul></div>";
        String textNoAd =
                (String) htmlMethod.invoke(null, sampleHtml, "p.missing||p.title--em&&Text", "one");
        check("剧名".equals(textNoAd), "JsEngine.html supports || fallback and -- exclusion");
        String lastEqRegex =
                (String)
                        htmlMethod.invoke(
                                null, sampleHtml, "ul.ep li:eq(-1)&&Text&&ID=(\\d+)", "one");
        check(
                "9527".equals(lastEqRegex),
                "JsEngine.html supports negative :eq(-1) and trailing regex capture");

        System.out.println("ALL " + checks + " MULTI-REPO SOURCE COMPAT CHECKS PASSED");
    }
}
