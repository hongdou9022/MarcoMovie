package com.cloud.movie;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;

/**
 * Day/Night semantic design-token engine and API-graded frost helpers for Android Mobile / Tablet.
 *
 * <p>Core state resolution ({@link #isDarkForConfig(int, int)}, {@link #forState(boolean, int)},
 * {@link #withAlpha(int, int)}, {@link #themeModeLabel(int)}) is pure Java with zero Android
 * runtime calls so JVM unit tests can verify all theme modes and accent presets directly.
 */
final class MobileTheme {
    static final int MODE_SYSTEM = 0;
    static final int MODE_LIGHT = 1;
    static final int MODE_DARK = 2;

    static final int ACCENT_COUNT = 6;

    static final String[] ACCENT_NAMES = {
        "经典蔚蓝", "绯红玫粉", "翡翠青绿", "鸢尾霓紫", "琥珀流金", "石墨雅灰", "珊瑚暖橙", "碧水青黛"
    };

    static final int[] ACCENT_COLORS = {
        0xFF007AFF,
        0xFFFF2D55,
        0xFF10B981,
        0xFF8B5CF6,
        0xFFF59E0B,
        0xFF64748B,
        0xFFF97316,
        0xFF14B8A6
    };

    private static final int UI_MODE_NIGHT_MASK_CONST = 0x30;
    private static final int UI_MODE_NIGHT_YES_CONST = 0x20;

    private MobileTheme() {}

    /** Semantic Day (Daylight Alabaster) & Night (Cinema Obsidian) token palette. */
    static final class Palette {
        final boolean isDark;
        final int bgCanvas;
        final int bgCard;
        final int bgSheet;
        final int bgSubtle;
        final int bgPressed;
        final int textPrimary;
        final int textSecondary;
        final int textTertiary;
        final int hairline;
        final int dockSurface;
        final int dockSurfaceOpaque;
        final int dockStroke;
        final int pillSelectedFill;
        final int pillUnselectedFill;
        final int scrimBackdrop;
        final int handleColor;
        final int accent;
        final int accentSoft;
        final int accentOnFill;
        final int danger;
        final int success;
        final int warning;

        Palette(boolean dark, int accentColor) {
            this.isDark = dark;
            this.accent = accentColor;
            this.accentOnFill = computeAccentOnFill(accentColor);
            this.danger = 0xFFFF3B30;
            this.success = 0xFF10B981;
            this.warning = 0xFFF59E0B;
            if (dark) {
                this.bgCanvas = 0xFF0A0B0E;
                this.bgCard = 0xFF15171E;
                this.bgSheet = 0xFF161922;
                this.bgSubtle = 0xFF20232D;
                this.bgPressed = 0xFF282C38;
                this.textPrimary = 0xFFF3F5F9;
                this.textSecondary = 0xFF949BA8;
                this.textTertiary = 0xFF606775;
                this.hairline = 0x14FFFFFF;
                this.dockSurface = 0xF0151822;
                this.dockSurfaceOpaque = 0xFA151821;
                this.dockStroke = 0x29FFFFFF;
                this.pillSelectedFill = withAlpha(accentColor, 0x33);
                this.pillUnselectedFill = 0xFF20232D;
                this.scrimBackdrop = 0x8A000000;
                this.handleColor = 0x3DFFFFFF;
                this.accentSoft = withAlpha(accentColor, 0x2E);
            } else {
                this.bgCanvas = 0xFFF3F5F9;
                this.bgCard = 0xFFFFFFFF;
                this.bgSheet = 0xFFFFFFFF;
                this.bgSubtle = 0xFFE7EBF2;
                this.bgPressed = 0xFFDFE5EE;
                this.textPrimary = 0xFF11141A;
                this.textSecondary = 0xFF5C6472;
                this.textTertiary = 0xFF8E96A5;
                this.hairline = 0x12000000;
                this.dockSurface = 0xF5FFFFFF;
                this.dockSurfaceOpaque = 0xFCFFFFFF;
                this.dockStroke = 0x1A000000;
                this.pillSelectedFill = withAlpha(accentColor, 0x1F);
                this.pillUnselectedFill = 0xFFE7EBF2;
                this.scrimBackdrop = 0x66000000;
                this.handleColor = 0x2E11141A;
                this.accentSoft = withAlpha(accentColor, 0x1E);
            }
        }
    }

