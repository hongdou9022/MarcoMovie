// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import android.graphics.Canvas;
import android.view.View;
import com.cloud.movie.tv.DanmuProvider.*;
import com.cloud.movie.tv.DanmuSegmentCache.*;
import com.cloud.movie.tv.DanmuSettingsPanel.DanmuConfig;
import java.lang.management.ManagementFactory;
import java.util.*;

// Supply the measured subtitle rectangle and style to the production TvDanmuViewport.
final class SubtitleOverlayView {
    final View delegate = new View(null);

    int getSubtitleBottomDp() {
        return 24;
    }

    int getSubtitleSizeValue() {
        return 45;
    }
}

public final class TvDanmuCt101Checks implements DanmakuView.Clock, DanmuProvider {
    private static boolean baseline;
    private static final int PIN = 29980;
    private static final DanmuConfig DEFAULTS = DanmuConfig.defaults(true);
    private final List<DanmuItem> feed = new ArrayList<>();
    private int now, fetches;
    private boolean playing;

    public int position() {
        return now;
    }

    public boolean playing() {
        return playing;
    }

    public List<Candidate> matchOrSearch(MatchQuery q, CancellationToken t) {
        throw new AssertionError();
    }

    public List<Candidate> listEpisodes(String s, String a, CancellationToken t) {
        throw new AssertionError();
    }

    public EpisodeSession openSession(String id, CancellationToken t) {
        return new EpisodeSession(id, true, Collections.emptyList(), Collections.emptyList());
    }

    public synchronized List<DanmuItem> fetchWindow(EpisodeSession s, int w, CancellationToken t) {
        fetches++;
        return w == 0 ? feed : Collections.emptyList();
    }

    private static void check(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
    }

    private static DanmuItem item(int id, long at, int mode) {
        // Five glyphs at 24sp and scaledDensity 2 in the TV Paint fixture.
        String text = mode == 5 ? "置顶测试项" : mode == 4 ? "置底测试项" : "滚动测试项";
        return new DanmuItem("id" + id, at, mode, 0x123456, text);
    }

    private DanmakuView overlay() {
        DanmakuView view = new DanmakuView(null, this);
        view.layout(0, 0, 1920, 1080);
        view.dispatchAttachedToWindow();
        DanmuConfig.Builder cfg = DEFAULTS.toBuilder();
        cfg.enabled = true;
        view.applyConfig(cfg.build());
        view.setSubtitleBottomClearanceDp(24 + 28);
        return view;
    }

    private static int count(LayoutEngine engine, int mode) {
        int n = 0;
        for (ActiveSlot s : engine.getSlots()) if (s.active && s.mode == mode) n++;
        return n;
    }

    private static void geometry(
            LayoutEngine engine,
            int w,
            int h,
            float size,
            float top,
            float bottom,
            float area,
            int rows,
            long t) {
        ActiveSlot[] slots = engine.getSlots();
        float end = Math.min(h - bottom, top + (h - top) * area);
        for (int i = 0; i < slots.length; i++) {
            ActiveSlot a = slots[i];
            if (!a.active) continue;
            check(
                    a.lane >= 0
                            && a.lane < rows
                            && a.y - size >= top
                            && a.y + size * .22f <= end + .01f,
                    "outside area, controls or captions");
            check(a.startMs <= t && t < a.startMs + a.durationMs, "outside lifetime");
            if (a.mode != 1)
                check(
                        a.x == (w - a.widthPx) * .5f
                                && a.durationMs >= 1500
                                && a.durationMs <= 4000,
                        "pin");
            for (int j = 0; j < i; j++) {
                ActiveSlot b = slots[j];
                if (!b.active || a.lane != b.lane) continue;
                check(
                        a.x + a.widthPx + 23.99 <= b.x || b.x + b.widthPx + 23.99 <= a.x,
                        "shared lane lacks 24 px gap");
            }
        }
    }

