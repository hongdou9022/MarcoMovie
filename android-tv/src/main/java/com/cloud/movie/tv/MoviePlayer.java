package com.cloud.movie.tv;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Surface;

import androidx.media3.common.C;
import androidx.media3.common.Timeline;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.StuckPlayerException;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer.DecoderInitializationException;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.ForwardingTimeline;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.WrappingMediaSource;

import okhttp3.ConnectionPool;
import okhttp3.OkHttpClient;

import java.net.URL;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * Small Media3 adapter for the app's existing TV controls. All player access is marshalled to the
 * main looper, including reads made by device instrumentation.
 */
public class MoviePlayer {
    public interface OnPreparedListener {
        void onPrepared(MoviePlayer player);
    }

    public interface OnCompletionListener {
        void onCompletion(MoviePlayer player);
    }

    interface OnPlayIntentListener {
        void changed(boolean wantsPlayback);
    }

    private OnPlayIntentListener playIntentListener;

    void setOnPlayIntentListener(OnPlayIntentListener listener) {
        playIntentListener = listener;
    }

    // Called on the main looper. Buffering alone must never release the screen.
    protected final void notifyPlayIntent(boolean wantsPlayback) {
        if (playIntentListener != null) playIntentListener.changed(wantsPlayback);
    }

    /** Optional TV marker observer, not a command or a seek request acknowledgement. */
    interface OnSeekPositionListener {
        void position(MoviePlayer player, long actualPosition);
    }

    private OnSeekPositionListener seekPositionListener;
    private final Object seekClockLock = new Object();
    private volatile long seekGeneration;
    private volatile long completedSeekGeneration;
    private volatile int lastSeekTargetMs = -1;
    private volatile int lastSeekPrePosMs = -1;
    private volatile long exoPendingSeekGen;
    private volatile boolean exoSeekDiscontinuitySeen;

    void setOnSeekPositionListener(OnSeekPositionListener listener) {
        onMain(
                () -> {
                    seekPositionListener = listener;
                    return null;
                });
    }

    protected final void observeSeekPosition(long actualPosition) {
        if (seekPositionListener != null) seekPositionListener.position(this, actualPosition);
    }

    protected final long beginSeek(int targetMs, int prePosMs) {
        synchronized (seekClockLock) {
            lastSeekTargetMs = Math.max(0, targetMs);
            lastSeekPrePosMs = prePosMs;
            seekGeneration++;
            return seekGeneration;
        }
    }

    protected final void confirmSeekCompleted(long targetGen) {
        synchronized (seekClockLock) {
            if (targetGen <= 0L) return;
            long bounded = Math.min(targetGen, seekGeneration);
            if (bounded > completedSeekGeneration) {
                completedSeekGeneration = bounded;
            }
        }
    }

    protected final void resetSeekClockState() {
        synchronized (seekClockLock) {
            seekGeneration = 0L;
            completedSeekGeneration = 0L;
            lastSeekTargetMs = -1;
            lastSeekPrePosMs = -1;
        }
    }

    boolean supportsSeekConfirmation() {
        return true;
    }

    boolean isSeekInFlight() {
        return supportsSeekConfirmation() && seekGeneration > completedSeekGeneration;
    }

    long seekGeneration() {
        return seekGeneration;
    }

    long completedSeekGeneration() {
        return completedSeekGeneration;
    }

    int lastSeekTargetMs() {
        return lastSeekTargetMs;
    }

    int lastSeekPrePosMs() {
        return lastSeekPrePosMs;
    }

    public interface OnVideoSizeChangedListener {
        void onVideoSizeChanged(MoviePlayer player, int width, int height);
    }

    public interface OnErrorListener {
        boolean onError(MoviePlayer player, int what, int extra);
    }

    public interface OnTextTracksChangedListener {
        void onTextTracksChanged();
    }

    public interface OnAudioTracksChangedListener {
        void onAudioTracksChanged();
    }

    private OnTextTracksChangedListener textTracksChangedListener;
    private OnAudioTracksChangedListener audioTracksChangedListener;

    public void setOnTextTracksChangedListener(OnTextTracksChangedListener listener) {
        onMain(
                () -> {
                    textTracksChangedListener = listener;
                    return null;
                });
    }

    public void setOnAudioTracksChangedListener(OnAudioTracksChangedListener listener) {
        onMain(
                () -> {
                    audioTracksChangedListener = listener;
                    return null;
                });
    }

    private static volatile String sDefaultUserAgent = null;
    private static volatile OkHttpClient sharedMediaHttp;

    static OkHttpClient mediaHttpClient() {
        OkHttpClient existing = sharedMediaHttp;
        if (existing != null) return existing;
        synchronized (MoviePlayer.class) {
            if (sharedMediaHttp == null) {
                sharedMediaHttp =
                        new OkHttpClient.Builder()
                                .connectTimeout(15, TimeUnit.SECONDS)
                                .readTimeout(30, TimeUnit.SECONDS)
                                .followRedirects(true)
                                .followSslRedirects(true)
                                .retryOnConnectionFailure(true)
                                .connectionPool(new ConnectionPool(8, 5, TimeUnit.MINUTES))
                                .build();
            }
            return sharedMediaHttp;
        }
    }

    static int safeBufferBytes(long maxHeapBytes) {
        long minBytes = 48L * 1024L * 1024L;
        long maxBytes = 256L * 1024L * 1024L;
        long scaled = (maxHeapBytes * 45L) / 100L;
        return (int) Math.max(minBytes, Math.min(maxBytes, scaled));
    }

    static boolean isPlatformSoftwareDecoder(String decoderName) {
        if (decoderName == null || decoderName.isEmpty()) return false;
        String lower = decoderName.toLowerCase(Locale.ROOT);
        return lower.startsWith("c2.android.")
                || lower.startsWith("omx.google.")
                || lower.contains("ffmpeg")
                || lower.contains("libvpx")
                || lower.contains("dav1d");
    }

    static String defaultUserAgent(Context context) {
        if (sDefaultUserAgent != null) return sDefaultUserAgent;
        String version = null;
        if (context != null) {
            try {
                version =
                        context.getPackageManager()
                                .getPackageInfo(context.getPackageName(), 0)
                                .versionName;
            } catch (Exception ignored) {
            }
        }
        if (version == null || version.isEmpty() || "未知".equals(version)) {
            version = "0.5.22";
        }
        sDefaultUserAgent = "MarcoMovie/" + version;
        return sDefaultUserAgent;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context context;
    private ExoPlayer exo;
    private final TvPlaybackObserver playbackObserver;
    private TvExoLoadControl loadControl;
    private TvAudioEffectProcessor audioEffects;
    private Uri uri;
    private Map<String, String> headers = Collections.emptyMap();
    private OnPreparedListener preparedListener;
    private OnCompletionListener completionListener;
    private OnVideoSizeChangedListener sizeListener;
    private OnErrorListener errorListener;
    private OnHdrChangedListener hdrChangedListener;
    private OnBufferingListener bufferingListener;
    private volatile boolean bufferingActive;
    private final java.util.concurrent.atomic.AtomicLong transferredBytesTotal =
            new java.util.concurrent.atomic.AtomicLong(0L);
    private volatile boolean transferCounterInstalled;
    private long lastRateBytesSample;
    private long lastRateTimeMs;
    private volatile long lastMeasuredBytesPerSec = -1L;
    private volatile boolean readySent;
    private boolean unsupportedVideo, hdrVideo, unsupportedDvProfile5, dolbyVisionTrackDetected;
    private volatile androidx.media3.common.Format selectedSourceVideoFormat;
    private volatile boolean released;
    private int preparation;
    private volatile RequestScope probeScope;
    private HlsStreamProxy.Playback hlsPlayback;
    private final TvSegmentRecovery segmentRecovery = new TvSegmentRecovery();
    private boolean failedOwnedSegment;
    private ResilientLoadErrorPolicy directHlsPolicy;

    boolean failedMediaSegment() {
        return failedOwnedSegment;
    }

    boolean takeSegmentRenewal() {
        return segmentRecovery.take(
                lastHttpStatus, failedOwnedSegment, android.os.SystemClock.elapsedRealtime());
    }

    private boolean ownsMediaSegment(android.net.Uri address) {
        if (address == null || hlsPlayback == null || !address.isHierarchical()) return false;
        try {
            return hlsPlayback.ownsSegment(
                    address.toString(), Integer.parseInt(address.getQueryParameter("t")));
        } catch (NumberFormatException invalidTarget) {
            return false;
        }
    }

    private int pendingHlsResume;
    private ResumeSource resumeSource;

    // A hint does not update history. The normal prepared callback still owns
    // resume, skips, and progress visibility on every engine.
    void setHlsResumeHint(int positionMs) {
        pendingHlsResume = Math.max(0, positionMs);
    }

    boolean atHlsResume(int positionMs) {
        return resumeSource != null
                && resumeSource.accepted
                && resumeSource.targetMs == positionMs
                && exo != null
                && !released
                && Math.abs(exo.getCurrentPosition() - positionMs) < 1000L;
    }

    // Publish the validated position with the first real timeline. A seek from
    // onTimelineChanged arrives after HLS may already be reading the opening segment.
    private static final class ResumeSource extends WrappingMediaSource {
        private final int targetMs;
        private volatile boolean accepted;

        ResumeSource(MediaSource source, int targetMs) {
            super(source);
            this.targetMs = targetMs;
        }

        @Override
        protected void onChildSourceInfoRefreshed(Timeline timeline) {
            Timeline.Window window =
                    timeline.getWindowCount() == 1
                            ? timeline.getWindow(0, new Timeline.Window())
                            : null;
            accepted =
                    window != null
                            && !window.isPlaceholder
                            && !window.isDynamic
                            && window.isSeekable
                            && !window.isLive()
                            && window.getDurationMs() > 0
                            && targetMs < window.getDurationMs() - 1000L;
            if (!accepted) {
                refreshSourceInfo(timeline);
                return;
            }
            long startUs = targetMs * 1000L;
            refreshSourceInfo(
                    new ForwardingTimeline(timeline) {
                        @Override
                        public Window getWindow(int index, Window out, long projectionUs) {
                            Window result = super.getWindow(index, out, projectionUs);
                            result.defaultPositionUs = startUs;
                            return result;
                        }
                    });
        }
    }

    private long prepareStarted, firstFrameMs = -1;
    private String lastError = "";
    private String videoDecoder = "", audioDecoder = "";
    private volatile long contentLengthBytes = -1L;
    private volatile long lastBandwidthEstimateBps = -1L;
    private volatile double recentVideoProcessingOffsetMs = Double.NaN;
    private volatile androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig
            activeAudioTrackConfig;
    // DefaultAudioSink builds a fresh config on release. Even identical formats can
    // overlap while an old output is being released, so count callbacks on the player looper.
    private int outstandingAudioTracks;
    private final VideoDecoderInitFailure videoInitFailure = new VideoDecoderInitFailure();
    private final DecoderStartupStall decoderStartupStall = new DecoderStartupStall();
    private final Runnable checkDecoderStartup = this::checkDecoderStartup;
    private boolean hardwareInitFailed;

    /** Keep only the last failed candidate in this preparation. No exception text or media data. */
    static final class VideoDecoderInitFailure {
        String name = "", code = "";

        void clear() {
            name = code = "";
        }

        void record(String decoderName, String diagnostic, Throwable cause) {
            name =
                    decoderName != null
                                    && decoderName.length() <= 128
                                    && decoderName.matches("(?i)(omx|c2)(\\.[a-z0-9_-]+){2,}")
                            ? decoderName
                            : "unknown";
            if (diagnostic != null
                    && diagnostic.length() <= 48
                    && diagnostic.matches(
                            "android\\.media\\.MediaCodec\\.error_(neg_)?[0-9]{1,10}"))
                code = diagnostic;
            else if (cause instanceof android.media.MediaCodec.CodecException) code = "codec_error";
            else if (cause instanceof IllegalArgumentException) code = "invalid_argument";
            else if (cause instanceof IllegalStateException) code = "invalid_state";
            else if (cause instanceof SecurityException) code = "security_error";
            else if (cause instanceof java.io.IOException) code = "io_error";
            else code = "init_failed";
        }
    }

    static final class DecoderStartupStall {
        private long stalledSince = -1;
        private boolean reported;

        boolean observe(long now, boolean eligible, boolean loading, long bufferedMs) {
            if (!eligible || loading || bufferedMs < 3000) {
                stalledSince = -1;
                return false;
            }
            if (stalledSince < 0) stalledSince = now;
            if (reported || now - stalledSince < 15000) return false;
            reported = true;
            return true;
        }

        void reset() {
            stalledSince = -1;
            reported = false;
        }
    }

    private void checkDecoderStartup() {
        if (released
                || exo == null
                || decoderStartupStall.reported
                || readySent
                || firstFrameMs >= 0
                || !hardwareInitFailed
                || videoOutputListener == null
                || !isSoftwareVideoDecoderName(videoDecoder)
                || exo.getPlaybackState() != Player.STATE_BUFFERING) return;
        androidx.media3.common.Format format = exo.getVideoFormat();
        if (format != null
                && (!MimeTypes.VIDEO_H265.equals(format.sampleMimeType)
                        || (format.width > 0
                                && format.height > 0
                                && format.width < 3840
                                && format.height < 2160))) return;
        boolean eligible =
                currentSurface != null
                        && currentSurface.isValid()
                        && format != null
                        && (format.width >= 3840 || format.height >= 2160);
        if (decoderStartupStall.observe(
                android.os.SystemClock.elapsedRealtime(),
                eligible,
                exo.isLoading(),
                exo.getTotalBufferedDuration())) {
            videoOutputListener.onVideoDecoderStartupStalled(this);
        } else {
            main.postDelayed(checkDecoderStartup, 2000);
        }
    }

    private static boolean isSoftwareVideoDecoderName(String name) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        return lower.contains("ffmpeg")
                || lower.contains("dav1d")
                || lower.contains("libvpx")
                || lower.startsWith("c2.android.")
                || lower.startsWith("omx.google.");
    }

    private int lastHttpStatus, lastErrorTrack, libraryRetryAfterSeconds;

    public int libraryHttpStatus() {
        return lastHttpStatus;
    }

    public int libraryRetryDelay() {
        return libraryRetryAfterSeconds;
    }

    private volatile boolean lastTlsError;
    private volatile Surface currentSurface;
    private volatile boolean firstFrameRenderedOnCurrentSurface;
    private volatile Boolean hasVideoTrack;
    private volatile OnVideoOutputListener videoOutputListener;
    private org.json.JSONObject options = new org.json.JSONObject();
    private DefaultMediaSourceFactory mediaSourceFactory;
    private androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory directMovieFactory;
    private androidx.media3.datasource.DataSource.Factory subtitleDataSourceFactory;
    private final boolean televisionSubtitles;
    private String mediaMime;
    private boolean explicitMediaMime;
    private boolean ambiguousMediaName;
    private boolean hlsFallbackAttempted;
    private final boolean ijkMode;
    private final boolean dv5GlToneMap;
    private Dv5GlSurfaceBridge dv5GlBridge;

    public interface OnVideoOutputListener {
        void onFileOpened(MoviePlayer player);

        void onVideoTrackPresence(MoviePlayer player, boolean hasVideoTrack);

        void onFirstFrameRendered(MoviePlayer player, Surface surface, long firstFrameMs);

        void onVideoOutputUnconfirmed(MoviePlayer player, String reason);

        default void onVideoDecoderStartupStalled(MoviePlayer player) {}

        default void onVideoOutputConfigured(
                MoviePlayer player, Surface surface, boolean configured) {}
    }

    public void setOnVideoOutputListener(OnVideoOutputListener listener) {
        this.videoOutputListener = listener;
    }

    static boolean matchesRenderedOutput(Object output, Object expectedSurface) {
        return expectedSurface != null && output == expectedSurface;
    }

    protected final void notifyFileOpened() {
        if (released) return;
        final OnVideoOutputListener listener = videoOutputListener;
        if (listener != null) {
            main.post(
                    () -> {
                        if (!released && listener == videoOutputListener)
                            listener.onFileOpened(MoviePlayer.this);
                    });
        }
    }

    protected final void notifyVideoTrackPresence(final boolean hasVideo) {
        if (released) return;
        final OnVideoOutputListener listener = videoOutputListener;
        if (listener != null) {
            main.post(
                    () -> {
                        if (!released && listener == videoOutputListener)
                            listener.onVideoTrackPresence(MoviePlayer.this, hasVideo);
                    });
        }
    }

    protected final void notifyFirstFrameRendered(final Surface surface, final long elapsedMs) {
        if (released) return;
        final OnVideoOutputListener listener = videoOutputListener;
        if (listener != null) {
            main.post(
                    () -> {
                        if (!released && listener == videoOutputListener) {
                            listener.onFirstFrameRendered(MoviePlayer.this, surface, elapsedMs);
                        }
                    });
        }
    }

    protected final void notifyVideoOutputUnconfirmed(final String reason) {
        if (released) return;
        final OnVideoOutputListener listener = videoOutputListener;
        if (listener != null) {
            main.post(
                    () -> {
                        if (!released && listener == videoOutputListener)
                            listener.onVideoOutputUnconfirmed(MoviePlayer.this, reason);
                    });
        }
    }

    protected final void notifyVideoOutputConfigured(
            final Surface surface, final boolean configured) {
        if (released) return;
        final OnVideoOutputListener listener = videoOutputListener;
        if (listener != null) {
            main.post(
                    () -> {
                        if (!released && listener == videoOutputListener) {
                            listener.onVideoOutputConfigured(MoviePlayer.this, surface, configured);
                        }
                    });
        }
    }

    public boolean isLastErrorTls() {
        return lastTlsError;
    }

    public Boolean hasConfirmedVideoTrack() {
        return hasVideoTrack;
    }

    public boolean hasRenderedFirstFrameOnCurrentSurface() {
        return firstFrameRenderedOnCurrentSurface;
    }

    boolean hasRenderedFrameOn(Surface surface) {
        return isStandardMedia3()
                && surface != null
                && surface == currentSurface
                && firstFrameRenderedOnCurrentSurface;
    }

    // Main thread only. A detach timeout can set the Media3 error before onPlayerError runs.
    // Native backends have no ExoPlayer and share markBaseReleased().
    boolean canRecoverVideoOutput() {
        return !released
                && (getClass() != MoviePlayer.class
                        || (exo != null && exo.getPlayerError() == null));
    }

    public String videoOutputStateName() {
        if (Boolean.FALSE.equals(hasVideoTrack)) return "AUDIO_ONLY";
        if (firstFrameRenderedOnCurrentSurface) return "FIRST_FRAME_RENDERED";
        if (readySent) return "DECODER_PREPARED";
        return "NONE";
    }

    public interface OnHdrChangedListener {
        void onHdrChanged(boolean hdr);
    }

    public interface OnBufferingListener {
        void onBufferingChanged(boolean buffering, int percent);
    }

    private final Object bufferingLock = new Object();
    private int bufferingPercent = -2;

    public void setOnBufferingListener(OnBufferingListener listener) {
        synchronized (bufferingLock) {
            this.bufferingListener = listener;
            bufferingPercent = -2;
        }
    }

    protected final void markBaseReleased() {
        released = true;
        TvPlaybackRecovery.forget(this);
        bufferingListener = null;
        playIntentListener = null;
        preparedListener = null;
        completionListener = null;
        sizeListener = null;
        errorListener = null;
        videoOutputListener = null;
        hdrChangedListener = null;
        textTracksChangedListener = null;
        audioTracksChangedListener = null;
        subtitleListener = null;
        cueListener = null;
    }

