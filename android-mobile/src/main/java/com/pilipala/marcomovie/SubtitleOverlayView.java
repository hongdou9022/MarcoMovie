package com.pilipala.marcomovie;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LightingColorFilter;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;
import android.widget.FrameLayout;
import androidx.media3.common.text.Cue;
import androidx.media3.ui.CaptionStyleCompat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Wrapper around Media3 SubtitleView with full-screen interactive preview, continuous font size &
 * stroke/weight rendering, horizontal/vertical positioning, and center-axis guide lines (中轴线指引).
 */
final class SubtitleOverlayView extends FrameLayout {
    static final String[] STYLE_NAMES = {
        "纯白黑边 · 透明底",
        "暖黄黑边 · 透明底",
        "天青黑边 · 透明底",
        "翠绿黑边 · 透明底",
        "珊瑚粉边 · 透明底",
        "纯白字幕 · 毛玻璃黑底",
        "暖黄字幕 · 毛玻璃黑底",
        "纯白极简 · 柔和阴影"
    };
    static final String[] STYLE_LABELS = STYLE_NAMES;
    static final int[] STYLE_COLORS = {
        Color.WHITE,
        0xFFFFE066,
        0xFF8BE9FD,
        0xFF69F0AE,
        0xFFFF9EBB,
        Color.WHITE,
        0xFFFFE066,
        Color.WHITE
    };

    static String bgStyleLabel(int preset) {
        return styleName(preset);
    }

    private static final String PREVIEW_LINE_CN = "那晚的星光穿过银幕，落在了故事开始的地方";
    private static final String PREVIEW_LINE_EN = "The starlight fell where the story began.";

    final androidx.media3.ui.SubtitleView delegate;
    private List<Cue> currentCues = Collections.emptyList();
    private List<Cue> liveOverrideCues;
    private List<Cue> activeBitmapCues = Collections.emptyList();
    private boolean previewActive;
    private boolean previewTextSuppressed;
    private boolean showAxisGuides;
    private int currentStylePreset = 0;
    private int currentWeight = 50;
    private int currentSize = 45;
    private int currentBottomDp = 24;
    private int currentOffsetX = 0;
    private int videoViewportLeft;
    private int videoViewportTop;
    private int videoViewportWidth;
    private int videoViewportHeight;

    private final Paint axisPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint boxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF tempRect = new RectF();
    private final RectF pillRect = new RectF();
    private final RectF bitmapDstRect = new RectF();
    private final RectF bitmapBgRect = new RectF();
    private final float[] bitmapRectBuf = new float[4];
    private int cachedTintPreset = -1;
    private LightingColorFilter cachedTintFilter;

    SubtitleOverlayView(Context context) {
        super(context);
        setWillNotDraw(true);
        delegate = new androidx.media3.ui.SubtitleView(context);
        delegate.setApplyEmbeddedStyles(false);
        delegate.setApplyEmbeddedFontSizes(false);
        delegate.setVisibility(View.GONE);
        addView(delegate, new FrameLayout.LayoutParams(-1, -1));
        float density = context.getResources().getDisplayMetrics().density;
        axisPaint.setStyle(Paint.Style.STROKE);
        axisPaint.setPathEffect(new DashPathEffect(new float[] {6f * density, 5f * density}, 0f));
        applyStylePreset(0, 50);
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }

    static String styleName(int preset) {
        int idx = Prefs.clampSubtitleStyle(preset);
        return STYLE_NAMES[idx];
    }

    void setFractionalTextSize(float fractionOfHeight) {
        delegate.setApplyEmbeddedFontSizes(false);
        delegate.setFractionalTextSize(fractionOfHeight);
        this.currentSize = Prefs.clampSubtitleSize(Math.round(fractionOfHeight * 1000f));
        invalidate();
    }

    void setSubtitleSizeValue(int size) {
        this.currentSize = Prefs.clampSubtitleSize(size);
        delegate.setApplyEmbeddedFontSizes(false);
        delegate.setFractionalTextSize(this.currentSize / 1000f);
        invalidate();
    }

