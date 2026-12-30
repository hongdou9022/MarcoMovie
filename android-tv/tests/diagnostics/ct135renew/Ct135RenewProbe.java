package com.cloud.movie.tv;

import android.app.Activity;
import android.app.Dialog;
import android.app.Instrumentation;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import androidx.media3.common.C;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Tracks;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException;
import androidx.media3.datasource.TransferListener;
import androidx.media3.exoplayer.DecoderCounters;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.ExoTimeoutException;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.source.LoadEventInfo;
import androidx.media3.exoplayer.source.MediaLoadData;
import androidx.media3.extractor.ExtractorsFactory;
import java.io.IOException;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import static com.cloud.movie.tv.RenewFixture.*;

/** Enter playback exactly once. Only the production error handler may start a second preparation. */
public final class Ct135RenewProbe extends Instrumentation implements TvPlaybackObserver {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ConcurrentLinkedQueue<String> events = new ConcurrentLinkedQueue<>();
    private final long start = SystemClock.elapsedRealtime();
    private volatile MainActivity activity;
    private volatile String fault, last = "initial";
    private Bundle args;
    private String stage = "isolation";
    private volatile boolean cleanupStarted;
    private RenewFixture fixture;
    private long generation;
    private Cms.Site site;
    private Output old, next;
    private int released, underruns;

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

    private void trace(String value) {
        events.add("CT135RENEW t=" + (SystemClock.elapsedRealtime() - start) + " " + value);
    }

    private void flush() {
        for (String event; (event = events.poll()) != null;) {
            Bundle b = new Bundle();
            b.putString("trace", event);
            sendStatus(1, b);
        }
    }

    private final class Output implements AnalyticsListener, TransferListener {
        final MoviePlayer owner;
        final ExoPlayer player;
        final String sid;
        final int session, hint;
        final AtomicInteger attempts = new AtomicInteger();
        final AtomicLong bytesRead = new AtomicLong();
        private volatile DataSpec watched;
        int first = -1, errors, frames;
        long failedAt = -1, frameAt = -1, recoveredBytes, activeMs, activeSince = -1;
        boolean retired;

        Output(MoviePlayer owner, ExoPlayer player, String sid) {
            this.owner = owner;
            this.player = player;
            this.sid = sid;
            session = activity.playbackSessionId;
            hint = activity.resumeAt;
            trace("prepare session=" + session + " hintMs=" + hint);
        }

        // This unencrypted, single-rendition fixture has exactly one list and no key or init URI.
        private int index(Uri uri) {
            if (!"/seg".equals(uri.getPath())) return -1;
            try {
                int id = Integer.parseInt(uri.getQueryParameter("t"));
                if (id > 0 && id <= 90 && uri.toString().equals(
                        HlsStreamProxy.buildLocalUrl("/seg", sid, id, false))) return id - 1;
            } catch (NumberFormatException ignored) {}
            return -1;
        }

        @Override public void onTransferInitializing(DataSource src, DataSpec spec, boolean network) {
            if (!network) return;
            int n = index(spec.uri);
            if (n == FAILED_SEGMENT) {
                trace("open session=" + session + " index=" + n + " attempt=" + attempts.incrementAndGet()
                        + " offset=" + spec.position + " length=" + spec.length);
            }
        }

        @Override public void onTransferStart(DataSource src, DataSpec spec, boolean network) {
            if (network && index(spec.uri) == FAILED_SEGMENT) watched = spec;
        }

        @Override public void onBytesTransferred(DataSource src, DataSpec spec, boolean network, int bytes) {
            if (spec == watched) bytesRead.addAndGet(bytes);
        }

        @Override public void onTransferEnd(DataSource src, DataSpec spec, boolean network) {
            if (spec == watched) watched = null;
        }

        private void load(String name, EventTime t, LoadEventInfo info, MediaLoadData data) {
            trace(name + " session=" + session + " task=" + info.loadTaskId + " index=" + index(info.dataSpec.uri)
                    + " startMs=" + data.mediaStartTimeMs + " offset=" + info.dataSpec.position
                    + " bytes=" + info.bytesLoaded + " posMs=" + t.currentPlaybackPositionMs);
        }

        @Override public void onLoadStarted(EventTime t, LoadEventInfo info, MediaLoadData data) {
            if (data.dataType != C.DATA_TYPE_MEDIA) return;
            int n = index(info.dataSpec.uri);
            if (n < 0 || data.mediaStartTimeMs != n * SEGMENT_MS) fault = "unexpected_segment";
            if (first < 0) first = n;
            if (n == first || n == FAILED_SEGMENT) load("read", t, info, data);
        }

