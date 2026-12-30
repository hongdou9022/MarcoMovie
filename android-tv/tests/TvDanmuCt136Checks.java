// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import android.graphics.Canvas;
import android.os.SystemClock;
import com.cloud.movie.tv.DanmuProvider.CancellationToken;
import com.cloud.movie.tv.DanmuProvider.Candidate;
import com.cloud.movie.tv.DanmuProvider.MatchQuery;
import com.cloud.movie.tv.DanmuSegmentCache.ActiveSlot;
import com.cloud.movie.tv.DanmuSettingsPanel.DanmuConfig;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** Offline TV replay. Synthetic page IDs and row numbers stand in for URLs and comment text. */
public final class TvDanmuCt136Checks implements TvDanmuProvider.Engine, DanmakuView.Clock {
    private static boolean baseline;
    private static final String SHOW = "后会友期", DRAMA = "嫁金钗";
    private static final List<String> EPISODES =
            Arrays.asList("20261022第1期", "20261022第2期", "20261029第3期上", "20261029第3期下", "第1集");
    private static final String[] TITLES = {
        "2026-10-22 第1期：再见朋友！出发前采", "2026-10-22 第2期：朋友再见！尴尬",
        "2026-10-29 第3期上：话需讲清楚", "2026-10-29 第3期下：这一刻我等了好久"
    };
    private final TvDanmuRuntime.Catalog catalog = new TvDanmuRuntime.Catalog();
    private final TvDanmuProvider provider = new TvDanmuProvider(this);
    private final CancellationToken token = new CancellationToken();
    private final List<Integer> requests = new ArrayList<>();
    private final JSONArray comments = new JSONArray();
    private int now, minute, episode;

    public int position() {
        return now;
    }

    public boolean playing() {
        return true;
    }

    public boolean supportsWindow(String url) {
        return TvDanmuRuntime.supportsWindow(url);
    }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    private static String page(int index) {
        // Like TvDanmuRuntimeChecks.group(), use a fixture ID accepted by Catalog
        // for every origin. Only the in-memory window method receives this ID.
        return "https://v.qq.com/x/cover/fixture/v012345678" + index + ".html";
    }

    private static JSONObject show(String name, String origin, int start, String... titles) {
        JSONArray rows = new JSONArray();
        for (int i = 0; i < titles.length; i++) {
            rows.put(
                    new JSONObject()
                            .put("episodeTitle", "【" + origin + "】 " + titles[i])
                            .put("url", page(start + i)));
        }
        return new JSONObject()
                .put("animeTitle", name)
                .put("startDate", "2026")
                .put("source", origin)
                .put("__episodes", rows);
    }

    public JSONObject call(String method, JSONObject args, long timeout, CancellationToken t)
            throws IOException {
        JSONObject reply = new JSONObject().put("success", true);
        if ("detail".equals(method)) return catalog.detail(args.getLong("animeId"));
        if ("search".equals(method)) {
            JSONArray shows = new JSONArray();
            if (!args.optBoolean("ctSupplement")) {
                if (SHOW.equals(args.getString("keyword"))) {
                    shows.put(show(SHOW + " 沉浸版", "imgo", 5, "2026-10-30 沉浸版上", "2026-10-30 沉浸版下"));
                    shows.put(show(SHOW, "imgo", 0, TITLES));
                } else shows.put(show(DRAMA, "youku", 4, "嫁金钗 01"));
            }
            return catalog.store(reply.put("animes", shows));
        }
        check(
                "window".equals(method) && page(episode).equals(args.getString("url")),
                "wrong episode page");
        int start = args.getInt("startMs");
        requests.add(start);
        // Leave adjacent minutes empty to isolate the captured minute on a cold seek.
        if (start != minute) return reply.put("comments", new JSONArray());
        return reply.put("rangeStartMs", minute)
                .put("rangeEndMs", minute + 60000)
                .put("comments", comments);
    }

    private List<Candidate> match(String label) throws IOException {
        return provider.match(
                new MatchQuery("第1集".equals(label) ? DRAMA : SHOW, label, 0, 0),
                2026,
                false,
                token);
    }

