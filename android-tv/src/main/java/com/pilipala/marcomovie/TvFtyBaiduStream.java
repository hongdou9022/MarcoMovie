package com.pilipala.marcomovie;

import java.lang.reflect.Method;
import java.net.URI;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Routes dead FTY {@code *Guard} Baidu local-proxy URLs ({@code 127.0.0.1:6677/proxy/play/嘟嘟盘/...})
 * to {@code Cloud_baidu.proxys(...)} through {@link LocalProxy}.
 */
final class TvFtyBaiduStream {
    static final String ACTION = "mm_fty_baidu";
    private static volatile TvFtyBaiduStream current;
    private final String id = UUID.randomUUID().toString();
    private final Method read;
    private final CspEngine owner;
    private final String accountDigest;

    private TvFtyBaiduStream(Method read, CspEngine owner, String cookie) {
        this.read = read;
        this.owner = owner;
        this.accountDigest = TvFtyQuarkSession.sha256Hex(cookie);
    }

    static boolean matches(String flag, String address) {
        if (flag == null || address == null) return false;
        String lowerFlag = flag.toLowerCase(Locale.ROOT);
        if (!lowerFlag.contains("嘟嘟")
                && !lowerFlag.contains("百度")
                && !lowerFlag.contains("baidu")) {
            return false;
        }
        try {
            URI uri = URI.create(Cms.normalizeHttp(address.trim()));
            return "http".equalsIgnoreCase(uri.getScheme())
                    && "127.0.0.1".equals(uri.getHost())
                    && uri.getUserInfo() == null
                    && uri.getPort() >= 6677
                    && uri.getPort() < 7000
                    && uri.getPath() != null
                    && uri.getPath().startsWith("/proxy/play/");
        } catch (Exception invalid) {
            return false;
        }
    }

    static String route(CspEngine engine, String flag, String raw) {
        if (engine == null
                || engine.site == null
                || engine.site.api == null
                || flag == null
                || ProxyAddress.port <= 0) {
            return raw;
        }
        try {
            JSONObject result = new JSONObject(raw);
            JSONArray qualities = new JSONArray();
            String selected = MediaOptions.extractPlayUrl(result.opt("url"), qualities);
            selected = MediaOptions.stripInlineHeaders(selected, new HashMap<String, String>());
            if (!matches(flag, selected) || qualities.length() > 1) return raw;
            String cookie =
                    NetdiskCookieSync.approvedCredentials(
                                    CspEngine.unwrapApplication(engine.app),
                                    engine.config,
                                    engine.site)
                            .get("baidu");
            if (cookie == null || cookie.isEmpty()) return raw;
            if (TvCloudShareResolver.deliversLocalProxyBytes(Cms.normalizeHttp(selected), null)) {
                return raw;
            }
            Class<?> drive = null;
            Class<?> pan = TvFtyQuarkSession.findPanClass(engine.spider);
            if (pan != null && pan.getClassLoader() != null) {
                try {
                    Class<?> c =
                            Class.forName(
                                    "com.github.catvod.spider.Cloud_baidu",
                                    false,
                                    pan.getClassLoader());
                    if (c.getClassLoader() == pan.getClassLoader()) {
                        drive = c;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (drive == null && engine.spider != null) {
                for (ClassLoader cl :
                        CspEngine.collectPluginLoaders(
                                engine.spider.getClass().getClassLoader(), engine.spider)) {
                    if (cl == null) continue;
                    try {
                        Class<?> c =
                                Class.forName("com.github.catvod.spider.Cloud_baidu", false, cl);
                        if (c.getClassLoader() == cl) {
                            drive = c;
                            break;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (drive == null) return raw;
            Method read = drive.getMethod("proxys", Map.class, Map.class, String.class);
            if (!java.lang.reflect.Modifier.isStatic(read.getModifiers())
                    || read.getReturnType() != Object[].class) {
                return raw;
            }
            TvFtyBaiduStream stream = new TvFtyBaiduStream(read, engine, cookie);
            String url =
                    LocalProxy.rewrite(
                            "http://127.0.0.1:9978/proxy?do=" + ACTION + "&stream=" + stream.id);
            result.put("url", url);
            current = stream;
            AppLog.i("CloudPlayback", "FTY Baidu drive reader selected");
            return result.toString();
        } catch (Throwable unavailable) {
            return raw;
        }
    }

    static Object[] resolve(String id, Map<String, String> requestHeaders) throws Exception {
        TvFtyBaiduStream stream = current;
        if (stream == null || id == null || !stream.id.equals(id)) return null;
        String cookie =
                NetdiskCookieSync.approvedCredentials(
                                CspEngine.unwrapApplication(stream.owner.app),
                                stream.owner.config,
                                stream.owner.site)
                        .get("baidu");
        if (cookie == null || !stream.accountDigest.equals(TvFtyQuarkSession.sha256Hex(cookie))) {
            return null;
        }
        Map<String, String> headers = new HashMap<>();
        if (requestHeaders != null) {
            for (String name : new String[] {"range", "user-agent", "accept"}) {
                String value = requestHeaders.get(name);
                if (value == null) value = requestHeaders.get(name.toUpperCase(Locale.ROOT));
                if (value != null) headers.put(name, value);
            }
        }
        return (Object[]) stream.read.invoke(null, new HashMap<String, String>(), headers, "");
    }
}
