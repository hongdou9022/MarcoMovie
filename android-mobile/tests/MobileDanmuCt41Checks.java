// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie;

import com.cloud.movie.DanmuProvider.BlockFilter;
import com.cloud.movie.DanmuProvider.CancellationToken;
import com.cloud.movie.DanmuProvider.Candidate;
import com.cloud.movie.DanmuProvider.DanmuItem;
import com.cloud.movie.DanmuProvider.EpisodeSession;
import com.cloud.movie.DanmuProvider.MatchQuery;
import com.cloud.movie.DanmuSegmentCache.ActiveSlot;
import com.cloud.movie.DanmuSegmentCache.LayoutEngine;
import com.cloud.movie.DanmuSegmentCache.TextWidthMeasurer;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Offline production-code replay. Timeline times are synthetic content times, never device latency. */
public final class MobileDanmuCt41Checks {
    private static boolean baseline;
    private static int assertions;
    private static int baselineDeviations;

    private static void check(boolean condition, String message) {
        assertions++;
        if (condition) return;
        if (!baseline) throw new AssertionError(message);
        baselineDeviations++;
    }

    private static String quote(String value) {
        return "\""
                + value.replace("\\", "\\\\")
                        .replace("\"", "\\\"")
                        .replace("\n", "\\n")
                        .replace("\r", "\\r")
                + "\"";
    }

    private static void metric(String name, Object... fields) {
        StringBuilder out = new StringBuilder("CT41_METRIC {\"case\":").append(quote(name));
        out.append(",\"controlled\":true,\"baseline\":").append(baseline);
        for (int i = 0; i < fields.length; i += 2) {
            Object value = fields[i + 1];
            out.append(',').append(quote((String) fields[i])).append(':');
            out.append(value instanceof String ? quote((String) value) : value);
        }
        System.out.println(out.append('}'));
    }

    private static final class Widths implements TextWidthMeasurer {
        int calls;

        @Override
        public float measureWidth(String text) {
            calls++;
            return text.codePointCount(0, text.length()) * 12f;
        }
    }

    private static DanmuItem item(String id, long time, int mode, String text) {
        return new DanmuItem(id, time, mode, 0xffffff, text);
    }

    private static int step(
            LayoutEngine engine,
            long now,
            List<DanmuItem> items,
            int width,
            int height,
            float font,
            float area,
            Widths widths,
            BlockFilter filter) {
        return engine.step(
                now,
                items,
                width,
                height,
                font,
                0f,
                height * .14f,
                area,
                14,
                120,
                LayoutEngine.computeScrollDurationMs(false, 1.5f),
                true,
                true,
                true,
                widths,
                filter);
    }

    private static void denseReplay() {
        List<DanmuItem> items = new ArrayList<>();
        for (int i = 0; i < 3000; i++) items.add(item("dense-" + i, 0, 1, "密集候选" + i));
        LayoutEngine engine = new LayoutEngine();
        Widths widths = new Widths();
        step(engine, 1, items, 720, 405, 22.125f, 1f, widths, null);
        int first = widths.calls;
        for (int frame = 1; frame <= 60; frame++) {
            step(engine, 1 + frame * 16, items, 720, 405, 22.125f, 1f, widths, null);
        }
        check(first == 3000, "Dense fixture must attempt all 3000 candidates on entry");
        check(
                widths.calls == first,
                "Dense rejected candidates must not be measured on later frames");
        metric(
                "dense_3000",
                "candidates",
                items.size(),
                "repeatFrames",
                60,
                "firstMeasurements",
                first,
                "repeatMeasurements",
                widths.calls - first,
                "active",
                engine.getActiveCount());
    }

    private static String collision(int index) {
        StringBuilder out = new StringBuilder();
        for (int bit = 0; bit < 7; bit++) out.append((index & (1 << bit)) == 0 ? "Aa" : "BB");
        return out.toString();
    }

