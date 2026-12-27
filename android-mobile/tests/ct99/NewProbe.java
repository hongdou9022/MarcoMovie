package com.cloud.movie;

import com.cloud.movie.DanmuProvider.*;
import com.cloud.movie.DanmuSegmentCache.ActiveSlot;
import com.cloud.movie.DanmuSegmentCache.LayoutEngine;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.json.*;

/** Android JS deadline dependency only. All catalogue and segment responses stay in memory. */
final class MobileDanmuRuntime {
    static long remaining(long deadline, CancellationToken token) throws IOException {
        token.throwIfCancelled();
        long left = (deadline - System.nanoTime()) / 1000000L;
        if (left <= 0) throw new IOException("fixture timeout");
        return left;
    }
}

public class NewProbe {
    private static void check(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
    }

    private static final class Input implements MobileDanmuProvider.Engine {
        // Format required by the native URL parser. No network loader is constructed.
        static final String PAGE = "https://v.qq.com/x/page/v0123456789.html";
        final MobileDanmuTencent adapter;
        final String title;
        final Map<String, JSONObject> source = new HashMap<>();
        int calls, reads, raw, bridge, firstSize;

        Input(String title, JSONArray rows) {
            this.title = title;
            JSONArray[] parts = {new JSONArray(), new JSONArray()};
            for (Object value : rows) {
                JSONObject r = (JSONObject) value;
                source.put(r.getString("text"), r);
                int mode = r.getInt("mode"), t = r.getInt("ms");
                JSONObject style = new JSONObject().put("position", mode == 5 ? 2 : mode == 4 ? 3 : 0)
                        .put("color", r.getInt("color"));
                parts[t / 30000].put(new JSONObject().put("time_offset", t)
                        .put("content", r.getString("text")).put("content_style", style));
            }
            firstSize = parts[0].length();
            JSONObject index = new JSONObject();
            Map<String, String> bodies = new HashMap<>();
            for (int i = 0; i < parts.length; i++) {
                String key = "p" + i;
                index.put(key, new JSONObject().put("segment_start", i * 30000)
                        .put("segment_end", i == 0 ? 30000 : 45000).put("segment_name", key));
                bodies.put(key, new JSONObject().put("barrage_list", parts[i]).toString());
            }
            String manifest = new JSONObject().put("segment_index", index).toString();
            adapter = new MobileDanmuTencent((url, timeout, token) -> {
                reads++;
                if (url.contains("/base/")) return manifest;
                return Objects.requireNonNull(bodies.get(url.substring(url.lastIndexOf('/') + 1)));
            });
        }

        public boolean supportsWindow(String page) { return PAGE.equals(page); }

        public JSONObject call(String method, JSONObject args, long timeout, CancellationToken token)
                throws IOException {
            calls++;
            JSONObject ok = new JSONObject().put("success", true);
            if ("search".equals(method)) return ok.put("animes", new JSONArray().put(new JSONObject()
                    .put("animeTitle", title).put("source", "tencent").put("animeId", 1)));
            if ("detail".equals(method)) return ok.put("bangumi", new JSONObject().put("animeTitle", title)
                    .put("episodes", new JSONArray()
                            .put(new JSONObject().put("episodeTitle", "第2集").put("url", PAGE + "?other"))
                            .put(new JSONObject().put("episodeTitle", "第4集").put("url", PAGE))));
            check("window".equals(method) && PAGE.equals(args.getString("url")), "episode match");
            try {
                long start = args.getLong("startMs");
                JSONObject reply = adapter.window(PAGE, start, args.getLong("endMs"),
                        System.nanoTime() + timeout * 1000000L, token);
                if (start == 0) {
                    raw = reply.getInt("nativeValid");
                    bridge = reply.getJSONArray("comments").length();
                }
                return reply;
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }
    }

    // Isolate both admission boundaries, with no catalogue, thinning or network.
    static JSONArray admission(JSONObject s, String profile, int w, int h, int bottom,
                               long duration, int firstSize) {
        JSONArray result = new JSONArray();
        boolean pair = !profile.equals("regular");
        for (int extra = 0; extra <= 1; extra++) {
            LayoutEngine layout = new LayoutEngine();
            List<DanmuItem> items = new ArrayList<>();
            // First two scrolls with/without the opening pin, or last pin after 9/10 scrolls.
            int end = pair ? 3 : firstSize;
            for (int i = (pair ? 1 : end - 10) - extra; i < end; i++) {
                JSONObject r = s.getJSONArray(profile).getJSONObject(i);
                items.add(new DanmuItem(r.getString("text"), r.getLong("ms"), r.getInt("mode"),
                        r.getInt("color"), r.getString("text")));
            }
            for (DanmuItem row : items)
                layout.step(row.timeMs, items, w, h, s.getInt("font"), 0, bottom, 1, 14, 120, duration,
                        true, true, true, text -> 120f);
            int accepted = 0;
            for (ActiveSlot a : layout.getSlots()) if (a.active && a.mode == (pair ? 1 : 4)) accepted++;
            result.put(accepted);
        }
        return result;
    }

