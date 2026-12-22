package com.cloud.movie;

import java.lang.reflect.Method;
import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.json.JSONObject;

/** Routes FTY's Baidu range reads to the drive in the spider that resolved the episode. */
final class FtyBaiduStream {
    static final String ACTION = "mm_fty_baidu";
    private static final int MAX_ACTIVE_STREAMS = 16;
    private static volatile FtyBaiduStream current;
    private static final Map<String, FtyBaiduStream> activeStreams =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.ArrayDeque<String> streamOrder =
            new java.util.ArrayDeque<>();
    private final String id = UUID.randomUUID().toString();
    private final Method read;
    private final CspEngine owner;
    private final String accountDigest;

    private FtyBaiduStream(Method read, CspEngine owner, String cookie) {
        this.read = read;
        this.owner = owner;
        this.accountDigest = NetdiskStore.sha256Hex(cookie);
    }

    private static void registerStream(FtyBaiduStream stream) {
        if (stream == null) return;
        current = stream;
        activeStreams.put(stream.id, stream);
        synchronized (streamOrder) {
            streamOrder.addLast(stream.id);
            while (streamOrder.size() > MAX_ACTIVE_STREAMS) {
                String oldId = streamOrder.pollFirst();
                if (oldId != null) activeStreams.remove(oldId);
            }
        }
    }

    private static FtyBaiduStream lookupStream(String id) {
        if (id == null || id.isEmpty()) return null;
        FtyBaiduStream found = activeStreams.get(id);
        if (found != null) return found;
        FtyBaiduStream cur = current;
        return cur != null && cur.id.equals(id) ? cur : null;
    }

    private static boolean isBaiduLineFlag(String flag) {
        if (flag == null || flag.isEmpty()) return false;
        return flag.contains("嘟嘟")
                || "baidu".equals(NetdiskStore.detectDriveKeyFromLineName(flag));
    }

    static boolean matches(String flag, String address) {
        if (!isBaiduLineFlag(flag)) return false;
        try {
            URI uri = URI.create(ProxyAddress.normalizeMediaHttpUrl(address));
            String path = uri.getPath();
            return "http".equalsIgnoreCase(uri.getScheme())
                    && "127.0.0.1".equals(uri.getHost())
                    && uri.getUserInfo() == null
                    && uri.getPort() >= 6677
                    && uri.getPort() < 7000
                    && path != null
                    && (path.startsWith("/proxy/play/嘟嘟盘/")
                            || path.startsWith("/proxy/play/百度"));
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static String route(CspEngine engine, String flag, String raw) {
        if (engine == null
                || engine.site == null
                || !isBaiduLineFlag(flag)
                || ProxyAddress.port <= 0) return raw;
        try {
            JSONObject result = new JSONObject(raw);
            org.json.JSONArray qualities = new org.json.JSONArray();
            String selected = MediaOptions.extractPlayUrl(result.opt("url"), qualities);
            selected = MediaOptions.stripInlineHeaders(selected, new HashMap<>());
            if (!matches(flag, selected) || qualities.length() > 1) return raw;
            MainActivity activity = MainActivity.activeActivity;
            if (activity == null || activity.privateMode) return raw;
            String cookie =
                    NetdiskCookieSync.authorizedSiteAccounts(engine.app, engine.accountScope)
                            .get("baidu");
            if (cookie == null || cookie.isEmpty()) return raw;
            if (deliversBytes(ProxyAddress.normalizeMediaHttpUrl(selected))) return raw;
            Class<?> pan = FtyQuarkSession.findPanClass(engine.spider);
            if (pan == null) return raw;
            Class<?> drive =
                    Class.forName(
                            "com.github.catvod.spider.Cloud_baidu", false, pan.getClassLoader());
            if (drive.getClassLoader() != pan.getClassLoader()) return raw;
            Method read = drive.getMethod("proxys", Map.class, Map.class, String.class);
            if (!java.lang.reflect.Modifier.isStatic(read.getModifiers())
                    || read.getReturnType() != Object[].class) return raw;
            FtyBaiduStream stream = new FtyBaiduStream(read, engine, cookie);
            String url =
                    LocalProxy.rewrite(
                            "http://127.0.0.1:9978/proxy?do=" + ACTION + "&stream=" + stream.id);
            result.put("url", url);
            registerStream(stream);
            AppLog.i("CloudPlayback", "Baidu drive reader selected");
            return result.toString();
        } catch (Exception | LinkageError unavailable) {
            return raw;
        }
    }

    private static boolean deliversBytes(String url) {
        java.net.HttpURLConnection connection = null;
        try {
            connection = ProxyAddress.openHttpConnection(new java.net.URL(url));
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(1600);
            connection.setReadTimeout(3000);
            connection.setRequestProperty("Range", "bytes=0-15");
            int status = connection.getResponseCode();
            if (status != 200 && status != 206) return false;
            try (java.io.InputStream input = connection.getInputStream()) {
                return input.read() >= 0;
            }
        } catch (java.io.IOException unavailable) {
            return false;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    static Object[] resolve(String id, Map<String, String> requestHeaders) throws Exception {
        FtyBaiduStream stream = lookupStream(id);
        MainActivity activity = MainActivity.activeActivity;
        if (stream == null || activity == null || activity.privateMode)
            return null;
        String cookie =
                NetdiskCookieSync.authorizedSiteAccounts(
                                stream.owner.app, stream.owner.accountScope)
                        .get("baidu");
        if (cookie == null || !stream.accountDigest.equals(NetdiskStore.sha256Hex(cookie)))
            return null;
        Map<String, String> headers = new HashMap<>();
        if (requestHeaders != null) {
            for (String name : new String[] {"range", "user-agent", "accept"}) {
                String value = requestHeaders.get(name);
                if (value != null) headers.put(name, value);
            }
        }
        if (!headers.containsKey("range")) {
            headers.put("range", "bytes=0-");
        }
        Object[] result =
                (Object[]) stream.read.invoke(null, new HashMap<String, String>(), headers, "");
        if (result == null) AppLog.i("CloudPlayback", "Baidu drive reader returned no stream");
        return result;
    }
}
