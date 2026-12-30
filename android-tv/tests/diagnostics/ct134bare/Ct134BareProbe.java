package com.cloud.movie.tv;

import android.app.Activity;
import android.app.Dialog;
import android.app.Instrumentation;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Tracks;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.ExoTimeoutException;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.extractor.ExtractorsFactory;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** One player, one real surface and one fixed sample per instrumentation process. */
public final class Ct134BareProbe extends Instrumentation implements TvPlaybackObserver, SurfaceHolder.Callback {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CountDownLatch started = new CountDownLatch(1), done = new CountDownLatch(1);
    private final CountDownLatch cleaned = new CountDownLatch(1), released = new CountDownLatch(1);
    private final AtomicReference<String> failure = new AtomicReference<>();
    private final BareTiming ui = new BareTiming(), playback = new BareTiming(), sampler = new BareTiming();
    private volatile Handler playHandler;
    private volatile MainActivity activity;
    private volatile boolean stopping;
    private Bundle args;
    private String engine, mode;
    private Uri source;
    private long generation, start;
    private SurfaceView view;
    private Surface surface;
    private MoviePlayer movie;
    private ExoPlayer player;
    private int selected = -1, frames, audioTracks, underruns, code, operation = -1;
    private boolean video, playing, disposed;
    private long attached = -1;
    private long first = -1, renderLag = -1, position = -1, goal = -1, maxFeedGap = -1;
    private long releaseMs = -1, releaseCpu = -1, releaseWait = -1;

    private static long now() { return SystemClock.uptimeMillis(); }
    private static long cpu() { return SystemClock.currentThreadTimeMillis(); }
    private long elapsed() { return now() - start; }

    @Override public void onCreate(Bundle params) {
        super.onCreate(params);
        args = params == null ? new Bundle() : params;
        start();
    }

    @Override public void callActivityOnCreate(Activity target, Bundle state) {
        super.callActivityOnCreate(target, state);
        if (!(target instanceof MainActivity)) return;
        if (activity == null) activity = (MainActivity) target;
        else fail("recreated");
    }

    private void fail(String reason) {
        failure.compareAndSet(null, reason);
        started.countDown();
        done.countDown();
    }

    private final AnalyticsListener analytics = new AnalyticsListener() {
        @Override public void onRenderedFirstFrame(EventTime t, Object output, long renderTimeMs) {
            if (output != surface) { fail("wrong_surface"); return; }
            if (frames++ == 0) {
                first = elapsed();
                if (renderTimeMs >= 0) renderLag = SystemClock.elapsedRealtime() - renderTimeMs;
            }
        }

        @Override public void onAudioTrackInitialized(EventTime t, AudioSink.AudioTrackConfig config) {
            audioTracks++;
        }

        @Override public void onAudioUnderrun(EventTime t, int bytes, long length, long sinceFeed) {
            underruns++;
            maxFeedGap = Math.max(maxFeedGap, sinceFeed);
        }

        @Override public void onPlayerError(EventTime t, PlaybackException error) {
            code = error.errorCode;
            if (error.getCause() instanceof ExoTimeoutException)
                operation = ((ExoTimeoutException) error.getCause()).timeoutOperation;
            fail(stopping ? "release_error" : "player_error");
        }

        @Override public void onPlayerReleased(EventTime t) { released.countDown(); }
    };

    private void observe(ExoPlayer exo) {
        attached = elapsed();
        player = exo;
        if (exo.getApplicationLooper() != Looper.getMainLooper()
                || exo.getPlaybackLooper() == Looper.getMainLooper()) {
            fail("looper");
            return;
        }
        exo.addAnalyticsListener(analytics);
        playHandler = new Handler(exo.getPlaybackLooper());
    }

    @Override public ExtractorsFactory observeLoopback(MoviePlayer owner, Uri uri, ExoPlayer exo,
            DefaultDataSource.Factory data, ExtractorsFactory original) {
        if (owner != movie || player != null || !source.equals(uri) || !owner.isStandardMedia3()) {
            fail("movie_owner");
        } else if (!stopping) {
            observe(exo);
        }
        return original;
    }