    static void replay(JSONObject s, String profile, int w, int h) throws Exception {
        Input input = new Input(s.getString("title"), s.getJSONArray(profile));
        MobileDanmuProvider provider = new MobileDanmuProvider(input);
        int font = s.getInt("font"), ceiling = h * s.getInt("area") / 100;
        int lines = LayoutEngine.computeMaxRows(h, 0, h - ceiling, 1, font, 14);
        long duration = LayoutEngine.computeScrollDurationMs(false,
                (float) LayoutEngine.MOBILE_BASE_SCROLL_MS / s.getInt("travel"));
        check(duration == s.getInt("travel"), "travel");
        JSONArray boundary = admission(s, profile, w, h, h - ceiling, duration, input.firstSize);
        Set<String> cold = new HashSet<>();
        for (String pass : new String[]{"cold", "hot"}) {
            int calls = input.calls, reads = input.reads;
            CancellationToken token = new CancellationToken();
            List<Candidate> hits = provider.matchOrSearch(new MatchQuery(input.title, "第4集", 0, 45), token);
            check(hits.size() == 1 && hits.get(0).episodeTitle.equals("第4集"), "exact episode");
            try (DanmuSegmentCache cache = new DanmuSegmentCache(provider, 0)) {
                cache.setCommentLifetimeMs(duration);
                cache.bindSession(hits.get(0).boundEpisodeId);
                cache.onPlaybackTick(0, true);
                check(cache.awaitIdle(5000) && cache.isWindowCached(0), "first window");
                int window = cache.getTotalCachedItemCount();
                check(input.calls - calls == (pass.equals("cold") ? 3 : 0), "first window calls");
                check(input.raw == input.firstSize && input.bridge == window
                        && window == Math.min(input.raw, 1500), "first window budget");
                LayoutEngine layout = new LayoutEngine();
                List<DanmuItem> rows = new ArrayList<>();
                List<ActiveSlot> visible = new ArrayList<>();
                Set<String> seen = new HashSet<>();
                int first = -1, peak = 0, empty = 0;
                JSONArray seeks = new JSONArray();
                List<Integer> samples = new ArrayList<>();
                for (Object t : s.getJSONArray("pts")) if ((int) t < 30000) samples.add((int) t);
                int count = samples.size();
                for (Object t : s.getJSONArray("seeks")) samples.add((int) t);
                for (int i = 0; i < samples.size(); i++) {
                    int t = samples.get(i);
                    boolean seek = i >= count;
                    if (seek) {
                        layout.reset();
                        cache.onSeekInitiated();
                        cache.onSeekSettled(t);
                        check(cache.awaitIdle(5000), "seek settled");
                    }
                    cache.onPlaybackTick(t, true);
                    if (t == 18000) check(cache.awaitIdle(5000) && cache.isWindowCached(1)
                            && input.calls == 4 && input.reads == 3, "prefetch");
                    cache.fillVisibleWindowSnapshot(t, rows);
                    layout.step(t, rows, w, h, font, 0, h - ceiling, 1, 14, 120, duration,
                            true, true, true, text -> 120f);
                    visible.clear();
                    for (ActiveSlot a : layout.getSlots()) {
                        if (!a.active || a.x >= w || a.x + a.widthPx <= 0) continue;
                        JSONObject source = input.source.get(a.text);
                        check(a.startMs == source.getInt("ms") && a.rgbColor == source.getInt("color")
                                && a.mode == source.getInt("mode"), "item mismatch");
                        check(a.startMs <= t && a.y > 0 && a.y + 5 <= ceiling, "time or subtitle");
                        for (ActiveSlot b : visible) if (a.lane == b.lane)
                            check(Math.max(a.x - b.x - b.widthPx, b.x - a.x - a.widthPx) >= 23.99, "gap");
                        visible.add(a);
                        if (!seek) seen.add(a.text);
                    }
                    if (seek) {
                        boolean tail = visible.stream().anyMatch(a -> a.startMs == 29980);
                        check(rows.stream().anyMatch(r -> r.timeMs == 29980) == (t == 31000), "tail candidate");
                        if (t == 31000 && !profile.equals("regular")) check(tail, "sparse tail admission");
                        seeks.put(new JSONArray().put(t).put(rows.size()).put(visible.size()).put(tail));
                    } else {
                        if (first < 0 && !visible.isEmpty()) first = t;
                        if (visible.isEmpty()) empty += 20;
                        peak = Math.max(peak, visible.size());
                    }
                }
                check(first == 200 && empty == 200 && input.calls == 4 && input.reads == 3, "timing/reads");
                check(cache.getTotalCachedItemCount() == window + input.source.size() - input.firstSize,
                        "second window");
                if (pass.equals("cold")) cold.addAll(seen);
                else check(cold.equals(seen), "cold vs hot IDs");
                System.out.println(new JSONObject().put("width", w).put("profile", profile).put("pass", pass)
                        .put("calls", input.calls - calls).put("reads", input.reads - reads).put("raw30", input.raw)
                        .put("bridge", input.bridge).put("window", window).put("lines", lines).put("first", first).put("unique", seen.size())
                        .put("peak", peak).put("empty", empty).put("seeks", seeks)
                        .put(profile.equals("regular") ? "pinAfter9or10" : "pair", boundary)
                        .put("endPin", seen.contains(s.getJSONArray(profile).getJSONObject(input.raw - 1)
                                .getString("text"))));
            }
        }
    }

    public static void main(String[] args) throws Exception {
        JSONObject s = new JSONObject(new String(Files.readAllBytes(Paths.get(args[0])), "UTF-8"));
        for (String profile : new String[]{"regular", "burst", "dense"}) {
            for (Object view : s.getJSONArray("views")) {
                JSONArray v = (JSONArray) view;
                replay(s, profile, v.getInt(0), v.getInt(1));
            }
        }
    }
}
