package com.cloud.movie.tv;

import android.app.Activity;
import android.app.Dialog;
import android.app.Instrumentation;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import androidx.media3.common.C;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Tracks;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.ExoTimeoutException;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.source.LoadEventInfo;
import androidx.media3.exoplayer.source.MediaLoadData;
import androidx.media3.extractor.ExtractorsFactory;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import static com.cloud.movie.tv.SwitchFixture.*;

/** Standalone instrumentation for an already signed-in, disposable synthetic TV installation. */
public final class Ct135SwitchProbe extends Instrumentation implements TvPlaybackObserver {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final int pid = Process.myPid();
    private final long start = SystemClock.uptimeMillis();
    private volatile MainActivity activity;
    private volatile String fault;
    private volatile String playerFault;
    private volatile String transition;
    private volatile String last = "initial";
    private Bundle args;
    private String stage = "isolation", phase, witness;
    private SwitchFixture fixture;
    private long generation;
    private boolean installed;
    // Accessed on the main looper only.
    private Cms.Episode expected;
    private Output output;
    private int opened, released, underruns;
    private long exitTime;
    private long requestTime;
    private int exitPosition;

    @Override public void onCreate(Bundle params) {
        super.onCreate(params);
        args = params == null ? new Bundle() : params;
        start();
    }

    @Override public void callActivityOnCreate(Activity target, Bundle state) {
        super.callActivityOnCreate(target, state);
        if (!(target instanceof MainActivity)) return;
        if (activity != null) fault = "activity_recreated";
        else activity = (MainActivity) target;
    }

    @Override public void key(Dialog d, KeyEvent event) {}
    @Override public void more(PlaybackControls controls) {}
    @Override public void created(Dialog dialog) {}
    @Override public void beforeShow(Dialog dialog, View panel) {}
    @Override public void shown(Dialog dialog) {}

    private final class Output implements AnalyticsListener {
        final MoviePlayer owner;
        final ExoPlayer player;
        final String uri;
        final int session;
        final int number;
        int loads, frames;
        boolean retired;

        Output(MoviePlayer owner, ExoPlayer player, String uri) {
            this.owner = owner;
            this.player = player;
            this.uri = uri;
            session = activity.playbackSessionId;
            number = opened + 1;
        }

        @Override public void onLoadStarted(EventTime event, LoadEventInfo info, MediaLoadData data) {
            if (data.dataType != C.DATA_TYPE_MEDIA) return;
            if (!uri.equals(info.dataSpec.uri.toString())) fault = "unexpected_media";
            else loads++;
        }

        @Override public void onRenderedFirstFrame(EventTime time, Object target, long when) {
            frames++;
        }

        @Override public void onAudioUnderrun(EventTime time, int size, long length, long idle) {
            underruns++;
        }

        @Override public void onPlayerError(EventTime event, PlaybackException error) {
            // A timeout while releasing the previous decoder can be delivered after the
            // probe has begun checking its successor. Keep the failure and the real owner.
            if (playerFault == null) {
                Throwable cause = error.getCause();
                String operation = "other";
                if (cause instanceof ExoTimeoutException) {
                    int op = ((ExoTimeoutException) cause).timeoutOperation;
                    operation = op == ExoTimeoutException.TIMEOUT_OPERATION_RELEASE ? "release"
                            : op == ExoTimeoutException.TIMEOUT_OPERATION_DETACH_SURFACE ? "detach"
                            : op == ExoTimeoutException.TIMEOUT_OPERATION_SET_FOREGROUND_MODE ? "foreground"
                            : "unknown_timeout";
                }
                playerFault = "player=" + number + " session=" + session
                        + " currentSession=" + activity.playbackSessionId
                        + " bound=" + (activity.player == owner) + " released=" + retired
                        + " code=" + error.errorCode + " operation=" + operation
                        + " at=" + (SystemClock.uptimeMillis() - start);
            }
            if (fault == null) fault = "player_" + error.errorCode;
        }

        @Override public void onPlayerReleased(EventTime time) {
            if (retired) fault = "double_release";
            retired = true;
            released++;
        }
    }

    // Observe only. No replacement media source, network listener, extractor or player.
    @Override public ExtractorsFactory observeLoopback(MoviePlayer owner, Uri address,
            ExoPlayer player, DefaultDataSource.Factory data, ExtractorsFactory extractors) {
        if (Looper.myLooper() != Looper.getMainLooper() || expected == null || activity.player != owner
                || activity.activeEpisode != expected || !fixture.address(expected).equals(address.toString())
                || (output != null && (owner == output.owner || player == output.player
                        || activity.playbackSessionId == output.session))) {
            fault = "unexpected_prepare";
        } else {
            output = new Output(owner, player, address.toString());
            player.addAnalyticsListener(output);
            opened++;
            expected = null;
        }
        return extractors;
    }