    @Override public void key(Dialog dialog, KeyEvent event) {}
    @Override public void more(PlaybackControls owner) {}
    @Override public void created(Dialog dialog) {}
    @Override public void beforeShow(Dialog dialog, View panel) {}
    @Override public void shown(Dialog dialog) {}

    private boolean install() {
        MainActivity a = activity;
        if (a == null || !a.layoutReady || !a.foreground || !a.isTvDevice() || !a.hasWindowFocus()
                || a.current == null || !a.current.home || !a.hasUsableHomeFocus()
                || a.activeOnboarding != null || a.isOwnModalDialogShowing()) return false;
        if (a.privateMode || a.player != null || a.playbackObserver != null || a.playbackControls != null
                || CloudTvTvStation.of(a).generation() != generation) {
            fail("busy");
            return false;
        }
        view = new SurfaceView(a);
        view.getHolder().addCallback(this);
        a.setContentView(view);
        return true;
    }

    @Override public void surfaceCreated(SurfaceHolder holder) {
        if (stopping) return;
        if (surface != null || !holder.getSurface().isValid()) { fail("surface"); return; }
        surface = holder.getSurface();
        start = now();
        ui.sample(0, cpu());
        started.countDown();
        try {
            if ("exo".equals(engine)) {
                observe(new ExoPlayer.Builder(activity).build());
                player.setVideoSurface(surface);
                player.setMediaItem(MediaItem.fromUri(source));
                player.setPlayWhenReady(true);
                player.prepare();
            } else {
                activity.playbackObserver = this;
                movie = new MoviePlayer(activity);
                movie.configureDefaultAudio();
                movie.setOnPreparedListener(m -> { if (!stopping) m.start(); });
                movie.setOnErrorListener((m, what, extra) -> {
                    code = what;
                    fail("movie_error");
                    return true;
                });
                movie.setSurface(surface);
                movie.setDataSource(activity, source, Collections.emptyMap());
                movie.prepareForForegroundVod(true);
            }
        } catch (RuntimeException | LinkageError e) {
            fail("prepare_" + e.getClass().getSimpleName());
        }
    }

    @Override public void surfaceChanged(SurfaceHolder h, int format, int w, int height) {}
    @Override public void surfaceDestroyed(SurfaceHolder h) {
        if (!stopping) fail("surface_lost");
        dispose(now());
    }

    private final Runnable playPulse = () -> {
        if (!stopping) playback.sample(elapsed(), cpu());
    };

    private final Runnable uiPulse = () -> {
        if (stopping) return;
        ui.sample(elapsed(), cpu());
        if (player == null || disposed) return;
        try {
            if (activity.player != null || activity.playbackControls != null || !activity.foreground
                    || !surface.isValid() || CloudTvTvStation.of(activity).generation() != generation) {
                fail("ownership");
                return;
            }
            Tracks tracks = player.getCurrentTracks();
            if (!tracks.isEmpty()) {
                selected = tracks.isTypeSelected(C.TRACK_TYPE_AUDIO) ? 1 : 0;
                video = tracks.isTypeSelected(C.TRACK_TYPE_VIDEO);
            }
            position = player.getCurrentPosition();
            playing = player.isPlaying();
            long t = elapsed();
            boolean audio = "audio".equals(mode);
            if (tracks.containsType(C.TRACK_TYPE_AUDIO) == audio
                    && BareTiming.reached(audio, selected, video, first, position, t)) {
                goal = t;
                done.countDown();
            }
        } catch (RuntimeException e) {
            fail("sample_" + e.getClass().getSimpleName());
        }
    };

