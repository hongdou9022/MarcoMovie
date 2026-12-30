package com.cloud.movie.tv;

import static com.cloud.movie.tv.PlaybackTrace.Event.*;
import static com.cloud.movie.tv.PlaybackTrace.bit;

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
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.extractor.ExtractorsFactory;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Separate instrumentation APK for a disposable, already signed-in AOSP fixture.
 * Add -e control 1 to any mode for a final-only report. This overrides -e stacks 1.
 */
public final class Ct127Probe extends Instrumentation implements TvPlaybackObserver {
    enum Mode { idle, audio, paused, video }
    private PlaybackTrace trace;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Bundle args;
    private Mode mode;
    private Uri fixture;
    private volatile MainActivity activity;
    private final ViewTreeObserver.OnWindowFocusChangeListener activityFocus = focused ->
            trace.add(ACTIVITY_WINDOW, bit(focused), bit(activity.getCurrentFocus() != null));
    private PlaybackControls owner;
    private MoviePlayer movie;
    private ProbeMedia media;
    private PlaybackSoak soak;
    private Dialog dialog;
    private View panel;
    private int preparations, stage;
    private boolean laidOut, centerDown, centerUp, entered;
    private volatile boolean monitoring;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        args = arguments;
        trace = new PlaybackTrace(arguments != null && "1".equals(arguments.getString("control")));
        start();
    }

    @Override public void callActivityOnCreate(Activity target, Bundle state) {
        super.callActivityOnCreate(target, state);
        if (target instanceof MainActivity) {
            activity = (MainActivity) target;
            activity.playbackObserver = this;
        }
    }

    @Override public ExtractorsFactory observeLoopback(MoviePlayer owner, Uri address,
            ExoPlayer player, DefaultDataSource.Factory data, ExtractorsFactory extractors) {
        if (mode == Mode.idle || !address.equals(fixture) || activity.player != owner) return extractors;
        if (media != null && media.player == player) media.detach();
        movie = owner;
        media = new ProbeMedia(trace, ++preparations, player);
        return media.attach(fixture, data, extractors);
    }

    @Override public void key(Dialog window, KeyEvent event) {
        if (window != null && window != dialog) return;
        int key = event.getKeyCode();
        if (trace.control && key != KeyEvent.KEYCODE_DPAD_CENTER) return;
        if (key != KeyEvent.KEYCODE_DPAD_CENTER && key != KeyEvent.KEYCODE_BACK
                && key != KeyEvent.KEYCODE_DPAD_UP && key != KeyEvent.KEYCODE_DPAD_DOWN
                && key != KeyEvent.KEYCODE_MEDIA_PAUSE) return;
        View focus = activity.getCurrentFocus();
        boolean more = window == null && owner != null && activity.playbackControls == owner
                && focus != null && focus == owner.buttons.get(TvPlayerToolbarOrder.KEY_MORE);
        boolean up = event.getAction() == KeyEvent.ACTION_UP;
        if (!trace.control) {
            trace.add(KEY, key, bit(up), SystemClock.uptimeMillis() - event.getEventTime(),
                    event.getRepeatCount(), bit(more), bit(window != null));
        }
        if (key == KeyEvent.KEYCODE_DPAD_CENTER && event.getRepeatCount() == 0) {
            if (up) centerUp = centerDown && (more || window != null);
            else centerDown = more;
        }
    }

    @Override public void more(PlaybackControls controls) {
        entered = owner != null && controls == owner && activity.playbackControls == owner;
        trace.add(MORE, bit(entered));
    }

    @Override public void created(Dialog target) {
        if (!entered) return;
        dialog = target;
        trace.add(CREATED);
    }

    @Override public void beforeShow(Dialog target, View content) {
        if (dialog != target) return;
        panel = content;
        content.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (!laidOut && r > l && b > t) {
                laidOut = true;
                trace.add(LAYOUT, r - l, b - t);
            }
        });
        // The observed layout, current focus and window checks in ready() remain mandatory.
        if (trace.control) return;
        content.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {
                ViewTreeObserver tree = v.getViewTreeObserver();
                tree.addOnGlobalFocusChangeListener((previous, next) ->
                        trace.add(FOCUS, bit(next != null && v.hasFocus())));
                tree.addOnWindowFocusChangeListener(focused -> trace.add(WINDOW, bit(focused)));
            }
            @Override public void onViewDetachedFromWindow(View v) {
                trace.add(CLOSED);
            }
        });
        trace.add(SHOW);
    }

    @Override public void shown(Dialog target) {
        if (dialog == target) trace.add(SHOWN, bit(target.isShowing()));
    }

    private static boolean heading(View view, String label) {
        if (view instanceof TextView) return label.contentEquals(((TextView) view).getText());
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (heading(group.getChildAt(i), label)) return true;
            }
        }
        return false;
    }

    private boolean ready() {
        boolean same = owner != null && owner == activity.playbackControls && dialog != null
                && dialog == owner.activeDialog;
        boolean showing = dialog != null && dialog.isShowing() && panel != null && panel.isShown();
        boolean focus = panel != null && panel.findFocus() != null;
        boolean window = panel != null && panel.hasWindowFocus();
        boolean title = heading(panel, "播放设置");
        boolean tab = heading(panel, "剧集与时间");
        boolean complete = trace.menu(same, showing, laidOut, focus, window, title, tab)
                && entered && centerDown && centerUp;
        if (complete && media != null && movie == activity.player) media.snapshot(4);
        return complete;
    }

    private static void require(boolean value) {
        if (!value) throw new IllegalStateException();
    }

    private boolean ui(Callable<Boolean> action, long timeout) throws Exception {
        FutureTask<Boolean> task = new FutureTask<>(action);
        require(main.post(task));
        try {
            return task.get(timeout, TimeUnit.MILLISECONDS);
        } finally {
            main.removeCallbacks(task);
        }
    }

    private void await(int step, long timeout, Callable<Boolean> condition) throws Exception {
        stage = step;
        long until = SystemClock.uptimeMillis() + timeout;
        while (true) {
            long left = until - SystemClock.uptimeMillis();
            if (left <= 0) throw new TimeoutException();
            if (ui(() -> {
                require(!trace.failed());
                return condition.call();
            }, left)) return;
            Thread.sleep(250);
        }
    }

    private void send(int key) throws Exception {
        long down = SystemClock.uptimeMillis();
        for (int action = 0; action <= 1; action++) {
            KeyEvent event = new KeyEvent(down, SystemClock.uptimeMillis(), action, key,
                    0, 0, -1, 0, 0, InputDevice.SOURCE_DPAD);
            trace.add(SEND, key, action);
            if (key == KeyEvent.KEYCODE_MEDIA_PAUSE) {
                // Do not direct a global media key to another session.
                require(ui(() -> activity.dispatchKeyEvent(event), 60000));
            } else {
                sendKeySync(event);
            }
            trace.add(SENT, key, action);
        }
    }

    private void homeMove(int key) throws Exception {
        View[] before = new View[1];
        require(ui(() -> (before[0] = activity.getCurrentFocus()) != null, 15000));
        send(key);
        await(2, 15000, () -> activity.hasUsableHomeFocus() && activity.getCurrentFocus() != before[0]);
        trace.add(HOME_MOVE, key, 1);
    }

    private boolean home() {
        MainActivity a = activity;
        return a != null && a.layoutReady && a.isTvDevice() && a.hasWindowFocus()
                && a.current != null && a.current.home && a.hasUsableHomeFocus()
                && a.activeOnboarding == null && !a.isOwnModalDialogShowing()
                && !a.privateMode && a.player == null;
    }

    private void open() {
        MainActivity a = activity;
        require(home() && a.activeLine == null && a.activeEpisode == null && a.playingBookmark == null);
        if (!trace.control) a.getWindow().getDecorView().getViewTreeObserver()
                .addOnWindowFocusChangeListener(activityFocus);
        Cms.Site site = new Cms.Site();
        site.key = "download";
        site.api = "";
        site.name = "QA";
        Cms.Video video = new Cms.Video();
        video.title = "QA";
        Cms.Episode episode = new Cms.Episode();
        episode.name = "QA";
        episode.url = fixture.toString();
        trace.add(OPEN);
        if (mode != Mode.idle) {
            a.openPlayer(site, video, episode);
            return;
        }
        // Same controls and sheet without a backend, network request or simulated player state.
        MainActivity.Screen screen = new MainActivity.Screen(() -> {
            a.root = new FrameLayout(a);
            a.root.setFocusable(true);
            a.scroll = null;
            a.playbackLayer = new FrameLayout(a);
            a.root.addView(a.playbackLayer, new FrameLayout.LayoutParams(-1, -1));
            a.playerChrome = new PlayerChrome(a, video, episode, false, site.key);
            a.playbackControls = new PlaybackControls(a, a.playerChrome.dock, a.playerChrome.progress,
                    new VideoOutput(a, false), site, video, episode);
            a.presentRoot(a.root, false);
        });
        screen.player = true;
        a.open(screen, true);
    }

    private boolean output() {
        if (mode == Mode.idle) return activity.player == null;
        if (activity.player != null && activity.prepared && activity.player != movie) {
            trace.add(OBSERVER_LOST);
            throw new IllegalStateException();
        }
        if (movie == null || activity.player != movie || !activity.prepared
                || !movie.hasRenderedFirstFrameOnCurrentSurface() || movie.getCurrentPosition() <= 0
                || !movie.isPlaying()) return false;
        require(movie.isStandardMedia3() && media.matchesTracks(mode != Mode.video));
        trace.add(OUTPUT, media.p, movie.getCurrentPosition());
        return true;
    }

    private int rendered(androidx.media3.exoplayer.DecoderCounters counters) {
        soak.check(counters != null, PlaybackSoak.Gate.COUNTERS);
        counters.ensureUpdated();
        return counters.renderedOutputBufferCount;
    }

    private void soak() throws Exception {
        stage = 13;
        long deadline = SystemClock.uptimeMillis() + soak.timeoutMs();
        MoviePlayer original = movie;
        ProbeMedia initial = media;
        for (;;) {
            boolean done = ui(() -> {
                soak.check(!trace.failed() && activity.current.player && activity.player == original
                        && movie == original && media == initial && preparations == 1
                        && activity.prepared && original.hasRenderedFirstFrameOnCurrentSurface(),
                        PlaybackSoak.Gate.SESSION);
                soak.check(initial.matchesTracks(true), PlaybackSoak.Gate.TRACKS);
                // A sample can land inside a short audio rebuffer. Count it explicitly and
                // still require BOTH output counters to have advanced since the last sample.
                boolean buffering = initial.player.getPlaybackState() == androidx.media3.common.Player.STATE_BUFFERING;
                soak.check(original.isPlaying() || (buffering && initial.player.getPlayWhenReady()
                        && initial.player.getPlaybackSuppressionReason()
                        == androidx.media3.common.Player.PLAYBACK_SUPPRESSION_REASON_NONE),
                        PlaybackSoak.Gate.PLAYING);
                return soak.record(SystemClock.uptimeMillis(), original.getCurrentPosition(),
                        rendered(initial.player.getAudioDecoderCounters()),
                        rendered(initial.player.getVideoDecoderCounters()), buffering);
            }, 60_000);
            sendStatus(1, report(soak.report() + "\n"));
            if (done) return;
            if (SystemClock.uptimeMillis() >= deadline) throw new TimeoutException();
            Thread.sleep(soak.nextDelayMs());
        }
    }

    private void runCase() throws Exception {
        stage = 1;
        getTargetContext().startActivity(new Intent(getTargetContext(), MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        await(1, 90000, this::home);
        trace.add(HOME);
        stage = 2;
        homeMove(KeyEvent.KEYCODE_DPAD_UP);
        homeMove(KeyEvent.KEYCODE_DPAD_DOWN);
        stage = 3;
        require(ui(() -> { open(); return true; }, 30000));
        await(4, 120000, () -> activity.current.player && activity.playbackControls != null
                && activity.hasWindowFocus() && output());
        stage = 5;
        if (ui(() -> activity.playbackControls.isFirstPlayGuideShowing(), 60000)) {
            trace.add(GUIDE);
            send(KeyEvent.KEYCODE_BACK);
            await(5, 60000, () -> !activity.playbackControls.isFirstPlayGuideShowing());
        }
        if (soak != null) soak();
        if (mode == Mode.paused) {
            stage = 6;
            send(KeyEvent.KEYCODE_MEDIA_PAUSE);
            await(6, 60000, () -> !media.player.getPlayWhenReady() && !movie.isPlaying());
            trace.add(PAUSE);
        }
        stage = 7;
        require(ui(() -> {
            owner = activity.playbackControls;
            require(trace.beforeMenu(activity.hasWindowFocus(), activity.activeLine == null,
                    activity.activeEpisode == null, activity.playingBookmark == null,
                    activity.player == movie, owner != null));
            if (media != null) media.snapshot(3);
            activity.showControls(true);
            View button = owner.buttons.get(TvPlayerToolbarOrder.KEY_MORE);
            boolean visible = button != null && button.isShown();
            boolean focused = visible && button.requestFocus() && button.isFocused();
            trace.add(TOOLBAR, bit(visible), bit(focused));
            return focused;
        }, 60000));
        stage = 8;
        send(KeyEvent.KEYCODE_DPAD_CENTER);
        await(9, 120000, this::ready);
        stage = 10;
        send(KeyEvent.KEYCODE_BACK);
        await(10, 60000, () -> trace.afterMenu(!dialog.isShowing(), owner.activeDialog == null && !owner.dialogOpen,
                activity.hasWindowFocus(), activity.getCurrentFocus() != null));
        stage = 11;
        require(ui(() -> {
            require(activity.playbackControls == owner && activity.player == movie);
            int p = media == null ? 0 : media.p;
            trace.add(EXIT, p);
            long start = SystemClock.uptimeMillis(), cpu = SystemClock.currentThreadTimeMillis();
            activity.leavePlayback();
            return trace.afterExit(p, SystemClock.uptimeMillis() - start,
                    SystemClock.currentThreadTimeMillis() - cpu, activity.player == null,
                    activity.playbackControls == null, activity.playbackClock == null);
        }, 60000));
        await(11, 60000, this::home);
        trace.add(RETURNED);
    }

    // Only framework, player and application method names. No arguments, file paths or messages.
    private void sampleMain(long delay) {
        Thread ui = main.getLooper().getThread();
        StringBuilder sample = new StringBuilder("CT127 UI delay=").append(delay)
                .append(" stage=").append(stage).append(" state=").append(ui.getState());
        int frames = 0;
        for (StackTraceElement frame : ui.getStackTrace()) {
            String name = frame.getClassName();
            if (!name.startsWith("java.") && !name.startsWith("android.")
                    && !name.startsWith("androidx.media3.") && !name.startsWith("com.cloud.movie.tv.")) continue;
            sample.append(' ').append(name).append('.').append(frame.getMethodName())
                    .append('#').append(frame.getLineNumber());
            if (++frames == 12) break;
        }
        sendStatus(1, report(sample.append('\n').toString()));
    }

    private void monitor() {
        boolean sample = !trace.control && "1".equals(args.getString("stacks"));
        int ticks = 0;
        while (monitoring) {
            if (trace.beginPing()) main.post(trace::delivered);
            if (sample) {
                long delay = trace.takeStackDelay();
                if (delay >= 0) sampleMain(delay);
            }
            if (!trace.control && ++ticks % 4 == 0) {
                String lines = trace.drain();
                if (!lines.isEmpty()) sendStatus(1, report(lines));
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException done) {
                return;
            }
        }
    }

    private static Bundle report(String lines) {
        Bundle result = new Bundle();
        result.putString("trace", "\n" + lines);
        return result;
    }

    @Override public void onStart() {
        Thread watchdog = new Thread(this::monitor, "ct127-ui-delay");
        boolean ok = false;
        try {
            String target = getTargetContext().getPackageName();
            require(("local.ct127.tv".equals(target) || "local.ct135.tv".equals(target)
                    || "local.ct139.tv".equals(target) || "local.al14.tv".equals(target))
                    && "ct127".equals(args.getString("isolated")));
            mode = Mode.valueOf(args.getString("mode", ""));
            int port = Integer.parseInt(args.getString("port", "18127"));
            require(port >= 1024 && port <= 65535);
            if (args.containsKey("soakSeconds")) {
                require(mode == Mode.audio && !trace.control);
                soak = new PlaybackSoak(Integer.parseInt(args.getString("soakSeconds")), trace);
            }
            fixture = Uri.parse("http://127.0.0.1:" + port
                    + (soak != null ? "/ct135-long.mp4" : mode == Mode.video ? "/ct127-v.mp4" : "/ct127-a.mp4"));
            trace.add(START, Build.VERSION.SDK_INT, mode.ordinal());
            monitoring = true;
            watchdog.start();
            runCase();
            ok = true;
        } catch (TimeoutException timeout) {
            trace.add(TIMEOUT, stage);
        } catch (Exception | LinkageError failure) {
            trace.add(FAILED, stage);
        } finally {
            monitoring = false;
            watchdog.interrupt();
            try {
                watchdog.join(2000);
                if (activity != null) ui(() -> {
                    activity.playbackObserver = null;
                    if (!trace.control) activity.getWindow().getDecorView().getViewTreeObserver()
                            .removeOnWindowFocusChangeListener(activityFocus);
                    if (dialog != null && dialog.isShowing()) dialog.dismiss();
                    if (movie != null && activity.player == movie) activity.releasePlayer();
                    activity.finish();
                    return true;
                }, 5000);
            } catch (Exception cleanup) {
                trace.add(FAILED, 12);
                ok = false;
            }
            ok &= !trace.failed();
            finish(ok ? Activity.RESULT_OK : Activity.RESULT_CANCELED, report(
                    (soak == null ? "" : soak.rejection()) + trace.finish(stage, ok)));
        }
    }
}