    private static void idTableChecks() throws Exception {
        Class<?> tableType;
        try {
            tableType = Class.forName("com.cloud.movie.DanmuSegmentCache$LayoutEngine$RecentIds");
        } catch (ClassNotFoundException oldVersion) {
            check(false, "Bounded ID index is required in current source");
            metric("bounded_id_index", "available", false);
            return;
        }
        Constructor<?> constructor = tableType.getDeclaredConstructor();
        constructor.setAccessible(true);
        Object table = constructor.newInstance();
        Method add = tableType.getDeclaredMethod("add", String.class);
        Method contains = tableType.getDeclaredMethod("contains", String.class);
        Method clear = tableType.getDeclaredMethod("clear");
        add.setAccessible(true);
        contains.setAccessible(true);
        clear.setAccessible(true);
        for (int i = 0; i < 128; i++) {
            check(collision(i).hashCode() == collision(0).hashCode(), "Fixture must collide");
            add.invoke(table, collision(i));
        }
        for (int i = 128; i < 4096; i++) add.invoke(table, "id-" + i);
        for (int i = 0; i < 128; i++) {
            check(
                    (Boolean) contains.invoke(table, collision(i)),
                    "Collision chain must retain each ID");
        }
        // Duplicate insertion must not advance the eviction cursor.
        add.invoke(table, collision(0));
        add.invoke(table, "new-0");
        check(!(Boolean) contains.invoke(table, collision(0)), "4097th distinct ID evicts oldest");
        for (int i = 1; i < 128; i++) {
            check(
                    (Boolean) contains.invoke(table, collision(i)),
                    "Cluster deletion must preserve followers");
            add.invoke(table, "new-" + i);
        }
        for (int i = 0; i < 128; i++) {
            check(
                    !(Boolean) contains.invoke(table, collision(i)),
                    "Old collision entries must leave ring");
        }
        check(
                (Boolean) contains.invoke(table, "id-128"),
                "Eviction must stop at exact ring boundary");
        clear.invoke(table);
        check(!(Boolean) contains.invoke(table, "id-128"), "Clear removes retained entries");
        metric(
                "bounded_id_index",
                "available",
                true,
                "sameHashIds",
                128,
                "ringCapacityChecked",
                4096,
                "clusterDeletionPreserved",
                true);
    }

    private static void filterRelaxation() {
        LayoutEngine engine = new LayoutEngine();
        Widths widths = new Widths();
        List<DanmuItem> items = Collections.singletonList(item("filtered", 0, 1, "屏蔽词"));
        BlockFilter filter = BlockFilter.compile(Collections.singletonList("屏蔽"));
        step(engine, 100, items, 720, 405, 22.125f, 1f, widths, filter);
        check(
                engine.getActiveCount() == 0 && widths.calls == 0,
                "Entry filter precedes width measuring");
        engine.onBlockFilterChanged(BlockFilter.EMPTY);
        step(engine, 120, items, 720, 405, 22.125f, 1f, widths, BlockFilter.EMPTY);
        boolean relaxedVisible = engine.getActiveCount() == 1;
        check(relaxedVisible, "Relaxing filter must allow a previously rejected comment");
        engine.onBlockFilterChanged(filter);
        check(
                engine.getActiveCount() == 0,
                "Tightening filter must purge active matching comments");
        metric(
                "filter_relaxation",
                "relaxedVisible",
                relaxedVisible,
                "purged",
                engine.getActiveCount() == 0);
    }

    private static void mixedAreas() {
        for (float area : new float[] {.25f, .5f, 1f}) {
            LayoutEngine engine = new LayoutEngine();
            Widths widths = new Widths();
            List<DanmuItem> items = new ArrayList<>();
            for (int i = 0; i < 9; i++) {
                items.add(item("mixed-" + i, 0, i % 3 == 0 ? 1 : i % 3 == 1 ? 5 : 4, "混合轨道样本"));
            }
            step(engine, 2500, items, 720, 405, 22.125f, area, widths, null);
            int overlaps = 0, outside = 0, count = 0;
            float boundary = Math.min(405f * area, 405f * .86f);
            ActiveSlot[] slots = engine.getSlots();
            for (int i = 0; i < slots.length; i++) {
                ActiveSlot a = slots[i];
                if (!a.active) continue;
                count++;
                if (a.y - 22.125f * .96f < -.01f || a.y + 22.125f * .22f > boundary + .01f)
                    outside++;
                for (int j = i + 1; j < slots.length; j++) {
                    ActiveSlot b = slots[j];
                    if (!b.active) continue;
                    if (Math.abs(a.y - b.y) < 22.125f
                            && a.x < b.x + b.widthPx
                            && a.x + a.widthPx > b.x) overlaps++;
                }
            }
            check(count > 0, "Mixed fixture must admit comments");
            check(
                    overlaps == 0,
                    "Scroll/top/bottom comments must share collision-safe physical lanes");
            check(outside == 0, "Every comment must fit selected area and subtitle clearance");
            metric(
                    "mixed_area",
                    "area",
                    area,
                    "active",
                    count,
                    "overlapPairs",
                    overlaps,
                    "outsideArea",
                    outside);
        }
    }