    private void runCase() throws Exception {
        String requested = args.getString("engine"), clip = args.getString("mode");
        source = Uri.parse(BareTiming.source(getTargetContext().getPackageName(), getContext().getPackageName(),
                args.getString("isolated"), Build.VERSION.SDK_INT, requested, clip));
        engine = requested;
        mode = clip;
        CloudTvTvStation login = CloudTvTvStation.of(getTargetContext());
        if (!login.persisted() || !"127.0.0.1".equals(Uri.parse(login.service()).getHost())) {
            fail("lab_login");
            return;
        }
        generation = login.generation();
        getTargetContext().startActivity(new Intent(getTargetContext(), MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        long until = now() + 90000;
        while (failure.get() == null) {
            long left = until - now();
            if (left <= 0) { fail("home_timeout"); return; }
            FutureTask<Boolean> open = new FutureTask<>(this::install);
            if (!main.post(open)) { fail("home_queue"); return; }
            try {
                if (open.get(left, TimeUnit.MILLISECONDS)) break;
            } finally {
                main.removeCallbacks(open);
            }
            Thread.sleep(300);
        }
        if (!started.await(45, TimeUnit.SECONDS)) { fail("surface_timeout"); return; }
        if (failure.get() != null) return;

        // This is the instrumentation worker, independent of both measured loopers.
        while (true) {
            sampler.sample(elapsed(), cpu());
            if (done.getCount() == 0) return;
            long left = BareTiming.LIMIT - elapsed();
            if (left <= 0) { fail("play_timeout"); return; }
            if (ui.post(elapsed()) && !main.post(uiPulse)) { fail("ui_queue"); return; }
            Handler h = playHandler;
            if (h != null && playback.post(elapsed()) && !h.post(playPulse)) { fail("play_queue"); return; }
            done.await(Math.min(left, 500), TimeUnit.MILLISECONDS);
        }
    }

    // Always on the main looper. A lost Surface must also retire the player before returning.
    private void dispose(long posted) {
        if (disposed) return;
        disposed = true;
        stopping = true;
        long began = now(), before = cpu();
        releaseWait = began - posted;
        try {
            if (movie != null) movie.release();
            else if (player != null) player.release();
        } catch (RuntimeException | LinkageError e) {
            fail("release_" + e.getClass().getSimpleName());
        } finally {
            releaseMs = now() - began;
            releaseCpu = cpu() - before;
        }
    }

    private void cleanup() throws InterruptedException {
        stopping = true;
        main.removeCallbacks(uiPulse);
        Handler h = playHandler;
        if (h != null) h.removeCallbacks(playPulse);
        if (activity == null) return;
        long posted = now();
        if (!main.post(() -> {
            try {
                dispose(posted);
                if (activity.playbackObserver == this) activity.playbackObserver = null;
                if (view != null) view.getHolder().removeCallback(this);
                activity.finish();
            } catch (RuntimeException | LinkageError e) {
                fail("cleanup");
            } finally {
                cleaned.countDown();
            }
        }) || !cleaned.await(30000, TimeUnit.MILLISECONDS)) {
            fail("cleanup_timeout");
        } else if (player != null && !released.await(5000, TimeUnit.MILLISECONDS)) {
            fail("release_callback");
        }
    }

    @Override public void onStart() {
        try {
            runCase();
        } catch (Exception | LinkageError e) {
            fail(e.getClass().getSimpleName());
        } finally {
            stopping = true;
            long end = start == 0 ? 0 : elapsed();
            try { cleanup(); }
            catch (InterruptedException e) { fail("interrupted"); }
            if (goal < 0 || code != 0 || released.getCount() != 0) fail("incomplete");
            String reason = failure.get();
            Bundle out = new Bundle();
            out.putString("ct134bare", reason == null ? "PASS" : "FAIL_" + reason);
            out.putString("result", "api=" + Build.VERSION.SDK_INT + " engine=" + engine + " mode=" + mode
                    + " elapsed=" + end + " attached=" + attached + " first=" + first
                    + " renderLag=" + renderLag + " frames=" + frames + " goal=" + goal
                    + " pos=" + position + " playing=" + playing + " video=" + video + " audio=" + selected
                    + " tracks=" + audioTracks + " underruns=" + underruns + " maxFeedGap=" + maxFeedGap
                    + " code=" + code + " operation=" + operation);
            out.putString("main", ui.report(end));
            out.putString("playback", playback.report(end));
            out.putString("sampler", sampler.report(end));
            out.putString("cleanup", "wait=" + releaseWait + " release=" + releaseMs + " cpu=" + releaseCpu
                    + " released=" + (released.getCount() == 0) + " cleaned=" + (cleaned.getCount() == 0));
            finish(reason == null ? Activity.RESULT_OK : Activity.RESULT_CANCELED, out);
        }
    }
}