    /** Pure-JVM theme polarity resolver for {@link Configuration#uiMode} and {@link Prefs#THEME_MODE}. */
    static boolean isDarkForConfig(int uiMode, int mode) {
        if (mode == MODE_LIGHT) return false;
        if (mode == MODE_DARK) return true;
        return (uiMode & UI_MODE_NIGHT_MASK_CONST) == UI_MODE_NIGHT_YES_CONST;
    }

    static boolean isDark(Context ctx, int mode) {
        if (mode == MODE_LIGHT) return false;
        if (mode == MODE_DARK) return true;
        if (ctx == null || ctx.getResources() == null) return true;
        Configuration cfg = ctx.getResources().getConfiguration();
        if (cfg == null) return true;
        return isDarkForConfig(cfg.uiMode, mode);
    }

    static boolean isDark(MainActivity a) {
        if (a == null) return true;
        int mode = themeMode(a);
        return isDark(a, mode);
    }

    static int themeMode(MainActivity a) {
        if (a == null) return MODE_SYSTEM;
        int raw = a.mobilePrefs().getInt(Prefs.THEME_MODE, MODE_SYSTEM);
        return raw >= MODE_SYSTEM && raw <= MODE_DARK ? raw : MODE_SYSTEM;
    }

    /** Pure-JVM palette factory for unit tests and runtime lookups. */
    static Palette forState(boolean dark, int accentPreset) {
        return new Palette(dark, Prefs.accentColorForPreset(accentPreset));
    }

    static Palette of(MainActivity a) {
        if (a == null) return forState(true, 0);
        int preset = a.mobilePrefs().getInt(Prefs.ACCENT_PRESET, 0);
        return forState(isDark(a), preset);
    }

    static int withAlpha(int color, int alpha) {
        int clamped = Math.max(0, Math.min(255, alpha));
        return (color & 0x00FFFFFF) | (clamped << 24);
    }