    private static List<DanmuItem> fixture() {
        List<DanmuItem> items = new ArrayList<>();
        for (int i = 0; i < 360; i++) {
            int mode = i % 40 == 20 ? 5 : i % 40 == 30 ? 4 : 1;
            items.add(item("jia-jin-chai-synthetic-" + i, 100 + i * 83L, mode, "嫁金钗·合成评论" + i));
        }
        return items;
    }

    private static void timeline(String profile, int width, int height) {
        List<DanmuItem> items = fixture();
        LayoutEngine engine = new LayoutEngine();
        Widths widths = new Widths();
        Set<String> shown = new HashSet<>();
        int maximum = 0;
        long first = -1;
        for (long now = 0; now <= 30_000; now += 20) {
            step(engine, now, items, width, height, 22.125f, 1f, widths, null);
            int visible = 0;
            for (ActiveSlot slot : engine.getSlots()) {
                if (!slot.active
                        || slot.x >= width
                        || slot.x + slot.widthPx <= 0
                        || slot.y <= 0
                        || slot.y > height) continue;
                visible++;
                shown.add(slot.id);
                if (first < 0) first = now;
            }
            maximum = Math.max(maximum, visible);
        }
        check(
                first >= 100 && first < 1000,
                "Synthetic first comment must enter during first second");
        check(
                !shown.isEmpty() && shown.size() <= items.size(),
                "Unique visible IDs must be bounded by fixture");
        metric(
                "jia_jin_chai_30s",
                "sample",
                "synthetic_not_upstream",
                "profile",
                profile,
                "widthPx",
                width,
                "heightPx",
                height,
                "fontPx",
                22.125f,
                "frameStepMs",
                20,
                "returned",
                items.size(),
                "firstVisibleTimelineMs",
                first,
                "uniqueVisible",
                shown.size(),
                "maxConcurrent",
                maximum,
                "scrollDurationMs",
                LayoutEngine.computeScrollDurationMs(false, 1.5f));
    }

    private static final class FakeProvider implements DanmuProvider {
        final List<String> requests = new CopyOnWriteArrayList<>();
        final CountDownLatch oldEntered = new CountDownLatch(1);
        final CountDownLatch releaseOld = new CountDownLatch(1);
        volatile CancellationToken oldToken;
        boolean holdOld;

        @Override
        public List<Candidate> matchOrSearch(MatchQuery query, CancellationToken token) {
            return Collections.emptyList();
        }

        @Override
        public List<Candidate> listEpisodes(String origin, String id, CancellationToken token) {
            return Collections.emptyList();
        }

        @Override
        public EpisodeSession openSession(String id, CancellationToken token) throws IOException {
            token.throwIfCancelled();
            return new EpisodeSession(id, true, null, null);
        }

        @Override
        public List<DanmuItem> fetchWindow(
                EpisodeSession session, int index, CancellationToken token) throws IOException {
            token.throwIfCancelled();
            requests.add(session.boundEpisodeId + "#" + index);
            if (holdOld && session.boundEpisodeId.equals("old")) {
                oldToken = token;
                oldEntered.countDown();
                try {
                    if (!releaseOld.await(5, TimeUnit.SECONDS))
                        throw new IOException("Held fake request timed out");
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new IOException(error);
                }
                // Deliberately return stale data even after cancellation: the cache must reject it.
            }
            long start = index * 30_000L;
            List<DanmuItem> items = new ArrayList<>();
            items.add(
                    item(session.boundEpisodeId + "#" + index + ":front", start + 1000, 1, "合成前窗"));
            items.add(
                    item(session.boundEpisodeId + "#" + index + ":tail", start + 29000, 1, "合成尾窗"));
            return items;
        }
    }

    private static void idle(DanmuSegmentCache cache) throws Exception {
        if (!cache.awaitIdle(4000)) throw new AssertionError("Fake cache did not settle");
    }

    private static boolean has(List<DanmuItem> items, String id) {
        for (DanmuItem item : items) if (item.id.equals(id)) return true;
        return false;
    }

