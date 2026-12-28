// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie;

import android.app.Instrumentation;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Looper;
import com.cloud.movie.DanmuProvider.*;
import com.cloud.movie.DanmuSegmentCache.ActiveSlot;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Offline software Canvas. No Activity, video, network, shared storage or QA app data. */
public final class DanmuProbe extends Instrumentation {
    private int now;
    private boolean playing;
    private final DanmakuView.Clock clock =
            new DanmakuView.Clock() {
                public int position() {
                    return now;
                }

                public boolean playing() {
                    return playing;
                }
            };

    private static final class Overlay extends DanmakuView {
        long delay;

        Overlay(Context context, Clock clock) {
            super(context, clock);
        }

        @Override
        public boolean isAttachedToWindow() {
            return true;
        }

        @Override
        public boolean isShown() {
            return enabled;
        }

        @Override
        public void postInvalidateOnAnimation() {
            delay = 16;
        }

        @Override
        public void postInvalidateDelayed(long ms) {
            delay = ms;
        }
    }

    @Override
    public void onCreate(Bundle args) {
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        try {
            if (Looper.myLooper() == null) Looper.prepare();
            for (int i = 0; i < 3; i++) {
                MobileDanmuCt46Checks.Source source = MobileDanmuCt46Checks.fourthSource(false);
                MobileDanmuProvider p = new MobileDanmuProvider(source);
                result.putString("ct69_" + i + "_0", replay(source, p));
                result.putString("ct69_" + i + "_1", replay(source, p));
            }
            finish(-1, result);
        } catch (Throwable error) {
            StringBuilder detail = new StringBuilder(error.getClass().getSimpleName());
            for (StackTraceElement frame : error.getStackTrace()) {
                if (frame.getClassName().startsWith("com.cloud.movie."))
                    detail.append(" ")
                            .append(frame.getFileName())
                            .append(".")
                            .append(frame.getLineNumber());
            }
            result.putString("ct69_error", detail.toString());
            finish(0, result);
        }
    }

    private String replay(MobileDanmuCt46Checks.Source source, MobileDanmuProvider p)
            throws Exception {
        Bitmap pixels = Bitmap.createBitmap(720, 405, Bitmap.Config.ARGB_8888);
        Bitmap blank = Bitmap.createBitmap(720, 405, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(pixels);
        Set<String> shown = new HashSet<>();
        int first = -1, empty = 0, peak = 0;
        Rect bounds = new Rect();
        now = 0;
        int calls = source.calls, loads = source.loads;
        try (DanmuSegmentCache cache = new DanmuSegmentCache(p, 0);
                Overlay view = new Overlay(getTargetContext(), clock)) {
            view.layout(0, 0, 720, 405);
            view.enabled(true);
            view.attachSegmentCache(cache);
            CancellationToken token = new CancellationToken();
            MatchQuery q = new MatchQuery("嫁金钗", "第4集", 0, 3200);
            long start = System.nanoTime();
            String id = p.matchOrSearch(q, token).get(0).boundEpisodeId;
            long matched = System.nanoTime();
            cache.bindSession(id);
            cache.onPlaybackTick(0, false);
            if (!cache.awaitIdle(8000) || cache.getTotalCachedItemCount() != 1500)
                throw new AssertionError();
            long ready = System.nanoTime();
            // Follow the view's requested wake-ups first. No real video decoder or VSYNC.
            playing = true;
            while (now < 500) {
                view.smoothClock.reset();
                view.delay = 0;
                view.onDraw(canvas);
                if (!pixels.sameAs(blank)) break;
                if (view.delay <= 0) throw new AssertionError();
                now += view.delay;
            }
            int scheduled = now;
            // Independent fixed-cadence replay for comparable density and blank frames.
            playing = false;
            view.onSeekSettled(0);
            for (now = 0; now < 30000; now += 20) {
                pixels.eraseColor(0);
                view.onDraw(canvas);
                if (pixels.sameAs(blank)) {
                    empty += 20;
                    continue;
                }
                if (first < 0) first = now;
                int visible = 0;
                for (ActiveSlot slot : view.layoutEngine.getSlots()) {
                    if (!slot.active) continue;
                    view.paint.getTextBounds(slot.text, 0, slot.text.length(), bounds);
                    if (slot.x + bounds.left >= 720 || slot.x + bounds.right <= 0) continue;
                    if (slot.y + bounds.bottom >= 349) throw new AssertionError();
                    shown.add(slot.id);
                    visible++;
                }
                peak = Math.max(peak, visible);
            }
            view.enabled(false);
            pixels.eraseColor(0);
            view.onDraw(canvas);
            if (!pixels.sameAs(blank)) throw new AssertionError();
            float size = view.paint.getTextSize();
            return String.format(
                    Locale.ROOT,
                    "matchUs=%d readyAfterMatchUs=%d engine=%d loads=%d "
                            + "scheduledMs=%d firstMs=%d unique=%d peak=%d emptyMs=%d size=%.3f stroke=%.3f line=%.3f",
                    (matched - start) / 1000,
                    (ready - matched) / 1000,
                    source.calls - calls,
                    source.loads - loads,
                    scheduled,
                    first,
                    shown.size(),
                    peak,
                    empty,
                    size,
                    view.strokePaint.getStrokeWidth(),
                    size * DanmuSegmentCache.LayoutEngine.LINE_HEIGHT_FACTOR);
        } finally {
            pixels.recycle();
            blank.recycle();
        }
    }
}
