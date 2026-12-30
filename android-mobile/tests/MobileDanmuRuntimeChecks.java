// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie;

import com.cloud.movie.DanmuProvider.CancellationToken;
import android.util.Log;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.Request;
import org.json.JSONArray;
import org.json.JSONObject;

/** Pure JVM tests exercise the actual runtime helpers without loading Android's JS binaries. */
public final class MobileDanmuRuntimeChecks {
    private static final String URL = "https://v.qq.com/x/cover/fixture/v0123456789.html";
    private static final String MANIFEST =
            "{\"segment_span\":60000,\"segment_index\":{\"0\":{\"segment_start\":\"0\","
                    + "\"segment_name\":\"0/60000\"},\"1\":{\"segment_start\":60000,"
                    + "\"segment_name\":\"60000/120000\"}}}";
    private static final String DATA =
            "{\"barrage_list\":["
                    + "{\"time_offset\":\"29999\",\"content\":\"a\","
                    + "\"content_style\":\"{\\\"gradient_colors\\\":[\\\"#ff0000\\\"],\\\"position\\\":2}\"},"
                    + "{\"time_offset\":30000,\"content\":\"b\",\"content_style\":{\"position\":3,\"color\":255}},"
                    + "{\"time_offset\":30500,\"content\":\"c\",\"content_style\":\"broken\"},"
                    + "{\"time_offset\":30500,\"content\":\" \"},{\"content\":\"no time\"}]}";

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    private static long deadline() {
        return System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
    }

    private static JSONObject window(MobileDanmuTencent loader, long start) throws Exception {
        return loader.window(URL, start, start + 30000, deadline(), new CancellationToken());
    }

    private static void windows() throws Exception {
        String mango = "https://www.mgtv.com/b/12345/67890.html";
        check(MobileDanmuRuntime.supportsWindow(mango));
        for (String invalid :
                Arrays.asList(
                        mango.replace("https:", "http:"),
                        mango.replace("www.", "api."),
                        mango.replace("/b/", "/video/"),
                        mango.replace("12345", "0"),
                        mango.replace("67890", "%36"),
                        mango + "?id=1",
                        mango + "#part",
                        mango + "@5",
                        mango + "/more")) check(!MobileDanmuRuntime.supportsWindow(invalid));
        check(MobileDanmuRuntime.supportsWindow(URL));
        check(MobileDanmuRuntime.supportsWindow("https://v.qq.com/x/page/q0123456789.html"));
        check(MobileDanmuRuntime.supportsWindow("https://v.qq.com/a?vid=q0123456789"));
        for (String good :
                Arrays.asList(
                        "https://www.iqiyi.com/v_1234.html",
                        "https://v.youku.com/v_show/id_sample.html",
                        "https://www.bilibili.com/bangumi/play/ep1234"))
            check(MobileDanmuRuntime.supportsWindow(good));
        for (String bad :
                Arrays.asList(
                        "https://v.qq.com/x/cover/abc01234567.html",
                        URL + "?vid=../a",
                        "https://v.qq.com@other.invalid/?vid=v0123456789",
                        "https://v.qq.com.invalid/?vid=v0123456789",
                        "file:///x/page/v0123456789.html",
                        "https://www.iqiyi.com/v_1234.html@-5",
                        "https://www.bilibili.com/combine?cid=123",
                        "https://v.youku.com.invalid/v_show/id_sample.html",
                        null)) check(!MobileDanmuRuntime.supportsWindow(bad));

        AtomicInteger requests = new AtomicInteger();
        MobileDanmuTencent loader =
                new MobileDanmuTencent(
                        (url, ms, token) -> {
                            requests.incrementAndGet();
                            check(url.startsWith("https://dm.video.qq.com/barrage/"));
                            if (url.endsWith("base/v0123456789")) return MANIFEST;
                            if (url.endsWith("/0/60000")) return DATA;
                            if (url.endsWith("/60000/120000")) return "{\"barrage_list\":[]}";
                            throw new AssertionError();
                        });
        JSONObject first = window(loader, 0);
        check(first.getLong("durationMs") == 120000 && first.getBoolean("success"));
        JSONArray early = first.getJSONArray("comments");
        check(early.length() == 1);
        check(early.getJSONObject(0).getDouble("time") == 29.999);
        check(early.getJSONObject(0).getString("color").equals("#FF0000"));
        check(early.getJSONObject(0).getInt("mode") == 2);
        check(requests.get() == 2);
        JSONArray later = window(loader, 30000).getJSONArray("comments");
        check(later.length() == 2);
        check(later.getJSONObject(0).getDouble("time") == 30.0);
        check(later.getJSONObject(0).getInt("mode") == 1);
        check(later.getJSONObject(0).getString("color").equals("#0000FF"));
        check(later.getJSONObject(1).getString("color").equals("#FFFFFF"));
        check(window(loader, 0).getJSONArray("comments").length() == 1 && requests.get() == 2);
        check(window(loader, 120000).getJSONArray("comments").length() == 0 && requests.get() == 2);
        check(window(loader, 60000).getJSONArray("comments").length() == 0 && requests.get() == 3);
        check(window(loader, 90000).getJSONArray("comments").length() == 0 && requests.get() == 3);

        AtomicInteger tries = new AtomicInteger();
        MobileDanmuTencent retry =
                new MobileDanmuTencent(
                        (url, ms, token) -> {
                            if (url.contains("/base/")) return MANIFEST;
                            if (tries.incrementAndGet() == 1)
                                throw new IOException("simulated empty transport");
                            return DATA;
                        });
        try {
            window(retry, 0);
            throw new AssertionError();
        } catch (IOException expected) {
            check(tries.get() == 1);
        }
        check(window(retry, 0).getJSONArray("comments").length() == 1 && tries.get() == 2);
        try {
            window(
                    new MobileDanmuTencent(
                            (url, ms, token) -> MANIFEST.replace("0/60000", "../other")),
                    0);
            throw new AssertionError();
        } catch (IOException expected) {
            check(expected.getMessage().length() > 0);
        }
    }

