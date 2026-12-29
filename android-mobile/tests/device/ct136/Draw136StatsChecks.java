// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie;

import com.cloud.movie.Draw136Stats.Row;
import com.cloud.movie.Draw136Stats.Window;

/** Only checks accounting. This class is not included in the instrumentation. */
public final class Draw136StatsChecks {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) {
        Draw136Stats stats = new Draw136Stats();
        Row carried = stats.add(29000, 36, false);
        Row spill = stats.add(29999, 36, false);
        Row missed = stats.add(30000, 24, false);
        Row blocked = stats.add(30000, 24, true);
        Row tail = stats.add(59993, 48, false);
        check(carried.text.equals(spill.text) && carried.text != spill.text);
        stats.begin(29600);
        stats.visible(carried);
        stats.pixel(carried);
        stats.pixel(carried);
        check(!stats.needsPixel(carried));
        stats.endFrame(27);
        stats.begin(30000);
        check(stats.needsPixel(carried));
        stats.visible(carried);
        stats.visible(missed);
        stats.pixel(carried);
        stats.endFrame(31);
        stats.begin(30600);
        stats.visible(spill);
        stats.pixel(spill);
        stats.endFrame(43);
        stats.begin(60120);
        stats.pixel(tail);
        stats.finish();
        Window a = stats.windows[0], b = stats.windows[1];
        check(a.raw == 2 && a.waterIds == 1 && a.inkIds == 1 && a.peak == 1 && a.miss == 0);
        check(a.firstInkMs == 29600 && a.firstInkDrawUs == 27 && a.maxLagMs == 601);
        check(a.firstEligibleMs == 29000 && b.firstEligibleMs == 0);
        check(a.late == 1 && a.spill == 1 && a.early == 0);
        check(b.raw == 3 && b.blocked == 1 && b.waterIds == 3 && b.inkIds == 2 && b.peak == 2);
        check(b.firstInkMs == 0 && b.firstInkDrawUs == 31 && b.firstNewMs == 30120);
        check(b.late == 0 && b.spill == 1 && b.miss == 1 && stats.inkRows == 3);
        boolean rejected = false;
        try { stats.pixel(blocked); } catch (AssertionError expected) { rejected = true; }
        check(rejected);
        Draw136Stats early = new Draw136Stats();
        early.begin(0);
        early.pixel(early.add(1, 24, false));
        check(early.windows[0].early == 1);
        System.out.println("PASS offline stats: duplicate text, carry, late, miss, tail, blocked, early");
    }
}
