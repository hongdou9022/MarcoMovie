// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;

/**
 * Tiered Apple TV (tvOS) Liquid Glass surface & frameless loading scrim factory tailored for Android
 * 6.0+ TVs (API 23+). Never forces expensive per-frame backdrop capture on low-RAM boxes or during
 * fullscreen video playback.
 */
final class TvGlassTier {
    static final int PREF_AUTO = 0;
    static final int PREF_CINEMA = 1;
    static final int PREF_BALANCED = 2;
    static final int PREF_MINIMAL = 3;

    static final int TIER_MINIMAL = 0;
    static final int TIER_BALANCED = 1;
    static final int TIER_CINEMA = 2;

    private TvGlassTier() {}

    static int clampPref(int pref) {
        return Math.max(PREF_AUTO, Math.min(PREF_MINIMAL, pref));
    }

    /** Pure-JVM glass tier resolver deterministic across API levels, RAM classes, and prefs. */
    static int resolveEffectiveTier(
            int savedPref, boolean reduceTransparency, boolean isLowRam, int sdkInt) {
        if (reduceTransparency) return TIER_MINIMAL;
        int pref = clampPref(savedPref);
        if (pref == PREF_MINIMAL) return TIER_MINIMAL;
        if (pref == PREF_CINEMA) return isLowRam ? TIER_BALANCED : TIER_CINEMA;
        if (pref == PREF_BALANCED) return TIER_BALANCED;
        if (isLowRam) return TIER_MINIMAL;
        return sdkInt >= 31 ? TIER_CINEMA : TIER_BALANCED;
    }

    static String tierSummaryLabel(int savedPref, int effectiveTier) {
        int pref = clampPref(savedPref);
        String activeName =
                effectiveTier == TIER_CINEMA
                        ? "影院通透"
                        : (effectiveTier == TIER_BALANCED ? "平衡柔光" : "极简省电");
        switch (pref) {
            case PREF_CINEMA:
                return "影院通透玻璃 · 多层镜面高光";
            case PREF_BALANCED:
                return "平衡柔光玻璃 · 60fps 流畅";
            case PREF_MINIMAL:
                return "极简高对比 · 省电低占用";
            default:
                return "自动推荐（当前：" + activeName + "）";
        }
    }

