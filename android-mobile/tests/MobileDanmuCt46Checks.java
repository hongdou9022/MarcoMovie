// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie;

import com.cloud.movie.DanmuProvider.*;
import com.cloud.movie.DanmuSegmentCache.ActiveSlot;
import com.cloud.movie.DanmuSegmentCache.LayoutEngine;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/** Feed synthetic source rows through the real matcher, Tencent adapter, Provider and layout. */
public final class MobileDanmuCt46Checks {
    private static final String SHOW = "嫁金钗";
    private static final String PAGE = "https://v.qq.com/x/page/v0123456789.html";
    private static final boolean BASELINE = Boolean.getBoolean("ct46.baseline");

    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    private static JSONObject json(Object... fields) {
        JSONObject value = new JSONObject();
        for (int i = 0; i < fields.length; i += 2) value.put((String) fields[i], fields[i + 1]);
        return value;
    }

    private static final class Source implements MobileDanmuProvider.Engine {
        final List<String> trace = new ArrayList<>();
        final MobileDanmuTencent adapter;
        int loads, calls, bridge, raw;
        long adapterNs;
        boolean cancel;
        Source(int step, int parts, String order) {
            JSONObject index = new JSONObject();
            Map<String, String> bodies = new HashMap<>();
            for (int k = 0; k < parts; k++) {
                int from = k * 30000 / parts, end = (k + 1) * 30000 / parts;
                index.put("s" + k, json("segment_start", from, "segment_end", end, "segment_name", "p" + k));
                List<Integer> times = new ArrayList<>();
                for (int ms = from; ms < end; ms += step) times.add(ms);
                if (order.equals("reverse")) Collections.reverse(times);
                if (order.equals("mixed")) Collections.shuffle(times, new Random(46));
                JSONArray rows = new JSONArray();
                for (int ms : times) {
                    JSONObject row = json("time_offset", ms, "content", " 样本" + ms + " ");
                    if (ms == 0) row.put("content_style", json("position", 2, "color", "#80123456"));
                    if (ms == 30000-step) row.put("content_style",
                            json("position", 3, "gradient_colors", new JSONArray().put("0x89ABCDEF")).toString());
                    rows.put(row);
                }
                raw += times.size();
                rows.put(json("time_offset", 30000, "content", "outside"))
                        .put(json("time_offset", -1, "content", "before"))
                        .put(json("time_offset", 10, "content", " "));
                String body = json("barrage_list", rows).toString();
                check(body.getBytes(StandardCharsets.UTF_8).length < 4 * 1024 * 1024, "Transport ceiling");
                bodies.put("p" + k, body);
            }
            String base = json("segment_index", index).toString();
            adapter = new MobileDanmuTencent((url, timeout, token) -> {
                loads++;
                if (url.contains("/base/")) return base;
                if (cancel) token.cancel();
                return bodies.get(url.substring(url.lastIndexOf('/') + 1));
            });
        }
        public void trace(String message) { trace.add(message); }
        public boolean supportsWindow(String page) { return PAGE.equals(page); }
        public JSONObject call(String method, JSONObject args, long timeout, CancellationToken token)
                throws IOException {
            calls++;
            if ("search".equals(method)) return json("success", true, "animes", new JSONArray()
                    .put(json("animeTitle", SHOW, "source", "tencent", "animeId", 1)));
            if ("detail".equals(method)) return json("success", true, "bangumi", json("animeTitle", SHOW,
                    "episodes", new JSONArray().put(json("episodeTitle", "第2集", "url", PAGE + "?other"))
                            .put(json("episodeTitle", SHOW + " 01", "url", PAGE))));
            check("window".equals(method) && PAGE.equals(args.getString("url")), "Exact episode window only");
            long start = System.nanoTime();
            try {
                JSONObject reply = adapter.window(PAGE, args.getLong("startMs"), args.getLong("endMs"),
                        start + TimeUnit.MILLISECONDS.toNanos(timeout), token);
                adapterNs = System.nanoTime() - start;
                bridge = reply.getJSONArray("comments").length();
                if (!BASELINE) check(reply.getInt("nativeValid") == raw, "Valid rows before thinning");
                return reply;
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }
    }