        @Override public void onLoadCompleted(EventTime t, LoadEventInfo info, MediaLoadData data) {
            if (data.dataType != C.DATA_TYPE_MEDIA) return;
            int n = index(info.dataSpec.uri);
            if (n == first || n == FAILED_SEGMENT) load("complete", t, info, data);
            if (n != FAILED_SEGMENT) return;
            if (this != next || info.dataSpec.position != 0) fault = "expired_completed";
            recoveredBytes = info.bytesLoaded;
        }

        private int response(Throwable error) {
            for (Throwable cause = error; cause != null; cause = cause.getCause()) {
                if (cause instanceof InvalidResponseCodeException) {
                    InvalidResponseCodeException e = (InvalidResponseCodeException) cause;
                    if (index(e.dataSpec.uri) == FAILED_SEGMENT) return e.responseCode;
                }
            }
            return -1;
        }

        @Override public void onLoadError(EventTime t, LoadEventInfo info, MediaLoadData data,
                IOException error, boolean canceled) {
            int http = response(error);
            load("load_error http=" + http + " canceled=" + canceled, t, info, data);
            if (this != old || data.dataType != C.DATA_TYPE_MEDIA || http != fixture.status
                    || index(info.dataSpec.uri) != FAILED_SEGMENT) fault = "unexpected_load_error";
            errors++;
        }

        @Override public void onIsPlayingChanged(EventTime t, boolean playing) {
            if (playing && activeSince < 0) activeSince = t.realtimeMs;
            if (!playing && activeSince >= 0) {
                activeMs += t.realtimeMs - activeSince;
                activeSince = -1;
            }
        }

        @Override public void onPlayerError(EventTime t, PlaybackException error) {
            int http = response(error);
            if (this != old || failedAt >= 0 || error.errorCode != 2004 || http != fixture.status)
                fault = "player_" + error.errorCode;
            if (error.errorCode == PlaybackException.ERROR_CODE_TIMEOUT) {
                int operation = -1;
                Throwable cause = error.getCause();
                for (int i = 0; i < 12 && cause != null; i++, cause = cause.getCause()) {
                    if (cause instanceof ExoTimeoutException) {
                        operation = ((ExoTimeoutException) cause).timeoutOperation;
                        break;
                    }
                }
                trace("timeout session=" + session + " operation=" + operation
                        + " cleanupStarted=" + cleanupStarted);
            }
            failedAt = t.currentPlaybackPositionMs;
            trace("player_error code=" + error.errorCode + " http=" + http + " posMs=" + failedAt
                    + " playedMs=" + activePlayback(activeMs, activeSince, t.realtimeMs)
                    + " loadErrors=" + errors + " attempts=" + attempts.get());
        }

        @Override public void onRenderedFirstFrame(EventTime t, Object surface, long when) {
            if (frames++ == 0) frameAt = t.currentPlaybackPositionMs;
            trace("frame session=" + session + " posMs=" + t.currentPlaybackPositionMs);
        }

        @Override public void onAudioUnderrun(EventTime t, int size, long length, long idle) {
            underruns++;
        }

        @Override public void onPlayerReleased(EventTime t) {
            if (retired) fault = "double_release";
            retired = true;
            released++;
        }
    }

