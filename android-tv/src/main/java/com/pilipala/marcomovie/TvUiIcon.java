// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.widget.TextView;
import java.lang.ref.WeakReference;

/**
 * Pure Canvas vector icon drawable for Android TV buttons and badges.
 *
 * <p>Avoids system font dependencies for Unicode symbols (such as {@code ►}, {@code ⇄}, {@code ♡},
 * {@code ▤}, {@code ⊞}, {@code ▾}, {@code 🔍}) that frequently render as missing-glyph boxes on
 * Android 6–8 TV firmware. Dynamically tracks the attached {@link TextView}'s current text color so
 * focus, selection, and disabled transitions stay synchronized automatically.
 */
final class TvUiIcon extends Drawable {
    enum Kind {
        PLAY,
        HEART_OUTLINE,
        HEART_FILLED,
        SWAP,
        MORE_DOTS,
        GRID_COMPACT,
        GRID_CARDS,
        SEARCH,
        SORT_ASC,
        SORT_DESC,
        SEASONS,
        WAREHOUSE,
        CLOSE,
        CHECK,
        CHEVRON_DOWN,
        CHEVRON_UP,
        CHEVRON_LEFT,
        CHEVRON_RIGHT,
        STAR,
        FOLDER,
        CLOUD,
        FILM,
        REFRESH,
        WARNING,
        BOLT,
        LOCK_OPEN
    }

    private final WeakReference<TextView> ownerRef;
    private final Kind kind;
    private final int sizePx;
    private final float strokePx;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();
    private int fallbackColor = Color.WHITE;
    private int alphaOverride = 255;

    TvUiIcon(TextView owner, Kind kind, int sizePx, float strokePx) {
        this.ownerRef = owner != null ? new WeakReference<>(owner) : null;
        this.kind = kind == null ? Kind.PLAY : kind;
        this.sizePx = Math.max(8, sizePx);
        this.strokePx = Math.max(1.2f, strokePx);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        setBounds(0, 0, this.sizePx, this.sizePx);
    }

    static void attach(
            MainActivity a, TextView view, Kind startKind, Kind endKind, int sizeDp, int padDp) {
        if (view == null) return;
        float density =
                a != null && a.getResources() != null
                        ? Math.max(1f, a.getResources().getDisplayMetrics().density)
                        : 2f;
        int sizePx = Math.max(10, Math.round(sizeDp * density));
        float strokePx = Math.max(1.4f, 1.55f * density);
        Drawable start = startKind != null ? new TvUiIcon(view, startKind, sizePx, strokePx) : null;
        Drawable end = endKind != null ? new TvUiIcon(view, endKind, sizePx, strokePx) : null;
        view.setCompoundDrawablesRelative(start, null, end, null);
        view.setCompoundDrawablePadding(Math.max(2, Math.round(padDp * density)));
    }

    static void attach(MainActivity a, TextView view, Kind startKind, int sizeDp, int padDp) {
        attach(a, view, startKind, null, sizeDp, padDp);
    }

    static void clear(TextView view) {
        if (view == null) return;
        view.setCompoundDrawablesRelative(null, null, null, null);
    }

    /**
     * Strips fragile leading/trailing Unicode symbol glyphs (that become tofu boxes on Android 6
     * TV fonts) while keeping readable CJK/ASCII label text intact.
     */
    static String stripSymbolGlyphs(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        while (!s.isEmpty() && isSymbolDecorChar(s, 0)) {
            int cp = s.codePointAt(0);
            s = s.substring(Character.charCount(cp)).trim();
        }
        while (!s.isEmpty()) {
            int lastIdx = s.offsetByCodePoints(s.length(), -1);
            if (!isSymbolDecorChar(s, lastIdx)) break;
            s = s.substring(0, lastIdx).trim();
        }
        return s;
    }

