// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;
import java.lang.ref.WeakReference;

/**
 * Authentic Apple iOS / tvOS Frosted Glass ({@code UIBlurEffectStyleSystemThickMaterialDark})
 * surface drawable for Android TV modals, drawers, sheets, bubbles, and plugin dialogs across API
 * 23–35+.
 *
 * <p>Combines:
 *
 * <ol>
 *   <li>Cached 1/10x downsampled {@code a.root} backdrop capture + 3-pass separable sliding-window
 *       box blur (~75px effective Gaussian radius) + iOS vibrancy color saturation boost (1.46x),
 *       mapped accurately to the popup's live window coordinates.
 *   <li>Apple dark-mode frosted acrylic charcoal diffusion coat ({@code #282A32 -> #1F2128}),
 *       eliminating the see-through dark-blue window glass look.
 *   <li>Subtle 64x64 tiled micro-frost matte grain texture + soft top inner luminance sheen + crisp
 *       1px specular inner hairline border.
 * </ol>
 */
final class TvIosFrostedGlassDrawable extends Drawable {
    private static final int MAX_CAPTURE_DIM = 224;
    private static final int MAX_CAPTURE_DIM_LOW_RAM = 180;
    private static final int BLUR_RADIUS = 10;
    // Static modal backdrops do not need re-rasterization every 420ms during D-pad focus moves;
    // explicit invalidateSnapshot() handles wallpaper/config/page transitions.
    private static final long SNAPSHOT_TTL_MS = 3500L;

    private static boolean capturingBackdrop;
    private static WeakReference<View> cachedRootRef;
    private static Bitmap cachedBlurredBitmap;
    private static int cachedRootW;
    private static int cachedRootH;
    private static int cachedGeneration = -1;
    private static long cachedAtUptimeMs;
    private static int[] scratchBufA;
    private static int[] scratchBufB;

    private static BitmapShader frostGrainShader;

    private final WeakReference<MainActivity> hostRef;
    private final float cornerRadiusPx;
    private final int tier;

    private final Paint blurPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint coatPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grainPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bloomPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint innerBevelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF drawRect = new RectF();
    private final RectF bevelRect = new RectF();
    private final RectF rimRect = new RectF();
    private final Matrix shaderMatrix = new Matrix();
    private final int[] viewLoc = new int[2];
    private final int[] rootLoc = new int[2];

    private Bitmap boundShaderSource;
    private BitmapShader backdropShader;
    private float lastGradLeft = Float.NaN;
    private float lastGradTop = Float.NaN;
    private float lastGradRight = Float.NaN;
    private float lastGradBottom = Float.NaN;
    private boolean lastOverVideo;
    private boolean locationRetryPosted;
    private int alpha = 255;

    TvIosFrostedGlassDrawable(MainActivity host, float cornerRadiusPx, int tier) {
        this.hostRef = host != null ? new WeakReference<>(host) : null;
        this.cornerRadiusPx = Math.max(0f, cornerRadiusPx);
        this.tier = tier;
        rimPaint.setStyle(Paint.Style.STROKE);
        innerBevelPaint.setStyle(Paint.Style.STROKE);
        grainPaint.setStyle(Paint.Style.FILL);
        coatPaint.setStyle(Paint.Style.FILL);
        sheenPaint.setStyle(Paint.Style.FILL);
        bloomPaint.setStyle(Paint.Style.FILL);
    }

    /**
     * Pure-JVM Apple tvOS Liquid Glass smoked-platinum frosted coat stops. Tuned so blurred UI
     * posters and ambient hues glow unmistakably through modal sheets while preserving >= 4.5:1
     * WCAG AA text readability over bright HDR/SDR video and light artwork.
     */
    static int[] resolveCoatColors(int tier, boolean skipLiveRootSnapshot) {
        if (tier == TvGlassTier.TIER_MINIMAL) {
            return new int[] {0xF61B1F29, 0xFA131720};
        }
        if (skipLiveRootSnapshot) {
            return tier == TvGlassTier.TIER_CINEMA
                    ? new int[] {0xBA1A202D, 0xC6141925, 0xD210141F}
                    : new int[] {0xBE1B212E, 0xCA151A26, 0xD4111520};
        }
        return tier == TvGlassTier.TIER_CINEMA
                ? new int[] {0x8A202634, 0x98181E2B, 0xA4131823}
                : new int[] {0x92202634, 0xA0181E2B, 0xAC131823};
    }