    private void resumeAtSamePosition() {
        // The upper half has a row at 434 ms. Pause at zero while hidden or switch
        // between two episodes at zero. The old wall clock must not reveal it early.
        for (String action : Arrays.asList("hidden", "disabled", "switch")) {
            try (DanmakuView view = new DanmakuView(null, this)) {
                view.layout(0, 0, 1920, 1080);
                view.dispatchAttachedToWindow();
                DanmuConfig.Builder cfg = DanmuConfig.defaults(true).toBuilder();
                cfg.enabled = true;
                view.applyConfig(cfg.build());
                now = 0;
                view.setLegacyItems(
                        Collections.singletonList(
                                new DanmuProvider.DanmuItem("old", 434, 1, 0xffffff, "old")));
                view.draw(new Canvas());
                if ("hidden".equals(action)) {
                    cfg.showScroll = cfg.showTop = cfg.showBottom = false;
                    view.applyConfig(cfg.build());
                } else if ("disabled".equals(action)) view.enabled(false);
                else view.clearAll();
                SystemClock.advanceUptimeMs(2000);
                if ("switch".equals(action))
                    view.setLegacyItems(
                            Collections.singletonList(
                                    new DanmuProvider.DanmuItem("new", 434, 1, 0xffffff, "new")));
                cfg.showScroll = cfg.showTop = cfg.showBottom = true;
                view.applyConfig(cfg.build());
                view.draw(new Canvas());
                int early = view.getFrameItemsForTest().size();
                System.out.println("CT136 " + action + " at 0 ms early=" + early);
                if (!baseline) check(early == 0, action + " leaked wall time at 0 ms");
                now = 450;
                view.draw(new Canvas());
                check(
                        view.snapshotActiveTexts()
                                .equals(
                                        Collections.singletonList(
                                                "switch".equals(action) ? "new" : "old")),
                        action + " lost the current item");
            }
        }
    }

    private void freezeAndJitter() {
        try (DanmakuView view = new DanmakuView(null, this)) {
            view.layout(0, 0, 1920, 1080);
            view.dispatchAttachedToWindow();
            DanmuConfig.Builder cfg = DanmuConfig.defaults(true).toBuilder();
            cfg.enabled = true;
            view.applyConfig(cfg.build());
            view.setLegacyItems(
                    Arrays.asList(
                            new DanmuProvider.DanmuItem("a", 10450, 1, 0xffffff, "a"),
                            new DanmuProvider.DanmuItem("b", 10600, 1, 0xffffff, "b")));
            Canvas canvas = new Canvas();
            now = 10000;
            view.draw(canvas);
            int entries = 0;
            boolean visible = false, premature = false, moved = false;
            float x = -1;
            // Freeze at 10 s, toggle boost after the 500 ms horizon, dip by 1 ms,
            // return to the original tick and finally catch up to the drawn position.
            int[] ticks = {10000, 10000, 10000, 9999, 10000, 10500};
            int[] elapsed = {500, 1500, 250, 250, 250, 250};
            for (int step = 0; step < ticks.length; step++) {
                SystemClock.advanceUptimeMs(elapsed[step]);
                now = ticks[step];
                if (step == 1) view.setPlaySpeed(2f);
                view.draw(canvas);
                boolean active = false;
                for (ActiveSlot slot : view.layoutEngine.getSlots()) {
                    if (!slot.active || slot.x >= 1920) continue;
                    if ("b".equals(slot.id)) premature = true;
                    if ("a".equals(slot.id)) {
                        active = true;
                        if (step == 0) x = slot.x;
                        if (slot.x != x) moved = true;
                    }
                }
                if (active && !visible) entries++;
                visible = active;
            }
            System.out.println(
                    "CT136 frozen entries=" + entries + " moved=" + moved + " future=" + premature);
            if (!baseline)
                check(
                        x >= 0
                                && visible
                                && entries == 1
                                && !moved
                                && !premature
                                && view.layoutEngine.getVisibleAdmissions() == 1,
                        "freeze, speed change and jitter");
            view.onSeekInitiated();
            now = 10400;
            view.onSeekSettled(now);
            view.draw(canvas);
            check(view.snapshotActiveTexts().isEmpty(), "explicit 100 ms rewind is not jitter");
            now = 10480;
            view.draw(canvas);
            check(
                    view.snapshotActiveTexts().equals(Collections.singletonList("a")),
                    "replay after real seek");
        }
    }