    private static boolean isSymbolDecorChar(String s, int index) {
        int cp = s.codePointAt(index);
        if (cp == 0xFE0F || cp == 0xFE0E) return true; // variation selectors
        if (cp >= 0x1F300 && cp <= 0x1FAFF) return true; // emoji blocks
        switch (cp) {
            case '►':
            case '▶':
            case '◀':
            case '▸':
            case '▾':
            case '▴':
            case '⌄':
            case '⌃':
            case '‹':
            case '›':
            case '⇄':
            case '↑':
            case '↓':
            case '♡':
            case '♥':
            case '★':
            case '☆':
            case '⋯':
            case '▤':
            case '⊞':
            case '☰':
            case '⌂':
            case '✕':
            case '✓':
            case '⚠':
            case '⚡':
            case '✨':
                return true;
            default:
                return false;
        }
    }

    @Override
    public int getIntrinsicWidth() {
        return sizePx;
    }

    @Override
    public int getIntrinsicHeight() {
        return sizePx;
    }

    @Override
    public void draw(Canvas c) {
        Rect b = getBounds();
        int w = b.width();
        int h = b.height();
        if (w <= 0 || h <= 0) return;

        TextView owner = ownerRef != null ? ownerRef.get() : null;
        int baseColor = owner != null ? owner.getCurrentTextColor() : fallbackColor;
        int combinedAlpha = (Color.alpha(baseColor) * alphaOverride) / 255;
        int color =
                Color.argb(
                        combinedAlpha,
                        Color.red(baseColor),
                        Color.green(baseColor),
                        Color.blue(baseColor));
        paint.setColor(color);
        paint.setStrokeWidth(strokePx);

        float l = b.left;
        float t = b.top;
        float s = Math.min(w, h);
        float ox = l + (w - s) * 0.5f;
        float oy = t + (h - s) * 0.5f;

        path.rewind();
        switch (kind) {
            case PLAY:
                paint.setStyle(Paint.Style.FILL);
                path.moveTo(ox + s * 0.24f, oy + s * 0.16f);
                path.lineTo(ox + s * 0.84f, oy + s * 0.50f);
                path.lineTo(ox + s * 0.24f, oy + s * 0.84f);
                path.close();
                c.drawPath(path, paint);
                break;

            case HEART_OUTLINE:
            case HEART_FILLED:
                paint.setStyle(kind == Kind.HEART_FILLED ? Paint.Style.FILL : Paint.Style.STROKE);
                buildHeartPath(path, ox, oy, s);
                c.drawPath(path, paint);
                break;

            case SWAP:
                paint.setStyle(Paint.Style.STROKE);
                // Top right-pointing arrow
                path.moveTo(ox + s * 0.16f, oy + s * 0.34f);
                path.lineTo(ox + s * 0.82f, oy + s * 0.34f);
                path.moveTo(ox + s * 0.64f, oy + s * 0.18f);
                path.lineTo(ox + s * 0.82f, oy + s * 0.34f);
                path.lineTo(ox + s * 0.64f, oy + s * 0.50f);
                // Bottom left-pointing arrow
                path.moveTo(ox + s * 0.84f, oy + s * 0.68f);
                path.lineTo(ox + s * 0.18f, oy + s * 0.68f);
                path.moveTo(ox + s * 0.36f, oy + s * 0.52f);
                path.lineTo(ox + s * 0.18f, oy + s * 0.68f);
                path.lineTo(ox + s * 0.36f, oy + s * 0.84f);
                c.drawPath(path, paint);
                break;

            case MORE_DOTS:
                paint.setStyle(Paint.Style.FILL);
                float r = Math.max(1.6f, s * 0.105f);
                float cy = oy + s * 0.50f;
                c.drawCircle(ox + s * 0.20f, cy, r, paint);
                c.drawCircle(ox + s * 0.50f, cy, r, paint);
                c.drawCircle(ox + s * 0.80f, cy, r, paint);
                break;

            case GRID_COMPACT:
                paint.setStyle(Paint.Style.STROKE);
                float cr = Math.max(1.2f, s * 0.10f);
                rect.set(ox + s * 0.14f, oy + s * 0.16f, ox + s * 0.44f, oy + s * 0.44f);
                c.drawRoundRect(rect, cr, cr, paint);
                rect.set(ox + s * 0.56f, oy + s * 0.16f, ox + s * 0.86f, oy + s * 0.44f);
                c.drawRoundRect(rect, cr, cr, paint);
                rect.set(ox + s * 0.14f, oy + s * 0.56f, ox + s * 0.44f, oy + s * 0.84f);
                c.drawRoundRect(rect, cr, cr, paint);
                rect.set(ox + s * 0.56f, oy + s * 0.56f, ox + s * 0.86f, oy + s * 0.84f);
                c.drawRoundRect(rect, cr, cr, paint);
                break;

            case GRID_CARDS:
                paint.setStyle(Paint.Style.STROKE);
                float cardR = Math.max(1.4f, s * 0.11f);
                rect.set(ox + s * 0.14f, oy + s * 0.18f, ox + s * 0.86f, oy + s * 0.46f);
                c.drawRoundRect(rect, cardR, cardR, paint);
                rect.set(ox + s * 0.14f, oy + s * 0.56f, ox + s * 0.86f, oy + s * 0.84f);
                c.drawRoundRect(rect, cardR, cardR, paint);
                break;

            case SEARCH:
                paint.setStyle(Paint.Style.STROKE);
                c.drawCircle(ox + s * 0.44f, oy + s * 0.44f, s * 0.27f, paint);
                c.drawLine(ox + s * 0.64f, oy + s * 0.64f, ox + s * 0.86f, oy + s * 0.86f, paint);
                break;

            case SORT_ASC:
                paint.setStyle(Paint.Style.STROKE);
                path.moveTo(ox + s * 0.50f, oy + s * 0.82f);
                path.lineTo(ox + s * 0.50f, oy + s * 0.20f);
                path.moveTo(ox + s * 0.24f, oy + s * 0.44f);
                path.lineTo(ox + s * 0.50f, oy + s * 0.18f);
                path.lineTo(ox + s * 0.76f, oy + s * 0.44f);
                c.drawPath(path, paint);
                break;

            case SORT_DESC:
                paint.setStyle(Paint.Style.STROKE);
                path.moveTo(ox + s * 0.50f, oy + s * 0.18f);
                path.lineTo(ox + s * 0.50f, oy + s * 0.80f);
                path.moveTo(ox + s * 0.24f, oy + s * 0.56f);
                path.lineTo(ox + s * 0.50f, oy + s * 0.82f);
                path.lineTo(ox + s * 0.76f, oy + s * 0.56f);
                c.drawPath(path, paint);
                break;

            case SEASONS:
                paint.setStyle(Paint.Style.STROKE);
                c.drawLine(ox + s * 0.16f, oy + s * 0.26f, ox + s * 0.84f, oy + s * 0.26f, paint);
                c.drawLine(ox + s * 0.16f, oy + s * 0.50f, ox + s * 0.84f, oy + s * 0.50f, paint);
                c.drawLine(ox + s * 0.16f, oy + s * 0.74f, ox + s * 0.66f, oy + s * 0.74f, paint);
                break;

            case WAREHOUSE:
                paint.setStyle(Paint.Style.STROKE);
                path.moveTo(ox + s * 0.14f, oy + s * 0.46f);
                path.lineTo(ox + s * 0.50f, oy + s * 0.16f);
                path.lineTo(ox + s * 0.86f, oy + s * 0.46f);
                path.moveTo(ox + s * 0.24f, oy + s * 0.42f);
                path.lineTo(ox + s * 0.24f, oy + s * 0.84f);
                path.lineTo(ox + s * 0.76f, oy + s * 0.84f);
                path.lineTo(ox + s * 0.76f, oy + s * 0.42f);
                c.drawPath(path, paint);
                break;

            case CLOSE:
                paint.setStyle(Paint.Style.STROKE);
                c.drawLine(ox + s * 0.22f, oy + s * 0.22f, ox + s * 0.78f, oy + s * 0.78f, paint);
                c.drawLine(ox + s * 0.78f, oy + s * 0.22f, ox + s * 0.22f, oy + s * 0.78f, paint);
                break;

            case CHECK:
                paint.setStyle(Paint.Style.STROKE);
                path.moveTo(ox + s * 0.18f, oy + s * 0.52f);
                path.lineTo(ox + s * 0.42f, oy + s * 0.76f);
                path.lineTo(ox + s * 0.84f, oy + s * 0.26f);
                c.drawPath(path, paint);
                break;

            case CHEVRON_DOWN:
                paint.setStyle(Paint.Style.STROKE);
                path.moveTo(ox + s * 0.22f, oy + s * 0.36f);
                path.lineTo(ox + s * 0.50f, oy + s * 0.66f);
                path.lineTo(ox + s * 0.78f, oy + s * 0.36f);
                c.drawPath(path, paint);
                break;

            case CHEVRON_UP:
                paint.setStyle(Paint.Style.STROKE);
                path.moveTo(ox + s * 0.22f, oy + s * 0.64f);
                path.lineTo(ox + s * 0.50f, oy + s * 0.34f);
                path.lineTo(ox + s * 0.78f, oy + s * 0.64f);
                c.drawPath(path, paint);
                break;

            case CHEVRON_LEFT:
                paint.setStyle(Paint.Style.STROKE);
                path.moveTo(ox + s * 0.64f, oy + s * 0.22f);
                path.lineTo(ox + s * 0.34f, oy + s * 0.50f);
                path.lineTo(ox + s * 0.64f, oy + s * 0.78f);
                c.drawPath(path, paint);
                break;

            case CHEVRON_RIGHT:
                paint.setStyle(Paint.Style.STROKE);
                path.moveTo(ox + s * 0.36f, oy + s * 0.22f);
                path.lineTo(ox + s * 0.66f, oy + s * 0.50f);
                path.lineTo(ox + s * 0.36f, oy + s * 0.78f);
                c.drawPath(path, paint);
                break;

            case STAR:
                paint.setStyle(Paint.Style.FILL);
                buildStarPath(path, ox + s * 0.50f, oy + s * 0.52f, s * 0.40f, s * 0.17f);
                c.drawPath(path, paint);
                break;

            case FOLDER:
                paint.setStyle(Paint.Style.STROKE);
                path.moveTo(ox + s * 0.14f, oy + s * 0.24f);
                path.lineTo(ox + s * 0.42f, oy + s * 0.24f);
                path.lineTo(ox + s * 0.50f, oy + s * 0.34f);
                path.lineTo(ox + s * 0.86f, oy + s * 0.34f);
                path.lineTo(ox + s * 0.86f, oy + s * 0.80f);
                path.lineTo(ox + s * 0.14f, oy + s * 0.80f);
                path.close();
                c.drawPath(path, paint);
                break;

            case CLOUD:
                paint.setStyle(Paint.Style.STROKE);
                rect.set(ox + s * 0.14f, oy + s * 0.46f, ox + s * 0.86f, oy + s * 0.78f);
                c.drawRoundRect(rect, s * 0.16f, s * 0.16f, paint);
                c.drawCircle(ox + s * 0.46f, oy + s * 0.42f, s * 0.18f, paint);
                c.drawCircle(ox + s * 0.66f, oy + s * 0.48f, s * 0.13f, paint);
                break;

            case FILM:
                paint.setStyle(Paint.Style.STROKE);
                rect.set(ox + s * 0.14f, oy + s * 0.20f, ox + s * 0.86f, oy + s * 0.80f);
                c.drawRoundRect(rect, s * 0.10f, s * 0.10f, paint);
                paint.setStyle(Paint.Style.FILL);
                path.moveTo(ox + s * 0.42f, oy + s * 0.36f);
                path.lineTo(ox + s * 0.66f, oy + s * 0.50f);
                path.lineTo(ox + s * 0.42f, oy + s * 0.64f);
                path.close();
                c.drawPath(path, paint);
                break;

            case REFRESH:
                paint.setStyle(Paint.Style.STROKE);
                rect.set(ox + s * 0.18f, oy + s * 0.18f, ox + s * 0.82f, oy + s * 0.82f);
                c.drawArc(rect, -60f, 290f, false, paint);
                path.moveTo(ox + s * 0.76f, oy + s * 0.16f);
                path.lineTo(ox + s * 0.80f, oy + s * 0.36f);
                path.lineTo(ox + s * 0.60f, oy + s * 0.34f);
                c.drawPath(path, paint);
                break;

            case WARNING:
                paint.setStyle(Paint.Style.STROKE);
                path.moveTo(ox + s * 0.50f, oy + s * 0.16f);
                path.lineTo(ox + s * 0.86f, oy + s * 0.82f);
                path.lineTo(ox + s * 0.14f, oy + s * 0.82f);
                path.close();
                c.drawPath(path, paint);
                c.drawLine(ox + s * 0.50f, oy + s * 0.40f, ox + s * 0.50f, oy + s * 0.60f, paint);
                paint.setStyle(Paint.Style.FILL);
                c.drawCircle(ox + s * 0.50f, oy + s * 0.71f, Math.max(1.2f, s * 0.055f), paint);
                break;

            case BOLT:
                paint.setStyle(Paint.Style.FILL);
                path.moveTo(ox + s * 0.56f, oy + s * 0.12f);
                path.lineTo(ox + s * 0.22f, oy + s * 0.54f);
                path.lineTo(ox + s * 0.48f, oy + s * 0.54f);
                path.lineTo(ox + s * 0.42f, oy + s * 0.88f);
                path.lineTo(ox + s * 0.78f, oy + s * 0.44f);
                path.lineTo(ox + s * 0.52f, oy + s * 0.44f);
                path.close();
                c.drawPath(path, paint);
                break;

            case LOCK_OPEN:
                paint.setStyle(Paint.Style.STROKE);
                rect.set(ox + s * 0.22f, oy + s * 0.46f, ox + s * 0.78f, oy + s * 0.84f);
                c.drawRoundRect(rect, s * 0.10f, s * 0.10f, paint);
                rect.set(ox + s * 0.32f, oy + s * 0.16f, ox + s * 0.68f, oy + s * 0.50f);
                c.drawArc(rect, 180f, 150f, false, paint);
                break;
        }
    }