    private int draw(DanmakuView view, int time, int mode) {
        now = time;
        Canvas canvas = new Canvas();
        view.draw(canvas);
        LayoutEngine e = view.layoutEngine;
        check(canvas.drawTextCount == e.getActiveCount() * 2, "outline and text");
        geometry(
                e,
                1920,
                1080,
                48,
                view.viewport == null ? 0 : view.viewport.top,
                view.viewport == null ? 104 : view.viewport.bottom,
                view.area,
                10,
                now);
        return count(e, mode);
    }

    private void staggered(int rolls, int mode, boolean segmented) throws Exception {
        feed.clear();
        for (int i = 10 - rolls; i < 10; i++) feed.add(item(i, 28340 + i * 80, 1));
        feed.add(item(10, PIN, mode));
        try (DanmuSegmentCache cache = new DanmuSegmentCache(this, 0);
                DanmakuView view = overlay()) {
            if (segmented) {
                view.attachSegmentCache(cache);
                cache.bindSession("ct101");
                check(cache.awaitIdle(3000), "session open before prefetch");
                cache.onPlaybackTick(28340, true);
                check(
                        cache.awaitIdle(3000) && cache.isWindowCached(0) && cache.isWindowCached(1),
                        "two windows ready");
            } else view.setLegacyItems(feed);
            int before = fetches;
            for (int t = 28340; t < PIN; t += 20) check(draw(view, t, mode) == 0, "early");
            int normal = draw(view, PIN, mode);
            check(
                    normal == 10 - rolls
                            && count(view.layoutEngine, 1) == rolls
                            && view.getFrameItemsForTest().size() == rolls + 1,
                    "already visible rolls");
            check(draw(view, 31000, mode) == normal, "no early retry");
            check(draw(view, 32421, mode) == normal, "not clear at 32421");
            int gap = draw(view, 32422, mode);
            check(
                    gap == (baseline ? normal : 1) && count(view.layoutEngine, 1) == rolls,
                    "first clear instant, preserve all rolls");
            view.onSeekInitiated();
            view.onSeekSettled(43000);
            check(cache.awaitIdle(3000) && draw(view, 43000, mode) == 0, "past end");
            view.onSeekInitiated();
            view.onSeekSettled(31000);
            check(cache.awaitIdle(3000), "backfill");
            int back = draw(view, 31000, mode);
            check(
                    back == (baseline ? normal : 1)
                            && count(view.layoutEngine, 1) == 10 - back
                            && view.layoutEngine.getVisibleAdmissions() == 10
                            && fetches == before,
                    "hot seek");
            check(
                    draw(view, PIN + 3999, mode) == back && draw(view, PIN + 4000, mode) == 0,
                    "retain original pin expiry");
            view.clearAll();
            check(
                    draw(view, 31000, mode) == 0
                            && view.snapshotActiveTexts().isEmpty()
                            && !view.hasSegmentCache(),
                    "clear");
            System.out.printf(
                    "TV segmented=%s mode=%d rolls=%d play=%d gap=%d back=%d seekFetches=%d%n",
                    segmented, mode, rolls, normal, gap, back, fetches - before);
        }
    }

