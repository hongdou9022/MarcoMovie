// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie;

import java.util.ArrayList;
import java.util.List;

/** Source cohorts and viewport observations use different half-minute boundaries. */
final class Draw136Stats {
    static final int HALF = 30000, TAIL = 1000;
    static final class Window {
        int raw, blocked, firstEligibleMs = -1, waterIds, peak, inkIds, firstInkMs = -1, firstInkDrawUs = -1;
        int firstNewMs = -1, late, spill, miss, early, maxLagMs = -1;
    }

    static final class Row {
        final int time, width;
        final boolean blocked;
        final String text;
        int waterMask, inkMask, first = -1;
        Row(int time, int width, boolean blocked) {
            this.time = time;
            this.width = width;
            this.blocked = blocked;
            // The fixture used 24 px for a full cell and 12 for an ASCII cell.
            StringBuilder s = new StringBuilder(blocked ? "乙" : "甲");
            for (int i = 1; i < width / 24; i++) s.append('甲');
            if (width % 24 != 0) s.append('0');
            text = new String(s); // Distinct identity even for repeated text of the same width.
        }
    }

    final List<Row> rows = new ArrayList<>();
    final Window[] windows = {new Window(), new Window()};
    int at, peakNow, inkRows, frames;

    Row add(int time, int width, boolean blocked) {
        if (time < 0 || time >= 2 * HALF || width < 24 || width % 12 != 0)
            throw new IllegalArgumentException("fixture row");
        Row row = new Row(time, width, blocked);
        rows.add(row);
        Window w = windows[time / HALF];
        w.raw++;
        if (blocked) w.blocked++;
        else if (w.firstEligibleMs < 0) w.firstEligibleMs = time % HALF;
        return row;
    }

    void begin(int ms) {
        if (ms < 0 || (frames != 0 && ms <= at)) throw new IllegalArgumentException("nonmonotonic");
        at = ms;
        frames++;
        peakNow = 0;
    }

    void visible(Row row) {
        if (row.blocked) throw new AssertionError("blocked slot");
        int half = at / HALF;
        if (half >= 2) return;
        Window w = windows[half];
        w.peak = Math.max(w.peak, ++peakNow);
        if ((row.waterMask & (1 << half)) == 0) w.waterIds++;
        row.waterMask |= 1 << half;
    }

    boolean needsPixel(Row row) {
        if (row.blocked) throw new AssertionError("blocked draw");
        int half = at / HALF;
        return half < 2 ? (row.inkMask & (1 << half)) == 0 : row.first < 0;
    }

    void pixel(Row row) {
        if (!needsPixel(row)) return;
        int half = at / HALF;
        if (half < 2) {
            Window w = windows[half];
            if (w.inkIds++ == 0) w.firstInkMs = at % HALF;
            row.inkMask |= 1 << half;
        }
        if (row.first < 0) {
            row.first = at;
            inkRows++;
            int source = row.time / HALF;
            Window w = windows[source];
            int lag = at - row.time;
            if (lag < 0) w.early++;
            if (lag > 600) w.late++;
            if (source != half) w.spill++;
            if (w.firstNewMs < 0) w.firstNewMs = at - source * HALF;
            w.maxLagMs = Math.max(w.maxLagMs, lag);
        }
    }

    void endFrame(int drawUs) {
        if (at < 2 * HALF) {
            Window w = windows[at / HALF];
            if (w.firstInkMs >= 0 && w.firstInkDrawUs < 0) w.firstInkDrawUs = drawUs;
        }
    }

    void finish() {
        for (Row row : rows)
            if (!row.blocked && row.first < 0) windows[row.time / HALF].miss++;
    }
}
