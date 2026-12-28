// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie;

import com.cloud.movie.DanmuProvider.BlockFilter;
import com.cloud.movie.DanmuProvider.DanmuItem;
import com.cloud.movie.DanmuSegmentCache.ActiveSlot;
import com.cloud.movie.DanmuSegmentCache.LayoutEngine;
import com.cloud.movie.DanmuSegmentCache.TextWidthMeasurer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Synthetic media clock. No source, Android or network dependencies. */
public final class MobileDanmuCt100Checks {
    private static boolean baseline;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static final class Feed extends ArrayList<DanmuItem> implements TextWidthMeasurer {
        int reads, measures;
        float width = 120;

        @Override
        public DanmuItem get(int index) {
            reads++;
            return super.get(index);
        }

        @Override
        public float measureWidth(String text) {
            measures++;
            return text.equals("zero") ? 0 : width;
        }

        void put(String id, int ms, int mode) {
            add(new DanmuItem(id, ms, mode, 0x66ccff, id));
        }
    }

    private static final class Replay {
        final LayoutEngine engine = new LayoutEngine();
        final Feed feed = new Feed();
        final Map<String, Integer> pins = new HashMap<>();
        final Set<String> scrolls = new HashSet<>();
        final ArrayList<ActiveSlot> drawn = new ArrayList<>();
        final int w, h, lines;
        int ceiling, cap = 120;
        long travel = 6000;
        boolean top = true, bottom = true;
        BlockFilter filter = BlockFilter.EMPTY;

        Replay(int w) {
            this.w = w;
            h = w == 720 ? 405 : 720;
            ceiling = h * 3 / 4;
            lines = w == 720 ? 10 : 14;
        }

        void frame(int ms) {
            feed.reads = 0;
            int count =
                    engine.step(
                            ms,
                            feed,
                            w,
                            h,
                            21,
                            0,
                            h - ceiling,
                            1,
                            14,
                            cap,
                            travel,
                            true,
                            top,
                            bottom,
                            feed,
                            filter);
            check(feed.reads <= feed.size(), "rescanned candidates");
            drawn.clear();
            for (ActiveSlot a : engine.getSlots()) {
                if (!a.active) continue;
                check(a.y > 0 && a.y + 5 <= ceiling && a.lane < lines, "subtitle overlap");
                check(a.startMs <= ms && ms < a.startMs + a.durationMs, "lifetime");
                for (ActiveSlot b : drawn) {
                    check(!b.id.equals(a.id), "duplicate");
                    if (a.lane == b.lane)
                        check(
                                Math.max(a.x - b.x - b.widthPx, b.x - a.x - a.widthPx) >= 23.99,
                                "collision at " + ms + " " + a.id + " " + b.id);
                }
                drawn.add(a);
                if (a.mode == 1) {
                    if (a.x < w && a.x + a.widthPx > 0) scrolls.add(a.id);
                } else {
                    check(
                            a.durationMs == 4000
                                    && a.rgbColor == 0x66ccff
                                    && a.x == (w - a.widthPx) / 2,
                            "fixed style or duration");
                    check(a.mode == 5 ? top : bottom, "disabled pin");
                    pins.putIfAbsent(a.id, ms);
                }
            }
            check(
                    drawn.size() == count && count == engine.getActiveCount() && count <= cap,
                    "item cap");
        }

        void fill(int count) {
            for (int i = 0; i < count; i++) {
                int ms = 29060 - (count - 1 - i) * (w == 720 ? 80 : 40);
                feed.put("s" + i, ms, 1);
                frame(ms);
            }
            check(drawn.size() == count, "full lanes");
        }
    }