    /**
     * Pure-JVM RGB tonal surface mixer for Android 16 Material 3 Expressive containers: blends
     * {@code tint} into {@code base} by {@code ratio ∈ [0, 1]} while preserving {@code base}'s
     * alpha channel.
     */
    static int blend(int base, int tint, float ratio) {
        float t = Math.max(0f, Math.min(1f, ratio));
        int a = (base >>> 24) & 0xFF;
        int br = (base >> 16) & 0xFF;
        int bg = (base >> 8) & 0xFF;
        int bb = base & 0xFF;
        int tr = (tint >> 16) & 0xFF;
        int tg = (tint >> 8) & 0xFF;
        int tb = tint & 0xFF;
        int r = Math.round(br + (tr - br) * t);
        int g = Math.round(bg + (tg - bg) * t);
        int b = Math.round(bb + (tb - bb) * t);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    /** Preserve the preferred tint where possible on opaque UI surfaces. */
    static int readableText(int ink, int surface) {
        if (com.pilipala.glass.GlassworkMaterial.contrast(ink, surface) >= 4.5) return ink;
        int end =
                com.pilipala.glass.GlassworkMaterial.contrast(0xFFFFFFFF, surface) >= 4.5
                        ? 0xFFFFFFFF
                        : 0xFF000000;
        for (int step = 1; step < 10; step++) {
            int candidate = blend(ink, end, step / 10f);
            if (com.pilipala.glass.GlassworkMaterial.contrast(candidate, surface) >= 4.5) {
                return candidate;
            }
        }
        return end;
    }

    static int computeAccentOnFill(int accentColor) {
        int r = (accentColor >> 16) & 0xFF;
        int g = (accentColor >> 8) & 0xFF;
        int b = accentColor & 0xFF;
        float luma = 0.299f * r + 0.587f * g + 0.114f * b;
        return luma >= 165f ? 0xFF11141A : 0xFFFFFFFF;
    }

    static String themeModeLabel(int mode) {
        switch (mode) {
            case MODE_LIGHT:
                return "浅色日间";
            case MODE_DARK:
                return "深色夜间";
            case MODE_SYSTEM:
            default:
                return "跟随系统";
        }
    }

    static String accentName(int preset) {
        if (preset >= 0 && preset < ACCENT_NAMES.length) {
            return ACCENT_NAMES[preset];
        }
        return ACCENT_NAMES[0];
    }

    /** Borderless card surface using semantic {@code bgCard} (zero stroke). */
    static GradientDrawable cardBg(MainActivity a, float radiusDp) {
        Palette p = of(a);
        GradientDrawable d = new GradientDrawable();
        d.setColor(p.bgCard);
        d.setCornerRadius(a.dp(radiusDp));
        return d;
    }

    /** Borderless subtle surface using semantic {@code bgSubtle} (zero stroke). */
    static GradientDrawable subtleBg(MainActivity a, float radiusDp) {
        Palette p = of(a);
        GradientDrawable d = new GradientDrawable();
        d.setColor(p.bgSubtle);
        d.setCornerRadius(a.dp(radiusDp));
        return d;
    }

    /** Rounded surface with explicit fill and hairline stroke color. */
    static GradientDrawable outlinedBg(
            MainActivity a, int fillColor, int strokeColor, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setCornerRadius(a.dp(radiusDp));
        if (strokeColor != 0) {
            d.setStroke(hairlinePx(a), strokeColor);
        }
        return d;
    }

    /** Borderless pressed-state fill using semantic {@code bgPressed}. */
    static GradientDrawable pressedBg(MainActivity a, float radiusDp) {
        Palette p = of(a);
        GradientDrawable d = new GradientDrawable();
        d.setColor(p.bgPressed);
        d.setCornerRadius(a.dp(radiusDp));
        return d;
    }

    /** Borderless filter/tab pill surface (soft accent tint when selected, {@code bgSubtle} otherwise). */
    static GradientDrawable pillBg(MainActivity a, boolean selected, float radiusDp) {
        Palette p = of(a);
        GradientDrawable d = new GradientDrawable();
        d.setColor(selected ? p.pillSelectedFill : p.pillUnselectedFill);
        d.setCornerRadius(a.dp(radiusDp));
        return d;
    }

    /** Solid accent pill/button surface (zero stroke). */
    static GradientDrawable accentPillBg(MainActivity a, float radiusDp) {
        Palette p = of(a);
        GradientDrawable d = new GradientDrawable();
        d.setColor(p.accent);
        d.setCornerRadius(a.dp(radiusDp));
        return d;
    }

    /**
     * Unified Optical Frosted Chrome surface shared across EVERY floating control in Android Mobile:
     * bottom Dynamic Pill, persistent top-right action capsules across Home / Live / Library, and
     * Detail screen floating controls — guaranteeing 100% material parity with zero fragmentation.
     */
    static GradientDrawable unifiedChromeBg(MainActivity a, boolean overDarkHero, float radiusDp) {
        Palette p = of(a);
        boolean reduced = a.isReducedTransparency();
        int topFill;
        int bottomFill;
        int rimColor;
        if (overDarkHero) {
            if (reduced) {
                topFill = 0xF0151821;
                bottomFill = 0xF511131B;
            } else {
                topFill = 0xB8181B24;
                bottomFill = 0xCC11131B;
            }
            rimColor = 0x30FFFFFF;
        } else if (reduced) {
            topFill = p.dockSurfaceOpaque;
            bottomFill = p.dockSurfaceOpaque;
            rimColor = p.isDark ? 0x29FFFFFF : 0x200F172A;
        } else if (p.isDark) {
            topFill = blend(0xE81C1F29, p.accent, 0.03f);
            bottomFill = blend(0xF212151C, p.accent, 0.02f);
            rimColor = 0x2BFFFFFF;
        } else {
            topFill = 0xF5FFFFFF;
            bottomFill = 0xEEF3F5F9;
            rimColor = 0x1E0F172A;
        }
        GradientDrawable d =
                new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM, new int[] {topFill, bottomFill});
        d.setCornerRadius(a.dp(radiusDp));
        d.setStroke(Math.max(1, Math.round(a.dp(0.75f))), rimColor);
        return d;
    }

