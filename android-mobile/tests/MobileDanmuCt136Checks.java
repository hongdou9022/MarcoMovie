package com.cloud.movie;

import com.cloud.movie.DanmuProvider.BlockFilter;
import com.cloud.movie.DanmuProvider.CancellationToken;
import com.cloud.movie.DanmuProvider.Candidate;
import com.cloud.movie.DanmuProvider.DanmuItem;
import com.cloud.movie.DanmuProvider.EpisodeSession;
import com.cloud.movie.DanmuProvider.MatchQuery;
import com.cloud.movie.DanmuSegmentCache.ActiveSlot;
import com.cloud.movie.DanmuSegmentCache.LayoutEngine;
import com.cloud.movie.DanmuSegmentCache.SmoothClock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** Offline replay of anonymous mobile samples. No comment text, account, URLs or media. */
public final class MobileDanmuCt136Checks implements MobileDanmuProvider.Engine {
    private static final BlockFilter FILTER = BlockFilter.compile(Arrays.asList("blocked"));
    private final JSONObject show;
    private final JSONArray episodes;
    private int reads;
    private int earlyRows;

    private MobileDanmuCt136Checks(JSONObject show) {
        this.show = show;
        episodes = show.getJSONArray("episodes");
    }

    @Override
    public boolean supportsWindow(String url) {
        return true;
    }

    @Override
    public JSONObject call(String method, JSONObject args, long timeout, CancellationToken token) {
        JSONObject result = new JSONObject().put("success", true);
        String title = show.getString("title");
        switch (method) {
            case "search":
                if (!title.equals(args.getString("keyword")) || args.optBoolean("ctSupplement"))
                    throw new AssertionError("Unexpected search");
                return result.put(
                        "animes",
                        new JSONArray()
                                .put(
                                        new JSONObject()
                                                .put("source", show.getString("source"))
                                                .put("animeId", 1)
                                                .put("animeTitle", title)
                                                .put("year", 2026)));
            case "detail":
                JSONArray labels = new JSONArray();
                for (int i = episodes.length() - 1; i >= 0; i--)
                    labels.put(
                            new JSONObject()
                                    .put(
                                            "episodeTitle",
                                            episodes.getJSONObject(i).getString("label"))
                                    .put("url", Integer.toString(i)));
                return result.put(
                        "bangumi",
                        new JSONObject().put("animeTitle", title).put("episodes", labels));
            case "window":
                reads++;
                int start = args.getInt("startMs");
                JSONObject episode = episodes.getJSONObject(args.getInt("url"));
                for (Object part : episode.getJSONArray("samples")) {
                    JSONObject sample = (JSONObject) part;
                    if (sample.getInt("minute") * 60000 != start) continue;
                    JSONArray comments = new JSONArray();
                    for (Object item : sample.getJSONArray("rows")) {
                        // [offset within minute in ms, estimated width in px, block word hit].
                        // All rows in this capture were rolling. Send the engine's mode 0.
                        JSONArray row = (JSONArray) item;
                        String text =
                                (row.getInt(2) == 1 ? "blocked:" : "visible:") + row.getInt(1);
                        comments.put(
                                new JSONObject()
                                        .put("time", (start + row.getInt(0)) / 1000.0)
                                        .put("mode", 0)
                                        .put("text", text));
                    }
                    return result.put("rangeStartMs", start)
                            .put("rangeEndMs", start + 60000)
                            .put("comments", comments);
                }
                throw new AssertionError("Unexpected segment at " + start);
            default:
                throw new AssertionError(method);
        }
    }

    private static final long DURATION = LayoutEngine.computeScrollDurationMs(false, 1.5f);

    private String render(
            DanmuSegmentCache cache,
            int start,
            int width,
            int height,
            BlockFilter filter,
            Map<String, Long> timestamps,
            int hz,
            float rate) {
        cache.setBlockFilter(filter);
        LayoutEngine layout = new LayoutEngine();
        SmoothClock clock = new SmoothClock();
        clock.setPlaySpeed(rate, start, true, 0);
        List<DanmuItem> frame = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int[] visible = new int[2];
        int first = -1, early = 0;
        long maxLead = 0;
        for (int i = 0; ; i++) {
            long wall = Math.round(i * 1000d / hz);
            int ms = Math.round(wall * rate);
            if (ms >= 60000) break;
            long now = clock.sample(start + ms, true, wall);
            cache.fillVisibleWindowSnapshot(now, frame);
            layout.step(
                    now,
                    frame,
                    width,
                    height,
                    24,
                    0,
                    88,
                    1,
                    14,
                    120,
                    DURATION,
                    true,
                    true,
                    true,
                    text -> Float.parseFloat(text.substring(text.indexOf(':') + 1)));
            for (ActiveSlot slot : layout.getSlots()) {
                if (!slot.active
                        || slot.x >= width
                        || slot.x + slot.widthPx <= 0
                        || slot.y <= 0
                        || slot.y > height
                        || !seen.add(slot.id)) continue;
                if ((!filter.isEmpty() && slot.text.startsWith("blocked:"))
                        || slot.startMs > now
                        || slot.y > height - 88)
                    throw new AssertionError("Unexpected visible slot");
                // A queued row can have a later layout start than its source timestamp.
                long lead = timestamps.get(slot.id) - (start + ms);
                if (lead > 0) {
                    early++;
                    maxLead = Math.max(maxLead, lead);
                }
                if (first < 0) first = ms;
                visible[ms / 30000]++;
            }
        }
        if (visible[0] == 0 || visible[1] == 0) throw new AssertionError("Missing half-minute");
        earlyRows += early;
        String counts = visible[0] + "/" + visible[1] + "@" + first;
        return hz == 25
                ? counts
                : counts + "[early=" + early + "/" + seen.size() + ",maxLeadMs=" + maxLead + "]";
    }