    private static void requestsAndRewind() throws Exception {
        FakeProvider provider = new FakeProvider();
        try (DanmuSegmentCache cache = new DanmuSegmentCache(provider, 0)) {
            cache.bindSession("episode-1");
            cache.onPlaybackTick(0, true);
            idle(cache);
            check(
                    provider.requests.size() == 1 && provider.requests.contains("episode-1#0"),
                    "First tick fetches only current window");
            cache.onPlaybackTick(17999, true);
            idle(cache);
            check(provider.requests.size() == 1, "Lookahead must wait until prefetch threshold");
            cache.onPlaybackTick(18000, true);
            idle(cache);
            for (int frame = 0; frame < 120; frame++)
                cache.onPlaybackTick(18000 + frame * 16L, true);
            idle(cache);
            check(
                    provider.requests.size() == 2 && provider.requests.contains("episode-1#1"),
                    "Lookahead fetched exactly once");
            cache.onPlaybackTick(30020, true);
            idle(cache);
            check(
                    has(cache.visibleWindowSnapshot(30020), "episode-1#0:tail"),
                    "Window boundary preserves previous tail");
            int before = provider.requests.size();
            cache.onSeekInitiated();
            cache.onSeekSettled(1000);
            idle(cache);
            int rewind = provider.requests.size() - before;
            check(
                    rewind == 0 && has(cache.visibleWindowSnapshot(1000), "episode-1#0:front"),
                    "Cached rewind must avoid provider I/O");
            cache.onSeekInitiated();
            cache.onSeekSettled(61000);
            idle(cache);
            check(
                    provider.requests.size() == 3 && provider.requests.contains("episode-1#2"),
                    "Uncached seek requests target window once");
            metric(
                    "cache_requests",
                    "first30sRequests",
                    before,
                    "cachedRewindRequests",
                    rewind,
                    "afterUncachedSeekRequests",
                    provider.requests.size(),
                    "window0",
                    provider.requests.contains("episode-1#0"),
                    "prefetchedWindow1",
                    provider.requests.contains("episode-1#1"));
        }
    }

    private static void episodeSwitch() throws Exception {
        FakeProvider provider = new FakeProvider();
        provider.holdOld = true;
        AtomicInteger callbacks = new AtomicInteger();
        try (DanmuSegmentCache cache = new DanmuSegmentCache(provider, 0)) {
            cache.setListener(
                    new DanmuSegmentCache.Listener() {
                        @Override
                        public void onWindowReady(int index, int count) {
                            callbacks.incrementAndGet();
                        }

                        @Override
                        public void onSessionReady(boolean segmented) {}

                        @Override
                        public void onError(String message) {
                            throw new AssertionError(message);
                        }
                    });
            cache.bindSession("old");
            cache.onPlaybackTick(0, true);
            if (!provider.oldEntered.await(3, TimeUnit.SECONDS))
                throw new AssertionError("Old fake request did not start");
            cache.bindSession("new");
            cache.onPlaybackTick(0, true);
            provider.releaseOld.countDown();
            idle(cache);
            List<DanmuItem> visible = cache.visibleWindowSnapshot(1000);
            boolean oldVisible = has(visible, "old#0:front");
            check(
                    provider.oldToken.isCancelled(),
                    "Episode switch must cancel old provider request");
            check(
                    "new".equals(cache.getCurrentSession().boundEpisodeId),
                    "Old session cannot replace new episode");
            check(
                    !oldVisible && has(visible, "new#0:front"),
                    "Late old rows cannot enter current cache");
            check(callbacks.get() == 1, "Late old ready callback cannot reach listener");
            metric(
                    "episode_switch",
                    "requests",
                    provider.requests.size(),
                    "oldRequestCancelled",
                    provider.oldToken.isCancelled(),
                    "oldRowsVisible",
                    oldVisible,
                    "readyCallbacks",
                    callbacks.get());
        } finally {
            provider.releaseOld.countDown();
        }
    }