    private static void boundary(int w, int mode) {
        Replay r = new Replay(w);
        r.fill(r.lines);
        r.feed.put("pin", 29980, mode);
        for (int ms = 29980; ms <= 33980; ms += 20) {
            r.frame(ms);
            int moving = 0;
            for (ActiveSlot a : r.drawn) {
                if (a.mode == 1) {
                    check(a.id.equals("s" + a.lane), "moved a displayed comment");
                    moving++;
                } else check(a.startMs == 29980 && ms < 33980, "changed pin timestamp");
            }
            check(moving == r.lines, "evicted a displayed comment");
        }
        check(r.feed.measures == r.lines + 1, "repeat measurement");
        Integer first = r.pins.get("pin");
        r.pins.clear();
        r.frame(31000); // backward time jump, same snapshot
        int rewind = r.pins.size();
        r.engine.reset();
        r.pins.clear();
        r.frame(31000);
        check(r.pins.size() == rewind, "inconsistent rewind");
        System.out.printf(
                "w=%d mode=%d full=%d first=%s rewind=%d%n", w, mode, r.lines, first, rewind);
        check(
                baseline
                        ? first == null && rewind == 0
                        : Integer.valueOf(w == 720 ? 32380 : 32160).equals(first) && rewind == 1,
                "full-lane admission");

        Replay spare = new Replay(w);
        spare.fill(spare.lines - 1);
        spare.feed.put("pin", 29980, mode);
        spare.frame(29980);
        check(spare.pins.size() == 1 && spare.drawn.size() == spare.lines, "spare row");
    }

    private static void continuous(int w, boolean withPins) {
        Replay r = new Replay(w);
        r.feed.width = 180;
        r.travel = 5040;
        for (int t = 0; t < 30000; t += 20) {
            if (t % 40 == 0) r.feed.put("s" + t, t, 1);
            if (withPins && (t == 8020 || t == 16020 || t == 24020))
                r.feed.put("p" + t, t, t == 16020 ? 4 : 5);
            r.frame(t);
        }
        System.out.printf(
                "w=%d stream=%s scroll=%d pins=%s measures=%d%n",
                w, withPins ? "mixed" : "pure", r.scrolls.size(), r.pins, r.feed.measures);
        check(r.feed.measures == r.feed.size(), "nonlinear measuring");
        check(r.pins.size() == (withPins && !baseline ? 3 : 0), "continuous starvation");
        check(
                r.scrolls.size()
                        == (withPins && !baseline
                                ? (w == 720 ? 254 : 574)
                                : (w == 720 ? 260 : 586)),
                "rolling density");
    }

    // CT99's regular profile, without the provider. Continue playing after 29,980 and
    // after seeking to 31,000, both beyond the original single-frame observations.
    private static void regular(int w) {
        Replay r = new Replay(w);
        r.feed.put("open", 200, 5);
        for (int i = 0; i < 358; i++)
            r.feed.put("r" + i, 500 + i * 80, i == 20 || i == 110 || i == 210 ? 4 : 1);
        r.feed.put("tail", 29980, 4);
        r.feed.put("next", 30000, 5);
        for (int t : new int[] {30020, 31000, 32000}) r.feed.put("s" + t, t, 1);
        for (int t = 0; t < 30000; t += 20) r.frame(t);
        System.out.printf("w=%d regular scroll=%d pin=%s%n", w, r.scrolls.size(), r.pins);
        check(
                r.scrolls.size() == (w == 720 ? (baseline ? 275 : 270) : 355)
                        && r.pins.size() == (w == 720 ? (baseline ? 1 : 4) : 5),
                "regular first window");
        for (int t = 30000; t <= 34000; t += 20) r.frame(t);
        Integer tail = r.pins.get("tail");
        r.pins.clear();
        r.engine.reset();
        r.feed.removeIf(item -> item.timeMs < 25000);
        for (int t = 31000; t <= 34000; t += 20) r.frame(t);
        Integer rewind = r.pins.get("tail");
        System.out.printf("w=%d regular tail=%s rewind=%s%n", w, tail, rewind);
        if (w == 720 && baseline) check(tail == null && rewind == null, "missing original pin");
        else
            check(
                    Integer.valueOf(w == 720 ? 32140 : 29980).equals(tail)
                            && Integer.valueOf(w == 720 ? 32220 : 31000).equals(rewind),
                    "tail lifetime");
    }

