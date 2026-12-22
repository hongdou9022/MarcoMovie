// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.View;

/**
 * Pure Natural Liquid Glass (G1) surface and optical progress visuals for the TV Live playback HUD.
 *
 * <p>Combines a clear translucent crystal shell, curved top water-meniscus sheen, soft bottom
 * caustic reflection, subtle prismatic inner ring, and dual-pole Fresnel specular rim. When an
 * optional live refracted video strip is supplied (via bounded async frame capture on supported SDR
 * outputs), it composites smoothly underneath the glass optics with real blur, convex lens edge
 * bending, subtle RGB chromatic dispersion, and contrast-adaptive veil tinting.
 */
final class TvLiveLiquidGlass extends Drawable {
    private static final int MAX_RENDER_PIXELS = 16384;

    private final float cornerRadiusPx;
    private final float density;
    private final boolean reducedTransparency;
    private final boolean compactPill;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bloomPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint causticPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chromaPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF outerRect = new RectF();
    private final RectF innerRect = new RectF();
    private final RectF srcRect = new RectF();
    private final Matrix shaderMatrix = new Matrix();

    private Bitmap refractedBitmap;
    private BitmapShader refractedShader;
    private int cachedW = -1;
    private int cachedH = -1;
    private int alphaValue = 255;

    TvLiveLiquidGlass(
            MainActivity a,
            float cornerRadiusPx,
            boolean reducedTransparency,
            boolean compactPill) {
        this.cornerRadiusPx = Math.max(0f, cornerRadiusPx);
        this.density = a != null ? Math.max(1f, a.getResources().getDisplayMetrics().density) : 2f;
        this.reducedTransparency = reducedTransparency;
        this.compactPill = compactPill;

        fillPaint.setStyle(Paint.Style.FILL);
        sheenPaint.setStyle(Paint.Style.FILL);
        bloomPaint.setStyle(Paint.Style.FILL);
        causticPaint.setStyle(Paint.Style.FILL);

        chromaPaint.setStyle(Paint.Style.STROKE);
        chromaPaint.setStrokeWidth(Math.max(1.2f, density * 1.4f));

        rimPaint.setStyle(Paint.Style.STROKE);
        rimPaint.setStrokeWidth(Math.max(1.1f, density * 1.15f));
    }