    private static void slowTail() throws Exception {
        FakeProvider provider = new FakeProvider();
        boolean setter = true;
        boolean retained;
        long lifetime = LayoutEngine.computeScrollDurationMs(false, .5f);
        try (DanmuSegmentCache cache = new DanmuSegmentCache(provider, 0)) {
            try {
                DanmuSegmentCache.class
                        .getMethod("setCommentLifetimeMs", long.class)
                        .invoke(cache, lifetime);
            } catch (NoSuchMethodException oldVersion) {
                setter = false;
            }
            cache.bindSession("slow");
            cache.onPlaybackTick(43000, true);
            idle(cache);
            retained = has(cache.visibleWindowSnapshot(43000), "slow#0:tail");
            check(setter, "Current cache must accept actual scroll lifetime");
            check(
                    lifetime > 12000 && retained,
                    "Resume beyond 12s boundary must retain still-visible slow tail");
            check(
                    provider.requests.size() == 2
                            && provider.requests.contains("slow#1")
                            && provider.requests.contains("slow#0"),
                    "Resume fetches current window and surviving previous tail");
            metric(
                    "slow_tail_resume",
                    "lifetimeSetter",
                    setter,
                    "scrollDurationMs",
                    lifetime,
                    "resumeTimelineMs",
                    43000,
                    "tailAgeMs",
                    14000,
                    "previousWindowRequested",
                    provider.requests.contains("slow#0"),
                    "retainedTail",
                    retained,
                    "requests",
                    provider.requests.size());
        }
    }

    private static void seekLifetime() throws Exception {
        FakeProvider provider = new FakeProvider();
        try (DanmuSegmentCache cache = new DanmuSegmentCache(provider, 0)) {
            Method setter;
            try {
                setter = DanmuSegmentCache.class.getMethod("setCommentLifetimeMs", long.class);
            } catch (NoSuchMethodException legacy) {
                if (baseline) return;
                throw legacy;
            }
            setter.invoke(cache, LayoutEngine.computeScrollDurationMs(false, 1.5f));
            cache.bindSession("resume");
            cache.onSeekSettled(38000);
            idle(cache);
            metric("ct69_resume", "requestsAt38s", provider.requests.size());
            check(
                    provider.requests.equals(Collections.singletonList("resume#1")),
                    "Skip expired tail");
            setter.invoke(cache, LayoutEngine.computeScrollDurationMs(false, .5f));
            cache.onPlaybackTick(38000, true);
            idle(cache);
            check(
                    has(cache.visibleWindowSnapshot(38000), "resume#0:tail"),
                    "Slower speed restores the tail");
            setter.invoke(cache, 3800L);
            check(
                    has(cache.visibleWindowSnapshot(32999), "resume#0:tail"),
                    "Keep at least the pin duration");
        }
    }

    private static void sharedLane() {
        // At 1/6 px per ms, 1656 ms of travel fits either side of a 120 px pin with 24 px left.
        for (int fixed : new int[] {4, 5})
            for (boolean pinFirst : new boolean[] {false, true}) {
                for (int delta : new int[] {-1, 0, 1}) {
                    int at = (pinFirst ? 2344 : 3384) + delta;
                    List<DanmuItem> pair = new ArrayList<>();
                    pair.add(item("first", 0, pinFirst ? fixed : 1, "甲"));
                    pair.add(item("second", at, pinFirst ? 1 : fixed, "乙"));
                    LayoutEngine e = new LayoutEngine();
                    for (int t : new int[] {0, 2000, at, (pinFirst ? 4000 : 5040) - 1}) {
                        e.step(
                                t, pair, 720, 405, 22, 0, 56, 1, 1, 120, 5040, true, true, true,
                                s -> 120);
                        if (t < at) continue;
                        check(
                                e.getActiveCount() == (delta < 0 ? 1 : 2),
                                "One millisecond clearance boundary");
                        if (e.getActiveCount() == 2)
                            check(
                                    Math.abs(e.getSlots()[0].x - e.getSlots()[1].x) >= 143.99,
                                    "Pin clearance");
                    }
                }
            }
    }

    public static void main(String[] args) throws Exception {
        baseline = args.length > 0 && args[0].equals("--baseline");
        denseReplay();
        idTableChecks();
        filterRelaxation();
        mixedAreas();
        timeline("phone_inline", 720, 405);
        timeline("tablet_fullscreen", 1280, 720);
        requestsAndRewind();
        episodeSwitch();
        slowTail();
        seekLifetime();
        sharedLane();
        metric("summary", "assertions", assertions, "baselineDeviations", baselineDeviations);
        System.out.println(
                baseline
                        ? "BASELINE METRICS ONLY"
                        : "PASS CT41 MOBILE OFFLINE CHECKS (" + assertions + " assertions)");
    }
}
