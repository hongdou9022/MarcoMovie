// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.Presentation;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.FrameLayout;
import com.cloud.movie.DanmuProvider.DanmuItem;
import com.cloud.movie.Draw136Stats.Row;
import com.cloud.movie.Draw136Stats.Window;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/** QA-only, attached mobile overlay. No Activity, player, account, preferences or network fixture. */
public final class Draw136 extends Instrumentation {
    private static final String[] LAYOUTS = {"portrait", "landscape", "tablet", "inline"};
    private static final int[] WIDTHS = {720, 1280, 1536, 720};
    private static final int[] HEIGHTS = {1280, 720, 960, 405};
    private Bundle args;
    private String stage = "init";
    private int windows;
    private Handler main;

    @Override public void onCreate(Bundle in) {
        super.onCreate(in);
        args = in == null ? new Bundle() : in;
        main = new Handler(Looper.getMainLooper());
        start();
    }

    private <T> T ui(Callable<T> call) throws Exception {
        FutureTask<T> task = new FutureTask<>(call);
        if (!main.post(task)) throw new IllegalStateException("main looper");
        return task.get(30, TimeUnit.SECONDS);
    }

    private void line(String message) {
        Bundle b = new Bundle();
        b.putString("stream", "DRAW136 " + message + "\n");
        sendStatus(1, b);
    }

