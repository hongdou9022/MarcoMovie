package com.cloud.movie;

/** Content density decisions are based on the measured pane, not the device label. */
final class MobileLargeScreenPolicy {
    static final int DETAIL_CONTENT_MAX_DP = 1120;
    static final int SEARCH_CONTENT_MAX_DP = 1240;
    static final int CURATED_WALL_MAX_DP = 1180;

    private MobileLargeScreenPolicy() {}

    static boolean splitDetailContent(float innerWidthDp, float fontScale) {
        return innerWidthDp >= (fontScale >= 1.3f ? 900 : 680);
    }

    /**
     * Adaptive episode grid column count across phone (3 cols), wide foldable (4 cols),
     * large foldable / portrait tablet (4–5 cols), and landscape tablet (5–6 cols).
     */
    static int detailEpisodeColumns(
            float paneWidthDp, boolean hasRichEpisodeMeta, boolean hasLongTitles) {
        if (hasRichEpisodeMeta) return 1;
        if (hasLongTitles) return paneWidthDp >= 600f ? 2 : 1;
        if (paneWidthDp >= 680f) return 6;
        if (paneWidthDp >= 540f) return 5;
        if (paneWidthDp >= 416f) return 4;
        return 3;
    }

    /** Adaptive curated poster-wall column count across phone / wide-fold / big-fold / tablet. */
    static int curatedWallColumns(float stageWidthDp) {
        if (stageWidthDp >= 1040f) return 6;
        if (stageWidthDp >= 700f) return 5;
        if (stageWidthDp >= 430f) return 4;
        return 3;
    }

    /** Adaptive horizontal padding for Home curated & grid modules aligned with shell margins. */
    static int curatedHorizontalPaddingDp(float stageWidthDp) {
        if (stageWidthDp >= 840f) return 28;
        if (stageWidthDp >= 600f) return 22;
        if (stageWidthDp >= 430f) return 18;
        return 16;
    }

    static int curatedWidescreenCardWidthDp(float stageWidthDp) {
        if (stageWidthDp >= 960f) return 264;
        if (stageWidthDp >= 640f) return 236;
        if (stageWidthDp >= 430f) return 220;
        return 208;
    }

    static int curatedEditorialCardWidthDp(float stageWidthDp) {
        if (stageWidthDp >= 960f) return 340;
        if (stageWidthDp >= 640f) return 312;
        if (stageWidthDp >= 430f) return 304;
        return 294;
    }

    static int curatedRankedCardWidthDp(float stageWidthDp) {
        if (stageWidthDp >= 960f) return 134;
        if (stageWidthDp >= 640f) return 122;
        if (stageWidthDp >= 430f) return 116;
        return 112;
    }

    static int curatedStudioCardWidthDp(float stageWidthDp) {
        if (stageWidthDp >= 960f) return 268;
        if (stageWidthDp >= 640f) return 244;
        if (stageWidthDp >= 430f) return 228;
        return 218;
    }

    static int curatedMosaicCardWidthDp(float stageWidthDp) {
        if (stageWidthDp >= 960f) return 336;
        if (stageWidthDp >= 640f) return 308;
        return 286;
    }

    static final int CURATED_MOOD_CAPSULE_MIN_DP = 140;

    static int curatedMoodCapsuleMinWidthDp(float fontScale) {
        float scale = Math.max(1f, Math.min(1.6f, fontScale));
        return Math.round(76f + 64f * scale);
    }

    /**
     * Returns {@code true} when a finite curated horizontal showcase row (e.g. 6 mood capsules, 3
     * studio archive cards, 4 mosaic collector cards, or 4 editorial cards) would leave unused
     * trailing space on the right edge of a wide foldable / landscape tablet viewport, so the row
     * should evenly distribute its cards across the full content stage width instead of sitting in
     * a left-aligned {@code HorizontalScrollView}. Never stretches sparse 1-card rows or distorts
     * cards beyond a natural aspect ratio cap.
     */
    static boolean shouldStretchCuratedShelfToFill(
            float stageWidthDp, int padHDp, int baseCardWDp, int gapDp, int itemCount) {
        if (itemCount < 2 || baseCardWDp <= 0) return false;
        float innerDp = stageWidthDp - Math.max(0, padHDp) * 2f;
        float totalGapsDp = Math.max(0, itemCount - 1) * (float) Math.max(0, gapDp);
        float naturalDp = itemCount * (float) baseCardWDp + totalGapsDp;
        if (innerDp <= naturalDp + 0.5f) return false;
        float perCardDp = (innerDp - totalGapsDp) / itemCount;
        float maxStretchRatio = itemCount == 2 ? 1.45f : 1.80f;
        return perCardDp <= baseCardWDp * maxStretchRatio + 0.5f;
    }

    /**
     * Computes the per-card width in dp for an adaptive curated shelf: expands evenly to fill 100%
     * of the stage width when {@link #shouldStretchCuratedShelfToFill} is {@code true}, otherwise
     * preserves {@code baseCardWDp} for horizontal scrolling on narrower phones.
     */
    static int resolveAdaptiveShelfCardWidthDp(
            float stageWidthDp, int padHDp, int baseCardWDp, int gapDp, int itemCount) {
        if (!shouldStretchCuratedShelfToFill(stageWidthDp, padHDp, baseCardWDp, gapDp, itemCount)) {
            return baseCardWDp;
        }
        float innerDp = stageWidthDp - Math.max(0, padHDp) * 2f;
        float totalGapsDp = Math.max(0, itemCount - 1) * (float) Math.max(0, gapDp);
        return Math.max(baseCardWDp, Math.round((innerDp - totalGapsDp) / itemCount));
    }

    static int searchColumns(float paneDp, float fontScale) {
        if (fontScale >= 1.3f) paneDp *= 0.85f;
        if (paneDp >= 990) return 7;
        if (paneDp >= 840) return 6;
        if (paneDp >= 700) return 5;
        if (paneDp >= 560) return 4;
        if (paneDp >= 380) return 3;
        return paneDp >= 220 ? 2 : 1;
    }

    static int searchSidebarDp(float stageDp, boolean preferred) {
        if (!preferred || stageDp < 280) return 0;
        return stageDp >= 840 ? 156 : stageDp >= 600 ? 124 : stageDp >= 340 ? 96 : 84;
    }

    static int homeExtraColumns(float paneDp) {
        return paneDp >= 1230 ? 3 : paneDp >= 1060 ? 2 : paneDp >= 890 ? 1 : 0;
    }

    static int playerDeckWidth(int viewportPx, int marginPx, int capPx) {
        return Math.min(Math.max(0, viewportPx - 2 * marginPx), capPx);
    }

    static int reflowResultRow(int firstVisibleItem, int columns, int rowCount) {
        if (rowCount <= 0) return 0;
        return Math.min(rowCount - 1, Math.max(0, firstVisibleItem) / Math.max(1, columns));
    }
}