    protected void notifyBufferingChanged(final boolean buffering, final int percent) {
        if (released) return;
        final OnBufferingListener listener;
        synchronized (bufferingLock) {
            if (bufferingActive == buffering && bufferingPercent == percent) return;
            bufferingActive = buffering;
            bufferingPercent = percent;
            listener = bufferingListener;
        }
        if (listener != null) {
            main.post(
                    () -> {
                        if (!released && listener == bufferingListener)
                            listener.onBufferingChanged(buffering, percent);
                    });
        }
    }

    // Media3 posts both buffering edges from main. If READY is already queued, the
    // monitor will stop before its first tick. A measured transfer counter also stays
    // nonnegative for this preparation, so its first tick needs no UID fallback.
    final boolean needsRebufferUidBaseline() {
        if (getClass() != MoviePlayer.class || !readySent) return true;
        return bufferingActive && (!transferCounterInstalled || lastMeasuredBytesPerSec < 0L);
    }

    public long networkSpeedBytesPerSec() {
        if (!transferCounterInstalled) {
            return -1L;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        long total = transferredBytesTotal.get();
        if (lastRateTimeMs <= 0L) {
            lastRateTimeMs = now;
            lastRateBytesSample = total;
            return lastMeasuredBytesPerSec;
        }
        long dt = now - lastRateTimeMs;
        if (dt >= 250L) {
            long delta = total - lastRateBytesSample;
            long rate = NetworkSpeedMonitor.computeRateBytesPerSec(delta, dt);
            lastRateTimeMs = now;
            lastRateBytesSample = total;
            if (rate >= 0L) {
                lastMeasuredBytesPerSec = rate;
            }
        }
        return lastMeasuredBytesPerSec;
    }

    public interface SubtitleListener {
        void text(CharSequence text);
    }

    private SubtitleListener subtitleListener;

    public interface CueListener {
        void cues(androidx.media3.common.text.CueGroup group);
    }

    private CueListener cueListener;

    // Media3 reports underruns independently of network buffering. Only count a cluster
    // while the demuxer still has media ahead, in the same preparation and seek.
    private int bufferedUnderruns, audioRebuffers;
    boolean audioRecoveryPending;
    private long firstUnderrunAt, lastUnderrunAt, minBufferedMs;
    private long underrunStartMs;
    private boolean stuckPlaying;

    private void observeAudioUnderrun(long now, long positionMs, long bufferedMs) {
        if (released
                || android.os.Build.VERSION.SDK_INT > 25
                || ijkMode
                || dv5GlToneMap
                || !readySent
                || !loadControl.progressiveVod
                || !exo.getPlayWhenReady()
                || exo.getPlaybackSuppressionReason() != Player.PLAYBACK_SUPPRESSION_REASON_NONE
                || exo.getPlaybackParameters().speed != 1f
                || exo.getPlayerError() != null
                || isSeekInFlight()
                || bufferedMs < 3000
                || positionMs < 0) {
            bufferedUnderruns = 0;
            return;
        }
        androidx.media3.common.Format video = exo.getVideoFormat();
        androidx.media3.common.Format audio = exo.getAudioFormat();
        if (video == null
                || audio == null
                || hdrVideo
                || dolbyVisionTrackDetected
                || !MimeTypes.VIDEO_MP4.equals(video.containerMimeType)
                || !MimeTypes.VIDEO_H264.equals(video.sampleMimeType)
                || !MimeTypes.AUDIO_AAC.equals(audio.sampleMimeType)
                || video.drmInitData != null
                || audio.drmInitData != null
                || video.cryptoType != C.CRYPTO_TYPE_NONE
                || audio.cryptoType != C.CRYPTO_TYPE_NONE) {
            bufferedUnderruns = 0;
            return;
        }
        if (bufferedUnderruns == 0
                || positionMs < underrunStartMs
                || positionMs - underrunStartMs > 5000
                || now - lastUnderrunAt > 5000) {
            firstUnderrunAt = now;
            audioRebuffers = 0;
            minBufferedMs = bufferedMs;
            underrunStartMs = positionMs;
            bufferedUnderruns = 0;
        }
        lastUnderrunAt = now;
        minBufferedMs = Math.min(minBufferedMs, bufferedMs);
        bufferedUnderruns++;
    }

    // Alternating READY and BUFFERING resets Media3's stuck-playing timer. Require
    // sustained underruns and repeated rebuffers with ample media at normal speed.
    boolean hasSustainedAudioUnderruns() {
        return bufferedUnderruns >= 8
                && audioRebuffers >= 8
                && minBufferedMs >= 10_000
                && lastUnderrunAt - firstUnderrunAt >= 20_000;
    }

    boolean hasBufferedAudioStall(int positionMs, boolean failed) {
        if (released
                || positionMs < underrunStartMs
                || positionMs - underrunStartMs > 5000
                || lastTlsError
                || lastHttpStatus != 0) return false;
        if (failed) return stuckPlaying && bufferedUnderruns >= 3 && minBufferedMs >= 3000;
        return hasSustainedAudioUnderruns()
                && SystemClock.elapsedRealtime() - lastUnderrunAt <= 3000
                && exo.getPlayerError() == null
                && exo.getPlayWhenReady()
                && exo.getPlaybackSuppressionReason() == Player.PLAYBACK_SUPPRESSION_REASON_NONE
                && exo.getPlaybackParameters().speed == 1f
                && exo.getTotalBufferedDuration() >= 10_000
                && (exo.getPlaybackState() == Player.STATE_READY
                        || exo.getPlaybackState() == Player.STATE_BUFFERING);
    }

    protected volatile boolean lastStuckPlayer;

    public boolean isLastErrorStuckPlayer() {
        return lastStuckPlayer;
    }

    static boolean isStuckPlayerCause(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            String name = cause.getClass().getSimpleName();
            if ("StuckPlayerException".equals(name)) return true;
        }
        return false;
    }

    public static MoviePlayer createIjk(Context context) {
        return new MoviePlayer(context, true, -1, true, false);
    }

    public static MoviePlayer createDv5Gl(Context context) {
        return new MoviePlayer(context, true, -1, false, true);
    }

    public MoviePlayer(Context context) {
        this(context, true, -1, false, false);
    }

    public MoviePlayer(Context context, int decoderMode) {
        this(context, true, decoderMode, false, false);
    }

    public MoviePlayer(Context context, int decoderMode, boolean forceIjk) {
        this(context, true, decoderMode, forceIjk, false);
    }

    protected MoviePlayer(Context context, boolean initializeExo) {
        this(context, initializeExo, -1, false, false);
    }

    private MoviePlayer(
            Context context,
            boolean initializeExo,
            int requestedDecoder,
            boolean forceIjk,
            boolean dv5GlToneMap) {
        this.context = context.getApplicationContext();
        playbackObserver =
                context instanceof MainActivity ? ((MainActivity) context).playbackObserver : null;
        televisionSubtitles =
                context instanceof MainActivity && ((MainActivity) context).isTvDevice();
        this.ijkMode = forceIjk;
        this.dv5GlToneMap = dv5GlToneMap;
        if (!initializeExo) return;
        initializeOnMain(
                () -> {
                    android.content.SharedPreferences initialPrefs =
                            this.context.getSharedPreferences(Prefs.FILE, 0);
                    int userDecoder = initialPrefs.getInt(Prefs.DECODER_MODE, 0);
                    int decoderMode =
                            requestedDecoder >= 0
                                    ? requestedDecoder
                                    : (this.ijkMode && userDecoder == 0 ? 3 : userDecoder);
                    audioEffects =
                            new TvAudioEffectProcessor(
                                    initialPrefs.getInt(Prefs.AUDIO_EFFECT, 0),
                                    initialPrefs.getInt(Prefs.LOUDNESS_BOOST, 0));
                    DefaultRenderersFactory renderers =
                            new DecoderRenderersFactory(
                                    this.context, decoderMode, audioEffects, this.dv5GlToneMap);
                    renderers.setMediaCodecSelector(
                            (mime, secure, tunneling) -> {
                                java.util.List<androidx.media3.exoplayer.mediacodec.MediaCodecInfo>
                                        raw =
                                                new java.util.ArrayList<>(
                                                        androidx.media3.exoplayer.mediacodec
                                                                .MediaCodecUtil.getDecoderInfos(
                                                                mime, secure, tunneling));
                                if (MimeTypes.AUDIO_E_AC3_JOC.equals(mime)) {
                                    for (androidx.media3.exoplayer.mediacodec.MediaCodecInfo eac3 :
                                            androidx.media3.exoplayer.mediacodec.MediaCodecUtil
                                                    .getDecoderInfos(
                                                            MimeTypes.AUDIO_E_AC3,
                                                            secure,
                                                            tunneling)) {
                                        boolean exists = false;
                                        for (androidx.media3.exoplayer.mediacodec.MediaCodecInfo c :
                                                raw) {
                                            if (c.name.equals(eac3.name)) {
                                                exists = true;
                                                break;
                                            }
                                        }
                                        if (!exists) raw.add(eac3);
                                    }
                                }
                                // Audio FFmpeg fallback filtering runs inside
                                // DecoderRenderersFactory.buildAudioRenderers where full Format
                                // (cryptoType/drmInitData) and AudioSink PCM support are known.
                                if (mime.startsWith("video/") && decoderMode != 2) {
                                    raw = DecoderRenderersFactory.prioritizeHardwareDecoders(raw);
                                }
                                if (decoderMode == 0 || decoderMode == 3) return raw;
                                java.util.List<androidx.media3.exoplayer.mediacodec.MediaCodecInfo>
                                        selected = new java.util.ArrayList<>();
                                for (androidx.media3.exoplayer.mediacodec.MediaCodecInfo codec :
                                        raw)
                                    if (!mime.startsWith("video/")
                                            || (decoderMode == 2
                                                    ? DecoderRenderersFactory.isSoftwareCodec(codec)
                                                    : (!DecoderRenderersFactory.isSoftwareCodec(
                                                                    codec)
                                                            && codec.hardwareAccelerated)))
                                        selected.add(codec);
                                return selected.isEmpty() ? raw : selected;
                            });
                    int userBufferSec =
                            this.context
                                    .getSharedPreferences(Prefs.FILE, 0)
                                    .getInt(Prefs.BUFFER_SECONDS, 30);
                    int memoryClassMb = 128;
                    boolean lowRamDevice = false;
                    try {
                        android.app.ActivityManager am =
                                (android.app.ActivityManager)
                                        this.context.getSystemService(Context.ACTIVITY_SERVICE);
                        if (am != null) {
                            memoryClassMb = am.getMemoryClass();
                            lowRamDevice =
                                    android.os.Build.VERSION.SDK_INT >= 19 && am.isLowRamDevice();
                        }
                    } catch (Throwable ignored) {
                    }
                    LoadControlProfile loadProfile =
                            resolveLoadControlProfile(
                                    memoryClassMb, lowRamDevice, userBufferSec, this.ijkMode);
                    loadControl = new TvExoLoadControl(loadProfile, memoryClassMb, lowRamDevice);
                    exo =
                            new ExoPlayer.Builder(this.context, renderers)
                                    .setVideoChangeFrameRateStrategy(
                                            C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
                                    .setLoadControl(loadControl)
                                    .setStuckBufferingDetectionTimeoutMs(600_000)
                                    .setStuckPlayingDetectionTimeoutMs(30_000)
                                    .setStuckPlayingNotEndingTimeoutMs(120_000)
                                    .setStuckSuppressedDetectionTimeoutMs(600_000)
                                    .setLooper(Looper.getMainLooper())
                                    .build();
                    androidx.media3.exoplayer.trackselection.DefaultTrackSelector.Parameters.Builder
                            trackParams =
                                    new androidx.media3.exoplayer.trackselection
                                                    .DefaultTrackSelector.Parameters.Builder(
                                                    this.context)
                                            .setExceedRendererCapabilitiesIfNecessary(true)
                                            .setExceedVideoConstraintsIfNecessary(true)
                                            .setExceedAudioConstraintsIfNecessary(true)
                                            .setPreferredTextLanguages(
                                                    "zh-Hans", "zh-CN", "zh", "zho", "chi",
                                                    "zh-Hant", "zh-TW");
                    android.content.SharedPreferences sp =
                            this.context.getSharedPreferences(Prefs.FILE, 0);
                    int audioPrefMode = sp.getInt(Prefs.AUDIO_TRACK_PREFERENCE, 0);
                    if (audioPrefMode == SubtitlePreferenceStore.AUDIO_PREF_CHINESE) {
                        trackParams.setPreferredAudioLanguages(
                                "zh-Hans", "zh-CN", "zh", "zho", "chi", "cmn");
                    }
                    if (sp.getBoolean(Prefs.PREFER_AAC, false))
                        trackParams.setPreferredAudioMimeTypes(MimeTypes.AUDIO_AAC);
                    if (!this.ijkMode
                            && !this.dv5GlToneMap
                            && TvHardwareCapability.isEffectiveEnabled(
                                    this.context, sp, Prefs.TUNNELED_PLAYBACK, false))
                        trackParams.setTunnelingEnabled(true);
                    exo.setTrackSelectionParameters(trackParams.build());
                    exo.addAnalyticsListener(
                            new androidx.media3.exoplayer.analytics.AnalyticsListener() {
                                @Override
                                public void onVideoDecoderInitialized(
                                        EventTime time,
                                        String name,
                                        long completed,
                                        long duration) {
                                    videoDecoder = name;
                                    if (hardwareInitFailed && isSoftwareVideoDecoderName(name)) {
                                        main.removeCallbacks(checkDecoderStartup);
                                        main.postDelayed(checkDecoderStartup, 2000);
                                    }
                                }

                                @Override
                                public void onVideoDecoderReleased(EventTime time, String name) {
                                    if (name.equals(videoDecoder)) {
                                        videoDecoder = "";
                                        main.removeCallbacks(checkDecoderStartup);
                                        decoderStartupStall.stalledSince = -1;
                                    }
                                }

                                @Override
                                public void onVideoCodecError(EventTime time, Exception error) {
                                    if (released
                                            || !(error instanceof DecoderInitializationException))
                                        return;
                                    DecoderInitializationException failure =
                                            (DecoderInitializationException) error;
                                    if (failure.codecInfo != null) {
                                        videoInitFailure.record(
                                                failure.codecInfo.name,
                                                failure.diagnosticInfo,
                                                failure.getCause());
                                        if (failure.codecInfo.hardwareAccelerated)
                                            hardwareInitFailed = true;
                                    }
                                }

                                @Override
                                public void onAudioUnderrun(
                                        EventTime time,
                                        int bufferSize,
                                        long bufferSizeMs,
                                        long elapsedSinceLastFeedMs) {
                                    observeAudioUnderrun(
                                            time.realtimeMs,
                                            time.currentPlaybackPositionMs,
                                            time.totalBufferedDurationMs);
                                }

                                @Override
                                public void onAudioDecoderInitialized(
                                        EventTime time,
                                        String name,
                                        long completed,
                                        long duration) {
                                    audioDecoder = name;
                                }

                                @Override
                                public void onAudioDecoderReleased(EventTime time, String name) {
                                    if (name != null && name.equals(audioDecoder)) {
                                        audioDecoder = "";
                                    }
                                }

                                @Override
                                public void onAudioTrackInitialized(
                                        EventTime time,
                                        androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig
                                                audioTrackConfig) {
                                    if (released) return;
                                    outstandingAudioTracks++;
                                    activeAudioTrackConfig = audioTrackConfig;
                                }

                                @Override
                                public void onAudioTrackReleased(
                                        EventTime time,
                                        androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig
                                                audioTrackConfig) {
                                    if (outstandingAudioTracks > 0
                                            && --outstandingAudioTracks == 0) {
                                        activeAudioTrackConfig = null;
                                    }
                                }

                                @Override
                                public void onVideoFrameProcessingOffset(
                                        EventTime time,
                                        long totalProcessingOffsetUs,
                                        int frameCount) {
                                    if (frameCount > 0) {
                                        recentVideoProcessingOffsetMs =
                                                (totalProcessingOffsetUs / (double) frameCount)
                                                        / 1000.0;
                                    }
                                }

                                @Override
                                public void onBandwidthEstimate(
                                        EventTime time,
                                        int totalLoadTimeMs,
                                        long totalBytesLoaded,
                                        long bitrateEstimate) {
                                    if (bitrateEstimate > 0L) {
                                        lastBandwidthEstimateBps = bitrateEstimate;
                                    }
                                }

                                @Override
                                public void onRenderedFirstFrame(
                                        EventTime time, Object output, long renderTimeMs) {
                                    if (released) return;
                                    Surface displayTarget = currentSurface;
                                    Surface expected =
                                            dv5GlBridge != null
                                                    ? dv5GlBridge.getDecoderSurface()
                                                    : displayTarget;
                                    if (!matchesRenderedOutput(output, expected)) return;
                                    long elapsed =
                                            prepareStarted > 0L
                                                    ? Math.max(
                                                            0L,
                                                            android.os.SystemClock.elapsedRealtime()
                                                                    - prepareStarted)
                                                    : 0L;
                                    if (firstFrameMs < 0L) {
                                        firstFrameMs = elapsed;
                                    }
                                    firstFrameRenderedOnCurrentSurface = true;
                                    notifyFirstFrameRendered(displayTarget, firstFrameMs);
                                }
                            });
                    exo.addListener(
                            new Player.Listener() {
                                @Override
                                public void onIsPlayingChanged(boolean isPlaying) {
                                    if (!released
                                            && (hlsPlayback != null || directHlsPolicy != null)) {
                                        segmentRecovery.playing(
                                                isPlaying,
                                                android.os.SystemClock.elapsedRealtime());
                                    }
                                }

                                @Override
                                public void onPlayWhenReadyChanged(
                                        boolean playWhenReady, int reason) {
                                    if (!playWhenReady) bufferedUnderruns = 0;
                                    notifyPlayIntent(playWhenReady);
                                }

                                @Override
                                public void onPositionDiscontinuity(
                                        Player.PositionInfo oldPosition,
                                        Player.PositionInfo newPosition,
                                        int reason) {
                                    if (!released
                                            && (reason == Player.DISCONTINUITY_REASON_SEEK
                                                    || reason
                                                            == Player
                                                                    .DISCONTINUITY_REASON_SEEK_ADJUSTMENT)) {
                                        exoSeekDiscontinuitySeen = true;
                                        if (exo != null
                                                && exo.getPlaybackState() == Player.STATE_READY) {
                                            confirmSeekCompleted(exoPendingSeekGen);
                                        }
                                        observeSeekPosition(newPosition.positionMs);
                                    }
                                }

                                @Override
                                public void onPlaybackStateChanged(int state) {
                                    if (released) return;
                                    if (state == Player.STATE_BUFFERING && readySent) {
                                        if (bufferedUnderruns > 0 && !bufferingActive) {
                                            minBufferedMs =
                                                    Math.min(
                                                            minBufferedMs,
                                                            exo.getTotalBufferedDuration());
                                            audioRebuffers++;
                                        }
                                        notifyBufferingChanged(true, -1);
                                    } else if (state == Player.STATE_READY) {
                                        loadControl.finishInitialTransfer();
                                        if (exoSeekDiscontinuitySeen
                                                && exoPendingSeekGen > completedSeekGeneration()) {
                                            confirmSeekCompleted(exoPendingSeekGen);
                                        }
                                        if (bufferingActive) {
                                            notifyBufferingChanged(false, 100);
                                        }
                                        if (!readySent && !unsupportedVideo) {
                                            readySent = true;
                                            pendingHlsResume = 0;
                                            notifyFileOpened();
                                            if (preparedListener != null)
                                                preparedListener.onPrepared(MoviePlayer.this);
                                        }
                                    } else if (state == Player.STATE_ENDED) {
                                        if (bufferingActive) {
                                            notifyBufferingChanged(false, 100);
                                        }
                                        if (completionListener != null)
                                            completionListener.onCompletion(MoviePlayer.this);
                                    }
                                }

                                @Override
                                public void onTracksChanged(androidx.media3.common.Tracks tracks) {
                                    boolean video = false,
                                            supported = false,
                                            hasText = false,
                                            hasAudio = false;
                                    boolean detectedHdr = false,
                                            detectedDvP5 = false,
                                            detectedDvAny = false;
                                    for (androidx.media3.common.Tracks.Group group :
                                            tracks.getGroups())
                                        if (group.getType() == C.TRACK_TYPE_TEXT
                                                && group.length > 0) {
                                            hasText = true;
                                        } else if (group.getType() == C.TRACK_TYPE_AUDIO
                                                && group.length > 0) {
                                            hasAudio = true;
                                        } else if (group.getType() == C.TRACK_TYPE_VIDEO) {
                                            video = true;
                                            supported |=
                                                    group.isSupported(true) || group.isSelected();
                                            for (int i = 0; i < group.length; i++) {
                                                androidx.media3.common.Format f =
                                                        group.getTrackFormat(i);
                                                int dvProf =
                                                        DecoderRenderersFactory
                                                                .extractDolbyVisionProfile(f);
                                                if (dvProf == 5) {
                                                    detectedDvP5 = true;
                                                }
                                                if (dvProf >= 0
                                                        || MimeTypes.VIDEO_DOLBY_VISION.equals(
                                                                f.sampleMimeType)) {
                                                    detectedDvAny = true;
                                                }
                                                if (group.isTrackSelected(i)) {
                                                    selectedSourceVideoFormat = f;
                                                }
                                                if (group.isTrackSelected(i)
                                                        && (androidx.media3.common.ColorInfo
                                                                        .isTransferHdr(f.colorInfo)
                                                                || MimeTypes.VIDEO_DOLBY_VISION
                                                                        .equals(
                                                                                f.sampleMimeType))) {
                                                    detectedHdr = true;
                                                }
                                                String colorInfoStr =
                                                        f.colorInfo == null
                                                                ? "none"
                                                                : (f.colorInfo.colorSpace
                                                                        + "/"
                                                                        + f.colorInfo.colorRange
                                                                        + "/"
                                                                        + f.colorInfo
                                                                                .colorTransfer);
                                                AppLog.i(
                                                        "MoviePlayer",
                                                        "videoTrack mime="
                                                                + f.sampleMimeType
                                                                + " codecs="
                                                                + f.codecs
                                                                + " size="
                                                                + f.width
                                                                + "x"
                                                                + f.height
                                                                + " fps="
                                                                + f.frameRate
                                                                + " dvProf="
                                                                + dvProf
                                                                + " color="
                                                                + colorInfoStr
                                                                + " supported="
                                                                + group.isTrackSupported(i)
                                                                + " selected="
                                                                + group.isTrackSelected(i));
                                            }
                                        }
                                    if (detectedDvAny) dolbyVisionTrackDetected = true;
                                    if (detectedDvP5 && !dv5GlToneMap) unsupportedDvProfile5 = true;
                                    if (dv5GlToneMap) detectedHdr = false;
                                    if (!tracks.getGroups().isEmpty()) {
                                        hasVideoTrack = Boolean.valueOf(video);
                                        notifyVideoTrackPresence(video);
                                    }
                                    if (hasText && textTracksChangedListener != null) {
                                        textTracksChangedListener.onTextTracksChanged();
                                    }
                                    if (hasAudio && audioTracksChangedListener != null) {
                                        audioTracksChangedListener.onAudioTracksChanged();
                                    }
                                    if (hdrVideo != detectedHdr) {
                                        hdrVideo = detectedHdr;
                                        if (hdrChangedListener != null) {
                                            hdrChangedListener.onHdrChanged(hdrVideo);
                                        }
                                    }
                                    if (video && !supported && !unsupportedVideo) {
                                        unsupportedVideo = true;
                                        unsupportedDvProfile5 = detectedDvP5;
                                        lastError = "ERROR_CODE_DECODING_FORMAT_UNSUPPORTED";
                                        lastErrorTrack = C.TRACK_TYPE_VIDEO;
                                        exo.pause();
                                        if (errorListener != null)
                                            errorListener.onError(
                                                    MoviePlayer.this,
                                                    PlaybackException
                                                            .ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                                                    0);
                                    }
                                }

                                @Override
                                public void onVideoSizeChanged(VideoSize size) {
                                    if (!released && sizeListener != null)
                                        sizeListener.onVideoSizeChanged(
                                                MoviePlayer.this,
                                                Math.round(size.width * size.pixelWidthHeightRatio),
                                                size.height);
                                }

                                @Override
                                public void onPlayerError(PlaybackException error) {
                                    if (released) return;
                                    if (!hlsFallbackAttempted
                                            && uri != null
                                            && mediaSourceFactory != null) {
                                        String scheme = uri.getScheme();
                                        if ("http".equalsIgnoreCase(scheme)
                                                || "https".equalsIgnoreCase(scheme)) {
                                            String epName =
                                                    options != null
                                                            ? options.optString("_episodeName", "")
                                                            : "";
                                            if ((error.errorCode
                                                                    == PlaybackException
                                                                            .ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
                                                            || error.errorCode
                                                                    == PlaybackException
                                                                            .ERROR_CODE_PARSING_CONTAINER_MALFORMED)
                                                    && shouldRetryAsHlsFallback(
                                                            mediaMime, epName, uri)) {
                                                hlsFallbackAttempted = true;
                                                mediaMime = MimeTypes.APPLICATION_M3U8;
                                                try {
                                                    exo.setMediaSource(playbackSource(uri));
                                                    exo.prepare();
                                                    return;
                                                } catch (Exception ignored) {
                                                }
                                            } else if (retryUnverifiedManifest(
                                                            ambiguousMediaName,
                                                            explicitMediaMime,
                                                            error.errorCode)
                                                    || ((ijkMode
                                                                    || options.optBoolean(
                                                                            "live", false))
                                                            && MimeTypes.APPLICATION_M3U8
                                                                    .equalsIgnoreCase(mediaMime)
                                                            && (error.errorCode
                                                                            == PlaybackException
                                                                                    .ERROR_CODE_PARSING_MANIFEST_MALFORMED
                                                                    || error.errorCode
                                                                            == PlaybackException
                                                                                    .ERROR_CODE_PARSING_CONTAINER_MALFORMED))) {
                                                hlsFallbackAttempted = true;
                                                // A redirect or a server rejecting a Range probe
                                                // can leave
                                                // only a misleading manifest hint. Try the
                                                // progressive decoder once.
                                                explicitMediaMime = ambiguousMediaName;
                                                mediaMime =
                                                        ambiguousMediaName
                                                                ? MediaContentProbe.BINARY
                                                                : null;
                                                try {
                                                    exo.setMediaSource(playbackSource(uri));
                                                    exo.prepare();
                                                    return;
                                                } catch (Exception ignored) {
                                                }
                                            }
                                        }
                                    }
                                    lastError = error.getErrorCodeName();
                                    lastErrorTrack =
                                            error
                                                            instanceof
                                                            androidx.media3.exoplayer
                                                                    .ExoPlaybackException
                                                    ? (((androidx.media3.exoplayer
                                                                                            .ExoPlaybackException)
                                                                                    error)
                                                                            .rendererFormat
                                                                    == null
                                                            ? C.TRACK_TYPE_UNKNOWN
                                                            : MimeTypes.getTrackType(
                                                                    ((androidx.media3.exoplayer
                                                                                            .ExoPlaybackException)
                                                                                    error)
                                                                            .rendererFormat
                                                                            .sampleMimeType))
                                                    : C.TRACK_TYPE_UNKNOWN;
                                    lastHttpStatus = 0;
                                    libraryRetryAfterSeconds = 0;
                                    failedOwnedSegment = false;
                                    lastTlsError = PlaybackFailure.isTlsError(error);
                                    lastStuckPlayer = isStuckPlayerCause(error);
                                    stuckPlaying =
                                            error.errorCode == PlaybackException.ERROR_CODE_TIMEOUT
                                                    && error.getCause()
                                                            instanceof StuckPlayerException
                                                    && ((StuckPlayerException) error.getCause())
                                                                    .stuckType
                                                            == StuckPlayerException
                                                                    .STUCK_PLAYING_NO_PROGRESS;
                                    for (Throwable cause = error;
                                            cause != null;
                                            cause = cause.getCause())
                                        if (cause
                                                instanceof
                                                androidx.media3.datasource.HttpDataSource
                                                        .InvalidResponseCodeException) {
                                            lastHttpStatus =
                                                    ((androidx.media3.datasource.HttpDataSource
                                                                            .InvalidResponseCodeException)
                                                                    cause)
                                                            .responseCode;
                                            if (lastHttpStatus == 403 || lastHttpStatus == 404) {
                                                failedOwnedSegment =
                                                        hlsPlayback != null
                                                                ? ownsMediaSegment(
                                                                        ((androidx.media3.datasource
                                                                                                .HttpDataSource
                                                                                                .InvalidResponseCodeException)
                                                                                        cause)
                                                                                .dataSpec
                                                                                .uri)
                                                                : directHlsPolicy != null
                                                                        && directHlsPolicy
                                                                                .failedSegment(
                                                                                        cause);
                                            }
                                            if (lastHttpStatus == 429)
                                                libraryRetryAfterSeconds =
                                                        TvPlaybackRecovery.retrySeconds(
                                                                ((androidx.media3.datasource
                                                                                        .HttpDataSource
                                                                                        .InvalidResponseCodeException)
                                                                                cause)
                                                                        .headerFields,
                                                                System.currentTimeMillis());
                                            break;
                                        }
                                    AppLog.w(
                                            "MoviePlayer",
                                            "onPlayerError code="
                                                    + error.errorCode
                                                    + " name="
                                                    + lastError
                                                    + " track="
                                                    + lastErrorTrack
                                                    + " vdec="
                                                    + videoDecoder
                                                    + " dvP5="
                                                    + unsupportedDvProfile5
                                                    + " dvAny="
                                                    + dolbyVisionTrackDetected,
                                            null);
                                    if (errorListener != null)
                                        errorListener.onError(MoviePlayer.this, error.errorCode, 0);
                                }

                                @Override
                                public void onCues(androidx.media3.common.text.CueGroup group) {
                                    if (cueListener != null) cueListener.cues(group);
                                    if (subtitleListener != null) {
                                        StringBuilder text = new StringBuilder();
                                        for (androidx.media3.common.text.Cue cue : group.cues)
                                            if (cue.text != null) {
                                                if (text.length() > 0) text.append('\n');
                                                text.append(cue.text);
                                            }
                                        subtitleListener.text(text);
                                    }
                                }
                            });
                    return null;
                });
    }

    private void initializeOnMain(Callable<Void> build) {
        try {
            onMain(build);
        } catch (RuntimeException | Error failure) {
            // The caller never receives this instance. A timed-out build may still
            // be running, so check for an engine on the same queue after it finishes.
            main.post(
                    () -> {
                        if (exo == null) return;
                        try {
                            release();
                        } catch (RuntimeException cleanup) {
                            AppLog.w("MoviePlayer", "Failed to release unclaimed player", cleanup);
                        }
                    });
            throw failure;
        }
    }

    public void configureDefaultAudio() {
        if (android.os.Build.VERSION.SDK_INT >= 21) {
            setAudioAttributes(
                    new android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE)
                            .build());
        }
    }

