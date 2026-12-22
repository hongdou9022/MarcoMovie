package com.cloud.movie.tv;

/** Window-relative bounds for a compact choice popup. */
final class TvChoicePlacement {
    static final class Bounds {
        final int x, y, width, height;

        Bounds(int x, int y, int width, int height) {
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
        }
    }

    static Bounds place(
            int left,
            int top,
            int right,
            int bottom,
            int anchorLeft,
            int anchorTop,
            int anchorRight,
            int anchorBottom,
            int width,
            int height,
            int gap,
            int minHeight,
            boolean rtl) {
        if (width <= 0 || width > right - left || height <= 0 || bottom - top < minHeight)
            return null;
        int below = Math.max(0, bottom - anchorBottom - gap);
        int above = Math.max(0, anchorTop - gap - top);
        boolean down = below >= height || (above < height && below >= above);
        int room = down ? below : above;
        if (room < minHeight) return null;
        int h = Math.min(height, room);
        int x = rtl ? anchorLeft : anchorRight - width;
        x = Math.max(left, Math.min(x, right - width));
        int y = down ? anchorBottom + gap : anchorTop - gap - h;
        return new Bounds(x, Math.max(top, Math.min(y, bottom - h)), width, h);
    }

    private TvChoicePlacement() {}
}