    private static void buildHeartPath(Path p, float ox, float oy, float s) {
        p.moveTo(ox + s * 0.50f, oy + s * 0.82f);
        p.cubicTo(
                ox + s * 0.14f,
                oy + s * 0.58f,
                ox + s * 0.12f,
                oy + s * 0.22f,
                ox + s * 0.32f,
                oy + s * 0.20f);
        p.cubicTo(
                ox + s * 0.42f,
                oy + s * 0.19f,
                ox + s * 0.48f,
                oy + s * 0.26f,
                ox + s * 0.50f,
                oy + s * 0.33f);
        p.cubicTo(
                ox + s * 0.52f,
                oy + s * 0.26f,
                ox + s * 0.58f,
                oy + s * 0.19f,
                ox + s * 0.68f,
                oy + s * 0.20f);
        p.cubicTo(
                ox + s * 0.88f,
                oy + s * 0.22f,
                ox + s * 0.86f,
                oy + s * 0.58f,
                ox + s * 0.50f,
                oy + s * 0.82f);
        p.close();
    }

    private static void buildStarPath(Path p, float cx, float cy, float outerR, float innerR) {
        for (int i = 0; i < 10; i++) {
            double angle = Math.toRadians(-90.0 + i * 36.0);
            float r = (i % 2 == 0) ? outerR : innerR;
            float x = cx + (float) (Math.cos(angle) * r);
            float y = cy + (float) (Math.sin(angle) * r);
            if (i == 0) p.moveTo(x, y);
            else p.lineTo(x, y);
        }
        p.close();
    }

    @Override
    public void setAlpha(int alpha) {
        alphaOverride = Math.max(0, Math.min(255, alpha));
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        paint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