    private static void layout(List<DanmuItem> rows, int width, int height) {
        LayoutEngine layout = new LayoutEngine();
        Set<String> shown = new HashSet<>();
        long first = -1;
        int peak = 0;
        for (int t = 0; t < 30000; t += 20) {
            layout.step(t, rows, width, height, 22.125f, 0f, height * .14f, 1f, 14, 120,
                    LayoutEngine.computeScrollDurationMs(false, 1.5f), true, true, true, text -> 120f);
            int visible = 0;
            for (ActiveSlot slot : layout.getSlots()) {
                if (!slot.active || slot.x >= width || slot.x + slot.widthPx <= 0
                        || slot.y <= 0 || slot.y > height) continue;
                if (first < 0) first = t;
                shown.add(slot.id);
                visible++;
            }
            peak = Math.max(peak, visible);
        }
        check(first >= 0 && !shown.isEmpty() && shown.size() <= rows.size(), "Bounded visible set");
        if (!BASELINE) check(first == 0, "Time-zero pinned comment is visible on first layout");
        System.out.println("  phase=layout viewport=" + width + "x" + height + " firstMediaMs=" + first
                + " uniqueVisible=" + shown.size() + " peakVisible=" + peak);
    }

    private static void replay(int step, int parts, String order) throws Exception {
        Source f = new Source(step, parts, order);
        MobileDanmuProvider p = new MobileDanmuProvider(f);
        CancellationToken token = new CancellationToken();
        MatchQuery query = new MatchQuery(SHOW, "第一集", 0, 2890);
        List<Candidate> hits = p.matchOrSearch(query, token);
        check(hits.size() == 1, "Unambiguous match");
        EpisodeSession session = p.openSession(hits.get(0).boundEpisodeId, token);
        List<DanmuItem> rows = p.fetchWindow(session, 0, token);
        check(rows.size() == Math.min(f.raw, DanmuSegmentCache.MAX_WINDOW_ITEMS), "Provider cap");
        DanmuItem first = rows.get(0), last = rows.get(rows.size()-1);
        Set<Long> seconds = new HashSet<>();
        long previous = -1;
        for (DanmuItem row : rows) {
            check(row.timeMs > previous && row.timeMs < 30000 && row.text.equals("样本" + row.timeMs),
                    "Chronological distinct data in [0,30000)");
            seconds.add(row.timeMs / 1000);
            previous = row.timeMs;
        }
        check(p.fetchWindow(session, 0, token) == rows && f.loads == parts + 1 && f.calls == 3,
                "Warm provider avoids both source request and native JSON parse");
        if (!BASELINE) {
            check(f.bridge == rows.size() && seconds.size() == 30, "All thirty buckets in controlled case");
            check(first.timeMs == 0 && first.mode == 5 && first.rgbColor == 0x123456, "Top ARGB");
            check(last.timeMs == 30000 - step && last.mode == 4 && last.rgbColor == 0xabcdef, "Bottom ARGB");
            check(f.trace.size() == 2 && f.trace.get(0).matches("phase=provider-window cache=miss window=0 nativeValid="
                    + f.raw + " bridgeRows=" + f.bridge + " parsedRows=" + f.bridge + " count=" + rows.size()
                    + " engineNs=[0-9]+ parseNs=[0-9]+") && f.trace.get(1).equals(
                    "phase=provider-window cache=hit window=0 count=" + rows.size()), "Numeric stage metrics");
        }
        System.out.println("CT46 mobile synthetic=嫁金钗-E01 order=" + order + " parts=" + parts
                + " memoryLoads=" + f.loads + " hotExtra=0 rawValid=" + f.raw + " bridge=" + f.bridge
                + " provider=" + rows.size() + " seconds=" + seconds.size() + " firstMs=" + first.timeMs
                + " lastMs=" + last.timeMs + " adapterUs=" + f.adapterNs / 1000);
        if (!BASELINE) System.out.println("  " + f.trace.get(0));
        if (step <= 10 && parts == 1) {
            layout(rows, 720, 405);
            layout(rows, 1280, 720);
        }
    }

    public static void main(String[] args) throws Exception {
        replay(100, 1, "mixed");
        replay(10, 1, "ordered");
        for (String order : Arrays.asList("ordered", "reverse", "mixed")) {
            replay(1, 1, order);
            replay(1, 2, order);
        }
        Source f = new Source(100, 1, "ordered");
        f.cancel = true;
        JSONObject args0 = json("url", PAGE, "startMs", 0, "endMs", 30000);
        try {
            f.call("window", args0, 8000, new CancellationToken());
            throw new AssertionError("Cancelled body accepted");
        } catch (CancelledException expected) {
            f.cancel = false;
        }
        f.call("window", args0, 8000, new CancellationToken());
        check(f.loads == 3, "Retry only cancelled segment");
        System.out.println(BASELINE ? "CT46 MOBILE BASELINE METRICS" : "PASS CT46 MOBILE offline replay");
    }
}
