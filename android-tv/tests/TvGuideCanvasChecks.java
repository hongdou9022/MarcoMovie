// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import android.graphics.Canvas;
import android.os.SystemClock;
import java.util.Locale;

/** Execute the production drawing code at each animation step, including reduced motion. */
public final class TvGuideCanvasChecks {
    private static void expect(boolean ok, String context) {
        if (!ok) throw new AssertionError(context);
    }

    public static void main(String[] args) {
        int frames = 0;
        for (boolean zh : new boolean[] {true, false}) {
            String[] expected =
                    zh
                            ? new String[] {"扫码登录", "连接并保存", "网站订阅", "网盘与账号", "网站"}
                            : new String[] {
                                "Scan to sign in",
                                "Connect & Save",
                                "Website",
                                "Drives & Accounts",
                                "Website"
                            };
            TvGuideDemoView view = new TvGuideDemoView(null, zh);
            for (int i = 0; i < TvSetupGuide.COUNT; i++) {
                TvSetupGuide.Page page = TvSetupGuide.page(i);
                String copy = page.eyebrow(zh) + page.title(zh) + page.summary(zh);
                for (int step = 0; step < page.stepCount(); step++) copy += page.stepText(zh, step);
                for (int step = -1; step < page.stepCount(); step++) {
                    view.setPage(page, step >= 0);
                    SystemClock.now += (step < 0 ? 5 : step) * TvSetupGuide.DEMO_STEP_MS;
                    Canvas canvas = new Canvas();
                    view.onDraw(canvas);
                    expect(canvas.labels.contains(expected[i]), page + " " + canvas.labels);
                    expect(
                            canvas.labels.contains(page.stepText(zh, Math.max(0, step))),
                            canvas.labels.toString());
                    String text = (copy + canvas.labels).toLowerCase(Locale.ROOT);
                    for (String stale :
                            new String[] {
                                "webdav",
                                "导入",
                                "import",
                                "m3u",
                                "隐私空间",
                                "privacy",
                                "ai 助手",
                                "ai assistant",
                                "订阅提供的网盘",
                                "subscription drive"
                            }) {
                        expect(!text.contains(stale), text);
                    }
                    frames++;
                }
            }
        }
        System.out.println("PASS TvGuideCanvasChecks (" + frames + " frames)");
    }
}
