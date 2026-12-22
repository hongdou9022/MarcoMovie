// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.View;

/** Non-interactive linework: no views resembling live inputs, no QR payload and no I/O. */
final class TvGuideDemoView extends View {
    private static final int FOIL = 0xffe7c8b1;
    private static final int SILVER = 0xffe4dfe0;
    private static final int GREY = 0xffbdb5b8;
    private static final int WIRE = 0xff76656b;
    private static final Typeface REGULAR = Typeface.create("sans-serif", Typeface.NORMAL);
    private static final Typeface BOLD = Typeface.create("sans-serif", Typeface.BOLD);
    private static final RadialGradient SCRIM = stageShadow();

    private static RadialGradient stageShadow() {
        RadialGradient gradient =
                new RadialGradient(
                        0f,
                        0f,
                        1f,
                        new int[] {0xef111014, 0xcc161216, 0x00101014},
                        new float[] {0f, .49f, 1f},
                        Shader.TileMode.CLAMP);
        Matrix ellipse = new Matrix();
        ellipse.setScale(220f, 150f);
        ellipse.postTranslate(220f, 150f);
        gradient.setLocalMatrix(ellipse);
        return gradient;
    }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final boolean zh;
    private TvSetupGuide.Page page = TvSetupGuide.Page.SUBSCRIPTION;
    private boolean play;
    private long startTime;