    /** Primary icon/text ink over {@link #unifiedChromeBg(MainActivity, boolean, float)}. */
    static int unifiedChromeInk(Palette p, boolean overDarkHero) {
        if (overDarkHero) return 0xF5FFFFFF;
        return p.textPrimary;
    }

    /** Secondary muted ink over {@link #unifiedChromeBg(MainActivity, boolean, float)}. */
    static int unifiedChromeSubInk(Palette p, boolean overDarkHero) {
        if (overDarkHero) return 0xB8E5EAF5;
        return p.textSecondary;
    }

    /** Hairline divider inside a fused {@link #unifiedChromeBg(MainActivity, boolean, float)} capsule. */
    static int unifiedChromeDivider(Palette p, boolean overDarkHero) {
        if (overDarkHero) return 0x2BFFFFFF;
        return p.isDark ? 0x24FFFFFF : 0x1A0F172A;
    }

    /** Inner soft button chip fill inside the bottom Dynamic Pill / top chrome. */
    static GradientDrawable unifiedChromeInnerChipBg(
            MainActivity a, boolean active, boolean overDarkHero, float radiusDp) {
        Palette p = of(a);
        GradientDrawable d = new GradientDrawable();
        if (active) {
            d.setColor(p.accent);
        } else if (overDarkHero) {
            d.setColor(0x22FFFFFF);
        } else {
            d.setColor(p.isDark ? 0x1AFFFFFF : 0x100F172A);
        }
        d.setCornerRadius(a.dp(radiusDp));
        return d;
    }

    /** Persistent top bar backdrop: soft scrim over Hero, seamless transparent at rest, feathered gradient while scrolling. */
    static GradientDrawable unifiedTopBarBackdropBg(MainActivity a, boolean overDarkHero) {
        return unifiedTopBarBackdropBg(a, overDarkHero, true);
    }