    private static void burst(int w, int mode) {
        Replay r = new Replay(w);
        for (int i = 0; i < 1500; i++) r.feed.put("s" + i, 0, 1);
        for (int i = 0; i < 1500; i++) r.feed.put("p" + i, 0, mode);
        for (int t = 0; t <= 4000; t += 20) r.frame(t);
        check(
                r.pins.size() == (baseline ? 0 : 1) && r.scrolls.size() + r.pins.size() == r.lines,
                "at most one contested row");
        check(r.feed.measures == 3000, "burst remeasured");

        // The displaced slow, wide scroll would otherwise block entry well past pin expiry.
        Replay slow = new Replay(w);
        slow.travel = 15200;
        slow.feed.width = w;
        for (int i = 0; i < slow.lines; i++) slow.feed.put("wide" + i, 0, 1);
        slow.feed.put("pin", 0, mode);
        slow.frame(0);
        slow.frame(2000);
        slow.feed.width = 120;
        slow.feed.put("reuse", 4000, 1);
        slow.frame(4000);
        int reused = -1;
        for (ActiveSlot a : slow.drawn) if (a.id.equals("reuse")) reused = a.lane;
        check(reused == (baseline ? -1 : mode == 5 ? 0 : slow.lines - 1), "phantom scroll");
    }

    private static void guards(int w) {
        for (String change :
                new String[] {
                    "subtitle", "disable", "filter", "reset", "cap", "lowerCap", "zero", "blocked"
                }) {
            Replay r = new Replay(w);
            r.fill(r.lines);
            BlockFilter block = BlockFilter.compile(Collections.singletonList("pin"));
            if (change.equals("blocked")) r.filter = block;
            if (change.equals("cap")) r.cap = r.lines;
            r.feed.put(change.equals("zero") ? "zero" : "pin", 29980, 4);
            r.frame(29980);
            if (change.equals("lowerCap")) r.cap = r.lines;
            if (change.equals("filter")) {
                r.filter = block;
                r.engine.onBlockFilterChanged(block);
            }
            if (change.equals("reset")) {
                r.engine.reset();
                r.feed.clear();
            }
            for (int ms = 30000; ms <= 34000; ms += 20) {
                r.ceiling = change.equals("subtitle") && ms < 30200 ? 25 : r.h * 3 / 4;
                r.bottom = !change.equals("disable") || ms >= 30200;
                r.frame(ms);
            }
            check(r.pins.isEmpty(), "stale or ineligible pin after " + change);
        }

        // Equal release times prefer the bottom edge. A subtitle takes just those lower
        // lanes, either while waiting or after admission. Restoring space cannot replay IDs.
        for (boolean before : new boolean[] {true, false}) {
            Replay r = new Replay(w);
            for (int i = 0; i < r.lines; i++) r.feed.put("s" + i, 0, 1);
            r.frame(0);
            r.feed.put("pin", 1600, 4);
            r.frame(1600);
            int due = w == 720 ? 4029 : 3618;
            if (!before) {
                r.frame(due);
                check(r.pins.size() == (baseline ? 0 : 1), "release time");
                r.frame(due - 1);
                check(r.drawn.size() == r.lines, "jitter exposes pin before clearance");
                r.frame(due);
                r.pins.clear();
            }
            r.ceiling = 180;
            r.frame(before ? 1700 : due + 20);
            check(r.drawn.size() == 6, "keep upper lanes");
            r.ceiling = r.h * 3 / 4;
            r.feed.put("new", 4400, 5);
            r.frame(4400);
            check(r.pins.size() == 1 && r.pins.containsKey("new"), "subtitle restoration");
        }
    }