    private void seekAndRestore(DanmakuView view, DanmuSegmentCache cache, DanmuConfig.Builder cfg)
            throws InterruptedException {
        int before = requests.size();
        DanmuProvider.EpisodeSession mounted = cache.getCurrentSession();
        cfg.showScroll = cfg.showTop = cfg.showBottom = false;
        view.applyConfig(cfg.build());
        now = minute + 139000;
        view.onSeekInitiated();
        view.onSeekSettled(now);
        view.draw(new Canvas());
        check(
                cache.awaitIdle(3000)
                        && requests.size() == before
                        && view.snapshotActiveTexts().isEmpty(),
                "hidden cold seek must not fetch or draw");
        now = minute + 19000;
        cfg.showScroll = true;
        view.applyConfig(cfg.build());
        view.draw(new Canvas());
        check(
                cache.isCurrentWindow(minute / 30000) && !view.snapshotActiveTexts().isEmpty(),
                "resume at 19s");
        now = minute + 37000;
        view.onSeekInitiated();
        view.onSeekSettled(now);
        check(cache.awaitIdle(3000), "seek settled");
        view.draw(new Canvas());
        check(
                cache.isCurrentWindow(minute / 30000 + 1)
                        && !view.snapshotActiveTexts().isEmpty()
                        && cache.getCurrentSession() == mounted
                        && requests.size() == before,
                "warm seek to 37s");
    }

