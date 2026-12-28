package com.cloud.movie.tv;

import com.cloud.movie.tv.DanmuProvider.*;
import com.cloud.movie.tv.DanmuSegmentCache.*;
import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Controlled CT-41 replay; names describe the acceptance target, not captured show data. */
public final class TvDanmuRenderChecks {
    private static final boolean BASELINE = Boolean.getBoolean("ct41.baseline");
    private static int checks;

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    private static void changed(boolean value, String message) {
        if (!BASELINE) check(value, message);
    }

    private static int frame(
            LayoutEngine engine,
            long time,
            List<DanmuItem> items,
            int rows,
            float area,
            long duration,
            TextWidthMeasurer measure,
            BlockFilter filter) {
        return engine.step(
                time, items, 1920, 1080, 48f, 20f, 88f, area, rows, 64, duration, true, true, true,
                measure, filter);
    }

    private static void denseBurst() {
        LayoutEngine engine = new LayoutEngine();
        List<DanmuItem> items = new ArrayList<>();
        for (int n = 0; n < 3000; n++)
            items.add(
                    new DanmuItem(
                            "burst-" + n, 0, 1, 0xffffff, n % 2 == 0 ? "广告" + n : "受控弹幕" + n));
        BlockFilter filter = BlockFilter.compile(Collections.singletonList("广告"));
        final AtomicInteger measures = new AtomicInteger();
        TextWidthMeasurer measure =
                text -> {
                    measures.incrementAndGet();
                    return 240f;
                };
        frame(engine, 16, items, 10, .75f, 8200, measure, filter);
        int firstMeasures = measures.get();
        long firstFilters = filter.getEvaluationCount();
        for (int n = 1; n <= 120; n++)
            frame(engine, 16 + n * 16, items, 10, .75f, 8200, measure, filter);
        int repeatMeasures = measures.get() - firstMeasures;
        long repeatFilters = filter.getEvaluationCount() - firstFilters;
        changed(
                repeatMeasures == 0 && repeatFilters == 0,
                "A 3,000-item burst is filtered and measured only once on entry");
        System.out.println(
                "CT41_TV denseReturned=3000 initialMeasures="
                        + firstMeasures
                        + " repeatMeasures120Frames="
                        + repeatMeasures
                        + " repeatFilters120Frames="
                        + repeatFilters);
        engine.onBlockFilterChanged(BlockFilter.EMPTY);
        frame(engine, 2000, items, 10, .75f, 8200, measure, BlockFilter.EMPTY);
        changed(measures.get() > firstMeasures, "Relaxing block rules reconsiders rejected IDs");
        engine.reset();
        check(
                frame(engine, 16, items, 10, .75f, 8200, measure, BlockFilter.EMPTY) == 10,
                "Seek/episode renderer reset admits a fresh burst");
    }

    private static void mixedAreaAndStyle() throws Exception {
        LayoutEngine engine = new LayoutEngine();
        List<DanmuItem> mixed =
                Arrays.asList(
                        new DanmuItem("top", 0, 5, 0xffffff, "置顶"),
                        new DanmuItem("scroll", 0, 1, 0xffffff, "滚动"),
                        new DanmuItem("bottom", 0, 4, 0xffffff, "底部"));
        frame(engine, 16, mixed, 12, .25f, 8200, text -> 180f, BlockFilter.EMPTY);
        Set<Integer> rows = new HashSet<>();
        int collisions = 0, outside = 0;
        for (ActiveSlot slot : engine.getSlots()) {
            if (!slot.active) continue;
            if (!rows.add(slot.lane)) collisions++;
            if (slot.y > 20 + (1080 - 20) * .25f) outside++;
        }
        changed(collisions == 0, "Mixed modes share physical rows without overlap");
        changed(outside == 0, "Bottom fixed comments respect the selected quarter-screen area");
        float smallStroke, defaultStroke, defaultProfileStroke;
        try {
            Method m =
                    LayoutEngine.class.getMethod("computeStrokeWidthPx", float.class, float.class);
            smallStroke = (Float) m.invoke(null, 24f, 2f);
            defaultStroke = (Float) m.invoke(null, 40f, 2f);
            defaultProfileStroke = (Float) m.invoke(null, 48f, 2f);
        } catch (NoSuchMethodException absent) {
            smallStroke = defaultStroke = 4.8f;
            defaultProfileStroke = 4.8f;
        }
        changed(
                smallStroke < defaultStroke
                        && Math.abs(defaultStroke - 4.8f) < .001f
                        && Math.abs(defaultProfileStroke - 4.8f) < .001f,
                "Small type has a thinner outline; 20sp and default 24sp styles are preserved");
        System.out.println(
                "CT41_TV mixedModeCollisions="
                        + collisions
                        + " outsideQuarterArea="
                        + outside
                        + " smallStrokePx="
                        + smallStroke
                        + " comparison20spStrokePx="
                        + defaultStroke
                        + " default24spStrokePx="
                        + defaultProfileStroke);
    }

