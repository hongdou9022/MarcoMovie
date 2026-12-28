package com.pilipala.marcomovie;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.List;
import java.util.Locale;

/**
 * Scheme 3 Floating Bottom Dynamic Pill ({@code 底部灵动丸}) engineered for 120fps zero-jank
 * 360-degree tactile card interaction:
 *
 * <ul>
 *   <li>Clean dot-free {@link StackedCardDeckView} hosting 5 pre-built reusable tactile cards with
 *       day/night adaptive {@link TactileCardDrawable} material surfaces (luminous pastel
 *       porcelain-ceramic cards in Light Mode, brushed-anodized gemstone cards in Dark Mode).
 *   <li>Brand card (Slot 0) renders the official horizontal brand wordmark artwork ({@code
 *       brand_horizontal_for_light} / {@code brand_horizontal_for_dark}) matching the top-right
 *       logo and serves as the dedicated smooth Return-to-Top action on tap.
 *   <li>True 360° omni-directional swipe &amp; tuck physics: drag or flick a card in ANY direction
 *       (up, down, left, right, or diagonal) — the card lifts with natural tilt along the exact
 *       finger vector, drops its GPU Z-order ({@code elevation + translationZ}) behind the deck at
 *       the apex with ZERO {@code bringToFront()} / {@code requestLayout()} passes, and tucks
 *       smoothly onto the bottom of the stack.
 *   <li>Strict playback-return Resume activation ({@link #markPlaybackReturned()}) plus sculpted
 *       0ms-latency Search &amp; Settings glass medallions on the right.
 * </ul>
 */
final class MobileDynamicPill {
    static final int SLOT_BRAND = 0;
    static final int SLOT_RESUME = 1;
    static final int SLOT_SOURCE = 2;
    static final int SLOT_CLOUD = 3;
    static final int SLOT_FAVORITES = 4;
    static final int WIDGET_COUNT = 5;

    static final int SWIPE_MODE_LOOP_FORWARD = 0;
    static final int SWIPE_MODE_UP_NEXT_DOWN_PREV = 1;
    static final int SWIPE_MODE_DOWN_NEXT_UP_PREV = 2;

    private static volatile int activeSlot = SLOT_BRAND;
    private static volatile boolean pendingAutoShowResume = false;

    private MobileDynamicPill() {}

    static void resetStaticState() {
        activeSlot = SLOT_BRAND;
        pendingAutoShowResume = false;
    }

    static boolean hasPendingPlaybackReturn() {
        return pendingAutoShowResume;
    }

    static void markPlaybackReturned() {
        pendingAutoShowResume = true;
    }

    /** Pure-JVM cyclic step helper for advancing ({@code +1}) or rewinding ({@code -1}) cards. */
    static int stepWidgetSlot(int currentSlot, int delta) {
        int safe = ((currentSlot % WIDGET_COUNT) + WIDGET_COUNT) % WIDGET_COUNT;
        if (delta == 0) return safe;
        int step = delta > 0 ? 1 : -1;
        return (safe + step + WIDGET_COUNT) % WIDGET_COUNT;
    }

    /**
     * Pure-JVM 360° step-direction resolver: strictly one-way forward deck stacking ({@code +1})
     * across ALL 360° directions (up, down, left, right, diagonal). Swiping any card in any
     * direction always peels it along the drag angle and tucks it onto the bottom of the stack,
     * always revealing the next card in order without reverse cycling.
     */
    static int resolveOmniStepDelta(float dx, float dy) {
        return 1;
    }

    static int clampSwipeMode(int mode) {
        if (mode < SWIPE_MODE_LOOP_FORWARD || mode > SWIPE_MODE_DOWN_NEXT_UP_PREV) {
            return SWIPE_MODE_LOOP_FORWARD;
        }
        return mode;
    }

    static String swipeModeLabel(int mode) {
        switch (clampSwipeMode(mode)) {
            case SWIPE_MODE_UP_NEXT_DOWN_PREV:
                return "上滑下一张 · 下滑上一张";
            case SWIPE_MODE_DOWN_NEXT_UP_PREV:
                return "下滑下一张 · 上滑上一张";
            case SWIPE_MODE_LOOP_FORWARD:
            default:
                return "一直顺向轮换";
        }
    }

    /**
     * Pure-JVM user-configurable card step direction resolver ({@code +1} next card, {@code -1}
     * previous card) driven by {@link Prefs#DYNAMIC_PILL_SWIPE_MODE}.
     */
    static int resolveConfiguredStepDelta(int swipeMode, float dx, float dy) {
        int safeMode = clampSwipeMode(swipeMode);
        if (safeMode == SWIPE_MODE_LOOP_FORWARD) {
            return resolveOmniStepDelta(dx, dy);
        }
        if (!Float.isFinite(dx) || !Float.isFinite(dy)) {
            return 1;
        }
        if (Math.abs(dx) < 0.001f && Math.abs(dy) < 0.001f) {
            return 1;
        }
        boolean verticalDominant = Math.abs(dy) >= Math.abs(dx);
        boolean upOrLeft = verticalDominant ? (dy < 0f) : (dx < 0f);
        if (safeMode == SWIPE_MODE_UP_NEXT_DOWN_PREV) {
            return upOrLeft ? 1 : -1;
        }
        return upOrLeft ? -1 : 1;
    }

    /** Pure-JVM balanced pill body height (dp) inside the outer dock stage. */
    static int resolveCompactPillBodyHeightDp(int stageHeightDp, float widthDp) {
        if (stageHeightDp <= 58) return 52;
        return widthDp >= 600f ? 62 : 60;
    }

    /** Pure-JVM balanced card height (dp) with visible 3-layer stack inside the capsule. */
    static int resolveSlimCardHeightDp(int stageHeightDp, float widthDp) {
        if (stageHeightDp <= 58) return 34;
        return widthDp >= 600f ? 42 : 40;
    }

    /** Pure-JVM action button diameter (dp) for Search &amp; Settings medallions. */
    static int resolveActionButtonSizeDp(int stageHeightDp, float widthDp) {
        if (stageHeightDp <= 58) return 36;
        return widthDp >= 600f ? 42 : 40;
    }

    /** Compact feathered bottom-mist height (dp) above system navigation bar when collapsed. */
    static int resolveCollapsedBottomMistExtraDp() {
        return 46;
    }

    /**
     * Pure-JVM balanced horizontal capsule width (dp) so the Dynamic Pill and its stacked cards
     * keep a compact, plump proportion without stretching across wide phone or landscape screens.
     */
    static int resolveBalancedPillWidthDp(float windowWidthDp, int adaptiveMaxWidthDp) {
        return resolveBalancedPillWidthDp(68, windowWidthDp, adaptiveMaxWidthDp);
    }

    static int resolveBalancedPillWidthDp(
            int stageHeightDp, float windowWidthDp, int adaptiveMaxWidthDp) {
        float w = Math.max(276f, windowWidthDp);
        float sideMargin = w >= 600f ? 32f : (w >= 396f ? 26f : (w < 350f ? 18f : 22f));
        int cap =
                stageHeightDp <= 58
                        ? Math.min(324, adaptiveMaxWidthDp)
                        : (w >= 600f
                                ? Math.min(384, adaptiveMaxWidthDp)
                                : Math.min(348, adaptiveMaxWidthDp));
        return Math.round(Math.max(240f, Math.min(w - sideMargin * 2f, cap)));
    }

    /** Pure-JVM 360° omni-directional commit decision along the user's exact swipe vector. */
    static boolean shouldCommitOmniSwipe(
            float dx, float dy, float vx, float vy, int cardWidthPx, int cardHeightPx) {
        float dist = (float) Math.hypot(dx, dy);
        if (dist <= 1f) return false;
        float ux = dx / dist;
        float uy = dy / dist;
        float vAlong = vx * ux + vy * uy;
        float w = Math.max(1f, cardWidthPx);
        float h = Math.max(1f, cardHeightPx);
        float refSpan = (float) Math.hypot(ux * w * 0.44f, uy * h * 0.90f);
        refSpan = Math.max(1f, refSpan);
        if (vAlong >= 260f && dist >= refSpan * 0.12f) {
            return true;
        }
        return dist >= refSpan * 0.25f;
    }

    /** Pure-JVM vertical commit decision (delegates cleanly to 360° omni math). */
    static boolean shouldCommitVerticalSwipe(float deltaY, float velocityY, int pillHeightPx) {
        return shouldCommitOmniSwipe(0f, deltaY, 0f, velocityY, pillHeightPx * 3, pillHeightPx);
    }

    /** Pure-JVM slot resolution on shell resume/render. */
    static int resolveInitialSlotOnReturn(
            int currentSlot, boolean playbackReturned, boolean hasWatchHistory) {
        if (playbackReturned && hasWatchHistory) {
            return SLOT_RESUME;
        }
        return ((currentSlot % WIDGET_COUNT) + WIDGET_COUNT) % WIDGET_COUNT;
    }

    /**
     * Pure-JVM 360° stacked-card transform sample for the two-stage peel-and-tuck transition
     * ({@code t ∈ [0, 1]}):
     *
     * <ul>
     *   <li>{@code t ∈ [0, 0.44]}: swiped card peels outward along the exact 360° swipe vector
     *       {@code (dirX, dirY)} with subtle physical tilt while staying above the deck ({@code
     *       behindDeck = false}).
     *   <li>{@code t ∈ (0.44, 1.0]}: card drops behind the deck ({@code behindDeck = true}) and
     *       sweeps smoothly back onto the rear bottom of the card stack ({@code (0, rearOffsetY)}).
     * </ul>
     */
    static final class CardTuckSample {
        final float translationX;
        final float translationY;
        final float rotationDeg;
        final float scale;
        final float alpha;
        final boolean behindDeck;

        CardTuckSample(
                float translationX,
                float translationY,
                float rotationDeg,
                float scale,
                float alpha,
                boolean behindDeck) {
            this.translationX = translationX;
            this.translationY = translationY;
            this.rotationDeg = rotationDeg;
            this.scale = scale;
            this.alpha = alpha;
            this.behindDeck = behindDeck;
        }
    }

    static CardTuckSample computeCardTuckSample360(
            float progress,
            float startDxPx,
            float startDyPx,
            float dirX,
            float dirY,
            float apexRadiusXPx,
            float apexRadiusYPx,
            float rearOffsetYPx) {
        float p = Math.max(0f, Math.min(1f, progress));
        float len = (float) Math.hypot(dirX, dirY);
        float ux = len > 0.001f ? (dirX / len) : 0f;
        float uy = len > 0.001f ? (dirY / len) : -1f;
        float apexX = ux * Math.max(1f, apexRadiusXPx);
        float apexY = uy * Math.max(1f, apexRadiusYPx);
        float startRot =
                Math.max(-10f, Math.min(10f, (startDxPx / Math.max(1f, apexRadiusXPx)) * 8f));
        float peakRot = Math.max(-10f, Math.min(10f, ux * 9.5f));
        final float split = 0.44f;
        if (p <= split) {
            float u = easeOutCubic(p / split);
            float tx = lerp(startDxPx, apexX, u);
            float ty = lerp(startDyPx, apexY, u);
            float rot = lerp(startRot, peakRot, u);
            float sc = lerp(0.98f, 0.90f, u);
            float al = lerp(1f, 0.94f, u);
            return new CardTuckSample(tx, ty, rot, sc, al, false);
        }
        float v = easeInOutCubic((p - split) / (1f - split));
        float tx = lerp(apexX, 0f, v);
        float ty = lerp(apexY, rearOffsetYPx, v);
        float rot = lerp(peakRot, 0f, v);
        float sc = lerp(0.90f, 0.88f, v);
        float al = lerp(0.92f, 0.82f, v);
        return new CardTuckSample(tx, ty, rot, sc, al, true);
    }

