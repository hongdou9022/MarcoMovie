package com.cloud.movie;

import android.content.SharedPreferences;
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
     * Sculpted frosted-glass outer capsule shell with directional top catchlight and crisp HWUI
     * rounded shadow outline — cool silver-pearl frosted tray in Light Mode so luminous ceramic
     * cards pop crisply, and smoked obsidian glass in Dark Mode.
     */
    private static final class CapsuleShellDrawable extends Drawable {
        private final boolean isDark;
        private final float radiusPx;
        private final float strokePx;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint innerHighlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final RectF insetRect = new RectF();

        CapsuleShellDrawable(boolean isDark, float radiusPx, float strokePx) {
            this.isDark = isDark;
            this.radiusPx = radiusPx;
            this.strokePx = Math.max(1f, strokePx);
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(this.strokePx);
            innerHighlightPaint.setStyle(Paint.Style.STROKE);
            innerHighlightPaint.setStrokeWidth(this.strokePx);
        }

        @Override
        protected void onBoundsChange(Rect b) {
            super.onBoundsChange(b);
            if (b.width() <= 0 || b.height() <= 0) return;
            rect.set(b.left, b.top, b.right, b.bottom);
            float half = strokePx * 0.5f;
            insetRect.set(b.left + half, b.top + half, b.right - half, b.bottom - half);
            fillPaint.setShader(
                    new LinearGradient(
                            0f,
                            b.top,
                            0f,
                            b.bottom,
                            isDark ? 0xF2171B26 : 0xF4EAEFF7,
                            isDark ? 0xF80A0D15 : 0xF6D8E0EE,
                            Shader.TileMode.CLAMP));
            rimPaint.setShader(
                    new LinearGradient(
                            0f,
                            b.top,
                            0f,
                            b.bottom,
                            isDark ? 0x42FFFFFF : 0xF4FFFFFF,
                            isDark ? 0x16FFFFFF : 0x260F172A,
                            Shader.TileMode.CLAMP));
            innerHighlightPaint.setShader(
                    new LinearGradient(
                            0f,
                            b.top,
                            0f,
                            b.top + b.height() * 0.45f,
                            isDark ? 0x1EFFFFFF : 0x80FFFFFF,
                            Color.TRANSPARENT,
                            Shader.TileMode.CLAMP));
        }

        @Override
        public void draw(Canvas canvas) {
            if (rect.isEmpty()) return;
            float r = Math.min(radiusPx, Math.min(rect.width(), rect.height()) * 0.5f);
            canvas.drawRoundRect(rect, r, r, fillPaint);
            canvas.drawRoundRect(insetRect, r, r, rimPaint);
            canvas.save();
            canvas.clipRect(rect.left, rect.top, rect.right, rect.top + rect.height() * 0.45f);
            float inset2 = strokePx * 1.5f;
            canvas.drawRoundRect(
                    rect.left + inset2,
                    rect.top + inset2,
                    rect.right - inset2,
                    rect.bottom - inset2,
                    Math.max(1f, r - inset2),
                    Math.max(1f, r - inset2),
                    innerHighlightPaint);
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
            fillPaint.setAlpha(alpha);
            rimPaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
            fillPaint.setColorFilter(cf);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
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

    /** Sculpted frosted glass circular action medallion for Search &amp; Settings buttons. */
    private static final class SculptedActionDrawable extends Drawable {
        private final boolean isDark;
        private final boolean active;
        private final int accentColor;
        private final float strokePx;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final RectF insetRect = new RectF();

        SculptedActionDrawable(boolean isDark, boolean active, int accentColor, float strokePx) {
            this.isDark = isDark;
            this.active = active;
            this.accentColor = accentColor;
            this.strokePx = Math.max(1f, strokePx);
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(this.strokePx);
        }

        @Override
        protected void onBoundsChange(Rect b) {
            super.onBoundsChange(b);
            if (b.width() <= 0 || b.height() <= 0) return;
            rect.set(b.left, b.top, b.right, b.bottom);
            float half = strokePx * 0.5f;
            insetRect.set(b.left + half, b.top + half, b.right - half, b.bottom - half);
            if (active) {
                int topTint = blendWhite(accentColor, 0.22f);
                fillPaint.setShader(
                        new LinearGradient(
                                0f,
                                b.top,
                                0f,
                                b.bottom,
                                topTint,
                                accentColor,
                                Shader.TileMode.CLAMP));
                rimPaint.setShader(
                        new LinearGradient(
                                0f,
                                b.top,
                                0f,
                                b.bottom,
                                0x70FFFFFF,
                                0x18FFFFFF,
                                Shader.TileMode.CLAMP));
            } else {
                fillPaint.setShader(
                        new LinearGradient(
                                0f,
                                b.top,
                                0f,
                                b.bottom,
                                isDark ? 0x2EFFFFFF : 0xFAFFFFFF,
                                isDark ? 0x12FFFFFF : 0xE6E4EAF4,
                                Shader.TileMode.CLAMP));
                rimPaint.setShader(
                        new LinearGradient(
                                0f,
                                b.top,
                                0f,
                                b.bottom,
                                isDark ? 0x46FFFFFF : 0xFFFFFFFF,
                                isDark ? 0x14FFFFFF : 0x240F172A,
                                Shader.TileMode.CLAMP));
            }
        }

        private static int blendWhite(int color, float ratio) {
            int r = (int) (Color.red(color) + (255 - Color.red(color)) * ratio);
            int g = (int) (Color.green(color) + (255 - Color.green(color)) * ratio);
            int bl = (int) (Color.blue(color) + (255 - Color.blue(color)) * ratio);
            return Color.argb(255, Math.min(255, r), Math.min(255, g), Math.min(255, bl));
        }

        @Override
        public void draw(Canvas canvas) {
            if (rect.isEmpty()) return;
            float r = Math.min(rect.width(), rect.height()) * 0.5f;
            canvas.drawRoundRect(rect, r, r, fillPaint);
            canvas.drawRoundRect(insetRect, r, r, rimPaint);
        }

        @Override
        public void getOutline(Outline outline) {
            if (Build.VERSION.SDK_INT >= 21) {
                Rect b = getBounds();
                if (!b.isEmpty()) {
                    outline.setOval(b);
                }
            }
        }

        @Override
        public void setAlpha(int alpha) {
            fillPaint.setAlpha(alpha);
            rimPaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
            fillPaint.setColorFilter(cf);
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
        final FrameLayout searchBtn;
        final FrameLayout settingsBtn;
        final MobileIcons.IconView searchIcon;
        final MobileIcons.IconView settingsIcon;

        private final MobileRootShell shell;
        private final MainActivity a;
        private final MobilePostureLayout.AdaptiveShellSpec adaptive;
        private final StackedCardDeckView deckView;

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
        private boolean lastBoundUcLoggedIn = false;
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
            int pillH = a.dp(adaptive.dynamicPillHeightDp);
            float radiusPx = a.dp(adaptive.dynamicPillHeightDp * 0.5f);
            float elev = a.dp(p.isDark ? 16f : 12f);

            hostStage =
                    new FrameLayout(a) {
                        @Override
                        protected void onMeasure(int w, int h) {
                            // The stage already excludes lateral system bars and can resize in
                            // place.
                            int available = MeasureSpec.getSize(w);
                            int margin = a.dp(adaptive.widthDp >= 600f ? 22 : 16);
                            int preferred = Math.max(a.dp(276), available) - 2 * margin;
                            pillBody.getLayoutParams().width =
                                    Math.min(
                                            available,
                                            Math.min(
                                                    preferred,
                                                    a.dp(adaptive.dynamicPillMaxWidthDp)));
                            super.onMeasure(w, h);
                        }
                    };
            hostStage.setTag("mobile-bottom-dock");
            hostStage.setClipChildren(false);
            hostStage.setClipToPadding(false);

            pillBody = a.row();
            pillBody.setBaselineAligned(false);
            pillBody.setTag("mobile-dynamic-pill");
            pillBody.setClipChildren(false);
            pillBody.setClipToPadding(false);
            pillBody.setGravity(Gravity.CENTER_VERTICAL);
            pillBody.setPadding(a.dp(10), 0, a.dp(10), 0);
            pillBody.setBackground(
                    new CapsuleShellDrawable(p.isDark, radiusPx, MobileTheme.hairlinePx(a)));
            UiCompat.setElevation(pillBody, elev);
            pillBody.setClickable(true);

            // 1. Clean dot-free 360-degree stacked card deck (generous width, zero clutter!)
            int cardH = Math.max(a.dp(44), pillH - a.dp(17));
            buildAllReusableCards(p);

            deckView = new StackedCardDeckView(a, cardH);
            LinearLayout.LayoutParams deckLp = new LinearLayout.LayoutParams(0, -1, 1f);
            deckLp.rightMargin = a.dp(8);
            pillBody.addView(deckView, deckLp);

            // 2. Subtle hairline separator
            View divider = new View(a);
            divider.setBackgroundColor(MobileTheme.unifiedChromeDivider(p, false));
            LinearLayout.LayoutParams divLp =
                    new LinearLayout.LayoutParams(MobileTheme.hairlinePx(a), a.dp(28));
            divLp.rightMargin = a.dp(8);
            pillBody.addView(divider, divLp);

            // 3. Sculpted frosted glass Search & Settings circular medallions (0ms tap +
            // long-press)
            int btnSize = a.dp(adaptive.dynamicPillHeightDp <= 58 ? 38 : 42);
            searchBtn = new FrameLayout(a);
            searchBtn.setTag("mobile-nav-search");
            searchBtn.setContentDescription("搜索");
            searchIcon = MobileIcons.create(a, MobileIcons.IC_SEARCH, 19.5f, p.textPrimary);
            searchIcon.setStrokeWidthUnits(2.0f);
            searchBtn.addView(
                    searchIcon,
                    new FrameLayout.LayoutParams(a.dp(19.5f), a.dp(19.5f), Gravity.CENTER));
            MobileMotion.bindPress(searchBtn, 0.90f);
            searchBtn.setOnClickListener(v -> shell.toggleOverlayTab(MobileRootShell.TAB_SEARCH));
            if (searchLongPress != null) {
                searchBtn.setOnLongClickListener(searchLongPress);
            }
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(btnSize, btnSize);
            sLp.rightMargin = a.dp(6);
            pillBody.addView(searchBtn, sLp);

            settingsBtn = new FrameLayout(a);
            settingsBtn.setTag("mobile-nav:" + MobileRootShell.TAB_SETTINGS);
            settingsBtn.setContentDescription("设置");
            settingsIcon = MobileIcons.create(a, MobileIcons.IC_SETTINGS, 19.5f, p.textPrimary);
            settingsIcon.setStrokeWidthUnits(1.9f);
            settingsBtn.addView(
                    settingsIcon,
                    new FrameLayout.LayoutParams(a.dp(19.5f), a.dp(19.5f), Gravity.CENTER));
            MobileMotion.bindPress(settingsBtn, 0.90f);
            settingsBtn.setOnClickListener(
                    v -> shell.toggleOverlayTab(MobileRootShell.TAB_SETTINGS));
            if (settingsLongPress != null) {
                settingsBtn.setOnLongClickListener(settingsLongPress);
            }
            pillBody.addView(settingsBtn, new LinearLayout.LayoutParams(btnSize, btnSize));

            hostStage.addView(pillBody, new FrameLayout.LayoutParams(-1, pillH, Gravity.CENTER));

            hostStage.addOnAttachStateChangeListener(
                    new View.OnAttachStateChangeListener() {
                        private SharedPreferences observed;
                        private final SharedPreferences.OnSharedPreferenceChangeListener listener =
                                (prefs, key) -> {
                                    if (prefs != observed || prefs != a.prefs) return;
                                    if (key == null
                                            || Prefs.WATCH_HISTORY.equals(key)
                                            || Prefs.HISTORY_CROSS_SOURCE_MERGE.equals(key)) {
                                        // The commit notification can precede the revision
                                        // increment.
                                        bindResumeCardIfChanged(true);
                                    }
                                };

                        @Override
                        public void onViewAttachedToWindow(View v) {
                            observed = a.prefs;
                            if (observed != null)
                                observed.registerOnSharedPreferenceChangeListener(listener);
                            bindResumeCardIfChanged(false);
                        }

                        @Override
                        public void onViewDetachedFromWindow(View v) {
                            if (observed != null)
                                observed.unregisterOnSharedPreferenceChangeListener(listener);
                            observed = null;
                        }
                    });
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
            card.setBaselineAligned(false);
            card.setTag(tag);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(a.dp(10), 0, a.dp(10), 0);
            card.setBackground(
                    new TactileCardDrawable(
                            isDark,
                            a.dp(18f),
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
            bg.setCornerRadius(a.dp(10f));
            bg.setStroke(MobileTheme.hairlinePx(a), rimColor);
            box.setBackground(bg);
            MobileIcons.IconView ic = MobileIcons.create(a, iconId, 15.5f, iconColor);
            ic.setStrokeWidthUnits(2.0f);
            box.addView(ic, new FrameLayout.LayoutParams(a.dp(15.5f), a.dp(15.5f), Gravity.CENTER));
            box.setClickable(false);
            box.setFocusable(false);
            return box;
        }

        private TextView createMicroBadge(String text, int textColor, int fillColor, int rimColor) {
            TextView badge = a.text(text, 9.5f, textColor);
            badge.setTypeface(null, Typeface.BOLD);
            badge.setSingleLine(true);
            badge.setIncludeFontPadding(false);
            badge.setPadding(a.dp(7f), a.dp(3.2f), a.dp(7f), a.dp(3.2f));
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
                    brandWordmarkView, new FrameLayout.LayoutParams(-2, a.dp(30), Gravity.CENTER));

            brandHintView = new EdgeFadeHintView(a, "点击回到首页顶部", dark ? 0xFFBBD0EE : 0xFF52637A);
            brandHintView.setTag("pill-brand-top-hint");
            FrameLayout.LayoutParams bhLp =
                    new FrameLayout.LayoutParams(
                            -2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            bhLp.bottomMargin = a.dp(3.5f);
            brandStage.addView(brandHintView, bhLp);

            brandCard.addView(brandStage, new LinearLayout.LayoutParams(-1, -1));
            cardViews[SLOT_BRAND] = brandCard;
            cardTapActions[SLOT_BRAND] =
                    () -> {
                        boolean didScroll = shell.scrollActivePageToTop();
                        if (!didScroll) {
                            if (MobileRootShell.activeTab != MobileRootShell.TAB_HOME) {
                                shell.switchTab(MobileRootShell.TAB_HOME);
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
            LinearLayout.LayoutParams raLp = new LinearLayout.LayoutParams(a.dp(29), a.dp(36));
            raLp.rightMargin = a.dp(9);
            resumeCard.addView(resumeArtWrap, raLp);

            resumeEmptyBadge =
                    createGlassMedallion(
                            MobileIcons.IC_PLAY,
                            dark ? 0xFFFF8CA2 : 0xFFE11D48,
                            dark ? 0x30FF5A79 : 0x1EE11D48,
                            dark ? 0x58FF8CA2 : 0x38E11D48);
            resumeEmptyBadge.setVisibility(View.GONE);
            LinearLayout.LayoutParams rebLp = new LinearLayout.LayoutParams(a.dp(32), a.dp(32));
            rebLp.rightMargin = a.dp(9);
            resumeCard.addView(resumeEmptyBadge, rebLp);

            LinearLayout rCol = a.vertical();
            resumeTitleView = a.text("继续观看", 12.8f, titleInk);
            resumeTitleView.setTypeface(null, Typeface.BOLD);
            resumeTitleView.setSingleLine(true);
            resumeTitleView.setIncludeFontPadding(false);
            resumeTitleView.setEllipsize(TextUtils.TruncateAt.END);
            rCol.addView(resumeTitleView);

            resumeSubView = a.text("播放影片后自动出现在这里", 10f, dark ? 0xD4FFDCE4 : 0xFF7B4A58);
            resumeSubView.setSingleLine(true);
            resumeSubView.setIncludeFontPadding(false);
            resumeSubView.setEllipsize(TextUtils.TruncateAt.END);
            resumeSubView.setPadding(0, a.dp(1.5f), 0, a.dp(3f));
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
            rCol.addView(track, new LinearLayout.LayoutParams(-1, a.dp(2.5f)));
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
                        bindResumeCardIfChanged(false);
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
            LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(a.dp(32), a.dp(32));
            sbLp.rightMargin = a.dp(9);
            sourceCard.addView(srcBadge, sbLp);

            LinearLayout sCol = a.vertical();
            sourceTitleView = a.text("切换片源", 12.8f, titleInk);
            sourceTitleView.setTypeface(null, Typeface.BOLD);
            sourceTitleView.setSingleLine(true);
            sourceTitleView.setIncludeFontPadding(false);
            sourceTitleView.setEllipsize(TextUtils.TruncateAt.END);
            sCol.addView(sourceTitleView);
            sourceSubView = a.text("轻点一键切换片源", 10f, dark ? 0xC4CDE9FE : 0xFF476282);
            sourceSubView.setSingleLine(true);
            sourceSubView.setIncludeFontPadding(false);
            sourceSubView.setEllipsize(TextUtils.TruncateAt.END);
            sourceSubView.setPadding(0, a.dp(2f), 0, 0);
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
            LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(a.dp(32), a.dp(32));
            cbLp.rightMargin = a.dp(9);
            cloudCard.addView(cldBadge, cbLp);

            LinearLayout cCol = a.vertical();
            cloudTitleView = a.text("云盘中心", 12.8f, titleInk);
            cloudTitleView.setTypeface(null, Typeface.BOLD);
            cloudTitleView.setSingleLine(true);
            cloudTitleView.setIncludeFontPadding(false);
            cloudTitleView.setEllipsize(TextUtils.TruncateAt.END);
            cCol.addView(cloudTitleView);
            cloudSubView = a.text("管理网盘 Cookie 与直链", 10f, dark ? 0xC4C9F6E5 : 0xFF3F6B5D);
            cloudSubView.setSingleLine(true);
            cloudSubView.setIncludeFontPadding(false);
            cloudSubView.setEllipsize(TextUtils.TruncateAt.END);
            cloudSubView.setPadding(0, a.dp(2f), 0, 0);
            cCol.addView(cloudSubView);
            cloudCard.addView(cCol, new LinearLayout.LayoutParams(0, -2, 1f));

            cloudStatusBadge =
                    createMicroBadge(
                            "网盘",
                            dark ? 0xFFD1FAE5 : 0xFF047857,
                            dark ? 0x2E34D399 : 0x24059669,
                            dark ? 0x586EE7B7 : 0x3C059669);
            LinearLayout.LayoutParams ccLp = new LinearLayout.LayoutParams(-2, -2);
            ccLp.leftMargin = a.dp(6);
            cloudCard.addView(cloudStatusBadge, ccLp);

            cardViews[SLOT_CLOUD] = cloudCard;
            cardTapActions[SLOT_CLOUD] = () -> a.ui.post(() -> AccountPanel.show(a));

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
            LinearLayout.LayoutParams fbLp = new LinearLayout.LayoutParams(a.dp(32), a.dp(32));
            fbLp.rightMargin = a.dp(9);
            favCard.addView(favBadge, fbLp);

            LinearLayout fCol = a.vertical();
            favTitleView = a.text("追剧收藏", 12.8f, titleInk);
            favTitleView.setTypeface(null, Typeface.BOLD);
            favTitleView.setSingleLine(true);
            favTitleView.setIncludeFontPadding(false);
            favTitleView.setEllipsize(TextUtils.TruncateAt.END);
            fCol.addView(favTitleView);
            favSubView = a.text("轻点管理想看影片与常追剧集", 10f, dark ? 0xD0FEF3C7 : 0xFF7A5620);
            favSubView.setSingleLine(true);
            favSubView.setIncludeFontPadding(false);
            favSubView.setEllipsize(TextUtils.TruncateAt.END);
            favSubView.setPadding(0, a.dp(2f), 0, 0);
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
                MobileRootShell.librarySubTab = 1;
                shell.switchTab(MobileRootShell.TAB_LIBRARY);
                a.toast(MobileLibraryPage.FAVORITE_GUIDE);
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
                FavoritesScreen.posterWhenVisible(a, f.poster, f.site, f.id, poster);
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
                            MobileRootShell.librarySubTab = 1;
                            shell.switchTab(MobileRootShell.TAB_LIBRARY);
                        });
                list.addView(moreBtn, new LinearLayout.LayoutParams(-1, -2));
            }
            handleRef[0] =
                    MobileBottomSheet.showCustom(a, "追剧收藏（" + favs.size() + " 部）", list, null);
        }

        private void bindResumeCardIfChanged(boolean notified) {
            long rev = WatchHistory.revision();
            if (needsResumeUpdate(lastBoundHistoryRev, rev, notified)) {
                lastBoundHistoryRev = rev;
                List<Cms.Site> sites = a.config != null ? a.config.sites : null;
                List<WatchHistory.Entry> history =
                        CrossSourceHistoryMerger.collapseForDisplay(
                                ViewingLibrary.continuing(a, a.watchHistory()),
                                sites,
                                CrossSourceHistoryMerger.isEnabled(a));
                cachedLatestHistory =
                        (history != null && !history.isEmpty()) ? history.get(0) : null;
                if (cachedLatestHistory == null) {
                    resumeArtWrap.setVisibility(View.GONE);
                    resumeEmptyBadge.setVisibility(View.VISIBLE);
                    resumeTitleView.setText("继续观看");
                    resumeSubView.setText("播放影片后自动出现在这里");
                    resumeProgressTrack.setVisibility(View.GONE);
                    if (!cachedResumePosterUrl.isEmpty()) a.poster("", resumePosterView);
                    cachedResumePosterUrl = "";
                } else {
                    resumeArtWrap.setVisibility(View.VISIBLE);
                    resumeEmptyBadge.setVisibility(View.GONE);
                    resumeProgressTrack.setVisibility(View.VISIBLE);
                    String posterUrl =
                            cachedLatestHistory.poster != null ? cachedLatestHistory.poster : "";
                    if (!posterUrl.equals(cachedResumePosterUrl)) {
                        cachedResumePosterUrl = posterUrl;
                        a.poster(posterUrl, resumePosterView);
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
        }

        static boolean needsResumeUpdate(
                long boundRevision, long currentRevision, boolean notified) {
            return notified || boundRevision != currentRevision;
        }

        private void bindLiveCardDataIfChanged() {
            bindResumeCardIfChanged(false);
            String siteKey =
                    shell.activeSite != null && shell.activeSite.key != null
                            ? shell.activeSite.key
                            : "";
            int totalSites = a.config != null && a.config.sites != null ? a.config.sites.size() : 0;
            NetdiskStore.KeyValueStore personal = NetdiskStore.personalStore(a);
            int drives = NetdiskStore.loggedInCount(personal);
            boolean ucTvReady = NetdiskStore.hasUcTvCredential(personal);
            boolean ucLoggedIn = NetdiskStore.isLoggedIn(personal, "uc");
            String favRaw = a.prefs != null ? a.prefs.getString(Prefs.FAVORITES, "[]") : "[]";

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

            if (drives != lastBoundDriveCount
                    || ucTvReady != lastBoundUcTvReady
                    || ucLoggedIn != lastBoundUcLoggedIn) {
                lastBoundDriveCount = drives;
                lastBoundUcTvReady = ucTvReady;
                lastBoundUcLoggedIn = ucLoggedIn;
                cloudTitleView.setText("云盘中心");
                cloudSubView.setText(
                        ucTvReady
                                ? (ucLoggedIn ? "普通 UC 和 TV 加速均已配置" : "TV 加速需先登录普通 UC")
                                : (drives > 0 ? "管理网盘 Cookie 与多端加速" : "登录夸克 / UC / 阿里云盘"));
                cloudStatusBadge.setText(
                        ucTvReady
                                ? (ucLoggedIn ? "已配置" : "待登录")
                                : (drives > 0 ? ("已登 " + drives) : "去登录"));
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
            bindResumeCardIfChanged(false);
            MobileTheme.Palette p = MobileTheme.of(a);
            boolean searchAct = activeTab == MobileRootShell.TAB_SEARCH;
            boolean settingsAct = activeTab == MobileRootShell.TAB_SETTINGS;
            float stroke = MobileTheme.hairlinePx(a);

            searchBtn.setBackground(
                    new SculptedActionDrawable(p.isDark, searchAct, p.accent, stroke));
            UiCompat.setElevation(searchBtn, a.dp(searchAct ? 4f : (p.isDark ? 1.5f : 2.5f)));
            searchIcon.setTint(searchAct ? p.accentOnFill : p.textPrimary);
            searchIcon.setFilled(searchAct);

            settingsBtn.setBackground(
                    new SculptedActionDrawable(p.isDark, settingsAct, p.accent, stroke));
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
            brandWordmarkView.setTranslationY(-a.dp(5.5f) * presence);
            float sc = lerp(1.06f, 0.94f, presence);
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

        static String buildCompactProgressText(WatchHistory.Entry e) {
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

        private static String formatClock(long ms) {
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

            StackedCardDeckView(MainActivity activity, int cardH) {
                super(activity);
                this.cardH = Math.max(1, cardH);
                this.touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
                this.peek1Y = activity.dp(5.5f);
                this.peek2Y = activity.dp(10.0f);
                setClipChildren(false);
                setClipToPadding(false);
                setClickable(true);

                FrameLayout.LayoutParams lp =
                        new FrameLayout.LayoutParams(-1, this.cardH, Gravity.TOP);
                lp.topMargin = activity.dp(4f);
                for (int i = 0; i < WIDGET_COUNT; i++) {
                    addView(cardViews[i], new FrameLayout.LayoutParams(lp));
                }
                layoutIdleStack(activeSlot);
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
                if (v.getVisibility() != vis) v.setVisibility(vis);
                v.setTranslationX(tx);
                v.setTranslationY(ty);
                v.setRotation(rotDeg);
                v.setScaleX(scale);
                v.setScaleY(scale);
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
                        applyCardPose(v, 0f, 0f, 0f, 1.0f, 1.0f, 5.5f, 8f, View.VISIBLE);
                    } else if (i == slot1) {
                        applyCardPose(v, 0f, peek1Y, 0f, 0.94f, 0.96f, 2.8f, 3f, View.VISIBLE);
                    } else if (i == slot2) {
                        applyCardPose(v, 0f, peek2Y, 0f, 0.88f, 0.85f, 1.2f, 1f, View.VISIBLE);
                    } else {
                        applyCardPose(v, 0f, peek2Y, 0f, 0.85f, 0f, 0f, 0f, View.INVISIBLE);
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
                int stepDelta = resolveOmniStepDelta(dragX, dragY);
                int incoming = stepWidgetSlot(front, stepDelta);
                int nextBack = stepWidgetSlot(incoming, 1);
                float cw = cardWidthPx();
                float dragFrac =
                        Math.min(
                                1f,
                                (float) Math.hypot(dragX / (cw * 0.42f), dragY / (cardH * 0.82f)));
                float rotDeg = Math.max(-10f, Math.min(10f, (dragX / cw) * 16f));

                for (int i = 0; i < WIDGET_COUNT; i++) {
                    if (i != front && i != incoming && i != nextBack) {
                        View v = cardViews[i];
                        if (v.getVisibility() != View.INVISIBLE) v.setVisibility(View.INVISIBLE);
                        v.setAlpha(0f);
                        setCardZ(v, 0f, 0f);
                    }
                }
                applyCardPose(
                        cardViews[nextBack],
                        0f,
                        lerp(peek2Y, peek1Y, dragFrac),
                        0f,
                        lerp(0.88f, 0.94f, dragFrac),
                        lerp(0.85f, 0.96f, dragFrac),
                        lerp(1.2f, 2.8f, dragFrac),
                        lerp(1f, 3f, dragFrac),
                        View.VISIBLE);
                applyCardPose(
                        cardViews[incoming],
                        0f,
                        lerp(peek1Y, 0f, dragFrac),
                        0f,
                        lerp(0.94f, 1.0f, dragFrac),
                        lerp(0.96f, 1.0f, dragFrac),
                        lerp(2.8f, 5.2f, dragFrac),
                        lerp(3f, 6f, dragFrac),
                        View.VISIBLE);
                applyCardPose(
                        cardViews[front],
                        dragX,
                        dragY,
                        rotDeg,
                        lerp(1.0f, 0.93f, dragFrac),
                        lerp(1.0f, 0.94f, dragFrac),
                        7f,
                        10f,
                        View.VISIBLE);
            }

            void animateProgrammaticSwitch(
                    int outgoingSlot, int incomingSlot, float dirX, float dirY) {
                launchTuckAnimation360(outgoingSlot, incomingSlot, 0f, 0f, dirX, dirY);
            }

            private void launchTuckAnimation360(
                    final int outgoingSlot,
                    final int incomingSlot,
                    final float startDx,
                    final float startDy,
                    final float dirX,
                    final float dirY) {
                stopAnim();
                if (MobileMotion.isReduced(a) || !UiCompat.isAttached(this)) {
                    layoutIdleStack(incomingSlot);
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
                            applyCardPose(
                                    cardViews[incomingSlot],
                                    0f,
                                    lerp(peek1Y, 0f, inT),
                                    0f,
                                    lerp(0.94f, 1.0f, inT),
                                    lerp(0.96f, 1.0f, inT),
                                    lerp(3.2f, 5.5f, inT),
                                    out.behindDeck ? 8f : 5f,
                                    View.VISIBLE);
                            applyCardPose(
                                    cardViews[nextBackSlot],
                                    0f,
                                    lerp(peek2Y, peek1Y, inT),
                                    0f,
                                    lerp(0.88f, 0.94f, inT),
                                    lerp(0.85f, 0.96f, inT),
                                    lerp(1.2f, 2.8f, inT),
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
                        int stepDelta = resolveOmniStepDelta(dx, dy);
                        int prev = activeSlot;
                        int next = stepWidgetSlot(prev, stepDelta);
                        activeSlot = next;
                        performTickHaptic();
                        launchTuckAnimation360(prev, next, relDx, relDy, dx, dy);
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
                recycleTracker();
                super.onDetachedFromWindow();
            }
        }
    }
}
