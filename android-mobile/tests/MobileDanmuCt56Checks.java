// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie;

import android.view.View;
import com.cloud.movie.DanmuProvider.*;
import com.cloud.movie.DanmuSegmentCache.ActiveSlot;
import com.cloud.movie.DanmuSegmentCache.LayoutEngine;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.*;

final class SubtitleOverlayView extends View {
    final View delegate = new View(100, 325);

    SubtitleOverlayView() {
        super(100, 325);
    }

    boolean hasActiveBitmapCues() {
        return false;
    }

    int getSubtitleSizeValue() {
        return 45;
    }

    int getSubtitleBottomDp() {
        return 4;
    }
}

public final class MobileDanmuCt56Checks {
    private static boolean baseline;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    // One artificial cut, 200..29990 ms plus a marker in the next window. No real titles or IDs.
    private static String fixture(int start, int end) {
        JSONArray rows = new JSONArray();
        for (int ms = start; ms < end; ms += 10) {
            rows.put(
                    new JSONObject()
                            .put("timeMs", ms)
                            .put("cid", "d" + ms)
                            .put("mode", ms == 200 ? 5 : ms == 29990 ? 4 : 1)
                            .put("rgbColor", "#061234")
                            .put("text", "片段" + ms));
        }
        return new JSONObject().put("comments", rows).toString();
    }

    private static void serve(HttpServer server, String path, String body, AtomicInteger requests) {
        serve(server, path, body, requests, () -> {});
    }

    private static void serve(
            HttpServer server, String path, String body, AtomicInteger requests, Runnable before) {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        server.createContext(
                path,
                ex -> {
                    before.run();
                    requests.incrementAndGet();
                    ex.getRequestBody().close();
                    ex.getResponseHeaders().set("Content-Type", "application/json");
                    ex.sendResponseHeaders(200, bytes.length);
                    try (java.io.OutputStream out = ex.getResponseBody()) {
                        out.write(bytes);
                    }
                });
    }

    private static int playback(
            String path, List<DanmuItem> rows, int w, int h, DanmuSegmentCache cache) {
        LayoutEngine layout = new LayoutEngine();
        Set<String> displayed = new HashSet<>();
        int first = -1, peak = 0, empty = 0, overlap = 0;
        List<ActiveSlot> visible = new ArrayList<>();
        List<DanmuItem> activeRows = cache == null ? rows : new ArrayList<>();
        for (int ms = 0; ms < 30000; ms += 20) {
            if (cache != null) {
                cache.onPlaybackTick(ms, true);
                cache.fillVisibleWindowSnapshot(ms, activeRows);
            }
            layout.step(
                    ms,
                    activeRows,
                    w,
                    h,
                    22.125f,
                    0,
                    h * .14f,
                    1f,
                    14,
                    120,
                    LayoutEngine.computeScrollDurationMs(false, 1.5f),
                    true,
                    true,
                    true,
                    text -> 120);
            visible.clear();
            for (ActiveSlot s : layout.getSlots()) {
                if (!s.active || s.x >= w || s.x + s.widthPx <= 0) continue;
                check(s.startMs <= ms && s.y + 5 <= h * .86f, "timestamp or subtitle boundary");
                if (first < 0) first = ms;
                for (ActiveSlot prev : visible) {
                    if (prev.lane == s.lane
                            && prev.x < s.x + s.widthPx
                            && s.x < prev.x + prev.widthPx) overlap++;
                }
                visible.add(s);
                displayed.add(s.id);
                if (!baseline)
                    check(
                            s.rgbColor == 0x061234 && s.text.equals("片段" + s.startMs),
                            "text, time and color remain associated");
            }
            peak = Math.max(peak, visible.size());
            if (visible.isEmpty()) empty += 20;
        }
        System.out.printf(
                "mobile %s w=%d input=%d firstMs=%d unique=%d peak=%d emptyMs=%d overlap=%d%n",
                path, w, rows.size(), first, displayed.size(), peak, empty, overlap);
        int minimum = path.startsWith("ct62") ? 28 : 300;
        if (!baseline)
            check(
                    first == 200
                            && empty == 200
                            && displayed.size() >= minimum
                            && displayed.size() <= rows.size()
                            && overlap == 0,
                    "continuous bounded replay");
        return displayed.size();
    }