    /** Convenience vertical overload preserved for pure-JVM regression checks. */
    static CardTuckSample computeCardTuckSample(
            float progress, float startDyPx, int swipeDir, float apexDistPx, float rearOffsetPx) {
        return computeCardTuckSample360(
                progress,
                0f,
                startDyPx,
                0f,
                swipeDir < 0 ? -1f : 1f,
                apexDistPx,
                apexDistPx,
                rearOffsetPx);
    }

    /**
     * Pure-JVM reverse untuck sample ({@code delta == -1}): pulls the previous card smoothly out
     * from the bottom of the stack ({@code rearOffsetYPx}), sweeps past the swipe apex, flips in
     * front of the deck ({@code behindDeck = false}), and settles cleanly onto {@code (0, 0)}.
     */
    static CardTuckSample computeCardReverseUntuckSample360(
            float progress,
            float startDxPx,
            float startDyPx,
            float dirX,
            float dirY,
            float apexRadiusXPx,
            float apexRadiusYPx,
            float rearOffsetYPx) {
        float p = Math.max(0f, Math.min(1f, progress));
        float len = (float) Math.hypot(dirX, dirY);
        float ux = len > 0.001f ? (dirX / len) : 0f;
        float uy = len > 0.001f ? (dirY / len) : 1f;
        float apexX = ux * Math.max(1f, apexRadiusXPx) * 0.72f + startDxPx * 0.22f;
        float apexY = uy * Math.max(1f, apexRadiusYPx) * 0.72f + startDyPx * 0.22f;
        float peakRot = Math.max(-9f, Math.min(9f, ux * 7.5f));
        final float split = 0.42f;
        if (p <= split) {
            float u = easeOutCubic(p / split);
            float tx = lerp(0f, apexX, u);
            float ty = lerp(rearOffsetYPx, apexY, u);
            float rot = lerp(0f, peakRot, u);
            float sc = lerp(0.84f, 0.95f, u);
            float al = lerp(0.82f, 0.98f, u);
            return new CardTuckSample(tx, ty, rot, sc, al, true);
        }
        float v = easeOutCubic((p - split) / (1f - split));
        float tx = lerp(apexX, 0f, v);
        float ty = lerp(apexY, 0f, v);
        float rot = lerp(peakRot, 0f, v);
        float sc = lerp(0.95f, 1.0f, v);
        float al = lerp(0.98f, 1.0f, v);
        return new CardTuckSample(tx, ty, rot, sc, al, false);
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static float easeOutCubic(float t) {
        float inv = 1f - Math.max(0f, Math.min(1f, t));
        return 1f - inv * inv * inv;
    }

    private static float easeInOutCubic(float t) {
        float x = Math.max(0f, Math.min(1f, t));
        return x < 0.5f ? 4f * x * x * x : 1f - (float) Math.pow(-2f * x + 2f, 3) * 0.5f;
    }

    static String slotName(int slot) {
        switch (slot) {
            case SLOT_RESUME:
                return "继续播放";
            case SLOT_SOURCE:
                return "快捷换源";
            case SLOT_CLOUD:
                return "云盘中心";
            case SLOT_FAVORITES:
                return "追剧收藏";
            case SLOT_BRAND:
            default:
                return "品牌标识";
        }
    }

    /**
     * Pure-JVM strictly non-overlapping two-phase collapse/expand morph sample between the full
     * {@code MobileDynamicPill} and the compact floating {@code [Logo + Marco Movie]} capsule.
     *
     * <p>Maintains a ghost-free dead-band on {@code [0.44, 0.46]} under normal motion so two
     * translucent frosted glass shells never stack double rims in the same frame, and degrades
     * cleanly to a pure zero-scale, zero-translation opacity cross-fade under reduced motion.
     */
    static final class PillCollapseMorphSample {
        final float expandedAlpha;
        final float expandedScaleX;
        final float expandedScaleY;
        final float expandedTranslationY;
        final float collapsedAlpha;
        final float collapsedScaleX;
        final float collapsedScaleY;
        final float collapsedTranslationY;

        PillCollapseMorphSample(
                float expandedAlpha,
                float expandedScaleX,
                float expandedScaleY,
                float expandedTranslationY,
                float collapsedAlpha,
                float collapsedScaleX,
                float collapsedScaleY,
                float collapsedTranslationY) {
            this.expandedAlpha = expandedAlpha;
            this.expandedScaleX = expandedScaleX;
            this.expandedScaleY = expandedScaleY;
            this.expandedTranslationY = expandedTranslationY;
            this.collapsedAlpha = collapsedAlpha;
            this.collapsedScaleX = collapsedScaleX;
            this.collapsedScaleY = collapsedScaleY;
            this.collapsedTranslationY = collapsedTranslationY;
        }
    }

    static PillCollapseMorphSample computeCollapseMorphSample(
            float rawProgress, boolean reducedMotion, float settleOffsetYPx) {
        float p = Float.isNaN(rawProgress) ? 0f : Math.max(0f, Math.min(1f, rawProgress));
        float safeOffset =
                (!Float.isFinite(settleOffsetYPx) || settleOffsetYPx < 0f) ? 0f : settleOffsetYPx;
        if (reducedMotion) {
            return new PillCollapseMorphSample(1f - p, 1f, 1f, 0f, p, 1f, 1f, 0f);
        }
        float expAlpha = p < 0.44f ? (1f - p / 0.44f) : 0f;
        float colAlpha = p > 0.46f ? ((p - 0.46f) / 0.54f) : 0f;
        float expT = Math.min(1f, p / 0.44f);
        float colT = p <= 0.46f ? 0f : Math.min(1f, (p - 0.46f) / 0.54f);
        float expScaleX = lerp(1.0f, 0.64f, expT);
        float expScaleY = lerp(1.0f, 0.78f, expT);
        float expTransY = safeOffset * expT;
        float colScaleX = lerp(1.12f, 1.0f, colT);
        float colScaleY = lerp(1.06f, 1.0f, colT);
        float colTransY = -safeOffset * 0.45f * (1f - colT);
        return new PillCollapseMorphSample(
                expAlpha, expScaleX, expScaleY, expTransY, colAlpha, colScaleX, colScaleY,
                colTransY);
    }

    /**
     * Pure-JVM envelope for the Brand card's fading micro-caption ({@code 点击回到首页顶部}):
     * smoothly fades in ({@code 0..0.24s}), holds calmly ({@code 0.24..3.00s}), then gracefully
     * dissolves away ({@code 3.00..4.15s}) while the enlarged brand wordmark centers itself.
     */
    static float computeBrandHintAlpha(float elapsedSec) {
        if (elapsedSec <= 0f) return 0f;
        if (elapsedSec < 0.24f) {
            return 0.86f * easeOutCubic(elapsedSec / 0.24f);
        }
        if (elapsedSec < 3.00f) {
            return 0.86f;
        }
        if (elapsedSec < 4.15f) {
            float u = (elapsedSec - 3.00f) / 1.15f;
            return 0.86f * (1f - easeInOutCubic(u));
        }
        return 0f;
    }

    /** Subtle edge-fading caption TextView for the Brand card micro-hint. */
    private static final class EdgeFadeHintView extends TextView {
        private final int baseColor;

        EdgeFadeHintView(MainActivity activity, String text, int baseColor) {
            super(activity);
            this.baseColor = baseColor;
            setText(text);
            setTextSize(9.2f);
            setTextColor(baseColor);
            setSingleLine(true);
            setIncludeFontPadding(false);
            setGravity(Gravity.CENTER);
            if (Build.VERSION.SDK_INT >= 21) {
                setLetterSpacing(0.05f);
            }
            setClickable(false);
            setFocusable(false);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (w <= 0) return;
            int edge = (baseColor & 0x00FFFFFF) | 0x4D000000;
            int mid = (baseColor & 0x00FFFFFF) | 0xE6000000;
            getPaint()
                    .setShader(
                            new LinearGradient(
                                    0f,
                                    0f,
                                    w,
                                    0f,
                                    new int[] {edge, mid, mid, edge},
                                    new float[] {0f, 0.16f, 0.84f, 1f},
                                    Shader.TileMode.CLAMP));
        }
    }

    /**
     * Day/Night adaptive tactile card surface (cached GPU shaders, ZERO per-frame allocations):
     * 135° satin ceramic/metallic base gradient + soft radial ambient halo + diagonal specular
     * glass sheen + top-lit bevel rim + real HWUI rounded elevation shadow.
     */
    private static final class TactileCardDrawable extends Drawable {
        private final boolean isDark;
        private final float radiusPx;
        private final float strokePx;
        private final int topColor;
        private final int midColor;
        private final int botColor;
        private final int glowColor;
        private final int rimTopColor;
        private final int rimBotColor;

        private final Paint basePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint catchlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final RectF insetRect = new RectF();
        private final RectF catchRect = new RectF();

        TactileCardDrawable(
                boolean isDark,
                float radiusPx,
                float strokePx,
                int topColor,
                int midColor,
                int botColor,
                int glowColor,
                int rimTopColor,
                int rimBotColor) {
            this.isDark = isDark;
            this.radiusPx = radiusPx;
            this.strokePx = Math.max(1f, strokePx);
            this.topColor = topColor;
            this.midColor = midColor;
            this.botColor = botColor;
            this.glowColor = glowColor;
            this.rimTopColor = rimTopColor;
            this.rimBotColor = rimBotColor;
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(this.strokePx);
            catchlightPaint.setStyle(Paint.Style.STROKE);
            catchlightPaint.setStrokeWidth(this.strokePx);
        }

        @Override
        protected void onBoundsChange(Rect b) {
            super.onBoundsChange(b);
            if (b.width() <= 0 || b.height() <= 0) return;
            rect.set(b.left, b.top, b.right, b.bottom);
            float half = strokePx * 0.5f;
            insetRect.set(b.left + half, b.top + half, b.right - half, b.bottom - half);
            float inset2 = strokePx * 1.6f;
            catchRect.set(b.left + inset2, b.top + inset2, b.right - inset2, b.bottom - inset2);

            basePaint.setShader(
                    new LinearGradient(
                            b.left,
                            b.top,
                            b.right,
                            b.bottom,
                            new int[] {topColor, midColor, botColor},
                            new float[] {0f, 0.52f, 1f},
                            Shader.TileMode.CLAMP));

            float glowCx = b.left + Math.min(b.width() * 0.24f, b.height() * 1.15f);
            float glowCy = b.top + b.height() * 0.44f;
            float glowR = Math.max(16f, b.height() * 1.38f);
            glowPaint.setShader(
                    new RadialGradient(
                            glowCx,
                            glowCy,
                            glowR,
                            new int[] {
                                glowColor,
                                (glowColor & 0x00FFFFFF) | (isDark ? 0x16000000 : 0x10000000),
                                Color.TRANSPARENT
                            },
                            new float[] {0f, 0.55f, 1f},
                            Shader.TileMode.CLAMP));

            sheenPaint.setShader(
                    new LinearGradient(
                            b.left,
                            b.top,
                            b.left + b.width() * 0.62f,
                            b.bottom,
                            isDark
                                    ? new int[] {0x26FFFFFF, 0x0CFFFFFF, Color.TRANSPARENT}
                                    : new int[] {0x66FFFFFF, 0x24FFFFFF, Color.TRANSPARENT},
                            new float[] {0f, 0.34f, 0.68f},
                            Shader.TileMode.CLAMP));

            rimPaint.setShader(
                    new LinearGradient(
                            0f,
                            b.top,
                            0f,
                            b.bottom,
                            rimTopColor,
                            rimBotColor,
                            Shader.TileMode.CLAMP));

            catchlightPaint.setShader(
                    new LinearGradient(
                            b.left,
                            b.top,
                            b.right,
                            b.top,
                            new int[] {
                                Color.TRANSPARENT,
                                isDark ? 0x48FFFFFF : 0xCCFFFFFF,
                                isDark ? 0x26FFFFFF : 0x80FFFFFF,
                                Color.TRANSPARENT
                            },
                            new float[] {0.04f, 0.28f, 0.72f, 0.96f},
                            Shader.TileMode.CLAMP));
        }

        @Override
        public void draw(Canvas canvas) {
            if (rect.isEmpty()) return;
            float r = Math.min(radiusPx, Math.min(rect.width(), rect.height()) * 0.5f);
            canvas.drawRoundRect(rect, r, r, basePaint);
            canvas.drawRoundRect(rect, r, r, glowPaint);
            canvas.drawRoundRect(rect, r, r, sheenPaint);
            canvas.drawRoundRect(insetRect, r, r, rimPaint);
            canvas.save();
            canvas.clipRect(rect.left, rect.top, rect.right, rect.top + rect.height() * 0.36f);
            float cr = Math.max(1f, r - strokePx);
            canvas.drawRoundRect(catchRect, cr, cr, catchlightPaint);
            canvas.restore();
        }

        @Override
        public void getOutline(Outline outline) {
            if (Build.VERSION.SDK_INT >= 21) {
                Rect b = getBounds();
                if (!b.isEmpty()) {
                    float r = Math.min(radiusPx, Math.min(b.width(), b.height()) * 0.5f);
                    outline.setRoundRect(b, r);
                }
            }
        }

        @Override
        public void setAlpha(int alpha) {
            basePaint.setAlpha(alpha);
            glowPaint.setAlpha(alpha);
            sheenPaint.setAlpha(alpha);
            rimPaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
            basePaint.setColorFilter(cf);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    static final class Controller {
        final FrameLayout hostStage;
        final LinearLayout pillBody;
        final LinearLayout collapsedBrandPill;
        final ImageView collapsedLogoView;
        final TextView collapsedTitleView;
        final FrameLayout searchBtn;
        final FrameLayout settingsBtn;
        final MobileIcons.IconView searchIcon;
        final MobileIcons.IconView settingsIcon;

        private final MobileRootShell shell;
        private final MainActivity a;
        private final MobilePostureLayout.AdaptiveShellSpec adaptive;
        private final StackedCardDeckView deckView;
        private final float collapseSettleOffsetYPx;
        private View bottomCollapsedMistView;
        private boolean collapsed = false;
        private MotionSpring collapseSpring;
        private MotionLoop.Step collapseStep;

        // Pre-built reusable tactile card views & bound updatable fields (ZERO inflation on swipe!)
        private final View[] cardViews = new View[WIDGET_COUNT];
        private final Runnable[] cardTapActions = new Runnable[WIDGET_COUNT];
        private ImageView brandWordmarkView;
        private TextView brandHintView;
        private MotionLoop.Step brandHintStep;
        private boolean brandScrollHintArmed = true;
        private ImageView resumePosterView;
        private FrameLayout resumeArtWrap;
        private FrameLayout resumeEmptyBadge;
        private TextView resumeTitleView;
        private TextView resumeSubView;
        private View resumeProgressFill;
        private View resumeProgressRest;
        private View resumeProgressTrack;
        private WatchHistory.Entry cachedLatestHistory;
        private String cachedResumePosterUrl = "";
        private TextView sourceTitleView;
        private TextView sourceSubView;
        private TextView sourceCountBadge;
        private TextView cloudTitleView;
        private TextView cloudSubView;
        private TextView cloudStatusBadge;
        private TextView favTitleView;
        private TextView favSubView;
        private TextView favCountBadge;

        // Dirty-check memoization so tab switches skip JSON parsing when unchanged
        private long lastBoundHistoryRev = Long.MIN_VALUE;
        private String lastBoundSiteKey = null;
        private int lastBoundSiteCount = -1;
        private int lastBoundDriveCount = -1;
        private boolean lastBoundUcTvReady = false;
        private String lastBoundFavoritesRaw = null;
        private List<Favorites.Entry> cachedFavorites = java.util.Collections.emptyList();

        Controller(
                MobileRootShell shell,
                MobilePostureLayout.AdaptiveShellSpec adaptive,
                View.OnLongClickListener searchLongPress,
                View.OnLongClickListener settingsLongPress) {
            this.shell = shell;
            this.a = shell.a;
            this.adaptive = adaptive;

            MobileTheme.Palette p = MobileTheme.of(a);
            int pillBodyDp =
                    resolveCompactPillBodyHeightDp(adaptive.dynamicPillHeightDp, adaptive.widthDp);
            int pillH = a.dp(pillBodyDp);
            float radiusPx = pillH * 0.5f;
            float elev = a.dp(p.isDark ? 16f : 12f);

            hostStage = new FrameLayout(a);
            hostStage.setTag("mobile-bottom-dock");
            hostStage.setClipChildren(false);
            hostStage.setClipToPadding(false);

            pillBody = a.row();
            pillBody.setTag("mobile-dynamic-pill");
            pillBody.setClipChildren(false);
            pillBody.setClipToPadding(false);
            pillBody.setGravity(Gravity.CENTER_VERTICAL);
            pillBody.setPadding(a.dp(10), 0, a.dp(10), 0);
            pillBody.setBackground(
                    new MobileTheme.CapsuleShellDrawable(
                            p.isDark, radiusPx, MobileTheme.hairlinePx(a)));
            UiCompat.setElevation(pillBody, elev);
            pillBody.setClickable(true);

            // 1. Balanced 3-layer stacked card deck — plump vertical height with shorter horizontal
            //    span so the 3-card stack sits comfortably inside the capsule without looking thin.
            int cardH =
                    a.dp(resolveSlimCardHeightDp(adaptive.dynamicPillHeightDp, adaptive.widthDp));
            buildAllReusableCards(p);

            deckView = new StackedCardDeckView(a, pillH, cardH);
            LinearLayout.LayoutParams deckLp = new LinearLayout.LayoutParams(0, -1, 1f);
            deckLp.leftMargin = a.dp(1);
            deckLp.rightMargin = a.dp(8);
            pillBody.addView(deckView, deckLp);

            // 2. Subtle hairline separator
            View divider = new View(a);
            divider.setBackgroundColor(MobileTheme.unifiedChromeDivider(p, false));
            LinearLayout.LayoutParams divLp =
                    new LinearLayout.LayoutParams(MobileTheme.hairlinePx(a), a.dp(26));
            divLp.rightMargin = a.dp(7);
            pillBody.addView(divider, divLp);

            // 3. Sculpted frosted glass Search & Settings circular medallions (0ms tap +
            // long-press)
            int btnSize =
                    a.dp(resolveActionButtonSizeDp(adaptive.dynamicPillHeightDp, adaptive.widthDp));
            searchBtn = new FrameLayout(a);
            searchBtn.setTag("mobile-nav-search");
            searchBtn.setContentDescription("搜索");
            searchIcon = MobileIcons.create(a, MobileIcons.IC_SEARCH, 19f, p.textPrimary);
            searchIcon.setStrokeWidthUnits(2.0f);
            searchBtn.addView(
                    searchIcon, new FrameLayout.LayoutParams(a.dp(19f), a.dp(19f), Gravity.CENTER));
            MobileMotion.bindPress(searchBtn, 0.96f);
            searchBtn.setOnClickListener(v -> shell.toggleOverlayTab(MobileRootShell.TAB_SEARCH));
            if (searchLongPress != null) {
                searchBtn.setOnLongClickListener(searchLongPress);
            }
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(btnSize, btnSize);
            sLp.rightMargin = a.dp(4);
            pillBody.addView(searchBtn, sLp);

            settingsBtn = new FrameLayout(a);
            settingsBtn.setTag("mobile-nav:" + MobileRootShell.TAB_SETTINGS);
            settingsBtn.setContentDescription("设置");
            settingsIcon = MobileIcons.create(a, MobileIcons.IC_SETTINGS, 19f, p.textPrimary);
            settingsIcon.setStrokeWidthUnits(1.9f);
            settingsBtn.addView(
                    settingsIcon,
                    new FrameLayout.LayoutParams(a.dp(19f), a.dp(19f), Gravity.CENTER));
            MobileMotion.bindPress(settingsBtn, 0.96f);
            settingsBtn.setOnClickListener(
                    v -> shell.toggleOverlayTab(MobileRootShell.TAB_SETTINGS));
            if (settingsLongPress != null) {
                settingsBtn.setOnLongClickListener(settingsLongPress);
            }
            pillBody.addView(settingsBtn, new LinearLayout.LayoutParams(btnSize, btnSize));

            float density = Math.max(1f, a.getResources().getDisplayMetrics().density);
            float winWidthDp = Math.max(276f, a.windowWidth() / density);
            int targetW =
                    a.dp(
                            resolveBalancedPillWidthDp(
                                    adaptive.dynamicPillHeightDp,
                                    winWidthDp,
                                    adaptive.dynamicPillMaxWidthDp));
            hostStage.addView(
                    pillBody,
                    new FrameLayout.LayoutParams(
                            targetW, pillH, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));

            // 4. Frameless Official Brand Wordmark (Logo + Visual-Spec Typography, ZERO bottom box)
            //    shown when Home scrolls downward and restored on scroll-up or tap.
            int collapsedH = a.dp(32);
            int collapsedBottomMargin = a.dp(2);
            this.collapseSettleOffsetYPx =
                    Math.max(0f, (pillH - collapsedH) * 0.5f - collapsedBottomMargin);

            collapsedBrandPill = a.row();
            collapsedBrandPill.setTag("mobile-dynamic-pill-collapsed");
            collapsedBrandPill.setContentDescription("Marco Movie 点击展开底部灵动丸");
            collapsedBrandPill.setGravity(Gravity.CENTER);
            collapsedBrandPill.setPadding(a.dp(6), a.dp(2), a.dp(6), a.dp(2));
            collapsedBrandPill.setBackground(null);
            UiCompat.setElevation(collapsedBrandPill, 0f);
            collapsedBrandPill.setClickable(true);

            collapsedLogoView = new ImageView(a);
            collapsedLogoView.setTag("pill-collapsed-logo");
            collapsedLogoView.setImageResource(
                    p.isDark
                            ? R.drawable.brand_horizontal_for_dark
                            : R.drawable.brand_horizontal_for_light);
            collapsedLogoView.setScaleType(ImageView.ScaleType.FIT_CENTER);
            collapsedLogoView.setAdjustViewBounds(true);
            collapsedLogoView.setClickable(false);
            collapsedLogoView.setFocusable(false);
            collapsedBrandPill.addView(
                    collapsedLogoView, new LinearLayout.LayoutParams(-2, a.dp(27)));

            collapsedTitleView = a.text("Marco Movie", 13.5f, p.textPrimary);
            collapsedTitleView.setTag("pill-collapsed-title");
            collapsedTitleView.setVisibility(View.GONE);
            collapsedBrandPill.addView(collapsedTitleView, new LinearLayout.LayoutParams(0, 0));

            MobileMotion.bindTactilePress(collapsedBrandPill, 0.96f);
            collapsedBrandPill.setOnClickListener(
                    v -> {
                        performTickHaptic();
                        setCollapsed(false, true);
                    });
            collapsedBrandPill.setOnLongClickListener(
                    v -> {
                        performTickHaptic();
                        setCollapsed(false, true);
                        shell.scrollActivePageToTop();
                        return true;
                    });
            collapsedBrandPill.setAlpha(0f);
            collapsedBrandPill.setVisibility(View.INVISIBLE);
            FrameLayout.LayoutParams colLp =
                    new FrameLayout.LayoutParams(
                            -2, collapsedH, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            colLp.bottomMargin = collapsedBottomMargin;
            hostStage.addView(collapsedBrandPill, colLp);

            refreshState(false);
        }

        private LinearLayout createTactileCardShell(
                boolean isDark,
                String tag,
                int topColor,
                int midColor,
                int botColor,
                int glowColor,
                int rimTopColor,
                int rimBotColor) {
            LinearLayout card = a.row();
            card.setTag(tag);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(a.dp(10), 0, a.dp(9), 0);
            card.setBackground(
                    new TactileCardDrawable(
                            isDark,
                            a.dp(17.5f),
                            MobileTheme.hairlinePx(a),
                            topColor,
                            midColor,
                            botColor,
                            glowColor,
                            rimTopColor,
                            rimBotColor));
            card.setClickable(false);
            card.setFocusable(false);
            return card;
        }

        private FrameLayout createGlassMedallion(
                int iconId, int iconColor, int fillColor, int rimColor) {
            FrameLayout box = new FrameLayout(a);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(fillColor);
            bg.setCornerRadius(a.dp(8.5f));
            bg.setStroke(MobileTheme.hairlinePx(a), rimColor);
            box.setBackground(bg);
            MobileIcons.IconView ic = MobileIcons.create(a, iconId, 14.5f, iconColor);
            ic.setStrokeWidthUnits(2.0f);
            box.addView(ic, new FrameLayout.LayoutParams(a.dp(14.5f), a.dp(14.5f), Gravity.CENTER));
            box.setClickable(false);
            box.setFocusable(false);
            return box;
        }

        private TextView createMicroBadge(String text, int textColor, int fillColor, int rimColor) {
            TextView badge = a.text(text, 9.4f, textColor);
            badge.setTypeface(null, Typeface.BOLD);
            badge.setSingleLine(true);
            badge.setIncludeFontPadding(false);
            badge.setPadding(a.dp(6.5f), a.dp(2.4f), a.dp(6.5f), a.dp(2.4f));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(fillColor);
            bg.setCornerRadius(a.dp(999f));
            bg.setStroke(MobileTheme.hairlinePx(a), rimColor);
            badge.setBackground(bg);
            badge.setClickable(false);
            badge.setFocusable(false);
            return badge;
        }

        private void buildAllReusableCards(MobileTheme.Palette p) {
            final boolean dark = p.isDark;
            final int titleInk = dark ? 0xFFFFFFFF : 0xFF0F172A;

            // Card 0: Official Enlarged Brand Visual Wordmark + Fading "点击回到首页顶部" Hint
            // Light Mode: luminous Pearl-Ivory Ceramic; Dark Mode: Obsidian Titanium
            LinearLayout brandCard =
                    createTactileCardShell(
                            dark,
                            "pill-widget-brand",
                            dark ? 0xFF2D3346 : 0xFFFFFFFF,
                            dark ? 0xFF1B202E : 0xFFF6F8FC,
                            dark ? 0xFF11141E : 0xFFE8EEF7,
                            dark ? 0x4293C5FD : 0x2660A5FA,
                            dark ? 0x5AFFFFFF : 0xFFFFFFFF,
                            dark ? 0x1AFFFFFF : 0x260F172A);
            brandCard.setGravity(Gravity.CENTER);
            brandCard.setClipChildren(false);
            brandCard.setClipToPadding(false);

            FrameLayout brandStage = new FrameLayout(a);
            brandStage.setClipChildren(false);
            brandStage.setClipToPadding(false);
            brandStage.setClickable(false);
            brandStage.setFocusable(false);

            brandWordmarkView = new ImageView(a);
            brandWordmarkView.setTag("pill-brand-wordmark");
            brandWordmarkView.setContentDescription("Marco Movie 点击回到首页顶部");
            brandWordmarkView.setImageResource(
                    dark
                            ? R.drawable.brand_horizontal_for_dark
                            : R.drawable.brand_horizontal_for_light);
            brandWordmarkView.setScaleType(ImageView.ScaleType.FIT_CENTER);
            brandWordmarkView.setAdjustViewBounds(true);
            brandWordmarkView.setClickable(false);
            brandWordmarkView.setFocusable(false);
            brandStage.addView(
                    brandWordmarkView,
                    new FrameLayout.LayoutParams(-2, a.dp(24.5f), Gravity.CENTER));

            brandHintView = new EdgeFadeHintView(a, "点击回到首页顶部", dark ? 0xFFBBD0EE : 0xFF52637A);
            brandHintView.setTextSize(8.8f);
            brandHintView.setTag("pill-brand-top-hint");
            FrameLayout.LayoutParams bhLp =
                    new FrameLayout.LayoutParams(
                            -2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            bhLp.bottomMargin = a.dp(2f);
            brandStage.addView(brandHintView, bhLp);

            brandCard.addView(brandStage, new LinearLayout.LayoutParams(-1, -1));
            cardViews[SLOT_BRAND] = brandCard;
            cardTapActions[SLOT_BRAND] =
                    () -> {
                        boolean didScroll = shell.scrollActivePageToTop();
                        if (!didScroll) {
                            if (MobileRootShell.activeTab != MobileRootShell.TAB_HOME) {
                                shell.switchTab(MobileRootShell.TAB_HOME);
                            } else {
                                PrivacySpace.logoTap(a);
                            }
                        }
                    };

            // Card 1: Resume Playback Card (Light: Rose-Porcelain Ceramic / Dark: Ruby Velvet)
            LinearLayout resumeCard =
                    createTactileCardShell(
                            dark,
                            "pill-widget-resume",
                            dark ? 0xFF422130 : 0xFFFFFDFE,
                            dark ? 0xFF271722 : 0xFFFDF1F4,
                            dark ? 0xFF16111B : 0xFFF4DFE6,
                            dark ? 0x4EFF5A79 : 0x2AFF4D6D,
                            dark ? 0x58FFB3C2 : 0xFFFFFFFF,
                            dark ? 0x1AFFFFFF : 0x2C9F1239);
            resumeArtWrap = new FrameLayout(a);
            GradientDrawable artFrameBg = new GradientDrawable();
            artFrameBg.setColor(dark ? 0xFF1D1520 : 0xFFF3E5EA);
            artFrameBg.setCornerRadius(a.dp(8f));
            artFrameBg.setStroke(MobileTheme.hairlinePx(a), dark ? 0x4DFFFFFF : 0x269F1239);
            resumeArtWrap.setBackground(artFrameBg);
            if (Build.VERSION.SDK_INT >= 21) {
                resumeArtWrap.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
                UiCompat.setClipToOutline(resumeArtWrap, true);
            }
            resumePosterView = new ImageView(a);
            resumePosterView.setScaleType(ImageView.ScaleType.CENTER_CROP);
            resumeArtWrap.addView(resumePosterView, new FrameLayout.LayoutParams(-1, -1));
            FrameLayout playScrim = new FrameLayout(a);
            playScrim.setBackgroundColor(0x44000000);
            MobileIcons.IconView playIc =
                    MobileIcons.create(a, MobileIcons.IC_PLAY, 11.5f, Color.WHITE);
            playScrim.addView(
                    playIc, new FrameLayout.LayoutParams(a.dp(11.5f), a.dp(11.5f), Gravity.CENTER));
            resumeArtWrap.addView(playScrim, new FrameLayout.LayoutParams(-1, -1));
            LinearLayout.LayoutParams raLp = new LinearLayout.LayoutParams(a.dp(23), a.dp(28));
            raLp.rightMargin = a.dp(8);
            resumeCard.addView(resumeArtWrap, raLp);

            resumeEmptyBadge =
                    createGlassMedallion(
                            MobileIcons.IC_PLAY,
                            dark ? 0xFFFF8CA2 : 0xFFE11D48,
                            dark ? 0x30FF5A79 : 0x1EE11D48,
                            dark ? 0x58FF8CA2 : 0x38E11D48);
            resumeEmptyBadge.setVisibility(View.GONE);
            LinearLayout.LayoutParams rebLp = new LinearLayout.LayoutParams(a.dp(26), a.dp(26));
            rebLp.rightMargin = a.dp(8);
            resumeCard.addView(resumeEmptyBadge, rebLp);

            LinearLayout rCol = a.vertical();
            resumeTitleView = a.text("继续观看", 12.2f, titleInk);
            resumeTitleView.setTypeface(null, Typeface.BOLD);
            resumeTitleView.setSingleLine(true);
            resumeTitleView.setIncludeFontPadding(false);
            resumeTitleView.setEllipsize(TextUtils.TruncateAt.END);
            rCol.addView(resumeTitleView);

            resumeSubView = a.text("播放影片后自动出现在这里", 9.6f, dark ? 0xD4FFDCE4 : 0xFF7B4A58);
            resumeSubView.setSingleLine(true);
            resumeSubView.setIncludeFontPadding(false);
            resumeSubView.setEllipsize(TextUtils.TruncateAt.END);
            resumeSubView.setPadding(0, a.dp(1.2f), 0, a.dp(2f));
            rCol.addView(resumeSubView);

            FrameLayout track = new FrameLayout(a);
            track.setBackground(a.bg(dark ? 0x32FFFFFF : 0x22BE123C, 999));
            LinearLayout barRow = a.row();
            resumeProgressFill = new View(a);
            resumeProgressFill.setBackground(a.bg(dark ? 0xFFFF6B86 : 0xFFE11D48, 999));
            resumeProgressRest = new View(a);
            barRow.addView(resumeProgressFill, new LinearLayout.LayoutParams(0, -1, 0.2f));
            barRow.addView(resumeProgressRest, new LinearLayout.LayoutParams(0, -1, 0.8f));
            track.addView(barRow, new FrameLayout.LayoutParams(-1, -1));
            resumeProgressTrack = track;
            rCol.addView(track, new LinearLayout.LayoutParams(-1, a.dp(2f)));
            resumeCard.addView(rCol, new LinearLayout.LayoutParams(0, -2, 1f));

            TextView resumeChip =
                    createMicroBadge(
                            "续播",
                            dark ? 0xFFFFDCE4 : 0xFFBE123C,
                            dark ? 0x30FF5A79 : 0x22E11D48,
                            dark ? 0x58FF8CA2 : 0x3CE11D48);
            LinearLayout.LayoutParams rcLp = new LinearLayout.LayoutParams(-2, -2);
            rcLp.leftMargin = a.dp(6);
            resumeCard.addView(resumeChip, rcLp);

            cardViews[SLOT_RESUME] = resumeCard;
            cardTapActions[SLOT_RESUME] =
                    () -> {
                        if (cachedLatestHistory != null) {
                            final WatchHistory.Entry target = cachedLatestHistory;
                            a.ui.post(() -> a.resumeHistory(target));
                        } else {
                            shell.switchTab(MobileRootShell.TAB_HOME);
                        }
                    };

            // Card 2: Quick Source Switcher (Light: Glacier-Sky Ceramic / Dark: Deep Sapphire)
            LinearLayout sourceCard =
                    createTactileCardShell(
                            dark,
                            "pill-widget-source",
                            dark ? 0xFF1A3554 : 0xFFFCFEFF,
                            dark ? 0xFF13243B : 0xFFEEF6FF,
                            dark ? 0xFF0D1827 : 0xFFDCEBFE,
                            dark ? 0x4838BDF8 : 0x2E38BDF8,
                            dark ? 0x587DD3FC : 0xFFFFFFFF,
                            dark ? 0x1AFFFFFF : 0x2A0369A1);
            FrameLayout srcBadge =
                    createGlassMedallion(
                            MobileIcons.IC_SWITCH_SOURCE,
                            dark ? 0xFF7DD3FC : 0xFF0284C7,
                            dark ? 0x2E38BDF8 : 0x1F0284C7,
                            dark ? 0x587DD3FC : 0x380284C7);
            LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(a.dp(26), a.dp(26));
            sbLp.rightMargin = a.dp(8);
            sourceCard.addView(srcBadge, sbLp);

            LinearLayout sCol = a.vertical();
            sourceTitleView = a.text("切换片源", 12.4f, titleInk);
            sourceTitleView.setTypeface(null, Typeface.BOLD);
            sourceTitleView.setSingleLine(true);
            sourceTitleView.setIncludeFontPadding(false);
            sourceTitleView.setEllipsize(TextUtils.TruncateAt.END);
            sCol.addView(sourceTitleView);
            sourceSubView = a.text("轻点一键切换片源", 9.6f, dark ? 0xC4CDE9FE : 0xFF476282);
            sourceSubView.setSingleLine(true);
            sourceSubView.setIncludeFontPadding(false);
            sourceSubView.setEllipsize(TextUtils.TruncateAt.END);
            sourceSubView.setPadding(0, a.dp(1.2f), 0, 0);
            sCol.addView(sourceSubView);
            sourceCard.addView(sCol, new LinearLayout.LayoutParams(0, -2, 1f));

            sourceCountBadge =
                    createMicroBadge(
                            "换源",
                            dark ? 0xFFE0F2FE : 0xFF0369A1,
                            dark ? 0x2E38BDF8 : 0x240284C7,
                            dark ? 0x587DD3FC : 0x3C0284C7);
            LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(-2, -2);
            scLp.leftMargin = a.dp(6);
            sourceCard.addView(sourceCountBadge, scLp);

            cardViews[SLOT_SOURCE] = sourceCard;
            cardTapActions[SLOT_SOURCE] = shell::showQuickSourceAndModeSheet;

            // Card 3: Cloud & Netdisk Center (Light: Jade-Mint Ceramic / Dark: Emerald Jade)
            LinearLayout cloudCard =
                    createTactileCardShell(
                            dark,
                            "pill-widget-cloud",
                            dark ? 0xFF153D36 : 0xFFFAFFFD,
                            dark ? 0xFF0F2B26 : 0xFFECFAF4,
                            dark ? 0xFF0A1D1B : 0xFFD5F3E6,
                            dark ? 0x4834D399 : 0x2C10B981,
                            dark ? 0x586EE7B7 : 0xFFFFFFFF,
                            dark ? 0x1AFFFFFF : 0x2A047857);
            FrameLayout cldBadge =
                    createGlassMedallion(
                            MobileIcons.IC_NETDISK,
                            dark ? 0xFF6EE7B7 : 0xFF059669,
                            dark ? 0x2E34D399 : 0x1F059669,
                            dark ? 0x586EE7B7 : 0x38059669);
            LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(a.dp(26), a.dp(26));
            cbLp.rightMargin = a.dp(8);
            cloudCard.addView(cldBadge, cbLp);

            LinearLayout cCol = a.vertical();
            cloudTitleView = a.text("云盘中心", 12.4f, titleInk);
            cloudTitleView.setTypeface(null, Typeface.BOLD);
            cloudTitleView.setSingleLine(true);
            cloudTitleView.setIncludeFontPadding(false);
            cloudTitleView.setEllipsize(TextUtils.TruncateAt.END);
            cCol.addView(cloudTitleView);
            cloudSubView = a.text("11 家网盘与个人资源库卡包", 9.6f, dark ? 0xC4C9F6E5 : 0xFF3F6B5D);
            cloudSubView.setSingleLine(true);
            cloudSubView.setIncludeFontPadding(false);
            cloudSubView.setEllipsize(TextUtils.TruncateAt.END);
            cloudSubView.setPadding(0, a.dp(1.2f), 0, 0);
            cCol.addView(cloudSubView);
            cloudCard.addView(cCol, new LinearLayout.LayoutParams(0, -2, 1f));

            cloudStatusBadge =
                    createMicroBadge(
                            "卡包",
                            dark ? 0xFFD1FAE5 : 0xFF047857,
                            dark ? 0x2E34D399 : 0x24059669,
                            dark ? 0x586EE7B7 : 0x3C059669);
            LinearLayout.LayoutParams ccLp = new LinearLayout.LayoutParams(-2, -2);
            ccLp.leftMargin = a.dp(6);
            cloudCard.addView(cloudStatusBadge, ccLp);

            cardViews[SLOT_CLOUD] = cloudCard;
            cardTapActions[SLOT_CLOUD] =
                    () ->
                            a.ui.post(
                                    () ->
                                            MobileWalletCardDeck.show(
                                                    a, MobileWalletCardDeck.TAB_NETDISK));

            // Card 4: Favorites / Watchlist Quick Entry (Light: Amber-Ivory Ceramic / Dark: Warm
            // Bronze)
            LinearLayout favCard =
                    createTactileCardShell(
                            dark,
                            "pill-widget-favorites",
                            dark ? 0xFF47331B : 0xFFFFFEFA,
                            dark ? 0xFF2E2113 : 0xFFFFF5E4,
                            dark ? 0xFF1D150D : 0xFFFCE7C6,
                            dark ? 0x4CFBBF24 : 0x2CEAB308,
                            dark ? 0x58FDE68A : 0xFFFFFFFF,
                            dark ? 0x1AFFFFFF : 0x2AB45309);
            FrameLayout favBadge =
                    createGlassMedallion(
                            MobileIcons.IC_HEART,
                            dark ? 0xFFFDE68A : 0xFFD97706,
                            dark ? 0x30FBBF24 : 0x1FD97706,
                            dark ? 0x58FDE68A : 0x38D97706);
            LinearLayout.LayoutParams fbLp = new LinearLayout.LayoutParams(a.dp(26), a.dp(26));
            fbLp.rightMargin = a.dp(8);
            favCard.addView(favBadge, fbLp);

            LinearLayout fCol = a.vertical();
            favTitleView = a.text("追剧收藏", 12.4f, titleInk);
            favTitleView.setTypeface(null, Typeface.BOLD);
            favTitleView.setSingleLine(true);
            favTitleView.setIncludeFontPadding(false);
            favTitleView.setEllipsize(TextUtils.TruncateAt.END);
            fCol.addView(favTitleView);
            favSubView = a.text("轻点管理想看影片与常追剧集", 9.6f, dark ? 0xD0FEF3C7 : 0xFF7A5620);
            favSubView.setSingleLine(true);
            favSubView.setIncludeFontPadding(false);
            favSubView.setEllipsize(TextUtils.TruncateAt.END);
            favSubView.setPadding(0, a.dp(1.2f), 0, 0);
            fCol.addView(favSubView);
            favCard.addView(fCol, new LinearLayout.LayoutParams(0, -2, 1f));

            favCountBadge =
                    createMicroBadge(
                            "收藏",
                            dark ? 0xFFFEF3C7 : 0xFFB45309,
                            dark ? 0x30FBBF24 : 0x24D97706,
                            dark ? 0x58FDE68A : 0x3CD97706);
            LinearLayout.LayoutParams fcLp = new LinearLayout.LayoutParams(-2, -2);
            fcLp.leftMargin = a.dp(6);
            favCard.addView(favCountBadge, fcLp);

            cardViews[SLOT_FAVORITES] = favCard;
            cardTapActions[SLOT_FAVORITES] = () -> a.ui.post(this::openFavoritesQuickSheet);
        }

        private void openFavoritesQuickSheet() {
            if (a.isFinishing()) return;
            List<Favorites.Entry> favs =
                    Favorites.read(
                            a.prefs != null ? a.prefs.getString(Prefs.FAVORITES, "[]") : "[]");
            if (favs.isEmpty()) {
                shell.switchTab(MobileRootShell.TAB_LIBRARY);
                a.toast("暂无收藏影片，在详情页点爱心即可收藏");
                return;
            }
            final MobileTheme.Palette p = MobileTheme.of(a);
            final MobileBottomSheet.SheetHandle[] handleRef = new MobileBottomSheet.SheetHandle[1];
            LinearLayout list = a.vertical();
            int limit = Math.min(favs.size(), 18);
            for (int i = 0; i < limit; i++) {
                final Favorites.Entry f = favs.get(i);
                LinearLayout row = a.row();
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(a.dp(12), a.dp(9), a.dp(12), a.dp(9));
                row.setBackground(MobileTheme.cardBg(a, 14));
                MobileMotion.bindPress(row, 0.97f);

                final ImageView poster = new ImageView(a);
                poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
                poster.setBackground(MobileTheme.subtleBg(a, 8));
                if (Build.VERSION.SDK_INT >= 21) {
                    poster.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
                    UiCompat.setClipToOutline(poster, true);
                }
                if (f.poster != null && !f.poster.isEmpty()) {
                    a.poster(f.poster, poster);
                }
                LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(a.dp(38), a.dp(52));
                pLp.rightMargin = a.dp(11);
                row.addView(poster, pLp);

                LinearLayout info = a.vertical();
                TextView titleTv = a.text(f.title, 14f, p.textPrimary);
                titleTv.setTypeface(null, Typeface.BOLD);
                titleTv.setSingleLine(true);
                titleTv.setEllipsize(TextUtils.TruncateAt.END);
                info.addView(titleTv);

                String siteDisplay = f.site == null ? "" : f.site;
                if (a.config != null && a.config.sites != null) {
                    for (Cms.Site s : a.config.sites) {
                        if (s != null && s.key != null && s.key.equals(f.site)) {
                            siteDisplay = s.name;
                            break;
                        }
                    }
                }
                TextView subTv =
                        a.text(
                                siteDisplay.isEmpty() ? "点击查看详情" : ("片源 · " + siteDisplay),
                                11.5f,
                                p.textSecondary);
                subTv.setSingleLine(true);
                subTv.setEllipsize(TextUtils.TruncateAt.END);
                subTv.setPadding(0, a.dp(2), 0, 0);
                info.addView(subTv);
                row.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

                MobileIcons.IconView chev =
                        MobileIcons.create(a, MobileIcons.IC_CHEVRON_RIGHT, 14f, p.textTertiary);
                row.addView(chev, new LinearLayout.LayoutParams(a.dp(14), a.dp(14)));

                row.setOnClickListener(
                        v -> {
                            if (handleRef[0] != null) handleRef[0].dismiss();
                            if (PersonalNetdiskBrowser.tryOpenPersonalCloudEntry(a, f.site, f.id)) {
                                return;
                            }
                            Cms.Site targetSite = null;
                            if (a.config != null && a.config.sites != null) {
                                for (Cms.Site s : a.config.sites) {
                                    if (s != null && s.key != null && s.key.equals(f.site)) {
                                        targetSite = s;
                                        break;
                                    }
                                }
                            }
                            if (targetSite == null) {
                                MobileRootShell.openSearch(a, f.title);
                                return;
                            }
                            MobilePosterTransition.openDetailFromCard(
                                    a, targetSite, f.video(), poster, 8f, false);
                        });

                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, -2);
                rLp.bottomMargin = a.dp(8);
                list.addView(row, rLp);
            }
            if (favs.size() > limit) {
                TextView moreBtn = a.text("在「我的」中查看全部 " + favs.size() + " 部收藏 →", 13f, p.accent);
                moreBtn.setTypeface(null, Typeface.BOLD);
                moreBtn.setGravity(Gravity.CENTER);
                moreBtn.setPadding(a.dp(12), a.dp(11), a.dp(12), a.dp(11));
                moreBtn.setBackground(MobileTheme.subtleBg(a, 12));
                moreBtn.setOnClickListener(
                        v -> {
                            if (handleRef[0] != null) handleRef[0].dismiss();
                            shell.switchTab(MobileRootShell.TAB_LIBRARY);
                        });
                list.addView(moreBtn, new LinearLayout.LayoutParams(-1, -2));
            }
            handleRef[0] =
                    MobileBottomSheet.showCustom(a, "追剧收藏（" + favs.size() + " 部）", list, null);
        }

        private void bindLiveCardDataIfChanged() {
            long rev = WatchHistory.revision();
            String siteKey =
                    shell.activeSite != null && shell.activeSite.key != null
                            ? shell.activeSite.key
                            : "";
            int totalSites = a.config != null && a.config.sites != null ? a.config.sites.size() : 0;
            int drives = NetdiskStore.loggedInCount(a);
            boolean ucTvReady = NetdiskStore.hasUcTvCredential(a);
            String favRaw = a.prefs != null ? a.prefs.getString(Prefs.FAVORITES, "[]") : "[]";

            if (rev != lastBoundHistoryRev) {
                lastBoundHistoryRev = rev;
                List<WatchHistory.Entry> history =
                        a.collapsedWatchHistory(CrossSourceHistoryMerger.isEnabled(a));
                cachedLatestHistory =
                        (history != null && !history.isEmpty()) ? history.get(0) : null;
                if (cachedLatestHistory == null) {
                    resumeArtWrap.setVisibility(View.GONE);
                    resumeEmptyBadge.setVisibility(View.VISIBLE);
                    resumeTitleView.setText("继续观看");
                    resumeSubView.setText("播放影片后自动出现在这里");
                    resumeProgressTrack.setVisibility(View.GONE);
                    cachedResumePosterUrl = "";
                } else {
                    resumeArtWrap.setVisibility(View.VISIBLE);
                    resumeEmptyBadge.setVisibility(View.GONE);
                    resumeProgressTrack.setVisibility(View.VISIBLE);
                    String posterUrl =
                            cachedLatestHistory.poster != null ? cachedLatestHistory.poster : "";
                    if (!posterUrl.equals(cachedResumePosterUrl)) {
                        cachedResumePosterUrl = posterUrl;
                        if (!posterUrl.isEmpty()) {
                            a.poster(posterUrl, resumePosterView);
                        }
                    }
                    String titleStr =
                            cachedLatestHistory.title != null
                                            && !cachedLatestHistory.title.trim().isEmpty()
                                    ? cachedLatestHistory.title.trim()
                                    : "继续播放";
                    resumeTitleView.setText(titleStr);
                    resumeSubView.setText(buildCompactProgressText(cachedLatestHistory));
                    float frac =
                            cachedLatestHistory.duration > 0L
                                    ? Math.max(
                                            0.06f,
                                            Math.min(
                                                    1f,
                                                    (float) cachedLatestHistory.position
                                                            / cachedLatestHistory.duration))
                                    : 0.25f;
                    LinearLayout.LayoutParams flp =
                            (LinearLayout.LayoutParams) resumeProgressFill.getLayoutParams();
                    LinearLayout.LayoutParams rlp =
                            (LinearLayout.LayoutParams) resumeProgressRest.getLayoutParams();
                    if (Math.abs(flp.weight - frac) > 0.01f) {
                        flp.weight = frac;
                        rlp.weight = Math.max(0.001f, 1f - frac);
                        resumeProgressFill.setLayoutParams(flp);
                        resumeProgressRest.setLayoutParams(rlp);
                    }
                }
            }

            if (!siteKey.equals(lastBoundSiteKey) || totalSites != lastBoundSiteCount) {
                lastBoundSiteKey = siteKey;
                lastBoundSiteCount = totalSites;
                String siteName =
                        shell.activeSite != null
                                        && shell.activeSite.name != null
                                        && !shell.activeSite.name.isEmpty()
                                ? shell.activeSite.name
                                : "尚未选择片源";
                sourceTitleView.setText(siteName);
                sourceSubView.setText(totalSites > 0 ? "轻点一键切换片源" : "轻点导入或切换片源");
                sourceCountBadge.setText(
                        totalSites > 0 ? String.format(Locale.US, "%d 站", totalSites) : "换源");
            }

            if (drives != lastBoundDriveCount || ucTvReady != lastBoundUcTvReady) {
                lastBoundDriveCount = drives;
                lastBoundUcTvReady = ucTvReady;
                cloudTitleView.setText("云盘中心");
                cloudSubView.setText(
                        ucTvReady
                                ? "已开 UC TV 多端加速 · 自动同步"
                                : (drives > 0 ? "管理网盘 Cookie 与多端加速" : "登录夸克 / UC / 阿里云盘"));
                cloudStatusBadge.setText(
                        ucTvReady ? "多端加速" : (drives > 0 ? ("已登 " + drives) : "去登录"));
            }

            if (favRaw != null && !favRaw.equals(lastBoundFavoritesRaw)) {
                lastBoundFavoritesRaw = favRaw;
                cachedFavorites = Favorites.read(favRaw);
                if (cachedFavorites.isEmpty()) {
                    favTitleView.setText("追剧收藏");
                    favSubView.setText("轻点管理想看影片与常追剧集");
                    favCountBadge.setText("去看看");
                } else {
                    Favorites.Entry first = cachedFavorites.get(0);
                    favTitleView.setText("追剧收藏");
                    String latestName =
                            first != null && first.title != null ? first.title.trim() : "";
                    favSubView.setText(latestName.isEmpty() ? "轻点查看已收藏影片" : ("最近：" + latestName));
                    favCountBadge.setText(cachedFavorites.size() + " 部");
                }
            }
        }

        void syncActiveTab(int activeTab) {
            MobileTheme.Palette p = MobileTheme.of(a);
            boolean searchAct = activeTab == MobileRootShell.TAB_SEARCH;
            boolean settingsAct = activeTab == MobileRootShell.TAB_SETTINGS;
            float stroke = MobileTheme.hairlinePx(a);

            searchBtn.setBackground(
                    new MobileTheme.SculptedActionDrawable(p.isDark, searchAct, p.accent, stroke));
            UiCompat.setElevation(searchBtn, a.dp(searchAct ? 4f : (p.isDark ? 1.5f : 2.5f)));
            searchIcon.setTint(searchAct ? p.accentOnFill : p.textPrimary);
            searchIcon.setFilled(searchAct);

            settingsBtn.setBackground(
                    new MobileTheme.SculptedActionDrawable(
                            p.isDark, settingsAct, p.accent, stroke));
            UiCompat.setElevation(settingsBtn, a.dp(settingsAct ? 4f : (p.isDark ? 1.5f : 2.5f)));
            settingsIcon.setTint(settingsAct ? p.accentOnFill : p.textPrimary);
            settingsIcon.setFilled(settingsAct);
        }

        private void stopBrandHintAnim() {
            if (brandHintStep != null) {
                MotionLoop.remove(brandHintStep);
                brandHintStep = null;
            }
        }

        private void applyBrandHintVisual(float hintAlpha) {
            if (brandHintView == null || brandWordmarkView == null) return;
            float clamped = Math.max(0f, Math.min(1f, hintAlpha));
            float presence = Math.min(1f, clamped / 0.86f);
            brandHintView.setAlpha(clamped);
            brandWordmarkView.setTranslationY(-a.dp(3.8f) * presence);
            float sc = lerp(1.04f, 0.92f, presence);
            brandWordmarkView.setScaleX(sc);
            brandWordmarkView.setScaleY(sc);
        }

        void triggerBrandHintFade() {
            if (brandHintView == null || brandWordmarkView == null) return;
            stopBrandHintAnim();
            if (MobileMotion.isReduced(a)) {
                applyBrandHintVisual(0.65f);
                return;
            }
            applyBrandHintVisual(0f);
            final float[] elapsed = {0f};
            brandHintStep =
                    dt -> {
                        if (!UiCompat.isAttached(deckView)) {
                            brandHintStep = null;
                            return false;
                        }
                        elapsed[0] += Math.min(0.032f, Math.max(0.004f, dt));
                        float alpha = computeBrandHintAlpha(elapsed[0]);
                        applyBrandHintVisual(alpha);
                        if (elapsed[0] >= 4.15f) {
                            applyBrandHintVisual(0f);
                            brandHintStep = null;
                            return false;
                        }
                        return true;
                    };
            MotionLoop.add(brandHintStep);
        }

        boolean isCollapsed() {
            return collapsed;
        }

        void stopCollapseSpring() {
            if (collapseStep != null) {
                MotionLoop.remove(collapseStep);
                collapseStep = null;
            }
        }

        void setCollapsed(boolean nextCollapsed, boolean animate) {
            float target = nextCollapsed ? 1f : 0f;
            if (this.collapsed == nextCollapsed
                    && (collapseSpring == null
                            || Math.abs(collapseSpring.value - target) <= 0.004f)) {
                return;
            }
            this.collapsed = nextCollapsed;
            if (nextCollapsed) {
                stopBrandHintAnim();
            }
            if (collapseSpring == null) {
                collapseSpring =
                        new MotionSpring(
                                nextCollapsed ? 0f : 1f,
                                MotionTokens.SPRING_PLAYER_TRANSITION.motionSpringFrequency,
                                0.002f);
            }
            if (!animate || MobileMotion.isReduced(a) || !UiCompat.isAttached(hostStage)) {
                stopCollapseSpring();
                collapseSpring.snap(target);
                applyCollapseProgress(target);
                return;
            }
            collapseSpring.target(target);
            if (collapseStep == null) {
                collapseStep =
                        dt -> {
                            if (!UiCompat.isAttached(hostStage)) {
                                collapseStep = null;
                                return false;
                            }
                            boolean moving = collapseSpring.step(dt);
                            applyCollapseProgress(collapseSpring.value);
                            if (!moving) {
                                applyCollapseProgress(collapseSpring.target);
                                collapseStep = null;
                            }
                            return moving;
                        };
            }
            MotionLoop.add(collapseStep);
        }

        void bindBottomCollapsedMist(View mistView) {
            this.bottomCollapsedMistView = mistView;
            if (mistView != null) {
                float curAlpha = collapsedBrandPill.getAlpha();
                mistView.setAlpha(curAlpha);
                mistView.setVisibility(curAlpha > 0.01f ? View.VISIBLE : View.INVISIBLE);
            }
        }

        private void applyCollapseProgress(float rawProgress) {
            PillCollapseMorphSample s =
                    computeCollapseMorphSample(
                            rawProgress, MobileMotion.isReduced(a), collapseSettleOffsetYPx);

            pillBody.setAlpha(s.expandedAlpha);
            pillBody.setScaleX(s.expandedScaleX);
            pillBody.setScaleY(s.expandedScaleY);
            pillBody.setTranslationY(s.expandedTranslationY);
            int nextExpVis = s.expandedAlpha > 0.01f ? View.VISIBLE : View.INVISIBLE;
            if (pillBody.getVisibility() != nextExpVis) {
                pillBody.setVisibility(nextExpVis);
            }
            boolean expInteractive = !collapsed && s.expandedAlpha > 0.2f;
            pillBody.setClickable(expInteractive);
            searchBtn.setEnabled(expInteractive);
            settingsBtn.setEnabled(expInteractive);

            collapsedBrandPill.setAlpha(s.collapsedAlpha);
            collapsedBrandPill.setScaleX(s.collapsedScaleX);
            collapsedBrandPill.setScaleY(s.collapsedScaleY);
            collapsedBrandPill.setTranslationY(s.collapsedTranslationY);
            int nextColVis = s.collapsedAlpha > 0.01f ? View.VISIBLE : View.INVISIBLE;
            if (collapsedBrandPill.getVisibility() != nextColVis) {
                collapsedBrandPill.setVisibility(nextColVis);
            }
            collapsedBrandPill.setClickable(collapsed || s.collapsedAlpha > 0.2f);
            if (bottomCollapsedMistView != null) {
                bottomCollapsedMistView.setAlpha(s.collapsedAlpha);
                if (bottomCollapsedMistView.getVisibility() != nextColVis) {
                    bottomCollapsedMistView.setVisibility(nextColVis);
                }
            }
        }

        void notifyPageScrolled(int scrollYPx) {
            if (scrollYPx <= a.dp(16)) {
                brandScrollHintArmed = true;
                return;
            }
            if (brandScrollHintArmed
                    && scrollYPx >= a.dp(72)
                    && activeSlot == SLOT_BRAND
                    && brandHintStep == null) {
                brandScrollHintArmed = false;
                triggerBrandHintFade();
            }
        }

        void refreshState(boolean animateIfSwitched) {
            bindLiveCardDataIfChanged();

            boolean hasHistory = cachedLatestHistory != null;
            boolean shouldFlipResume = pendingAutoShowResume;
            int prevSlot = activeSlot;
            int nextSlot = resolveInitialSlotOnReturn(activeSlot, shouldFlipResume, hasHistory);
            pendingAutoShowResume = false;
            activeSlot = nextSlot;
            if (animateIfSwitched && prevSlot != nextSlot) {
                deckView.animateProgrammaticSwitch(prevSlot, nextSlot, 0f, -1f);
            } else {
                deckView.layoutIdleStack(activeSlot);
            }
            if (activeSlot == SLOT_BRAND) {
                deckView.post(this::triggerBrandHintFade);
            }
            syncActiveTab(MobileRootShell.activeTab);
        }

        private void performTickHaptic() {
            try {
                int code = Build.VERSION.SDK_INT >= 34 ? 26 : HapticFeedbackConstants.CLOCK_TICK;
                pillBody.performHapticFeedback(code);
            } catch (Throwable ignored) {
            }
        }

        private String buildCompactProgressText(WatchHistory.Entry e) {
            StringBuilder sb = new StringBuilder();
            if (e.episode != null && !e.episode.trim().isEmpty()) {
                sb.append(e.episode.trim());
            }
            if (e.position > 0L) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(formatClock(e.position));
                if (e.duration > 0L) {
                    sb.append(" / ").append(formatClock(e.duration));
                }
            }
            return sb.length() == 0 ? "点击继续观看" : sb.toString();
        }

        private String formatClock(long ms) {
            long totalSec = Math.max(0L, ms / 1000L);
            long h = totalSec / 3600L;
            long m = (totalSec % 3600L) / 60L;
            long s = totalSec % 60L;
            if (h > 0L) {
                return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
            }
            return String.format(Locale.US, "%02d:%02d", m, s);
        }

        /**
         * 120fps 360-degree omni-directional stacked-card viewport: swiped front cards follow the
         * finger freely in ANY direction (up / down / left / right / diagonal) with physical card
         * tilt, peel outward along that exact angle, flip Z-order behind the deck via pure GPU
         * {@code translationZ}, and tuck cleanly onto the bottom of the stack with ZERO {@code
         * bringToFront()} and ZERO {@code requestLayout()} passes.
         */
        private final class StackedCardDeckView extends FrameLayout {
            private final int cardH;
            private final int touchSlop;
            private final float peek1Y;
            private final float peek2Y;
            private float downRawX;
            private float downRawY;
            private float currentDragDx;
            private float currentDragDy;
            private boolean draggingOmni;
            private VelocityTracker tracker;
            private MotionLoop.Step animStep;

            StackedCardDeckView(MainActivity activity, int pillBodyH, int cardH) {
                super(activity);
                this.cardH = Math.max(1, cardH);
                this.touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
                boolean compactStage = pillBodyH <= activity.dp(54);
                this.peek1Y = activity.dp(compactStage ? 2.8f : 3.4f);
                this.peek2Y = activity.dp(compactStage ? 5.6f : 6.8f);
                setClipChildren(false);
                setClipToPadding(false);
                setClickable(true);

                int totalStackH = Math.round(this.cardH + this.peek2Y);
                int centeredTop = Math.max(activity.dp(4.5f), (pillBodyH - totalStackH) / 2);
                FrameLayout.LayoutParams lp =
                        new FrameLayout.LayoutParams(-1, this.cardH, Gravity.TOP);
                lp.topMargin = centeredTop;
                lp.leftMargin = activity.dp(2f);
                lp.rightMargin = activity.dp(2f);
                for (int i = 0; i < WIDGET_COUNT; i++) {
                    addView(cardViews[i], new FrameLayout.LayoutParams(lp));
                }
                layoutIdleStack(activeSlot);
            }

            private int currentSwipeMode() {
                if (a == null) return SWIPE_MODE_LOOP_FORWARD;
                try {
                    return clampSwipeMode(a.mobilePrefs().getInt(Prefs.DYNAMIC_PILL_SWIPE_MODE, 0));
                } catch (Throwable ignored) {
                    return SWIPE_MODE_LOOP_FORWARD;
                }
            }

            private int activeStepDeltaForVector(float dx, float dy) {
                return resolveConfiguredStepDelta(currentSwipeMode(), dx, dy);
            }

            private float cardWidthPx() {
                return Math.max(a.dp(180), getWidth());
            }

            private void stopAnim() {
                if (animStep != null) {
                    MotionLoop.remove(animStep);
                    animStep = null;
                }
            }

            private void setCardZ(View v, float elevDp, float transZDp) {
                UiCompat.setElevation(v, a.dp(elevDp));
                if (Build.VERSION.SDK_INT >= 21) {
                    float tz = a.dp(transZDp);
                    if (v.getTranslationZ() != tz) {
                        v.setTranslationZ(tz);
                    }
                }
            }

            private void applyCardPose(
                    View v,
                    float tx,
                    float ty,
                    float rotDeg,
                    float scale,
                    float alpha,
                    float elevDp,
                    float transZDp,
                    int vis) {
                applyCardPoseXY(v, tx, ty, rotDeg, scale, scale, alpha, elevDp, transZDp, vis);
            }

            private void applyCardPoseXY(
                    View v,
                    float tx,
                    float ty,
                    float rotDeg,
                    float scaleX,
                    float scaleY,
                    float alpha,
                    float elevDp,
                    float transZDp,
                    int vis) {
                if (v.getVisibility() != vis) v.setVisibility(vis);
                v.setTranslationX(tx);
                v.setTranslationY(ty);
                v.setRotation(rotDeg);
                v.setScaleX(scaleX);
                v.setScaleY(scaleY);
                v.setAlpha(alpha);
                setCardZ(v, elevDp, transZDp);
            }

            void layoutIdleStack(int frontIdx) {
                stopAnim();
                int safeFront = ((frontIdx % WIDGET_COUNT) + WIDGET_COUNT) % WIDGET_COUNT;
                int slot1 = stepWidgetSlot(safeFront, 1);
                int slot2 = stepWidgetSlot(safeFront, 2);
                for (int i = 0; i < WIDGET_COUNT; i++) {
                    View v = cardViews[i];
                    if (i == safeFront) {
                        applyCardPoseXY(v, 0f, 0f, 0f, 1.0f, 1.0f, 1.0f, 5.0f, 8f, View.VISIBLE);
                    } else if (i == slot1) {
                        applyCardPoseXY(
                                v, 0f, peek1Y, 0f, 0.915f, 0.96f, 0.96f, 2.6f, 3f, View.VISIBLE);
                    } else if (i == slot2) {
                        applyCardPoseXY(
                                v, 0f, peek2Y, 0f, 0.83f, 0.92f, 0.88f, 1.2f, 1f, View.VISIBLE);
                    } else {
                        applyCardPoseXY(
                                v, 0f, peek2Y, 0f, 0.80f, 0.90f, 0f, 0f, 0f, View.INVISIBLE);
                    }
                }
                if (Build.VERSION.SDK_INT < 21) {
                    cardViews[slot2].bringToFront();
                    cardViews[slot1].bringToFront();
                    cardViews[safeFront].bringToFront();
                }
            }

            private void applyInteractiveDrag360(float dragX, float dragY) {
                int front = activeSlot;
                int stepDelta = activeStepDeltaForVector(dragX, dragY);
                float cw = cardWidthPx();
                float dragFrac =
                        Math.min(
                                1f,
                                (float) Math.hypot(dragX / (cw * 0.42f), dragY / (cardH * 0.82f)));
                float rotDeg = Math.max(-10f, Math.min(10f, (dragX / cw) * 16f));

                if (stepDelta < 0) {
                    int prevCard = stepWidgetSlot(front, -1);
                    int slot1 = stepWidgetSlot(front, 1);
                    for (int i = 0; i < WIDGET_COUNT; i++) {
                        if (i != front && i != prevCard && i != slot1) {
                            View v = cardViews[i];
                            if (v.getVisibility() != View.INVISIBLE)
                                v.setVisibility(View.INVISIBLE);
                            v.setAlpha(0f);
                            setCardZ(v, 0f, 0f);
                        }
                    }
                    applyCardPoseXY(
                            cardViews[slot1],
                            0f,
                            lerp(peek1Y, peek2Y, dragFrac),
                            0f,
                            lerp(0.915f, 0.83f, dragFrac),
                            lerp(0.96f, 0.92f, dragFrac),
                            lerp(0.96f, 0.88f, dragFrac),
                            lerp(2.6f, 1.2f, dragFrac),
                            lerp(3f, 1f, dragFrac),
                            View.VISIBLE);
                    applyCardPoseXY(
                            cardViews[front],
                            0f,
                            lerp(0f, peek1Y, dragFrac),
                            0f,
                            lerp(1.0f, 0.915f, dragFrac),
                            lerp(1.0f, 0.96f, dragFrac),
                            lerp(1.0f, 0.96f, dragFrac),
                            lerp(5.0f, 2.6f, dragFrac),
                            lerp(6f, 3f, dragFrac),
                            View.VISIBLE);
                    applyCardPoseXY(
                            cardViews[prevCard],
                            dragX * 0.55f,
                            lerp(peek2Y, dragY * 0.65f, dragFrac),
                            rotDeg * 0.65f,
                            lerp(0.83f, 0.98f, dragFrac),
                            lerp(0.92f, 0.98f, dragFrac),
                            lerp(0.75f, 1.0f, dragFrac),
                            lerp(1.5f, 6.8f, dragFrac),
                            dragFrac > 0.36f ? 10f : 0.6f,
                            View.VISIBLE);
                    return;
                }

                int incoming = stepWidgetSlot(front, 1);
                int nextBack = stepWidgetSlot(incoming, 1);
                for (int i = 0; i < WIDGET_COUNT; i++) {
                    if (i != front && i != incoming && i != nextBack) {
                        View v = cardViews[i];
                        if (v.getVisibility() != View.INVISIBLE) v.setVisibility(View.INVISIBLE);
                        v.setAlpha(0f);
                        setCardZ(v, 0f, 0f);
                    }
                }
                applyCardPoseXY(
                        cardViews[nextBack],
                        0f,
                        lerp(peek2Y, peek1Y, dragFrac),
                        0f,
                        lerp(0.83f, 0.915f, dragFrac),
                        lerp(0.92f, 0.96f, dragFrac),
                        lerp(0.88f, 0.96f, dragFrac),
                        lerp(1.2f, 2.6f, dragFrac),
                        lerp(1f, 3f, dragFrac),
                        View.VISIBLE);
                applyCardPoseXY(
                        cardViews[incoming],
                        0f,
                        lerp(peek1Y, 0f, dragFrac),
                        0f,
                        lerp(0.915f, 1.0f, dragFrac),
                        lerp(0.96f, 1.0f, dragFrac),
                        lerp(0.96f, 1.0f, dragFrac),
                        lerp(2.6f, 5.0f, dragFrac),
                        lerp(3f, 6f, dragFrac),
                        View.VISIBLE);
                applyCardPoseXY(
                        cardViews[front],
                        dragX,
                        dragY,
                        rotDeg,
                        lerp(1.0f, 0.93f, dragFrac),
                        lerp(1.0f, 0.93f, dragFrac),
                        lerp(1.0f, 0.94f, dragFrac),
                        7f,
                        10f,
                        View.VISIBLE);
            }

            void animateProgrammaticSwitch(
                    int outgoingSlot, int incomingSlot, float dirX, float dirY) {
                launchTuckAnimation360(outgoingSlot, incomingSlot, 1, 0f, 0f, dirX, dirY);
            }

            private void launchTuckAnimation360(
                    final int outgoingSlot,
                    final int incomingSlot,
                    final int stepDelta,
                    final float startDx,
                    final float startDy,
                    final float dirX,
                    final float dirY) {
                stopAnim();
                if (MobileMotion.isReduced(a) || !UiCompat.isAttached(this)) {
                    layoutIdleStack(incomingSlot);
                    return;
                }
                if (stepDelta < 0) {
                    launchReverseUntuckAnimation360(
                            outgoingSlot, incomingSlot, startDx, startDy, dirX, dirY);
                    return;
                }
                final int nextBackSlot = stepWidgetSlot(incomingSlot, 1);
                final float cw = cardWidthPx();
                final float apexRX = cw * 0.48f;
                final float apexRY = cardH * 0.78f;
                final float startFrac =
                        Math.min(
                                1f,
                                (float)
                                        Math.hypot(
                                                startDx / (cw * 0.42f), startDy / (cardH * 0.82f)));
                final float[] elapsed = {0f};
                final boolean[] legacyFlipped = {false};
                final float durationSec = 0.29f;

                for (int i = 0; i < WIDGET_COUNT; i++) {
                    if (i != outgoingSlot && i != incomingSlot && i != nextBackSlot) {
                        View v = cardViews[i];
                        if (v.getVisibility() != View.INVISIBLE) v.setVisibility(View.INVISIBLE);
                        v.setAlpha(0f);
                        setCardZ(v, 0f, 0f);
                    }
                }

                animStep =
                        dt -> {
                            if (!UiCompat.isAttached(this)) {
                                animStep = null;
                                return false;
                            }
                            elapsed[0] += Math.min(0.032f, Math.max(0.004f, dt));
                            float t = Math.min(1f, elapsed[0] / durationSec);
                            float riseEase = easeOutCubic(Math.min(1f, t / 0.72f));

                            CardTuckSample out =
                                    computeCardTuckSample360(
                                            t, startDx, startDy, dirX, dirY, apexRX, apexRY,
                                            peek2Y);

                            float inT = lerp(startFrac, 1f, riseEase);
                            applyCardPoseXY(
                                    cardViews[incomingSlot],
                                    0f,
                                    lerp(peek1Y, 0f, inT),
                                    0f,
                                    lerp(0.915f, 1.0f, inT),
                                    lerp(0.96f, 1.0f, inT),
                                    lerp(0.96f, 1.0f, inT),
                                    lerp(3.0f, 5.0f, inT),
                                    out.behindDeck ? 8f : 5f,
                                    View.VISIBLE);
                            applyCardPoseXY(
                                    cardViews[nextBackSlot],
                                    0f,
                                    lerp(peek2Y, peek1Y, inT),
                                    0f,
                                    lerp(0.83f, 0.915f, inT),
                                    lerp(0.92f, 0.96f, inT),
                                    lerp(0.88f, 0.96f, inT),
                                    lerp(1.2f, 2.6f, inT),
                                    out.behindDeck ? 3f : 2f,
                                    View.VISIBLE);
                            applyCardPose(
                                    cardViews[outgoingSlot],
                                    out.translationX,
                                    out.translationY,
                                    out.rotationDeg,
                                    out.scale,
                                    out.alpha,
                                    out.behindDeck ? 1.0f : 7.5f,
                                    out.behindDeck ? 0.2f : 10.5f,
                                    View.VISIBLE);

                            if (Build.VERSION.SDK_INT < 21 && out.behindDeck && !legacyFlipped[0]) {
                                legacyFlipped[0] = true;
                                cardViews[outgoingSlot].bringToFront();
                                cardViews[nextBackSlot].bringToFront();
                                cardViews[incomingSlot].bringToFront();
                            }

                            if (t >= 1f) {
                                animStep = null;
                                layoutIdleStack(incomingSlot);
                                return false;
                            }
                            return true;
                        };
                MotionLoop.add(animStep);
            }

            private void launchReverseUntuckAnimation360(
                    final int prevFrontSlot,
                    final int incomingPrevSlot,
                    final float startDx,
                    final float startDy,
                    final float dirX,
                    final float dirY) {
                final int shiftedSlot2 = stepWidgetSlot(prevFrontSlot, 1);
                final float cw = cardWidthPx();
                final float apexRX = cw * 0.42f;
                final float apexRY = cardH * 0.76f;
                final float[] elapsed = {0f};
                final boolean[] legacyFlipped = {false};
                final float durationSec = 0.28f;

                for (int i = 0; i < WIDGET_COUNT; i++) {
                    if (i != prevFrontSlot && i != incomingPrevSlot && i != shiftedSlot2) {
                        View v = cardViews[i];
                        if (v.getVisibility() != View.INVISIBLE) v.setVisibility(View.INVISIBLE);
                        v.setAlpha(0f);
                        setCardZ(v, 0f, 0f);
                    }
                }

                animStep =
                        dt -> {
                            if (!UiCompat.isAttached(this)) {
                                animStep = null;
                                return false;
                            }
                            elapsed[0] += Math.min(0.032f, Math.max(0.004f, dt));
                            float t = Math.min(1f, elapsed[0] / durationSec);
                            float settle = easeOutCubic(Math.min(1f, t / 0.76f));

                            CardTuckSample rev =
                                    computeCardReverseUntuckSample360(
                                            t, startDx, startDy, dirX, dirY, apexRX, apexRY,
                                            peek2Y);

                            applyCardPoseXY(
                                    cardViews[shiftedSlot2],
                                    0f,
                                    lerp(peek1Y, peek2Y, settle),
                                    0f,
                                    lerp(0.915f, 0.83f, settle),
                                    lerp(0.96f, 0.92f, settle),
                                    lerp(0.96f, 0.88f, settle),
                                    lerp(2.6f, 1.2f, settle),
                                    1.2f,
                                    View.VISIBLE);
                            applyCardPoseXY(
                                    cardViews[prevFrontSlot],
                                    0f,
                                    lerp(0f, peek1Y, settle),
                                    0f,
                                    lerp(1.0f, 0.915f, settle),
                                    lerp(1.0f, 0.96f, settle),
                                    lerp(1.0f, 0.96f, settle),
                                    lerp(5.0f, 2.6f, settle),
                                    rev.behindDeck ? 6f : 3f,
                                    View.VISIBLE);
                            applyCardPose(
                                    cardViews[incomingPrevSlot],
                                    rev.translationX,
                                    rev.translationY,
                                    rev.rotationDeg,
                                    rev.scale,
                                    rev.alpha,
                                    rev.behindDeck ? 1.5f : 7.0f,
                                    rev.behindDeck ? 0.5f : 10.5f,
                                    View.VISIBLE);

                            if (Build.VERSION.SDK_INT < 21
                                    && !rev.behindDeck
                                    && !legacyFlipped[0]) {
                                legacyFlipped[0] = true;
                                cardViews[shiftedSlot2].bringToFront();
                                cardViews[prevFrontSlot].bringToFront();
                                cardViews[incomingPrevSlot].bringToFront();
                            }

                            if (t >= 1f) {
                                animStep = null;
                                layoutIdleStack(incomingPrevSlot);
                                return false;
                            }
                            return true;
                        };
                MotionLoop.add(animStep);
            }

            private void launchCancelSnapBack360(final float startDx, final float startDy) {
                stopAnim();
                if (MobileMotion.isReduced(a) || !UiCompat.isAttached(this)) {
                    layoutIdleStack(activeSlot);
                    return;
                }
                final float[] elapsed = {0f};
                final float durationSec = 0.16f;
                animStep =
                        dt -> {
                            if (!UiCompat.isAttached(this)) {
                                animStep = null;
                                return false;
                            }
                            elapsed[0] += Math.min(0.032f, Math.max(0.004f, dt));
                            float t = Math.min(1f, elapsed[0] / durationSec);
                            float e = easeOutCubic(t);
                            applyInteractiveDrag360(lerp(startDx, 0f, e), lerp(startDy, 0f, e));
                            if (t >= 1f) {
                                animStep = null;
                                layoutIdleStack(activeSlot);
                                return false;
                            }
                            return true;
                        };
                MotionLoop.add(animStep);
            }

            private void recycleTracker() {
                if (tracker != null) {
                    tracker.recycle();
                    tracker = null;
                }
            }

            @Override
            public boolean onInterceptTouchEvent(MotionEvent ev) {
                if (collapsed) return false;
                int act = ev.getActionMasked();
                if (act == MotionEvent.ACTION_DOWN) {
                    downRawX = ev.getRawX();
                    downRawY = ev.getRawY();
                    return false;
                }
                if (act == MotionEvent.ACTION_MOVE) {
                    float dist =
                            (float) Math.hypot(ev.getRawX() - downRawX, ev.getRawY() - downRawY);
                    return dist > touchSlop * 0.6f;
                }
                return false;
            }

            @Override
            public boolean onTouchEvent(MotionEvent ev) {
                if (collapsed) return false;
                int act = ev.getActionMasked();
                if (act == MotionEvent.ACTION_DOWN) {
                    stopAnim();
                    layoutIdleStack(activeSlot);
                    downRawX = ev.getRawX();
                    downRawY = ev.getRawY();
                    currentDragDx = 0f;
                    currentDragDy = 0f;
                    draggingOmni = false;
                    recycleTracker();
                    tracker = VelocityTracker.obtain();
                    tracker.addMovement(ev);
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    View front = cardViews[activeSlot];
                    front.setScaleX(0.975f);
                    front.setScaleY(0.975f);
                    return true;
                }
                if (tracker == null) tracker = VelocityTracker.obtain();
                tracker.addMovement(ev);

                if (act == MotionEvent.ACTION_MOVE) {
                    float dx = ev.getRawX() - downRawX;
                    float dy = ev.getRawY() - downRawY;
                    float dist = (float) Math.hypot(dx, dy);
                    if (!draggingOmni && dist > touchSlop * 0.6f) {
                        draggingOmni = true;
                    }
                    if (draggingOmni) {
                        float cw = cardWidthPx();
                        currentDragDx = MobileMotion.rubberBand(dx, cw * 0.45f);
                        currentDragDy = MobileMotion.rubberBand(dy, cardH * 0.78f);
                        applyInteractiveDrag360(currentDragDx, currentDragDy);
                    }
                    return true;
                }
                if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(false);
                    }
                    float dx = ev.getRawX() - downRawX;
                    float dy = ev.getRawY() - downRawY;
                    tracker.computeCurrentVelocity(1000, 6500f);
                    float vx = tracker.getXVelocity();
                    float vy = tracker.getYVelocity();
                    recycleTracker();

                    boolean wasDragging = draggingOmni;
                    float relDx = currentDragDx;
                    float relDy = currentDragDy;
                    draggingOmni = false;
                    currentDragDx = 0f;
                    currentDragDy = 0f;

                    int cwInt = Math.round(cardWidthPx());
                    if (wasDragging
                            && act == MotionEvent.ACTION_UP
                            && shouldCommitOmniSwipe(dx, dy, vx, vy, cwInt, cardH)) {
                        int stepDelta = activeStepDeltaForVector(dx, dy);
                        int prev = activeSlot;
                        int next = stepWidgetSlot(prev, stepDelta);
                        activeSlot = next;
                        performTickHaptic();
                        launchTuckAnimation360(prev, next, stepDelta, relDx, relDy, dx, dy);
                        if (next == SLOT_BRAND) {
                            triggerBrandHintFade();
                        }
                        return true;
                    }
                    if (wasDragging) {
                        launchCancelSnapBack360(relDx, relDy);
                        return true;
                    }
                    View front = cardViews[activeSlot];
                    front.setScaleX(1f);
                    front.setScaleY(1f);
                    if (act == MotionEvent.ACTION_UP
                            && Math.hypot(dx, dy) <= Math.max(touchSlop * 2f, a.dp(20))) {
                        Runnable action = cardTapActions[activeSlot];
                        if (action != null) {
                            action.run();
                        }
                    }
                    return true;
                }
                return super.onTouchEvent(ev);
            }

            @Override
            protected void onDetachedFromWindow() {
                stopAnim();
                stopBrandHintAnim();
                stopCollapseSpring();
                recycleTracker();
                super.onDetachedFromWindow();
            }
        }
    }
}