    void bindSubtitles(final SubtitleOverlayView view, final SubtitleListener textCallback) {
        setCuesListener(
                group -> {
                    if (view != null) {
                        view.setCues(group.cues);
                    }
                    if (textCallback != null) {
                        StringBuilder sb = new StringBuilder();
                        for (androidx.media3.common.text.Cue cue : group.cues) {
                            if (cue != null && cue.text != null && cue.text.length() > 0) {
                                if (sb.length() > 0) sb.append('\n');
                                sb.append(cue.text);
                            }
                        }
                        textCallback.text(sb.toString());
                    }
                });
    }

    public void setAudioAttributes(android.media.AudioAttributes attributes) {
        onMain(
                () -> {
                    check();
                    exo.setAudioAttributes(
                            new androidx.media3.common.AudioAttributes.Builder()
                                    .setUsage(attributes.getUsage())
                                    .setContentType(attributes.getContentType())
                                    .build(),
                            true);
                    return null;
                });
    }

    public void setDataSource(Context unused, Uri uri, Map<String, String> headers) {
        onMain(
                () -> {
                    check();
                    this.uri = uri;
                    this.headers = Collections.unmodifiableMap(new LinkedHashMap<>(headers));
                    return null;
                });
    }

    public boolean isDv5GlToneMapActive() {
        return dv5GlToneMap;
    }

    public void setSurface(Surface surface) {
        onMain(
                () -> {
                    if (released || exo == null) {
                        if (surface == null) {
                            currentSurface = null;
                            firstFrameRenderedOnCurrentSurface = false;
                            releaseDv5GlBridge();
                            return null;
                        }
                        check();
                    }
                    if (dv5GlToneMap) {
                        if (surface == null || !surface.isValid()) {
                            currentSurface = null;
                            firstFrameRenderedOnCurrentSurface = false;
                            exo.setVideoSurface(null);
                            releaseDv5GlBridge();
                            return null;
                        }
                        if (surface == currentSurface && dv5GlBridge != null) {
                            return null;
                        }
                        currentSurface = surface;
                        firstFrameRenderedOnCurrentSurface = false;
                        exo.setVideoSurface(null);
                        releaseDv5GlBridge();
                        Dv5GlSurfaceBridge bridge = Dv5GlSurfaceBridge.create(surface);
                        if (bridge != null && bridge.getDecoderSurface() != null) {
                            dv5GlBridge = bridge;
                            if (lastSurfaceWidth > 0 && lastSurfaceHeight > 0) {
                                bridge.setViewportSize(lastSurfaceWidth, lastSurfaceHeight);
                            }
                            exo.setVideoSurface(bridge.getDecoderSurface());
                        } else {
                            AppLog.w(
                                    "MoviePlayer",
                                    "Dv5GlSurfaceBridge unavailable; reporting fallback error");
                            lastError = "DV5_GL_BRIDGE_INIT_FAILED";
                            if (errorListener != null) {
                                errorListener.onError(
                                        MoviePlayer.this,
                                        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                                        0);
                            }
                        }
                        return null;
                    }
                    if (surface != currentSurface) {
                        currentSurface = surface;
                        firstFrameRenderedOnCurrentSurface = false;
                    }
                    exo.setVideoSurface(surface);
                    return null;
                });
    }

    private void releaseDv5GlBridge() {
        Dv5GlSurfaceBridge old = dv5GlBridge;
        dv5GlBridge = null;
        if (old != null) {
            old.release();
        }
    }

    private volatile int lastSurfaceWidth;
    private volatile int lastSurfaceHeight;

    public void setSurfaceSize(int width, int height) {
        if (width > 0 && height > 0) {
            lastSurfaceWidth = width;
            lastSurfaceHeight = height;
        }
        Dv5GlSurfaceBridge bridge = dv5GlBridge;
        if (bridge != null) {
            bridge.setViewportSize(width, height);
        }
    }

    public void setOnPreparedListener(OnPreparedListener listener) {
        onMain(
                () -> {
                    preparedListener = listener;
                    return null;
                });
    }

    public void setOnCompletionListener(OnCompletionListener listener) {
        onMain(
                () -> {
                    completionListener = listener;
                    return null;
                });
    }

    public void setOnVideoSizeChangedListener(OnVideoSizeChangedListener listener) {
        onMain(
                () -> {
                    sizeListener = listener;
                    return null;
                });
    }

    public void setOnErrorListener(OnErrorListener listener) {
        onMain(
                () -> {
                    errorListener = listener;
                    return null;
                });
    }

    public void setOnHdrChangedListener(OnHdrChangedListener listener) {
        if (exo == null) return;
        onMain(
                () -> {
                    hdrChangedListener = listener;
                    if (listener != null && hdrVideo) {
                        listener.onHdrChanged(true);
                    }
                    return null;
                });
    }

    /** Only an already selected, clear SDR video track may supply a watched-episode tile. */
    boolean canRememberVisibleFrame() {
        if (exo == null) return false;
        return onMain(
                () -> {
                    if (released || exo.isCurrentMediaItemLive() || hdrVideo) return false;
                    androidx.media3.common.Format f = exo.getVideoFormat();
                    MediaItem current = exo.getCurrentMediaItem();
                    return current != null
                            && current.localConfiguration != null
                            && current.localConfiguration.drmConfiguration == null
                            && f != null
                            && f.width > 0
                            && f.height > 0
                            && f.drmInitData == null
                            && f.cryptoType == androidx.media3.common.C.CRYPTO_TYPE_NONE
                            && !androidx.media3.common.ColorInfo.isTransferHdr(f.colorInfo)
                            && !MimeTypes.VIDEO_DOLBY_VISION.equals(f.sampleMimeType);
                });
    }

    public boolean isHdrVideo() {
        if (exo == null) return false;
        return onMain(
                () -> {
                    if (released) return false;
                    if (dv5GlToneMap) return false;
                    if (hdrVideo) return true;
                    androidx.media3.common.Format vf = exo.getVideoFormat();
                    return vf != null
                            && (androidx.media3.common.ColorInfo.isTransferHdr(vf.colorInfo)
                                    || MimeTypes.VIDEO_DOLBY_VISION.equals(vf.sampleMimeType));
                });
    }

    public boolean isUnsupportedDolbyVisionProfile5() {
        if (exo == null) return false;
        return onMain(() -> unsupportedDvProfile5);
    }

    public boolean isDolbyVisionTrackDetected() {
        if (exo == null) return false;
        return onMain(() -> dolbyVisionTrackDetected);
    }

    public String activeVideoMimeType() {
        if (exo == null) return "";
        return onMain(
                () -> {
                    if (released) return "";
                    androidx.media3.common.Format vf = exo.getVideoFormat();
                    return vf != null && vf.sampleMimeType != null ? vf.sampleMimeType : "";
                });
    }

    private static final java.util.regex.Pattern DV_WORD_PATTERN =
            java.util.regex.Pattern.compile("(?i)(?:^|[^a-z0-9])dv(?:$|[^a-z0-9])");
    private static final java.util.regex.Pattern HDR_WORD_PATTERN =
            java.util.regex.Pattern.compile("(?i)(?:^|[^a-z0-9])hdr(?:$|[^a-z0-9])");

