// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import android.view.View;

/** The modern TV progress row is nested in the dock. The classic one is a sibling. */
final class TvDanmuViewport {
    private final View heading, dock, timeline;
    private final SubtitleOverlayView subtitles;
    private final int[] point = new int[2];
    float top, bottom;

    TvDanmuViewport(View heading, View dock, View timeline, SubtitleOverlayView subtitles) {
        this.heading = heading;
        this.dock = dock;
        this.timeline = timeline;
        this.subtitles = subtitles;
    }

    private static boolean visible(View view) {
        return view != null && view.isShown() && view.getHeight() > 0;
    }

    private int y(View view) {
        view.getLocationInWindow(point);
        return point[1];
    }

    void update(View layer, float minimumBottom, float density) {
        top = layer.getPaddingTop();
        bottom = minimumBottom;
        View text = subtitles.delegate;
        if (!visible(heading) && !visible(dock) && !visible(timeline) && !visible(text)) return;
        int start = y(layer), end = start + layer.getHeight();
        float gap = 2 * density;
        if (visible(heading)) {
            top = Math.max(top, y(heading) - start + heading.getHeight() + gap);
        }
        if (visible(dock)) bottom = Math.max(bottom, end - y(dock) + gap);
        if (visible(timeline)) bottom = Math.max(bottom, end - y(timeline) + gap);
        if (visible(text)) {
            // The subtitle container moves up in both full-control and progress-only modes.
            float h = text.getHeight() - text.getPaddingBottom();
            float padding = h * (.02f + subtitles.getSubtitleBottomDp() / 650f);
            float twoLines = h * subtitles.getSubtitleSizeValue() / 1000f * 2.6f;
            bottom = Math.max(bottom, end - y(text) - h + padding + twoLines + gap);
        }
    }
}
