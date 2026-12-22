// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

/** Safe viewport arithmetic for transient TV player surfaces. All arguments are pixels. */
final class TvPlayerWindowBounds {
    private TvPlayerWindowBounds() {}

    static int inset(int viewport, int preferred) {
        return Math.max(0, Math.min(preferred, Math.max(0, viewport - 1) / 6));
    }

    static int extent(int viewport, int preferred, int preferredInset) {
        int margin = inset(viewport, preferredInset);
        return Math.max(1, Math.min(preferred, viewport - 2 * margin));
    }

    static int position(int viewport, int size, int preferred, int preferredInset) {
        int margin = inset(viewport, preferredInset);
        return Math.max(margin, Math.min(preferred, viewport - margin - size));
    }

    static int maxHeightAboveAnchor(
            int viewport, int anchor, int gap, int preferredInset, int minimumUsableHeight) {
        int margin = inset(viewport, preferredInset);
        int available = extent(viewport, viewport, preferredInset);
        int above = anchor - gap - margin;
        return above >= minimumUsableHeight ? Math.min(above, available) : available;
    }

    static int reveal(
            int itemStart, int itemEnd, int viewport, int content, int offset, int padding) {
        int start = offset + padding;
        int end = offset + viewport - padding;
        int target = offset;
        if (itemStart < start || itemEnd - itemStart > Math.max(0, end - start)) {
            target = itemStart - padding;
        } else if (itemEnd > end) {
            target = itemEnd - viewport + padding;
        }
        return Math.max(0, Math.min(target, Math.max(0, content - viewport)));
    }
}