    /**
     * Detects when a pure Dolby Vision (typically Netflix Profile 5 IPT-PQ-C2) netdisk source is
     * being played via an H.264 cloud-transcoded fallback stream, which commonly bakes green/purple
     * color distortion into the transcoded frames because server-side transcoders omit Profile 5
     * IPT reshaping. Hybrid DV+HDR10 streams carry an HDR10 base layer and are excluded.
     */
    static boolean looksLikeTranscodedDolbyVisionColorRisk(
            String episodeName, String lineName, String actualVideoMime) {
        if (actualVideoMime == null || actualVideoMime.isEmpty()) return false;
        String mimeLower = actualVideoMime.toLowerCase(Locale.ROOT);
        if (!mimeLower.contains("avc") && !mimeLower.contains("h264")) return false;
        String meta =
                ((episodeName == null ? "" : episodeName)
                                + " "
                                + (lineName == null ? "" : lineName))
                        .toLowerCase(Locale.ROOT)
                        .trim();
        if (meta.isEmpty()) return false;
        boolean mentionsDv =
                meta.contains("杜比视界")
                        || meta.contains("dolby vision")
                        || meta.contains("dolby.vision")
                        || meta.contains("dovi")
                        || DV_WORD_PATTERN.matcher(meta).find();
        if (!mentionsDv) return false;
        boolean mentionsHdrBase =
                meta.contains("hdr10")
                        || meta.contains("hdr+")
                        || meta.contains("dv.hdr")
                        || meta.contains("dv+hdr")
                        || meta.contains("hdr.dv")
                        || meta.contains("hdr+dv")
                        || HDR_WORD_PATTERN.matcher(meta).find();
        return !mentionsHdrBase;
    }

    public void setOptions(org.json.JSONObject metadata) {
        onMain(
                () -> {
                    options = new org.json.JSONObject(metadata.toString());
                    return null;
                });
    }

    static final int PROBE_BUDGET_MS = MediaContentProbe.BUDGET_MS;
    static final int PROBE_MAX_BYTES = MediaContentProbe.MAX_BYTES;

    private static Map<String, String> sanitizeHeadersForAddress(
            Uri address, Map<String, String> sourceHeaders) {
        Map<String, String> out = new LinkedHashMap<>(sourceHeaders);
        if (address != null && ProxyAddress.isLoopbackHost(address.getHost())) {
            String capturedOrigin = null;
            String capturedHost = null;
            for (java.util.Iterator<Map.Entry<String, String>> it = out.entrySet().iterator();
                    it.hasNext(); ) {
                Map.Entry<String, String> e = it.next();
                String k = e.getKey();
                if ("Origin".equalsIgnoreCase(k)) {
                    String v = e.getValue();
                    it.remove();
                    if (capturedOrigin == null && v != null && !v.isEmpty()) capturedOrigin = v;
                } else if ("Host".equalsIgnoreCase(k)) {
                    String v = e.getValue();
                    it.remove();
                    if (capturedHost == null && v != null && !v.isEmpty()) capturedHost = v;
                }
            }
            if (capturedOrigin != null) out.put("X-Movie-Origin", capturedOrigin);
            if (capturedHost != null) out.put("X-Movie-Host", capturedHost);
        }
        return out;
    }

    /** Arm Media3 before buffering so audio focus and the playback clock are ready at STATE_READY. */
    void prepareForForegroundVod(boolean startWhenReady) {
        if (startWhenReady && exo != null) {
            exo.setPlayWhenReady(true);
        }
        prepareAsync();
    }

    public void prepareAsync() {
        onMain(
                () -> {
                    check();
                    if (uri == null) throw new IllegalStateException("No media item");
                    final int ticket = ++preparation;
                    lastHttpStatus = 0;
                    libraryRetryAfterSeconds = 0;
                    RequestScope previousScope = probeScope;
                    if (previousScope != null) previousScope.cancel();
                    final RequestScope scope = new RequestScope();
                    probeScope = scope;
                    final Uri address = uri;
                    final Map<String, String> requestHeaders =
                            sanitizeHeadersForAddress(address, headers);
                    final String epName =
                            options.optString("_episodeName", "").toLowerCase(Locale.ROOT);
                    final boolean isLive = options.optBoolean("live", false);
                    readySent = false;
                    if (hlsPlayback != null) hlsPlayback.close();
                    hlsPlayback = isLive ? null : HlsStreamProxy.attach(address.toString());
                    segmentRecovery.reset();
                    directHlsPolicy = null;
                    failedOwnedSegment = false;
                    resumeSource = null;
                    if (hlsPlayback == null) pendingHlsResume = 0;
                    videoDecoder = "";
                    videoInitFailure.clear();
                    hardwareInitFailed = false;
                    decoderStartupStall.reset();
                    bufferedUnderruns = 0;
                    stuckPlaying = lastStuckPlayer = false;
                    main.removeCallbacks(checkDecoderStartup);
                    resetSeekClockState();
                    exoPendingSeekGen = 0L;
                    exoSeekDiscontinuitySeen = false;
                    hlsFallbackAttempted = false;
                    maxKnownDurationMs = 0;
                    prepareStarted = android.os.SystemClock.elapsedRealtime();
                    firstFrameMs = -1;
                    firstFrameRenderedOnCurrentSurface = false;
                    hasVideoTrack = null;
                    lastTlsError = false;

                    String declared = MediaOptions.mime(options);
                    // The registered proxy already knows the container. Probing this URI
                    // first would fetch and rewrite the same master playlist twice.
                    if (hlsPlayback != null) {
                        ambiguousMediaName = false;
                        startExoPrepare(
                                address,
                                requestHeaders,
                                scope,
                                MimeTypes.APPLICATION_M3U8,
                                false,
                                ticket);
                        return null;
                    }
                    String fullLower = address.toString().toLowerCase(Locale.ROOT);
                    // Query tokens and display names are not container signatures.
                    int uriType = Util.inferContentType(address);
                    boolean explicitHls = uriType == C.CONTENT_TYPE_HLS;
                    boolean explicitDash = uriType == C.CONTENT_TYPE_DASH;
                    String fileName = options.optString("fileName", "");
                    boolean isMountedBluray = BlurayIsoProxy.isBlurayProxyUrl(address.toString());
                    boolean disguised =
                            !isMountedBluray
                                    && MediaContentProbe.needsSignature(
                                            address.getPath(), epName, fileName, declared);
                    if (!disguised
                            && address.isHierarchical()
                            && address.getEncodedQuery() != null) {
                        disguised =
                                MediaContentProbe.disguisedPath(
                                                address.getQueryParameter("filename"))
                                        || MediaContentProbe.disguisedPath(
                                                address.getQueryParameter("fileName"))
                                        || MediaContentProbe.disguisedPath(
                                                address.getQueryParameter("name"));
                    }
                    ambiguousMediaName = disguised;
                    boolean hintedHls =
                            !disguised
                                    && (explicitHls
                                            || fullLower.contains(".m3u8")
                                            || fullLower.contains("type=m3u8")
                                            || fullLower.contains("format=m3u8")
                                            || fullLower.contains("/hls/"));
                    // Route opaque script responses through the same cancellable worker as
                    // other ambiguous media. A display name like "episode.mp4" can hide an MPD.
                    boolean scriptProxy =
                            ProxyAddress.isLoopbackHost(address.getHost())
                                    && MediaContentProbe.loopbackRoute(fullLower)
                                            == MediaContentProbe.LoopbackRoute.SCRIPT;
                    boolean knownContainer =
                            !scriptProxy
                                    && !hintedHls
                                    && !explicitDash
                                    && !detectKnownContainer(epName, address).isEmpty();
                    boolean cloudOrLocalProxy =
                            !isLive
                                    && !hintedHls
                                    && !explicitDash
                                    && isCloudDriveOrLocalProxyContainer(address, fullLower);
                    boolean isLocalScheme =
                            "file".equalsIgnoreCase(address.getScheme())
                                    || "content".equalsIgnoreCase(address.getScheme());
                    // SAF document IDs can be opaque even when the display name was a video.
                    boolean opaqueDocument =
                            "content".equalsIgnoreCase(address.getScheme())
                                    && !knownContainer
                                    && !explicitHls
                                    && !explicitDash
                                    && declared == null;
                    if (!disguised
                            && !opaqueDocument
                            && (isLocalScheme
                                    || isLive
                                    || declared != null
                                    || hintedHls
                                    || explicitDash
                                    || knownContainer
                                    || cloudOrLocalProxy)) {
                        String fastMime =
                                declared != null
                                        ? declared
                                        : hintedHls
                                                ? MimeTypes.APPLICATION_M3U8
                                                : explicitDash ? MimeTypes.APPLICATION_MPD : null;
                        startExoPrepare(address, requestHeaders, scope, fastMime, false, ticket);
                        return null;
                    }

                    // Signed URLs, aliases and opaque SAF IDs can hide the actual container.
                    // Read a bounded prefix off the UI thread before selecting a media source.
                    Thread sniff =
                            new Thread(
                                    () -> {
                                        String mime = null;
                                        try {
                                            mime =
                                                    scope.call(
                                                            () ->
                                                                    sniffMime(
                                                                            context,
                                                                            address,
                                                                            requestHeaders,
                                                                            scope));
                                        } catch (Exception ignored) {
                                        }
                                        if (scope.cancelled) return;
                                        final boolean probed = mime != null;
                                        final String resolvedMime = probed ? mime : declared;
                                        main.post(
                                                () ->
                                                        startExoPrepare(
                                                                address,
                                                                requestHeaders,
                                                                scope,
                                                                resolvedMime,
                                                                probed,
                                                                ticket));
                                    },
                                    "media-type-probe");
                    sniff.setDaemon(true);
                    sniff.start();
                    return null;
                });
    }

