// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import android.util.Base64;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import okhttp3.Call;
import okhttp3.Dispatcher;
import okhttp3.EventListener;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONException;
import org.json.JSONObject;

/** No shared application interceptors, cookies, DNS overrides, redirects or plugin headers. */
final class TvDanmuHttp {
    private static final java.util.concurrent.atomic.AtomicLong METRIC_ID =
            new java.util.concurrent.atomic.AtomicLong();

    // Per-call numbers only. Never log URLs, headers, response text or exception messages.
    static EventListener metrics(boolean searching) {
        if (!Log.isLoggable("CloudTvDanmu", Log.DEBUG)) return EventListener.NONE;
        return new EventListener() {
            final long id = METRIC_ID.incrementAndGet();
            long started, bytes;
            int status;

            @Override
            public void callStart(Call call) {
                started = System.nanoTime();
                Log.d(
                        "CloudTvDanmu",
                        "phase=http-start request="
                                + id
                                + " stage="
                                + (searching ? "search" : "comments"));
            }

            @Override
            public void responseHeadersEnd(Call call, Response response) {
                status = response.code();
            }

            @Override
            public void responseBodyEnd(Call call, long count) {
                bytes = count;
            }

            @Override
            public void callEnd(Call call) {
                complete(1);
            }

            @Override
            public void callFailed(Call call, IOException error) {
                complete(0);
            }

            private void complete(int completed) {
                Log.d(
                        "CloudTvDanmu",
                        "phase=http-end request="
                                + id
                                + " completed="
                                + completed
                                + " status="
                                + status
                                + " bytes="
                                + bytes
                                + " elapsedNs="
                                + (System.nanoTime() - started));
            }
        };
    }

    private static final Set<String> HOSTS =
            new HashSet<>(
                    Arrays.asList(
                            "api.so.360kan.com",
                            "api.web.360kan.com",
                            "pbaccess.video.qq.com",
                            "v.qq.com",
                            "vv.video.qq.com",
                            "dm.video.qq.com",
                            "www.iqiyi.com",
                            "pcw-api.iq.com",
                            "pcw-api.iqiyi.com",
                            "mesh.if.iqiyi.com",
                            "cmts.iqiyi.com",
                            "www.bilibili.com",
                            "api.bilibili.com",
                            "app.bilibili.com",
                            "www.youku.com",
                            "openapi.youku.com",
                            "search.youku.com",
                            "v.youku.com",
                            "acs.youku.com"));
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final SegmentAvailability BILI = new SegmentAvailability();

    static final class Unavailable extends IOException {
        Unavailable() {
            super("该平台弹幕暂不可用，请稍后重试或选择其他来源");
        }
    }

    // An HTTP 200 JSON error is not an empty protobuf segment. Pause only comment requests
    // to the affected endpoint, never a search or an unrelated platform.
    static final class SegmentAvailability {
        private volatile long until;

        void check(long now) throws Unavailable {
            long resume = until;
            if (resume != 0 && now - resume < 0) throw new Unavailable();
        }

        synchronized void accept(int status, byte[] body, long retrySeconds, long now)
                throws Unavailable {
            int offset = 0;
            while (offset < body.length
                    && (body[offset] == ' '
                            || body[offset] == '\t'
                            || body[offset] == '\r'
                            || body[offset] == '\n')) ++offset;
            int code = 0;
            boolean text = offset < body.length && (body[offset] == '{' || body[offset] == '<');
            if (text && body[offset] == '{' && body.length <= 65536) {
                try {
                    code =
                            new JSONObject(new String(body, StandardCharsets.UTF_8))
                                    .optInt("code", 0);
                } catch (JSONException ignored) {
                }
            }
            // A protobuf repeated message starts with 0x0a (also LF), followed by a
            // varint length that can itself be 0x7b or 0x3c. Do not misread it as markup.
            if (status >= 200 && status < 300 && code == 0 && (!text || body[0] == 0x0a)) return;
            long pause =
                    (code == -352 || status == 403 || status == 412 || status == 429) ? 600 : 30;
            pause = Math.max(pause, Math.min(86400, retrySeconds));
            long target = now + TimeUnit.SECONDS.toNanos(pause);
            if (until == 0 || target - until > 0) until = target;
            throw new Unavailable();
        }
    }

