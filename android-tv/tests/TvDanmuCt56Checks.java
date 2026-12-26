// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import android.view.View;
import com.cloud.movie.tv.DanmuProvider.*;
import com.cloud.movie.tv.DanmuSegmentCache.ActiveSlot;
import com.cloud.movie.tv.DanmuSegmentCache.LayoutEngine;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.*;

final class SubtitleOverlayView {
    final View delegate = new View(20, 1032);
    int getSubtitleBottomDp() { return 24; }
    int getSubtitleSizeValue() { return 45; }
}

public final class TvDanmuCt56Checks {
    private static boolean reference;
    private static void require(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }

    private static String data(int from, int until) {
        JSONArray comments = new JSONArray();
        for (int ms = from; ms < until; ms += 10) {
            comments.put(new JSONObject().put("cid", "d" + ms).put("text", "片段" + ms)
                    .put("timeMs", ms).put("rgbColor", "#061234")
                    .put("mode", ms == 200 ? 5 : ms == 29990 ? 4 : 1));
        }
        return new JSONObject().put("comments", comments).toString();
    }

    private static void route(HttpServer server, String path, String json, AtomicInteger count) {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        server.createContext(path, exchange -> {
            count.incrementAndGet();
            exchange.getRequestBody().close();
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (java.io.OutputStream stream = exchange.getResponseBody()) { stream.write(body); }
        });
    }

    private static int render(String source, List<DanmuItem> items, DanmuSegmentCache cache) {
        LayoutEngine engine = new LayoutEngine();
        long lifetime = LayoutEngine.computeScrollDurationMs(true, 1.25f);
        int first = -1, max = 0, blank = 0, collisions = 0;
        Set<String> ids = new HashSet<>();
        List<ActiveSlot> frame = new ArrayList<>();
        List<DanmuItem> frameItems = cache == null ? items : new ArrayList<>();
        for (int time = 0; time < 30000; time += 20) {
            if (cache != null) {
                cache.onPlaybackTick(time, true);
                cache.fillVisibleWindowSnapshot(time, frameItems);
            }
            engine.step(time, frameItems, 1920, 1080, 48, 20, 104, .75f, 10, 64,
                    lifetime, true, true, true, text -> 240);
            frame.clear();
            for (ActiveSlot row : engine.getSlots()) {
                if (!row.active || row.x >= 1920 || row.x + row.widthPx <= 0) continue;
                if (first < 0) first = time;
                require(row.y + .22f * 48 <= 976 && row.startMs <= time, "bottom or time bound");
                if (!reference) require(row.rgbColor == 0x061234 && row.text.equals("片段" + row.startMs),
                        "preserve TV input, timing and RGB");
                for (ActiveSlot other : frame) {
                    if (other.lane == row.lane && row.x < other.x + other.widthPx
                            && other.x < row.x + row.widthPx) collisions++;
                }
                ids.add(row.id);
                frame.add(row);
            }
            if (frame.isEmpty()) blank += 20;
            max = Math.max(frame.size(), max);
        }
        System.out.printf("TV %s input=%d firstMs=%d unique=%d peak=%d emptyMs=%d overlap=%d%n",
                source, items.size(), first, ids.size(), max, blank, collisions);
        require(ids.size() == engine.getVisibleAdmissions() && max <= 64, "one admission per ID");
        if (!reference) require(collisions == 0 && first == 200 && blank == 200
                && ids.size() > 250 && ids.size() <= items.size(), "continuous visible TV coverage");
        return ids.size();
    }

    private static SegmentDescriptor addPart(HttpServer server, AtomicInteger count, String name,
            int from, int until, int size) throws JSONException {
        JSONArray data = new JSONArray();
        for (int i = 0; i < size; i++) {
            data.put(new JSONObject().put("cid", name + "-" + i).put("text", name)
                    .put("timeMs", from + i * (until - from) / size));
        }
        route(server, "/" + name, data.toString(), count);
        return new SegmentDescriptor(from, until, "/" + name);
    }

