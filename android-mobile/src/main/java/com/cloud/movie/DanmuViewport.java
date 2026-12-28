// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie;

import android.view.View;

/** Insets for the current player layer, including inline and split-screen layouts. */
final class DanmuViewport {
    private final View heading, dock, progress;
    private final SubtitleOverlayView captions;
    private final int[] location = new int[2];
    float top, bottom;

    DanmuViewport(View heading, View dock, View progress, SubtitleOverlayView captions) {
        this.heading = heading;
        this.dock = dock;
        this.progress = progress;
        this.captions = captions;
    }

    private int windowY(View view) {
        view.getLocationInWindow(location);
        return location[1];
    }

    private static boolean shown(View view) {
        return view != null && view.getHeight() > 0 && view.isShown();
    }

    private float lowerInset(View bar, int edge) {
        // Reserve the final position during the slide, not a different row budget each frame.
        return shown(bar) ? edge - windowY(bar) + bar.getTranslationY() : 0f;
    }

    void measure(View layer, float fallback, float density) {
        top = layer.getPaddingTop();
        bottom = fallback;
        boolean text = shown(captions.delegate);
        boolean bitmap = captions.hasActiveBitmapCues() && shown(captions);
        if (!text && !bitmap && !shown(heading) && !shown(dock) && !shown(progress)) return;
        int origin = windowY(layer);
        int edge = origin + layer.getHeight();
        float gap = 2f * density;
        if (shown(heading)) {
            top =
                    Math.max(
                            top,
                            windowY(heading)
                                    - heading.getTranslationY()
                                    + heading.getHeight()
                                    - origin
                                    + gap);
        }
        bottom =
                Math.max(
                        bottom, Math.max(lowerInset(dock, edge), lowerInset(progress, edge)) + gap);
        if (text || bitmap) {
            View target = text ? captions.delegate : captions;
            float height = target.getHeight() - target.getPaddingBottom();
            // Same anchor and fractional size as SubtitleOverlayView, with two lines of room.
            float fraction =
                    .02f
                            + captions.getSubtitleBottomDp() / 650f
                            + 2.6f * captions.getSubtitleSizeValue() / 1000f;
            bottom = Math.max(bottom, edge - windowY(target) - height * (1f - fraction) + gap);
        }
    }
}
