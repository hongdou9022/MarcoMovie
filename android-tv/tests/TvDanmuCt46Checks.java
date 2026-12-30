// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import com.cloud.movie.tv.DanmuProvider.CancellationToken;
import com.cloud.movie.tv.DanmuProvider.CancelledException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/** Generated comments only; the public title is a scenario label, never a captured payload. */
public final class TvDanmuCt46Checks {
    private static final String URL = "https://v.qq.com/x/page/v0123456789.html";
    private static final boolean BASELINE = Boolean.getBoolean("ct46.baseline");
    private static int assertions;

    private static void check(boolean condition, String detail) {
        assertions++;
        if (!condition) throw new AssertionError(detail);
    }

    private static long deadline() {
        return System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    }

    private static JSONObject comment(long at) throws Exception {
        int position = (int) (Math.max(0, at) / 10 % 4);
        Object style = new JSONObject().put("position", position).put("color", 255);
        if (position == 2)
            style =
                    new JSONObject()
                            .put("position", 2)
                            .put("gradient_colors", new JSONArray().put("#ff0000"))
                            .toString();
        if (position == 0) style = "broken optional style";
        return new JSONObject()
                .put("time_offset", at)
                .put("content", " ct46-row-" + at + " ")
                .put("content_style", style);
    }

    private static JSONArray rows(int count, long from, int step, String order) throws Exception {
        List<JSONObject> generated = new ArrayList<>();
        for (int i = 0; i < count; i++) generated.add(comment(from + (long) i * step));
        if ("reverse".equals(order)) Collections.reverse(generated);
        if ("shuffled".equals(order)) Collections.shuffle(generated, new Random(46));
        JSONArray rows = new JSONArray();
        for (JSONObject row : generated) rows.put(row);
        return rows;
    }

    private static final class Fixture {
        final TvDanmuTencent provider;
        final String manifest;
        final String[] bodies;
        int requests, inputRows;
        long bytes;
        boolean cancelNext;

        Fixture(JSONArray... segments) throws Exception {
            JSONObject index = new JSONObject();
            bodies = new String[segments.length];
            for (int i = 0; i < segments.length; i++) {
                int span = 30000 / segments.length;
                index.put(
                        Integer.toString(i),
                        new JSONObject()
                                .put("segment_start", i * span)
                                .put("segment_end", (i + 1) * span)
                                .put("segment_name", "part" + i));
                bodies[i] = new JSONObject().put("barrage_list", segments[i]).toString();
                check(
                        bodies[i].getBytes(StandardCharsets.UTF_8).length < 4 * 1024 * 1024,
                        "Fixture observes the existing four MiB transport cap");
                inputRows += segments[i].length();
            }
            manifest = new JSONObject().put("segment_index", index).toString();
            provider =
                    new TvDanmuTencent(
                            (url, timeout, token) -> {
                                requests++;
                                String body;
                                if (url.contains("/base/")) body = manifest;
                                else
                                    body =
                                            bodies[
                                                    Integer.parseInt(
                                                            url.substring(
                                                                    url.lastIndexOf("part") + 4))];
                                bytes += body.getBytes(StandardCharsets.UTF_8).length;
                                if (cancelNext && !url.contains("/base/")) {
                                    cancelNext = false;
                                    token.cancel();
                                }
                                return body;
                            });
        }

        JSONArray read(CancellationToken token) throws Exception {
            return provider.window(URL, 0, 30000, deadline(), token).getJSONArray("comments");
        }
    }