    private <T> T ui(Callable<T> task, long budget) throws Exception {
        FutureTask<T> call = new FutureTask<>(task);
        check(main.post(call), "queue");
        try {
            return call.get(budget, TimeUnit.MILLISECONDS);
        } finally {
            main.removeCallbacks(call);
        }
    }

    private void report(String event) {
        Bundle b = new Bundle();
        b.putString("trace", "CT135SWITCH t=" + (SystemClock.uptimeMillis() - start)
                + " stage=" + stage + " " + event);
        sendStatus(1, b);
    }

    private void await(String name, long budget, Callable<Boolean> condition) throws Exception {
        stage = name;
        report("begin");
        long end = SystemClock.uptimeMillis() + budget;
        while (true) {
            long left = end - SystemClock.uptimeMillis();
            if (left <= 0) throw new TimeoutException();
            if (ui(() -> {
                check(fault == null, "callback");
                if (installed) check(CloudTvTvStation.of(activity).generation() == generation
                        && !activity.privateMode && !activity.isFinishing() && !activity.isDestroyed(), "session");
                return condition.call();
            }, left)) return;
            Thread.sleep(300);
        }
    }

    private boolean home() {
        MainActivity a = activity;
        return a != null && a.layoutReady && a.foreground && a.isTvDevice() && a.hasWindowFocus()
                && a.current != null && a.current.home && a.hasUsableHomeFocus()
                && a.activeOnboarding == null && !a.isOwnModalDialogShowing()
                && !a.privateMode && a.player == null && a.playbackControls == null;
    }