    private static void manyParts() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger count = new AtomicInteger();
        List<SegmentDescriptor> equal = new ArrayList<>(), sparse = new ArrayList<>();
        for (int p = 0; p < 3; p++) {
            equal.add(addPart(server, count, "part" + p, p * 10000, (p + 1) * 10000, 1500));
        }
        route(server, "/dup1", "[[30,5,1,\"甲\",\"Aa\"],[31,5,2,\"晚\",\"BB\"]]", count);
        route(server, "/dup2", "[[30,5,3,\"乙\",\"Aa\"],[30,5,4,\"早\",\"BB\"]]", count);
        sparse.add(addPart(server, count, "start", 0, 2000, 1500));
        for (int s = 2; s < 30; s++) {
            sparse.add(addPart(server, count, "s" + s, s * 1000, (s + 1) * 1000, 1));
        }
        server.start();
        try {
            String origin = "http://127.0.0.1:" + server.getAddress().getPort();
            String ref = DandanplayProvider.encodeBoundEpisodeId(origin, "4");
            DandanplayProvider provider = new DandanplayProvider(origin, "", "", 2, 0L);
            for (List<SegmentDescriptor> parts : Arrays.asList(equal, sparse)) {
                List<String> previous = null;
                for (int pass = 0; pass < 2; pass++) {
                    EpisodeSession session = new EpisodeSession(ref, true, parts, null);
                    List<DanmuItem> result = provider.fetchWindow(session, 0, null);
                    List<String> ids = new ArrayList<>();
                    int[] thirds = new int[3];
                    Set<Long> seconds = new HashSet<>();
                    long last = -1;
                    for (DanmuItem item : result) {
                        require(item.timeMs >= last, "ordered TV output");
                        last = item.timeMs;
                        ids.add(item.id);
                        thirds[(int) (last / 10000)]++;
                        if (last >= 2000) seconds.add(last / 1000);
                    }
                    System.out.printf("TV parts=%d reversed=%s thirds=%s tailSeconds=%d same=%s%n",
                            parts.size(), pass == 1, Arrays.toString(thirds), seconds.size(),
                            previous == null ? "-" : previous.equals(ids));
                    require(ids.size() == 1500 && new HashSet<>(ids).size() == 1500, "TV unique budget");
                    if (!reference) {
                        if (parts == equal) require(Arrays.equals(thirds, new int[] {500, 500, 500}),
                                "no bias toward the last loaded part");
                        require(seconds.size() == 28, "each sparse second survives");
                        if (previous != null) require(previous.equals(ids), "same sample in either order");
                    }
                    previous = ids;
                    Collections.reverse(parts);
                }
            }
            EpisodeSession duplicates = new EpisodeSession(ref, true, Arrays.asList(
                    new SegmentDescriptor(30000, 60000, "/dup1"),
                    new SegmentDescriptor(30000, 60000, "/dup2")), null);
            List<DanmuItem> rows = provider.fetchWindow(duplicates, 1, null);
            require(rows.size() == 2 && "甲".equals(rows.get(0).text) && "早".equals(rows.get(1).text),
                    "hash collision, same-time manifest tie and earlier duplicate in later part");
            require(count.get() == 66, "no second HTTP pass to resample");
        } finally {
            server.stop(0);
        }
    }

    private static void customSource() throws Exception {
        String full = data(200, 30010);
        List<DanmuItem> local = new ArrayList<>();
        for (DanmakuData.Comment c : DanmakuData.parse(full)) {
            if (c.time < 30000) local.add(new DanmuItem(c.text, c.time, c.mode, c.color, c.text));
        }
        render("direct", local, null);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger searches = new AtomicInteger(), files = new AtomicInteger(), chunks = new AtomicInteger();
        route(server, "/api/v2/match", "{\"isMatched\":true,\"matches\":[{\"episodeId\":4,"
                + "\"animeId\":1,\"animeTitle\":\"Sample Show\",\"episodeTitle\":\"Ep 4\"}]}", searches);
        route(server, "/api/v2/comment/4", full, files);
        route(server, "/api/v2/comment/5", "[[0,5,123,\"新一集\"]]", files);
        route(server, "/a", data(200, 15100), chunks);
        route(server, "/b", data(15100, 30000), chunks);
        server.start();
        String origin = "http://127.0.0.1:" + server.getAddress().getPort();
        DandanplayProvider provider = new DandanplayProvider(origin, "", "", 2, 0L);
        try (DanmuSegmentCache cache = new DanmuSegmentCache(provider, 0L)) {
            List<Candidate> hits = provider.matchOrSearch(new MatchQuery("Sample Show", "Ep 4", 4, 3200), null);
            require(hits.size() == 1 && searches.get() == 1, "TV exact match");
            String ref = hits.get(0).boundEpisodeId;
            cache.bindSession(ref);
            cache.onPlaybackTick(0, true);
            require(cache.awaitIdle(5000), "first load");
            EpisodeSession session = cache.getCurrentSession();
            require(session != null && session.preloadComments.size() == 2981, "raw count");
            List<DanmuItem> rows = provider.fetchWindow(session, 0, null);
            require(rows.size() == 1500 && provider.fetchWindow(session, 1, null).size() == 1, "window cap");
            System.out.printf("TV first=%d last=%d%n", rows.get(0).timeMs, rows.get(1499).timeMs);
            if (!reference) require(rows.get(0).mode == 5 && rows.get(1499).mode == 4
                    && rows.get(1499).timeMs == 29990, "fixed modes survive sampling");
            int cold = render("service", rows, cache);
            cache.onSeekInitiated();
            cache.onSeekSettled(0);
            require(cache.awaitIdle(5000) && render("hot", rows, cache) == cold, "hot replay");
            cache.onPlaybackTick(20000, true);
            require(cache.awaitIdle(5000), "prefetch complete");
            cache.onSeekInitiated();
            cache.onSeekSettled(5000);
            require(cache.awaitIdle(5000) && !cache.visibleWindowSnapshot(5000).isEmpty()
                    && searches.get() == 1 && files.get() == 1, "warm seek, no new HTTP");
            cache.bindSession(DandanplayProvider.encodeBoundEpisodeId(origin, "5"));
            cache.onPlaybackTick(200, true);
            require(cache.awaitIdle(5000) && files.get() == 2 && cache.visibleWindowSnapshot(200).size() == 1
                    && "新一集".equals(cache.visibleWindowSnapshot(200).get(0).text), "episode switch");
            EpisodeSession parts = new EpisodeSession(ref, true, Arrays.asList(
                    new SegmentDescriptor(15100, 30000, "/b"),
                    new SegmentDescriptor(0, 15100, "/a")), null);
            List<DanmuItem> combined = provider.fetchWindow(parts, 0, null);
            Set<Long> coverage = new HashSet<>();
            for (DanmuItem row : combined) coverage.add(row.timeMs / 1000);
            require(combined.size() == 1500 && chunks.get() == 2, "two parts, one TV budget");
            if (!reference) require(coverage.size() == 30 && combined.get(0).timeMs == 200
                    && combined.get(1499).timeMs == 29990, "reverse manifest covers both ends");
            System.out.println("TV match=1 full=1 warmExtra=0 switchedExtra=1 split=2 splitSeconds="
                    + coverage.size());
        } finally {
            server.stop(0);
        }
    }

    private static void fixedAndUnicode() throws Exception {
        LayoutEngine engine = new LayoutEngine();
        List<DanmuItem> queue = Arrays.asList(new DanmuItem("a", 0, 4, 0, "甲"),
                new DanmuItem("b", 4000, 4, 0, "乙"));
        for (int ms : new int[] {3999, 4000}) {
            engine.step(ms, queue, 1920, 1080, 48, 20, 104, 1, 1, 64, 6560, true, true, true, s -> 80);
        }
        String glyphs = "🌙𠮷";
        String xml = "<i><d p=\"0.2,5,25,0\">" + glyphs
                + "</d><d p=\"2.5,5,25,255\">第二条</d></i>";
        List<DanmakuData.Comment> direct = DanmakuData.parse(xml);
        List<DanmuItem> custom = DandanplayProvider.parseDanmuPayload(xml, 10);
        LayoutEngine firstFrame = new LayoutEngine();
        int first = 0;
        while (first <= 2500 && firstFrame.step(first, custom, 1920, 1080, 48, 20, 104, .75f,
                10, 64, 6560, true, true, true, s -> 100) == 0) first += 20;
        System.out.printf("TV xml=%d/%d xmlFirstMs=%d pinnedAt4000=%s%n", direct.size(), custom.size(),
                first, engine.getSlots()[0].id);
        if (reference) return;
        require("b".equals(engine.getSlots()[0].id) && engine.getActiveCount() == 1,
                "next fixed item visible at 4000ms");
        require(first == 200 && direct.size() == 2 && custom.size() == 2
                && glyphs.equals(direct.get(0).text) && glyphs.equals(custom.get(0).text), "supplementary XML");
        String text = String.join("", Collections.nCopies(179, "文")) + glyphs;
        String clipped = new JSONArray().put(new JSONArray().put(1).put(4).put(0).put(text)).toString();
        require(DanmakuData.parse(clipped).get(0).text.length() == 179
                && DandanplayProvider.parseDanmuPayload(clipped, 10).get(0).text.length() == 179,
                "UTF-16 truncation");
        List<DanmakuData.Comment> colors = DanmakuData.parse(
                "[{\"p\":\"0.001,4,0\",\"text\":\"黑字\"},{\"timeMs\":2,\"color\":\"-65536\",\"text\":\"红字\"}]");
        require(colors.get(0).mode == 4 && colors.get(0).color == 0 && colors.get(1).color == 0xff0000,
                "black bottom and signed color");
        require(LayoutEngine.outlineRgb(0x061234) == 0xffffff && LayoutEngine.outlineRgb(0xffff00) == 0,
                "dark and light fills");
    }

    private static void playerBars() {
        View layer = new View(20, 1080), header = new View(20, 80);
        layer.top = 20;
        View dock = new View(810, 290), progress = new View(748, 32);
        SubtitleOverlayView captions = new SubtitleOverlayView();
        TvDanmuViewport band = new TvDanmuViewport(header, dock, progress, captions);
        LayoutEngine engine = new LayoutEngine();
        List<DanmuItem> rows = new ArrayList<>();
        for (int i = 0; i < 14; i++) rows.add(new DanmuItem("v" + i, 0, 5, 0x112233, "样本"));
        List<Integer> counts = new ArrayList<>();
        for (int n = 0; n < 5; n++) {
            header.visible = dock.visible = n == 1;
            progress.visible = n == 1 || n == 2;
            captions.delegate.visible = n == 2;
            captions.delegate.y = 20 - 240;
            captions.delegate.bottom = 24;
            band.update(layer, 104, 2f);
            if (n == 1) require(band.top == 84 && band.bottom == 356, "higher progress row wins");
            if (n == 2) require(band.top == 20 && band.bottom > 480, "lifted captions");
            counts.add(engine.step(20 * n, rows, 1920, 1080, 48, band.top, band.bottom,
                    n == 4 ? .25f : 1, 10, 64, 6560, true, true, true, s -> 240));
            for (ActiveSlot row : engine.getSlots()) {
                if (row.active) require(row.y - 48 >= band.top && row.y + 10 <= 1080 - band.bottom,
                        "TV safety margins");
            }
            require(engine.getVisibleAdmissions() == 10, "HUD is not a seek");
        }
        require(counts.equals(Arrays.asList(10, 9, 8, 8, 3)), "TV lane counts " + counts);
        rows.add(new DanmuItem("empty", 100, 5, 0, "\u200b"));
        rows.add(new DanmuItem("fresh", 100, 5, 0, "新行"));
        require(engine.step(100, rows, 1920, 1080, 48, 20, 104, 1, 10, 64,
                6560, true, true, true, s -> s.equals("\u200b") ? 0 : 240) == 4
                && "fresh".equals(engine.getSlots()[3].id), "released lane accepts a new visible item");
        require(engine.step(120, rows, 1920, 1080, 48, 480, 560, 1, 10, 64,
                6560, true, true, true, s -> 240) == 0, "no room");
        System.out.println("TV hidden/full/progress+captions/restored/quarter=" + counts + " noRoom=0");
    }

    public static void main(String[] args) throws Exception {
        reference = args.length != 0;
        System.out.println("CT56 TV " + (reference ? args[0] : "current"));
        fixedAndUnicode();
        customSource();
        manyParts();
        if (!reference) playerBars();
    }
}