    private static void dense(String order, int nativeSegments) throws Exception {
        Fixture fixture =
                nativeSegments == 1
                        ? new Fixture(rows(3000, 0, 10, order))
                        : new Fixture(rows(3000, 0, 5, order), rows(3000, 15000, 5, order));
        long began = System.nanoTime();
        JSONArray output = fixture.read(new CancellationToken());
        long runtimeUs = TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - began);
        check(output.length() == 2400, "Dense bridge output remains bounded at 2400");
        long min = Long.MAX_VALUE, max = -1, previous = -1;
        boolean[] seconds = new boolean[30];
        for (int i = 0; i < output.length(); i++) {
            JSONObject row = output.getJSONObject(i);
            long at = Math.round(row.getDouble("time") * 1000);
            min = Math.min(min, at);
            max = Math.max(max, at);
            check(at >= 0 && at < 30000, "Only the half-open requested window is returned");
            if (!BASELINE) check(at >= previous, "Final sample is chronological");
            previous = at;
            seconds[(int) at / 1000] = true;
            int pos = (int) (at / 10 % 4);
            check(
                    row.getInt("mode") == (pos == 2 ? 2 : pos == 3 ? 1 : 0),
                    "Mode survives sampling");
            check(
                    row.getString("color")
                            .equals(pos == 2 ? "#FF0000" : pos == 0 ? "#FFFFFF" : "#0000FF"),
                    "String, numeric and optional broken styling retain existing semantics");
            check(
                    row.getString("text").equals("ct46-row-" + at),
                    "Whitespace normalization survives");
        }
        int buckets = 0;
        for (boolean present : seconds) if (present) buckets++;
        if (!BASELINE) {
            check(
                    min == 0 && max == (nativeSegments == 1 ? 29990 : 29995),
                    "Protect temporal extrema");
            check(
                    buckets == 30,
                    "The dense controlled fixture covers every second, across native segments");
        }
        int cold = fixture.requests;
        JSONArray replay = fixture.read(new CancellationToken());
        check(fixture.requests == cold, "Hot native bodies require no additional fetches");
        check(
                output.toString().equals(replay.toString()),
                "Same source order gives a deterministic replay");
        System.out.println(
                "CT46 TV synthetic=嫁金钗-E01-0..30s order="
                        + order
                        + " nativeSegments="
                        + nativeSegments
                        + " baseline="
                        + BASELINE
                        + " phase=fetch source=memory calls="
                        + cold
                        + " bytes="
                        + fixture.bytes
                        + " rawRows="
                        + fixture.inputRows
                        + " hotExtraCalls="
                        + (fixture.requests - cold));
        System.out.println(
                "CT46 TV phase=parse retained="
                        + output.length()
                        + " firstMs="
                        + min
                        + " lastMs="
                        + max
                        + " coveredSecondBuckets="
                        + buckets
                        + " runtimeUs="
                        + runtimeUs
                        + " draw=not-run");
    }

    private static void edgesAndCancellation() throws Exception {
        JSONArray source =
                new JSONArray()
                        .put(comment(-1))
                        .put(comment(0))
                        .put(comment(29999))
                        .put(comment(30000))
                        .put(new JSONObject().put("time_offset", 12).put("content", " "))
                        .put(new JSONObject().put("time_offset", 13).put("content", 12))
                        .put(JSONObject.NULL);
        Fixture edge = new Fixture(source);
        JSONArray output = edge.read(new CancellationToken());
        check(
                output.length() == 2
                        && output.getJSONObject(0).getDouble("time") == 0
                        && output.getJSONObject(1).getDouble("time") == 29.999,
                "Boundary and malformed rows");
        Fixture cancelled = new Fixture(rows(3000, 0, 10, "ordered"));
        cancelled.cancelNext = true;
        try {
            cancelled.read(new CancellationToken());
            throw new AssertionError("Cancelled transport reply was used");
        } catch (CancelledException expected) {
            check(
                    cancelled.requests == 2,
                    "Cancel after native-body delivery exits without a bridge reply");
        }
        check(
                cancelled.read(new CancellationToken()).length() == 2400 && cancelled.requests == 3,
                "Cancelled native body is retried and does not poison the manifest cache");
        CancellationToken hot = new CancellationToken();
        hot.cancel();
        try {
            cancelled.read(hot);
            throw new AssertionError("Cancelled hot call was used");
        } catch (CancelledException expected) {
            check(cancelled.requests == 3, "Hot cache still checks the caller cancellation");
        }
    }

    private static TvDanmuProvider catalog(Fixture f, String episode, List<String> metrics) {
        return new TvDanmuProvider(
                new TvDanmuProvider.Engine() {
                    public boolean supportsWindow(String url) {
                        return URL.equals(url);
                    }

                    public void trace(String message) {
                        metrics.add(message);
                    }

                    public JSONObject call(
                            String method, JSONObject args, long timeout, CancellationToken token)
                            throws java.io.IOException {
                        JSONObject success = new JSONObject().put("success", true);
                        if (method.equals("search"))
                            return success.put(
                                    "animes",
                                    new JSONArray()
                                            .put(
                                                    new JSONObject()
                                                            .put("animeTitle", "嫁金钗")
                                                            .put("source", "tencent")
                                                            .put("animeId", 1)));
                        if (method.equals("detail"))
                            return success.put(
                                    "bangumi",
                                    new JSONObject()
                                            .put(
                                                    "episodes",
                                                    new JSONArray()
                                                            .put(
                                                                    new JSONObject()
                                                                            .put(
                                                                                    "episodeTitle",
                                                                                    "第2集")
                                                                            .put(
                                                                                    "url",
                                                                                    URL + "?other"))
                                                            .put(
                                                                    new JSONObject()
                                                                            .put(
                                                                                    "episodeTitle",
                                                                                    "嫁金钗 "
                                                                                            + episode)
                                                                            .put("url", URL))));
                        check(
                                method.equals("window") && URL.equals(args.getString("url")),
                                "Only the selected episode");
                        try {
                            return f.provider.window(
                                    URL,
                                    args.getLong("startMs"),
                                    args.getLong("endMs"),
                                    deadline(),
                                    token);
                        } catch (InterruptedException e) {
                            throw new AssertionError(e);
                        }
                    }
                });
    }

    // Same 0..30s synthetic timestamps and endpoint styles as the phone/tablet reference.
    private static void replay(int step, boolean descending) throws Exception {
        JSONArray data = new JSONArray();
        for (int i = 0; i < 30000; i += step) {
            int at = descending ? 30000 - step - i : i;
            JSONObject row =
                    new JSONObject().put("time_offset", at).put("content", " 样本" + at + " ");
            if (at == 0)
                row.put(
                        "content_style",
                        new JSONObject().put("position", 2).put("color", "#80123456"));
            if (at == 30000 - step)
                row.put(
                        "content_style",
                        new JSONObject()
                                .put("position", 3)
                                .put("gradient_colors", new JSONArray().put("0x89ABCDEF"))
                                .toString());
            data.put(row);
        }
        Fixture f = new Fixture(data);
        List<String> metrics = new ArrayList<>();
        TvDanmuProvider provider = catalog(f, "01", metrics);
        CancellationToken t = new CancellationToken();
        List<DanmuProvider.Candidate> hits =
                provider.matchOrSearch(new DanmuProvider.MatchQuery("嫁金钗", "第一集", 0, 2890), t);
        check(hits.size() == 1, "One exact episode match");
        DanmuProvider.EpisodeSession session = provider.openSession(hits.get(0).boundEpisodeId, t);
        List<DanmuProvider.DanmuItem> rows = provider.fetchWindow(session, 0, t);
        check(
                rows.size() == 600
                        && provider.fetchWindow(session, 0, t) == rows
                        && f.requests == 2,
                "TV budget, then a hot provider hit");
        DanmuProvider.DanmuItem first = rows.get(0), last = rows.get(rows.size() - 1);
        if (!BASELINE) {
            check(first.timeMs == 0 && first.mode == 5 && first.rgbColor == 0x123456, "Top ARGB");
            check(
                    last.timeMs == 30000 - step && last.mode == 4 && last.rgbColor == 0xabcdef,
                    "Bottom ARGB");
            check(
                    metrics.size() == 2
                            && metrics.get(0)
                                    .matches(
                                            "phase=provider-window cache=miss window=0 nativeValid="
                                                    + data.length()
                                                    + " bridgeRows=2400 parsedRows=2400 count=600 engineNs=[0-9]+ parseNs=[0-9]+")
                            && metrics.get(1)
                                    .equals("phase=provider-window cache=hit window=0 count=600"),
                    "Provider publishes aggregate counts and timings only");
            System.out.println("CT46 TV " + metrics.get(0));
        }
        DanmuSegmentCache.LayoutEngine layout = new DanmuSegmentCache.LayoutEngine();
        java.util.Set<String> seen = new java.util.HashSet<>();
        long firstMediaMs = -1;
        int peak = 0;
        for (int ms = 0; ms < 30000; ms += 20) {
            layout.step(
                    ms,
                    rows,
                    1920,
                    1080,
                    48f,
                    20f,
                    88f,
                    .75f,
                    10,
                    64,
                    DanmuSegmentCache.LayoutEngine.computeScrollDurationMs(true, 1.25f),
                    true,
                    true,
                    true,
                    text -> 240f);
            int active = 0;
            for (DanmuSegmentCache.ActiveSlot slot : layout.getSlots()) {
                if (!slot.active
                        || slot.x >= 1920
                        || slot.x + slot.widthPx <= 0
                        || slot.y <= 0
                        || slot.y > 1080) continue;
                if (firstMediaMs < 0) firstMediaMs = ms;
                seen.add(slot.id);
                active++;
            }
            peak = Math.max(active, peak);
        }
        check(layout.getVisibleAdmissions() == seen.size(), "One continuous layout per fixture");
        if (!BASELINE) check(firstMediaMs == 0, "Time-zero pinned comment enters on first layout");
        System.out.println(
                "CT46 TV phase=layout baseline="
                        + BASELINE
                        + " descending="
                        + descending
                        + " rawValid="
                        + data.length()
                        + " provider="
                        + rows.size()
                        + " firstMs="
                        + first.timeMs
                        + " lastMs="
                        + last.timeMs
                        + " firstMediaMs="
                        + firstMediaMs
                        + " uniqueVisible="
                        + seen.size()
                        + " peakVisible="
                        + peak);
    }

    private static void episodeFour(boolean reverse) throws Exception {
        List<JSONObject> source = new ArrayList<>();
        source.add(
                new JSONObject()
                        .put("time_offset", 200)
                        .put("content", "片头")
                        .put(
                                "content_style",
                                new JSONObject().put("position", 2).put("color", "#FFCC00")));
        for (int i = 0; i < 12000; i++)
            source.add(new JSONObject().put("time_offset", 500 + i % 1500).put("content", "段" + i));
        for (int i = 2; i < 29; i++)
            source.add(new JSONObject().put("time_offset", i * 1000).put("content", "点" + i));
        source.add(
                new JSONObject()
                        .put("time_offset", 29980)
                        .put("content", "片尾")
                        .put("content_style", new JSONObject().put("position", 3)));
        if (reverse) Collections.reverse(source);
        Fixture f = new Fixture(new JSONArray(source));
        List<String> log = new ArrayList<>();
        TvDanmuProvider provider = catalog(f, "04", log);
        CancellationToken token = new CancellationToken();
        DanmuProvider.MatchQuery q = new DanmuProvider.MatchQuery("嫁金钗", "第4集", 0, 3200);
        List<DanmuProvider.Candidate> matched = provider.matchOrSearch(q, token);
        check(matched.size() == 1, "Exact fourth episode");
        String episode = matched.get(0).boundEpisodeId;
        DanmuProvider.EpisodeSession session = provider.openSession(episode, token);
        List<DanmuProvider.DanmuItem> rows = provider.fetchWindow(session, 0, token);
        long seconds = rows.stream().map(r -> r.timeMs / 1000).distinct().count();
        check(rows.size() == 600 && f.requests == 2, "Manifest, one part and TV budget");
        if (!BASELINE) {
            check(
                    log.get(0)
                            .contains(
                                    "nativeValid=12029 bridgeRows=2400 parsedRows=2400 count=600"),
                    "Separate wire and provider limits");
            check(
                    seconds == 30
                            && rows.get(0).timeMs == 200
                            && rows.get(0).rgbColor == 0xffcc00
                            && rows.get(0).mode == 5
                            && rows.get(599).timeMs == 29980
                            && rows.get(599).mode == 4,
                    "No occupied second or endpoint style lost");
        }
        check(
                provider.matchOrSearch(q, token).get(0).boundEpisodeId.equals(episode)
                        && provider.fetchWindow(provider.openSession(episode, token), 0, token)
                                == rows
                        && f.requests == 2,
                "Reopen warm episode");
        try (DanmuSegmentCache cache = new DanmuSegmentCache(provider, 0)) {
            cache.setCommentLifetimeMs(6560);
            cache.bindSession(episode);
            cache.onPlaybackTick(0, true);
            check(cache.awaitIdle(3000) && cache.isWindowCached(0), "Mount first window");
            DanmuSegmentCache.LayoutEngine layout = new DanmuSegmentCache.LayoutEngine();
            List<DanmuProvider.DanmuItem> snapshot = new ArrayList<>();
            java.util.Set<String> shown = new java.util.HashSet<>();
            List<DanmuSegmentCache.ActiveSlot> visible = new ArrayList<>();
            int first = -1, empty = 0, peak = 0;
            for (int at = 0; at < 30000; at += 20) {
                cache.onPlaybackTick(at, true);
                cache.fillVisibleWindowSnapshot(at, snapshot);
                layout.step(
                        at,
                        snapshot,
                        1920,
                        1080,
                        48,
                        20,
                        104,
                        .75f,
                        10,
                        64,
                        6560,
                        true,
                        true,
                        true,
                        text -> 240);
                visible.clear();
                for (DanmuSegmentCache.ActiveSlot s : layout.getSlots()) {
                    if (!s.active || s.x >= 1920 || s.x + s.widthPx <= 0) continue;
                    if (first < 0) first = at;
                    for (DanmuSegmentCache.ActiveSlot other : visible)
                        if (s.lane == other.lane)
                            check(
                                    Math.abs(other.x - s.x) >= 263.99,
                                    "TV clearance even when sharing a lane");
                    check(s.y + 11 < 976 && s.startMs <= at, "TV subtitle and time constraints");
                    shown.add(s.id);
                    visible.add(s);
                }
                if (visible.isEmpty()) empty += 20;
                peak = Math.max(peak, visible.size());
            }
            System.out.printf(
                    "CT69 TV reverse=%s seconds=%d first=%d unique=%d peak=%d emptyMs=%d%n",
                    reverse, seconds, first, shown.size(), peak, empty);
            if (!BASELINE)
                check(first == 200 && empty == 200 && shown.size() >= 40, "Continuous sparse tail");
            check(cache.awaitIdle(3000) && cache.isWindowCached(1), "Prefetched empty next window");
            int beforeSeek = log.size();
            for (int at : new int[] {20000, 5000, 35000, 5000}) {
                cache.onSeekInitiated();
                cache.onSeekSettled(at);
                check(
                        cache.awaitIdle(3000) && f.requests == 2 && log.size() == beforeSeek,
                        "Hot seek");
                if (!BASELINE && at == 5000)
                    check(
                            cache.visibleWindowSnapshot(at).stream().anyMatch(r -> r.timeMs == at),
                            "TV seek target");
            }
        }
    }

    public static void main(String[] ignored) throws Exception {
        episodeFour(false);
        episodeFour(true);
        replay(10, false);
        replay(1, false);
        replay(1, true);
        for (String order : new String[] {"ordered", "reverse", "shuffled"}) {
            dense(order, 1);
            dense(order, 2);
        }
        edgesAndCancellation();
        System.out.println(
                "ALL CT46 TV CHECKS PASSED ("
                        + assertions
                        + " assertions, baseline="
                        + BASELINE
                        + ")");
    }
}