    static void requireAvailable(String url) throws Unavailable {
        if ("www.bilibili.com".equals(java.net.URI.create(url).getHost()))
            BILI.check(System.nanoTime());
    }

    private static boolean biliSegment(HttpUrl url) {
        return "api.bilibili.com".equals(url.host())
                && "/x/v2/dm/web/seg.so".equals(url.encodedPath());
    }

    // Mango episode pages are identifiers only. Do not accept CDN hosts supplied by a response.
    private static boolean allowedMango(
            HttpUrl target, String raw, String method, boolean searching) {
        if (!"GET".equals(method)
                || target.fragment() != null
                || !raw.startsWith("https://" + target.host() + target.encodedPath() + "?"))
            return false;
        switch (target.host()) {
            case "mobileso.bz.mgtv.com":
                return searching && "/aphone/search/rebirth/v2".equals(target.encodedPath());
            case "pcweb.api.mgtv.com":
                return searching && "/variety/showlist".equals(target.encodedPath());
            case "galaxy.bz.mgtv.com":
                return !searching && "/rdbarrage".equals(target.encodedPath());
            default:
                return false;
        }
    }

    // Only title searches are paused after a refusal. A detail or comment on
    // the same host may still be usable, including for an existing binding.
    private static String titleMethod(HttpUrl target) {
        switch (target.host() + target.encodedPath()) {
            case "m.douban.com/rexxar/api/v2/search":
            case "m.so.tv.sohu.com/search/pc/keyword":
            case "so.le.com/s":
            case "api.pleasfun.com/search/comprehensive/precise-mixed":
            case "hxqapi.hiyun.tv/api/search/s5":
            case "api.xiawen.tv/api/v1/aggregate/search":
            case "rankv21.tripdata.app/v3/list/briefsearch":
                return "GET";
            case "jadeite.migu.cn/search/v3/open-search":
            case "api.tripdata.app/api/List/GetTitleGetData":
                return "POST";
            default:
                return null;
        }
    }

    private static final SearchPauses PAUSES = new SearchPauses();

    static final class SearchPauses {
        // One fixed endpoint per host. No titles, query parameters or identifiers.
        private final java.util.Map<String, Long> deadlines = new java.util.HashMap<>();

        synchronized boolean paused(HttpUrl target, long now) {
            Long until = deadlines.get(target.host());
            return until != null && now - until < 0 && titleMethod(target) != null;
        }

        synchronized void record(HttpUrl target, int status, long retrySeconds, long now) {
            if ((status != 403 && status != 429) || titleMethod(target) == null) return;
            long wait = Math.max(60, Math.min(86400, retrySeconds));
            long next = now + TimeUnit.SECONDS.toNanos(wait);
            Long until = deadlines.get(target.host());
            if (until == null || next - until > 0) deadlines.put(target.host(), next);
        }
    }

    // APK-only adapters. Catalogue calls cannot fetch comments and a comment reference
    // cannot be used as a page fetch. Never follow a redirect or a host from a payload.
    private static boolean supplementRequest(
            HttpUrl target, String raw, String method, boolean search) {
        String host = target.host(), path = target.encodedPath();
        String prefix = "https://" + host + path;
        if (target.fragment() != null || !(raw.equals(prefix) || raw.startsWith(prefix + "?")))
            return false;
        String required = titleMethod(target);
        if (required != null) return search && required.equals(method);
        boolean get = "GET".equals(method), post = "POST".equals(method);
        switch (host) {
            case "m.douban.com":
                return search
                        && get
                        && path.matches("/rexxar/api/v2/(?:movie|tv)/[1-9][0-9]{0,17}");
            case "v3-sc.miguvideo.com":
                return search
                        && get
                        && path.matches("/program/v4/cont/content-info/[1-9][0-9]{0,17}/1");
            case "webapi.miguvideo.com":
                return !search
                        && get
                        && path.matches(
                                "/gateway/live_barrage/videox/barrage/v2/list/"
                                        + "[1-9][0-9]{0,17}/[1-9][0-9]{0,17}/[0-9]{1,5}/[0-9]{1,5}/020");
            case "pl.hd.sohu.com":
                return search && get && "/videolist".equals(path);
            case "api.danmu.tv.sohu.com":
                return !search && get && "/dmh5/dmListAll".equals(path);
            case "d-api-m.le.com":
                return search && get && "/detail/episode".equals(path);
            case "hd-my.le.com":
                return !search && get && "/danmu/list".equals(path);
            case "api.rrmj.plus":
                return search && get && "/m-station/drama/page".equals(path);
            case "static-dm.qwdjapp.com":
                return !search && get && path.matches("/v1/produce/danmu/EPISODE/[1-9][0-9]{0,17}");
            case "hxqapi.hiyun.tv":
                if (!search) return get && "/api/danmu/playItem/list".equals(path);
                return get
                        && ("/api/common/configs".equals(path)
                                || "/api/series/detail".equals(path)
                                || "/api/series2/episodes".equals(path)
                                || "/api/series/programs_v2".equals(path));
            case "api.xiawen.tv":
                return get
                        && (search
                                ? "/api/v1/series/detail/query".equals(path)
                                : "/api/v1/bulletchat/episode/get".equals(path));
            case "api.tripdata.app":
                if (get && "/api/home/config".equals(path)) return true;
                return search
                        ? post && "/api/Video/VideoChooseGather".equals(path)
                        : get && "/api/Video/GetBarrages".equals(path);
            default:
                return false;
        }
    }

