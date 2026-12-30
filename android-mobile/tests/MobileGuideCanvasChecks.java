// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie;

import android.content.Context;
import android.graphics.Canvas;
import android.view.MotionEvent;
import android.view.View;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public final class MobileGuideCanvasChecks {
    private static int frames;

    private static void expect(boolean ok, Object context) {
        if (!ok) throw new AssertionError(context);
    }

    private static Canvas draw(View v, boolean zh) {
        Canvas c = new Canvas();
        c.w = v.w;
        c.h = v.h;
        v.draw(c);
        String text = c.labels.toString().toLowerCase(Locale.ROOT);
        for (String stale :
                new String[] {
                    "隐私空间", "privacy", "webdav", "自有片源", "import", "导入", "ai 助手", "ai assistant"
                }) {
            expect(!text.contains(stale), text);
        }
        if (!zh) expect(!text.matches(".*[一-鿿].*"), text);
        frames++;
        return c;
    }

    private static void checkDock(View v, boolean zh, boolean dark) throws Exception {
        String[][] english = {
            {"Switch source", "Manage sources", "Back to top"},
            {"Guide settings", "Refresh channels"},
            {"Watch history", "Favorites", "Downloads"},
            {dark ? "Use light mode" : "Use dark mode", "Use floating pill", "Playback & quality"}
        };
        Field hovered = v.getClass().getDeclaredField("hoveredQuickIdx");
        hovered.setAccessible(true);
        for (int tab = 0; tab < 4; tab++) {
            List<String> expected = new ArrayList<>();
            for (MobileRootShell.DockQuickAction action : MobileRootShell.quickActionsForTab(tab))
                expected.add(MobileRootShell.classicLabel(action, dark));
            expect(expected.size() == english[tab].length, expected);
            if (!zh) expected = Arrays.asList(english[tab]);
            Canvas dock = draw(v, zh);
            // Touch actual painted tab centers, then drag over each visible row.
            v.onTouchEvent(new MotionEvent(0, dock.xs.get(tab), dock.ys.get(tab)));
            Canvas menu = draw(v, zh);
            expect(menu.labels.subList(4, menu.labels.size() - 1).equals(expected), menu.labels);
            for (int row = 0; row < expected.size(); row++) {
                v.onTouchEvent(new MotionEvent(2, menu.xs.get(4 + row), menu.ys.get(4 + row)));
                expect(hovered.getInt(v) == row, expected.get(row));
            }
            v.onTouchEvent(new MotionEvent(1, 0, 0));
        }
    }

    public static void main(String[] args) throws Exception {
        Constructor<?> palette =
                Class.forName(OnboardingScreen.class.getName() + "$Palette")
                        .getDeclaredConstructor(boolean.class, int.class);
        palette.setAccessible(true);
        Class<?> view = Class.forName(OnboardingScreen.class.getName() + "$LinearPlaygroundView");
        Constructor<?> factory =
                view.getDeclaredConstructor(
                        Context.class,
                        int.class,
                        palette.getDeclaringClass(),
                        boolean.class,
                        boolean.class,
                        Runnable.class);
        factory.setAccessible(true);
        java.lang.reflect.Method start = view.getDeclaredMethod("start");
        start.setAccessible(true);
        for (boolean zh : new boolean[] {true, false}) {
            for (int width : new int[] {196, 276, 756}) {
                for (int act = 0; act < OnboardingScreen.ACT_COUNT; act++) {
                    View v =
                            (View)
                                    factory.newInstance(
                                            new Context(),
                                            act,
                                            palette.newInstance(width == 756, 0xff007aff),
                                            zh,
                                            true,
                                            null);
                    v.w = width;
                    v.h = width == 756 ? 440 : 240;
                    start.invoke(v);
                    Canvas first = draw(v, zh);
                    if (act == 0) {
                        expect(
                                first.labels.contains(zh ? "CloudTV · 网站订阅" : "CloudTV · Website"),
                                first.labels);
                        v.onTouchEvent(new MotionEvent(1, 80, 100));
                        Canvas loaded = draw(v, zh);
                        expect(
                                loaded.labels.contains(zh ? "演示 · 线路已载入" : "Demo · Catalog loaded"),
                                loaded.labels);
                        v.onTouchEvent(new MotionEvent(1, 80, 100));
                        expect(draw(v, zh).labels.equals(first.labels), "Reset demo");
                    } else if (act == 2) checkDock(v, zh, width == 756);
                }
            }
        }
        System.out.println("PASS MobileGuideCanvasChecks (" + frames + " frames)");
    }
}