    @Override public ExtractorsFactory observeLoopback(MoviePlayer owner, Uri address,
            ExoPlayer player, DefaultDataSource.Factory data, ExtractorsFactory extractors) {
        String sid = address.getQueryParameter("sid");
        if (Looper.myLooper() != Looper.getMainLooper() || sid == null || activity.player != owner
                || !HlsStreamProxy.buildLocalUrl("/hls", sid, 0, false).equals(address.toString())
                || activity.activeLine != fixture.line || activity.activeEpisode != fixture.episode
                || next != null || (old != null && (player == old.player || owner == old.owner
                || sid.equals(old.sid) || activity.playbackSessionId == old.session))) {
            fault = "unexpected_prepare";
            return extractors;
        }
        Output out = new Output(owner, player, sid);
        if (old == null) {
            old = out;
            if (out.hint != 0 || fixture.renewed()) fault = "dirty_start";
        } else {
            next = out;
            if (!fixture.renewed() || !old.owner.failedMediaSegment()
                    || old.owner.libraryHttpStatus() != fixture.status) fault = "not_renewed";
        }
        player.addAnalyticsListener(out);
        data.setTransferListener(out); // Outer factory only. Keep MoviePlayer's underlying listener.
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

    private void await(String name, long budget, Callable<Boolean> condition) throws Exception {
        stage = name;
        trace("stage=" + name);
        long end = SystemClock.uptimeMillis() + budget;
        while (true) {
            flush();
            long left = end - SystemClock.uptimeMillis();
            if (left <= 0) throw new TimeoutException();
            if (ui(() -> {
                check(fault == null, "callback");
                if (site != null) {
                    check(CloudTvTvStation.of(activity).generation() == generation
                            && !activity.privateMode && !activity.isFinishing() && !activity.isDestroyed(), "session");
                }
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
        stage = "preflight";
        CloudTvTvStation login = CloudTvTvStation.of(getTargetContext());
        check(login.persisted(), "login");
        String api = labApi(login.service());
        generation = login.generation();
        fixture.fresh();
        trace("run=" + fixture.run + " http=" + fixture.status + " api=" + android.os.Build.VERSION.SDK_INT);
        getTargetContext().startActivity(new Intent(getTargetContext(), MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        await("home", 90000, this::home);
        await("managed", 30000, () -> {
            MainActivity a = activity;
            check(home() && a.activeLine == null && a.activeEpisode == null
                    && a.playbackObserver == null && a.resumeAt == 0, "dirty_start");
            check(login.persisted() && login.generation() == generation && a.config != null, "login");
            Cms.Site found = null;
            for (Cms.Site s : a.config.sites) {
                if (!"ct_lab1".equals(CloudTvManagedSites.wireKey(s))) continue;
                check(found == null && labSite(s, api) && CloudTvManagedSites.managed(a, s), "lab_site");
                found = s;
            }
            if (found == null) return false;
            check(TvPlaybackRecovery.online(a) && TvPlaybackRecovery.allowBackup(a, found), "recovery_disabled");
            check(a.prefs.getBoolean("cloudtv.resume", true) && a.prefs.getBoolean(Prefs.HLS_PROXY_ENABLED, true)
                    && a.prefs.getFloat(Prefs.PLAY_SPEED, 1f) == 1f, "settings");
            site = found;
            a.playbackObserver = this;
            a.resolvePlayer(site, fixture.video, fixture.line, fixture.episode);
            return true;
        });
    }

    private boolean seek, confirmed;
    private int target;
    private long before;

    // Position alone does not qualify a segment for recovery. Count active playback
    // from the listener. A single remote seek still uses the original deadline.
    private boolean renewal() {
        if (seek && !confirmed) {
            MainActivity a = activity;
            MoviePlayer player = old.owner;
            check(!old.retired && a.player == player && a.playbackSessionId == old.session
                    && next == null && !fixture.renewed(), "seek_owner");
            int pos = player.getCurrentPosition();
            if (target == 0) {
                long played = activePlayback(old.activeMs, old.activeSince, SystemClock.elapsedRealtime());
                last = "before seek playedMs=" + played + " posMs=" + pos;
                if (played < 60000 || !a.prepared || !player.isPlaying() || player.isSeekInFlight()) return false;
                check(pos >= 0 && pos < 94000, "missed_seek");
                before = player.seekGeneration();
                PlaybackController.remoteSeekDelta(a, 96000L - pos);
                target = a.seekBatch.position(a.player, a.playbackSessionId, -1);
                check(target > pos, "not_queued");
                trace("seek queued=" + target + " generation=" + before + " playedMs=" + played + " from=" + pos);
                return false;
            }
            last = "seek target=" + target + " posMs=" + pos + " issued=" + player.seekGeneration()
                    + " done=" + player.completedSeekGeneration();
            if (!a.prepared || player.isSeekInFlight() || !player.isPlaying()
                    || !player.hasRenderedFirstFrameOnCurrentSurface()
                    || !reached(target, before, player.seekGeneration(), player.completedSeekGeneration(),
                            player.lastSeekTargetMs(), pos)) return false;
            trace("confirmed " + last);
            confirmed = true;
        }
        return sample(true);
    }

    private int checkpoint, buffers;
    private long lastSample;

    private boolean sample(boolean renewed) {
        MainActivity a = activity;
        check(a.playerChrome == null || !a.playerChrome.terminalError, "terminal");
        Output out = renewed ? next : old;
        if (out == null || !a.prepared || a.player == null) {
            if (renewed && SystemClock.elapsedRealtime() - lastSample >= 30000) {
                lastSample = SystemClock.elapsedRealtime();
                last = "waiting posMs=" + (a.player == old.owner ? old.owner.getCurrentPosition() : -1)
                        + " failedAt=" + old.failedAt + " marked=" + fixture.renewed()
                        + " attempts=" + old.attempts.get() + " released=" + released;
                trace(last);
            }
            return false;
        }
        MoviePlayer movie = out.owner;
        check(!out.retired && a.player == movie && a.playbackSessionId == out.session && movie.isStandardMedia3()
                && a.activeLine == fixture.line && a.activeEpisode == fixture.episode && a.playbackControls != null
                && a.playbackControls.video == fixture.video && a.playingBookmark != null
                && fixture.video.id.equals(a.playingBookmark.id), "wrong_owner");
        Tracks tracks = out.player.getCurrentTracks();
        boolean av = tracks.isTypeSelected(C.TRACK_TYPE_AUDIO) && tracks.isTypeSelected(C.TRACK_TYPE_VIDEO);
        DecoderCounters counters = out.player.getVideoDecoderCounters();
        if (counters != null) counters.ensureUpdated();
        int rendered = counters == null ? 0 : counters.renderedOutputBufferCount;
        int pos = movie.getCurrentPosition();
        boolean playing = movie.isPlaying() && movie.hasRenderedFirstFrameOnCurrentSurface() && !movie.isSeekInFlight();
        last = "session=" + out.session + " posMs=" + pos + " rendered=" + rendered + " av=" + av
                + " playing=" + playing + " first=" + out.first + " frames=" + out.frames
                + " released=" + released + " underruns=" + underruns;
        if (out.first < 0 || !playing || !av || out.frames == 0 || rendered == 0) return false;
        if (!renewed) {
            check(out.first == 0 && out.frameAt < 4000 && !fixture.renewed(), "not_from_start");
            trace("initial " + last);
            return true;
        }
        check(old.retired && released == 1 && old.errors > 0 && old.attempts.get() > 0
                && fixture.renewed() && CloudTvManagedSites.managed(a, site), "renewal_chain");
        if (checkpoint == 0) {
            resume(old.failedAt, out.hint, out.first, out.frameAt);
            trace("resumed " + last);
            checkpoint = -1;
        }
        if (pos < (FAILED_SEGMENT + 1) * SEGMENT_MS) return false;
        check(out.attempts.get() > 0 && out.recoveredBytes > 0
                && out.bytesRead.get() >= out.recoveredBytes, "missing_recovered_bytes");
        if (checkpoint < 0) {
            checkpoint = pos;
            buffers = rendered;
            trace("crossed " + last);
        }
        if (pos < checkpoint + 1000 || rendered <= buffers) return false;
        trace("continued " + last + " deltaFrames=" + (rendered - buffers)
                + " newAttempts=" + out.attempts.get() + " readBytes=" + out.bytesRead.get());
        return true;
    }

    private void leave() throws Exception {
        await("exit", 15000, () -> {
            MainActivity a = activity;
            check(a.player == next.owner && a.prepared && !a.player.isSeekInFlight(), "exit_owner");
            a.leavePlayback();
            check(a.player == null && a.playbackControls == null && a.playbackClock == null
                    && a.activeLine == null && a.activeEpisode == null, "not_detached");
            return true;
        });
        await("returned", 45000, () -> home() && next.retired && released == 2);
        trace("home=1 detached=1 released=" + released);
    }

    private void clean() throws Exception {
        if (activity == null) return;
        ui(() -> {
            MainActivity a = activity;
            if (a.playbackObserver == this) {
                a.playbackObserver = null;
                if (a.player != null || a.playbackControls != null) a.releasePlayer();
                a.clearPlaybackLoading();
            }
            a.finish();
            return true;
        }, 15000);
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
            isolated(getTargetContext().getPackageName(), getContext().getPackageName(), args.getString("isolated"));
            seek = seekApproach(args.getString("approach"));
            fixture = new RenewFixture(args.getString("run"), args.getString("status"), PORT);
            open();
            await("initial", 45000, () -> sample(false));
            await("renewal", 210000, this::renewal);
            stage = "origin";
            trace(fixture.confirm(next.first, next.recoveredBytes));
            leave();
        } catch (Exception | LinkageError e) {
            error = failure(e);
        } finally {
            cleanupStarted = true;
            try { clean(); }
            catch (Exception | LinkageError e) {
                if (error == null) error = "cleanup";
            }
            flush();
            if (error == null) error = fault;
            Bundle result = new Bundle();
            boolean ok = error == null;
            result.putString("ct135renew", ok ? (seek ? "PASS_seek_" : "PASS_") + fixture.status
                    : "FAIL_" + stage + "_" + error);
            if (!ok) result.putString("last", last);
            finish(ok ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
        }
    }
}