    void setBottomPaddingFraction(float fractionOfHeight) {
        delegate.setBottomPaddingFraction(fractionOfHeight);
        this.currentBottomDp =
                Prefs.clampSubtitleBottom(Math.round((fractionOfHeight - 0.02f) * 650f));
        invalidate();
    }

    void setSubtitleBottomDp(int bottomDp) {
        this.currentBottomDp = Prefs.clampSubtitleBottom(bottomDp);
        delegate.setBottomPaddingFraction(0.02f + (this.currentBottomDp / 650f));
        invalidate();
    }

    void setSubtitleWeight(int weight) {
        this.currentWeight = Prefs.clampSubtitleWeight(weight);
        applyStylePreset(this.currentStylePreset, this.currentWeight);
        invalidate();
    }

    void setHorizontalOffsetPercent(int offsetPercent) {
        this.currentOffsetX = Prefs.clampSubtitleOffsetX(offsetPercent);
        updateDelegateTranslationX(getWidth());
        invalidate();
    }

    int getHorizontalOffsetPercent() {
        return currentOffsetX;
    }

    int getSubtitleBottomDp() {
        return currentBottomDp;
    }

    int getSubtitleSizeValue() {
        return currentSize;
    }

    int getSubtitleWeight() {
        return currentWeight;
    }

    int getStylePreset() {
        return currentStylePreset;
    }

    private void updateWillNotDraw() {
        setWillNotDraw(!previewActive && !showAxisGuides && activeBitmapCues.isEmpty());
    }

    boolean hasActiveBitmapCues() {
        return !activeBitmapCues.isEmpty();
    }

    void setVideoViewport(int left, int top, int width, int height) {
        if (videoViewportLeft == left
                && videoViewportTop == top
                && videoViewportWidth == width
                && videoViewportHeight == height) {
            return;
        }
        videoViewportLeft = left;
        videoViewportTop = top;
        videoViewportWidth = width;
        videoViewportHeight = height;
        if (!activeBitmapCues.isEmpty()) invalidate();
    }