    private void playingWindows() throws Exception {
        feed.clear();
        ArrayList<Integer> windows = new ArrayList<>();
        try (DanmuSegmentCache cache = new DanmuSegmentCache(this, 0);
                DanmakuView view = overlay()) {
            view.attachSegmentCache(cache);
            cache.setPlayingWindowListener((window, token) -> windows.add(window));
            cache.bindSession("ct125");
            playing = true;
            draw(view, 0, 1);
            check(cache.awaitIdle(3000), "mounted");
            draw(view, 19000, 1);
            check(
                    cache.awaitIdle(3000)
                            && cache.isWindowCached(1)
                            && windows.equals(Collections.singletonList(0)),
                    "prefetch is not current");
            playing = false;
            draw(view, 30000, 1);
            check(windows.size() == 1, "no paused comparison");
            playing = true;
            for (int i = 0; i < 60; i++) draw(view, 30000 + i, 1);
            check(windows.equals(Arrays.asList(0, 1)), "one crossing even for a warm window");
            DanmuConfig.Builder cfg = DEFAULTS.toBuilder();
            cfg.enabled = true;
            cfg.showScroll = cfg.showBottom = cfg.showTop = false;
            view.applyConfig(cfg.build());
            int before = fetches;
            view.onSeekSettled(104000);
            draw(view, 104000, 1);
            check(cache.awaitIdle(3000) && fetches == before, "hidden frame and seek");
            cfg.showTop = true;
            view.applyConfig(cfg.build());
            check(cache.awaitIdle(3000), "resume");
            draw(view, 104020, 1);
            check(fetches == before + 1 && windows.equals(Arrays.asList(0, 1, 3)), "resume once");
            System.out.println("PASS CT-125 TV onDraw playing windows " + windows);
        } finally {
            playing = false;
        }
    }

    private void viewportAndHiding() {
        try (DanmakuView view = overlay()) {
            view.setLegacyItems(Arrays.asList(item(1, 200, 5), item(2, 500, 1), item(3, 500, 1)));
            check(
                    draw(view, 200, 5) == 1
                            && draw(view, 520, 1) == 2
                            && view.layoutEngine.getVisibleAdmissions() == 3,
                    "CT99 simultaneous pair");
            view.clearAll();
            View heading = new View(null), dock = new View(null);
            heading.layout(0, 0, 1920, 80);
            dock.layout(0, 728, 1920, 1080);
            SubtitleOverlayView sub = new SubtitleOverlayView();
            // 24 dp bottom margin, 12 dp padding, 176 dp full toolbar lift at density 2.
            sub.delegate.layout(0, -304, 1920, 728);
            sub.delegate.setPadding(80, 0, 80, 24);
            view.viewport = new TvDanmuViewport(heading, dock, null, sub);
            feed.clear();
            for (int i = 0; i < 10; i++) feed.add(item(i, 0, 1));
            feed.add(item(10, 0, 4));
            feed.add(item(11, 0, 5));
            view.setLegacyItems(feed);
            int pins = baseline ? 0 : 1;
            check(draw(view, 20, 4) == pins && count(view.layoutEngine, 5) == pins, "both ends");
            check(
                    view.viewport.bottom == 104 && view.layoutEngine.getActiveCount() == 10,
                    "default");
            heading.dispatchAttachedToWindow();
            dock.dispatchAttachedToWindow();
            sub.delegate.dispatchAttachedToWindow();
            check(
                    draw(view, 40, 4) == 0
                            && count(view.layoutEngine, 5) == pins
                            && view.viewport.top == 84
                            && Math.abs(view.viewport.bottom - 555.313f) < .01f
                            && view.layoutEngine.getActiveCount() == 6,
                    "raised two-line captions");
            sub.delegate.setVisibility(View.GONE);
            heading.setVisibility(View.GONE);
            dock.setVisibility(View.GONE);
            check(
                    draw(view, 60, 4) == 0 && view.layoutEngine.getActiveCount() == 6,
                    "no HUD replay");
            view.clearAll();
            view.setLegacyItems(feed);
            view.enabled(false);
            check(draw(view, 80, 4) == 0 && view.layoutEngine.getActiveCount() == 0, "disabled");
            view.enabled(true);
            view.setVisibility(View.INVISIBLE);
            check(draw(view, 80, 5) == 0 && view.layoutEngine.getActiveCount() == 0, "hidden");
            view.setVisibility(View.VISIBLE);
            view.showBottom = false;
            view.setBlockFilter(BlockFilter.compile(Collections.singletonList("置顶")));
            check(draw(view, 80, 1) == 10, "filters leave every row to rolls");
            view.setBlockFilter(BlockFilter.EMPTY);
            view.showScroll = false;
            view.onSeekInitiated();
            view.onSeekSettled(100);
            check(draw(view, 100, 5) == 1 && view.layoutEngine.getActiveCount() == 1, "top only");
            view.showTop = false;
            check(draw(view, 120, 5) == 0, "hide active");
            view.clearAll();
            view.showBottom = true;
            view.setLegacyItems(Collections.singletonList(item(10, 0, 4)));
            check(
                    draw(view, 140, 4) == 1 && view.layoutEngine.getActiveCount() == 1,
                    "new episode");
        }
    }