    static GradientDrawable unifiedTopBarBackdropBg(
            MainActivity a, boolean overDarkHero, boolean scrolled) {
        Palette p = of(a);
        if (overDarkHero) {
            return new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[] {0xA8080A0F, 0x42080A0F, 0x00080A0F});
        }
        if (!scrolled) {
            return null;
        }
        int top = withAlpha(p.bgCanvas, p.isDark ? 0xF5 : 0xFA);
        int mid = withAlpha(p.bgCanvas, p.isDark ? 0xE6 : 0xF0);
        int fade = withAlpha(p.bgCanvas, 0x00);
        return new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[] {top, mid, fade});
    }

    /**
     * Refined floating Dock / Dynamic Pill surface delegating to {@link #unifiedChromeBg} so bottom
     * chrome and top-right actions share identical optical shading and rim strokes.
     */
    static GradientDrawable dockFrostBg(MainActivity a, float radiusDp) {
        return unifiedChromeBg(a, false, radiusDp);
    }

    /** Sculpted active Search FAB surface with subtle vertical accent sheen and luminous rim. */
    static GradientDrawable dockSearchActiveBg(MainActivity a, float radiusDp) {
        Palette p = of(a);
        int top = blend(p.accent, 0xFFFFFFFF, p.isDark ? 0.14f : 0.08f);
        int bottom = blend(p.accent, 0xFF000000, p.isDark ? 0.14f : 0.08f);
        GradientDrawable d =
                new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM, new int[] {top, bottom});
        d.setCornerRadius(a.dp(radiusDp));
        d.setStroke(Math.max(1, Math.round(a.dp(0.75f))), 0x40FFFFFF);
        return d;
    }

    /**
     * Unified Ceramic (陶瓷) control surface matching {@link MobileDynamicPill}'s satin porcelain
     * (Light) and brushed obsidian (Dark) tactile finish: soft 3-stop gradient + top catchlight
     * sheen + top-lit bevel rim + real HWUI rounded elevation shadow.
     */
    static Drawable ceramicControlBg(MainActivity a, float radiusDp) {
        Palette p = of(a);
        return new CeramicChromeDrawable(p.isDark, false, a.dp(radiusDp), Math.max(1f, a.dp(1.0f)));
    }

    /** Elevated Ceramic popover / bubble card surface for detail route pickers &amp; floating menus. */
    static Drawable ceramicCardBg(MainActivity a, float radiusDp) {
        Palette p = of(a);
        return new CeramicChromeDrawable(p.isDark, true, a.dp(radiusDp), Math.max(1f, a.dp(1.0f)));
    }

    /** Ceramic chip pill inside Ceramic popovers (accent glazed when selected, tactile ceramic otherwise). */
    static GradientDrawable ceramicChipBg(MainActivity a, boolean selected, float radiusDp) {
        Palette p = of(a);
        GradientDrawable d = new GradientDrawable();
        if (selected) {
            d.setColor(p.isDark ? withAlpha(p.accent, 0x36) : withAlpha(p.accent, 0x1D));
            d.setStroke(
                    Math.max(1, Math.round(a.dp(1.0f))),
                    p.isDark ? withAlpha(p.accent, 0x8C) : withAlpha(p.accent, 0x70));
        } else {
            d.setColor(p.isDark ? 0xFF212634 : 0xFFEEF2F8);
            d.setStroke(Math.max(1, Math.round(a.dp(0.75f))), p.isDark ? 0x24FFFFFF : 0x180F172A);
        }
        d.setCornerRadius(a.dp(radiusDp));
        return d;
    }

    /** Primary icon/text ink on {@link #ceramicControlBg(MainActivity, float)}. */
    static int ceramicControlInk(Palette p) {
        return (p != null && p.isDark) ? 0xFFF5F7FA : 0xFF111827;
    }

    /** Secondary chevron/subtitle ink on {@link #ceramicControlBg(MainActivity, float)}. */
    static int ceramicControlSubInk(Palette p) {
        return (p != null && p.isDark) ? 0xFFB8C0D0 : 0xFF4B5563;
    }

    /** Hairline divider inside a Ceramic dual-action capsule. */
    static int ceramicControlDivider(Palette p) {
        return (p != null && p.isDark) ? 0x30FFFFFF : 0x240F172A;
    }

    /** Real HWUI shadow elevation (dp) for floating Ceramic controls. */
    static float ceramicControlElevationDp(Palette p) {
        return (p != null && p.isDark) ? 6f : 4.5f;
    }

    /** Cached GPU shader Ceramic drawable (porcelain Light / obsidian Dark) with zero per-frame allocs. */
    static final class CeramicChromeDrawable extends Drawable {
        private final boolean isDark;
        private final boolean isCardSurface;
        private final float radiusPx;
        private final float strokePx;
        private final Paint basePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint catchPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final RectF insetRect = new RectF();
        private final RectF catchRect = new RectF();

        CeramicChromeDrawable(
                boolean isDark, boolean isCardSurface, float radiusPx, float strokePx) {
            this.isDark = isDark;
            this.isCardSurface = isCardSurface;
            this.radiusPx = radiusPx;
            this.strokePx = Math.max(1f, strokePx);
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(this.strokePx);
            catchPaint.setStyle(Paint.Style.STROKE);
            catchPaint.setStrokeWidth(this.strokePx);
        }

        @Override
        protected void onBoundsChange(Rect b) {
            super.onBoundsChange(b);
            if (b.width() <= 0 || b.height() <= 0) return;
            rect.set(b.left, b.top, b.right, b.bottom);
            float half = strokePx * 0.5f;
            insetRect.set(b.left + half, b.top + half, b.right - half, b.bottom - half);
            float inset2 = strokePx * 1.5f;
            catchRect.set(b.left + inset2, b.top + inset2, b.right - inset2, b.bottom - inset2);

            int[] baseColors;
            if (isDark) {
                baseColors =
                        isCardSurface
                                ? new int[] {0xFC242938, 0xFC1A1E2A, 0xFC131620}
                                : new int[] {0xF4292F40, 0xF51C202D, 0xF8131620};
            } else {
                baseColors =
                        isCardSurface
                                ? new int[] {0xFDFFFFFF, 0xFDF6F8FC, 0xFDEBF0F8}
                                : new int[] {0xFAFFFFFF, 0xF6F3F6FB, 0xF4E3EAF4};
            }
            basePaint.setShader(
                    new LinearGradient(
                            b.left,
                            b.top,
                            b.left + b.width() * 0.35f,
                            b.bottom,
                            baseColors,
                            new float[] {0f, 0.52f, 1f},
                            Shader.TileMode.CLAMP));

            sheenPaint.setShader(
                    new LinearGradient(
                            b.left,
                            b.top,
                            b.left + b.width() * 0.55f,
                            b.top + b.height() * 0.65f,
                            isDark
                                    ? new int[] {0x24FFFFFF, 0x0AFFFFFF, Color.TRANSPARENT}
                                    : new int[] {0x6EFFFFFF, 0x26FFFFFF, Color.TRANSPARENT},
                            new float[] {0f, 0.38f, 1f},
                            Shader.TileMode.CLAMP));

            rimPaint.setShader(
                    new LinearGradient(
                            0f,
                            b.top,
                            0f,
                            b.bottom,
                            isDark ? 0x4CFFFFFF : 0xFFFFFFFF,
                            isDark ? 0x18FFFFFF : 0x2A0F172A,
                            Shader.TileMode.CLAMP));

            catchPaint.setShader(
                    new LinearGradient(
                            b.left,
                            b.top,
                            b.right,
                            b.top,
                            new int[] {
                                Color.TRANSPARENT,
                                isDark ? 0x42FFFFFF : 0xCCFFFFFF,
                                isDark ? 0x20FFFFFF : 0x7AFFFFFF,
                                Color.TRANSPARENT
                            },
                            new float[] {0.06f, 0.30f, 0.70f, 0.94f},
                            Shader.TileMode.CLAMP));
        }

        @Override
        public void draw(Canvas canvas) {
            if (rect.isEmpty()) return;
            float r = Math.min(radiusPx, Math.min(rect.width(), rect.height()) * 0.5f);
            canvas.drawRoundRect(rect, r, r, basePaint);
            canvas.drawRoundRect(rect, r, r, sheenPaint);
            canvas.drawRoundRect(insetRect, r, r, rimPaint);
            canvas.save();
            canvas.clipRect(rect.left, rect.top, rect.right, rect.top + rect.height() * 0.38f);
            float cr = Math.max(1f, r - strokePx);
            canvas.drawRoundRect(catchRect, cr, cr, catchPaint);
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
            sheenPaint.setAlpha(alpha);
            rimPaint.setAlpha(alpha);
            catchPaint.setAlpha(alpha);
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

    /** Ultra-fine {@code 0.5dp} pixel width (at least {@code 1px}). */
    static int hairlinePx(MainActivity a) {
        float density =
                a != null && a.getResources() != null
                        ? a.getResources().getDisplayMetrics().density
                        : 2f;
        return Math.max(1, Math.round(density * 0.5f));
    }

    /** Enables API 31+ hardware window background/behind blur safely; no-op on API 23-30. */
    static void applyWindowBlurIfSupported(
            Window window, boolean reducedTransparency, int radiusPx) {
        if (window == null || Build.VERSION.SDK_INT < 31) return;
        try {
            WindowManager.LayoutParams attrs = window.getAttributes();
            if (reducedTransparency || radiusPx <= 0) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
                window.setBackgroundBlurRadius(0);
                if (attrs != null) {
                    attrs.setBlurBehindRadius(0);
                    window.setAttributes(attrs);
                }
            } else {
                window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
                window.setBackgroundBlurRadius(radiusPx);
                if (attrs != null) {
                    attrs.setBlurBehindRadius(radiusPx);
                    window.setAttributes(attrs);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** Applies or clears API 31+ GPU {@link RenderEffect} blur on a target view safely. */
    static void applyViewBlurIfSupported(View target, boolean reducedTransparency, float radiusPx) {
        if (target == null || Build.VERSION.SDK_INT < 31) return;
        try {
            if (reducedTransparency || radiusPx <= 0f) {
                target.setRenderEffect(null);
            } else {
                target.setRenderEffect(
                        RenderEffect.createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP));
            }
        } catch (Throwable ignored) {
        }
    }
}