    private JSONArray fixture() throws Exception {
        try (InputStream in = getContext().getAssets().open("ct136-drawm.json");
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) != -1; ) out.write(buf, 0, n);
            return new JSONArray(new String(out.toByteArray(), StandardCharsets.UTF_8));
        }
    }

    private static long ns() { return SystemClock.elapsedRealtimeNanos(); }
    private static int us(long start) { return (int) ((ns() - start) / 1000L); }

    // A real software Canvas. Compare the same clipped rectangle just before and after
    // the production fill call. An outline, a slot or another row's pixels are insufficient.
    private static final class InkCanvas extends Canvas {
        final Bitmap bitmap;
        final Rect bounds = new Rect();
        final IdentityHashMap<String, Row> rows = new IdentityHashMap<>();
        int[] before = new int[4096], after = new int[4096];
        Draw136Stats stats;
        int fills, calls;

        InkCanvas(Bitmap bitmap) {
            super(bitmap);
            this.bitmap = bitmap;
        }

        @Override public void drawText(String text, float x, float y, Paint paint) {
            calls++;
            if (paint.getStyle() != Paint.Style.FILL) {
                super.drawText(text, x, y, paint);
                return;
            }
            fills++;
            Row row = rows.get(text);
            if (row == null) throw new AssertionError("unmapped text");
            if (!stats.needsPixel(row)) {
                super.drawText(text, x, y, paint);
                return;
            }
            paint.getTextBounds(text, 0, text.length(), bounds);
            bounds.offset((int) Math.floor(x), (int) Math.floor(y));
            bounds.inset(-2, -2);
            if (!bounds.intersect(0, 0, bitmap.getWidth(), bitmap.getHeight())) {
                super.drawText(text, x, y, paint);
                return;
            }
            int w = bounds.width(), h = bounds.height(), n = w * h;
            if (before.length < n) {
                before = new int[n];
                after = new int[n];
            }
            bitmap.getPixels(before, 0, w, bounds.left, bounds.top, w, h);
            super.drawText(text, x, y, paint);
            bitmap.getPixels(after, 0, w, bounds.left, bounds.top, w, h);
            for (int i = 0; i < n; i++) {
                if (before[i] != after[i] && (after[i] >>> 24) != 0) {
                    stats.pixel(row);
                    break;
                }
            }
        }
    }

    private final class Surface implements DanmakuView.Clock {
        final int width, height;
        int position;
        VirtualDisplay display;
        ImageReader sink;
        Presentation dialog;
        DanmakuView view;
        InkCanvas canvas;
        int mountUs;

        Surface(int layout) {
            width = WIDTHS[layout];
            height = HEIGHTS[layout];
        }

        @Override public int position() { return position; }
        @Override public boolean playing() { return true; }

        void open() {
            long start = ns();
            Context app = getTargetContext();
            DisplayManager manager = (DisplayManager) app.getSystemService(Context.DISPLAY_SERVICE);
            sink = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
            sink.setOnImageAvailableListener(reader -> {
                try (Image image = reader.acquireLatestImage()) { /* Drain the private display. */ }
            }, main);
            display = manager.createVirtualDisplay("draw136", width, height, 320, sink.getSurface(),
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                            | DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION);
            if (display == null) throw new IllegalStateException("no private display");
            dialog = new Presentation(app, display.getDisplay());
            // Keep normal attachment and visibility callbacks. Only explicit bitmap draws
            // may advance the test clock, including when the UI thread yields between batches.
            FrameLayout host = new FrameLayout(dialog.getContext()) {
                @Override protected void dispatchDraw(Canvas unused) {}
            };
            view = new DanmakuView(dialog.getContext(), this);
            host.addView(view, new FrameLayout.LayoutParams(width, height));
            dialog.setContentView(host);
            dialog.show();
            canvas = new InkCanvas(Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888));
            mountUs = us(start);
        }

        boolean ready() {
            return dialog.isShowing() && view.isAttachedToWindow() && view.isShown()
                    && view.getWidth() == width && view.getHeight() == height;
        }

        void close() {
            if (view != null) view.close();
            if (dialog != null) dialog.dismiss();
            if (canvas != null) canvas.bitmap.recycle();
            if (display != null) display.release();
            if (sink != null) {
                sink.setOnImageAvailableListener(null, null);
                sink.close();
            }
        }
    }

    private static final class Replay {
        final Draw136Stats stats = new Draw136Stats();
        final Surface host;
        final int minute, step;
        final float rate;
        int wall, prepUs, firstDrawUs, firstPixelUs = -1, drawUs, widthError, maxError;
        float fontPx;
        long preparedAt;
        boolean hiddenOK;

        Replay(Surface host, int minute, float rate, int step) {
            this.host = host;
            this.minute = minute;
            this.rate = rate;
            this.step = step;
        }

        void prepare(JSONArray data) throws Exception {
            DanmakuView view = host.view;
            InkCanvas canvas = host.canvas;
            preparedAt = ns();
            canvas.stats = stats;
            canvas.rows.clear();
            canvas.calls = canvas.fills = 0;
            List<DanmuItem> items = new ArrayList<>();
            for (int i = 0; i < data.length(); i++) {
                JSONArray values = data.getJSONArray(i);
                Row row = stats.add(values.getInt(0), values.getInt(1), values.getInt(2) == 1);
                canvas.rows.put(row.text, row);
                items.add(new DanmuItem(Integer.toString(i), minute * 60000L + row.time,
                        1, 0xffffff, row.text));
            }
            host.position = minute * 60000;
            view.onSeekInitiated();
            DanmuSettingsPanel.DanmuConfig.Builder cfg = DanmuSettingsPanel.DanmuConfig.defaults(false).toBuilder();
            cfg.enabled = true;
            cfg.blockRules = Collections.singletonList("乙");
            view.applyConfig(cfg.build());
            view.setLegacyItems(items);
            view.setPlaySpeed(rate);
            view.onSeekSettled(host.position);
            prepUs = us(preparedAt);
        }

        boolean batch() {
            if (!host.ready()) throw new AssertionError("overlay not attached or incorrectly sized");
            long start = ns();
            InkCanvas canvas = host.canvas;
            DanmakuView view = host.view;
            do {
                int ms = Math.round(wall * rate);
                if (ms >= 60000 + Draw136Stats.TAIL) return true;
                stats.begin(ms);
                host.position = minute * 60000 + ms;
                canvas.bitmap.eraseColor(Color.TRANSPARENT);
                long draw = ns();
                view.draw(canvas);
                int cost = us(draw);
                if (ms == 0) firstDrawUs = cost;
                if (stats.inkRows != 0 && firstPixelUs < 0) firstPixelUs = us(preparedAt);
                drawUs += cost;
                for (DanmuSegmentCache.ActiveSlot slot : view.layoutEngine.getSlots()) {
                    if (slot.active && slot.visibleReported && slot.x < host.width
                            && slot.x + slot.widthPx > 0 && slot.y > 0 && slot.y <= host.height)
                        stats.visible(canvas.rows.get(slot.text));
                }
                stats.endFrame(cost);
                wall += step;
            } while (ns() - start < 60000000L);
            return false;
        }

        private static boolean hasInk(Bitmap bitmap) {
            int[] scan = new int[bitmap.getWidth()];
            for (int y = 0; y < bitmap.getHeight(); y++) {
                bitmap.getPixels(scan, 0, scan.length, 0, y, scan.length, 1);
                for (int pixel : scan) if ((pixel >>> 24) != 0) return true;
            }
            return false;
        }

        void complete(boolean hidden) {
            InkCanvas canvas = host.canvas;
            DanmakuView view = host.view;
            if (!host.ready()) throw new AssertionError("lost attachment");
            stats.finish();
            fontPx = view.paint.getTextSize();
            for (Row row : stats.rows) {
                int error = Math.round(Math.abs(view.paint.measureText(row.text) - row.width));
                widthError += error;
                maxError = Math.max(maxError, error);
            }
            if (stats.inkRows == 0 || canvas.fills == 0) throw new AssertionError("no pixel evidence");
            if (!hidden) return;
            // Compare the same known non-empty instant outside the measured replay.
            host.position = minute * 60000 + stats.windows[0].firstInkMs + 100;
            view.onSeekInitiated();
            view.onSeekSettled(host.position);
            canvas.bitmap.eraseColor(Color.TRANSPARENT);
            view.draw(new Canvas(canvas.bitmap));
            if (!hasInk(canvas.bitmap)) throw new AssertionError("empty hidden control");
            DanmuSettingsPanel.DanmuConfig.Builder cfg = DanmuSettingsPanel.DanmuConfig.defaults(false).toBuilder();
            cfg.enabled = true;
            cfg.blockRules = Collections.singletonList("乙");
            cfg.showScroll = cfg.showTop = cfg.showBottom = false;
            view.applyConfig(cfg.build());
            canvas.bitmap.eraseColor(Color.TRANSPARENT);
            int calls = canvas.calls;
            view.draw(canvas);
            if (canvas.calls != calls || hasInk(canvas.bitmap)) throw new AssertionError("hidden ink");
            hiddenOK = true;
        }

        JSONObject report(String layout, int id, int half) throws Exception {
            Window w = stats.windows[half];
            return new JSONObject().put("layout", layout).put("id", id).put("rate", rate)
                    .put("startMs", minute * 60000 + half * 30000).put("stepMs", step)
                    .put("raw", w.raw).put("blocked", w.blocked).put("eligible", w.raw - w.blocked)
                    .put("firstEligibleMs", w.firstEligibleMs).put("fontPx", fontPx)
                    .put("waterIds", w.waterIds).put("peak", w.peak).put("inkIds", w.inkIds)
                    .put("firstInkMs", w.firstInkMs).put("firstNewMs", w.firstNewMs)
                    .put("late", w.late).put("spill", w.spill).put("miss", w.miss)
                    .put("early", w.early).put("maxLagMs", w.maxLagMs)
                    .put("firstInkDrawUs", w.firstInkDrawUs)
                    .put("prepUs", half == 0 ? prepUs : -1).put("firstDrawUs", half == 0 ? firstDrawUs : -1)
                    .put("firstPixelUs", half == 0 ? firstPixelUs : -1)
                    .put("framesPerMinute", stats.frames).put("drawUsPerMinute", drawUs)
                    .put("meanWidthErrorPx", widthError / (double) stats.rows.size())
                    .put("maxWidthErrorPx", maxError).put("hiddenChecked", hiddenOK);
        }
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        boolean passed = false;
        try {
            if (!"local.al14.mobile".equals(getTargetContext().getPackageName())
                    || !"local.ct136.drawm".equals(getContext().getPackageName()))
                throw new AssertionError("wrong package");
            JSONArray samples = fixture();
            String layout = args.getString("layout", "all");
            String sample = args.getString("sample", "all");
            String speed = args.getString("rate", "all");
            int step = Integer.parseInt(args.getString("stepMs", "80"));
            String hidden = args.getString("hidden", "true");
            if (samples.length() != 10 || step < 16 || step > 120
                    || !("true".equals(hidden) || "false".equals(hidden)))
                throw new IllegalArgumentException("fixture or arguments");
            int violations = 0;
            for (int l = 0; l < LAYOUTS.length; l++) {
                String key = LAYOUTS[l];
                if ("all".equals(layout) ? "inline".equals(key) : !key.equals(layout)) continue;
                Surface host = new Surface(l);
                try {
                    stage = "attach-" + key;
                    long mount = ns();
                    ui(() -> { host.open(); return null; });
                    while (!ui(host::ready)) {
                        if (us(mount) > 10000000) throw new AssertionError("attach timeout");
                        Thread.sleep(20);
                    }
                    line("MOUNT " + key + " " + host.width + "x" + host.height
                            + " density=" + host.view.getResources().getDisplayMetrics().density
                            + " openUs=" + host.mountUs + " readyUs=" + us(mount));
                    for (int id = 0; id < samples.length(); id++) {
                        if (!"all".equals(sample) && !Integer.toString(id).equals(sample)) continue;
                        JSONArray data = samples.getJSONArray(id);
                        for (String rate : new String[]{"1", "1.5"}) {
                            if (!"all".equals(speed) && !rate.equals(speed)) continue;
                            stage = key + "-" + id + "-" + rate;
                            Replay run = new Replay(host, data.getInt(0), Float.parseFloat(rate), step);
                            ui(() -> { run.prepare(data.getJSONArray(1)); return null; });
                            while (!ui(run::batch)) { /* yield to the main loop */ }
                            ui(() -> { run.complete(Boolean.parseBoolean(hidden)); return null; });
                            for (int h = 0; h < 2; h++) {
                                line("WINDOW " + run.report(key, id, h));
                                Window w = run.stats.windows[h];
                                if (w.inkIds == 0 || w.waterIds == 0 || w.early != 0) violations++;
                                windows++;
                            }
                        }
                    }
                } finally {
                    ui(() -> { host.close(); return null; });
                }
            }
            if (windows == 0 || violations != 0) throw new AssertionError("bad windows=" + violations);
            passed = true;
            result.putString("stream", "DRAW136 COMPLETE windows=" + windows + "\n");
        } catch (Throwable error) {
            while (error.getCause() != null && error.getCause() != error) error = error.getCause();
            String where = "";
            for (StackTraceElement frame : error.getStackTrace()) {
                if (frame.getClassName().startsWith("com.cloud.movie.")) {
                    where = frame.getMethodName() + "#" + frame.getLineNumber();
                    break;
                }
            }
            result.putString("stream", "DRAW136 FAIL " + stage + " " + where + " "
                    + error.getClass().getSimpleName() + " windows=" + windows + "\n");
        }
        finish(passed ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }
}