    void setRefractedBitmap(Bitmap next) {
        if (refractedBitmap == next) return;
        Bitmap prev = refractedBitmap;
        refractedBitmap = next;
        if (next != null && !next.isRecycled()) {
            refractedShader = new BitmapShader(next, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        } else {
            refractedShader = null;
        }
        if (prev != null && prev != next && !prev.isRecycled()) {
            prev.recycle();
        }
        invalidateSelf();
    }

    void clearRefractedBitmap() {
        setRefractedBitmap(null);
    }

    boolean hasRefractedBitmap() {
        return refractedBitmap != null && !refractedBitmap.isRecycled() && refractedShader != null;
    }

    private void rebuildShaders(int w, int h) {
        if (w == cachedW && h == cachedH) return;
        cachedW = w;
        cachedH = h;
        float fw = w;
        float fh = h;

        if (reducedTransparency) {
            fillPaint.setShader(
                    new LinearGradient(
                            0f,
                            0f,
                            0f,
                            fh,
                            new int[] {0xf0181c24, 0xf4101319},
                            null,
                            Shader.TileMode.CLAMP));
            rimPaint.setShader(
                    new LinearGradient(
                            0f,
                            0f,
                            0f,
                            fh,
                            new int[] {0x66ffffff, 0x26ffffff},
                            null,
                            Shader.TileMode.CLAMP));
            sheenPaint.setShader(null);
            bloomPaint.setShader(null);
            causticPaint.setShader(null);
            chromaPaint.setShader(null);
            return;
        }

        // Layer 1 (optical smoked crystal membrane):
        // Rich ~66-80% neutral obsidian crystal veil — preserves ~20-34% live video translucency
        // and crisp Liquid Glass curvature while delivering ~9:1 text contrast over bright TV scenes.
        int[] crystalStops =
                compactPill
                        ? new int[] {0xb00e1118, 0xbe090c12, 0xc806080c}
                        : new int[] {0xa80e1118, 0xb60a0d13, 0xc207090e, 0xcc05070b};
        float[] crystalPos =
                compactPill
                        ? new float[] {0f, 0.45f, 1f}
                        : new float[] {0f, 0.35f, 0.72f, 1f};
        fillPaint.setShader(
                new LinearGradient(0f, 0f, 0f, fh, crystalStops, crystalPos, Shader.TileMode.CLAMP));

        // Layer 2: Crisp curved top water-meniscus reflection
        sheenPaint.setShader(
                new LinearGradient(
                        0f,
                        0f,
                        0f,
                        fh,
                        new int[] {0x2effffff, 0x0cffffff, 0x00ffffff},
                        new float[] {0f, 0.24f, 0.50f},
                        Shader.TileMode.CLAMP));

        // Layer 3: Soft upper-left optical glass lens bloom
        bloomPaint.setShader(
                new RadialGradient(
                        fw * 0.20f,
                        0f,
                        Math.max(1f, Math.max(fw * 0.36f, fh * 1.4f)),
                        new int[] {0x1effffff, 0x06ffffff, 0x00ffffff},
                        new float[] {0f, 0.50f, 1f},
                        Shader.TileMode.CLAMP));

        // Layer 4: Delicate bottom internal caustic bounce
        causticPaint.setShader(
                new LinearGradient(
                        0f,
                        fh,
                        0f,
                        fh * 0.66f,
                        new int[] {0x1effffff, 0x05ffffff, 0x00ffffff},
                        new float[] {0f, 0.48f, 1f},
                        Shader.TileMode.CLAMP));

        // Layer 5: Whisper-thin prismatic chromatic dispersion inner ring
        chromaPaint.setShader(
                new LinearGradient(
                        0f,
                        fh,
                        fw,
                        0f,
                        new int[] {0x28bae6fd, 0x00ffffff, 0x22fef3c7},
                        new float[] {0f, 0.50f, 1f},
                        Shader.TileMode.CLAMP));

        // Layer 6: Dual-pole Fresnel specular glass rim (strong top-left & lower-right bounce)
        rimPaint.setShader(
                new LinearGradient(
                        fw * 0.08f,
                        0f,
                        fw * 0.92f,
                        fh,
                        new int[] {0xd6ffffff, 0x38ffffff, 0x24ffffff, 0x96ffffff},
                        new float[] {0f, 0.34f, 0.68f, 1f},
                        Shader.TileMode.CLAMP));
    }

    @Override
    public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        int w = bounds.width();
        int h = bounds.height();
        if (w <= 0 || h <= 0 || alphaValue <= 0) return;

        rebuildShaders(w, h);

        outerRect.set(bounds);
        float radius =
                cornerRadiusPx <= 0f
                        ? Math.min(w, h) * 0.5f
                        : Math.min(cornerRadiusPx, Math.min(w, h) * 0.5f);

        if (reducedTransparency) {
            fillPaint.setAlpha(alphaValue);
            canvas.drawRoundRect(outerRect, radius, radius, fillPaint);
            float halfStroke = rimPaint.getStrokeWidth() * 0.5f;
            innerRect.set(outerRect);
            innerRect.inset(halfStroke, halfStroke);
            rimPaint.setAlpha(alphaValue);
            canvas.drawRoundRect(
                    innerRect,
                    Math.max(0f, radius - halfStroke),
                    Math.max(0f, radius - halfStroke),
                    rimPaint);
            return;
        }

        boolean liveRefract = hasRefractedBitmap();
        if (liveRefract) {
            srcRect.set(0f, 0f, refractedBitmap.getWidth(), refractedBitmap.getHeight());
            shaderMatrix.setRectToRect(srcRect, outerRect, Matrix.ScaleToFit.FILL);
            refractedShader.setLocalMatrix(shaderMatrix);
            Shader saved = fillPaint.getShader();
            fillPaint.setShader(refractedShader);
            fillPaint.setAlpha((int) Math.round(alphaValue * 0.92f));
            canvas.drawRoundRect(outerRect, radius, radius, fillPaint);
            fillPaint.setShader(saved);
            // Delicate top crystal veil so text stays luminous over bright moving frames
            fillPaint.setAlpha((int) Math.round(alphaValue * 0.36f));
            canvas.drawRoundRect(outerRect, radius, radius, fillPaint);
        } else {
            fillPaint.setAlpha(alphaValue);
            canvas.drawRoundRect(outerRect, radius, radius, fillPaint);
        }

        // Optical glass internal reflections
        sheenPaint.setAlpha(alphaValue);
        canvas.drawRoundRect(outerRect, radius, radius, sheenPaint);

        bloomPaint.setAlpha(alphaValue);
        canvas.drawRoundRect(outerRect, radius, radius, bloomPaint);

        causticPaint.setAlpha(alphaValue);
        canvas.drawRoundRect(outerRect, radius, radius, causticPaint);

        // Inner prismatic dispersion hairline
        float chromaInset = Math.max(1.5f, density * 1.9f);
        innerRect.set(outerRect);
        innerRect.inset(chromaInset, chromaInset);
        chromaPaint.setAlpha(alphaValue);
        canvas.drawRoundRect(
                innerRect,
                Math.max(0f, radius - chromaInset),
                Math.max(0f, radius - chromaInset),
                chromaPaint);

        // Outer razor-sharp Fresnel specular rim
        float rimInset = rimPaint.getStrokeWidth() * 0.5f;
        innerRect.set(outerRect);
        innerRect.inset(rimInset, rimInset);
        rimPaint.setAlpha(alphaValue);
        canvas.drawRoundRect(
                innerRect,
                Math.max(0f, radius - rimInset),
                Math.max(0f, radius - rimInset),
                rimPaint);
    }

