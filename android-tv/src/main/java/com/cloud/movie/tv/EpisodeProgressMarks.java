package com.cloud.movie.tv;

import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.view.View;
import java.io.File;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** Local, account-scoped episode badges. One background read per rendered source. */
final class EpisodeProgressMarks {
    private static final ExecutorService IO =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "episode-progress-marks");
                        t.setDaemon(true);
                        return t;
                    });
    // These maps and all view operations are confined to the main thread.
    private static final Map<String, List<Binding>> BATCHES = new HashMap<>();
    private static final WeakHashMap<View, Object> TOKENS = new WeakHashMap<>();
    private static final WeakHashMap<View, Mark> MARKS = new WeakHashMap<>();

    static final class Progress {
        final boolean complete;
        final float fraction;

        Progress(boolean complete, float fraction) {
            this.complete = complete;
            this.fraction = fraction;
        }
    }

    private static final class Binding {
        final WeakReference<View> view;
        final Object token = new Object();
        final String episode;

        Binding(View view, String episode) {
            this.view = new WeakReference<>(view);
            this.episode = episode;
        }
    }

    private static boolean valid(MainActivity a, long generation) {
        try {
            return !a.privateMode
                    && !a.isFinishing()
                    && !a.isDestroyed()
                    && CloudTvTvStation.of(a).generation() == generation;
        } catch (Exception ex) {
            return false;
        }
    }

    static Progress progress(boolean completed, long position, long duration) {
        if (completed) return new Progress(true, 1);
        if (position <= 0) return null;
        return new Progress(false, duration > 0 ? Math.min(1f, (float) position / duration) : 0f);
    }

    static void bind(MainActivity a, String site, String vod, String name, int index, View view) {
        if (view == null) return;
        Mark old = MARKS.remove(view);
        if (old != null) {
            view.getOverlay().remove(old);
            view.removeOnLayoutChangeListener(old);
        }
        TOKENS.remove(view);
        if (a.privateMode || site == null || !site.startsWith("ct@") || vod == null) return;
        final long gen = CloudTvTvStation.of(a).generation();
        String episode;
        try {
            episode =
                    LibraryWire.episode(
                            new JSONObject()
                                    .put("id", vod)
                                    .put("episode", name == null ? "" : name)
                                    .put("index", index));
        } catch (Exception ex) {
            return;
        }
        Binding binding = new Binding(view, episode);
        TOKENS.put(view, binding.token);
        String key = gen + "\n" + site + "\n" + vod;
        List<Binding> batch = BATCHES.get(key);
        if (batch != null) {
            batch.add(binding);
            return;
        }
        batch = new ArrayList<>();
        batch.add(binding);
        BATCHES.put(key, batch);
        a.ui.post(
                () -> {
                    List<Binding> bindings = BATCHES.remove(key);
                    if (bindings == null || !valid(a, gen)) return;
                    IO.execute(
                            () -> {
                                Map<String, Progress> data = read(a, gen, site, vod);
                                a.ui.post(
                                        () -> {
                                            if (!valid(a, gen)) return;
                                            for (Binding b : bindings) {
                                                View v = b.view.get();
                                                Progress p = data.get(b.episode);
                                                if (v == null
                                                        || TOKENS.get(v) != b.token
                                                        || p == null) continue;
                                                Mark mark = new Mark(a, gen, p);
                                                MARKS.put(v, mark);
                                                v.getOverlay().add(mark);
                                                v.addOnLayoutChangeListener(mark);
                                                mark.setBounds(0, 0, v.getWidth(), v.getHeight());
                                            }
                                        });
                            });
                });
    }

    private static Map<String, Progress> read(MainActivity a, long gen, String site, String vod) {
        Map<String, Progress> out = new HashMap<>();
        try {
            if (!valid(a, gen)) return Collections.emptyMap();
            CloudTvTvStation account = CloudTvTvStation.of(a);
            String owner = account.accountScope();
            String line = LibraryWire.line(site, owner);
            if (!owner.matches("[a-f0-9]{64}") || line.isEmpty() || !LibraryWire.safe(vod, 256))
                return Collections.emptyMap();
            account.assertGeneration(gen);
            File db = new File(a.getNoBackupFilesDir(), "library-" + owner + ".db");
            if (db.isFile()) {
                String source = line + "\n" + vod + "\nmain";
                String sql =
                        "SELECT p.value FROM entity s JOIN entity p ON p.kind='progress' "
                                + "AND p.media=s.media WHERE s.kind='source' AND s.ref=? LIMIT 5000";
                try (SQLiteDatabase store =
                                SQLiteDatabase.openDatabase(
                                        db.getPath(), null, SQLiteDatabase.OPEN_READONLY);
                        Cursor c = store.rawQuery(sql, new String[] {source})) {
                    while (c.moveToNext()) {
                        JSONObject p = new JSONObject(c.getString(0));
                        if (!"main".equals(p.optString("editionId"))) continue;
                        Progress value =
                                progress(
                                        p.optBoolean("completed"),
                                        p.optLong("positionMs"),
                                        p.optLong("durationMs"));
                        out.put(p.optString("episodeId"), value);
                    }
                }
            }
            // Pending edits take precedence, including a locally deleted episode.
            SharedPreferences raw = a.getSharedPreferences(Prefs.FILE, 0);
            String prefix =
                    "library."
                            + owner
                            + ".edit.progress."
                            + LibraryWire.label(site + "\n" + vod)
                            + ".";
            for (Map.Entry<String, ?> item : raw.getAll().entrySet()) {
                if (!item.getKey().startsWith(prefix) || !(item.getValue() instanceof String))
                    continue;
                JSONObject edit = new JSONObject((String) item.getValue());
                String episode = item.getKey().substring(prefix.length());
                if (edit.optBoolean("remove")) {
                    out.remove(episode);
                    continue;
                }
                JSONObject row = edit.getJSONObject("row");
                out.put(
                        episode,
                        progress(
                                LibraryWire.complete(row),
                                row.optLong("position"),
                                row.optLong("duration")));
            }
            account.assertGeneration(gen);
            return valid(a, gen) ? out : Collections.emptyMap();
        } catch (Exception ex) {
            return Collections.emptyMap();
        }
    }

    private static final class Mark extends Drawable implements View.OnLayoutChangeListener {
        final WeakReference<MainActivity> activity;
        final long generation;
        final Progress progress;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path tick = new Path();

        Mark(MainActivity a, long generation, Progress progress) {
            activity = new WeakReference<>(a);
            this.generation = generation;
            this.progress = progress;
        }

        @Override
        public void onLayoutChange(
                View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
            setBounds(0, 0, r - l, b - t);
        }

        @Override
        public void draw(Canvas c) {
            MainActivity a = activity.get();
            if (a == null || !valid(a, generation)) return;
            int w = getBounds().width(), h = getBounds().height();
            if (w < 12 || h < 12) return;
            float d = a.getResources().getDisplayMetrics().density;
            if (progress.complete) {
                float r = Math.min(8 * d, Math.min(w, h) / 4f), x = w - r - 2 * d, y = r + 2 * d;
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xff21845c);
                c.drawCircle(x, y, r, paint);
                tick.reset();
                tick.moveTo(x - r * .5f, y);
                tick.lineTo(x - r * .1f, y + r * .4f);
                tick.lineTo(x + r * .55f, y - r * .4f);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1, 2 * d));
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setColor(Color.WHITE);
                c.drawPath(tick, paint);
            } else if (progress.fraction > 0) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0x66000000);
                c.drawRect(2 * d, h - 3 * d, w - 2 * d, h - d, paint);
                paint.setColor(0xff52b8ff);
                c.drawRect(2 * d, h - 3 * d, 2 * d + (w - 4 * d) * progress.fraction, h - d, paint);
            } else {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xff52b8ff);
                c.drawCircle(w - 6 * d, 6 * d, 3 * d, paint);
            }
        }

        @Override
        public void setAlpha(int alpha) {}

        @Override
        public void setColorFilter(ColorFilter filter) {}

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