    private static void styles() {
        int cases = 0, pins = 0;
        for (int h : new int[] {720, 1080, 2160})
            for (int sp : new int[] {12, 24, 38})
                for (float area : DanmuSettingsPanel.AREA_OPTIONS)
                    for (float speed : new float[] {.3f, 1.25f, 2.5f})
                        for (boolean pinFirst : new boolean[] {true, false}) {
                            int w = h * 16 / 9;
                            float density = h == 720 ? 1f : h == 1080 ? 2f : 3f;
                            float size = sp * density, bottom = 52 * density;
                            FramePacingMonitor monitor = new FramePacingMonitor(12);
                            if (h == 720)
                                for (int i = 0; i < 120; i++) monitor.recordFrameIntervalMs(25);
                            int cap = monitor.getEffectiveMaxRows();
                            check(cap == (h == 720 ? 8 : 12), "adaptive cap");
                            int rows =
                                    Math.min(
                                            cap,
                                            (int)
                                                    (Math.min(h * area, h - bottom)
                                                            / (size * 1.42f)));
                            long duration = LayoutEngine.computeScrollDurationMs(true, speed);
                            boolean share =
                                    4000 * ((w + size * 5) / (double) duration)
                                            <= (w - size * 5) * .5 - 24;
                            LayoutEngine e = new LayoutEngine();
                            List<DanmuItem> items = new ArrayList<>();
                            for (int i = 0; i < rows; i++) items.add(item(i, 0, 1));
                            items.add(pinFirst ? 0 : rows, item(20, 0, 5));
                            items.add(pinFirst ? 1 : rows + 1, item(21, 0, 4));
                            int expected = pinFirst || share || !baseline ? 2 : 0;
                            for (int t = 0; t <= 4000; t += 20) {
                                e.step(
                                        t,
                                        items,
                                        w,
                                        h,
                                        size,
                                        0,
                                        bottom,
                                        area,
                                        cap,
                                        monitor.getEffectiveMaxItems(),
                                        duration,
                                        true,
                                        true,
                                        true,
                                        text -> size * 5);
                                geometry(e, w, h, size, 0, bottom, area, rows, t);
                                if (t == 20) {
                                    check(
                                            count(e, 4) + count(e, 5) == expected
                                                    && count(e, 1) == rows - (share ? 0 : expected),
                                            "full rows, pin order");
                                    pins += count(e, 4) + count(e, 5);
                                    for (ActiveSlot s : e.getSlots())
                                        if (s.active && s.mode != 1)
                                            check(
                                                    s.lane == (s.mode == 5 ? 0 : rows - 1),
                                                    "top/bottom preference");
                                }
                            }
                            check(count(e, 4) + count(e, 5) == 0, "end-exclusive");
                            cases++;
                        }
        System.out.printf("TV styles=%d pins=%d%n", cases, pins);
    }