    static int currentTier(MainActivity a) {
        if (a == null || a.prefs == null) return TIER_BALANCED;
        int pref = a.prefs.getInt(Prefs.TV_GLASS_TIER, PREF_AUTO);
        boolean reduceTrans = a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false);
        // Only severe low-RAM boxes (<= 1 GB RAM / <= 128 MB heap / am.isLowRamDevice) drop AUTO
        // to TIER_MINIMAL; 1.5 GB+ constrained TVs (e.g. 256 MB heap) run TIER_BALANCED smoothly
        // with a 72 KB cached downsampled Gaussian backdrop blur.
        boolean severeLowRam = TvMemoryBudget.current(a).isSevereLowRam();
        return resolveEffectiveTier(pref, reduceTrans, severeLowRam, Build.VERSION.SDK_INT);
    }

    /**
     * Multi-layer specular Apple tvOS Liquid Glass capsule drawable for TV top nav, player HUD
     * dock, toasts, and floating action pills. Layer 1 adds a crisp top specular meniscus over the
     * translucent smoked-platinum glass body.
     */
    static Drawable createLiquidCapsule(
            MainActivity a, float radiusPx, int tier, boolean elevated) {
        int[] baseColors;
        int rimColor;
        int specularTop;
        if (tier == TIER_MINIMAL) {
            baseColors = new int[] {0xf41a1e28, 0xf4131720};
            rimColor = 0x48ffffff;
            specularTop = 0;
        } else if (tier == TIER_CINEMA) {
            baseColors =
                    elevated
                            ? new int[] {0xa6232b3a, 0xb8171e2b}
                            : new int[] {0x961f2736, 0xa8151b27};
            rimColor = 0x6ceef6ff;
            specularTop = 0x32ffffff;
        } else {
            baseColors =
                    elevated
                            ? new int[] {0xb4212836, 0xc4161c28}
                            : new int[] {0xa41e2533, 0xb6141a25};
            rimColor = 0x58ffffff;
            specularTop = 0x26ffffff;
        }

        GradientDrawable base =
                new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, baseColors);
        base.setCornerRadius(radiusPx);
        int strokePx = Math.max(1, a != null ? a.dp(0.95f) : 1);
        base.setStroke(strokePx, rimColor);

        if (specularTop == 0) {
            return base;
        }

        GradientDrawable highlight =
                new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[] {specularTop, 0x06ffffff, Color.TRANSPARENT});
        highlight.setCornerRadius(Math.max(0f, radiusPx - strokePx));

        LayerDrawable layered = new LayerDrawable(new Drawable[] {base, highlight});
        int inset = Math.max(1, strokePx);
        layered.setLayerInset(1, inset, inset, inset, inset);
        return layered;
    }

    static boolean isOverLiveVideo(MainActivity a) {
        return a != null
                && ((a.current != null && (a.current.player || a.current.liveScreen))
                        || a.liveSession != null
                        || a.miniMode);
    }

    static boolean isHardwareCrossWindowBlurActive(MainActivity a) {
        if (a == null
                || !a.isTvDevice()
                || Build.VERSION.SDK_INT < 31
                || currentTier(a) == TIER_MINIMAL
                || isOverLiveVideo(a)) {
            return false;
        }
        return FrostApi31.isEnabled(a);
    }

    static void frostWindow(MainActivity a, android.view.Window window) {
        frostWindow(a, window, a != null ? a.dp(28) : 0f, true);
    }

    static void frostWindow(
            MainActivity a,
            android.view.Window window,
            float cornerRadiusPx,
            boolean allowBlurBehind) {
        if (window == null
                || a == null
                || !a.isTvDevice()
                || Build.VERSION.SDK_INT < 31
                || currentTier(a) == TIER_MINIMAL
                || isOverLiveVideo(a)) {
            return;
        }
        android.view.WindowManager.LayoutParams attrs = window.getAttributes();
        if (attrs != null
                && attrs.width == android.view.ViewGroup.LayoutParams.MATCH_PARENT
                && attrs.height == android.view.ViewGroup.LayoutParams.MATCH_PARENT) {
            // Never apply cross-window blur-behind to full-screen MATCH_PARENT windows.
            return;
        }
        FrostApi31.apply(a, window, cornerRadiusPx, allowBlurBehind);
    }

    private static final class FrostApi31 {
        static boolean isEnabled(MainActivity a) {
            try {
                android.view.WindowManager wm = a.getWindowManager();
                return wm != null && wm.isCrossWindowBlurEnabled();
            } catch (Throwable ignored) {
                return false;
            }
        }

        static void apply(
                MainActivity a,
                android.view.Window window,
                float cornerRadiusPx,
                boolean allowBlurBehind) {
            try {
                android.view.WindowManager wm = a.getWindowManager();
                if (wm == null || !wm.isCrossWindowBlurEnabled()) return;
                android.view.WindowManager.LayoutParams attrs = window.getAttributes();
                if (attrs == null) return;
                if (allowBlurBehind) {
                    attrs.setBlurBehindRadius(a.dp(24));
                    attrs.flags |= android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND;
                    window.setAttributes(attrs);
                }
                if (cornerRadiusPx > 0.5f) {
                    // Match window background outline radius to panel corners so Android 12+
                    // BackgroundBlurDrawable clips smoothly without square blur ears.
                    GradientDrawable clipBg = new GradientDrawable();
                    clipBg.setColor(Color.TRANSPARENT);
                    clipBg.setCornerRadius(cornerRadiusPx);
                    window.setBackgroundDrawable(clipBg);
                    try {
                        window.setBackgroundBlurRadius(a.dp(34));
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Unified Apple tvOS Liquid Glass interactive pill background for dialog options, action
     * buttons, and modal controls: airy translucent glass when idle, refined frost highlight when
     * selected, Apple vibrant translucent blue for primary actions, and pure luminous elevated
     * white pill on focus.
     */
    static GradientDrawable createFrostedItemBg(
            MainActivity a, float radiusPx, boolean focused, boolean selected, boolean primary) {
        boolean minimal = currentTier(a) == TIER_MINIMAL;
        int[] colors;
        int stroke;
        float strokeDp;
        if (focused) {
            colors = new int[] {0xFFFFFFFF, 0xF5F1F6FD};
            stroke = 0xFFFFFFFF;
            strokeDp = 1.2f;
        } else if (primary) {
            colors =
                    minimal
                            ? new int[] {0xF21E5FC2, 0xF2154794}
                            : new int[] {0x782B7BF6, 0x5E1A5CD8};
            stroke = minimal ? 0xAA84C5FF : 0x9299CEFF;
            strokeDp = 1.0f;
        } else if (selected) {
            colors =
                    minimal
                            ? new int[] {0xF0383E4D, 0xF02B303D}
                            : new int[] {0x32FFFFFF, 0x22FFFFFF};
            stroke = 0x62FFFFFF;
            strokeDp = 0.95f;
        } else {
            colors =
                    minimal
                            ? new int[] {0xEC2B2F3A, 0xEC232732}
                            : new int[] {0x18FFFFFF, 0x10FFFFFF};
            stroke = 0x26FFFFFF;
            strokeDp = 0.8f;
        }
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors);
        d.setCornerRadius(radiusPx);
        int strokePx = Math.max(1, a != null ? a.dp(strokeDp) : 1);
        d.setStroke(strokePx, stroke);
        return d;
    }

    /** Subtle iOS translucent horizontal divider between modal title/body/footer regions. */
    static android.view.View createFrostedHairline(MainActivity a) {
        android.view.View line = new android.view.View(a);
        line.setFocusable(false);
        line.setClickable(false);
        GradientDrawable gd =
                new GradientDrawable(
                        GradientDrawable.Orientation.LEFT_RIGHT,
                        new int[] {0x00FFFFFF, 0x30FFFFFF, 0x30FFFFFF, 0x00FFFFFF});
        line.setBackground(gd);
        return line;
    }

    /**
     * iOS Frosted Glass ({@code UIBlurEffectStyleSystemThickMaterialDark}) surface for all TV modal
     * dialogs, drawers, sheets, bubbles, and plugin popups. Falls back safely to a pure static
     * frosted gradient in headless JVM unit tests where {@code a == null}.
     */
    static Drawable createLiquidPanel(MainActivity a, float radiusPx, int tier) {
        if (a != null && a.isTvDevice()) {
            return new TvIosFrostedGlassDrawable(a, radiusPx, tier);
        }
        int[] baseColors;
        int rimColor;
        int specularTop;
        if (tier == TIER_MINIMAL) {
            baseColors = new int[] {0xf61b1f29, 0xfa131720};
            rimColor = 0x54ffffff;
            specularTop = 0;
        } else if (tier == TIER_CINEMA) {
            baseColors = new int[] {0xc6161b26, 0xd810141e};
            rimColor = 0x8affffff;
            specularTop = 0x2cffffff;
        } else {
            baseColors = new int[] {0xd2171c28, 0xe0111520};
            rimColor = 0x74ffffff;
            specularTop = 0x22ffffff;
        }

        GradientDrawable base =
                new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, baseColors);
        base.setCornerRadius(radiusPx);
        int strokePx = Math.max(1, a != null ? a.dp(1) : 1);
        base.setStroke(strokePx, rimColor);
        if (specularTop == 0) {
            return base;
        }

        GradientDrawable highlight =
                new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[] {specularTop, 0x05ffffff, Color.TRANSPARENT});
        highlight.setCornerRadius(Math.max(0f, radiusPx - strokePx));
        LayerDrawable layered = new LayerDrawable(new Drawable[] {base, highlight});
        layered.setLayerInset(1, strokePx, strokePx, strokePx, strokePx);
        return layered;
    }

    /**
     * Borderless soft radial vignette behind the centered playback loader — removes the awkward
     * rectangular outline while preserving speed text readability on bright frames.
     */
    static GradientDrawable framelessLoadingScrim(MainActivity a) {
        GradientDrawable radial = new GradientDrawable();
        radial.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        radial.setGradientCenter(0.5f, 0.5f);
        radial.setGradientRadius(a != null ? a.dp(84) : 168);
        radial.setColors(new int[] {0x74080a10, 0x38080a10, Color.TRANSPARENT});
        return radial;
    }
}