    /** Pure-JVM dual-pole diagonal Fresnel specular rim gradient stops (Apple tvOS Liquid Glass). */
    static int[] resolveFresnelRimColors(int tier) {
        if (tier == TvGlassTier.TIER_MINIMAL) {
            return new int[] {0x5CFFFFFF, 0x26FFFFFF, 0x3CFFFFFF};
        }
        if (tier == TvGlassTier.TIER_CINEMA) {
            return new int[] {0xD2FFFFFF, 0x3CFFFFFF, 0x26FFFFFF, 0x8EFFFFFF};
        }
        return new int[] {0xBEFFFFFF, 0x34FFFFFF, 0x22FFFFFF, 0x7AFFFFFF};
    }

    static boolean isCapturingBackdrop() {
        return capturingBackdrop;
    }

    static void invalidateSnapshot() {
        cachedAtUptimeMs = 0L;
    }

    /** Releases static blur buffers safely under memory pressure without recycling live shaders. */
    static void trimMemory(int level) {
        cachedAtUptimeMs = 0L;
        scratchBufA = null;
        scratchBufB = null;
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            cachedBlurredBitmap = null;
            cachedRootRef = null;
            cachedRootW = 0;
            cachedRootH = 0;
        }
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
            frostGrainShader = null;
        }
    }

    static void clearStaticCaches() {
        trimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE);
    }

    private static BitmapShader obtainFrostGrainShader() {
        if (frostGrainShader != null) return frostGrainShader;
        try {
            final int size = 64;
            int[] pixels = new int[size * size];
            int seed = 0x6D2B79F5;
            for (int i = 0; i < pixels.length; i++) {
                seed ^= (seed << 13);
                seed ^= (seed >>> 17);
                seed ^= (seed << 5);
                int v = (seed & 0xFF);
                boolean light = (v & 1) == 0;
                int grainAlpha = 4 + ((v >>> 1) % 8); // ultra-fine 1.5%..4.5% matte grain
                int gray = light ? 255 : 0;
                pixels[i] = (grainAlpha << 24) | (gray << 16) | (gray << 8) | gray;
            }
            Bitmap grainBmp = Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888);
            frostGrainShader =
                    new BitmapShader(grainBmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT);
            return frostGrainShader;
        } catch (OutOfMemoryError ignored) {
            return null;
        }
    }

    private static Bitmap obtainBlurredRootSnapshot(MainActivity a) {
        if (capturingBackdrop || a == null || a.root == null) return null;
        View root = a.root;
        int rw = root.getWidth();
        int rh = root.getHeight();
        if (rw <= 16 || rh <= 16) return null;

        long now = SystemClock.uptimeMillis();
        View prevRoot = cachedRootRef != null ? cachedRootRef.get() : null;
        if (cachedBlurredBitmap != null
                && !cachedBlurredBitmap.isRecycled()
                && prevRoot == root
                && cachedRootW == rw
                && cachedRootH == rh
                && cachedGeneration == a.generation
                && cachedAtUptimeMs > 0L
                && (now - cachedAtUptimeMs) <= SNAPSHOT_TTL_MS) {
            return cachedBlurredBitmap;
        }

        int maxDim = a.isLowRamTv() ? MAX_CAPTURE_DIM_LOW_RAM : MAX_CAPTURE_DIM;
        float scale = Math.min(1f, (float) maxDim / (float) Math.max(rw, rh));
        int sw = Math.max(16, Math.round(rw * scale));
        int sh = Math.max(16, Math.round(rh * scale));
        int count = sw * sh;

        // Always render into a fresh isolated Bitmap so HWUI RenderThread never reads a half-drawn
        // or failed snapshot while sampling the previously published BitmapShader.
        Bitmap nextBmp;
        try {
            nextBmp = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
        } catch (OutOfMemoryError oom) {
            return cachedBlurredBitmap;
        }

        capturingBackdrop = true;
        try {
            Canvas offscreen = new Canvas(nextBmp);
            offscreen.drawColor(0xff14161c);
            offscreen.scale((float) sw / (float) rw, (float) sh / (float) rh);
            root.draw(offscreen);
        } catch (Throwable t) {
            nextBmp.recycle();
            return cachedBlurredBitmap;
        } finally {
            capturingBackdrop = false;
        }

        try {
            if (scratchBufA == null || scratchBufA.length < count) {
                scratchBufA = new int[count];
                scratchBufB = new int[count];
            }
        } catch (OutOfMemoryError oom) {
            nextBmp.recycle();
            return cachedBlurredBitmap;
        }
        int[] bufA = scratchBufA;
        int[] bufB = scratchBufB;
        nextBmp.getPixels(bufA, 0, sw, 0, 0, sw, sh);

        // 3-pass separable sliding-window box blur -> converges tightly to true Gaussian blur
        int radius = Math.min(BLUR_RADIUS, Math.max(1, Math.min(sw, sh) / 4));
        for (int pass = 0; pass < 3; pass++) {
            boxBlurHorizontal(bufA, bufB, sw, sh, radius);
            boxBlurVertical(bufB, bufA, sw, sh, radius);
        }

        // Apply Apple tvOS Liquid Glass Material Vibrancy (1.66x saturation bloom with luminous
        // highlight preservation so posters and ambient hues visibly glow through the frosted sheet
        // without bleaching white modal typography).
        for (int i = 0; i < count; i++) {
            int c = bufA[i];
            int r = (c >>> 16) & 0xFF;
            int g = (c >>> 8) & 0xFF;
            int b = c & 0xFF;
            float lum = 0.2126f * r + 0.7152f * g + 0.0722f * b;
            float sat = 1.66f;
            float nr = lum + (r - lum) * sat;
            float ng = lum + (g - lum) * sat;
            float nb = lum + (b - lum) * sat;
            nr = Math.min(192f, Math.max(0f, nr * 0.84f + 16f));
            ng = Math.min(192f, Math.max(0f, ng * 0.84f + 16f));
            nb = Math.min(200f, Math.max(0f, nb * 0.86f + 18f));
            bufA[i] =
                    0xFF000000
                            | ((Math.round(nr) & 0xFF) << 16)
                            | ((Math.round(ng) & 0xFF) << 8)
                            | (Math.round(nb) & 0xFF);
        }

        nextBmp.setPixels(bufA, 0, sw, 0, 0, sw, sh);
        cachedRootRef = new WeakReference<>(root);
        cachedBlurredBitmap = nextBmp;
        cachedRootW = rw;
        cachedRootH = rh;
        cachedGeneration = a.generation;
        cachedAtUptimeMs = now;
        return nextBmp;
    }

    private static void boxBlurHorizontal(int[] src, int[] dst, int w, int h, int radius) {
        int div = radius * 2 + 1;
        for (int y = 0; y < h; y++) {
            int rowOffset = y * w;
            int sumR = 0, sumG = 0, sumB = 0;
            for (int i = -radius; i <= radius; i++) {
                int c = src[rowOffset + Math.max(0, Math.min(w - 1, i))];
                sumR += (c >>> 16) & 0xFF;
                sumG += (c >>> 8) & 0xFF;
                sumB += c & 0xFF;
            }
            for (int x = 0; x < w; x++) {
                dst[rowOffset + x] =
                        0xFF000000 | ((sumR / div) << 16) | ((sumG / div) << 8) | (sumB / div);
                int outIdx = Math.max(0, x - radius);
                int inIdx = Math.min(w - 1, x + radius + 1);
                int cOut = src[rowOffset + outIdx];
                int cIn = src[rowOffset + inIdx];
                sumR += ((cIn >>> 16) & 0xFF) - ((cOut >>> 16) & 0xFF);
                sumG += ((cIn >>> 8) & 0xFF) - ((cOut >>> 8) & 0xFF);
                sumB += (cIn & 0xFF) - (cOut & 0xFF);
            }
        }
    }

    private static void boxBlurVertical(int[] src, int[] dst, int w, int h, int radius) {
        int div = radius * 2 + 1;
        for (int x = 0; x < w; x++) {
            int sumR = 0, sumG = 0, sumB = 0;
            for (int i = -radius; i <= radius; i++) {
                int c = src[Math.max(0, Math.min(h - 1, i)) * w + x];
                sumR += (c >>> 16) & 0xFF;
                sumG += (c >>> 8) & 0xFF;
                sumB += c & 0xFF;
            }
            for (int y = 0; y < h; y++) {
                dst[y * w + x] =
                        0xFF000000 | ((sumR / div) << 16) | ((sumG / div) << 8) | (sumB / div);
                int outIdx = Math.max(0, y - radius);
                int inIdx = Math.min(h - 1, y + radius + 1);
                int cOut = src[outIdx * w + x];
                int cIn = src[inIdx * w + x];
                sumR += ((cIn >>> 16) & 0xFF) - ((cOut >>> 16) & 0xFF);
                sumG += ((cIn >>> 8) & 0xFF) - ((cOut >>> 8) & 0xFF);
                sumB += (cIn & 0xFF) - (cOut & 0xFF);
            }
        }
    }

    private View resolveHostView() {
        Callback cb = getCallback();
        int guard = 0;
        while (cb != null && !(cb instanceof View) && guard++ < 6) {
            if (cb instanceof Drawable) {
                cb = ((Drawable) cb).getCallback();
            } else {
                break;
            }
        }
        return (cb instanceof View) ? (View) cb : null;
    }

    private static boolean isDescendantOf(View view, View root) {
        if (view == null || root == null) return false;
        if (view == root) return true;
        android.view.ViewParent parent = view.getParent();
        int guard = 0;
        while (parent != null && guard++ < 48) {
            if (parent == root) return true;
            parent = parent.getParent();
        }
        return false;
    }

    private void ensureShaders(
            MainActivity a, View hostView, RectF bounds, boolean overVideoPlayback) {
        boolean skipLiveRootSnapshot =
                overVideoPlayback || (a != null && isDescendantOf(hostView, a.root));
        float left = bounds.left;
        float top = bounds.top;
        float right = bounds.right;
        float bottom = bounds.bottom;
        if (left != lastGradLeft
                || top != lastGradTop
                || right != lastGradRight
                || bottom != lastGradBottom
                || skipLiveRootSnapshot != lastOverVideo) {
            lastGradLeft = left;
            lastGradTop = top;
            lastGradRight = right;
            lastGradBottom = bottom;
            lastOverVideo = skipLiveRootSnapshot;

            int[] coatColors = resolveCoatColors(tier, skipLiveRootSnapshot);
            float[] coatStops = coatColors.length == 3 ? new float[] {0f, 0.52f, 1f} : null;
            coatPaint.setShader(
                    new LinearGradient(
                            0f, top, 0f, bottom, coatColors, coatStops, Shader.TileMode.CLAMP));

            // Curved top meniscus sheen + subtle lower internal caustic bounce (tvOS Liquid Glass)
            sheenPaint.setShader(
                    new LinearGradient(
                            0f,
                            top,
                            0f,
                            bottom,
                            tier == TvGlassTier.TIER_CINEMA
                                    ? new int[] {0x28FFFFFF, 0x0CFFFFFF, 0x00FFFFFF, 0x0AFFFFFF}
                                    : new int[] {0x22FFFFFF, 0x0AFFFFFF, 0x00FFFFFF, 0x08FFFFFF},
                            new float[] {0f, 0.24f, 0.70f, 1f},
                            Shader.TileMode.CLAMP));

            // Upper-left radial optical bloom simulating refracted ambient light on frosted glass
            float w = Math.max(1f, right - left);
            float h = Math.max(1f, bottom - top);
            float bloomRadius = Math.max(32f, Math.max(w * 0.72f, h * 0.65f));
            bloomPaint.setShader(
                    new RadialGradient(
                            left + w * 0.16f,
                            top + h * 0.06f,
                            bloomRadius,
                            tier == TvGlassTier.TIER_CINEMA
                                    ? new int[] {0x1AFFFFFF, 0x09DDF0FF, 0x00FFFFFF}
                                    : new int[] {0x15FFFFFF, 0x07DDF0FF, 0x00FFFFFF},
                            new float[] {0f, 0.48f, 1f},
                            Shader.TileMode.CLAMP));

            // Whisper-thin inner prismatic glass bevel (cool cyan-white top, warm specular bottom)
            innerBevelPaint.setShader(
                    new LinearGradient(
                            left,
                            top,
                            right,
                            bottom,
                            new int[] {0x32E4F3FF, 0x08FFFFFF, 0x00FFFFFF, 0x20FFF5DE},
                            new float[] {0f, 0.36f, 0.68f, 1f},
                            Shader.TileMode.CLAMP));

            // Dual-pole diagonal Fresnel specular rim (crisp catch-light top-left & bottom-right)
            int[] rimColors = resolveFresnelRimColors(tier);
            float[] rimStops =
                    rimColors.length == 4
                            ? new float[] {0f, 0.34f, 0.68f, 1f}
                            : new float[] {0f, 0.5f, 1f};
            rimPaint.setShader(
                    new LinearGradient(
                            left, top, right, bottom, rimColors, rimStops, Shader.TileMode.CLAMP));
        }

        // Skip CPU snapshot when minimal tier, over live video, inside a.root, OR when Android 12+
        // real hardware compositor cross-window blur is already blurring the backdrop natively.
        if (tier == TvGlassTier.TIER_MINIMAL
                || skipLiveRootSnapshot
                || a == null
                || a.root == null
                || TvGlassTier.isHardwareCrossWindowBlurActive(a)) {
            backdropShader = null;
            return;
        }

        Bitmap blurred = obtainBlurredRootSnapshot(a);
        if (blurred == null || blurred.isRecycled()) {
            backdropShader = null;
            return;
        }
        if (boundShaderSource != blurred || backdropShader == null) {
            boundShaderSource = blurred;
            backdropShader =
                    new BitmapShader(blurred, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        }

        int rw = Math.max(1, a.root.getWidth());
        int rh = Math.max(1, a.root.getHeight());
        float scaleX = (float) rw / (float) blurred.getWidth();
        float scaleY = (float) rh / (float) blurred.getHeight();

        float offsetX;
        float offsetY;
        if (hostView != null && hostView.isAttachedToWindow() && hostView.getWidth() > 0) {
            hostView.getLocationOnScreen(viewLoc);
            a.root.getLocationOnScreen(rootLoc);
            // Compensate for active entrance scale animations so getLocationOnScreen does not bake
            // a permanently shifted offset into the frosted backdrop shader matrix.
            float sx = hostView.getScaleX();
            float sy = hostView.getScaleY();
            float unscaledX =
                    (Math.abs(sx - 1f) > 0.001f)
                            ? viewLoc[0] - (1f - sx) * hostView.getPivotX()
                            : viewLoc[0];
            float unscaledY =
                    (Math.abs(sy - 1f) > 0.001f)
                            ? viewLoc[1] - (1f - sy) * hostView.getPivotY()
                            : viewLoc[1];
            offsetX = unscaledX - rootLoc[0];
            offsetY = unscaledY - rootLoc[1];
            locationRetryPosted = false;
        } else {
            offsetX = (rw - bounds.width()) * 0.5f;
            offsetY = (rh - bounds.height()) * 0.5f;
            if (hostView != null && !locationRetryPosted) {
                locationRetryPosted = true;
                hostView.post(this::invalidateSelf);
            }
        }

        shaderMatrix.reset();
        shaderMatrix.postScale(scaleX, scaleY);
        shaderMatrix.postTranslate(bounds.left - offsetX, bounds.top - offsetY);
        backdropShader.setLocalMatrix(shaderMatrix);
        blurPaint.setShader(backdropShader);
    }

    private static boolean isOverVideo(MainActivity a) {
        return a != null
                && ((a.current != null && (a.current.player || a.current.liveScreen))
                        || a.liveSession != null
                        || a.miniMode);
    }

    @Override
    public void draw(Canvas canvas) {
        if (capturingBackdrop) return;
        Rect b = getBounds();
        if (b.width() <= 0 || b.height() <= 0) return;
        drawRect.set(b);
        MainActivity a = hostRef != null ? hostRef.get() : null;
        View hostView = resolveHostView();
        boolean overVideo = isOverVideo(a);

        ensureShaders(a, hostView, drawRect, overVideo);

        float r = Math.min(cornerRadiusPx, Math.min(drawRect.width(), drawRect.height()) * 0.5f);

        // 1. Blurred + Vibrancy-saturated screen backdrop
        if (backdropShader != null) {
            blurPaint.setAlpha(alpha);
            canvas.drawRoundRect(drawRect, r, r, blurPaint);
        }

        // 2. iOS Dark Frosted Acrylic diffusion coat
        coatPaint.setAlpha(alpha);
        canvas.drawRoundRect(drawRect, r, r, coatPaint);

        // 3. Tactile 64x64 micro-frost matte grain + curved top meniscus sheen + radial optical
        // bloom
        if (tier != TvGlassTier.TIER_MINIMAL) {
            BitmapShader grain = obtainFrostGrainShader();
            if (grain != null) {
                grainPaint.setShader(grain);
                grainPaint.setAlpha(alpha);
                canvas.drawRoundRect(drawRect, r, r, grainPaint);
            }
            sheenPaint.setAlpha(alpha);
            canvas.drawRoundRect(drawRect, r, r, sheenPaint);
            bloomPaint.setAlpha(alpha);
            canvas.drawRoundRect(drawRect, r, r, bloomPaint);
        }

        // 4. Inner prismatic glass bevel + crisp dual-pole Fresnel specular outer rim
        if (r > 0.5f) {
            float density = a != null ? a.getResources().getDisplayMetrics().density : 1.5f;
            float strokeW = Math.max(1f, density * 1.0f);
            if (tier != TvGlassTier.TIER_MINIMAL
                    && drawRect.width() > 24f
                    && drawRect.height() > 24f) {
                float bevelInset = strokeW * 1.65f;
                innerBevelPaint.setStrokeWidth(Math.max(1f, density * 0.75f));
                innerBevelPaint.setAlpha(alpha);
                bevelRect.set(
                        drawRect.left + bevelInset,
                        drawRect.top + bevelInset,
                        drawRect.right - bevelInset,
                        drawRect.bottom - bevelInset);
                float bevelR = Math.max(0f, r - bevelInset);
                canvas.drawRoundRect(bevelRect, bevelR, bevelR, innerBevelPaint);
            }
            rimPaint.setStrokeWidth(strokeW);
            rimPaint.setAlpha(alpha);
            float half = strokeW * 0.5f;
            rimRect.set(
                    drawRect.left + half,
                    drawRect.top + half,
                    drawRect.right - half,
                    drawRect.bottom - half);
            float rimR = Math.max(0f, r - half);
            canvas.drawRoundRect(rimRect, rimR, rimR, rimPaint);
        }
    }

    /**
     * Reusable zero-allocation path renderer for speech-bubble popups (e.g. QR input bubbles).
     * Callers cache a single {@link TvIosFrostedGlassDrawable} instance on the bubble view.
     */
    void drawIntoPath(Canvas canvas, View hostView, Path path, RectF bounds) {
        if (capturingBackdrop || canvas == null || path == null || bounds == null) return;
        if (bounds.isEmpty()
                || !Float.isFinite(bounds.width())
                || !Float.isFinite(bounds.height())) {
            return;
        }
        MainActivity a = hostRef != null ? hostRef.get() : null;
        ensureShaders(a, hostView, bounds, isOverVideo(a));
        if (backdropShader != null) {
            blurPaint.setAlpha(alpha);
            canvas.drawPath(path, blurPaint);
        }
        coatPaint.setAlpha(alpha);
        canvas.drawPath(path, coatPaint);
        if (tier != TvGlassTier.TIER_MINIMAL) {
            BitmapShader grain = obtainFrostGrainShader();
            if (grain != null) {
                grainPaint.setShader(grain);
                grainPaint.setAlpha(alpha);
                canvas.drawPath(path, grainPaint);
            }
            sheenPaint.setAlpha(alpha);
            canvas.drawPath(path, sheenPaint);
            bloomPaint.setAlpha(alpha);
            canvas.drawPath(path, bloomPaint);
        }
        float strokeW =
                a != null
                        ? Math.max(1.2f, a.getResources().getDisplayMetrics().density * 1.05f)
                        : 1.5f;
        rimPaint.setStrokeWidth(strokeW);
        rimPaint.setAlpha(alpha);
        canvas.drawPath(path, rimPaint);
    }

    /** Shared Path helper so custom speech-bubble popups match frosted dialogs 100%. */
    static void drawFrostedPath(
            Canvas canvas, View hostView, MainActivity a, Path path, RectF bounds, int tier) {
        if (capturingBackdrop || canvas == null || path == null || bounds == null) return;
        TvIosFrostedGlassDrawable helper = new TvIosFrostedGlassDrawable(a, 0f, tier);
        helper.drawIntoPath(canvas, hostView, path, bounds);
    }

    @Override
    public void getOutline(Outline outline) {
        if (Build.VERSION.SDK_INT < 21 || outline == null) return;
        Rect b = getBounds();
        if (b.isEmpty()) {
            outline.setEmpty();
            return;
        }
        float r = Math.min(cornerRadiusPx, Math.min(b.width(), b.height()) * 0.5f);
        outline.setRoundRect(b, r);
        outline.setAlpha(0f);
    }

    @Override
    public void setAlpha(int alpha) {
        this.alpha = Math.max(0, Math.min(255, alpha));
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        blurPaint.setColorFilter(colorFilter);
        coatPaint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    @SuppressWarnings("deprecation")
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