    private static void concurrent() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        MobileDanmuTencent loader =
                new MobileDanmuTencent(
                        (url, ms, token) -> {
                            requests.incrementAndGet();
                            if (url.contains("/base/")) return MANIFEST;
                            entered.countDown();
                            try {
                                check(resume.await(2, TimeUnit.SECONDS));
                            } catch (InterruptedException problem) {
                                throw new AssertionError(problem);
                            }
                            return DATA;
                        });
        FutureTask<JSONObject> owner = new FutureTask<>(() -> window(loader, 0));
        new Thread(owner).start();
        check(entered.await(2, TimeUnit.SECONDS));
        FutureTask<JSONObject> follower = new FutureTask<>(() -> window(loader, 30000));
        new Thread(follower).start();
        CancellationToken cancelled = new CancellationToken();
        FutureTask<Boolean> customer =
                new FutureTask<>(
                        () -> {
                            try {
                                loader.window(URL, 0, 30000, deadline(), cancelled);
                                return false;
                            } catch (DanmuProvider.CancelledException expected) {
                                return true;
                            }
                        });
        new Thread(customer).start();
        cancelled.cancel();
        check(customer.get(1, TimeUnit.SECONDS));
        resume.countDown();
        check(owner.get().getJSONArray("comments").length() == 1);
        check(follower.get().getJSONArray("comments").length() == 2);
        check(requests.get() == 2);
    }

    private static long publish(MobileDanmuRuntime.Catalog catalog, String title) throws Exception {
        JSONObject source =
                new JSONObject()
                        .put("animeId", 42)
                        .put("animeTitle", title)
                        .put(
                                "__episodes",
                                new JSONArray()
                                        .put(
                                                new JSONObject()
                                                        .put("url", URL)
                                                        .put("episodeTitle", title))
                                        .put(
                                                new JSONObject()
                                                        .put("url", "https://other.invalid/")));
        JSONObject item =
                catalog.store(new JSONObject().put("animes", new JSONArray().put(source)))
                        .getJSONArray("animes")
                        .getJSONObject(0);
        check(item.getInt("episodeCount") == 1 && !item.has("__episodes"));
        return item.getLong("animeId");
    }

    private static void catalog() throws Exception {
        MobileDanmuRuntime.Catalog catalog = new MobileDanmuRuntime.Catalog();
        long alpha = publish(catalog, "alpha");
        long beta = publish(catalog, "beta");
        check(alpha != beta);
        check(
                "alpha"
                        .equals(
                                catalog.detail(alpha)
                                        .getJSONObject("bangumi")
                                        .getString("animeTitle")));
        check("beta".equals(catalog.detail(beta).getJSONObject("bangumi").getString("animeTitle")));
        for (int i = 0; i < 640; i++) publish(catalog, "new");
        try {
            catalog.detail(alpha);
            throw new AssertionError();
        } catch (IOException expected) {
            check(expected.getMessage().length() > 0);
        }
    }

    private static JSONObject group(String source, String title) throws Exception {
        JSONObject row =
                new JSONObject()
                        .put("animeId", 77)
                        .put("source", source)
                        .put("animeTitle", title)
                        .put(
                                "__episodes",
                                new JSONArray()
                                        .put(
                                                new JSONObject()
                                                        .put("url", URL)
                                                        .put("episodeTitle", "第12集")));
        return new JSONObject().put("success", true).put("animes", new JSONArray().put(row));
    }

    private static void youkuWindow() throws Exception {
        String query = "https://v.youku.com/video?";
        String original = query + "vid=X1234%3D%3D&refer=sample";
        String canonical = "https://v.youku.com/v_show/id_X1234==.html";
        JSONObject result = group("360", "fixture");
        result.getJSONArray("animes")
                .getJSONObject(0)
                .getJSONArray("__episodes")
                .getJSONObject(0)
                .put("url", original);
        MobileDanmuRuntime.Catalog catalog = new MobileDanmuRuntime.Catalog();
        long id = catalog.store(result).getJSONArray("animes").getJSONObject(0).getLong("animeId");
        String stored =
                catalog.detail(id)
                        .getJSONObject("bangumi")
                        .getJSONArray("episodes")
                        .getJSONObject(0)
                        .getString("url");
        check(original.equals(stored)); // Part of the user's saved episode ID.
        check(MobileDanmuRuntime.supportsWindow(stored));
        for (String page :
                Arrays.asList(
                        stored,
                        query + "vid=X1234==",
                        canonical,
                        query + "refer=sample&vid=X1234%3d%3D",
                        canonical.replace("==", "%3D%3d")))
            check(canonical.equals(MobileDanmuRuntime.youkuWindowUrl(page)));
        check(
                canonical
                        .replace("==", "=")
                        .equals(MobileDanmuRuntime.youkuWindowUrl(query + "vid=X1234%3D")));
        for (String page :
                Arrays.asList(
                        URL + "?vid=X1234%3D%3D",
                        "https://www.iqiyi.com/video?vid=X1234%3D%3D",
                        query + "other_vid=X1234%3D%3D"))
            check(page.equals(MobileDanmuRuntime.youkuWindowUrl(page)));
        for (String bad :
                Arrays.asList(
                        "vid=",
                        "vid=X1234&vid=X2345",
                        "vid=X%2F1234",
                        "vid=X1234%253D",
                        "vid=X%3D1234",
                        "vid=X1234%3D%3D%3D",
                        "vid=X1234%26other"))
            try {
                MobileDanmuRuntime.youkuWindowUrl(query + bad);
                throw new AssertionError("invalid Youku VID");
            } catch (IOException expected) {
                check(!expected.getMessage().contains(bad));
            }
    }

    private static void progress() throws Exception {
        AtomicInteger callbacks = new AtomicInteger();
        AtomicReference<JSONObject> early = new AtomicReference<>();
        CancellationToken token = new CancellationToken();
        MobileDanmuRuntime.Progress listener =
                value -> {
                    callbacks.incrementAndGet();
                    early.set(value);
                };
        MobileDanmuRuntime.SearchProgress search =
                new MobileDanmuRuntime.SearchProgress(listener, token);
        JSONObject raw = group("tencent", "first");
        search.emit(raw.toString());
        search.emit(raw.toString());
        check(callbacks.get() == 1);
        JSONObject row = early.get().getJSONArray("animes").getJSONObject(0);
        long id = row.getLong("animeId");
        check(id != 77 && !row.has("__episodes"));
        JSONObject details =
                MobileDanmuRuntime.call(
                                null, "detail", new JSONObject().put("animeId", id), 1000, token)
                        .getJSONObject("bangumi");
        check(details.getJSONArray("episodes").getJSONObject(0).getString("url").equals(URL));
        row.put("animeTitle", "consumer mutation");
        raw.getJSONArray("animes")
                .put(group("360", "second").getJSONArray("animes").getJSONObject(0));
        JSONArray combined = search.complete(raw).getJSONArray("animes");
        check(combined.length() == 2 && combined.getJSONObject(0).getLong("animeId") == id);
        check(combined.getJSONObject(1).getLong("animeId") != id);
        check("first".equals(combined.getJSONObject(0).getString("animeTitle")));
        MobileDanmuRuntime.SearchProgress next =
                new MobileDanmuRuntime.SearchProgress(listener, token);
        next.emit(group("tencent", "first").toString());
        check(
                callbacks.get() == 2
                        && early.get().getJSONArray("animes").getJSONObject(0).getLong("animeId")
                                != id);
        JSONObject invalid = group("tencent", "partial");
        invalid.getJSONArray("animes")
                .getJSONObject(0)
                .getJSONArray("__episodes")
                .put(new JSONObject().put("url", "https://other.invalid/"));
        new MobileDanmuRuntime.SearchProgress(listener, token).emit(invalid.toString());
        new MobileDanmuRuntime.SearchProgress(listener, token)
                .emit(group("360", "other").toString());
        MobileDanmuRuntime.SearchProgress failing =
                new MobileDanmuRuntime.SearchProgress(
                        value -> {
                            throw new IllegalStateException("simulated listener failure");
                        },
                        token);
        failing.emit(group("tencent", "first").toString());
        check(failing.complete(group("tencent", "first")).getJSONArray("animes").length() == 1);
        token.cancel();
        new MobileDanmuRuntime.SearchProgress(listener, token)
                .emit(group("tencent", "first").toString());
        check(callbacks.get() == 2);

        CancellationToken live = new CancellationToken();
        MobileDanmuRuntime.SearchProgress multi =
                new MobileDanmuRuntime.SearchProgress(listener, live);
        JSONObject mixed = group("bilibili", "b");
        mixed.getJSONArray("animes")
                .put(group("youku", "y").getJSONArray("animes").getJSONObject(0));
        multi.emit(mixed.toString());
        check(callbacks.get() == 2);
        java.util.Set<Long> ids = new java.util.HashSet<>();
        for (String site : Arrays.asList("bilibili", "iqiyi", "youku", "tencent", "imgo")) {
            JSONObject data = group(site, "sample");
            if (site.equals("imgo")) {
                data.getJSONArray("animes")
                        .getJSONObject(0)
                        .getJSONArray("__episodes")
                        .getJSONObject(0)
                        .put("url", "https://www.mgtv.com/b/12345/67890.html")
                        .put("episodeTitle", "【imgo】 2026-10-29 第3期下");
            }
            multi.emit(data.toString());
            multi.emit(data.toString());
            long earlyId = early.get().getJSONArray("animes").getJSONObject(0).getLong("animeId");
            check(ids.add(earlyId));
            check(
                    multi.complete(data).getJSONArray("animes").getJSONObject(0).getLong("animeId")
                            == earlyId);
        }
        check(callbacks.get() == 7);
    }

    private static void segmentErrors() throws Exception {
        long now = 123456L;
        long minute = TimeUnit.MINUTES.toNanos(1);
        MobileDanmuHttp.SegmentAvailability gate = new MobileDanmuHttp.SegmentAvailability();
        for (byte[] body :
                Arrays.asList(
                        new byte[0],
                        new byte[] {10, 123, 16, 1},
                        new byte[] {10, 60, 16, 2},
                        new byte[] {10, 10, 16, 42})) {
            gate.accept(200, body, 0, now);
            gate.check(now);
        }
        byte[] denial = " \n{\"code\":-352,\"message\":\"hidden\"}".getBytes("UTF-8");
        try {
            gate.accept(200, denial, 0, now);
            throw new AssertionError();
        } catch (MobileDanmuHttp.Unavailable expected) {
            check(!expected.getMessage().contains("hidden"));
        }
        try {
            gate.check(now + 10 * minute - 1);
            throw new AssertionError();
        } catch (MobileDanmuHttp.Unavailable expected) {
        }
        gate.check(now + 10 * minute);
        try {
            gate.accept(429, new byte[0], 900, now);
            throw new AssertionError();
        } catch (MobileDanmuHttp.Unavailable expected) {
        }
        try {
            gate.check(now + 15 * minute - 1);
            throw new AssertionError();
        } catch (MobileDanmuHttp.Unavailable expected) {
        }
        gate.check(now + 15 * minute);
        for (String error : Arrays.asList("<html>", "{\"code\":-1}", "\n{\"code\":-352}")) {
            try {
                gate.accept(200, error.getBytes("UTF-8"), 0, now);
                throw new AssertionError();
            } catch (MobileDanmuHttp.Unavailable expected) {
            }
        }
        MobileDanmuHttp.requireAvailable(URL);
    }

    private static void supplementalPolicy() throws Exception {
        MobileDanmuHttp.SearchPauses gate = new MobileDanmuHttp.SearchPauses();
        okhttp3.HttpUrl title =
                MobileDanmuHttp.create(
                                "https://m.douban.com/rexxar/api/v2/search?q=one",
                                new JSONObject(),
                                1000,
                                true)
                        .request()
                        .url();
        okhttp3.HttpUrl other = title.newBuilder().query("q=two").build();
        okhttp3.HttpUrl detail = title.newBuilder().encodedPath("/rexxar/api/v2/tv/123").build();
        long sec = TimeUnit.SECONDS.toNanos(1);
        gate.record(title, 502, 100, 0);
        gate.record(detail, 403, 100, 0);
        check(!gate.paused(title, sec));
        gate.record(title, 403, 0, 0);
        check(
                gate.paused(other, 59 * sec)
                        && !gate.paused(detail, sec)
                        && !gate.paused(title, 60 * sec));
        gate.record(title, 429, 180, sec);
        gate.record(title, 403, 0, 2 * sec);
        check(gate.paused(other, 180 * sec) && !gate.paused(title, 181 * sec));
        // These are episode references and request-builder fixtures. No HTTP is sent.
        for (String valid :
                Arrays.asList(
                        "https://webapi.miguvideo.com/gateway/live_barrage/videox/barrage/v2/list/12/34",
                        "https://tv.sohu.com/item/123.html?vid=456",
                        "https://www.le.com/ptv/vplay/123.html",
                        "https://hxqapi.hiyun.tv/api/danmu/playItem/list?pid=abc&eid=123",
                        "https://static-dm.qwdjapp.com/v1/produce/danmu/EPISODE/123",
                        "https://www.yfsp.tv/play/demo?id=fake&videoId=45&videoType=1")) {
            check(MobileDanmuRuntime.supportsWindow(valid));
            for (String bad :
                    Arrays.asList(
                            valid.replace("https:", "http:"),
                            valid + "#bad",
                            valid + "&extra=2",
                            valid.replace("://", "://guest@"),
                            valid.replace(".com/", ".com:443/").replace(".tv/", ".tv:443/")))
                check(!MobileDanmuRuntime.supportsWindow(bad));
        }
        for (String target :
                Arrays.asList(
                        "https://m.douban.com/rexxar/api/v2/search?q=one",
                        "https://m.douban.com/rexxar/api/v2/tv/123?for_mobile=1",
                        "https://d-api-m.le.com/detail/episode?pid=12",
                        "https://pl.hd.sohu.com/videolist?playlistid=12",
                        "https://static-dm.qwdjapp.com/v1/produce/danmu/EPISODE/123",
                        "https://hxqapi.hiyun.tv/api/danmu/playItem/list?pid=test")) {
            boolean searching = !target.contains("danmu");
            JSONObject headers =
                    new JSONObject()
                            .put("Authorization", "no")
                            .put("Cookie", "no")
                            .put("DeviceId", "no")
                            .put("Host", "forbidden.invalid");
            JSONObject input = new JSONObject().put("headers", headers);
            Request request = MobileDanmuHttp.create(target, input, 1000, searching).request();
            check(
                    request.header("Cookie") == null
                            && request.header("Authorization") == null
                            && request.header("DeviceId") == null
                            && request.header("Host") == null);
            for (int i = 0; i < 4; i++) {
                String page =
                        i == 1
                                ? target + "#x"
                                : i == 2 ? target.replaceFirst("/[^/]+\\?", "/ignored?") : target;
                if (i == 2 && page.equals(target)) page += "/ignored";
                try {
                    MobileDanmuHttp.create(
                            page,
                            i == 3 ? new JSONObject().put("method", "POST") : input,
                            1000,
                            i == 0 ? !searching : searching);
                    throw new AssertionError("Unexpected supplemental request " + i);
                } catch (IOException expected) {
                }
            }
        }
    }

    private static void networkPolicy() throws Exception {
        supplementalPolicy();
        for (String allowed :
                Arrays.asList(
                        "https://mobileso.bz.mgtv.com/aphone/search/rebirth/v2?q=fixture",
                        "https://pcweb.api.mgtv.com/variety/showlist?collection_id=12345",
                        "https://galaxy.bz.mgtv.com/rdbarrage?vid=67890&cid=12345&time=60000")) {
            JSONObject input =
                    new JSONObject()
                            .put(
                                    "headers",
                                    new JSONObject()
                                            .put("Authorization", "reject")
                                            .put("Cookie", "reject"));
            Request get = MobileDanmuHttp.create(allowed, input, 1000).request();
            check(
                    "GET".equals(get.method())
                            && get.header("Cookie") == null
                            && get.header("Authorization") == null);
            try {
                MobileDanmuHttp.create(allowed, input.put("method", "POST"), 1000);
                throw new AssertionError();
            } catch (IOException expected) {
            }
        }
        for (String denied :
                Arrays.asList(
                        "https://localhost/a",
                        "https://api.bilibili.com.invalid/",
                        "http://v.qq.com/",
                        "https://a@v.qq.com/",
                        "https://v.qq.com:3443/",
                        "https://www.mgtv.com/b/12345/67890.html",
                        "https://pcweb.api.mgtv.com/video/info",
                        "https://galaxy.bz.mgtv.com/getctlbarrage",
                        "https://galaxy.bz.mgtv.com/rdbarrage/extra",
                        "https://mobileso.bz.mgtv.com/variety/showlist",
                        "https://mgtv.invalid/rdbarrage",
                        "https://127.0.0.1/",
                        "https://log.mmstat.com/")) {
            try {
                MobileDanmuHttp.create(denied, new JSONObject(), 1000);
                throw new AssertionError();
            } catch (IOException expected) {
                check(!expected.getMessage().contains(denied));
            }
        }
        JSONObject headers =
                new JSONObject()
                        .put("Cookie", "reject")
                        .put("Authorization", "reject")
                        .put("Host", "other.invalid")
                        .put("User-Agent", "fixture");
        Request request =
                MobileDanmuHttp.create(URL, new JSONObject().put("headers", headers), 1000)
                        .request();
        check(
                request.header("Cookie") == null
                        && request.header("Host") == null
                        && request.header("Authorization") == null
                        && "fixture".equals(request.header("User-Agent")));
        for (String method :
                Arrays.asList("update", "eval", "comments", "window", "detail", "search")) {
            try {
                MobileDanmuRuntime.call(
                        null,
                        method,
                        new JSONObject().put("episodeId", 1),
                        500,
                        new CancellationToken());
                throw new AssertionError();
            } catch (IOException expected) {
                check(expected.getMessage().length() > 0);
            }
        }
    }

    private static void requestMetrics() throws Exception {
        check(MobileDanmuHttp.metrics(false) == okhttp3.EventListener.NONE);
        okhttp3.Call call = MobileDanmuHttp.create(URL + "?fixture=hidden", new JSONObject(), 1000);
        Log.enabled = true;
        okhttp3.EventListener listener = MobileDanmuHttp.metrics(true);
        listener.callStart(call);
        listener.responseHeadersEnd(
                call,
                new okhttp3.Response.Builder()
                        .request(call.request())
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(200)
                        .message("hidden")
                        .build());
        listener.responseBodyEnd(call, 123);
        listener.callEnd(call);
        listener = MobileDanmuHttp.metrics(false);
        listener.callStart(call);
        listener.callFailed(call, new IOException("hidden"));
        Log.enabled = false;
        check(Log.lines.size() == 4);
        check(Log.lines.get(0).equals("phase=http-start request=1 stage=search"));
        check(
                Log.lines
                        .get(1)
                        .matches(
                                "phase=http-end request=1 completed=1 status=200 bytes=123 elapsedNs=[0-9]+"));
        check(Log.lines.get(2).equals("phase=http-start request=2 stage=comments"));
        check(
                Log.lines
                        .get(3)
                        .matches(
                                "phase=http-end request=2 completed=0 status=0 bytes=0 elapsedNs=[0-9]+"));
    }

    public static void main(String[] args) throws Exception {
        windows();
        youkuWindow();
        concurrent();
        catalog();
        progress();
        segmentErrors();
        networkPolicy();
        requestMetrics();
        System.out.println("Mobile danmu runtime checks passed");
    }
}