    private void startExoPrepare(
            Uri address,
            Map<String, String> requestHeaders,
            RequestScope scope,
            String resolvedMime,
            boolean probed,
            int ticket) {
        if (released || (scope != null && scope.cancelled) || ticket != preparation) return;
        try {
            String userAgent =
                    options.optBoolean("live", false) ? Cms.USER_AGENT : defaultUserAgent(context);
            for (Map.Entry<String, String> header : requestHeaders.entrySet())
                if (header.getKey().equalsIgnoreCase("User-Agent")) userAgent = header.getValue();
            OkHttpClient client =
                    ijkMode
                            ? mediaHttpClient()
                                    .newBuilder()
                                    .connectTimeout(20, TimeUnit.SECONDS)
                                    .readTimeout(45, TimeUnit.SECONDS)
                                    .build()
                            : mediaHttpClient();
            if (options.has("embySession") && requestHeaders.containsKey("X-Emby-Token")) {
                okhttp3.HttpUrl server = okhttp3.HttpUrl.get(address.toString());
                client =
                        client.newBuilder()
                                .addNetworkInterceptor(
                                        chain -> {
                                            okhttp3.Request req = chain.request();
                                            okhttp3.HttpUrl dest = req.url();
                                            if (!server.scheme().equals(dest.scheme())
                                                    || !server.host().equals(dest.host())
                                                    || server.port() != dest.port()) {
                                                req =
                                                        req.newBuilder()
                                                                .removeHeader("X-Emby-Token")
                                                                .build();
                                            }
                                            return chain.proceed(req);
                                        })
                                .build();
            }
            // An in-process proxy can read a cached prefix at memory speed, hiding its uplink.
            final StartupTransferRate startupRate =
                    !ijkMode
                                    && !options.optBoolean("live", false)
                                    && ("http".equalsIgnoreCase(address.getScheme())
                                            || "https".equalsIgnoreCase(address.getScheme()))
                                    && Util.inferContentTypeForUriAndMimeType(address, resolvedMime)
                                            == C.CONTENT_TYPE_OTHER
                                    && !ProxyAddress.isInProcessMediaProxy(address.toString())
                                    && !ProxyAddress.isSourceProxy(address.toString())
                                    && !BlurayIsoProxy.isBlurayProxyUrl(address.toString())
                            ? new StartupTransferRate()
                            : null;
            loadControl.startupRate = startupRate;
            final boolean trackProgressiveContentLength =
                    !options.optBoolean("live", false)
                            && Util.inferContentTypeForUriAndMimeType(address, resolvedMime)
                                    == C.CONTENT_TYPE_OTHER;
            contentLengthBytes = resolveLocalContentLength(address);
            lastBandwidthEstimateBps = -1L;
            recentVideoProcessingOffsetMs = Double.NaN;
            activeAudioTrackConfig = null;
            androidx.media3.datasource.TransferListener speedTransferListener =
                    new androidx.media3.datasource.TransferListener() {
                        @Override
                        public void onTransferInitializing(
                                androidx.media3.datasource.DataSource source,
                                androidx.media3.datasource.DataSpec dataSpec,
                                boolean isNetwork) {}

                        @Override
                        public void onTransferStart(
                                androidx.media3.datasource.DataSource source,
                                androidx.media3.datasource.DataSpec dataSpec,
                                boolean isNetwork) {
                            if (trackProgressiveContentLength
                                    && isNetwork
                                    && contentLengthBytes <= 0L
                                    && address.equals(dataSpec.uri)) {
                                long totalLen =
                                        extractTotalContentLength(source.getResponseHeaders());
                                if (totalLen > 0L) {
                                    contentLengthBytes = totalLen;
                                }
                            }
                            if (startupRate != null && isNetwork && address.equals(dataSpec.uri)) {
                                startupRate.open(
                                        source,
                                        dataSpec.position == 0
                                                && dataSpec.length == C.LENGTH_UNSET
                                                && dataSpec.httpMethod
                                                        == androidx.media3.datasource.DataSpec
                                                                .HTTP_METHOD_GET,
                                        StartupTransferRate.fullLength(
                                                source.getResponseHeaders()));
                            }
                        }

                        @Override
                        public void onBytesTransferred(
                                androidx.media3.datasource.DataSource source,
                                androidx.media3.datasource.DataSpec dataSpec,
                                boolean isNetwork,
                                int bytesTransferred) {
                            if (bytesTransferred > 0) {
                                transferredBytesTotal.addAndGet(bytesTransferred);
                                if (startupRate != null && startupRate.observing(source))
                                    startupRate.bytes(
                                            source,
                                            android.os.SystemClock.elapsedRealtime(),
                                            bytesTransferred);
                            }
                        }

                        @Override
                        public void onTransferEnd(
                                androidx.media3.datasource.DataSource source,
                                androidx.media3.datasource.DataSpec dataSpec,
                                boolean isNetwork) {
                            if (startupRate != null) startupRate.end(source);
                        }
                    };
            transferredBytesTotal.set(0L);
            lastRateBytesSample = 0L;
            lastRateTimeMs = 0L;
            lastMeasuredBytesPerSec = -1L;
            String addrStr = address != null ? address.toString() : "";
            boolean inProcessProxy = false;
            try {
                java.net.URI parsedAddr = new java.net.URI(addrStr.trim());
                String scheme = parsedAddr.getScheme();
                String host = parsedAddr.getHost();
                int uriPort = parsedAddr.getPort();
                int activeProxyPort = 9978;
                try {
                    activeProxyPort =
                            Class.forName("com.cloud.movie.tv.ProxyAddress")
                                    .getDeclaredField("port")
                                    .getInt(null);
                } catch (Throwable ignored) {
                }
                boolean loopbackHost =
                        "127.0.0.1".equals(host)
                                || "localhost".equalsIgnoreCase(host)
                                || "::1".equals(host)
                                || "[::1]".equals(host);
                if ("http".equalsIgnoreCase(scheme)
                        && loopbackHost
                        && activeProxyPort > 0
                        && uriPort == activeProxyPort) {
                    String parsedPath = parsedAddr.getPath();
                    if (parsedPath != null
                            && parsedPath.startsWith("/kcache/")
                            && parsedPath.length() > "/kcache/".length()) {
                        inProcessProxy = true;
                    } else if ("/hls".equals(parsedPath)) {
                        String rawQuery = parsedAddr.getRawQuery();
                        if (rawQuery != null && !rawQuery.isEmpty()) {
                            for (String pair : rawQuery.split("&")) {
                                int eq = pair.indexOf('=');
                                if (eq > 0
                                        && "sid".equals(pair.substring(0, eq))
                                        && eq + 1 < pair.length()) {
                                    inProcessProxy = true;
                                    break;
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            transferCounterInstalled =
                    !inProcessProxy && !NetworkSpeedMonitor.isLocalMediaUrl(addrStr);
            OkHttpDataSource.Factory http =
                    new OkHttpDataSource.Factory(client)
                            .setUserAgent(userAgent)
                            .setDefaultRequestProperties(requestHeaders)
                            .setTransferListener(speedTransferListener);
            StartupState startupState = () -> readySent;
            DefaultDataSource.Factory data =
                    new DefaultDataSource.Factory(
                            context, new ChunkedProxyDataSource.Factory(http, startupState));
            mediaMime = resolvedMime;
            explicitMediaMime = probed;
            boolean liveStream = options.optBoolean("live", false);
            boolean mountedBlurayStream = BlurayIsoProxy.isBlurayProxyUrl(addrStr);
            androidx.media3.extractor.text.SubtitleParser.Factory subtitleParsers =
                    new androidx.media3.extractor.text.DefaultSubtitleParserFactory();
            androidx.media3.extractor.DefaultExtractorsFactory extractors =
                    new androidx.media3.extractor.DefaultExtractorsFactory()
                            .setSubtitleParserFactory(subtitleParsers)
                            .setConstantBitrateSeekingEnabled(true)
                            .setTsExtractorTimestampSearchBytes(
                                    (ijkMode || liveStream || mountedBlurayStream ? 3600 : 1500)
                                            * 188);
            if (ijkMode || liveStream || mountedBlurayStream) {
                extractors.setTsExtractorFlags(
                        androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
                                        .FLAG_ALLOW_NON_IDR_KEYFRAMES
                                | androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
                                        .FLAG_DETECT_ACCESS_UNITS
                                | androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
                                        .FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS
                                | androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
                                        .FLAG_IGNORE_SPLICE_INFO_STREAM);
            }
            androidx.media3.extractor.ExtractorsFactory containers =
                    wrapDisguisedMp3Extractors(extractors, subtitleParsers);
            if (playbackObserver != null && "127.0.0.1".equals(address.getHost())) {
                containers = playbackObserver.observeLoopback(this, address, exo, data, containers);
            }
            ResilientLoadErrorPolicy loadErrors =
                    new ResilientLoadErrorPolicy(liveStream, startupState);
            if (!liveStream
                    && hlsPlayback == null
                    && Util.inferContentTypeForUriAndMimeType(address, resolvedMime)
                            == C.CONTENT_TYPE_HLS
                    && !ProxyAddress.isInProcessMediaProxy(address.toString())) {
                directHlsPolicy = loadErrors;
            }
            mediaSourceFactory =
                    new DefaultMediaSourceFactory(data, containers)
                            .setSubtitleParserFactory(subtitleParsers)
                            .setLoadErrorHandlingPolicy(loadErrors);
            boolean progressiveVodHttp =
                    !ijkMode
                            && !liveStream
                            && ("http".equalsIgnoreCase(address.getScheme())
                                    || "https".equalsIgnoreCase(address.getScheme()))
                            && Util.inferContentTypeForUriAndMimeType(address, resolvedMime)
                                    == C.CONTENT_TYPE_OTHER;
            directMovieFactory =
                    (startupRate != null || progressiveVodHttp) && loadControl.canReadLargeChunks()
                            ? new androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory(
                                            data, containers)
                                    .setLoadErrorHandlingPolicy(loadErrors)
                                    .setContinueLoadingCheckIntervalBytes(
                                            startupRate != null ? 4 * 1024 * 1024 : 2 * 1024 * 1024)
                            : null;
            subtitleDataSourceFactory = data;
            boolean forceHighest = liveStream && options.optBoolean("livePreferHighQuality", true);
            androidx.media3.common.TrackSelectionParameters.Builder paramBuilder =
                    exo.getTrackSelectionParameters()
                            .buildUpon()
                            .setForceHighestSupportedBitrate(forceHighest);
            if (liveStream) {
                // Tunneling on interlaced 1080i IPTV broadcasts causes white mosaic artifacts on
                // many Amlogic/Rockchip/MediaTek TV SoCs; keep tunneling off for live TV.
                if (paramBuilder
                        instanceof
                        androidx.media3.exoplayer.trackselection.DefaultTrackSelector.Parameters
                                .Builder) {
                    ((androidx.media3.exoplayer.trackselection.DefaultTrackSelector.Parameters
                                            .Builder)
                                    paramBuilder)
                            .setTunnelingEnabled(false);
                }
            }
            exo.setTrackSelectionParameters(paramBuilder.build());
            MediaSource source = playbackSource(address);
            if (hlsPlayback != null
                    && pendingHlsResume > 0
                    && !options.has("_al14OriginDurationMs")) {
                resumeSource = new ResumeSource(source, pendingHlsResume);
                source = resumeSource;
            }
            exo.setMediaSource(source);
            exo.prepare();
        } catch (Throwable error) {
            if (error instanceof ThreadDeath) throw (ThreadDeath) error;
            lastError = error.getClass().getSimpleName();
            if (errorListener != null)
                errorListener.onError(
                        MoviePlayer.this, PlaybackException.ERROR_CODE_UNSPECIFIED, 0);
        }
    }

    static boolean retryUnverifiedManifest(
            boolean ambiguousName, boolean verifiedType, int errorCode) {
        return ambiguousName
                && !verifiedType
                && (errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED
                        || errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED);
    }

    static boolean shouldRetryAsHlsFallback(String mediaMime, String episodeName, Uri address) {
        if (address == null) return false;
        return shouldRetryAsHlsFallback(
                mediaMime,
                episodeName,
                address.getScheme(),
                address.getHost(),
                address.getPath(),
                address.getQuery(),
                address.toString());
    }

    static boolean shouldRetryAsHlsFallback(
            String mediaMime,
            String episodeName,
            String scheme,
            String host,
            String path,
            String query,
            String fullUrl) {
        if (mediaMime != null && !mediaMime.isEmpty()) return false;
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) return false;
        String fullLower = fullUrl == null ? "" : fullUrl.toLowerCase(Locale.ROOT);
        if (fullLower.contains("m3u8") || fullLower.contains("hls")) return true;
        if (!matchContainerToken(episodeName, CONTAINER_EXT_PATTERN).isEmpty()
                || !matchContainerToken(path, CONTAINER_EXT_PATTERN).isEmpty()
                || !matchContainerToken(query, QUERY_CONTAINER_EXT_PATTERN).isEmpty()) {
            return false;
        }
        String hostLower = host == null ? "" : host.toLowerCase(Locale.ROOT);
        if (isCloudDriveOrLocalProxyHost(hostLower, fullLower)) return false;
        return true;
    }

    static boolean isCloudDriveOrLocalProxyContainer(Uri address, String fullLower) {
        if (fullLower == null || fullLower.isEmpty()) return false;
        if (fullLower.contains("m3u8") || fullLower.contains(".mpd")) return false;
        String host =
                address == null || address.getHost() == null
                        ? ""
                        : address.getHost().toLowerCase(Locale.ROOT);
        return isCloudDriveOrLocalProxyHost(host, fullLower);
    }

    private static boolean isCloudDriveOrLocalProxyHost(String host, String fullLower) {
        if (fullLower == null || fullLower.isEmpty()) return false;
        if (fullLower.contains("m3u8") || fullLower.contains(".mpd")) return false;
        if (ProxyAddress.isLoopbackHost(host)
                && (MediaContentProbe.loopbackRoute(fullLower)
                                == MediaContentProbe.LoopbackRoute.NETDISK
                        || ProxyAddress.isInProcessMediaProxy(fullLower)
                        || fullLower.contains("/bluray/"))) {
            return true;
        }
        return host.contains("quark.cn")
                || host.contains("uc.cn")
                || host.contains("aliyundrive")
                || host.contains("alipan")
                || host.contains("baidupcs")
                || host.contains("pcs.baidu")
                || host.contains("115.com")
                || host.contains("115cdn")
                || host.contains("123pan")
                || host.contains("189.cn")
                || host.contains("139.com")
                || host.contains("xunlei");
    }

    static androidx.media3.extractor.ExtractorsFactory wrapDisguisedMp3Extractors(
            final androidx.media3.extractor.DefaultExtractorsFactory base) {
        return wrapDisguisedMp3Extractors(base, null);
    }

    static androidx.media3.extractor.ExtractorsFactory wrapDisguisedMp3Extractors(
            final androidx.media3.extractor.DefaultExtractorsFactory base,
            final androidx.media3.extractor.text.SubtitleParser.Factory initialSubtitleParsers) {
        final androidx.media3.extractor.text.SubtitleParser.Factory[] parserRef =
                new androidx.media3.extractor.text.SubtitleParser.Factory[] {
                    initialSubtitleParsers
                };
        return new androidx.media3.extractor.ExtractorsFactory() {
            @Override
            public androidx.media3.extractor.ExtractorsFactory
                    experimentalSetTextTrackTranscodingEnabled(boolean enabled) {
                base.experimentalSetTextTrackTranscodingEnabled(enabled);
                return this;
            }

            @Override
            public androidx.media3.extractor.ExtractorsFactory setSubtitleParserFactory(
                    androidx.media3.extractor.text.SubtitleParser.Factory subtitleParserFactory) {
                parserRef[0] = subtitleParserFactory;
                base.setSubtitleParserFactory(subtitleParserFactory);
                return this;
            }

            @Override
            public androidx.media3.extractor.Extractor[] createExtractors() {
                return appendBdavM2tsExtractor(
                        reorderDisguisedMp3Extractors(base.createExtractors()), parserRef[0]);
            }

            @Override
            public androidx.media3.extractor.Extractor[] createExtractors(
                    Uri uri, Map<String, java.util.List<String>> responseHeaders) {
                return appendBdavM2tsExtractor(
                        reorderDisguisedMp3Extractors(base.createExtractors(uri, responseHeaders)),
                        parserRef[0]);
            }
        };
    }

    private static androidx.media3.extractor.Extractor[] appendBdavM2tsExtractor(
            androidx.media3.extractor.Extractor[] list,
            androidx.media3.extractor.text.SubtitleParser.Factory subtitleParsers) {
        if (list == null) {
            return new androidx.media3.extractor.Extractor[] {
                new BdavM2tsExtractor(subtitleParsers)
            };
        }
        int insertAt = list.length;
        for (int i = 0; i < list.length; i++) {
            String name = list[i].getClass().getSimpleName();
            if ("TsExtractor".equals(name)) {
                insertAt = i + 1;
                break;
            }
            if (name.contains("Mp3")) {
                insertAt = i;
                break;
            }
        }
        androidx.media3.extractor.Extractor[] out =
                new androidx.media3.extractor.Extractor[list.length + 1];
        System.arraycopy(list, 0, out, 0, insertAt);
        out[insertAt] = new BdavM2tsExtractor(subtitleParsers);
        System.arraycopy(list, insertAt, out, insertAt + 1, list.length - insertAt);
        return out;
    }

    /**
     * Netdisk shares frequently rename MP4/MKV/FLV video files to {@code .mp3} to evade content
     * filters (#31). When Media3 places {@code Mp3Extractor} at index 0 based on the {@code .mp3}
     * suffix or {@code audio/mpeg} header, its permissive sync-word scan can false-match H.264/HEVC
     * bitstreams and drop the video track. Moving strict magic-byte video container extractors
     * ahead of {@code Mp3Extractor} lets real video containers match at byte 0 while genuine MP3
     * audio files fall through to {@code Mp3Extractor} immediately.
     */
    static androidx.media3.extractor.Extractor[] reorderDisguisedMp3Extractors(
            androidx.media3.extractor.Extractor[] list) {
        if (list == null || list.length <= 1) return list;
        if (!list[0].getClass().getSimpleName().contains("Mp3")) return list;
        java.util.List<androidx.media3.extractor.Extractor> strictVideo =
                new java.util.ArrayList<androidx.media3.extractor.Extractor>(6);
        java.util.List<androidx.media3.extractor.Extractor> rest =
                new java.util.ArrayList<androidx.media3.extractor.Extractor>(list.length);
        for (int i = 0; i < list.length; i++) {
            androidx.media3.extractor.Extractor ex = list[i];
            String name = ex.getClass().getSimpleName();
            if (name.contains("Mp4")
                    || name.contains("Matroska")
                    || name.contains("Mkv")
                    || name.contains("Flv")
                    || name.contains("Avi")
                    || name.contains("BdavM2ts")) {
                strictVideo.add(ex);
            } else {
                rest.add(ex);
            }
        }
        if (strictVideo.isEmpty()) return list;
        androidx.media3.extractor.Extractor[] out =
                new androidx.media3.extractor.Extractor[list.length];
        int idx = 0;
        for (int i = 0; i < strictVideo.size(); i++) out[idx++] = strictVideo.get(i);
        for (int i = 0; i < rest.size(); i++) out[idx++] = rest.get(i);
        return out;
    }

    private static String sniffMime(
            Context context, Uri address, Map<String, String> requestHeaders, RequestScope scope) {
        if (scope != null && scope.cancelled) return null;
        try {
            if ("file".equalsIgnoreCase(address.getScheme())
                    || "content".equalsIgnoreCase(address.getScheme())) {
                android.os.CancellationSignal signal = new android.os.CancellationSignal();
                Runnable cancel = signal::cancel;
                RequestScope.onCancel(cancel);
                try (android.content.res.AssetFileDescriptor fd =
                        context.getContentResolver()
                                .openAssetFileDescriptor(address, "r", signal)) {
                    if (fd == null || fd.getParcelFileDescriptor().getStatSize() < 0) return null;
                    try (java.io.InputStream stream = fd.createInputStream()) {
                        return MediaContentProbe.probeFile(stream);
                    }
                } finally {
                    RequestScope.offCancel(cancel);
                }
            }
            Map<String, String> probeHeaders = new LinkedHashMap<>(requestHeaders);
            if (ProxyAddress.isLoopbackHost(address.getHost()))
                probeHeaders.put(ChunkedProxyDataSource.HEADER_CHUNKED_CLIENT, "1");
            return MediaContentProbe.probe(
                    new URL(address.toString()), probeHeaders, defaultUserAgent(context), scope);
        } catch (Exception ignored) {
            return null;
        }
    }

    public void start() {
        onMain(
                () -> {
                    check();
                    exo.play();
                    // Replaying from EOF can retain playWhenReady and emit no change callback.
                    notifyPlayIntent(true);
                    return null;
                });
    }

    public void pause() {
        onMain(
                () -> {
                    if (!released && exo != null) {
                        exo.pause();
                        notifyPlayIntent(false);
                    }
                    return null;
                });
    }

    public void seekTo(int ms) {
        onMain(
                () -> {
                    check();
                    pendingHlsResume = 0;
                    resumeSource = null;
                    int clamped = Math.max(0, ms);
                    int prePos = milliseconds(exo.getCurrentPosition());
                    loadControl.finishInitialTransfer();
                    bufferedUnderruns = 0;
                    exoPendingSeekGen = beginSeek(clamped, prePos);
                    exoSeekDiscontinuitySeen = false;
                    exo.seekTo(clamped);
                    return null;
                });
    }

    public boolean isPlaying() {
        return onMain(() -> !released && exo != null && exo.isPlaying());
    }

    boolean isStandardMedia3() {
        return getClass() == MoviePlayer.class && !ijkMode && !dv5GlToneMap;
    }

    // isPlaying() is false in both cases. Pause must still cancel automatic resume.
    boolean hasPendingPlayIntent() {
        return onMain(
                () -> {
                    if (released
                            || !readySent
                            || exo == null
                            || !exo.getPlayWhenReady()
                            || exo.getPlayerError() != null) return false;
                    int state = exo.getPlaybackState();
                    return state == Player.STATE_BUFFERING
                            || (state == Player.STATE_READY
                                    && exo.getPlaybackSuppressionReason()
                                            == Player
                                                    .PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS);
                });
    }

    public int getCurrentPosition() {
        return onMain(() -> released || exo == null ? 0 : milliseconds(exo.getCurrentPosition()));
    }

    private int maxKnownDurationMs = 0;

    public int getDuration() {
        return onMain(
                () -> {
                    if (released || exo == null) return 0;
                    long raw = exo.getDuration();
                    if (raw == C.TIME_UNSET || raw <= 0) {
                        raw = exo.getContentDuration();
                    }
                    int ms = milliseconds(raw);
                    if (ms > maxKnownDurationMs) {
                        maxKnownDurationMs = ms;
                    }
                    return ms > 0 ? ms : maxKnownDurationMs;
                });
    }

    public int getVideoWidth() {
        return onMain(
                () ->
                        released || exo == null
                                ? 0
                                : Math.round(
                                        exo.getVideoSize().width
                                                * exo.getVideoSize().pixelWidthHeightRatio));
    }

    private static String shortVideoCodec(String mime) {
        if (mime == null) return "";
        String m = mime.toLowerCase(Locale.ROOT);
        if (m.contains("dolby-vision") || m.contains("dvhe") || m.contains("dvh1")) return "杜比视界";
        if (m.contains("hevc") || m.contains("h265")) return "HEVC";
        if (m.contains("avc") || m.contains("h264")) return "H.264";
        if (m.contains("av01") || m.contains("av1")) return "AV1";
        if (m.contains("vp9")) return "VP9";
        if (m.contains("mp4v")) return "MPEG4";
        return "";
    }

    private static String shortAudioCodec(String mime) {
        if (mime == null) return "";
        String m = mime.toLowerCase(Locale.ROOT);
        if (m.contains("eac3")) return "EAC3";
        if (m.contains("ac3")) return "AC3";
        if (m.contains("truehd")) return "TrueHD";
        if (m.contains("dts")) return "DTS";
        if (m.contains("flac")) return "FLAC";
        if (m.contains("opus")) return "Opus";
        if (m.contains("mp4a") || m.contains("aac")) return "AAC";
        if (m.contains("mpeg") || m.contains("mp3")) return "MP3";
        return "";
    }

    private static final java.util.regex.Pattern CONTAINER_EXT_PATTERN =
            java.util.regex.Pattern.compile(
                    "(?i)\\.(mkv|mp4|m4v|webm|avi|mov|flv|ts|m2ts)(?:$|[^a-z0-9])");

    private static final java.util.regex.Pattern QUERY_CONTAINER_EXT_PATTERN =
            java.util.regex.Pattern.compile(
                    "(?i)\\.(mkv|mp4|m4v|webm|avi|mov|flv|m2ts)(?:$|[^a-z0-9])");

    static String detectKnownContainer(String epName, Uri address) {
        String candidate = matchContainerToken(epName, CONTAINER_EXT_PATTERN);
        if (!candidate.isEmpty()) return candidate;
        if (address != null) {
            candidate = matchContainerToken(address.getPath(), CONTAINER_EXT_PATTERN);
            if (!candidate.isEmpty()) return candidate;
            candidate = matchContainerToken(address.getQuery(), QUERY_CONTAINER_EXT_PATTERN);
            if (!candidate.isEmpty()) return candidate;
        }
        return "";
    }

    private static String matchContainerToken(String input, java.util.regex.Pattern pattern) {
        if (input == null || input.isEmpty()) return "";
        java.util.regex.Matcher m = pattern.matcher(input);
        if (!m.find()) return "";
        String ext = m.group(1).toLowerCase(Locale.ROOT);
        switch (ext) {
            case "mkv":
                return "MKV";
            case "mp4":
            case "m4v":
                return "MP4";
            case "webm":
                return "WebM";
            case "avi":
                return "AVI";
            case "mov":
                return "MOV";
            case "flv":
                return "FLV";
            case "ts":
            case "m2ts":
                return "TS";
            default:
                return "";
        }
    }

    private String shortContainerFormat() {
        String epName =
                options != null
                        ? options.optString("_episodeName", "").toLowerCase(Locale.ROOT)
                        : "";
        String u = uri != null ? uri.toString().toLowerCase(Locale.ROOT) : "";
        String m = mediaMime != null ? mediaMime.toLowerCase(Locale.ROOT) : "";
        if (m.contains("mpegurl") || u.contains(".m3u8")) return "HLS";
        if (m.contains("dash") || u.contains(".mpd")) return "DASH";
        if (m.contains("matroska")) return "MKV";
        String detected = detectKnownContainer(epName, uri);
        if (!detected.isEmpty()) return detected;
        return "";
    }

    public String videoResolution() {
        return onMain(
                () -> {
                    if (released || exo == null) return "分辨率未知";
                    androidx.media3.common.Format format = exo.getVideoFormat();
                    androidx.media3.common.Format audioFormat = exo.getAudioFormat();
                    int w =
                            format != null && format.width > 0
                                    ? format.width
                                    : exo.getVideoSize().width;
                    int h =
                            format != null && format.height > 0
                                    ? format.height
                                    : exo.getVideoSize().height;
                    if (w <= 0 || h <= 0) return "分辨率未知";
                    int longEdge = Math.max(w, h);
                    String tier =
                            longEdge >= 3800
                                    ? "4K "
                                    : longEdge >= 2500
                                            ? "2K "
                                            : longEdge >= 1900
                                                    ? "1080P "
                                                    : longEdge >= 1200 ? "720P " : "";
                    StringBuilder sb = new StringBuilder();
                    sb.append(tier).append(w).append(" × ").append(h);
                    String vCodec = format != null ? shortVideoCodec(format.sampleMimeType) : "";
                    if (!vCodec.isEmpty()) sb.append(" · ").append(vCodec);
                    if (format != null
                            && format.colorInfo != null
                            && androidx.media3.common.ColorInfo.isTransferHdr(format.colorInfo)
                            && !"杜比视界".equals(vCodec)) {
                        sb.append(" HDR");
                    }
                    String aCodec =
                            audioFormat != null ? shortAudioCodec(audioFormat.sampleMimeType) : "";
                    if (!aCodec.isEmpty()) sb.append(" · ").append(aCodec);
                    String container = shortContainerFormat();
                    if (!container.isEmpty()) sb.append(" · ").append(container);
                    return sb.toString();
                });
    }

    public java.util.List<String> mediaBadges() {
        return onMain(
                () -> {
                    java.util.List<String> out = new java.util.ArrayList<>(4);
                    if (released || exo == null) return out;
                    androidx.media3.common.Format vf = exo.getVideoFormat();
                    androidx.media3.common.Format srcVf = selectedSourceVideoFormat;
                    if (dv5GlToneMap && srcVf != null) {
                        vf = srcVf;
                    }
                    androidx.media3.common.Format af = exo.getAudioFormat();
                    int w = vf != null && vf.width > 0 ? vf.width : exo.getVideoSize().width;
                    int h = vf != null && vf.height > 0 ? vf.height : exo.getVideoSize().height;
                    int longEdge = Math.max(w, h);
                    String tier =
                            longEdge >= 3800
                                    ? "4K"
                                    : longEdge >= 2500
                                            ? "2K"
                                            : longEdge >= 1900
                                                    ? "1080P"
                                                    : longEdge >= 1200
                                                            ? "720P"
                                                            : (w > 0 && h > 0 ? h + "P" : "");
                    String vMime =
                            vf != null && vf.sampleMimeType != null
                                    ? vf.sampleMimeType.toLowerCase(Locale.ROOT)
                                    : "";
                    String vCodecs =
                            vf != null && vf.codecs != null
                                    ? vf.codecs.toLowerCase(Locale.ROOT)
                                    : "";
                    boolean isDv =
                            vMime.contains("dolby-vision")
                                    || vCodecs.contains("dvhe")
                                    || vCodecs.contains("dvh1")
                                    || vCodecs.contains("dav1");
                    String dvProfile = "";
                    if (isDv) {
                        java.util.regex.Matcher m =
                                java.util.regex.Pattern.compile("(?:dvhe|dvh1|dav1)\\.0*(\\d+)")
                                        .matcher(vCodecs);
                        if (m.find()) dvProfile = "P" + m.group(1);
                    }
                    if (!dvProfile.isEmpty() && !tier.isEmpty()) {
                        out.add("DOLBY " + dvProfile + " · " + tier);
                    } else if (!tier.isEmpty()) {
                        out.add(tier);
                    }

                    if (isDv) {
                        out.add("DOLBY VISION");
                    } else if (vf != null
                            && vf.colorInfo != null
                            && androidx.media3.common.ColorInfo.isTransferHdr(vf.colorInfo)) {
                        out.add(
                                vf.colorInfo.colorTransfer == C.COLOR_TRANSFER_HLG
                                        ? "HLG HDR"
                                        : "HDR10");
                    } else if (vf != null) {
                        String vc = shortVideoCodec(vf.sampleMimeType);
                        if (!vc.isEmpty() && !"杜比视界".equals(vc)) out.add(vc);
                    }

                    if (af != null && af.sampleMimeType != null) {
                        String am = af.sampleMimeType.toLowerCase(Locale.ROOT);
                        int ch = af.channelCount;
                        String chTag =
                                ch == 8
                                        ? " 7.1"
                                        : ch == 6
                                                ? " 5.1"
                                                : ch == 2
                                                        ? " 2.0"
                                                        : ch == 1
                                                                ? " 1.0"
                                                                : (ch > 0 ? " " + ch + "CH" : "");
                        if (am.contains("eac3-joc")) out.add("DD+ ATMOS" + chTag);
                        else if (am.contains("eac3")) out.add("DD+" + chTag);
                        else if (am.contains("ac3")) out.add("DOLBY AUDIO" + chTag);
                        else if (am.contains("truehd")) out.add("TRUEHD" + chTag);
                        else if (am.contains("vnd.dts.hd")) out.add("DTS-HD" + chTag);
                        else if (am.contains("dts")) out.add("DTS" + chTag);
                        else if (am.contains("flac")) out.add("FLAC" + chTag);
                        else if (am.contains("opus")) out.add("OPUS" + chTag);
                        else if (am.contains("mp4a") || am.contains("aac")) out.add("AAC" + chTag);
                        else if (am.contains("mpeg") || am.contains("mp3")) out.add("MP3");
                    }

                    boolean swDec = isSoftwareVideoDecoderName(videoDecoder);
                    out.add(ijkMode ? "IJK 播放" : (swDec ? "软解播放" : "原生播放"));
                    return out;
                });
    }

    public int getVideoHeight() {
        return onMain(() -> released || exo == null ? 0 : exo.getVideoSize().height);
    }

    public String getLastError() {
        return onMain(() -> lastError);
    }

    public int softFallbackMode() {
        return onMain(() -> lastErrorTrack == C.TRACK_TYPE_AUDIO ? 3 : 2);
    }

    public String getFailureMessage(int code) {
        return onMain(() -> PlaybackFailure.message(code, lastHttpStatus, lastTlsError));
    }

    public org.json.JSONObject decoderDiagnostics() {
        return onMain(
                () -> {
                    org.json.JSONObject info =
                            new org.json.JSONObject()
                                    .put("video_decoder", videoDecoder)
                                    .put("audio_decoder", audioDecoder)
                                    .put("output_state", videoOutputStateName())
                                    .put("tls_error", lastTlsError);
                    if (!videoInitFailure.name.isEmpty()) {
                        info.put("video_init_failed_decoder", videoInitFailure.name)
                                .put("video_init_failure_code", videoInitFailure.code);
                    }
                    if (hasVideoTrack != null) {
                        info.put("has_video_track", hasVideoTrack.booleanValue());
                    }
                    if (released || exo == null) return info;
                    androidx.media3.common.Format vf = exo.getVideoFormat(),
                            af = exo.getAudioFormat();
                    if (vf != null) {
                        info.put("video_mime", vf.sampleMimeType)
                                .put("width", vf.width)
                                .put("height", vf.height)
                                .put("frame_rate", vf.frameRate);
                        if (vf.colorInfo != null)
                            info.put("color_space", vf.colorInfo.colorSpace)
                                    .put("color_transfer", vf.colorInfo.colorTransfer)
                                    .put("color_range", vf.colorInfo.colorRange)
                                    .put("luma_bitdepth", vf.colorInfo.lumaBitdepth)
                                    .put(
                                            "hdr",
                                            androidx.media3.common.ColorInfo.isTransferHdr(
                                                    vf.colorInfo));
                    }
                    info.put("first_frame_ms", firstFrameMs);
                    if (af != null)
                        info.put("audio_mime", af.sampleMimeType)
                                .put("channels", af.channelCount)
                                .put("audio_language", af.language != null ? af.language : "");
                    androidx.media3.exoplayer.DecoderCounters vc = exo.getVideoDecoderCounters(),
                            ac = exo.getAudioDecoderCounters();
                    if (vc != null) {
                        vc.ensureUpdated();
                        info.put("video_rendered", vc.renderedOutputBufferCount)
                                .put("video_dropped", vc.droppedBufferCount);
                    }
                    if (ac != null) {
                        ac.ensureUpdated();
                        info.put("audio_rendered", ac.renderedOutputBufferCount);
                    }
                    return info;
                });
    }

    static long extractTotalContentLength(Map<String, java.util.List<String>> headers) {
        if (headers == null || headers.isEmpty()) return -1L;
        String range = "";
        String length = "";
        for (Map.Entry<String, java.util.List<String>> h : headers.entrySet()) {
            if (h.getKey() == null || h.getValue() == null || h.getValue().isEmpty()) continue;
            String value = h.getValue().get(0);
            if (value == null) continue;
            if ("Content-Encoding".equalsIgnoreCase(h.getKey())
                    && !"identity".equalsIgnoreCase(value.trim())) {
                return -1L;
            }
            if ("Content-Range".equalsIgnoreCase(h.getKey())) range = value.trim();
            else if ("Content-Length".equalsIgnoreCase(h.getKey())) length = value.trim();
        }
        try {
            if (!range.isEmpty()) {
                int slash = range.lastIndexOf('/');
                if (slash > 0 && slash + 1 < range.length()) {
                    String totalStr = range.substring(slash + 1).trim();
                    if (!"*".equals(totalStr)) {
                        long total = Long.parseLong(totalStr);
                        if (total > 0L) return total;
                    }
                }
            }
            if (!length.isEmpty()) {
                long bytes = Long.parseLong(length);
                if (bytes > 0L) return bytes;
            }
        } catch (RuntimeException ignored) {
        }
        return -1L;
    }

    private static long resolveLocalContentLength(Uri address) {
        if (address == null) return -1L;
        try {
            if ("file".equalsIgnoreCase(address.getScheme())) {
                String path = address.getPath();
                if (path != null && !path.isEmpty()) {
                    java.io.File f = new java.io.File(path);
                    if (f.isFile() && f.length() > 0L) return f.length();
                }
            }
        } catch (Throwable ignored) {
        }
        return -1L;
    }

    /** Optional asynchronous live telemetry refresh hook (used by MPV off the main thread). */
    public void refreshLiveTelemetryAsync(Runnable onReady) {
        if (onReady != null) main.post(onReady);
    }

    /** Rich real-time telemetry snapshot for the Android TV playback details dashboard. */
    public org.json.JSONObject playbackTelemetry() {
        return onMain(
                () -> {
                    org.json.JSONObject info = new org.json.JSONObject();
                    info.put("engine", ijkMode ? "ijk_compat" : "exo");
                    info.put(
                            "engine_label",
                            ijkMode ? "IJK 兼容 (Media3 + FFmpeg)" : "Exo (Media3 1.10)");
                    info.put("video_decoder", videoDecoder);
                    info.put("video_decoder_software", isSoftwareVideoDecoderName(videoDecoder));
                    info.put("audio_decoder", audioDecoder);
                    info.put("output_state", videoOutputStateName());
                    info.put("first_frame_ms", firstFrameMs);
                    info.put("dv5_gl_tonemap", dv5GlToneMap || dv5GlBridge != null);
                    info.put("media_url", uri != null ? uri.toString() : "");
                    info.put("media_mime", mediaMime != null ? mediaMime : "");
                    info.put("last_error", lastError != null ? lastError : "");
                    info.put("content_length_bytes", contentLengthBytes);
                    info.put("transferred_bytes", transferredBytesTotal.get());
                    if (lastBandwidthEstimateBps > 0L) {
                        info.put("bandwidth_estimate_bps", lastBandwidthEstimateBps);
                    }
                    TvAudioEffectProcessor dsp = audioEffects;
                    if (dsp != null) {
                        info.put("audio_effect_preset", dsp.getAudioEffect());
                        info.put("audio_loudness_boost_db", dsp.getLoudnessBoostDb());
                        info.put("audio_in_app_dsp", true);
                    }
                    TvExoLoadControl lc = loadControl;
                    if (lc != null) {
                        int alloc = lc.getAllocatedBufferBytes();
                        int target = lc.getTargetBufferBytes();
                        if (alloc >= 0) info.put("buffer_allocated_bytes", alloc);
                        if (target > 0) info.put("buffer_target_bytes", target);
                        long selBps = lc.getSelectedTracksBitrateBps();
                        if (selBps > 0L) info.put("selected_tracks_bps", selBps);
                    }
                    if (released || exo == null) return info;

                    info.put("playing", exo.isPlaying());
                    info.put("speed", exo.getPlaybackParameters().speed);
                    info.put("position_ms", milliseconds(exo.getCurrentPosition()));
                    info.put("duration_ms", getDuration());
                    info.put("buffered_duration_ms", Math.max(0L, exo.getTotalBufferedDuration()));
                    info.put("buffered_percent", exo.getBufferedPercentage());
                    androidx.media3.common.TrackSelectionParameters tsp =
                            exo.getTrackSelectionParameters();
                    info.put(
                            "tunneling_enabled",
                            (tsp
                                            instanceof
                                            androidx.media3.exoplayer.trackselection
                                                    .DefaultTrackSelector.Parameters)
                                    && ((androidx.media3.exoplayer.trackselection
                                                            .DefaultTrackSelector.Parameters)
                                                    tsp)
                                            .tunnelingEnabled);

                    androidx.media3.common.Format vf = exo.getVideoFormat();
                    androidx.media3.common.Format srcVf = selectedSourceVideoFormat;
                    androidx.media3.common.Format metaVf =
                            (dv5GlToneMap && srcVf != null) ? srcVf : (vf != null ? vf : srcVf);
                    androidx.media3.common.VideoSize vs = exo.getVideoSize();
                    int w =
                            vf != null && vf.width > 0
                                    ? vf.width
                                    : (metaVf != null && metaVf.width > 0
                                            ? metaVf.width
                                            : vs.width);
                    int h =
                            vf != null && vf.height > 0
                                    ? vf.height
                                    : (metaVf != null && metaVf.height > 0
                                            ? metaVf.height
                                            : vs.height);
                    info.put("width", Math.max(0, w));
                    info.put("height", Math.max(0, h));
                    if (vs.width > 0 && vs.height > 0) {
                        info.put("display_width", Math.round(vs.width * vs.pixelWidthHeightRatio));
                        info.put("display_height", vs.height);
                        info.put("pixel_ratio", vs.pixelWidthHeightRatio);
                    }
                    if (metaVf != null) {
                        if (metaVf.sampleMimeType != null) {
                            info.put("video_mime", metaVf.sampleMimeType);
                        }
                        if (metaVf.codecs != null && !metaVf.codecs.isEmpty()) {
                            info.put("video_codecs", metaVf.codecs);
                        } else if (srcVf != null
                                && srcVf.codecs != null
                                && !srcVf.codecs.isEmpty()) {
                            info.put("video_codecs", srcVf.codecs);
                        }
                        if (metaVf.containerMimeType != null
                                && !metaVf.containerMimeType.isEmpty()) {
                            info.put("container_mime", metaVf.containerMimeType);
                        }
                        float fps =
                                vf != null && vf.frameRate > 0f ? vf.frameRate : metaVf.frameRate;
                        if (fps > 0f) info.put("frame_rate", fps);
                        int vBitrate =
                                metaVf.bitrate > 0
                                        ? metaVf.bitrate
                                        : (metaVf.averageBitrate > 0
                                                ? metaVf.averageBitrate
                                                : metaVf.peakBitrate);
                        if (vBitrate <= 0 && srcVf != null) {
                            vBitrate =
                                    srcVf.bitrate > 0
                                            ? srcVf.bitrate
                                            : (srcVf.averageBitrate > 0
                                                    ? srcVf.averageBitrate
                                                    : srcVf.peakBitrate);
                        }
                        if (vBitrate > 0) info.put("video_bitrate", vBitrate);
                        int dvProf = DecoderRenderersFactory.extractDolbyVisionProfile(metaVf);
                        if (dvProf < 0 && srcVf != null) {
                            dvProf = DecoderRenderersFactory.extractDolbyVisionProfile(srcVf);
                        }
                        if (dvProf >= 0) info.put("dv_profile", dvProf);
                        int dvCompat =
                                DecoderRenderersFactory.extractDolbyVisionCompatibilityId(
                                        srcVf != null ? srcVf : metaVf);
                        if (dvCompat >= 0) info.put("dv_compat_id", dvCompat);

                        androidx.media3.common.ColorInfo ci =
                                metaVf.colorInfo != null
                                        ? metaVf.colorInfo
                                        : (srcVf != null ? srcVf.colorInfo : null);
                        if (ci != null) {
                            info.put("color_space", ci.colorSpace);
                            info.put("color_transfer", ci.colorTransfer);
                            info.put("color_range", ci.colorRange);
                            info.put("luma_bitdepth", ci.lumaBitdepth);
                            info.put("chroma_bitdepth", ci.chromaBitdepth);
                            info.put("hdr", androidx.media3.common.ColorInfo.isTransferHdr(ci));
                            info.put(
                                    "has_hdr_static_info",
                                    ci.hdrStaticInfo != null && ci.hdrStaticInfo.length > 0);
                        }
                    }

                    androidx.media3.common.Format af = exo.getAudioFormat();
                    if (af != null) {
                        if (af.sampleMimeType != null) info.put("audio_mime", af.sampleMimeType);
                        if (af.codecs != null && !af.codecs.isEmpty()) {
                            info.put("audio_codecs", af.codecs);
                        }
                        if (af.channelCount > 0) info.put("audio_channels", af.channelCount);
                        if (af.sampleRate > 0) info.put("audio_sample_rate", af.sampleRate);
                        int aBitrate =
                                af.bitrate > 0
                                        ? af.bitrate
                                        : (af.averageBitrate > 0
                                                ? af.averageBitrate
                                                : af.peakBitrate);
                        if (aBitrate > 0) info.put("audio_bitrate", aBitrate);
                        if (af.pcmEncoding != androidx.media3.common.Format.NO_VALUE) {
                            info.put("audio_pcm_encoding", af.pcmEncoding);
                        }
                        if (af.language != null && !af.language.isEmpty()) {
                            info.put("audio_language", af.language);
                        }
                        if (af.label != null && !af.label.isEmpty()) {
                            info.put("audio_label", af.label);
                        }
                    }

                    androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig atCfg =
                            activeAudioTrackConfig;
                    if (atCfg != null) {
                        info.put("audio_track_encoding", atCfg.encoding);
                        info.put("audio_track_sample_rate", atCfg.sampleRate);
                        int maskBits = atCfg.channelConfig & ~0x03;
                        int outCh = maskBits != 0 ? Integer.bitCount(maskBits) : 0;
                        if (outCh > 0) info.put("audio_track_channels", outCh);
                        info.put("audio_track_tunneling", atCfg.tunneling);
                        info.put("audio_track_offload", atCfg.offload);
                        if (atCfg.bufferSize > 0) {
                            info.put("audio_track_buffer_bytes", atCfg.bufferSize);
                        }
                    }

                    androidx.media3.exoplayer.DecoderCounters vc = exo.getVideoDecoderCounters();
                    if (vc != null) {
                        vc.ensureUpdated();
                        info.put("video_rendered", vc.renderedOutputBufferCount);
                        info.put("video_dropped", vc.droppedBufferCount);
                        info.put("video_dropped_input", vc.droppedInputBufferCount);
                        info.put("video_dropped_to_keyframe", vc.droppedToKeyframeCount);
                        info.put(
                                "video_max_consecutive_dropped",
                                vc.maxConsecutiveDroppedBufferCount);
                        double offsetMs = recentVideoProcessingOffsetMs;
                        if (Double.isNaN(offsetMs) && vc.videoFrameProcessingOffsetCount > 0) {
                            offsetMs =
                                    (vc.totalVideoFrameProcessingOffsetUs
                                                    / (double) vc.videoFrameProcessingOffsetCount)
                                            / 1000.0;
                        }
                        if (!Double.isNaN(offsetMs) && !Double.isInfinite(offsetMs)) {
                            info.put("video_processing_offset_ms", offsetMs);
                        }
                    }
                    androidx.media3.exoplayer.DecoderCounters ac = exo.getAudioDecoderCounters();
                    if (ac != null) {
                        ac.ensureUpdated();
                        info.put("audio_rendered", ac.renderedOutputBufferCount);
                    }
                    return info;
                });
    }

    public String playbackInfo() {
        org.json.JSONObject d = decoderDiagnostics();
        return (ijkMode ? "IJK 兼容模式 (Media3 + FFmpeg)\n视频：" : "Exo (Media3)\n视频：")
                + d.optString("video_mime", "尚未识别")
                + " · "
                + d.optString("video_decoder", "尚未启动")
                + "\n音频："
                + d.optString("audio_mime", "尚未识别")
                + " · "
                + d.optString("audio_decoder", "尚未启动")
                + "\n"
                + d.optInt("width")
                + " × "
                + d.optInt("height")
                + (getLastError().isEmpty() ? "" : "\n" + getLastError());
    }

    public int getAudioSessionId() {
        return onMain(() -> released || exo == null ? 0 : exo.getAudioSessionId());
    }

    public boolean supportsInAppAudioEffects() {
        return exo != null && audioEffects != null && !released;
    }

    public void applyInAppAudioEffect(int preset) {
        TvAudioEffectProcessor dsp = audioEffects;
        if (dsp != null) dsp.setAudioEffect(preset);
    }

    public void applyInAppLoudnessBoost(int boostDb) {
        TvAudioEffectProcessor dsp = audioEffects;
        if (dsp != null) dsp.setLoudnessBoostDb(boostDb);
    }

    /** Identifies a new prepare even when the player, film and episode are reused. */
    public long getRouteSessionId() {
        return prepareStarted;
    }

    public long getFirstFrameMs() {
        return firstFrameMs;
    }

    static boolean isSystemPlayerUnsupportedContainer(
            String url, String episodeName, String declaredMime) {
        String mime = declaredMime == null ? "" : declaredMime.trim().toLowerCase(Locale.ROOT);
        if ("application/x-iso9660-image".equals(mime)
                || mime.contains("iso9660")
                || mime.contains("bdmv")) {
            return true;
        }
        String path = url == null ? "" : url.trim().toLowerCase(Locale.ROOT);
        int q = path.indexOf('?');
        if (q >= 0) path = path.substring(0, q);
        int h = path.indexOf('#');
        if (h >= 0) path = path.substring(0, h);
        String epLower = episodeName == null ? "" : episodeName.trim().toLowerCase(Locale.ROOT);
        return path.endsWith(".iso")
                || path.endsWith(".bdmv")
                || path.endsWith(".m2ts")
                || path.endsWith(".mpls")
                || path.contains("/bdmv/")
                || path.endsWith("/index.bdmv")
                || epLower.endsWith(".iso")
                || epLower.endsWith(".m2ts")
                || epLower.contains("index.bdmv");
    }

    public void setCuesListener(CueListener listener) {
        onMain(
                () -> {
                    cueListener = listener;
                    return null;
                });
    }

    private String resolveLocalClearKeyJson() {
        org.json.JSONObject drm = options == null ? null : options.optJSONObject("drm");
        if (drm != null) {
            String explicit = drm.optString("clearKeyJson", "").trim();
            if (!explicit.isEmpty()) return explicit;
        }
        String scheme =
                drm == null
                        ? (options == null ? "" : options.optString("drmScheme"))
                        : drm.optString("scheme", drm.optString("type"));
        if (!LiveQualityPolicy.isClearKeyScheme(scheme)) return null;
        String rawLicense =
                drm == null
                        ? (options == null ? "" : options.optString("drmLicenseUrl"))
                        : drm.optString(
                                "licenseUrl",
                                drm.optString("licenseUri", drm.optString("licenseKey")));
        return LiveQualityPolicy.normalizeClearKeyJwkJson(rawLicense);
    }

    private androidx.media3.exoplayer.source.MediaSource playbackSource(Uri address)
            throws Exception {
        String localClearKeyJson = resolveLocalClearKeyJson();
        if (localClearKeyJson != null && !localClearKeyJson.isEmpty()) {
            androidx.media3.exoplayer.drm.LocalMediaDrmCallback callback =
                    new androidx.media3.exoplayer.drm.LocalMediaDrmCallback(
                            localClearKeyJson.getBytes("UTF-8"));
            final androidx.media3.exoplayer.drm.DefaultDrmSessionManager drmManager =
                    new androidx.media3.exoplayer.drm.DefaultDrmSessionManager.Builder()
                            .setUuidAndExoMediaDrmProvider(
                                    C.CLEARKEY_UUID,
                                    androidx.media3.exoplayer.drm.FrameworkMediaDrm
                                            .DEFAULT_PROVIDER)
                            .setMultiSession(false)
                            .build(callback);
            mediaSourceFactory.setDrmSessionManagerProvider(unused -> drmManager);
        }
        MediaItem item = mediaItem(address, localClearKeyJson != null);
        loadControl.localFile =
                "file".equalsIgnoreCase(address.getScheme())
                        || (address.getScheme() == null && address.toString().startsWith("/"));
        loadControl.progressiveVod =
                !ijkMode
                        && !options.optBoolean("live", false)
                        && Util.inferContentTypeForUriAndMimeType(
                                        address, item.localConfiguration.mimeType)
                                == C.CONTENT_TYPE_OTHER;
        // Reduce loader handoffs while the playback thread configures a codec for a direct movie.
        boolean directMovie =
                directMovieFactory != null
                        && loadControl.progressiveVod
                        && item.localConfiguration.drmConfiguration == null
                        && localClearKeyJson == null
                        && item.localConfiguration.subtitleConfigurations.isEmpty();
        androidx.media3.exoplayer.source.MediaSource video =
                directMovie
                        ? directMovieFactory.createMediaSource(item)
                        : televisionSubtitles
                                ? androidx.media3.exoplayer.source.TvSubtitleSource.create(
                                        mediaSourceFactory, subtitleDataSourceFactory, item)
                                : mediaSourceFactory.createMediaSource(item);
        org.json.JSONObject extra = options.optJSONObject("extra");
        String audio = extra == null ? "" : extra.optString("audio");
        if (!Cms.isHttp(audio)) return video;
        return new androidx.media3.exoplayer.source.MergingMediaSource(
                true, video, mediaSourceFactory.createMediaSource(MediaItem.fromUri(audio)));
    }

    private MediaItem mediaItem(Uri address, boolean usingLocalClearKey) throws Exception {
        MediaItem.Builder item = new MediaItem.Builder().setUri(address);
        if (mediaMime != null
                && (explicitMediaMime
                        || MimeTypes.APPLICATION_M3U8.equalsIgnoreCase(mediaMime)
                        || MimeTypes.APPLICATION_MPD.equalsIgnoreCase(mediaMime)
                        || MimeTypes.APPLICATION_SS.equalsIgnoreCase(mediaMime))) {
            item.setMimeType(mediaMime);
        }
        if (options.optBoolean("live", false)) {
            item.setLiveConfiguration(
                    new MediaItem.LiveConfiguration.Builder()
                            .setTargetOffsetMs(8000)
                            .setMinPlaybackSpeed(0.97f)
                            .setMaxPlaybackSpeed(1.0f)
                            .build());
        }
        java.util.List<MediaItem.SubtitleConfiguration> tracks = new java.util.ArrayList<>();
        org.json.JSONArray subtitles = options.optJSONArray("subtitles");
        if (subtitles != null)
            for (int i = 0; i < subtitles.length(); i++) {
                org.json.JSONObject sub = subtitles.optJSONObject(i);
                if (sub == null || sub.optString("url").isEmpty()) continue;
                tracks.add(
                        new MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub.optString("url")))
                                .setMimeType(
                                        MediaOptions.subtitleMime(
                                                sub.optString("url"), sub.optString("mimeType")))
                                .setLabel(sub.optString("name", "外挂字幕"))
                                .setLanguage(sub.optString("language", "zh"))
                                .setSelectionFlags(i == 0 ? C.SELECTION_FLAG_DEFAULT : 0)
                                .build());
            }
        item.setSubtitleConfigurations(tracks);
        if (!usingLocalClearKey) {
            org.json.JSONObject drm = options.optJSONObject("drm");
            String scheme =
                    drm == null
                            ? options.optString("drmScheme")
                            : drm.optString("scheme", drm.optString("type"));
            String license =
                    drm == null
                            ? options.optString("drmLicenseUrl")
                            : drm.optString("licenseUrl", drm.optString("licenseUri"));
            if (!scheme.isEmpty()) {
                java.util.UUID uuid = Util.getDrmUuid(scheme);
                if (uuid == null || !Cms.isHttp(license))
                    throw new IllegalArgumentException("来源缺少有效DRM许可配置");
                java.util.Map<String, String> licenseHeaders = new LinkedHashMap<>();
                if (drm != null && drm.optJSONObject("headers") != null)
                    MediaOptions.headers(licenseHeaders, drm.optJSONObject("headers"));
                item.setDrmConfiguration(
                        new MediaItem.DrmConfiguration.Builder(uuid)
                                .setLicenseUri(license)
                                .setLicenseRequestHeaders(licenseHeaders)
                                .build());
            }
        }
        return item.build();
    }

    public void addExternalSubtitle(Uri subtitle, String name, String mime) {
        onMain(
                () -> {
                    check();
                    if (mediaSourceFactory == null) throw new IllegalStateException("请等待视频开始播放");
                    org.json.JSONArray tracks = options.optJSONArray("subtitles");
                    if (tracks == null) {
                        tracks = new org.json.JSONArray();
                        options.put("subtitles", tracks);
                    }
                    tracks.put(
                            new org.json.JSONObject()
                                    .put("url", subtitle.toString())
                                    .put("name", name)
                                    .put("mimeType", mime));
                    long position = exo.getCurrentPosition();
                    boolean play = exo.getPlayWhenReady();
                    exo.setMediaSource(playbackSource(uri), position);
                    exo.prepare();
                    exo.setPlayWhenReady(play);
                    return null;
                });
    }

    public void setSubtitleListener(SubtitleListener listener) {
        onMain(
                () -> {
                    subtitleListener = listener;
                    return null;
                });
    }

    public void setSpeed(float speed) {
        final float clamped = Math.max(0.25f, Math.min(4.0f, speed));
        onMain(
                () -> {
                    check();
                    if (Math.abs(clamped - 1.0f) > 0.01f) {
                        androidx.media3.common.TrackSelectionParameters curParams =
                                exo.getTrackSelectionParameters();
                        if (curParams
                                        instanceof
                                        androidx.media3.exoplayer.trackselection
                                                .DefaultTrackSelector.Parameters
                                && ((androidx.media3.exoplayer.trackselection.DefaultTrackSelector
                                                        .Parameters)
                                                curParams)
                                        .tunnelingEnabled) {
                            exo.setTrackSelectionParameters(
                                    ((androidx.media3.exoplayer.trackselection.DefaultTrackSelector
                                                            .Parameters)
                                                    curParams)
                                            .buildUpon()
                                            .setTunnelingEnabled(false)
                                            .build());
                        }
                    }
                    exo.setPlaybackSpeed(clamped);
                    return null;
                });
    }

    public float getSpeed() {
        return onMain(() -> released || exo == null ? 1.0f : exo.getPlaybackParameters().speed);
    }

    public void setRepeatOne(boolean repeat) {
        onMain(
                () -> {
                    check();
                    exo.setRepeatMode(repeat ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF);
                    return null;
                });
    }

    private static String readableLanguage(String lang) {
        if (lang == null) return "";
        String l = lang.trim().toLowerCase(Locale.ROOT);
        if (l.isEmpty() || "und".equals(l) || "unknown".equals(l)) return "";
        if (l.equals("zh-hans") || l.equals("zh-cn") || l.equals("zh_cn") || l.equals("chs")) {
            return "简体中文";
        }
        if (l.equals("zh-hant")
                || l.equals("zh-tw")
                || l.equals("zh_tw")
                || l.equals("zh-hk")
                || l.equals("cht")) {
            return "繁体中文";
        }
        if (l.equals("yue") || l.startsWith("yue-")) return "粤语";
        if (l.equals("zh")
                || l.startsWith("zh-")
                || l.equals("zho")
                || l.equals("chi")
                || l.equals("cmn")) {
            return "中文";
        }
        if (l.equals("en") || l.startsWith("en-") || l.equals("eng")) return "英语";
        if (l.equals("ja") || l.startsWith("ja-") || l.equals("jpn")) return "日语";
        if (l.equals("ko") || l.startsWith("ko-") || l.equals("kor")) return "韩语";
        if (l.equals("fr") || l.equals("fre") || l.equals("fra")) return "法语";
        if (l.equals("de") || l.equals("ger") || l.equals("deu")) return "德语";
        if (l.equals("es") || l.equals("spa")) return "西班牙语";
        if (l.equals("ru") || l.equals("rus")) return "俄语";
        if (l.equals("th") || l.equals("tha")) return "泰语";
        if (l.equals("vi") || l.equals("vie")) return "越南语";
        return lang.trim();
    }

    public java.util.List<String> trackLabels(int type) {
        return onMain(
                () -> {
                    java.util.List<String> out = new java.util.ArrayList<>();
                    if (released || exo == null) return out;
                    for (androidx.media3.common.Tracks.Group group :
                            exo.getCurrentTracks().getGroups())
                        if (group.getType() == type)
                            for (int i = 0; i < group.length; i++)
                                if (group.isTrackSupported(i)) {
                                    androidx.media3.common.Format f = group.getTrackFormat(i);
                                    String rawLbl = f.label == null ? "" : f.label.trim();
                                    String langName = readableLanguage(f.language);
                                    String label;
                                    if (!rawLbl.isEmpty() && !langName.isEmpty()) {
                                        String rawBucket =
                                                SubtitlePreferenceStore.detectLangBucket(rawLbl);
                                        String langBucket =
                                                SubtitlePreferenceStore.detectLangBucket(langName);
                                        if (!rawBucket.isEmpty() && rawBucket.equals(langBucket)) {
                                            label = rawLbl;
                                        } else {
                                            label = rawLbl + " · " + langName;
                                        }
                                    } else if (!rawLbl.isEmpty()) {
                                        label = rawLbl;
                                    } else if (!langName.isEmpty()) {
                                        label = langName;
                                    } else {
                                        label = "轨道 " + (out.size() + 1);
                                    }
                                    if (type == C.TRACK_TYPE_AUDIO) {
                                        String codec = shortAudioCodec(f.sampleMimeType);
                                        if (!codec.isEmpty() && !label.contains(codec)) {
                                            label += " · " + codec;
                                        }
                                        if (f.channelCount > 0) {
                                            label += " · " + f.channelCount + " 声道";
                                        }
                                    } else if (f.channelCount > 0) {
                                        label += " · " + f.channelCount + " 声道";
                                    }
                                    out.add((group.isTrackSelected(i) ? "✓ " : "") + label);
                                }
                    return out;
                });
    }

    public void selectTrack(int type, int index) {
        onMain(
                () -> {
                    check();
                    androidx.media3.common.TrackSelectionParameters.Builder p =
                            exo.getTrackSelectionParameters()
                                    .buildUpon()
                                    .clearOverridesOfType(type)
                                    .setTrackTypeDisabled(type, index == -2);
                    if (index >= 0) {
                        int count = 0;
                        for (androidx.media3.common.Tracks.Group group :
                                exo.getCurrentTracks().getGroups())
                            if (group.getType() == type)
                                for (int i = 0; i < group.length; i++)
                                    if (group.isTrackSupported(i) && count++ == index)
                                        p.addOverride(
                                                new androidx.media3.common.TrackSelectionOverride(
                                                        group.getMediaTrackGroup(), i));
                    }
                    exo.setTrackSelectionParameters(p.build());
                    return null;
                });
    }

    public void release() {
        RequestScope activeScope = probeScope;
        if (activeScope != null) activeScope.cancel();
        onMain(
                () -> {
                    if (!released) {
                        markBaseReleased();
                        main.removeCallbacks(checkDecoderStartup);
                        preparation++;
                        RequestScope current = probeScope;
                        if (current != null) current.cancel();
                        if (hlsPlayback != null) {
                            hlsPlayback.close();
                            hlsPlayback = null;
                        }
                        ExoPlayer retiring = exo;
                        exo = null;
                        try {
                            if (retiring != null) retiring.release();
                        } finally {
                            outstandingAudioTracks = 0;
                            activeAudioTrackConfig = null;
                            releaseDv5GlBridge();
                            currentSurface = null;
                            firstFrameRenderedOnCurrentSurface = false;
                            probeScope = null;
                        }
                    }
                    return null;
                },
                false); // A worker deadline must not revoke the only queued release.
    }

    private static int milliseconds(long value) {
        return value == C.TIME_UNSET || value < 0 ? 0 : (int) Math.min(Integer.MAX_VALUE, value);
    }

    private void check() {
        if (released || exo == null) throw new IllegalStateException("Player released");
    }

    private <T> T onMain(Callable<T> work) {
        return onMain(work, true);
    }

    private <T> T onMain(Callable<T> work, boolean cancelOnTimeout) {
        if (Looper.myLooper() == Looper.getMainLooper())
            try {
                return work.call();
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        FutureTask<T> task = new FutureTask<>(work);
        if (!main.post(task)) throw new IllegalStateException("Main looper unavailable");
        try {
            return task.get(15, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Player call interrupted", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException) throw (RuntimeException) cause;
            throw new IllegalStateException(cause);
        } catch (java.util.concurrent.TimeoutException e) {
            if (cancelOnTimeout) task.cancel(false);
            throw new IllegalStateException("Player UI thread timed out", e);
        }
    }

    static final class LoadControlProfile {
        final int minBufferMs;
        final int maxBufferMs;
        final int startBufferMs;
        final int rebufferMs;
        final int targetBufferBytes;
        final boolean prioritizeTimeOverSize;

        LoadControlProfile(
                int minBufferMs,
                int maxBufferMs,
                int startBufferMs,
                int rebufferMs,
                int targetBufferBytes,
                boolean prioritizeTimeOverSize) {
            this.minBufferMs = minBufferMs;
            this.maxBufferMs = maxBufferMs;
            this.startBufferMs = startBufferMs;
            this.rebufferMs = rebufferMs;
            this.targetBufferBytes = targetBufferBytes;
            this.prioritizeTimeOverSize = prioritizeTimeOverSize;
        }
    }

    /**
     * Scales Media3 buffer ceilings to device heap limits so 1GB-RAM Android 6.0.1 TVs (e.g., MiTV
     * OS 1.3.130 with 96–128MB heap) and 2GB TV boxes streaming multi-GB 4K MKVs never OOM from
     * unbounded time-prioritized allocations.
     */
    static LoadControlProfile resolveLoadControlProfile(
            int memoryClassMb, boolean lowRamDevice, int userBufferSeconds, boolean ijkMode) {
        int userBufferMs = Math.max(15, Math.min(50, userBufferSeconds)) * 1000;
        int startBufferMs = ijkMode ? 250 : 300;
        int rebufferMs = ijkMode ? 800 : 1000;
        if (lowRamDevice || (memoryClassMb > 0 && memoryClassMb <= 128)) {
            int maxBuf = Math.max(10000, Math.min(userBufferMs, 16000));
            return new LoadControlProfile(
                    6000, maxBuf, startBufferMs, rebufferMs, 16 * 1024 * 1024, false);
        }
        if (memoryClassMb > 0 && memoryClassMb <= 192) {
            int maxBuf = Math.max(12000, Math.min(userBufferMs, 20000));
            return new LoadControlProfile(
                    Math.min(8000, maxBuf),
                    maxBuf,
                    startBufferMs,
                    rebufferMs,
                    24 * 1024 * 1024,
                    false);
        }
        if (memoryClassMb > 0 && memoryClassMb <= 256) {
            int maxBuf = Math.max(15000, Math.min(userBufferMs, 30000));
            return new LoadControlProfile(
                    Math.min(10000, maxBuf),
                    maxBuf,
                    startBufferMs,
                    rebufferMs,
                    32 * 1024 * 1024,
                    false);
        }
        int minBuf = Math.min(12000, userBufferMs);
        int maxBuf = Math.max(20000, userBufferMs);
        return new LoadControlProfile(
                minBuf, maxBuf, startBufferMs, rebufferMs, 64 * 1024 * 1024, false);
    }

    /**
     * Detects premature progressive EOF (e.g., upstream HTTP connection reset on an online MKV)
     * well before the real end of the title so the player can seamlessly reconnect at the current
     * timestamp instead of prematurely ending playback.
     */
    static boolean isPrematureProgressiveEnd(boolean live, int positionMs, int durationMs) {
        return !live
                && durationMs >= 60_000
                && positionMs >= 5_000
                && positionMs < durationMs - 15_000;
    }

    /** API-23-safe startup indicator read from ExoPlayer loader threads. */
    interface StartupState {
        boolean isPlaybackStarted();
    }

    static boolean isSocketTimeout(Throwable error) {
        Throwable cur = error;
        for (int depth = 0; cur != null && depth < 5; depth++) {
            if (cur instanceof java.net.SocketTimeoutException) return true;
            cur = cur.getCause();
        }
        return false;
    }

    static final class ResilientLoadErrorPolicy
            extends androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy {
        private final boolean live;
        private final StartupState startupState;
        private volatile java.lang.ref.WeakReference<java.io.IOException> lastSegmentError;

        boolean failedSegment(Throwable error) {
            java.lang.ref.WeakReference<java.io.IOException> ref = lastSegmentError;
            return error != null && ref != null && ref.get() == error;
        }

        // Match this exact failed HLS media chunk. A key, manifest, subtitle
        // or initialization range may fail on the same host as the video.
        static boolean mediaChunk(int type, int track) {
            return type == C.DATA_TYPE_MEDIA
                    && (track == C.TRACK_TYPE_DEFAULT
                            || track == C.TRACK_TYPE_VIDEO
                            || track == C.TRACK_TYPE_AUDIO);
        }

        private static boolean sameMediaRequest(LoadErrorInfo info) {
            if (info.mediaLoadData == null
                    || info.loadEventInfo == null
                    || !mediaChunk(info.mediaLoadData.dataType, info.mediaLoadData.trackType))
                return false;
            androidx.media3.datasource.DataSpec load = info.loadEventInfo.dataSpec;
            androidx.media3.datasource.DataSpec failed =
                    ((androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)
                                    info.exception)
                            .dataSpec;
            return load != null
                    && failed != null
                    && load.uri.equals(failed.uri)
                    && load.position == failed.position
                    && load.length == failed.length
                    && !ProxyAddress.isInProcessMediaProxy(failed.uri.toString());
        }

        ResilientLoadErrorPolicy(boolean live) {
            this(live, null);
        }

        ResilientLoadErrorPolicy(boolean live, StartupState startupState) {
            super(live ? 4 : 6);
            this.live = live;
            this.startupState = startupState;
        }

        private boolean isStarted() {
            return startupState == null || startupState.isPlaybackStarted();
        }

        @Override
        public int getMinimumLoadableRetryCount(int dataType) {
            if (!isStarted()) {
                return 1;
            }
            return live ? 4 : 6;
        }

        @Override
        public long getRetryDelayMsFor(LoadErrorInfo loadErrorInfo) {
            if (loadErrorInfo == null || loadErrorInfo.exception == null) {
                return C.TIME_UNSET;
            }
            java.io.IOException ex = loadErrorInfo.exception;
            if (ex instanceof androidx.media3.common.ParserException
                    || ex instanceof java.io.FileNotFoundException) {
                return C.TIME_UNSET;
            }
            if (ex
                    instanceof
                    androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
                int code =
                        ((androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)
                                        ex)
                                .responseCode;
                if (code == 400 || code == 401 || code == 403 || code == 404 || code == 410) {
                    if (!live && (code == 403 || code == 404) && sameMediaRequest(loadErrorInfo)) {
                        lastSegmentError = new java.lang.ref.WeakReference<>(ex);
                    }
                    return C.TIME_UNSET;
                }
            }
            if (!isStarted()) {
                if (isSocketTimeout(ex) || loadErrorInfo.errorCount > 1) {
                    return C.TIME_UNSET;
                }
                return 400L;
            }
            if (loadErrorInfo.errorCount > super.getMinimumLoadableRetryCount(C.DATA_TYPE_MEDIA)) {
                return C.TIME_UNSET;
            }
            long cap = live ? 2500L : 4000L;
            return Math.min(cap, 500L * Math.max(1, loadErrorInfo.errorCount));
        }
    }

    /**
     * Transparently chains loopback 206 byte-range chunks for {@link LocalProxy}.
     *
     * <p>Media3's {@code DefaultHttpDataSource} computes stream length from {@code (b - a + 1)}
     * rather than {@code /total}, which would otherwise truncate multi-GB MKV/MP4 files at the
     * first chunk. This wrapper exposes {@code total - position} to the extractor, chains
     * subsequent chunks on demand, retries transient chunk drops/truncations from exact byte
     * offsets, and closes each chunk cleanly in sub-millisecond time when {@code MatroskaExtractor}
     * seeks to end-of-file {@code Cues}.
     */
    static final class ChunkedProxyDataSource implements androidx.media3.datasource.DataSource {
        static final String HEADER_CHUNKED_CLIENT = "X-Movie-Chunked-Client";
        static final int MAX_CHUNK_RETRIES = 3;
        private static final long[] CHUNK_RETRY_BACKOFF_MS = {250L, 600L, 1200L};

        static final class Factory implements androidx.media3.datasource.DataSource.Factory {
            private final androidx.media3.datasource.DataSource.Factory innerFactory;
            private final StartupState startupState;

            Factory(androidx.media3.datasource.DataSource.Factory innerFactory) {
                this(innerFactory, null);
            }

            Factory(
                    androidx.media3.datasource.DataSource.Factory innerFactory,
                    StartupState startupState) {
                this.innerFactory = innerFactory;
                this.startupState = startupState;
            }

            @Override
            public androidx.media3.datasource.DataSource createDataSource() {
                return new ChunkedProxyDataSource(innerFactory, startupState);
            }
        }

        private final androidx.media3.datasource.DataSource.Factory innerFactory;
        private final androidx.media3.datasource.DataSource inner;
        private final java.util.List<androidx.media3.datasource.TransferListener> listeners =
                new java.util.ArrayList<>();
        private QuarkRangeReadAhead readAhead;
        private java.io.ByteArrayInputStream bufferedSlice;
        private final StartupState startupState;
        private androidx.media3.datasource.DataSpec baseSpec;
        private Uri lastUri;
        private Map<String, java.util.List<String>> lastHeaders = Collections.emptyMap();
        private boolean innerOpen;
        private boolean chunkMode;
        private long totalLength = C.LENGTH_UNSET;
        private long currentPos;
        private long chunkRemaining;
        private int consecutiveReadRecoveries;

        ChunkedProxyDataSource(
                androidx.media3.datasource.DataSource.Factory innerFactory,
                StartupState startupState) {
            this.innerFactory = innerFactory;
            this.inner = innerFactory.createDataSource();
            this.startupState = startupState;
        }

        static int resolveOpenMaxRetries(long position, boolean playbackStarted, Throwable error) {
            if (!playbackStarted && position == 0L) {
                return isSocketTimeout(error) ? 0 : 1;
            }
            return MAX_CHUNK_RETRIES;
        }

        static boolean isRetryableChunkError(Throwable error) {
            if (error == null || Thread.currentThread().isInterrupted()) return false;
            if (isSocketTimeout(error)) return true;
            if (error instanceof java.io.InterruptedIOException) return false;
            if (error
                    instanceof
                    androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
                int code =
                        ((androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)
                                        error)
                                .responseCode;
                return code == 408 || code == 429 || (code >= 500 && code < 600);
            }
            return error instanceof java.io.IOException;
        }

        private static void sleepRetryBackoff(int attempt) throws java.io.IOException {
            int idx = Math.max(0, Math.min(CHUNK_RETRY_BACKOFF_MS.length - 1, attempt));
            try {
                Thread.sleep(CHUNK_RETRY_BACKOFF_MS[idx]);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new java.io.InterruptedIOException("Interrupted during chunk retry");
            }
        }

        @Override
        public void addTransferListener(androidx.media3.datasource.TransferListener listener) {
            if (!listeners.contains(listener)) listeners.add(listener);
            inner.addTransferListener(listener);
        }

        private long openInner(androidx.media3.datasource.DataSpec spec)
                throws java.io.IOException {
            // Media3 requires close() even on open failure: a 200 fallback can start a
            // transfer before it discovers that the requested offset cannot be skipped.
            innerOpen = true;
            return inner.open(spec);
        }

        @Override
        public long open(androidx.media3.datasource.DataSpec spec) throws java.io.IOException {
            stopReadAhead();
            closeInnerQuietly();
            baseSpec = spec;
            chunkMode = false;
            totalLength = C.LENGTH_UNSET;
            currentPos = Math.max(0L, spec.position);
            chunkRemaining = C.LENGTH_UNSET;
            consecutiveReadRecoveries = 0;
            lastUri = spec.uri;
            lastHeaders = Collections.emptyMap();

            boolean eligible =
                    spec.uri != null
                            && ProxyAddress.isLoopbackHost(spec.uri.getHost())
                            // Only file proxies chain 206 chunks. Synthetic ranges on HLS
                            // bypass the segment probe and multiply Media3's own retries.
                            && !"/seg".equals(spec.uri.getPath())
                            && !"/hls".equals(spec.uri.getPath())
                            && spec.length == C.LENGTH_UNSET;
            if (!eligible) {
                try {
                    long len = openInner(spec);
                    acceptResponse(false);
                    return len;
                } catch (java.io.IOException | RuntimeException e) {
                    closeInnerQuietly();
                    throw e;
                }
            }

            boolean started = startupState == null || startupState.isPlaybackStarted();
            java.io.IOException lastError = null;
            for (int attempt = 0; attempt <= MAX_CHUNK_RETRIES; attempt++) {
                try {
                    long innerLen = openInner(buildChunkSpec(spec, currentPos));
                    long[] cr = acceptResponse(true);
                    if (cr != null) {
                        chunkMode = true;
                        if (QuarkRangeReadAhead.applies(spec, cr)) {
                            readAhead =
                                    QuarkRangeReadAhead.forProxy(
                                            innerFactory,
                                            spec,
                                            cr,
                                            listeners,
                                            QuarkRangeReadAhead.etag(lastHeaders));
                        }
                        return totalLength != C.LENGTH_UNSET
                                ? (totalLength - currentPos)
                                : C.LENGTH_UNSET;
                    }
                    return innerLen;
                } catch (java.io.IOException e) {
                    closeInnerQuietly();
                    lastError = e;
                    int maxRetries = resolveOpenMaxRetries(currentPos, started, e);
                    if (attempt >= maxRetries || !isRetryableChunkError(e)) {
                        throw e;
                    }
                    sleepRetryBackoff(attempt);
                } catch (RuntimeException e) {
                    closeInnerQuietly();
                    throw e;
                }
            }
            throw lastError != null ? lastError : new java.io.IOException("Chunk open failed");
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws java.io.IOException {
            if (length == 0) return 0;
            if (!chunkMode) {
                if (chunkRemaining == C.LENGTH_UNSET) return inner.read(buffer, offset, length);
                if (chunkRemaining == 0) return C.RESULT_END_OF_INPUT;
                int n = inner.read(buffer, offset, (int) Math.min(length, chunkRemaining));
                if (n == C.RESULT_END_OF_INPUT) throw new java.io.EOFException("Short media range");
                chunkRemaining -= n;
                return n;
            }
            if (totalLength != C.LENGTH_UNSET && currentPos >= totalLength) {
                return C.RESULT_END_OF_INPUT;
            }
            while (true) {
                while (chunkRemaining <= 0L) {
                    if (totalLength != C.LENGTH_UNSET && currentPos >= totalLength) {
                        return C.RESULT_END_OF_INPUT;
                    }
                    if (!openNextChunk()) {
                        return C.RESULT_END_OF_INPUT;
                    }
                }
                int toRead = (int) Math.min((long) length, chunkRemaining);
                try {
                    int n =
                            bufferedSlice != null
                                    ? bufferedSlice.read(buffer, offset, toRead)
                                    : inner.read(buffer, offset, toRead);
                    if (n == C.RESULT_END_OF_INPUT) {
                        if (totalLength != C.LENGTH_UNSET && currentPos >= totalLength) {
                            return C.RESULT_END_OF_INPUT;
                        }
                        if (consecutiveReadRecoveries < MAX_CHUNK_RETRIES
                                && !Thread.currentThread().isInterrupted()) {
                            int attempt = consecutiveReadRecoveries++;
                            closeInnerQuietly();
                            chunkRemaining = 0L;
                            sleepRetryBackoff(attempt);
                            continue;
                        }
                        throw new java.io.EOFException(
                                "Chunk stream truncated at offset "
                                        + currentPos
                                        + " (missing "
                                        + chunkRemaining
                                        + " bytes)");
                    }
                    if (n > 0) {
                        consecutiveReadRecoveries = 0;
                        currentPos += n;
                        chunkRemaining -= n;
                    }
                    return n;
                } catch (java.io.IOException e) {
                    if (consecutiveReadRecoveries < MAX_CHUNK_RETRIES && isRetryableChunkError(e)) {
                        int attempt = consecutiveReadRecoveries++;
                        closeInnerQuietly();
                        chunkRemaining = 0L;
                        sleepRetryBackoff(attempt);
                        continue;
                    }
                    throw e;
                }
            }
        }

        @Override
        public Uri getUri() {
            Uri active = innerOpen ? inner.getUri() : null;
            return active != null ? active : lastUri;
        }

        @Override
        public Map<String, java.util.List<String>> getResponseHeaders() {
            return innerOpen ? inner.getResponseHeaders() : lastHeaders;
        }

        @Override
        public void close() throws java.io.IOException {
            stopReadAhead();
            chunkMode = false;
            chunkRemaining = 0L;
            consecutiveReadRecoveries = 0;
            closeInner();
        }

        private void stopReadAhead() {
            if (readAhead != null) readAhead.close();
            readAhead = null;
            bufferedSlice = null;
        }

        private long[] acceptResponse(boolean chain) throws java.io.IOException {
            if (inner.getUri() != null) lastUri = inner.getUri();
            lastHeaders = inner.getResponseHeaders();
            if (!(inner instanceof androidx.media3.datasource.HttpDataSource)
                    || ((androidx.media3.datasource.HttpDataSource) inner).getResponseCode()
                            != 206) {
                // OkHttpDataSource has already skipped to DataSpec.position on HTTP 200.
                return null;
            }
            long[] cr = LocalProxy.checkedContentRange(lastHeaders, totalLength);
            if (cr[0] > currentPos || cr[1] < currentPos || (!chain && cr[0] != currentPos)) {
                throw new java.io.IOException("Unexpected media range at offset " + currentPos);
            }
            long available = cr[1] - currentPos + 1;
            if (chain) {
                // Some file proxies round the start down to a block boundary. Only the
                // unbounded reader can safely discard the prefix and chain the remainder.
                skipInnerFully(currentPos - cr[0]);
                if (cr[2] > 0) totalLength = cr[2];
            } else if (baseSpec.length != C.LENGTH_UNSET) {
                // Do not let an early EOF complete a bounded segment. A request extending
                // past the actual file end may legitimately return only its final bytes.
                long expected =
                        cr[2] < 0 ? baseSpec.length : Math.min(baseSpec.length, cr[2] - currentPos);
                if (available < expected) throw new java.io.EOFException("Incomplete media range");
                available = expected;
            }
            chunkRemaining = available;
            return cr;
        }

        private boolean openNextChunk() throws java.io.IOException {
            if (readAhead != null) {
                closeInnerQuietly();
                byte[] bytes = readAhead.take(currentPos);
                if (bytes != null) {
                    bufferedSlice = new java.io.ByteArrayInputStream(bytes);
                    chunkRemaining = bytes.length;
                    return true;
                }
                stopReadAhead();
            }
            java.io.IOException lastError = null;
            for (int attempt = 0; attempt <= MAX_CHUNK_RETRIES; attempt++) {
                closeInnerQuietly();
                try {
                    long innerLen = openInner(buildChunkSpec(baseSpec, currentPos));
                    if (acceptResponse(true) != null) return true;
                    if (totalLength != C.LENGTH_UNSET) {
                        if (innerLen != C.LENGTH_UNSET && innerLen != totalLength - currentPos) {
                            throw new java.io.IOException("Media length changed during resume");
                        }
                        chunkRemaining = totalLength - currentPos;
                    } else {
                        if (innerLen == 0L) return false;
                        chunkRemaining = innerLen != C.LENGTH_UNSET ? innerLen : Long.MAX_VALUE;
                    }
                    return true;
                } catch (java.io.IOException e) {
                    closeInnerQuietly();
                    if (e
                                    instanceof
                                    androidx.media3.datasource.HttpDataSource
                                            .InvalidResponseCodeException
                            && ((androidx.media3.datasource.HttpDataSource
                                                            .InvalidResponseCodeException)
                                                    e)
                                            .responseCode
                                    == 416
                            && (totalLength == C.LENGTH_UNSET || currentPos >= totalLength)) {
                        return false;
                    }
                    lastError = e;
                    if (attempt >= MAX_CHUNK_RETRIES || !isRetryableChunkError(e)) {
                        throw e;
                    }
                    sleepRetryBackoff(attempt);
                } catch (RuntimeException e) {
                    closeInnerQuietly();
                    throw e;
                }
            }
            throw lastError != null ? lastError : new java.io.IOException("Next chunk open failed");
        }

        private void skipInnerFully(long bytesToSkip) throws java.io.IOException {
            if (bytesToSkip <= 0L) return;
            byte[] scratch = new byte[(int) Math.min(16384L, bytesToSkip)];
            long remaining = bytesToSkip;
            while (remaining > 0L) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new java.io.InterruptedIOException();
                }
                int n = inner.read(scratch, 0, (int) Math.min((long) scratch.length, remaining));
                if (n == C.RESULT_END_OF_INPUT) {
                    throw new java.io.EOFException(
                            "Unexpected EOF skipping " + bytesToSkip + " bytes");
                }
                remaining -= n;
            }
        }

        private void closeInner() throws java.io.IOException {
            if (innerOpen) {
                innerOpen = false;
                inner.close();
            }
        }

        private void closeInnerQuietly() {
            if (innerOpen) {
                innerOpen = false;
                try {
                    inner.close();
                } catch (java.io.IOException ignored) {
                }
            }
        }

        private static androidx.media3.datasource.DataSpec buildChunkSpec(
                androidx.media3.datasource.DataSpec template, long offset) {
            Map<String, String> reqHeaders = new LinkedHashMap<>(template.httpRequestHeaders);
            reqHeaders.put(HEADER_CHUNKED_CLIENT, "1");
            // OkHttpDataSource derives Range from DataSpec.position. Supplying it
            // twice makes strict origins reject otherwise valid resume requests.
            for (java.util.Iterator<String> it = reqHeaders.keySet().iterator(); it.hasNext(); ) {
                if ("Range".equalsIgnoreCase(it.next())) it.remove();
            }
            if (offset == 0L) reqHeaders.put("Range", "bytes=0-");
            return template.buildUpon()
                    .setPosition(offset)
                    .setLength(C.LENGTH_UNSET)
                    .setHttpRequestHeaders(reqHeaders)
                    .build();
        }

        static long[] parseResponseContentRange(
                Map<String, java.util.List<String>> responseHeaders) {
            if (responseHeaders == null) return null;
            for (Map.Entry<String, java.util.List<String>> e : responseHeaders.entrySet()) {
                if (e.getKey() != null
                        && "Content-Range".equalsIgnoreCase(e.getKey())
                        && e.getValue() != null
                        && !e.getValue().isEmpty()) {
                    long[] parsed = LocalProxy.parseContentRange(e.getValue().get(0));
                    if (parsed != null) {
                        if (parsed[2] < 0) parsed[2] = C.LENGTH_UNSET;
                        return parsed;
                    }
                }
            }
            return null;
        }
    }
}