    private static final class Fixture implements DanmuProvider {
        final List<String> requests = Collections.synchronizedList(new ArrayList<String>());
        volatile String slowEpisode = "";
        final CountDownLatch oldFetchStarted = new CountDownLatch(1);
        final CountDownLatch releaseOldFetch = new CountDownLatch(1);

        public List<Candidate> matchOrSearch(MatchQuery q, CancellationToken t) {
            return Collections.emptyList();
        }

        public List<Candidate> listEpisodes(String s, String a, CancellationToken t) {
            return Collections.emptyList();
        }

        public EpisodeSession openSession(String id, CancellationToken t) {
            return new EpisodeSession(
                    id,
                    true,
                    Collections.<SegmentDescriptor>emptyList(),
                    Collections.<DanmuItem>emptyList());
        }

        public List<DanmuItem> fetchWindow(EpisodeSession s, int w, CancellationToken t) {
            requests.add(s.boundEpisodeId + ":" + w);
            if (s.boundEpisodeId.equals(slowEpisode)) {
                oldFetchStarted.countDown();
                try {
                    releaseOldFetch.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            List<DanmuItem> result = new ArrayList<>();
            for (int n = 0; n < 1500; n++)
                result.add(
                        new DanmuItem(
                                s.boundEpisodeId + ":" + w + ":" + n,
                                w * 30000L + n * 20L,
                                1,
                                0xffffff,
                                "受控弹幕" + n));
            return result;
        }
    }

    private static void replay30SecondsAndCache() throws Exception {
        Fixture fixture = new Fixture();
        try (DanmuSegmentCache cache = new DanmuSegmentCache(fixture, 0)) {
            cache.bindSession("嫁金钗-受控-E01");
            cache.onPlaybackTick(0, true);
            check(cache.awaitIdle(2000), "First window in memory");
            check(
                    cache.getTotalCachedItemCount() == 1500,
                    "First 30-second window returns 1,500 synthetic comments");
            LayoutEngine renderer = new LayoutEngine();
            List<DanmuItem> buffer = new ArrayList<>();
            Set<String> displayed = new HashSet<>();
            Set<String> admitted = new HashSet<>();
            int delayedAdmissions = 0;
            long first = -1;
            for (int time = 0; time < 30000; time += 16) {
                cache.onPlaybackTick(time, true);
                cache.fillVisibleWindowSnapshot(time, buffer);
                frame(renderer, time, buffer, 10, .75f, 8200, text -> 240f, BlockFilter.EMPTY);
                for (ActiveSlot slot : renderer.getSlots())
                    if (slot.active) {
                        if (admitted.add(slot.id) && time - slot.startMs > 16) delayedAdmissions++;
                        if (slot.x < 1920 && slot.x + slot.widthPx > 0) {
                            if (first < 0) first = time;
                            displayed.add(slot.id);
                        }
                    }
            }
            check(cache.awaitIdle(2000), "Prefetch settled");
            int beforeSeek = fixture.requests.size();
            cache.onSeekInitiated();
            cache.onSeekSettled(6000);
            check(cache.awaitIdle(2000), "Cached backward seek settled");
            cache.fillVisibleWindowSnapshot(6000, buffer);
            check(
                    fixture.requests.size() == beforeSeek,
                    "Cached backward seek makes zero requests");
            check(!buffer.isEmpty(), "Cached backward seek produces comments");
            check(
                    first == 16 && displayed.size() > 100,
                    "Controlled first visible frame and 30-second admissions");
            changed(
                    delayedAdmissions == 0,
                    "Density rejects are never admitted seconds after their timestamp");
            if (!BASELINE)
                check(
                        (Long) LayoutEngine.class.getMethod("getVisibleAdmissions").invoke(renderer)
                                == displayed.size(),
                        "Visible-admission telemetry agrees with unique IDs in this no-reset replay");
            System.out.println(
                    "CT41_TV target=嫁金钗 controlled=true firstVisibleMediaMs="
                            + first
                            + " returnedFirst30s=1500 displayedUniqueFirst30s="
                            + displayed.size()
                            + " delayedAdmissions="
                            + delayedAdmissions
                            + " windowFetches="
                            + beforeSeek
                            + " cachedSeekExtraFetches=0");
        }
    }

    private static void slowSeekAndEpisodeCancellation() throws Exception {
        Fixture fixture = new Fixture();
        try (DanmuSegmentCache cache = new DanmuSegmentCache(fixture, 0)) {
            long duration = LayoutEngine.computeScrollDurationMs(true, .3f);
            try {
                DanmuSegmentCache.class
                        .getMethod("setCommentLifetimeMs", long.class)
                        .invoke(cache, duration);
            } catch (NoSuchMethodException absent) {
                check(BASELINE, "Dynamic lifetime is available");
            }
            cache.bindSession("嫁金钗-受控-E01");
            cache.onSeekSettled(50000);
            check(cache.awaitIdle(2000), "Slow scroll seek settled");
            List<DanmuItem> visible = cache.visibleWindowSnapshot(50000);
            boolean slowTail = false;
            for (DanmuItem item : visible) if (item.timeMs == 24000) slowTail = true;
            changed(slowTail, "0.3x scroll seek restores a still-visible 26-second-old comment");
            System.out.println(
                    "CT41_TV slowDurationMs="
                            + duration
                            + " seek50sRestored24s="
                            + slowTail
                            + " slowSeekFetches="
                            + fixture.requests.size());
            fixture.slowEpisode = "嫁金钗-受控-E02";
            cache.bindSession(fixture.slowEpisode);
            cache.onPlaybackTick(0, true);
            check(
                    fixture.oldFetchStarted.await(2, TimeUnit.SECONDS),
                    "Old episode fetch is in flight");
            cache.bindSession("嫁金钗-受控-E03");
            cache.onPlaybackTick(0, true);
            fixture.releaseOldFetch.countDown();
            check(cache.awaitIdle(2000), "Episode switch and stale response settled");
            visible = cache.visibleWindowSnapshot(500);
            check(!visible.isEmpty(), "New episode window is present");
            for (DanmuItem item : visible)
                check(
                        item.id.startsWith("嫁金钗-受控-E03:"),
                        "Late old episode never enters the new cache");
        }
    }

    private static void hashEviction() throws Exception {
        if (BASELINE) return;
        LayoutEngine engine = new LayoutEngine();
        Method add = LayoutEngine.class.getDeclaredMethod("recordDropped", String.class);
        Method has = LayoutEngine.class.getDeclaredMethod("isTrackedOrDropped", String.class);
        add.setAccessible(true);
        has.setAccessible(true);
        for (int n = 0; n < 18000; n++) add.invoke(engine, "id-" + n);
        for (int n = 13904; n < 18000; n++)
            check(
                    (Boolean) has.invoke(engine, "id-" + n),
                    "Hash deletion keeps all current probe chains intact");
        check(!(Boolean) has.invoke(engine, "id-0"), "Old rejection is evicted");
        engine.reset();
        check(!(Boolean) has.invoke(engine, "id-17999"), "Seek reset clears the hash table");
    }

    private static void crossingPin() {
        // 1920 px screen, 240 px text, 1/3 px/ms. A scroll is clear of the centred
        // pin with 24 px left at 2448 ms from entry or exit, including late backfill.
        for (int pin : new int[] {4, 5})
            for (boolean scrollFirst : new boolean[] {false, true}) {
                int boundary = scrollFirst ? 4032 : 1552;
                for (int delta : new int[] {-1, 0, 1}) {
                    DanmuItem earlier =
                            new DanmuItem("first", 0, scrollFirst ? 1 : pin, 0xffffff, "甲");
                    DanmuItem later =
                            new DanmuItem("last", boundary + delta, scrollFirst ? pin : 1, 0, "乙");
                    for (boolean late : new boolean[] {false, true}) {
                        LayoutEngine engine = new LayoutEngine();
                        List<DanmuItem> both = Arrays.asList(earlier, later);
                        if (late)
                            frame(
                                    engine,
                                    later.timeMs,
                                    Collections.singletonList(later),
                                    1,
                                    .75f,
                                    6480,
                                    text -> 240,
                                    null);
                        int active =
                                frame(engine, later.timeMs, both, 1, .75f, 6480, text -> 240, null);
                        changed(
                                active == (delta < 0 ? 1 : 2),
                                "Entry and exit keep 24px, including late replies");
                        if (active == 2) {
                            frame(
                                    engine,
                                    (scrollFirst ? 6480 : 4000) - 1,
                                    both,
                                    1,
                                    .75f,
                                    6480,
                                    text -> 240,
                                    null);
                            check(
                                    Math.abs(engine.getSlots()[0].x - engine.getSlots()[1].x)
                                            >= 263.99,
                                    "No collision as pin or scroll disappears");
                        }
                    }
                }
            }
    }

    public static void main(String[] args) throws Exception {
        denseBurst();
        mixedAreaAndStyle();
        crossingPin();
        replay30SecondsAndCache();
        slowSeekAndEpisodeCancellation();
        hashEviction();
        System.out.println(
                "PASS CT-41 TV controlled renderer/cache checks="
                        + checks
                        + " baseline="
                        + BASELINE);
    }
}
