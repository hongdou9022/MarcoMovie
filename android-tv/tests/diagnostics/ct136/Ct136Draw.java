// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import static com.cloud.movie.tv.Ct136Data.require;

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
import android.view.WindowManager;
import android.widget.FrameLayout;
import com.cloud.movie.tv.Ct136Data.Row;
import com.cloud.movie.tv.Ct136Data.Window;
import com.cloud.movie.tv.DanmuProvider.DanmuItem;
import com.cloud.movie.tv.DanmuSegmentCache.ActiveSlot;
import com.cloud.movie.tv.DanmuSettingsPanel.DanmuConfig;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Isolated software-canvas instrumentation. No MainActivity, playback, accounts or network. */
public final class Ct136Draw extends Instrumentation {
    private static final int W = 1920, H = 1080;
    private Bundle options;
    private String stage = "setup";
    private ImageReader reader;
    private VirtualDisplay display;
    private Presentation presentation;
    private FrameLayout root;
    private Bitmap bitmap;
    private DanmakuView view;
    private int hz, runs;
    private boolean hidden;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        options = args == null ? new Bundle() : args;
        start();
    }

    private void log(String message) {
        Bundle status = new Bundle();
        status.putString("stream", "CT136 " + message + "\n");
        sendStatus(1, status);
    }

    private <T> T ui(Callable<T> operation) throws Exception {
        FutureTask<T> task = new FutureTask<>(operation);
        require(new Handler(Looper.getMainLooper()).post(task), "main looper");
        return task.get(20, TimeUnit.SECONDS);
    }

    private void attach() throws Exception {
        stage = "private-display";
        ui(() -> {
            Context context = getTargetContext();
            reader = ImageReader.newInstance(W, H, PixelFormat.RGBA_8888, 2);
            reader.setOnImageAvailableListener(r -> {
                Image image = r.acquireLatestImage();
                if (image != null) image.close();
            }, new Handler(Looper.getMainLooper()));
            DisplayManager manager = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
            display = manager.createVirtualDisplay("CT136", W, H, 280, reader.getSurface(),
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                            | DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION);
            require(display != null && display.getDisplay() != null, "no private display");
            presentation = new Presentation(context, display.getDisplay());
            presentation.getWindow().setType(WindowManager.LayoutParams.TYPE_PRIVATE_PRESENTATION);
            root = new FrameLayout(presentation.getContext()) {
                // Only the software canvas should draw the probe child.
                @Override protected void dispatchDraw(Canvas canvas) {}
            };
            presentation.setContentView(root);
            presentation.show();
            bitmap = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
            return null;
        });
        stage = "attach";
        long end = SystemClock.elapsedRealtime() + 5000;
        while (!ui(() -> root.isAttachedToWindow() && root.isShown())) {
            require(SystemClock.elapsedRealtime() < end, "host not shown");
            SystemClock.sleep(25);
        }
    }

    private void removeView() {
        if (view != null) {
            view.close();
            root.removeView(view);
            view = null;
        }
    }

    private void release() throws Exception {
        ui(() -> {
            removeView();
            if (presentation != null) presentation.dismiss();
            if (display != null) display.release();
            if (reader != null) reader.close();
            if (bitmap != null) bitmap.recycle();
            return null;
        });
    }

    // Read the same ARGB bitmap before and after the actual fill. Neither an active slot
    // nor a draw call alone proves a glyph reached the viewport. Skip stroke-only fringes.
    private final class InkCanvas extends Canvas {
        final IdentityHashMap<String, Row> textRows = new IdentityHashMap<>();
        final Rect bounds = new Rect();
        int[] before = new int[4096], after = new int[4096];
        int at, hits, calls;

        InkCanvas() { super(bitmap); }

        @Override public void drawText(String text, float x, float y, Paint paint) {
            if (paint.getStyle() != Paint.Style.FILL) {
                super.drawText(text, x, y, paint);
                return;
            }
            calls++;
            Row row = textRows.get(text);
            require(row != null, "unknown draw text");
            if (row.ink >= 0 || x >= W || x + row.width <= 0 || y <= 0 || y >= H) {
                super.drawText(text, x, y, paint);
                return;
            }
            paint.getTextBounds(text, 0, text.length(), bounds);
            int left = Math.max(0, (int) Math.floor(x) + bounds.left - 2);
            int top = Math.max(0, (int) Math.floor(y) + bounds.top - 2);
            int width = Math.min(W, (int) Math.ceil(x) + bounds.right + 2) - left;
            int height = Math.min(H, (int) Math.ceil(y) + bounds.bottom + 2) - top;
            if (width <= 0 || height <= 0) {
                super.drawText(text, x, y, paint);
                return;
            }
            int size = width * height;
            if (size > before.length) {
                before = new int[size];
                after = new int[size];
            }
            bitmap.getPixels(before, 0, width, left, top, width, height);
            super.drawText(text, x, y, paint);
            bitmap.getPixels(after, 0, width, left, top, width, height);
            for (int i = 0; i < size; i++) {
                if (before[i] != after[i] && (after[i] >>> 24) != 0) {
                    row.ink = at;
                    hits++;
                    break;
                }
            }
        }
    }

    private final class Replay implements DanmakuView.Clock {
        final Ct136Data data;
        final boolean classic;
        final Ct136Data.Ticks ticks;
        final String key;
        final Row[] rows;
        InkCanvas canvas;
        DanmuConfig profile;
        int unique, peak, minCap;
        long admissions;
        float widthError, maxWidthError, px;
        long start, prepUs, firstDrawUs, firstInkUs = -1, firstInkDrawUs, drawNs;

        Replay(Ct136Data data, boolean classic, float speed) {
            this.data = data;
            this.classic = classic;
            ticks = new Ct136Data.Ticks(hz, speed);
            rows = new Row[data.rows.length];
            key = "sample=" + data.name + " profile=" + (classic ? "classic" : "default")
                    + " speed=" + speed + " hz=" + hz;
        }

        public int position() { return data.minute + ticks.at; }
        public boolean playing() { return true; }

        void prepare() {
            start = SystemClock.elapsedRealtimeNanos();
            canvas = new InkCanvas();
            view = new DanmakuView(root.getContext(), this);
            DanmuConfig.Builder cfg = DanmuConfig.defaults(true).toBuilder();
            cfg.enabled = true;
            profile = classic ? DanmuSettingsPanel.classicDisplay(cfg.build()) : cfg.build();
            view.applyConfig(profile);
            view.setPlaySpeed(ticks.speed);
            view.setVisibility(View.INVISIBLE);
            root.addView(view, new FrameLayout.LayoutParams(W, H));
            view.layout(0, 0, W, H);
            require(view.isAttachedToWindow(), "overlay not attached");
            px = view.textSize * view.getResources().getDisplayMetrics().scaledDensity;
            Paint measure = new Paint(view.paint);
            measure.setTextSize(px);
            float full = measure.measureText("测"), digit = measure.measureText("0");
            ArrayList<DanmuItem> items = new ArrayList<>(rows.length);
            for (int i = 0; i < rows.length; i++) {
                Row row = rows[i] = new Row(data.rows[i][0]);
                float target = data.target(i, classic, px);
                String text = Ct136Data.text(target, full, digit);
                row.width = measure.measureText(text);
                float error = Math.abs(target - row.width);
                widthError += error;
                maxWidthError = Math.max(maxWidthError, error);
                require(canvas.textRows.put(text, row) == null, "placeholder identity");
                items.add(new DanmuItem(Integer.toString(i), data.minute + row.stamp, 1, 0xffffff, text));
            }
            Collections.sort(items, (a, b) -> Long.compare(a.timeMs, b.timeMs));
            view.setLegacyItems(items);
            minCap = view.getEffectiveMaxRows();
            prepUs = (SystemClock.elapsedRealtimeNanos() - start) / 1000;
        }

        void draw() {
            require(view.isShown() && view.getWidth() == W && view.getHeight() == H, "overlay geometry");
            int at = canvas.at = ticks.at;
            bitmap.eraseColor(Color.TRANSPARENT);
            long begin = SystemClock.elapsedRealtimeNanos();
            view.draw(canvas);
            long end = SystemClock.elapsedRealtimeNanos();
            drawNs += end - begin;
            if (ticks.frames == 1) firstDrawUs = (end - begin) / 1000;
            if (canvas.hits > 0 && firstInkUs < 0) {
                firstInkUs = (end - start) / 1000;
                firstInkDrawUs = (end - begin) / 1000;
            }
            int count = 0;
            for (ActiveSlot slot : view.layoutEngine.getSlots()) {
                if (!slot.active || slot.x >= W || slot.x + slot.widthPx <= 0 || slot.y <= 0 || slot.y >= H)
                    continue;
                Row row = canvas.textRows.get(slot.text);
                require(row != null && Math.abs(row.width - slot.widthPx) <= 1f, "slot width or identity");
                if (row.slot < 0) {
                    row.slot = at;
                    unique++;
                }
                count++;
            }
            // Compare the real counter and the observed IDs in the very same UI turn.
            admissions = view.layoutEngine.getVisibleAdmissions();
            if (admissions != unique) throw new AssertionError("admission mismatch atMs=" + at
                    + " admissions=" + admissions + " unique=" + unique);
            peak = Math.max(peak, count);
            minCap = Math.min(minCap, view.getEffectiveMaxRows());
        }

        boolean batch() {
            long end = SystemClock.elapsedRealtime() + 32;
            require(view.layoutEngine.getVisibleAdmissions() == admissions, "unmeasured draw between batches");
            view.setVisibility(View.VISIBLE);
            try {
                do {
                    if (!ticks.advance()) return false;
                    draw();
                } while (SystemClock.elapsedRealtime() < end);
                return true;
            } finally {
                // The framework can refresh an invalidated child's display list
                // independently of the parent's dispatchDraw. Do not advance it.
                view.setVisibility(View.INVISIBLE);
            }
        }

        void checkHidden() {
            int before = canvas.calls;
            DanmuConfig.Builder off = profile.toBuilder();
            off.showScroll = off.showTop = off.showBottom = false;
            view.applyConfig(off.build());
            require(view.isShown(), "hidden test requires an attached visible overlay");
            view.onSeekInitiated();
            ticks.at = canvas.at = 19000;
            view.onSeekSettled(position());
            bitmap.eraseColor(Color.TRANSPARENT);
            view.draw(canvas);
            require(canvas.calls == before && view.layoutEngine.getActiveCount() == 0, "hidden draw");
            int[] scan = new int[W * 10];
            for (int y = 0; y < H; y += 10) {
                bitmap.getPixels(scan, 0, W, 0, y, W, 10);
                for (int pixel : scan) require((pixel >>> 24) == 0, "hidden ink");
            }
            int hits = canvas.hits;
            for (Row row : rows) row.ink = -1;
            view.applyConfig(profile);
            view.draw(canvas);
            require(canvas.hits > hits, "restore without pixels");
        }

        void run() throws Exception {
            stage = key + " prepare";
            log("BEGIN " + key);
            ui(() -> { prepare(); return null; });
            stage = key + " draw";
            while (ui(this::batch)) {
                // Let the main looper service the presentation and input between batches.
            }
            long elapsedUs = (SystemClock.elapsedRealtimeNanos() - start) / 1000;
            Window[] windows = {new Window(0), new Window(30000)};
            int step = Ct136Data.stepBound(hz, ticks.speed);
            for (Row row : rows) windows[row.stamp / 30000].add(row, step);
            require(ui(() -> view.layoutEngine.getVisibleAdmissions()) == admissions, "unmeasured draw after batch");
            for (Window w : windows) log("WINDOW " + key + " " + w.report(data.minute));
            log("COST " + key + " widthInput=" + (data.historicalPx ? "historicalPx" : "estimatedEm")
                    + " textPx=" + px + " meanErrPx=" + widthError / rows.length + " maxErrPx=" + maxWidthError
                    + " frames=" + ticks.frames + " minRowCap=" + minCap + " peak=" + peak + " admissions=" + admissions
                    + " lateLimitMs=" + (600 + step) + " prepUs=" + prepUs + " firstDrawUs=" + firstDrawUs
                    + " firstInkUs=" + firstInkUs + " firstInkDrawUs=" + firstInkDrawUs
                    + " totalDrawUs=" + drawNs / 1000 + " elapsedUs=" + elapsedUs);
            require(firstInkUs >= 0 && peak > 0 && peak <= 64, "ink or peak");
            require(admissions == windows[0].slots + windows[1].slots, "repeat admission");
            for (Window w : windows) require(w.ink > 0 && w.early == 0, "empty or early window");
            if (hidden) {
                stage = key + " hidden";
                ui(() -> { checkHidden(); return null; });
                log("HIDDEN " + key + " ink=0 restoredAtMs=" + position());
            }
            ui(() -> { removeView(); return null; });
            runs++;
        }
    }

    private void execute() throws Exception {
        require("local.al14.tv".equals(getTargetContext().getPackageName())
                && "local.ct136.drawt".equals(getContext().getPackageName()), "unexpected package");
        boolean[] selected = Ct136Data.selection(options.getString("samples", "all"));
        String style = options.getString("profile", "default");
        String hide = options.getString("hidden", "0");
        hz = Integer.parseInt(options.getString("hz", "30"));
        require(hz == 10 || hz == 15 || hz == 30 || hz == 60, "hz");
        require("0".equals(hide) || "1".equals(hide), "hidden");
        hidden = "1".equals(hide);
        require("both".equals(style) || "default".equals(style) || "classic".equals(style), "profile");
        stage = "asset";
        Ct136Data[] all;
        long start = SystemClock.elapsedRealtimeNanos();
        try (InputStream stream = getContext().getAssets().open(Ct136Data.ASSET)) {
            all = Ct136Data.read(stream);
        }
        long assetUs = (SystemClock.elapsedRealtimeNanos() - start) / 1000;
        attach();
        log("READY assetUs=" + assetUs + " canvas=" + W + "x" + H + " software=true"
                + " synthetic=true source=legacy accelerated=true hidden=" + hidden);
        for (int i = 0; i < all.length; i++) if (selected[i]) {
            for (String profile : new String[]{"default", "classic"}) {
                if (!"both".equals(style) && !style.equals(profile)) continue;
                for (float speed : new float[]{1f, 1.5f}) {
                    new Replay(all[i], "classic".equals(profile), speed).run();
                }
            }
        }
        require(runs > 0, "no runs");
    }

    @Override public void onStart() {
        Throwable error = null;
        try {
            execute();
        } catch (Throwable failure) {
            error = failure;
        } finally {
            try {
                release();
            } catch (Throwable failure) {
                if (error == null) {
                    error = failure;
                    stage = "release";
                }
            }
        }
        if (error != null) {
            while (error.getCause() != null && error != error.getCause()) error = error.getCause();
            StringBuilder location = new StringBuilder();
            for (StackTraceElement line : error.getStackTrace()) {
                if (line.getClassName().startsWith("com.cloud.movie.tv.Ct136"))
                    location.append(' ').append(line.getMethodName()).append('#').append(line.getLineNumber());
            }
            log("ERROR " + stage + " " + error.getClass().getSimpleName()
                    + (error instanceof AssertionError ? " " + error.getMessage() : "") + location);
        }
        Bundle result = new Bundle();
        result.putString("stream", "CT136 " + (error == null ? "COMPLETE" : "FAIL") + " runs=" + runs + "\n");
        finish(error == null ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }
}