    private void replay() throws Exception {
        MobileDanmuProvider provider = new MobileDanmuProvider(this);
        CancellationToken token = new CancellationToken();
        for (Object entry : episodes) {
            JSONObject episode = (JSONObject) entry;
            MatchQuery query =
                    new MatchQuery(show.getString("title"), episode.getString("query"), 0, 0);
            List<Candidate> hits = provider.match(query, 2026, false, token);
            if (hits.size() != 1 || !hits.get(0).episodeTitle.equals(episode.getString("label")))
                throw new AssertionError(query.episodeTitle);
            Candidate candidate = hits.get(0);
            EpisodeSession session = provider.openSession(candidate.boundEpisodeId, token);
            for (Object part : episode.getJSONArray("samples")) {
                JSONObject sample = (JSONObject) part;
                int start = sample.getInt("minute") * 60000, before = reads;
                StringBuilder counts = new StringBuilder();
                Map<String, Long> timestamps = new HashMap<>();
                try (DanmuSegmentCache cache = new DanmuSegmentCache(provider)) {
                    cache.setCommentLifetimeMs(DURATION);
                    cache.bindSession(candidate.boundEpisodeId);
                    // Load just this minute before measuring, with no unrelated lookahead.
                    for (int half = 0; half < 2; half++) {
                        int at = start + half * 30000;
                        cache.onPlaybackTick(at, false);
                        if (!cache.awaitIdle(3000) || !cache.isWindowCached(at / 30000))
                            throw new AssertionError("Missing window at " + at);
                        List<DanmuItem> rows = provider.fetchWindow(session, at / 30000, token);
                        for (DanmuItem row : rows) timestamps.put(row.id, row.timeMs);
                        int kept =
                                DanmuSegmentCache.enabledCount(
                                        rows, 0, rows.size(), FILTER, true, true, true);
                        int expected = 0, allowed = 0;
                        for (Object item : sample.getJSONArray("rows")) {
                            JSONArray row = (JSONArray) item;
                            if (row.getInt(0) / 30000 != half) continue;
                            if (rows.get(expected++).timeMs != start + row.getInt(0))
                                throw new AssertionError("Timeline changed at " + at);
                            if (row.getInt(2) == 0) allowed++;
                        }
                        if (rows.size() != expected || kept != allowed)
                            throw new AssertionError("Unexpected filter result at " + at);
                        counts.append(" ")
                                .append(rows.size())
                                .append("/")
                                .append(kept)
                                .append("@")
                                .append(rows.get(0).timeMs);
                    }
                    if (reads != before + 1
                            || cache.getTotalCachedItemCount()
                                    != sample.getJSONArray("rows").length())
                        throw new AssertionError("Expected one complete minute at " + start);
                    System.out.println(
                            "CT136 "
                                    + candidate.sourceOrigin
                                    + " "
                                    + query.episodeTitle
                                    + " "
                                    + start
                                    + counts
                                    + " phone="
                                    + render(
                                            cache,
                                            start,
                                            720,
                                            405,
                                            BlockFilter.EMPTY,
                                            timestamps,
                                            25,
                                            1f)
                                    + " tablet="
                                    + render(
                                            cache,
                                            start,
                                            1536,
                                            960,
                                            BlockFilter.EMPTY,
                                            timestamps,
                                            25,
                                            1f)
                                    + " filteredPhone="
                                    + render(cache, start, 720, 405, FILTER, timestamps, 25, 1f)
                                    + " filteredTablet="
                                    + render(cache, start, 1536, 960, FILTER, timestamps, 25, 1f));
                    for (float rate : new float[] {1f, 1.5f}) {
                        System.out.println(
                                "CT136-clock "
                                        + query.episodeTitle
                                        + " "
                                        + start
                                        + " "
                                        + rate
                                        + "x"
                                        + " phone="
                                        + render(
                                                cache,
                                                start,
                                                720,
                                                405,
                                                FILTER,
                                                timestamps,
                                                60,
                                                rate)
                                        + " tablet="
                                        + render(
                                                cache,
                                                start,
                                                1536,
                                                960,
                                                FILTER,
                                                timestamps,
                                                60,
                                                rate));
                    }
                }
            }
        }
    }

    public static void main(String[] args) throws Exception {
        String json = new String(Files.readAllBytes(Paths.get(args[0])), StandardCharsets.UTF_8);
        int early = 0;
        for (Object show : new JSONArray(json)) {
            MobileDanmuCt136Checks checks = new MobileDanmuCt136Checks((JSONObject) show);
            checks.replay();
            early += checks.earlyRows;
        }
        if (early != 0)
            throw new AssertionError("Comments visible before their source timestamps: " + early);
    }
}