    // The script makes a fresh anonymous identity for each call. Only the corresponding
    // host may receive those protocol fields. This is not a pass-through for site headers.
    private static boolean supplementHeader(String host, String name) {
        switch (host) {
            case "jadeite.migu.cn":
                return "appid".equals(name) || "terminalid".equals(name);
            case "webapi.miguvideo.com":
                return "appcode".equals(name);
            case "api.pleasfun.com":
                return "aliid".equals(name) || "ct".equals(name) || "cv".equals(name);
            case "api.rrmj.plus":
                return name.matches(
                        "clientversion|deviceid|clienttype|t|aliid|umid|cv|ct|uet|x-ca-sign");
            case "hxqapi.hiyun.tv":
                return name.matches("app|ch|said|uk|vn|sign|vc");
            case "api.xiawen.tv":
                return name.matches("version|version-name|channel|app-type|said|di|uid|rp");
            case "api.tripdata.app":
                return name.matches(
                        "bundleid|appversion|system|systemversion|deviceinfo|deviceid|version|lang|x-timestamp|x-pub|x-sign");
            default:
                return false;
        }
    }

    private static final OkHttpClient CLIENT;

    static {
        Dispatcher dispatcher = new Dispatcher();
        dispatcher.setMaxRequests(5);
        dispatcher.setMaxRequestsPerHost(2);
        CLIENT =
                new OkHttpClient.Builder()
                        .dispatcher(dispatcher)
                        .followRedirects(false)
                        .followSslRedirects(false)
                        .retryOnConnectionFailure(false)
                        .build();
    }

    static Call create(String url, JSONObject options, long remaining) throws IOException {
        return create(url, options, remaining, false);
    }