    @Override
    public void setAlpha(int alpha) {
        int clamped = Math.max(0, Math.min(255, alpha));
        if (alphaValue != clamped) {
            alphaValue = clamped;
            invalidateSelf();
        }
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        fillPaint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }

    /**
     * Detects corrupted all-zero YUV video readback frames (which convert to uniform solid green
     * {@code R≈0, G≈135, B≈0} on some Amlogic/MediaTek hardware overlay drivers) so the glass
     * never paints an artificial neon-green slab.
     */
    static boolean isCorruptYuvZeroGreen(int[] pixels) {
        if (pixels == null || pixels.length == 0) return true;
        int step = Math.max(1, pixels.length / 64);
        int checked = 0;
        int greenHits = 0;
        for (int i = 0; i < pixels.length; i += step) {
            int c = pixels[i];
            int r = (c >> 16) & 0xff;
            int g = (c >> 8) & 0xff;
            int b = c & 0xff;
            checked++;
            if (r <= 14 && b <= 14 && g >= 85 && g <= 175) {
                greenHits++;
            }
        }
        return checked > 0 && greenHits * 10 >= checked * 9;
    }

    /**
     * Pure-JVM natural Liquid Glass optical refraction processor for bounded live-video strips.
     *
     * <p>Applies fast separable blur, convex capsule edge bending with subtle RGB chromatic
     * dispersion, natural saturation boost, and contrast-adaptive neutral smoke veil so white HUD
     * typography remains effortlessly legible over both bright studios and dark cinema scenes.
     */
    static int[] renderRefractedStrip(int[] scene, int width, int height, float cornerRadiusPx) {
        if (scene == null
                || width <= 0
                || height <= 0
                || width * (long) height > MAX_RENDER_PIXELS
                || scene.length != width * height) {
            throw new IllegalArgumentException("Invalid Liquid Glass strip dimensions");
        }
        int blurRadius = Math.max(2, Math.min(6, Math.round(Math.min(width, height) * 0.18f)));
        int[] blurred = separableBoxBlur(scene, width, height, blurRadius);
        blurred = separableBoxBlur(blurred, width, height, Math.max(1, blurRadius - 1));

        // Sample average luminance to adapt optical smoke veil (clear on dark, gently smoked on
        // bright white news tickers so text stays crisp without looking muddy).
        double lumaSum = 0d;
        int sampleCount = 0;
        int stepX = Math.max(1, width / 8);
        int stepY = Math.max(1, height / 4);
        for (int y = stepY / 2; y < height; y += stepY) {
            int row = y * width;
            for (int x = stepX / 2; x < width; x += stepX) {
                int c = blurred[row + x];
                int r = (c >> 16) & 0xff;
                int g = (c >> 8) & 0xff;
                int b = c & 0xff;
                lumaSum += (0.299 * r + 0.587 * g + 0.114 * b) / 255.0;
                sampleCount++;
            }
        }
        double meanLuma = sampleCount > 0 ? (lumaSum / sampleCount) : 0.35;
        // High-readability smoked crystal veil (0.50 on dark scenes, up to 0.76 on blazing white)
        double veilAlpha = clamp(0.50 + Math.max(0.0, meanLuma - 0.20) * 0.40, 0.50, 0.76);
        double saturation = 1.48;
        double brightness = meanLuma > 0.65 ? 0.92 : 1.05;

        int[] out = new int[scene.length];
        double halfW = width * 0.5;
        double halfH = height * 0.5;
        double corner = Math.min(Math.max(1.0, cornerRadiusPx), Math.min(halfW, halfH));
        double rim = Math.max(1.5, Math.min(width, height) * 0.34);

        for (int y = 0; y < height; y++) {
            int row = y * width;
            double ly = y + 0.5 - halfH;
            double qy = Math.abs(ly) - halfH + corner;
            double ay = Math.max(qy, 0.0);
            for (int x = 0; x < width; x++) {
                double lx = x + 0.5 - halfW;
                double qx = Math.abs(lx) - halfW + corner;
                double ax = Math.max(qx, 0.0);
                double len = Math.sqrt(ax * ax + ay * ay);
                double depth = corner - len - Math.min(Math.max(qx, qy), 0.0);
                double nx = len > 0.0 ? ax / len : (qx > qy ? 1.0 : 0.0);
                double ny = len > 0.0 ? ay / len : (qx > qy ? 0.0 : 1.0);
                double rimT = clamp(1.0 - depth / rim, 0.0, 1.0);
                double bend = rim * 0.95 * rimT * rimT * Math.sqrt(rimT);
                double dx = -Math.signum(lx) * nx * bend;
                double dy = -Math.signum(ly) * ny * bend;

                double r = bilinear(blurred, width, height, x + dx * 1.12, y + dy * 1.12, 16);
                double g = bilinear(blurred, width, height, x + dx, y + dy, 8);
                double b = bilinear(blurred, width, height, x + dx * 0.88, y + dy * 0.88, 0);

                double l = 0.2126 * r + 0.7152 * g + 0.0722 * b;
                double sr = (l + (r - l) * saturation) * brightness;
                double sg = (l + (g - l) * saturation) * brightness;
                double sb = (l + (b - l) * saturation) * brightness;

                // Blend with pure neutral obsidian optical veil (12, 14, 18) — zero muddy blue-grey
                double inv = 1.0 - veilAlpha;
                int rr = clampByte(sr * inv + 12.0 * veilAlpha);
                int gg = clampByte(sg * inv + 14.0 * veilAlpha);
                int bb = clampByte(sb * inv + 18.0 * veilAlpha);
                out[row + x] = 0xff000000 | (rr << 16) | (gg << 8) | bb;
            }
        }
        return out;
    }