    private void open() throws Exception {
        getTargetContext().startActivity(new Intent(getTargetContext(), MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        await("home", 90000, this::home);
        report("ready pid=" + pid + " api=" + android.os.Build.VERSION.SDK_INT);
        await("catalog", 30000, () -> {
            MainActivity a = activity;
            check(home() && a.activeLine == null && a.activeEpisode == null
                    && a.playbackObserver == null && a.resumeAt == 0, "dirty_start");
            check(CloudTvTvStation.of(a).persisted() && a.config != null, "login");
            generation = CloudTvTvStation.of(a).generation();
            check(a.prefs.getBoolean("cloudtv.resume", true), "resume_disabled");
            // PlaybackControls normalizes non-default legacy speed during construction.
            check(a.prefs.getFloat(Prefs.PLAY_SPEED, 1f) == 1f, "nondefault_speed");
            check(CloudTvManagedSites.independent(fixture.site), "local_source");
            WatchHistory.Entry entry = fixture.find(a.watchHistory());
            check(!WatchHistory.isCorrupted(), "bad_history");
            Cms.Line line = fixture.first;
            expected = fixture.a1;
            if ("seed".equals(phase)) {
                check(entry == null, "reuse_run");
            } else {
                // Keep compare-and-reject strict. Record only the numeric values of this synthetic entry.
                last = entry == null ? "historyMissing=1" : "actualPosition=" + entry.position
                        + " actualDuration=" + entry.duration + " actualUpdated=" + entry.updated;
                HistoryResumeMatcher.EpisodeMatch found = fixture.verify(args.getString("receipt"), pid, entry);
                line = found.line;
                expected = found.episode;
                TvCrossSourceHistoryMerger.EpisodeResumeMatch match =
                        PlaybackController.lookupSavedBookmarkResult(a, fixture.site, fixture.video, line, expected);
                check(match != null && !match.fromCrossSource && match.resumePositionMs == entry.position,
                        "lookup_failed");
                // The observer only compares this number. resolvePlayer must discover the seek itself.
                resumeExpected = entry.position;
            }
            synchronized (a) {
                check(!a.engines.containsKey(SITE), "engine_busy");
                a.engines.put(SITE, fixture);
            }
            installed = true;
            a.playbackObserver = this;
            requestTime = SystemClock.uptimeMillis();
            a.resolvePlayer(fixture.site, fixture.video, line, expected);
            return true;
        });
    }

    private int resumeExpected;

    private void play(String name, Cms.Episode episode, int number, int target) throws Exception {
        Progress progress = new Progress();
        String[] evidence = new String[1];
        await(name, 180000, () -> {
            MainActivity a = activity;
            check(a.playerChrome == null || !a.playerChrome.terminalError, "terminal");
            last = "requests=" + fixture.requests + " opened=" + opened + " released=" + released
                    + " prepared=" + a.prepared + " bound=" + (a.player != null);
            if (expected != null || output == null || !a.prepared || a.player == null) return false;
            MoviePlayer movie = output.owner;
            Cms.Line line = episode == fixture.b2 ? fixture.second : fixture.first;
            check(opened == number && fixture.requests == number && !output.retired && a.player == movie
                    && a.playbackSessionId == output.session && movie.isStandardMedia3()
                    && a.activeLine == line && a.activeEpisode == episode && a.playbackControls != null
                    && a.playbackControls.video == fixture.video && a.playingBookmark != null
                    && fixture.video.id.equals(a.playingBookmark.id) && line.name.equals(a.playingBookmark.line)
                    && episode.name.equals(a.playingBookmark.episode)
                    && line.episodes.indexOf(episode) == a.playingBookmark.index, "wrong_owner");
            Tracks tracks = output.player.getCurrentTracks();
            int pos = movie.getCurrentPosition(), duration = movie.getDuration();
            boolean audio = tracks.isTypeSelected(C.TRACK_TYPE_AUDIO);
            boolean video = tracks.isTypeSelected(C.TRACK_TYPE_VIDEO);
            boolean frame = movie.hasRenderedFirstFrameOnCurrentSurface();
            boolean playing = movie.isPlaying();
            last += " frame=" + frame + " frames=" + output.frames + " loads=" + output.loads
                    + " audio=" + audio + " video=" + video + " playing=" + playing + " pos=" + pos
                    + " duration=" + duration + " expected=" + target + " seek=" + movie.lastSeekTargetMs()
                    + " completed=" + movie.completedSeekGeneration() + " underruns=" + underruns;
            if (released != number - 1 || output.loads == 0 || output.frames == 0 || duration <= 0
                    || !progress.sample(frame, audio, video, playing, pos, target, movie.lastSeekTargetMs(),
                            movie.seekGeneration(), movie.completedSeekGeneration(),
                            SystemClock.uptimeMillis() - requestTime)) return false;
            check((episode == fixture.a1) != longClip(duration), "duration");
            evidence[0] = "output=1 audio=1 video=1 frame=" + output.frames + " loads=" + output.loads
                    + " opened=" + opened + " released=" + released + " session=" + output.session
                    + " start=" + progress.start + " pos=" + pos + " duration=" + duration
                    + " expected=" + target + " seek=" + movie.lastSeekTargetMs()
                    + " confirmed=" + movie.completedSeekGeneration() + " underruns=" + underruns;
            return true;
        });
        report(evidence[0]);
    }

    private int advance(int number, int delta) throws Exception {
        int[] target = {-1}, buffering = {0};
        // Output was verified in a previous main-thread turn. Recheck the same
        // owner atomically with the action. No seek is posted while buffering.
        await("advance", 60000, () -> {
            MainActivity a = activity;
            boolean owns = opened == number && !output.retired && a.player == output.owner
                    && a.prepared && a.playbackSessionId == output.session;
            if (!owns) {
                last = "expected=" + number + " opened=" + opened + " retired=" + output.retired
                        + " prepared=" + a.prepared + " session=" + output.session
                        + " currentSession=" + a.playbackSessionId + " bound=" + (a.player == output.owner);
                throw new Failure("seek_owner");
            }
            int state = output.player.getPlaybackState();
            boolean intent = output.player.getPlayWhenReady();
            boolean suppressed = output.player.getPlaybackSuppressionReason()
                    != Player.PLAYBACK_SUPPRESSION_REASON_NONE;
            boolean playing = a.player.isPlaying();
            last = "session=" + output.session + " playing=" + playing + " state=" + state
                    + " intent=" + intent + " suppressed=" + suppressed + " bufferingChecks=" + buffering[0];
            if (!readyForSeek(playing, intent, suppressed, state == Player.STATE_BUFFERING)) {
                buffering[0]++;
                return false;
            }
            requestTime = SystemClock.uptimeMillis();
            PlaybackController.remoteSeekDelta(a, delta);
            target[0] = a.seekBatch.position(a.player, a.playbackSessionId, -1);
            check(target[0] >= delta, "seek_not_queued");
            return true; // Production handler flushes the batch and updates history.
        });
        report("player=" + number + " target=" + target[0] + " bufferingChecks=" + buffering[0]);
        return target[0];
    }

    private void measure(String action, Runnable change) {
        int previous = activity.playbackSessionId;
        long t = SystemClock.uptimeMillis();
        long cpu = SystemClock.currentThreadTimeMillis();
        try {
            change.run();
        } finally {
            transition = "op=" + action + " from=" + previous + " to=" + activity.playbackSessionId
                    + " elapsed=" + (SystemClock.uptimeMillis() - t)
                    + " cpu=" + (SystemClock.currentThreadTimeMillis() - cpu);
        }
    }

    private void switchEpisodes() throws Exception {
        play("A1", fixture.a1, 1, 0);
        await("next", 60000, () -> {
            expected = fixture.a2;
            requestTime = SystemClock.uptimeMillis();
            measure("next", () -> check(activity.playbackControls.step(1), "step"));
            return true;
        });
        report(transition);
        play("A2", fixture.a2, 2, 0);
        play("A2_seek", fixture.a2, 2, advance(2, 600000));
        int[] anchor = new int[1];
        await("line", 60000, () -> {
            MainActivity a = activity;
            check(a.player == output.owner && a.prepared, "switch_owner");
            TvInPlayerSourceSwitcher.TargetResolution to = fixture.target(a.activeLine, a.activeEpisode,
                    a.player.getCurrentPosition());
            expected = to.episode;
            anchor[0] = to.resumePosMs;
            PlaybackControls.markSleepTimerInPlaceSwitch();
            requestTime = SystemClock.uptimeMillis();
            measure("line", () -> a.changeEpisode(fixture.site, fixture.video, to.line,
                    to.episode, to.resumePosMs));
            return true;
        });
        report(transition);
        play("B2", fixture.b2, 3, anchor[0]);
        // A second, distinct seek makes stale A2 progress detectable after restart.
        play("B2_seek", fixture.b2, 3, advance(3, 180000));
    }

    private void leave() throws Exception {
        MainActivity a = activity;
        await("exit", 60000, () -> {
            check(a.player == output.owner && a.prepared && a.activeEpisode == fixture.b2
                    && !a.player.isSeekInFlight() && !a.seekBatch.belongsTo(a.player, a.playbackSessionId), "exit_owner");
            exitPosition = a.player.getCurrentPosition();
            exitTime = System.currentTimeMillis();
            measure("exit", a::leavePlayback);
            check(a.player == null && a.playbackControls == null && a.playbackClock == null
                    && a.activeLine == null && a.activeEpisode == null, "not_detached");
            return true;
        });
        report(transition);
        await("returned", 90000, () -> {
            boolean returned = home();
            last = "home=" + returned + " opened=" + opened + " released=" + released;
            return returned && released == opened;
        });
        report("home=1 detached=1 opened=" + opened + " released=" + released + " exit=" + exitPosition);
        stage = "stored";
        // Fence the app's existing writes. No probe edit, upsert, resumeAt assignment or synthetic checkpoint.
        WatchHistory.Persistence store = ui(a::historyPersistence, 15000);
        WatchHistory.Entry entry = WatchHistory.STORAGE_EXECUTOR.submit(() -> {
            check(!store.readCorruptedPref(), "corrupt");
            return fixture.find(WatchHistory.read(store.readRaw()));
        }).get(30000, TimeUnit.MILLISECONDS);
        fixture.match(entry);
        check(entry.updated >= exitTime && entry.position >= exitPosition - 1000
                && entry.position <= exitPosition + 5000, "stale_exit");
        if ("resume".equals(phase)) check(entry.position > resumeExpected, "no_advance");
        else witness = fixture.receipt(pid, entry);
        report("line=B episode=2 saved=" + entry.position + " duration=" + entry.duration);
    }

    private void clean() throws Exception {
        if (activity == null) return;
        ui(() -> {
            MainActivity a = activity;
            if (installed) {
                try {
                    if (a.player != null || a.playbackControls != null) a.releasePlayer();
                    a.clearPlaybackLoading();
                } finally {
                    if (a.playbackObserver == this) a.playbackObserver = null;
                    synchronized (a) {
                        if (a.engines.get(SITE) == fixture) a.engines.remove(SITE);
                    }
                }
            }
            a.finish();
            return true;
        }, 30000);
    }

    private String failure(Throwable cause) {
        if (fault != null) return fault;
        if (cause instanceof ExecutionException && cause.getCause() != null) cause = cause.getCause();
        if (cause instanceof Failure) return cause.getMessage();
        return cause instanceof TimeoutException ? "timeout" : cause.getClass().getSimpleName();
    }

    @Override public void onStart() {
        String error = null;
        try {
            phase = args.getString("phase");
            String run = args.getString("run");
            isolated(getTargetContext().getPackageName(), getContext().getPackageName(),
                    args.getString("isolated"), phase, run);
            check("resume".equals(phase) == args.containsKey("receipt"), "receipt_required");
            fixture = new SwitchFixture(run);
            open();
            if ("seed".equals(phase)) switchEpisodes();
            else play("resume_B2", fixture.b2, 1, resumeExpected);
            leave();
        } catch (Exception | LinkageError e) {
            error = failure(e);
        } finally {
            try { clean(); }
            catch (Exception | LinkageError e) {
                if (error == null) error = "cleanup";
            }
            if (error == null) error = fault;
            Bundle result = new Bundle();
            boolean ok = error == null;
            result.putString("ct135switch", ok ? "PASS_" + phase : "FAIL_" + stage + "_" + error);
            result.putInt("pid", pid);
            if (!ok) result.putString("last", last);
            if (!ok && transition != null) result.putString("transition", transition);
            if (playerFault != null) result.putString("playerError", playerFault);
            if (ok && witness != null) result.putString("receipt", witness);
            finish(ok ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
        }
    }
}