    private static void singleRow() {
        LayoutEngine e = new LayoutEngine();
        List<DanmuItem> items = new ArrayList<>();
        items.add(item(1, 0, 1));
        // The first roll has been passed to Canvas at x == view width but isn't counted yet.
        e.step(0, items, 1920, 1080, 48, 0, 104, .1f, 1, 20, 6560, true, true, true, s -> 240);
        items.add(item(2, 0, 4));
        e.step(0, items, 1920, 1080, 48, 0, 104, .1f, 1, 20, 6560, true, true, true, s -> 240);
        check(count(e, 1) == 1 && count(e, 4) == 0, "preserve previous frame at same time");
        e.reset();
        items.add(item(3, 0, 5));
        e.step(20, items, 1920, 1080, 48, 0, 104, .1f, 1, 20, 6560, true, true, true, s -> 240);
        check(count(e, baseline ? 1 : 4) == 1 && e.getActiveCount() == 1, "single row, first pin");
        e.reset();
        items.set(1, item(2, 900, 1));
        items.set(2, item(3, 900, 5));
        e.step(920, items, 1920, 1080, 48, 0, 104, .1f, 1, 20, 6560, true, true, true, s -> 240);
        check(count(e, 1) == 2 && count(e, 5) == 0, "no replacement on a shared row");
        check(
                e.step(
                                940, items, 1920, 1080, 48, 0, 1020, 1, 1, 20, 6560, true, true,
                                true, s -> 240)
                        == 0,
                "no row fits above subtitles");
    }

    private void smallArea() {
        try (DanmakuView view = overlay()) {
            view.layout(0, 0, 1280, 720);
            DanmuConfig.Builder cfg = DEFAULTS.toBuilder();
            cfg.enabled = true;
            cfg.displayArea = .1f;
            cfg.fontSizeSp = 38;
            view.applyConfig(cfg.build());
            feed.clear();
            feed.add(item(1, 0, 4));
            view.setLegacyItems(feed);
            now = 20;
            view.draw(new Canvas());
            int narrow = count(view.layoutEngine, 4);
            check(narrow == (baseline ? 1 : 0), "107.92 px pin cannot fit in 72 px");
            cfg.displayArea = .15f;
            view.applyConfig(cfg.build());
            view.draw(new Canvas());
            check(count(view.layoutEngine, 4) == 1, "107.92 px pin fits in 108 px");
            cfg.displayArea = .1f;
            view.applyConfig(cfg.build());
            view.draw(new Canvas());
            check(count(view.layoutEngine, 4) == narrow, "shrink removes overflowing pin");
            view.clearAll();
            view.setLegacyItems(Collections.singletonList(item(2, 0, 1)));
            view.draw(new Canvas());
            check(count(view.layoutEngine, 1) == 1, "preserve legacy one-row scrolling minimum");
            System.out.printf("TV 720p 38sp 10%% pins=%d 15%% pins=1 scrollOnly=1%n", narrow);
        }
    }

    // CT-101 device timing, with deterministic Paint widths here rather than device font metrics.
    private void laterGap(int mode, boolean refill) {
        try (DanmakuView view = overlay()) {
            view.layout(0, 0, 1280, 720);
            view.getResources().getDisplayMetrics().scaledDensity = 1.5f;
            DanmuConfig.Builder cfg = DEFAULTS.toBuilder();
            cfg.enabled = true;
            cfg.fontSizeSp = 14;
            cfg.displayArea = 1;
            view.applyConfig(cfg.build());
            view.setSubtitleBottomClearanceDp(90);
            feed.clear();
            for (int i = 0; i < 10; i++)
                feed.add(new DanmuItem("s" + i, 28180, 1, 0, "SCROLL_0" + i));
            feed.add(new DanmuItem("p", PIN, mode, 123, "PIN_TEST"));
            if (refill)
                for (int i = 0; i < 10; i++)
                    feed.add(new DanmuItem("r" + i, 30500, 1, 0, "SCROLL_1" + i));
            view.setLegacyItems(feed);
            int first = -1, last = -1;
            for (now = 28180; now <= 33980; now += 20) {
                view.draw(new Canvas());
                LayoutEngine e = view.layoutEngine;
                geometry(e, 1280, 720, 21, 0, 180, 1, 10, now);
                check(count(e, 1) == (refill && now >= 30500 ? 20 : 10), "no roll displaced");
                for (ActiveSlot s : e.getSlots())
                    if (s.active) {
                        if (s.mode == 1) {
                            check(
                                    s.widthPx == 189 && s.lane == s.id.charAt(1) - '0',
                                    "roll continuity");
                        } else {
                            check(
                                    s.widthPx == 168
                                            && s.startMs + s.durationMs == 33980
                                            && s.lane == (mode == 5 ? 0 : 9),
                                    "pin width, lane and end");
                            if (first < 0) first = now;
                            last = now;
                        }
                    }
            }
            boolean visible = !baseline && !refill;
            check(first == (visible ? 32380 : -1) && last == (visible ? 33960 : -1), "gap timing");
            check(
                    view.layoutEngine.getVisibleAdmissions() == (refill ? 20 : visible ? 11 : 10),
                    "no delayed duplicates");
            System.out.printf(
                    "TV 720p mode=%d refill=%s first=%d last=%d%n", mode, refill, first, last);
        }
    }