    TvGuideDemoView(Context context, boolean zh) {
        super(context);
        this.zh = zh;
        setFocusable(false);
        setClickable(false);
        setEnabled(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void setPage(TvSetupGuide.Page page, boolean play) {
        this.page = page;
        this.play = play;
        startTime = SystemClock.uptimeMillis();
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        float scale = Math.min(getWidth() / 440f, getHeight() / 300f);
        if (scale <= 0f) return;
        c.save();
        c.translate((getWidth() - 440f * scale) * .5f, (getHeight() - 300f * scale) * .5f);
        c.scale(scale, scale);
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(SCRIM);
        c.drawRect(0, 0, 440, 300, paint);
        paint.setShader(null);
        long elapsed = Math.max(0L, SystemClock.uptimeMillis() - startTime);
        int phase = play ? TvSetupGuide.demoStep(elapsed, page.stepCount()) : 0;
        float progress = play ? Math.min(1f, (elapsed % TvSetupGuide.DEMO_STEP_MS) / 390f) : 1f;
        float settle =
                phase == page.stepCount() - 1 && elapsed >= phase * TvSetupGuide.DEMO_STEP_MS + 400L
                        ? 1f
                        : progress;
        text(c, zh ? "操作示意  ·  不可操作" : "GUIDE  ·  DISPLAY ONLY", 32, 31, 192, 13, FOIL, true);
        switch (page) {
            case SUBSCRIPTION:
                scan(c, phase, settle);
                break;
            case EMBY:
                address(c, phase, settle);
                break;
            case LIVE:
                channels(c, phase, settle);
                break;
            case NETDISK:
                drives(c, phase, settle);
                break;
            case WEBDAV:
                sync(c, phase, settle);
                break;
        }
        for (int i = 0; i < page.stepCount(); i++) {
            fill(i == phase ? FOIL : WIRE);
            c.drawCircle(32 + 13 * i, 273, i == phase ? 3.1f : 2.0f, paint);
        }
        String phaseLabel = page.stepText(zh, phase);
        text(c, phaseLabel, 84, 279, 322, 12, SILVER, false);
        c.restore();
        if (play
                && elapsed < TvSetupGuide.DEMO_STEP_MS * (page.stepCount() - 1) + 430L
                && isShown()
                && hasWindowFocus()) {
            postInvalidateDelayed(progress < 1f ? 28L : 100L);
        }
    }

    private void scan(Canvas c, int phase, float progress) {
        line(c, 173, 148, 281, 148, WIRE, 1);
        dot(c, 180 + 87 * progress, 148, phase > 0 ? FOIL : WIRE);
        rect(c, 39, 100, 173, 193, 10, WIRE, 1.6f, false);
        line(c, 85, 203, 129, 203, WIRE, 1.6f);
        text(c, zh ? "导入订阅" : "Import", 60, 150, 93, 15, SILVER, true);
        rect(c, 280, 60, 352, 224, 17, SILVER, 1.65f, false);
        line(c, 304, 70, 328, 70, WIRE, 2);
        line(c, 305, 214, 327, 214, WIRE, 1.4f);
        scanner(c, 297, 109, 335, 152, SILVER);
        // Open viewfinder corners and a single line, never finder tiles or a scannable matrix.
        line(c, 304, 119 + 25 * progress, 328, 119 + 25 * progress, phase >= 1 ? FOIL : WIRE, 1.5f);
        text(c, zh ? "仅示意 · 非二维码" : "NOT A QR CODE", 252, 246, 145, 11, GREY, false);
        if (phase == 0) focus(c, 50, 129, 162, 162, progress);
        else if (phase == 1) focus(c, 273, 53, 359, 231, progress);
        else focus(c, 289, 100, 343, 160, progress);
    }

    private void address(Canvas c, int phase, float progress) {
        text(
                c,
                zh ? "片库视图  /  媒体库" : "Library View  /  Media Libraries",
                53,
                76,
                298,
                16,
                SILVER,
                true);
        rule(c, 53, 94, 387, WIRE);
        text(c, zh ? "服务器地址" : "Server address", 55, 143, 170, 13, GREY, false);
        rect(c, 54, 153, 383, 190, 9, WIRE, 1.3f, false);
        float end = phase == 0 ? 98f : 97 + 113 * progress;
        line(c, 71, 172, end, 172, phase == 0 ? WIRE : SILVER, 2.1f);
        if (phase == 1) line(c, end + 8, 163, end + 8, 181, FOIL, 1.4f);
        text(c, zh ? "连接并保存" : "Connect & Save", 247, 227, 138, 15, SILVER, true);
        if (phase == 0) focus(c, 41, 56, 316, 88, progress);
        else if (phase == 1) focus(c, 48, 147, 389, 196, progress);
        else focus(c, 235, 203, 389, 241, progress);
    }

    private void channels(Canvas c, int phase, float progress) {
        text(c, zh ? "更多" : "More", 39, 75, 123, 16, SILVER, true);
        file(c, 65, 112, SILVER);
        text(c, "M3U / TXT / JSON", 42, 228, 164, 13, GREY, true);
        line(c, 136, 158, 221, 158, WIRE, 1);
        dot(c, 145 + 62 * progress, 158, phase > 0 ? FOIL : WIRE);
        text(c, zh ? "示例频道" : "Sample channels", 248, 88, 145, 14, GREY, true);
        for (int i = 0; i < 3; i++) {
            int y = 120 + i * 36;
            text(c, "0" + (i + 1), 251, y + 11, 35, 12, SILVER, false);
            line(c, 284, y + 6, 352 - i * 13, y + 6, SILVER, 2);
            line(c, 284, y + 15, 330 - i * 7, y + 15, WIRE, 1);
        }
        if (phase == 0) focus(c, 30, 51, 114, 90, progress);
        else if (phase == 1) focus(c, 38, 101, 161, 241, progress);
        else focus(c, 239, 113, 380, 142, progress);
    }

    private void drives(Canvas c, int phase, float progress) {
        text(c, zh ? "网盘与账号" : "Drives & Accounts", 47, 76, 186, 16, SILVER, true);
        rule(c, 45, 94, 390, WIRE);
        folder(c, 76, 133, phase == 1 ? FOIL : SILVER);
        folder(c, 269, 133, phase == 2 ? FOIL : SILVER);
        text(c, zh ? "订阅提供的网盘" : "Subscription drive", 49, 209, 143, 14, SILVER, true);
        text(c, zh ? "单独挂载 AList" : "Mount AList", 241, 209, 145, 14, SILVER, true);
        line(c, 211, 124, 211, 211, WIRE, 1);
        if (phase == 0) focus(c, 35, 50, 221, 89, progress);
        else if (phase == 1) focus(c, 40, 112, 183, 222, progress);
        else focus(c, 233, 112, 381, 222, progress);
    }

    private void sync(Canvas c, int phase, float progress) {
        text(c, zh ? "多端网络同步" : "Multi-device Sync", 46, 79, 275, 16, SILVER, true);
        rule(c, 44, 95, 395, WIRE);
        rect(c, 52, 125, 154, 183, 9, SILVER, 1.6f, false);
        line(c, 83, 193, 124, 193, WIRE, 1.6f);
        text(c, zh ? "电视" : "TV", 89, 163, 50, 14, SILVER, true);
        rect(c, 295, 125, 389, 183, 10, SILVER, 1.6f, false);
        text(c, "WebDAV", 309, 163, 68, 14, SILVER, true);
        line(c, 163, 147, 280, 147, phase > 0 ? FOIL : WIRE, 1.3f);
        line(c, 163, 162, 280, 162, phase > 0 ? FOIL : WIRE, 1.3f);
        line(c, 280, 147, 272, 142, FOIL, 1.5f);
        line(c, 163, 162, 171, 167, FOIL, 1.5f);
        if (phase > 0) dot(c, 165 + 108 * progress, 147, FOIL);
        text(c, zh ? "观看进度   /   收藏" : "Progress   /   Favorites", 129, 227, 215, 15, GREY, true);
        if (phase == 0) focus(c, 34, 53, 229, 91, progress);
        else if (phase == 1) focus(c, 286, 117, 398, 190, progress);
        else focus(c, 115, 202, 326, 240, progress);
    }

    private void scanner(Canvas c, float l, float t, float r, float b, int color) {
        for (int i : new int[] {-1, 1})
            for (int j : new int[] {-1, 1}) {
                float x = i < 0 ? l : r;
                float y = j < 0 ? t : b;
                line(c, x, y, x - 9 * i, y, color, 1.5f);
                line(c, x, y, x, y - 9 * j, color, 1.5f);
            }
    }

    private void file(Canvas c, float x, float y, int color) {
        outline(color, 1.6f);
        path.reset();
        path.moveTo(x, y);
        path.lineTo(x + 35, y);
        path.lineTo(x + 52, y + 16);
        path.lineTo(x + 52, y + 81);
        path.lineTo(x, y + 81);
        path.close();
        c.drawPath(path, paint);
        line(c, x + 35, y, x + 35, y + 16, color, 1.5f);
        line(c, x + 35, y + 16, x + 52, y + 16, color, 1.5f);
        for (int i = 0; i < 3; i++)
            line(c, x + 11, y + 40 + 12 * i, x + 40, y + 40 + 12 * i, WIRE, 1.5f);
    }

    private void folder(Canvas c, float x, float y, int color) {
        outline(color, 1.9f);
        path.reset();
        path.moveTo(x, y + 11);
        path.lineTo(x + 24, y + 11);
        path.lineTo(x + 31, y + 18);
        path.lineTo(x + 66, y + 18);
        path.lineTo(x + 66, y + 52);
        path.lineTo(x, y + 52);
        path.close();
        c.drawPath(path, paint);
        line(c, x + 4, y + 25, x + 62, y + 25, WIRE, 1.2f);
    }

    private void focus(Canvas c, float l, float t, float r, float b, float progress) {
        float pad = 3f * (1f - progress);
        rect(c, l - pad, t - pad, r + pad, b + pad, 13, FOIL, 1.8f, false);
        dot(c, l, t + (b - t) * .5f, FOIL);
    }

    private void rect(
            Canvas c,
            float l,
            float t,
            float r,
            float b,
            float radius,
            int color,
            float thickness,
            boolean solid) {
        TvCompactSetup.ContinuousChrome.build(path, l, t, r, b, radius);
        if (solid) fill(color);
        else outline(color, thickness);
        c.drawPath(path, paint);
    }

    private void rule(Canvas c, float l, float y, float r, int color) {
        line(c, l, y, r, y, color, 1);
    }

    private void line(Canvas c, float x, float y, float nx, float ny, int color, float width) {
        outline(color, width);
        c.drawLine(x, y, nx, ny, paint);
    }

    private void dot(Canvas c, float x, float y, int color) {
        fill(color);
        c.drawCircle(x, y, 2.7f, paint);
    }

    private void text(
            Canvas c,
            String text,
            float x,
            float y,
            float maxW,
            float size,
            int color,
            boolean bold) {
        fill(color);
        paint.setTypeface(bold ? BOLD : REGULAR);
        paint.setTextSize(size);
        float width = paint.measureText(text);
        if (width > maxW) paint.setTextSize(size * maxW / width);
        c.drawText(text, x, y, paint);
    }

    private void fill(int color) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
    }

    private void outline(int color, float width) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(width);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setColor(color);
    }
}