    private static int[] separableBoxBlur(int[] src, int w, int h, int radius) {
        int[] tmp = new int[src.length];
        int[] dst = new int[src.length];
        int span = radius * 2 + 1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            int rSum = 0, gSum = 0, bSum = 0;
            for (int k = -radius; k <= radius; k++) {
                int c = src[row + clampInt(k, 0, w - 1)];
                rSum += (c >> 16) & 0xff;
                gSum += (c >> 8) & 0xff;
                bSum += c & 0xff;
            }
            for (int x = 0; x < w; x++) {
                tmp[row + x] =
                        0xff000000 | ((rSum / span) << 16) | ((gSum / span) << 8) | (bSum / span);
                int outC = src[row + clampInt(x - radius, 0, w - 1)];
                int inC = src[row + clampInt(x + radius + 1, 0, w - 1)];
                rSum += ((inC >> 16) & 0xff) - ((outC >> 16) & 0xff);
                gSum += ((inC >> 8) & 0xff) - ((outC >> 8) & 0xff);
                bSum += (inC & 0xff) - (outC & 0xff);
            }
        }
        for (int x = 0; x < w; x++) {
            int rSum = 0, gSum = 0, bSum = 0;
            for (int k = -radius; k <= radius; k++) {
                int c = tmp[clampInt(k, 0, h - 1) * w + x];
                rSum += (c >> 16) & 0xff;
                gSum += (c >> 8) & 0xff;
                bSum += c & 0xff;
            }
            for (int y = 0; y < h; y++) {
                dst[y * w + x] =
                        0xff000000 | ((rSum / span) << 16) | ((gSum / span) << 8) | (bSum / span);
                int outC = tmp[clampInt(y - radius, 0, h - 1) * w + x];
                int inC = tmp[clampInt(y + radius + 1, 0, h - 1) * w + x];
                rSum += ((inC >> 16) & 0xff) - ((outC >> 16) & 0xff);
                gSum += ((inC >> 8) & 0xff) - ((outC >> 8) & 0xff);
                bSum += (inC & 0xff) - (outC & 0xff);
            }
        }
        return dst;
    }

    private static double bilinear(int[] px, int w, int h, double x, double y, int shift) {
        double cx = clamp(x, 0.0, w - 1.0);
        double cy = clamp(y, 0.0, h - 1.0);
        int x0 = (int) cx;
        int y0 = (int) cy;
        int x1 = Math.min(w - 1, x0 + 1);
        int y1 = Math.min(h - 1, y0 + 1);
        double fx = cx - x0;
        double fy = cy - y0;
        double top =
                ((px[y0 * w + x0] >> shift) & 0xff) * (1.0 - fx)
                        + ((px[y0 * w + x1] >> shift) & 0xff) * fx;
        double bot =
                ((px[y1 * w + x0] >> shift) & 0xff) * (1.0 - fx)
                        + ((px[y1 * w + x1] >> shift) & 0xff) * fx;
        return top * (1.0 - fy) + bot * fy;
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static int clampInt(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static int clampByte(double v) {
        return Math.max(0, Math.min(255, (int) Math.round(v)));
    }

    /**
     * Optical-fiber progress & shimmer ribbon nested along the lower inner edge of the Liquid Glass
     * capsule. Draws a luminous white fill with a soft glowing light-bead at the active tip, or an
     * animated connecting light pulse when waiting on a live route.
     */
    static final class OpticalProgressView extends View {
        private final float density;
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint beadPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF barRect = new RectF();

        private int progress = 0; // 0..1000
        private boolean hasProgress = false;
        private boolean loading = false;
        private boolean reducedMotion = false;
        private int lastShaderW = -1;
        private Shader fillShader;

        OpticalProgressView(MainActivity a) {
            super(a);
            density = a != null ? Math.max(1f, a.getResources().getDisplayMetrics().density) : 2f;
            reducedMotion = a != null && FocusMotion.isReducedMotion(a);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            trackPaint.setColor(0x3affffff);
            fillPaint.setColor(Color.WHITE);
            glowPaint.setColor(0x70ffffff);
            beadPaint.setColor(Color.WHITE);
        }

        void bind(int progressPermille, boolean available, boolean waiting) {
            this.progress = Math.max(0, Math.min(1000, progressPermille));
            this.hasProgress = available;
            this.loading = waiting;
            setVisibility(available || waiting ? VISIBLE : GONE);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            float barH = Math.max(2f, density * 2.3f);
            float cy = h * 0.5f;
            float r = barH * 0.5f;
            float pad = Math.max(2f, density * 3f);
            float left = pad;
            float right = w - pad;
            float span = right - left;
            if (span <= 2f) return;

            barRect.set(left, cy - r, right, cy + r);
            canvas.drawRoundRect(barRect, r, r, trackPaint);

            if (loading) {
                if (reducedMotion) {
                    float segW = span * 0.32f;
                    barRect.set(left + span * 0.34f, cy - r, left + span * 0.34f + segW, cy + r);
                    fillPaint.setShader(null);
                    fillPaint.setColor(0xd8ffffff);
                    canvas.drawRoundRect(barRect, r, r, fillPaint);
                    return;
                }
                long now = SystemClock.uptimeMillis();
                float phase = (now % 1300L) / 1300f;
                float segW = span * 0.34f;
                float start = left - segW + (span + segW * 2f) * phase;
                float end = start + segW;
                float drawL = Math.max(left, start);
                float drawR = Math.min(right, end);
                if (drawR > drawL) {
                    fillPaint.setShader(
                            new LinearGradient(
                                    start,
                                    0f,
                                    end,
                                    0f,
                                    new int[] {0x00ffffff, 0xe8ffffff, 0x00ffffff},
                                    new float[] {0f, 0.5f, 1f},
                                    Shader.TileMode.CLAMP));
                    barRect.set(drawL, cy - r, drawR, cy + r);
                    canvas.drawRoundRect(barRect, r, r, fillPaint);
                }
                if (getVisibility() == VISIBLE && isAttachedToWindow()) {
                    postInvalidateOnAnimation();
                }
                return;
            }

            if (!hasProgress) return;
            float frac = progress / 1000f;
            float fillEnd = left + span * frac;
            if (fillEnd > left + 1f) {
                if (lastShaderW != w || fillShader == null) {
                    lastShaderW = w;
                    fillShader =
                            new LinearGradient(
                                    left,
                                    0f,
                                    right,
                                    0f,
                                    new int[] {0xb8ffffff, 0xffffffff},
                                    null,
                                    Shader.TileMode.CLAMP);
                }
                fillPaint.setShader(fillShader);
                barRect.set(left, cy - r, fillEnd, cy + r);
                canvas.drawRoundRect(barRect, r, r, fillPaint);

                // Luminous light bead at tip
                float beadR = Math.max(2.2f, density * 2.4f);
                float haloR = beadR * 2.2f;
                glowPaint.setShader(
                        new RadialGradient(
                                fillEnd,
                                cy,
                                haloR,
                                new int[] {0xaaffffff, 0x26ffffff, 0x00ffffff},
                                new float[] {0f, 0.5f, 1f},
                                Shader.TileMode.CLAMP));
                canvas.drawCircle(fillEnd, cy, haloR, glowPaint);
                canvas.drawCircle(fillEnd, cy, beadR, beadPaint);
            }
        }
    }
}