    void setDelegateBottomMarginPx(int bottomPx) {
        if (delegate == null) return;
        if (delegate.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) delegate.getLayoutParams();
            int safePx = Math.max(0, bottomPx);
            if (lp.bottomMargin != safePx) {
                lp.bottomMargin = safePx;
                delegate.setLayoutParams(lp);
            }
        }
    }

    void setPreviewTextSuppressed(boolean suppressed) {
        if (this.previewTextSuppressed != suppressed) {
            this.previewTextSuppressed = suppressed;
            invalidate();
        }
    }

    /**
     * Pure-JVM PGS / bitmap subtitle layout transform: maps cue fractions into the real video
     * viewport (preventing pillarbox/portrait stretching), applies user size scaling, bottom-dialogue
     * vertical shift (preserving top-half lyrics/signs), horizontal offset, and uniform
     * aspect-preserving screen-bounds clamping so Blu-ray ISO bitmap subtitles honor all adjuster
     * controls on Media3.
     */
    static float[] computeBitmapCueRect(
            float posFrac,
            int posAnchor,
            float lineFrac,
            int lineAnchor,
            float sizeFrac,
            float heightFrac,
            int bitmapW,
            int bitmapH,
            int viewW,
            int viewH,
            int subtitleSize,
            int bottomDp,
            int offsetXPercent,
            float density) {
        float[] out = new float[4];
        computeBitmapCueRect(
                posFrac,
                posAnchor,
                lineFrac,
                lineAnchor,
                sizeFrac,
                heightFrac,
                bitmapW,
                bitmapH,
                viewW,
                viewH,
                0,
                0,
                viewW,
                viewH,
                subtitleSize,
                bottomDp,
                offsetXPercent,
                density,
                out);
        return out;
    }

    static float[] computeBitmapCueRect(
            float posFrac,
            int posAnchor,
            float lineFrac,
            int lineAnchor,
            float sizeFrac,
            float heightFrac,
            int bitmapW,
            int bitmapH,
            int viewW,
            int viewH,
            int vpLeft,
            int vpTop,
            int vpW,
            int vpH,
            int subtitleSize,
            int bottomDp,
            int offsetXPercent,
            float density,
            float[] outRect) {
        float[] dst = (outRect != null && outRect.length >= 4) ? outRect : new float[4];
        float vw = Math.max(1f, viewW);
        float vh = Math.max(1f, viewH);
        float refLeft = (vpW > 0 && vpH > 0) ? vpLeft : 0f;
        float refTop = (vpW > 0 && vpH > 0) ? vpTop : 0f;
        float refW = (vpW > 0 && vpH > 0) ? vpW : vw;
        float refH = (vpW > 0 && vpH > 0) ? vpH : vh;
        float d = density > 0f ? density : 1f;
        float safeBw = Math.max(1f, bitmapW);
        float safeBh = Math.max(1f, bitmapH);

        float origW =
                (sizeFrac > 0f && sizeFrac <= 2f)
                        ? (sizeFrac * refW)
                        : Math.min(refW * 0.85f, safeBw);
        float origH =
                (heightFrac > 0f && heightFrac <= 2f)
                        ? (heightFrac * refH)
                        : (origW * (safeBh / safeBw));

        float safePos = (posFrac >= 0f && posFrac <= 1.5f) ? posFrac : 0.5f;
        float origLeft = refLeft + safePos * refW;
        if (posAnchor == Cue.ANCHOR_TYPE_MIDDLE) {
            origLeft -= origW * 0.5f;
        } else if (posAnchor == Cue.ANCHOR_TYPE_END) {
            origLeft -= origW;
        }

        float safeLine = (lineFrac >= 0f && lineFrac <= 1.5f) ? lineFrac : 0.85f;
        float origTop = refTop + safeLine * refH;
        if (lineAnchor == Cue.ANCHOR_TYPE_MIDDLE) {
            origTop -= origH * 0.5f;
        } else if (lineAnchor == Cue.ANCHOR_TYPE_END) {
            origTop -= origH;
        }

        float scale =
                Math.max(
                        0.55f,
                        Math.min(1.60f, Prefs.clampSubtitleSize(subtitleSize) / 45f));
        float pad = 4f * d;
        float maxW = Math.max(1f, Math.min(vw * 0.96f, vw - pad * 2f));
        float maxH = Math.max(1f, Math.min(vh * 0.90f, vh - pad * 2f));
        float rawW = origW * scale;
        float rawH = origH * scale;
        float uniformClamp = Math.min(1f, Math.min(maxW / Math.max(1f, rawW), maxH / Math.max(1f, rawH)));
        float scaledW = rawW * uniformClamp;
        float scaledH = rawH * uniformClamp;

        float maxShiftX = Math.max(80f * d, refW * 0.30f);
        float shiftX = (Prefs.clampSubtitleOffsetX(offsetXPercent) / 100f) * maxShiftX;
        float origCx = origLeft + origW * 0.5f;
        float newLeft = origCx - scaledW * 0.5f + shiftX;

        float origCy = origTop + origH * 0.5f;
        boolean bottomHalf = (origCy - refTop) >= refH * 0.45f;
        float newTop;
        if (bottomHalf) {
            float deltaY = -(Prefs.clampSubtitleBottom(bottomDp) - 24) * d * 1.45f;
            float newBottom = (origTop + origH) + deltaY;
            newTop = newBottom - scaledH;
        } else {
            newTop = origTop;
        }

        newLeft = Math.max(pad, Math.min(vw - pad - scaledW, newLeft));
        newTop = Math.max(pad, Math.min(vh - pad - scaledH, newTop));
        dst[0] = newLeft;
        dst[1] = newTop;
        dst[2] = newLeft + scaledW;
        dst[3] = newTop + scaledH;
        return dst;
    }

    void setShowAxisGuides(boolean show) {
        if (this.showAxisGuides != show) {
            this.showAxisGuides = show;
            updateWillNotDraw();
            invalidate();
        }
    }

    private void updateDelegateTranslationX(int width) {
        if (delegate == null) return;
        float maxShift = Math.max(dp(80), width * 0.30f);
        delegate.setTranslationX((currentOffsetX / 100f) * maxShift);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        updateDelegateTranslationX(w);
    }

    void setUserDefaultStyle() {
        applyStylePreset(0, 50);
    }

    void applyStylePreset(int preset) {
        applyStylePreset(preset, currentWeight);
    }

    void applyStylePreset(int preset, int weight) {
        int idx = Prefs.clampSubtitleStyle(preset);
        int w = Prefs.clampSubtitleWeight(weight);
        this.currentStylePreset = idx;
        this.currentWeight = w;
        delegate.setApplyEmbeddedStyles(false);

        Typeface tf;
        if (w < 25) {
            tf = Typeface.create("sans-serif-light", Typeface.NORMAL);
        } else if (w < 48) {
            tf = Typeface.create("sans-serif", Typeface.NORMAL);
        } else if (w < 75) {
            tf = Typeface.create("sans-serif-medium", Typeface.BOLD);
        } else {
            tf = Typeface.create("sans-serif-black", Typeface.BOLD);
        }

        int fg = STYLE_COLORS[idx];
        int bg = (idx == 5 || idx == 6) ? 0x88000000 : Color.TRANSPARENT;
        int edgeType =
                idx == 7
                        ? CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW
                        : CaptionStyleCompat.EDGE_TYPE_OUTLINE;
        int edgeColor = w < 30 ? 0xCC000000 : 0xF2000000;

        CaptionStyleCompat style =
                new CaptionStyleCompat(fg, bg, Color.TRANSPARENT, edgeType, edgeColor, tf);
        delegate.setStyle(style);
        invalidate();
    }

    void setPreviewActive(boolean active) {
        this.previewActive = active;
        this.showAxisGuides = active;
        updateWillNotDraw();
        refreshCues();
        invalidate();
    }

    boolean isPreviewActive() {
        return previewActive;
    }

    @Override
    public void setPadding(int left, int top, int right, int bottom) {
        if (delegate != null) {
            delegate.setPadding(left, top, right, bottom);
        } else {
            super.setPadding(left, top, right, bottom);
        }
    }

    void setCues(List<Cue> cues) {
        this.currentCues = cues != null ? cues : Collections.emptyList();
        refreshCues();
    }

    /**
     * Renders live progressive AI bilingual subtitles directly on the overlay without calling
     * {@code exo.prepare()} repeatedly mid-playback. Pass {@code null} to clear the override and
     * resume native player cue rendering.
     */
    void setLiveOverrideText(String text) {
        if (text == null) {
            this.liveOverrideCues = null;
        } else if (text.trim().isEmpty()) {
            this.liveOverrideCues = Collections.emptyList();
        } else {
            this.liveOverrideCues =
                    Collections.singletonList(new Cue.Builder().setText(text).build());
        }
        refreshCues();
    }

    private void refreshCues() {
        if (delegate == null) return;
        if (previewActive) {
            activeBitmapCues = Collections.emptyList();
            delegate.setVisibility(View.INVISIBLE);
            updateWillNotDraw();
            invalidate();
            return;
        }
        List<Cue> effective = liveOverrideCues != null ? liveOverrideCues : currentCues;
        List<Cue> bitmapCues = null;
        List<Cue> textCues = null;
        for (int i = 0; i < effective.size(); i++) {
            Cue cue = effective.get(i);
            if (cue == null) continue;
            if (cue.bitmap != null) {
                if (bitmapCues == null) bitmapCues = new ArrayList<>();
                bitmapCues.add(cue);
            } else {
                if (textCues == null) textCues = new ArrayList<>();
                textCues.add(cue);
            }
        }
        activeBitmapCues = bitmapCues != null ? bitmapCues : Collections.emptyList();
        if (textCues != null && !textCues.isEmpty()) {
            delegate.setVisibility(View.VISIBLE);
            delegate.setCues(textCues);
        } else {
            delegate.setCues(Collections.emptyList());
            delegate.setVisibility(View.GONE);
        }
        updateWillNotDraw();
        invalidate();
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        // Render Blu-ray PGS / bitmap cues directly so size scaling, vertical/horizontal offset,
        // tint presets, and frosted backdrop work seamlessly on Media3.
        if (!previewActive && !activeBitmapCues.isEmpty()) {
            float density = getResources().getDisplayMetrics().density;
            int clampedPreset = Prefs.clampSubtitleStyle(currentStylePreset);
            boolean applyTint =
                    clampedPreset == 1
                            || clampedPreset == 2
                            || clampedPreset == 3
                            || clampedPreset == 4
                            || clampedPreset == 6;
            boolean drawBackdrop = clampedPreset == 5 || clampedPreset == 6;
            if (applyTint) {
                if (cachedTintPreset != clampedPreset || cachedTintFilter == null) {
                    cachedTintPreset = clampedPreset;
                    cachedTintFilter = new LightingColorFilter(STYLE_COLORS[clampedPreset], 0);
                }
                bitmapPaint.setColorFilter(cachedTintFilter);
            } else {
                bitmapPaint.setColorFilter(null);
            }
            int relVpLeft = videoViewportWidth > 0 ? (videoViewportLeft - getLeft()) : 0;
            int relVpTop = videoViewportHeight > 0 ? (videoViewportTop - getTop()) : 0;
            int relVpW = videoViewportWidth > 0 ? videoViewportWidth : w;
            int relVpH = videoViewportHeight > 0 ? videoViewportHeight : h;
            for (int i = 0; i < activeBitmapCues.size(); i++) {
                Cue cue = activeBitmapCues.get(i);
                Bitmap bmp = cue != null ? cue.bitmap : null;
                if (bmp == null || bmp.isRecycled()) continue;
                float pos = cue.position == Cue.DIMEN_UNSET ? 0.5f : cue.position;
                int posAnchor =
                        cue.positionAnchor == Cue.TYPE_UNSET
                                ? Cue.ANCHOR_TYPE_MIDDLE
                                : cue.positionAnchor;
                float line =
                        (cue.line == Cue.DIMEN_UNSET || cue.lineType != Cue.LINE_TYPE_FRACTION)
                                ? 0.85f
                                : cue.line;
                int lineAnchor =
                        cue.lineAnchor == Cue.TYPE_UNSET
                                ? Cue.ANCHOR_TYPE_START
                                : cue.lineAnchor;
                float sizeFrac = cue.size == Cue.DIMEN_UNSET ? -1f : cue.size;
                float heightFrac = cue.bitmapHeight == Cue.DIMEN_UNSET ? -1f : cue.bitmapHeight;
                computeBitmapCueRect(
                        pos,
                        posAnchor,
                        line,
                        lineAnchor,
                        sizeFrac,
                        heightFrac,
                        bmp.getWidth(),
                        bmp.getHeight(),
                        w,
                        h,
                        relVpLeft,
                        relVpTop,
                        relVpW,
                        relVpH,
                        currentSize,
                        currentBottomDp,
                        currentOffsetX,
                        density,
                        bitmapRectBuf);
                bitmapDstRect.set(
                        bitmapRectBuf[0], bitmapRectBuf[1], bitmapRectBuf[2], bitmapRectBuf[3]);
                if (drawBackdrop) {
                    float pad = dp(6);
                    bitmapBgRect.set(
                            Math.max(0f, bitmapDstRect.left - pad),
                            Math.max(0f, bitmapDstRect.top - pad),
                            Math.min(w, bitmapDstRect.right + pad),
                            Math.min(h, bitmapDstRect.bottom + pad));
                    boxPaint.setStyle(Paint.Style.FILL);
                    boxPaint.setColor(0x88000000);
                    canvas.drawRoundRect(bitmapBgRect, dp(8), dp(8), boxPaint);
                }
                canvas.drawBitmap(bmp, null, bitmapDstRect, bitmapPaint);
            }
        }

        if (!previewActive && !showAxisGuides) return;

        float centerX = w / 2f;
        float centerY = h / 2f;
        float maxShiftX = Math.max(dp(80), w * 0.30f);
        float subCenterX = centerX + (currentOffsetX / 100f) * maxShiftX;

        // Map bottomDp (0..180) to vertical position from bottom
        float bottomMarginPx = dp(24) + (currentBottomDp / 180f) * Math.max(dp(160), h * 0.56f);
        float baseTextPx = Math.max(dp(15), Math.min(dp(44), h * (currentSize / 1000f) * 0.88f));
        float subTextPx = baseTextPx * 0.72f;
        float lineGap = dp(5);
        float blockHeight = baseTextPx + subTextPx + lineGap + dp(16);
        float subCenterY =
                Math.max(
                        blockHeight * 0.6f + dp(20),
                        Math.min(h - blockHeight * 0.6f - dp(12), h - bottomMarginPx));

        boolean alignedX = Math.abs(currentOffsetX) <= 2;
        boolean alignedDefaultY = Math.abs(currentBottomDp - 24) <= 2;
        boolean alignedCenterY = Math.abs(subCenterY - centerY) <= dp(10);

        // 1. Draw Center-Axis Guide Lines (中轴线指引)
        if (showAxisGuides) {
            // Vertical screen center axis line (X = 50%)
            axisPaint.setStrokeWidth(alignedX ? dp(1.8f) : dp(1.1f));
            axisPaint.setColor(alignedX ? 0xDD34D399 : 0x58FFFFFF);
            canvas.drawLine(centerX, dp(16), centerX, h - dp(16), axisPaint);

            // Horizontal screen center axis line (Y = 50%)
            axisPaint.setStrokeWidth(alignedCenterY ? dp(1.6f) : dp(1.0f));
            axisPaint.setColor(alignedCenterY ? 0xDD34D399 : 0x38FFFFFF);
            canvas.drawLine(dp(24), centerY, w - dp(24), centerY, axisPaint);

            // Subtitle baseline horizontal guide
            axisPaint.setStrokeWidth(alignedDefaultY ? dp(1.6f) : dp(1.0f));
            axisPaint.setColor(alignedDefaultY ? 0xDD5AC8FA : 0x525AC8FA);
            canvas.drawLine(dp(36), subCenterY, w - dp(36), subCenterY, axisPaint);

            // Center crosshair reticle
            boxPaint.setStyle(Paint.Style.STROKE);
            boxPaint.setStrokeWidth(dp(1.2f));
            boxPaint.setColor(alignedX ? 0xEE34D399 : 0x66FFFFFF);
            canvas.drawCircle(centerX, subCenterY, dp(5), boxPaint);
        }

        // 2. Render live preview subtitle (suppressed when live Blu-ray PGS bitmap is visible)
        if (!previewTextSuppressed) {
            Typeface tf;
            if (currentWeight < 25) {
                tf = Typeface.create("sans-serif-light", Typeface.NORMAL);
            } else if (currentWeight < 48) {
                tf = Typeface.create("sans-serif", Typeface.NORMAL);
            } else if (currentWeight < 75) {
                tf = Typeface.create("sans-serif-medium", Typeface.BOLD);
            } else {
                tf = Typeface.create("sans-serif-black", Typeface.BOLD);
            }

            boolean fakeBold = currentWeight >= 68;
            float strokeWidthPx = dp(0.7f + (currentWeight / 100f) * 4.8f);

            fillPaint.setTypeface(tf);
            fillPaint.setFakeBoldText(fakeBold);
            fillPaint.setTextAlign(Paint.Align.CENTER);
            fillPaint.setColor(STYLE_COLORS[currentStylePreset]);
            if (currentStylePreset == 7) {
                fillPaint.setShadowLayer(dp(5), 0, dp(2), 0xDD000000);
            } else {
                fillPaint.clearShadowLayer();
            }

            strokePaint.setTypeface(tf);
            strokePaint.setFakeBoldText(fakeBold);
            strokePaint.setTextAlign(Paint.Align.CENTER);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeJoin(Paint.Join.ROUND);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            strokePaint.setStrokeWidth(strokeWidthPx);
            strokePaint.setColor(0xF0000000);

            fillPaint.setTextSize(baseTextPx);
            float w1 = fillPaint.measureText(PREVIEW_LINE_CN);
            fillPaint.setTextSize(subTextPx);
            float w2 = fillPaint.measureText(PREVIEW_LINE_EN);
            float boxW = Math.min(w - dp(32), Math.max(w1, w2) + dp(28));
            float boxH = blockHeight;

            tempRect.set(
                    subCenterX - boxW / 2f,
                    subCenterY - boxH / 2f,
                    subCenterX + boxW / 2f,
                    subCenterY + boxH / 2f);

            // Background box for translucent-backdrop presets (5 & 6)
            if (currentStylePreset == 5 || currentStylePreset == 6) {
                boxPaint.setStyle(Paint.Style.FILL);
                boxPaint.setColor(0x88000000);
                canvas.drawRoundRect(tempRect, dp(10), dp(10), boxPaint);
            }

            // Interactive bounding frame during adjustment
            if (showAxisGuides) {
                boxPaint.setStyle(Paint.Style.STROKE);
                boxPaint.setStrokeWidth(dp(1.2f));
                boxPaint.setColor(alignedX ? 0xAA34D399 : 0x665AC8FA);
                canvas.drawRoundRect(tempRect, dp(10), dp(10), boxPaint);
            }

            float line1Y = subCenterY - dp(3);
            float line2Y = line1Y + subTextPx + lineGap;

            // Draw Line 1 (CN)
            if (currentStylePreset != 7) {
                strokePaint.setTextSize(baseTextPx);
                canvas.drawText(PREVIEW_LINE_CN, subCenterX, line1Y, strokePaint);
            }
            fillPaint.setTextSize(baseTextPx);
            canvas.drawText(PREVIEW_LINE_CN, subCenterX, line1Y, fillPaint);

            // Draw Line 2 (EN)
            if (currentStylePreset != 7) {
                strokePaint.setTextSize(subTextPx);
                strokePaint.setStrokeWidth(strokeWidthPx * 0.82f);
                canvas.drawText(PREVIEW_LINE_EN, subCenterX, line2Y, strokePaint);
            }
            fillPaint.setTextSize(subTextPx);
            canvas.drawText(PREVIEW_LINE_EN, subCenterX, line2Y, fillPaint);
        } else {
            tempRect.set(subCenterX - dp(40), subCenterY - dp(16), subCenterX + dp(40), subCenterY + dp(16));
        }

        // 3. Draw small alignment pill badge right above the subtitle bounding box
        if (showAxisGuides) {
            String alignText =
                    (alignedX
                                    ? "中轴线已对齐 ✓"
                                    : ("水平偏移 " + (currentOffsetX > 0 ? "+" : "") + currentOffsetX))
                            + "  ·  高度 "
                            + currentBottomDp
                            + "dp  ·  字号 "
                            + currentSize
                            + "  ·  粗细 "
                            + currentWeight;
            badgePaint.setTextSize(dp(11.5f));
            badgePaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            badgePaint.setTextAlign(Paint.Align.CENTER);
            float bw = badgePaint.measureText(alignText) + dp(20);
            float bh = dp(24);
            float by = Math.max(dp(12), tempRect.top - bh - dp(8));
            pillRect.set(subCenterX - bw / 2f, by, subCenterX + bw / 2f, by + bh);
            boxPaint.setStyle(Paint.Style.FILL);
            boxPaint.setColor(0xD8121A17);
            canvas.drawRoundRect(pillRect, dp(12), dp(12), boxPaint);
            boxPaint.setStyle(Paint.Style.STROKE);
            boxPaint.setStrokeWidth(dp(1f));
            boxPaint.setColor(alignedX ? 0xAA34D399 : 0x55FFFFFF);
            canvas.drawRoundRect(pillRect, dp(12), dp(12), boxPaint);
            badgePaint.setColor(alignedX ? 0xFF34D399 : 0xFFE5E7EB);
            canvas.drawText(alignText, subCenterX, by + bh * 0.68f, badgePaint);
        }
    }
}
