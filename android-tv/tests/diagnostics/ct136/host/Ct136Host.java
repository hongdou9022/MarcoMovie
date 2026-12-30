// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import static com.cloud.movie.tv.Ct136Data.require;

import com.cloud.movie.tv.Ct136Data.Row;
import com.cloud.movie.tv.Ct136Data.Window;
import com.cloud.movie.tv.DanmuProvider.DanmuItem;
import com.cloud.movie.tv.DanmuSegmentCache.ActiveSlot;
import com.cloud.movie.tv.DanmuSegmentCache.LayoutEngine;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;

public final class Ct136Host {
    private static Row observed(int stamp, int slot, int ink) {
        Row row = new Row(stamp);
        row.slot = slot;
        row.ink = ink;
        return row;
    }

    // Reproduce the old probe's final-clock race against the production layout.
    // Approximate the QA font widths, not Android rasterization or system callbacks.
    private static void endOfMinute(Ct136Data data, int hz, float speed, boolean classic,
            int expected, int extraId) {
        LayoutEngine layout = new LayoutEngine();
        float px = classic ? 35 : 42;
        int digit = classic ? 20 : 24;
        ArrayList<DanmuItem> items = new ArrayList<>();
        for (int i = 0; i < data.rows.length; i++) {
            String text = Ct136Data.text(data.target(i, classic, px), px, digit);
            items.add(new DanmuItem(Integer.toString(i), data.rows[i][0], 1, 0xffffff, text));
        }
        Collections.sort(items, (a, b) -> Long.compare(a.timeMs, b.timeMs));
        Ct136Data.Ticks ticks = new Ct136Data.Ticks(hz, speed);
        boolean[] seen = new boolean[items.size()];
        int unique = 0;
        for (;;) {
            boolean measured = ticks.advance();
            if (!measured) {
                require(unique == expected && !seen[extraId], "pre-endpoint admissions");
                require(ticks.at < data.rows[extraId][0], "exclusive endpoint leaked into clock");
            }
            // One extra layout pass at the old out-of-range position is a negative control.
            int at = measured ? ticks.at : 60000;
            layout.step(at, items, 1920, 1080, px, 0, 77, classic ? 1f : .75f, classic ? 12 : 10,
                    64, LayoutEngine.computeScrollDurationMs(true, 1.25f), true, true, true,
                    s -> s.endsWith("0") ? (s.length() - 1) * px + digit : s.length() * px);
            for (ActiveSlot slot : layout.getSlots()) {
                if (!slot.active || slot.x >= 1920 || slot.x + slot.widthPx <= 0
                        || slot.y <= 0 || slot.y >= 1080) continue;
                int id = Integer.parseInt(slot.id);
                require(at >= data.rows[id][0], "early admission");
                if (!seen[id]) {
                    seen[id] = true;
                    unique++;
                }
            }
            require(layout.getVisibleAdmissions() == unique, "actual repeat admission");
            if (!measured) break;
        }
        require(unique == expected + 1 && seen[extraId], "extra pass must admit one new ID");
        System.out.println("PASS CT136 host layout " + data.name + " hz=" + hz + " speed=" + speed
                + " lastMs=" + ticks.at + " unique=" + expected + " extraAt60000=" + extraId);
    }

    public static void main(String[] args) throws Exception {
        Ct136Data[] data;
        try (InputStream input = new FileInputStream(args[0])) { data = Ct136Data.read(input); }
        int count = 0, historical = 0;
        for (boolean enabled : Ct136Data.selection("all")) require(enabled, "all");
        for (Ct136Data sample : data) {
            if (sample.historicalPx) historical++;
            for (int i = 0; i < sample.rows.length; i++) {
                count++;
                for (float full : new float[]{42, 35}) {
                    String text = Ct136Data.text(sample.target(i, full == 35, full), full, full / 2);
                    require(!text.isEmpty() && text.matches("测*0?"), "placeholder");
                }
            }
        }
        require(data.length == 10 && count == 3772 && historical == 2, "fixture coverage");
        require(data[4].target(0, false, 42) == 882 && data[4].target(0, true, 35) == 735
                && data[0].target(0, false, 42) == 231, "input units");
        boolean[] selected = Ct136Data.selection("upper,drama30");
        for (int i = 0; i < selected.length; i++) require(selected[i] == (i == 2 || i == 8), "selection");
        for (String bad : new String[]{"", "upper,upper", "unused", "upper,"}) {
            boolean rejected = false;
            try { Ct136Data.selection(bad); } catch (AssertionError expected) { rejected = true; }
            require(rejected, "bad sample");
        }
        for (int hz : new int[]{10, 15, 30, 60}) for (float speed : new float[]{1f, 1.5f}) {
            int step = Ct136Data.stepBound(hz, speed);
            int frames = (int) (60 * hz / speed), prior = -1;
            Ct136Data.Ticks ticks = new Ct136Data.Ticks(hz, speed);
            for (int i = 0; i < frames; i++) {
                require(ticks.advance(), "lost frame");
                int ms = ticks.at;
                require(ms > prior && ms - prior <= step, "frame step");
                if (i == frames / 2) require(ms == 30000, "window boundary");
                prior = ms;
            }
            require(prior < 60000 && !ticks.advance() && !ticks.advance()
                    && ticks.at == prior && ticks.frames == frames, "clock must hold the last sampled position");
            Window a = new Window(0), b = new Window(30000);
            a.add(observed(29990, 30010, 30020), step);
            require(a.firstInk == 30020 && a.maxWait == 30, "cross-window attribution");
            b.add(observed(30000, 30000, 30600 + step), step);
            b.add(observed(31000, 31001, 31601 + step), step);
            b.add(observed(32000, 32001, -1), step);
            b.add(observed(33000, 32999, 33000), step);
            b.add(observed(59999, -1, -1), step);
            require(b.slots == 4 && b.ink == 3 && b.late == 1 && b.tail == 1 && b.early == 1
                    && b.report(600000).contains("missing=2 noSlot=1 noInk=1"), "window accounting");
        }
        endOfMinute(data[2], 10, 1f, false, 349, 346);
        endOfMinute(data[2], 60, 1f, false, 349, 346);
        endOfMinute(data[8], 60, 1.5f, true, 393, 473);
        System.out.println("PASS CT136 host only: 10 samples, 3772 rows, 8 time grids, counters. No Android pixels.");
    }
}