    private static void retryLimits() {
        // A single row, two competing pins. Only the first may wait, even after the gap opens.
        List<DanmuItem> items = Arrays.asList(item(1, 28180, 1), item(2, PIN, 5), item(3, PIN, 5));
        for (int variant = 0; variant < 6; variant++) {
            LayoutEngine e = new LayoutEngine();
            BlockFilter filter = BlockFilter.compile(Collections.singletonList("unmatched"));
            int[] measures = {0};
            int pinWidth = variant == 4 ? 320 : 168;
            TextWidthMeasurer meter =
                    text -> {
                        measures[0]++;
                        return text.startsWith("滚") ? 189 : pinWidth;
                    };
            int due = variant == 1 ? 32480 : variant == 2 ? 32481 : 32365;
            for (int t : new int[] {28180, 29140, 29540, PIN, 31000, 32364, due}) {
                e.step(
                        t,
                        items,
                        1280,
                        720,
                        21,
                        0,
                        180,
                        1,
                        1,
                        20,
                        6560,
                        true,
                        !(variant == 3 && t == 31000),
                        true,
                        meter,
                        filter);
                if (t < due) check(count(e, 5) == 0, "not clear yet");
            }
            boolean visible = !baseline && (variant <= 1 || variant == 5);
            check(
                    count(e, 5) == (visible ? 1 : 0)
                            && measures[0] == 3
                            && filter.getEvaluationCount() == 3,
                    "one chance, 1500 ms left, never remeasure");
            if (visible) check("id2".equals(e.getSlots()[1].id), "oldest pin wins");
            if (variant == 5) {
                e.step(
                        32360, items, 1280, 720, 21, 0, 180, 1, 1, 20, 6560, true, true, true,
                        meter, filter);
                check(count(e, 5) == 0, "small clock rewind cannot enter the unsafe gap");
            }
        }
    }

    private static final class Burst extends ArrayList<DanmuItem> implements TextWidthMeasurer {
        int reads, measures;

        Burst() {
            for (int i = 0; i < 10; i++) add(item(i, 28180, 1));
            add(item(10, PIN, 5));
            add(item(11, PIN, 4));
        }

        Burst(boolean pins) {
            for (int t = 0; t <= 29400; t += 20) {
                for (int i = 0; i < (t == 0 ? 10 : 1); i++) add(item(size(), t, 1));
                if (pins && t % 6000 == 0) {
                    for (int mode : new int[] {5, 5, 4, 4}) add(item(size(), t, mode));
                }
            }
        }

        @Override
        public DanmuItem get(int index) {
            reads++;
            return super.get(index);
        }

        public float measureWidth(String text) {
            measures++;
            return 240;
        }

        void step(LayoutEngine engine, int t) {
            engine.step(
                    t, this, 1920, 1080, 48, 0, 104, .75f, 10, 64, 6560, true, true, true, this);
        }
    }

