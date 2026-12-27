// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie;

import java.util.Locale;

/** An immutable, bounded palette. Only user input or config changes parse text, never a frame. */
final class DanmuColors {
    static final int ORIGINAL = 0, SOLID = 1, ROTATE = 2, GRADIENT = 3;
    static final DanmuColors DEFAULT =
            new DanmuColors(ORIGINAL, new int[] {0xffffd76a, 0xff77ead3, 0xff99baff, 0xffff98d4});
    final int mode;
    final String hex;
    private final int[] stops;
    private final int gradientOutline;

    private DanmuColors(int mode, int[] colors) {
        this.mode = mode;
        stops = colors;
        StringBuilder out = new StringBuilder();
        for (int color : colors) {
            if (out.length() > 0) out.append(" ");
            out.append(String.format(Locale.ROOT, "#%06X", color & 0xffffff));
        }
        hex = out.toString();
        int brightest = 0;
        for (int stop : stops) brightest = Math.max(brightest, brightness(stop));
        gradientOutline = brightest < 105000 ? 0xffffff : 0;
    }

    static DanmuColors parse(int mode, String text) {
        if (mode < ORIGINAL || mode > GRADIENT || text == null || text.length() > 96) return null;
        String[] fields = text.trim().split("[,，;；\\s]+", -1);
        if (fields.length > 6 || (mode >= ROTATE && fields.length < 2)) return null;
        int[] stops = new int[fields.length];
        for (int i = 0; i < fields.length; i++) {
            String field = fields[i];
            if (field.startsWith("#")) field = field.substring(1);
            if (!field.matches("[A-Fa-f0-9]{6}")) return null;
            stops[i] = 0xff000000 | Integer.parseInt(field, 16);
        }
        return new DanmuColors(mode, stops);
    }

    static DanmuColors restore(int mode, String hex) {
        DanmuColors parsed = parse(mode, hex);
        return parsed == null ? DEFAULT : parsed;
    }

    DanmuColors withMode(int next) {
        if (next == SOLID && stops.length > 1) {
            return new DanmuColors(next, new int[] {stops[0]});
        }
        if (next >= ROTATE && stops.length < 2)
            return new DanmuColors(
                    next, new int[] {stops[0], stops[0] == 0xff77ead3 ? 0xffff98d4 : 0xff77ead3});
        return new DanmuColors(next, stops);
    }

    int color(int source, int ordinal) {
        if (mode == ORIGINAL) return source | 0xff000000;
        if (mode == ROTATE) return stops[(ordinal & Integer.MAX_VALUE) % stops.length];
        return mode == SOLID ? stops[0] : 0xffffffff;
    }

    private static int brightness(int color) {
        return ((color >> 16) & 255) * 299 + ((color >> 8) & 255) * 587 + (color & 255) * 114;
    }

    // Change the outline, never the selected fill or alpha. Retain the dark stroke for mixed ramps.
    int outline(int source, int ordinal) {
        if (mode == GRADIENT) return gradientOutline;
        return brightness(color(source, ordinal)) < 105000 ? 0xffffff : 0;
    }

    int[] gradientStops() {
        return stops.clone();
    }
}