    // MobileInlinePlayer's 16:9 video layer after top inset removal, outside PiP.
    private static void smallArea(int mode) {
        for (int density : new int[] {1, 2, 3}) {
            LayoutEngine e = new LayoutEngine();
            Feed f = new Feed();
            f.put("one", 0, mode);
            int w = 320 * density, h = 180 * density;
            float size = 30 * density, large = size * 1.5f;
            float bottom = h * .14f;
            check(
                    e.step(0, f, w, h, size, 0, bottom, .25f, 14, 120, 6000, true, true, true, f)
                            == 1,
                    "normal font still fits");
            int count =
                    e.step(20, f, w, h, large, 0, bottom, .25f, 14, 120, 6000, true, true, true, f);
            if (density == 2)
                System.out.printf(
                        "quarter mode=%d available=90 pitch=%.1f active=%d%n",
                        mode, large * LayoutEngine.LINE_HEIGHT_FACTOR, count);
            check(count == (baseline ? 1 : 0), "large font exceeds selected quarter");
            if (baseline) check(e.getSlots()[0].y + large * .22f > h / 4f, "baseline ink proxy");
            else check(f.measures == 1, "measured in unusable area");
            check(
                    e.step(40, f, w, h, large, 0, bottom, .5f, 14, 120, 6000, true, true, true, f)
                            == 1,
                    "half fits enlarged font");
            check(
                    e.step(
                                    60,
                                    f,
                                    240 * density,
                                    135 * density,
                                    size,
                                    0,
                                    19 * density,
                                    .25f,
                                    14,
                                    120,
                                    6000,
                                    true,
                                    true,
                                    true,
                                    f)
                            == (baseline ? 1 : 0),
                    "narrow inline layer");
            check(
                    e.step(80, f, w, h, size, 0, bottom, .25f, 14, 120, 6000, true, true, true, f)
                            == 1,
                    "geometry restored");
            check(
                    e.step(
                                    100,
                                    f,
                                    w,
                                    h,
                                    size,
                                    12 * density,
                                    bottom,
                                    .25f,
                                    14,
                                    120,
                                    6000,
                                    true,
                                    true,
                                    true,
                                    f)
                            == (baseline ? 1 : 0),
                    "heading reduces quarter");
            if (!baseline) {
                check(
                        e.step(
                                        120, f, w, h, size, 0, bottom, .25f, 14, 120, 6000, true,
                                        true, true, f)
                                == 0,
                        "retired ID must not replay on inset change");
                f.put("two", 140, mode);
                check(
                        e.step(
                                                140, f, w, h, size, 0, bottom, .25f, 14, 120, 6000,
                                                true, true, true, f)
                                        == 1
                                && e.getSlots()[0].id.equals("two"),
                        "freed first row");
            }
            check(
                    e.step(
                                    160,
                                    f,
                                    w,
                                    h,
                                    size,
                                    0,
                                    140 * density,
                                    1,
                                    14,
                                    120,
                                    6000,
                                    true,
                                    true,
                                    true,
                                    f)
                            == 0,
                    "subtitle leaves only 40dp");
        }
        check(LayoutEngine.computeMaxRows(284, 0, 40, .25f, 50, 14) == 1, "exact fit");
        check(
                LayoutEngine.computeMaxRows(283, 0, 40, .25f, 50, 14) == (baseline ? 1 : 0),
                "fractional shortfall");
        check(LayoutEngine.computeMaxRows(360, 0, 50.4f, 1, 24, 14) == 9, "default 12sp full");
    }

    private static void allocation() {
        java.lang.management.ThreadMXBean bean =
                java.lang.management.ManagementFactory.getThreadMXBean();
        if (!(bean instanceof com.sun.management.ThreadMXBean)
                || !((com.sun.management.ThreadMXBean) bean).isThreadAllocatedMemorySupported()) {
            System.out.println("Allocation counters unavailable");
            return;
        }
        com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) bean;
        mx.setThreadAllocatedMemoryEnabled(true);
        long tid = Thread.currentThread().getId();
        Replay r = new Replay(720);
        r.fill(r.lines);
        r.feed.put("pin", 29980, 5);
        int[] times = {29060, 29980, 30000, 32380, 32360, 32380, 33980};
        long before = 0;
        for (int pass = 0; pass < 2000; pass++) {
            if (pass == 1000) before = mx.getThreadAllocatedBytes(tid);
            r.engine.reset();
            for (int t : times)
                r.engine.step(
                        t,
                        r.feed,
                        r.w,
                        r.h,
                        21,
                        0,
                        r.h - r.ceiling,
                        1,
                        14,
                        120,
                        r.travel,
                        true,
                        true,
                        true,
                        r.feed);
        }
        long bytes = mx.getThreadAllocatedBytes(tid) - before;
        System.out.printf("7000 steps including contention and jitter: %d bytes%n", bytes);
        check(bytes == 0, "heap allocation in layout");
    }

    public static void main(String[] args) {
        baseline = args.length == 1 && args[0].equals("--baseline");
        for (int mode : new int[] {5, 4, 1}) smallArea(mode);
        for (int w : new int[] {720, 1280}) {
            for (int mode : new int[] {4, 5}) {
                boundary(w, mode);
                burst(w, mode);
            }
            continuous(w, false);
            continuous(w, true);
            regular(w);
            guards(w);
        }
        allocation();
        System.out.println(baseline ? "PASS CT100 baseline reproductions" : "PASS CT100 mobile");
    }
}