    private void replay(JSONObject sample, boolean classic, float speed) throws Exception {
        String label = sample.getString("label");
        minute = now = sample.getInt("minuteMs");
        episode = EPISODES.indexOf(label);
        List<Candidate> matches = match(label);
        check(episode >= 0 && matches.size() == 1, "exact match " + label);
        Candidate picked = matches.get(0);
        check(
                (episode == 4 ? "builtin:youku" : "builtin:imgo").equals(picked.sourceOrigin),
                "wrong origin");
        JSONArray rows = sample.getJSONArray("rows");
        int[] valid = {
            sample.getJSONArray("valid").getInt(0), sample.getJSONArray("valid").getInt(1)
        };
        int[] visible = new int[2];
        int first = -1, maxWait = 0, peak = 0, early = 0, lead = 0;
        boolean[] seen = new boolean[rows.length()];
        boolean measured = rows.getJSONArray(0).length() == 3;
        try (DanmakuView view = new DanmakuView(null, this);
                DanmuSegmentCache cache = new DanmuSegmentCache(provider)) {
            view.layout(0, 0, 1920, 1080);
            view.dispatchAttachedToWindow();
            view.getResources().getDisplayMetrics().density = 1.75f;
            view.getResources().getDisplayMetrics().scaledDensity = 1.75f;
            DanmuConfig.Builder cfg = DanmuConfig.defaults(true).toBuilder();
            cfg.enabled = true;
            view.applyConfig(
                    classic ? DanmuSettingsPanel.classicDisplay(cfg.build()) : cfg.build());
            view.setPlaySpeed(speed);
            view.paint.widths = new HashMap<>();
            // [minute-relative ms, half-em units] or CT-123 [ms, default px, classic px].
            // Every captured row is scrolling. Keep source order through the provider's sort.
            for (int i = 0; i < rows.length(); i++) {
                JSONArray row = rows.getJSONArray(i);
                String id = Integer.toString(i);
                float width =
                        measured
                                ? row.getInt(classic ? 2 : 1)
                                : row.getInt(1) * view.textSize * 1.75f / 2;
                view.paint.widths.put(id, width);
                comments.put(
                        new JSONObject()
                                .put("time", (minute + row.getInt(0)) / 1000d)
                                .put("mode", 0)
                                .put("text", id));
            }
            view.attachSegmentCache(cache);
            cache.bindSession(picked.boundEpisodeId);
            cache.onPlaybackTick(now, true);
            check(
                    cache.awaitIdle(3000) && cache.currentWindowCount() == valid[0],
                    "first window " + label);
            int previous = 0, w = minute / 30000;
            Canvas canvas = new Canvas();
            for (int frame = 0; ; frame++) {
                int wall = (int) Math.round(frame * 1000d / 60);
                int at = Math.round(wall * speed);
                if (at >= 60000) break;
                now = minute + at;
                SystemClock.advanceUptimeMs(wall - previous);
                previous = wall;
                view.draw(canvas);
                if (at < 18000) check(!cache.isWindowCached(w + 1), "premature lookahead");
                if (at == 18000)
                    check(cache.awaitIdle(3000) && cache.isWindowCached(w + 1), "18s prefetch");
                if (at == 30000)
                    check(cache.currentWindowCount() == valid[1], "second window " + label);
                int count = 0;
                for (ActiveSlot slot : view.layoutEngine.getSlots()) {
                    if (!slot.active
                            || slot.x >= 1920
                            || slot.x + slot.widthPx <= 0
                            || slot.y <= 0
                            || slot.y >= 1080) continue;
                    count++;
                    int id = Integer.parseInt(slot.text);
                    if (seen[id]) continue;
                    seen[id] = true;
                    int stamp = rows.getJSONArray(id).getInt(0);
                    int wait = at - stamp;
                    if (wait < 0) {
                        early++;
                        lead = Math.max(lead, -wait);
                    }
                    // The 600 ms backlog budget is in media time, plus one 60 Hz frame at up to
                    // 1.5x.
                    check(
                            wait <= 626,
                            "first visible outside clock budget " + label + " ms=" + wait);
                    maxWait = Math.max(maxWait, wait);
                    if (first < 0) first = at;
                    visible[stamp / 30000]++;
                }
                peak = Math.max(peak, count);
            }
            check(
                    cache.awaitIdle(3000)
                            && requests.equals(
                                    minute == 0
                                            ? Arrays.asList(0, 60000)
                                            : Arrays.asList(
                                                    minute, minute - 30000, minute + 60000)),
                    "minute reuse " + requests);
            check(
                    first >= 0
                            && peak <= 64
                            && visible[0] > 0
                            && visible[1] > 0
                            && view.layoutEngine.getVisibleAdmissions() == visible[0] + visible[1],
                    "visible accounting");
            if (!baseline) {
                check(early == 0, "early display " + label + " count=" + early + " max ms=" + lead);
                if (measured) {
                    int minimum = episode == 4 ? (classic ? 321 : 301) : (classic ? 346 : 329);
                    check(
                            visible[0] + visible[1] >= minimum,
                            "CT123 measured sample density " + label);
                }
                if (!classic && speed == 1f) seekAndRestore(view, cache, cfg);
            }
        }
        System.out.printf(
                Locale.ROOT,
                "CT136 %s %s %d %s %.1fx valid=%s visible=%s first=%d maxWait=%d peak=%d early=%d lead=%d%n",
                measured ? "measured" : "estimated",
                label,
                minute,
                classic ? "classic" : "default",
                speed,
                Arrays.toString(valid),
                Arrays.toString(visible),
                first,
                maxWait,
                peak,
                early,
                lead);
    }

    public static void main(String[] args) throws Exception {
        baseline = args.length > 1;
        System.out.println("CT136 " + (baseline ? args[1] : "current"));
        TvDanmuCt136Checks catalogue = new TvDanmuCt136Checks();
        catalogue.resumeAtSamePosition();
        catalogue.freezeAndJitter();
        for (String name :
                Arrays.asList(
                        "20261022",
                        "20261029",
                        "第3期",
                        "1",
                        "20261023(加更版)",
                        "20261030加更版第2期",
                        "20261030抢鲜版第2期")) {
            check(catalogue.match(name).isEmpty(), "ambiguous or absent edition " + name);
        }
        check(catalogue.requests.isEmpty(), "no incorrect window opened");
        JSONArray samples =
                new JSONArray(
                        new String(Files.readAllBytes(Paths.get(args[0])), StandardCharsets.UTF_8));
        check(samples.length() == 10, "eight CT-136 minutes and two CT-123 width captures");
        for (int i = 0; i < samples.length(); i++) {
            for (boolean classic : new boolean[] {false, true})
                for (float speed : new float[] {1f, 1.5f}) {
                    new TvDanmuCt136Checks().replay(samples.getJSONObject(i), classic, speed);
                }
        }
        if (!baseline)
            System.out.println("PASS CT-136 TV " + samples.length() + " captured minutes at 60 Hz");
    }
}
