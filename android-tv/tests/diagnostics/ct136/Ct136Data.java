// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONObject;

/** Shared input validation and counters. No Android or rendering substitutes on the host. */
final class Ct136Data {
    static final String[] NAMES = {"issue1", "issue2", "upper", "lower", "issue1px",
            "drama0", "drama10", "drama20", "drama30", "drama0px"};
    static final String ASSET = "ct136-tv.json";
    final String name;
    final int minute;
    final boolean historicalPx;
    final int[][] rows;

    static void require(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }

    static Ct136Data[] read(InputStream input) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] chunk = new byte[4096];
        for (int n; (n = input.read(chunk)) != -1;) bytes.write(chunk, 0, n);
        JSONArray json = new JSONArray(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
        require(json.length() == NAMES.length, "sample count");
        Ct136Data[] result = new Ct136Data[NAMES.length];
        for (int i = 0; i < result.length; i++) result[i] = new Ct136Data(i, json.getJSONObject(i));
        return result;
    }

    private Ct136Data(int index, JSONObject sample) throws Exception {
        name = NAMES[index];
        historicalPx = name.endsWith("px");
        String[] labels = {"20261022第1期", "20261022第2期", "20261029第3期上", "20261029第3期下",
                "20261022第1期"};
        minute = sample.getInt("minuteMs");
        require(sample.getString("label").equals(index < labels.length ? labels[index] : "第1集")
                && minute == (index >= 6 && index <= 8 ? (index - 5) * 600000 : 0), "sample order");
        JSONArray source = sample.getJSONArray("rows");
        rows = new int[source.length()][historicalPx ? 3 : 2];
        int[] count = new int[2];
        for (int i = 0; i < rows.length; i++) {
            JSONArray r = source.getJSONArray(i);
            require(r.length() == rows[i].length, "row shape");
            for (int j = 0; j < r.length(); j++) rows[i][j] = r.getInt(j);
            int stamp = rows[i][0];
            require(stamp >= 0 && stamp < 60000, "stamp");
            count[stamp / 30000]++;
        }
        JSONArray valid = sample.getJSONArray("valid");
        for (int i = 0; i < 2; i++) require(count[i] > 0 && count[i] == valid.getInt(i), "window count");
    }

    static boolean[] selection(String names) {
        boolean[] selected = new boolean[NAMES.length];
        if ("all".equals(names)) Arrays.fill(selected, true);
        else for (String s : names.split(",", -1)) {
            int i = Arrays.asList(NAMES).indexOf(s);
            require(i >= 0 && !selected[i], "unknown or duplicate sample");
            selected[i] = true;
        }
        return selected;
    }

    static int mediaMs(int frame, int hz, float speed) {
        return Math.round(Math.round(frame * 1000f / hz) * speed);
    }

    // The View reads this clock even between batches. Never publish the exclusive
    // endpoint as a media position when there is no corresponding bitmap frame.
    static final class Ticks {
        final int hz;
        final float speed;
        int frames, at;

        Ticks(int hz, float speed) { this.hz = hz; this.speed = speed; }

        boolean advance() {
            int next = mediaMs(frames, hz, speed);
            if (next >= 60000) return false;
            at = next;
            frames++;
            return true;
        }
    }

    static int stepBound(int hz, float speed) {
        return (int) Math.ceil(Math.ceil(1000d / hz) * speed);
    }

    float target(int id, boolean classic, float px) {
        return historicalPx ? rows[id][classic ? 2 : 1] : rows[id][1] * px / 2f;
    }

    // Use only two placeholder glyphs. The production Paint still measures each resulting string.
    static String text(float target, float full, float digit) {
        require(full > 0 && digit > 0 && target > 0 && target <= full * 256, "font or target");
        int count = (int) (target / full);
        float residual = target - count * full;
        boolean suffix = residual > digit / 2f;
        if (residual > (digit + full) / 2f) {
            count++;
            suffix = false;
        }
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < count; i++) builder.append('测');
        if (suffix || count == 0) builder.append('0');
        return builder.toString();
    }

    static final class Row {
        final int stamp;
        int slot = -1, ink = -1;
        float width;
        Row(int stamp) { this.stamp = stamp; }
    }

    static final class Window {
        final int start;
        int valid, slots, ink, firstSlot = -1, firstInk = -1, tail, early, late, maxWait = -1;

        Window(int start) { this.start = start; }

        void add(Row row, int step) {
            require(row.stamp >= start && row.stamp < start + 30000, "wrong window");
            valid++;
            if (row.slot >= 0) {
                slots++;
                if (row.slot < row.stamp) early++;
                if (firstSlot == -1 || row.slot < firstSlot) firstSlot = row.slot;
            }
            if (row.ink < 0) {
                if (row.stamp >= 60000 - 600 - step) tail++;
                return;
            }
            require(row.slot >= 0 && row.ink >= row.slot, "pixels without slot");
            ink++;
            if (firstInk == -1 || row.ink < firstInk) firstInk = row.ink;
            int wait = row.ink - row.stamp;
            if (wait > 600 + step) late++;
            maxWait = Math.max(maxWait, wait);
        }

        String report(int minute) {
            return "startMs=" + (minute + start) + " valid=" + valid + " slots=" + slots + " ink=" + ink
                    + " missing=" + (valid - ink) + " noSlot=" + (valid - slots) + " noInk=" + (slots - ink)
                    + " tailMissing=" + tail + " firstSlotMs=" + (firstSlot < 0 ? -1 : firstSlot - start)
                    + " firstInkMs=" + (firstInk < 0 ? -1 : firstInk - start)
                    + " early=" + early + " late=" + late + " maxWaitMs=" + maxWait;
        }
    }
}
