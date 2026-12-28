// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import android.graphics.Canvas;
import android.os.SystemClock;
import java.util.*;

/** Virtual View message queue. All time advances here, never through thread sleeps. */
public final class TvDanmuFrameChecks {
    private static final SortedMap<Integer, List<Runnable>> queue = new TreeMap<>();
    private static final List<Integer> draws = new ArrayList<>();
    private static int now, animations;
    private static boolean playing, dirty;

    public static void invalidate() {
        dirty = true;
    }

    public static void animation() {
        animations++;
    }

    public static boolean post(Runnable action, long delay) {
        queue.computeIfAbsent(now + (int) delay, k -> new ArrayList<>()).add(action);
        return true;
    }

    public static boolean remove(Runnable action) {
        for (List<Runnable> due : queue.values()) due.removeIf(r -> r == action);
        queue.values().removeIf(List::isEmpty);
        return true;
    }

    private static int pending() {
        return queue.values().stream().mapToInt(List::size).sum();
    }

    private static void draw(DanmakuView view) {
        if (!dirty) return;
        dirty = false;
        draws.add(now);
        view.draw(new Canvas());
    }

    private static void until(DanmakuView view, int end) {
        while (!queue.isEmpty() && queue.firstKey() <= end) {
            int next = queue.firstKey();
            SystemClock.advanceUptimeMs(next - now);
            now = next;
            for (Runnable action : queue.remove(next)) action.run();
            draw(view);
        }
        SystemClock.advanceUptimeMs(end - now);
        now = end;
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        DanmakuView.Clock clock =
                new DanmakuView.Clock() {
                    public int position() {
                        return now;
                    }

                    public boolean playing() {
                        return playing;
                    }
                };
        try (DanmakuView view = new DanmakuView(null, clock)) {
            view.layout(0, 0, 1920, 1080);
            view.dispatchAttachedToWindow();
            view.setLegacyItems(
                    Collections.singletonList(
                            new DanmuProvider.DanmuItem("first", 0, 5, 0xffffff, "首条")));
            view.enabled(true);
            draw(view);
            until(view, 100);
            view.onSeekSettled(100);
            draw(view);
            until(view, 600);
            System.out.printf(
                    "TV frames %s pausedDraws=%s pending=%d%n",
                    args.length == 0 ? "current" : args[0], draws, pending());
            if (args.length != 0) return;
            check(
                    draws.equals(Arrays.asList(0, 100, 250, 500)) && pending() == 1,
                    "seek must not start a second paused chain");
            for (int i = 0; i < 100; i++) {
                view.onSeekSettled(now);
                draw(view);
                check(pending() == 1, "only one pending callback");
            }
            playing = true;
            view.invalidate();
            draw(view);
            check(animations == 1 && pending() == 0, "resume cancels paused callback");
            playing = false;
            view.setTimeOffsetMs(-1000);
            draw(view);
            check(pending() == 1, "negative time still polls");
            view.enabled(false);
            check(pending() == 0, "disable removes poll");
            view.enabled(true);
            draw(view);
            view.dispatchDetachedFromWindow();
            check(pending() == 0, "detach removes poll");
            view.dispatchAttachedToWindow();
            view.setTimeOffsetMs(0);
            draw(view);
            check(pending() == 1, "reattach can schedule");
            view.clearAll();
            check(pending() == 0, "clear removes poll");
            view.setLegacyItems(
                    Collections.singletonList(
                            new DanmuProvider.DanmuItem("second", 0, 5, 0xffffff, "换集")));
            view.invalidate();
            draw(view);
            check(pending() == 1, "new episode can schedule");
        }
        check(pending() == 0, "close removes poll");
    }
}