    private static JSONObject row(int id, int ms) throws JSONException {
        return new JSONObject().put("cid", "i" + id).put("timeMs", ms).put("text", "行" + ms);
    }

    // Two workers and a third, empty part: the second response waits until the first has
    // been consumed and the provider refills the free slot. Keep the manifest fixed.
    private static List<String> parallelOrder(String dense, String tail, boolean tailFirst)
            throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        server.setExecutor(workers);
        AtomicInteger requests = new AtomicInteger();
        CountDownLatch refill = new CountDownLatch(1);
        Runnable wait =
                () -> {
                    try {
                        check(refill.await(5, TimeUnit.SECONDS), "second part released by refill");
                    } catch (InterruptedException e) {
                        throw new AssertionError(e);
                    }
                };
        Runnable ready = () -> {};
        serve(server, "/a", dense, requests, tailFirst ? wait : ready);
        serve(server, "/b", tail, requests, tailFirst ? ready : wait);
        serve(server, "/gate", "[]", requests, refill::countDown);
        server.start();
        try {
            String origin = "http://127.0.0.1:" + server.getAddress().getPort();
            DandanplayProvider provider = new DandanplayProvider(origin, "", "", 2, 0);
            EpisodeSession session =
                    new EpisodeSession(
                            DandanplayProvider.encodeBoundEpisodeId(origin, "4"),
                            true,
                            Arrays.asList(
                                    new SegmentDescriptor(0, 30000, "/a"),
                                    new SegmentDescriptor(0, 30000, "/b"),
                                    new SegmentDescriptor(0, 30000, "/gate")),
                            null);
            List<String> rows = new ArrayList<>();
            for (DanmuItem item : provider.fetchWindow(session, 0, null)) {
                rows.add(item.id + "@" + item.timeMs + "/" + item.text);
            }
            check(requests.get() == 3, "one response per URL");
            return rows;
        } finally {
            refill.countDown();
            server.stop(0);
            workers.shutdownNow();
        }
    }

    // A single worker also forces serial completion in both manifest orders.
    private static void duplicateOverflow() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger requests = new AtomicInteger();
        JSONArray dense = new JSONArray();
        for (int i = 0; i < 1500; i++) dense.put(row(i, i));
        String tail = new JSONArray().put(row(1500, 2000)).put(row(628, 29000)).toString();
        List<String> ab = parallelOrder(dense.toString(), tail, false);
        List<String> ba = parallelOrder(dense.toString(), tail, true);
        System.out.println("mobile same manifest reordered replies equal=" + ab.equals(ba));
        if (!baseline) {
            check(ab.size() == 1500 && ab.equals(ba), "fixed manifest, reversed responses");
            List<String> tied =
                    parallelOrder(
                            "[[0,1,0,\"first\",\"Aa\"]]",
                            "[[0,1,0,\"last\",\"Aa\"],[0,1,0,\"other\",\"BB\"]]",
                            true);
            check(
                    tied.equals(Arrays.asList("Aa@0/first", "BB@0/other")),
                    "hash collision and manifest tie");
        }
        serve(server, "/dense", dense.toString(), requests);
        serve(server, "/tail", tail, requests);
        JSONArray extra = new JSONArray();
        for (int i = 1501; i < 6000; i++) extra.put(row(i, 3000 + i));
        serve(server, "/extra", extra.toString(), requests);
        server.start();
        try {
            String origin = "http://127.0.0.1:" + server.getAddress().getPort();
            DandanplayProvider provider = new DandanplayProvider(origin, "", "", 1, 0);
            String ref = DandanplayProvider.encodeBoundEpisodeId(origin, "4");
            List<SegmentDescriptor> parts =
                    new ArrayList<>(
                            Arrays.asList(
                                    new SegmentDescriptor(0, 30000, "/dense"),
                                    new SegmentDescriptor(0, 30000, "/tail")));
            for (int n : new int[] {1501, 6000}) {
                if (n == 6000) parts.add(new SegmentDescriptor(0, 30000, "/extra"));
                List<String> previous = null;
                for (int pass = 0; pass < 2; pass++) {
                    EpisodeSession session = new EpisodeSession(ref, true, parts, null);
                    List<DanmuItem> result = provider.fetchWindow(session, 0, null);
                    List<String> rows = new ArrayList<>();
                    Set<String> ids = new HashSet<>();
                    for (DanmuItem item : result) {
                        check(ids.add(item.id), "one row per ID");
                        rows.add(item.id + "@" + item.timeMs);
                    }
                    System.out.printf(
                            "mobile input=%d reversed=%s tail=%s lateDuplicate=%s same=%s%n",
                            n,
                            pass == 1,
                            rows.get(rows.size() - 1),
                            rows.contains("i628@29000"),
                            previous == null ? "-" : previous.equals(rows));
                    if (!baseline) {
                        check(
                                rows.size() == 1500 && !rows.contains("i628@29000"),
                                "no late resurrection");
                        if (n == 1501)
                            check(
                                    rows.contains("i628@628") && rows.contains("i1500@2000"),
                                    "canonical duplicate and true tail");
                        if (previous != null)
                            check(previous.equals(rows), "order-independent bounded merge");
                    }
                    previous = rows;
                    Collections.reverse(parts);
                }
            }
            check(requests.get() == 10, "each synthetic part fetched once per manifest");
        } finally {
            server.stop(0);
        }
    }

    private static void replay() throws Exception {
        String body = fixture(200, 30010);
        List<DanmuItem> direct = new ArrayList<>();
        for (DanmakuData.Comment c : DanmakuData.parse(body)) {
            if (c.time < 30000) direct.add(new DanmuItem(c.text, c.time, c.mode, c.color, c.text));
        }
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger match = new AtomicInteger(),
                episode = new AtomicInteger(),
                parts = new AtomicInteger();
        serve(
                server,
                "/api/v2/match",
                "{\"isMatched\":true,\"matches\":[{\"episodeId\":4,"
                        + "\"animeId\":1,\"animeTitle\":\"Sample Show\",\"episodeTitle\":\"Ep 4\"}]}",
                match);
        serve(server, "/api/v2/comment/4", body, episode);
        serve(server, "/api/v2/comment/5", "[[0,5,255,\"下一集\"]]", episode);
        serve(server, "/left", fixture(200, 15100), parts);
        serve(server, "/right", fixture(15100, 30000), parts);
        server.start();
        try {
            String origin = "http://127.0.0.1:" + server.getAddress().getPort();
            DandanplayProvider provider = new DandanplayProvider(origin, "", "", 2, 0);
            List<Candidate> hits =
                    provider.matchOrSearch(new MatchQuery("Sample Show", "Ep 4", 4, 3200), null);
            check(hits.size() == 1 && match.get() == 1, "one cold match");
            String ref = hits.get(0).boundEpisodeId;
            try (DanmuSegmentCache cache = new DanmuSegmentCache(provider, 0)) {
                cache.bindSession(ref);
                cache.onPlaybackTick(0, true);
                check(cache.awaitIdle(5000), "initial window");
                EpisodeSession session = cache.getCurrentSession();
                check(session != null && session.preloadComments.size() == 2981, "full response");
                List<DanmuItem> rows = provider.fetchWindow(session, 0, null);
                check(
                        rows.size() == 1500 && provider.fetchWindow(session, 1, null).size() == 1,
                        "half-open window and cap");
                int last = rows.size() - 1;
                System.out.printf(
                        "mobile service first=%d last=%d directWindow=%d%n",
                        rows.get(0).timeMs, rows.get(last).timeMs, direct.size());
                if (!baseline)
                    check(
                            direct.size() == 2980
                                    && rows.get(0).mode == 5
                                    && rows.get(last).mode == 4
                                    && rows.get(last).timeMs == 29990,
                            "window tail");
                for (int w : new int[] {720, 1280}) {
                    int h = w * 9 / 16;
                    playback("direct", direct, w, h, null);
                    int shown = playback("service", rows, w, h, cache);
                    cache.onSeekInitiated();
                    cache.onSeekSettled(0);
                    check(cache.awaitIdle(5000), "rewind to cached opening");
                    check(shown == playback("hot", rows, w, h, cache), "same cached coverage");
                }
                cache.onPlaybackTick(20000, true);
                check(cache.awaitIdle(5000), "lookahead");
                cache.onSeekInitiated();
                cache.onSeekSettled(5000);
                check(
                        cache.awaitIdle(5000)
                                && !cache.visibleWindowSnapshot(5000).isEmpty()
                                && episode.get() == 1
                                && match.get() == 1,
                        "warm seek without HTTP");
                cache.bindSession(DandanplayProvider.encodeBoundEpisodeId(origin, "5"));
                cache.onPlaybackTick(100, true);
                check(
                        cache.awaitIdle(5000)
                                && cache.visibleWindowSnapshot(100).size() == 1
                                && "下一集".equals(cache.visibleWindowSnapshot(100).get(0).text)
                                && episode.get() == 2,
                        "no previous episode");
            }
            EpisodeSession split =
                    new EpisodeSession(
                            ref,
                            true,
                            Arrays.asList(
                                    new SegmentDescriptor(0, 15100, "/left"),
                                    new SegmentDescriptor(15100, 30000, "/right")),
                            null);
            List<DanmuItem> merged = provider.fetchWindow(split, 0, null);
            Set<Long> seconds = new HashSet<>();
            for (DanmuItem row : merged) seconds.add(row.timeMs / 1000);
            check(parts.get() == 2 && merged.size() == 1500, "two loopback parts, one budget");
            if (!baseline)
                check(
                        seconds.size() == 30
                                && merged.get(0).timeMs == 200
                                && merged.get(1499).timeMs == 29990,
                        "preserve both parts");
            System.out.println(
                    "mobile match=1 full=1 warmExtra=0 switchedExtra=1 split=2 splitSeconds="
                            + seconds.size());
        } finally {
            server.stop(0);
        }
    }

    private static String burst(int from, int count, boolean fixed, String suffix) {
        StringBuilder json = new StringBuilder("[");
        for (int i = from; i < from + count; i++) {
            int ms = fixed ? 10 : 500 + i % 1500;
            if (i > from) json.append(',');
            json.append('[')
                    .append(ms / 1000.0)
                    .append(",1,397876,\"片段")
                    .append(ms)
                    .append("\",\"f")
                    .append(i)
                    .append("\"]");
        }
        return json.append(suffix).append(']').toString();
    }

    private static void conflict(String dense, String tail, String expected, String wrong)
            throws Exception {
        List<String> forward = parallelOrder(dense, tail, false);
        List<String> reverse = parallelOrder(dense, tail, true);
        System.out.printf(
                "mobile CT62 %s retained=%s late=%s stable=%s%n",
                expected,
                forward.contains(expected),
                forward.contains(wrong),
                forward.equals(reverse));
        if (!baseline)
            check(
                    forward.size() == 1500
                            && forward.contains(expected)
                            && !forward.contains(wrong)
                            && forward.equals(reverse),
                    "canonical before sampling");
    }

    private static void highDensity() throws Exception {
        conflict(
                burst(0, 19999, true, ",[0.02,5,1,\"A\",\"x13\"],[0.03,1,2,\"y\",\"y\"]"),
                "[[29,4,3,\"B\",\"x13\"]]",
                "x13@20/A",
                "x13@29000/B");
        conflict(
                burst(0, 1800, true, ""),
                "[[29.996,1,0,\"a\",\"f0\"],"
                        + "[29.997,4,2,\"tail\",\"x3336\"],[29.999,1,0,\"b\",\"f1\"]]",
                "x3336@29997/tail",
                "f1@29999/b");
        StringBuilder end = new StringBuilder(",[0.2,5,397876,\"片段200\",\"head\"]");
        for (int s = 2; s < 30; s++) {
            int ms = s == 29 ? 29980 : s * 1000;
            end.append(",[")
                    .append(ms / 1000.0)
                    .append(s == 29 ? ",4," : ",1,")
                    .append("397876,\"片段")
                    .append(ms)
                    .append("\",\"tail")
                    .append(s)
                    .append("\"]");
        }
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger requests = new AtomicInteger();
        serve(
                server,
                "/api/v2/comment/4",
                "{\"segments\":[{\"url\":\"/a\",\"endMs\":30000},"
                        + "{\"url\":\"/empty\",\"endMs\":30000},{\"url\":\"/b\",\"endMs\":30000},"
                        + "{\"url\":\"/next\",\"startMs\":30000,\"endMs\":60000}]}",
                requests);
        serve(server, "/a", burst(0, 15000, false, ""), requests);
        serve(server, "/b", burst(15000, 15000, false, end.toString()), requests);
        serve(server, "/empty", "[]", requests);
        serve(server, "/next", "[[30,1,1,\"next\",\"next\"]]", requests);
        serve(
                server,
                "/overflow",
                burst(
                        30000,
                        31000,
                        false,
                        ",[29.979,1,1,\"late\",\"f0\"],[29.999,1,1,\"late\",\"f9\"]"),
                requests);
        serve(server, "/broken", "[", requests);
        server.start();
        try {
            String origin = "http://127.0.0.1:" + server.getAddress().getPort();
            String ref = DandanplayProvider.encodeBoundEpisodeId(origin, "4");
            DandanplayProvider provider = new DandanplayProvider(origin, "", "", 1, 0);
            List<SegmentDescriptor> parts;
            try (DanmuSegmentCache cache = new DanmuSegmentCache(provider, 0)) {
                cache.bindSession(ref);
                cache.onPlaybackTick(0, false);
                check(
                        cache.awaitIdle(10000) && cache.isWindowCached(0) && requests.get() == 4,
                        "bounded first fetch with empty part");
                parts = new ArrayList<>(cache.getCurrentSession().segments);
                List<DanmuItem> sample = cache.visibleWindowSnapshot(200);
                if (!baseline)
                    check(sample.size() == 1 && sample.get(0).mode == 5, "visible paused head");
                List<DanmuItem> rows = provider.fetchWindow(cache.getCurrentSession(), 0, null);
                check(rows.size() == 1500, "dense mobile budget");
                describe(rows, false);
                for (int width : new int[] {720, 1280}) {
                    playback("ct62-segments", rows, width, width * 9 / 16, cache);
                    check(cache.awaitIdle(10000), "lookahead done");
                    int prior = requests.get();
                    cache.onSeekInitiated();
                    cache.onSeekSettled(29980);
                    for (int i = 0; i < 100; i++) cache.onPlaybackTick(29980, false);
                    check(
                            cache.awaitIdle(5000) && requests.get() == prior,
                            "paused seek stays local");
                    if (!baseline)
                        check(
                                cache.visibleWindowSnapshot(29980).stream()
                                        .anyMatch(r -> r.mode == 4 && r.id.equals("tail29")),
                                "bottom at tail");
                    cache.onSeekInitiated();
                    cache.onSeekSettled(0);
                    check(cache.awaitIdle(5000) && requests.get() == prior, "hot rewind");
                }
            }
            if (!baseline) {
                List<DanmuItem> whole =
                        DandanplayProvider.parseDanmuPayload(
                                burst(0, 30000, false, end.toString()), 20000);
                check(whole.size() == 20000, "full episode item cap");
                describe(
                        provider.fetchWindow(new EpisodeSession(ref, false, null, whole), 0, null),
                        false);
                parts.add(new SegmentDescriptor(0, 30000, "/overflow"));
                List<String> ids =
                        describe(
                                provider.fetchWindow(
                                        new EpisodeSession(ref, true, parts, null), 0, null),
                                true);
                Collections.reverse(parts);
                check(
                        ids.equals(
                                describe(
                                        provider.fetchWindow(
                                                new EpisodeSession(ref, true, parts, null),
                                                0,
                                                null),
                                        true)),
                        "overflow manifest independence");
                parts.add(new SegmentDescriptor(0, 30000, "/broken"));
                int beforeFailure = requests.get();
                try {
                    provider.fetchWindow(new EpisodeSession(ref, true, parts, null), 0, null);
                    throw new AssertionError("a broken part must not produce a complete window");
                } catch (java.io.IOException expected) {
                    check(requests.get() == beforeFailure + 5, "no retries on malformed part");
                }
            }
        } finally {
            server.stop(0);
        }
    }

    private static List<String> describe(List<DanmuItem> rows, boolean overflow) {
        Set<String> ids = new HashSet<>();
        Set<Long> seconds = new HashSet<>();
        List<String> signature = new ArrayList<>();
        long time = -1;
        for (DanmuItem row : rows) {
            check(
                    ids.add(row.id) && time <= row.timeMs && !row.text.equals("late"),
                    "ordered unique IDs");
            time = row.timeMs;
            seconds.add(time / 1000);
            signature.add(
                    row.id + "@" + time + "/" + row.text + "/" + row.mode + "/" + row.rgbColor);
        }
        System.out.printf(
                "mobile CT62 overflow=%s first=%d last=%d seconds=%d%n",
                overflow, rows.get(0).timeMs, time, seconds.size());
        if (!baseline)
            check(
                    ids.size() == 1500
                            && seconds.size() == 30
                            && time == 29980
                            && rows.get(0).timeMs == 200,
                    "sparse tail and both endpoints");
        return signature;
    }

    private static void boundary() throws Exception {
        String glyphs = "🌙𠮷";
        String xml = "<i><d p=\"0.2,5,25,0\">" + glyphs + "</d><d p=\"2.5,5,25,255\">第二条</d></i>";
        List<DanmakuData.Comment> raw = DanmakuData.parse(xml);
        List<DanmuItem> service = DandanplayProvider.parseDanmuPayload(xml, 10);
        List<DanmuItem> pinned =
                Arrays.asList(
                        new DanmuItem("a", 0, 5, 0, "甲"), new DanmuItem("b", 4000, 5, 0, "乙"));
        LayoutEngine layout = new LayoutEngine();
        for (int ms : new int[] {3999, 4000}) {
            layout.step(
                    ms, pinned, 720, 405, 22, 0, 56, 1, 1, 120, 5067, true, true, true, s -> 40);
        }
        LayoutEngine opening = new LayoutEngine();
        int first = -1;
        for (int ms = 0; ms <= 2500; ms += 20) {
            if (opening.step(
                            ms, service, 720, 405, 22, 0, 56, 1, 11, 120, 5067, true, true, true,
                            s -> 40)
                    > 0) {
                first = ms;
                break;
            }
        }
        System.out.println(
                "mobile xml="
                        + raw.size()
                        + "/"
                        + service.size()
                        + " xmlFirstMs="
                        + first
                        + " pinnedAt4000="
                        + layout.getActiveCount());
        if (baseline) return;
        check(
                first == 200
                        && raw.size() == 2
                        && service.size() == 2
                        && glyphs.equals(raw.get(0).text)
                        && glyphs.equals(service.get(0).text),
                "XML surrogate pairs");
        check(
                layout.getActiveCount() == 1 && "b".equals(layout.getSlots()[0].id),
                "half-open pinned slot");
        String edge = String.join("", Collections.nCopies(179, "字")) + glyphs;
        String json =
                new JSONArray().put(new JSONObject().put("timeMs", 1).put("text", edge)).toString();
        check(
                DanmakuData.parse(json).get(0).text.length() == 179
                        && DandanplayProvider.parseDanmuPayload(json, 10).get(0).text.length()
                                == 179,
                "no half surrogate at 180 units");
        check(DanmakuData.parse("[{\"timeMs\":\"NaN\",\"text\":\"x\"}]").isEmpty(), "invalid time");
        String black =
                "[{\"p\":\"0.001,5,0\",\"text\":\"黑字\"},"
                        + "{\"timeMs\":null,\"time\":1.001,\"color\":\"-65536\",\"text\":\"红字\"}]";
        List<DanmakuData.Comment> style = DanmakuData.parse(black);
        check(
                style.get(0).color == 0
                        && style.get(0).mode == 5
                        && style.get(0).time == 1
                        && style.get(1).color == 0xff0000
                        && style.get(1).time == 1001,
                "packed black and signed red");
        check(
                DanmuColors.DEFAULT.outline(0, 0) == 0xffffff
                        && DanmuColors.DEFAULT.outline(0xffee00, 0) == 0,
                "contrast");
        DanmuColors palette = DanmuColors.parse(DanmuColors.ROTATE, "#000000 #FFFFFF");
        check(
                palette.color(0, 0) == 0xff000000
                        && palette.outline(0, 0) == 0xffffff
                        && palette.outline(0, 1) == 0
                        && palette.withMode(DanmuColors.GRADIENT).outline(0, 0) == 0,
                "rotating palette and mixed gradient");
    }

    private static void overlays() {
        View layer = new View(100, 405), top = new View(100, 92), dock = new View(429, 76);
        SubtitleOverlayView captions = new SubtitleOverlayView();
        DanmuViewport band = new DanmuViewport(top, dock, null, captions);
        LayoutEngine layout = new LayoutEngine();
        List<DanmuItem> rows = new ArrayList<>();
        for (int i = 0; i < 20; i++) rows.add(new DanmuItem("v" + i, 0, 5, 0, "示例"));
        List<Integer> counts = new ArrayList<>();
        for (int frame = 0; frame < 5; frame++) {
            boolean controls = frame == 1 || frame == 2;
            top.shown = dock.shown = controls;
            top.translation = frame == 1 ? -10 : 0;
            captions.delegate.shown = frame == 2;
            band.measure(layer, 56.7f, 2);
            float area = frame == 4 ? .25f : 1;
            int count =
                    layout.step(
                            frame * 20,
                            rows,
                            720,
                            405,
                            22.125f,
                            band.top,
                            band.bottom,
                            area,
                            14,
                            120,
                            5067,
                            true,
                            true,
                            true,
                            s -> 40);
            counts.add(count);
            if (controls) check(band.top == 96 && band.bottom >= 80, "both controls");
            if (frame == 2) check(band.bottom > 130, "caption margin plus two lines");
            if (frame == 0) check(count == 11, "no permanent control reservation");
            if (frame == 1) check(count == 7, "229 px fits seven full rows");
            if (frame == 2) check(count == 5, "active subtitles");
            if (frame == 3) check(count == 5, "closing controls does not re-admit rejected rows");
            if (frame == 4) check(count == 3, "shrinking area applies immediately");
            for (ActiveSlot slot : layout.getSlots()) {
                if (slot.active)
                    check(
                            slot.y - 22.125f * .96f >= band.top - .01f
                                    && slot.y + 6 < 405 - band.bottom,
                            "outside clear band");
            }
        }
        rows.add(new DanmuItem("new", 100, 5, 0, "新行"));
        check(
                layout.step(
                                        100, rows, 720, 405, 22.125f, 0, 56.7f, 1, 14, 120, 5067,
                                        true, true, true, s -> 40)
                                == 4
                        && "new".equals(layout.getSlots()[3].id),
                "retired rows are immediately reusable without replay");
        check(
                layout.step(
                                200, rows, 720, 405, 22.125f, 190, 200, 1, 14, 120, 5067, true,
                                true, true, s -> 40)
                        == 0,
                "no unsafe forced row");
        layout.reset();
        List<DanmuItem> zero =
                Arrays.asList(
                        new DanmuItem("empty", 0, 5, 0, "\u200b"),
                        new DanmuItem("text", 0, 5, 0, "显示"));
        check(
                layout.step(
                                        100,
                                        zero,
                                        720,
                                        405,
                                        22,
                                        0,
                                        56,
                                        1,
                                        1,
                                        120,
                                        5067,
                                        true,
                                        true,
                                        true,
                                        s -> s.equals("\u200b") ? 0 : 40)
                                == 1
                        && "text".equals(layout.getSlots()[0].id),
                "no invisible first-screen reservation");
        System.out.println(
                "mobile hidden/controls/captions/restored/quarter=" + counts + " noRoom=0");
    }

    public static void main(String[] args) throws Exception {
        baseline = args.length != 0;
        System.out.println("CT56 mobile " + (baseline ? args[0] : "current"));
        boundary();
        replay();
        duplicateOverflow();
        highDensity();
        if (!baseline) overlays();
    }
}