    private static void dense(boolean pins) {
        Burst burst = new Burst(pins);
        LayoutEngine engine = new LayoutEngine();
        Set<String> rolls = new HashSet<>(), fixed = new HashSet<>();
        int peak = 0;
        for (int t = 0; t < 30000; t += 20) {
            burst.step(engine, t);
            geometry(engine, 1920, 1080, 48, 0, 104, .75f, 10, t);
            if (t == 0) {
                int expected = pins && !baseline ? 1 : 0;
                check(
                        count(engine, 4) == expected
                                && count(engine, 5) == expected
                                && count(engine, 1) == 10 - 2 * expected,
                        "only one rescue per mode");
            }
            peak = Math.max(peak, engine.getActiveCount());
            for (ActiveSlot s : engine.getSlots())
                if (s.active && s.x < 1920 && s.x + s.widthPx > 0) {
                    if ((s.mode == 1 ? rolls : fixed).add(s.id))
                        check(t - s.startMs <= 20, "no late replay of displaced scrolls");
                }
        }
        System.out.printf(
                "TV dense=%d rolls=%d fixed=%d peak=%d reads=%d measures=%d%n",
                burst.size(), rolls.size(), fixed.size(), peak, burst.reads, burst.measures);
        check(
                peak <= 64 && engine.getVisibleAdmissions() == rolls.size() + fixed.size(),
                "item budget and telemetry");
        if (pins) {
            check(
                    (baseline
                                    ? rolls.size() == 296 && fixed.isEmpty()
                                    : rolls.size() >= 292 && fixed.size() >= 2)
                            && burst.reads <= 1_158_285
                            && burst.measures <= 495,
                    "bounded mixed burst");
        } else {
            check(
                    rolls.size() == 296
                            && fixed.isEmpty()
                            && burst.reads <= 1_140_285
                            && burst.measures <= 491,
                    "unchanged scroll density and work");
        }
        allocations(burst, pins ? "mixed" : "scroll", 0, 20);
    }

    private static void allocations(Burst burst, String label, int... times) {
        LayoutEngine engine = new LayoutEngine();
        com.sun.management.ThreadMXBean bean =
                (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long tid = Thread.currentThread().getId();
        for (int run = 0; run < 2; run++) {
            long before = bean.getThreadAllocatedBytes(tid);
            for (int i = 0; i < 1000; i++) {
                engine.reset();
                for (int time : times) burst.step(engine, time);
            }
            long bytes = bean.getThreadAllocatedBytes(tid) - before;
            if (run == 1) {
                System.out.printf("TV burst %s 1000 replays allocated=%d B%n", label, bytes);
                check(before >= 0 && bytes == 0, "no new allocations even on contention");
            }
        }
        if ("gap".equals(label))
            check(
                    count(engine, 1) == 10 && engine.getActiveCount() == (baseline ? 10 : 12),
                    "two pending pins fit together");
    }

    public static void main(String[] args) throws Exception {
        baseline = args.length > 0;
        System.out.println("CT101 " + (baseline ? args[0] : "current"));
        check(
                !DEFAULTS.enabled
                        && DEFAULTS.fontSizeSp == 24
                        && DEFAULTS.maxRows == 10
                        && DEFAULTS.displayArea == .75f
                        && DEFAULTS.speedMultiplier == 1.25f,
                "TV profile");
        TvDanmuCt101Checks test = new TvDanmuCt101Checks();
        for (boolean segmented : new boolean[] {false, true})
            for (int mode : new int[] {4, 5})
                for (int rolls : new int[] {9, 10}) test.staggered(rolls, mode, segmented);
        test.viewportAndHiding();
        if (!baseline) test.playingWindows();
        test.smallArea();
        for (int mode : new int[] {4, 5}) {
            test.laterGap(mode, false);
            test.laterGap(mode, true);
        }
        retryLimits();
        singleRow();
        styles();
        dense(false);
        dense(true);
        allocations(new Burst(), "gap", 28180, PIN, 32280);
        System.out.println("PASS CT-101 TV pin contention, hot seek, HUD and allocation checks");
    }
}