    static Call create(String url, JSONObject options, long remaining, boolean searching)
            throws IOException {
        if (url.length() > 16384) throw new IOException("弹幕请求过长");
        HttpUrl target = HttpUrl.parse(url);
        String method = options.optString("method", "GET").toUpperCase(Locale.ROOT);
        if (target == null
                || !target.isHttps()
                || target.port() != 443
                || !target.username().isEmpty()
                || !target.password().isEmpty()
                || !(HOSTS.contains(target.host())
                        || supplementRequest(target, url, method, searching)
                        || allowedMango(target, url, method, searching)))
            throw new IOException("不支持的弹幕地址");
        if (biliSegment(target)) BILI.check(System.nanoTime());
        // A normal I/O failure rejects just this request in the search VM.
        if (searching && PAUSES.paused(target, System.nanoTime()))
            throw new IOException("该平台暂时无法搜索");
        Request.Builder request = new Request.Builder().url(target);
        String type = "application/json";
        JSONObject headers = options.optJSONObject("headers");
        if (headers != null) {
            Iterator<String> names = headers.keys();
            while (names.hasNext()) {
                String name = names.next();
                String value = headers.optString(name);
                if (value.length() > 4096) continue;
                switch (name.toLowerCase(Locale.ROOT)) {
                    case "content-type":
                        type = value;
                        break;
                    case "user-agent":
                    case "accept":
                    case "referer":
                    case "origin":
                        request.header(name, value);
                        break;
                    case "cookie":
                        // Only Youku's public anonymous token pair, scoped to its issuing origin.
                        if ("acs.youku.com".equals(target.host())
                                && value.matches(
                                        "_m_h5_tk=[A-Za-z0-9_.%-]+;_m_h5_tk_enc=[A-Za-z0-9_.%-]+;"))
                            request.header(name, value);
                        break;
                    default:
                        if (supplementHeader(target.host(), name.toLowerCase(Locale.ROOT)))
                            request.header(name, value);
                        break;
                }
            }
        }
        if ("POST".equals(method)) {
            byte[] data = options.optString("body", "").getBytes(StandardCharsets.UTF_8);
            if (data.length > 512 * 1024) throw new IOException("弹幕请求过长");
            request.post(RequestBody.create(data, MediaType.parse(type)));
        } else if (!"GET".equals(method)) throw new IOException("不支持的弹幕请求");
        long desired = options.optLong("timeoutMs", 0);
        long ms = Math.min(remaining, desired > 0 ? desired : 8000);
        return CLIENT.newBuilder()
                .eventListener(metrics(searching))
                .callTimeout(Math.max(1, ms), TimeUnit.MILLISECONDS)
                .build()
                .newCall(request.build());
    }

    static String get(String url, long timeoutMs, DanmuProvider.CancellationToken token)
            throws IOException {
        Call call = create(url, new JSONObject(), timeoutMs);
        Runnable abort = call::cancel;
        token.onCancel(abort);
        try (Response response = call.execute()) {
            if (!response.isSuccessful()) throw new IOException("弹幕分段请求失败");
            return new String(read(response), StandardCharsets.UTF_8);
        } catch (IOException problem) {
            token.throwIfCancelled();
            throw new IOException("弹幕分段请求失败");
        } finally {
            token.removeCancelHook(abort);
        }
    }

    private static long retrySeconds(Response response) {
        String retry = response.header("Retry-After");
        if (retry == null) return 0;
        try {
            return Long.parseLong(retry.trim());
        } catch (NumberFormatException date) {
            java.util.Date until = response.headers().getDate("Retry-After");
            return until == null ? 0 : (until.getTime() - System.currentTimeMillis() + 999) / 1000;
        }
    }

    static String encode(Response response, boolean binary) throws IOException, JSONException {
        if (response.code() == 403 || response.code() == 429)
            PAUSES.record(
                    response.request().url(),
                    response.code(),
                    retrySeconds(response),
                    System.nanoTime());
        JSONObject headers = new JSONObject();
        String type = response.header("Content-Type");
        if (type != null) headers.put("content-type", type);
        if ("acs.youku.com".equals(response.request().url().host())) {
            StringBuilder anon = new StringBuilder();
            for (String line : response.headers("Set-Cookie")) {
                String pair = line.split(";", 2)[0];
                if (pair.startsWith("_m_h5_tk=") || pair.startsWith("_m_h5_tk_enc="))
                    anon.append(pair).append(';');
            }
            if (anon.length() > 0) headers.put("set-cookie", anon.toString());
        }
        JSONObject output = new JSONObject().put("status", response.code()).put("headers", headers);
        byte[] data = read(response);
        if (biliSegment(response.request().url())) {
            BILI.accept(response.code(), data, retrySeconds(response), System.nanoTime());
        }
        if (binary) output.put("bodyBase64", Base64.encodeToString(data, Base64.NO_WRAP));
        else if ("pl.hd.sohu.com".equals(response.request().url().host()))
            output.put("bodyText", new String(data, java.nio.charset.Charset.forName("GB18030")));
        else output.put("bodyText", new String(data, StandardCharsets.UTF_8));
        return output.toString();
    }

    private static byte[] read(Response response) throws IOException {
        ResponseBody body = response.body();
        if (body == null || body.contentLength() > MAX_BYTES) throw new IOException("弹幕响应无效");
        try (InputStream input = body.byteStream()) {
            return read(input, MAX_BYTES);
        }
    }

    static byte[] read(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int n; (n = input.read(buffer)) >= 0; ) {
            if (out.size() + n > limit) throw new IOException("弹幕数据超限");
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }
}
