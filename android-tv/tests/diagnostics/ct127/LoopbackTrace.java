package com.cloud.movie.tv;

import static com.cloud.movie.tv.PlaybackTrace.Event.*;
import static com.cloud.movie.tv.PlaybackTrace.bit;

import android.net.Uri;
import android.os.SystemClock;
import androidx.media3.common.C;
import androidx.media3.common.ParserException;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Tracks;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.TransferListener;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig;
import androidx.media3.exoplayer.source.LoadEventInfo;
import androidx.media3.exoplayer.source.MediaLoadData;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.ExtractorsFactory;
import androidx.media3.extractor.ForwardingExtractor;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.text.SubtitleParser;
import java.io.EOFException;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** One progressive fixture preparation. Observe the inner HTTP transfers, including reopens. */
final class LoopbackTrace implements AnalyticsListener, TransferListener, ExtractorsFactory {
    final PlaybackTrace trace;
    final int p;
    final Uri fixture;
    final ExoPlayer player;
    final ExtractorsFactory factory;
    final AtomicInteger requests = new AtomicInteger();
    // For this fixture only, the synchronous progressive loader opens and reads on the same thread.
    // A foreign loader's newer response must never be attributed to this extractor.
    private final ThreadLocal<Transfer> current = new ThreadLocal<>();
    private final Throwable[] faults = new Throwable[8];
    private int faultCount;

    LoopbackTrace(PlaybackTrace trace, int p, Uri fixture, ExoPlayer player, ExtractorsFactory factory) {
        this.trace = trace;
        this.p = p;
        this.fixture = fixture;
        this.player = player;
        this.factory = factory;
        trace.add(PREPARE, p);
    }

    private static final class Transfer {
        final int id;
        final long start, end;
        long status = -1, first = -1, last = -1, total = -1, length = -1, received;

        Transfer(int id, DataSpec spec) {
            this.id = id;
            start = spec.position;
            end = spec.length == C.LENGTH_UNSET ? -1 : start + spec.length - 1;
        }

        void response(DataSource source) {
            if (source instanceof HttpDataSource) status = ((HttpDataSource) source).getResponseCode();
            Map<String, List<String>> headers = source.getResponseHeaders();
            long[] range = MoviePlayer.ChunkedProxyDataSource.parseResponseContentRange(headers);
            if (range != null) {
                first = range[0];
                last = range[1];
                total = range[2];
            }
            for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
                if (!"Content-Length".equalsIgnoreCase(entry.getKey()) || entry.getValue() == null
                        || entry.getValue().size() != 1) continue;
                try {
                    length = Math.max(-1, Long.parseLong(entry.getValue().get(0).trim()));
                } catch (NumberFormatException ignored) {
                    length = -1;
                }
            }
        }
    }

    @Override public void onTransferInitializing(DataSource source, DataSpec spec, boolean network) {
        current.remove();
        if (!network || !fixture.equals(spec.uri)) return;
        Transfer t = new Transfer(requests.incrementAndGet(), spec);
        current.set(t);
        // The chunk wrapper sets bytes=0- explicitly. OkHttpDataSource derives other ranges.
        int range = t.start == 0 && t.end == -1 ? 0 : 1;
        if (spec.httpRequestHeaders.containsKey("Range")) {
            String expected = "bytes=" + t.start + "-" + (t.end == -1 ? "" : Long.toString(t.end));
            range = expected.equals(spec.httpRequestHeaders.get("Range")) ? 2 : 3;
        }
        trace.add(REQUEST, p, t.id, t.start, t.end, range);
    }

    @Override public void onTransferStart(DataSource source, DataSpec spec, boolean network) {
        Transfer t = current.get();
        if (t == null) return;
        t.response(source);
        trace.add(RESPONSE, p, t.id, t.status, t.first, t.last, t.total, t.length);
    }

    @Override public void onBytesTransferred(DataSource source, DataSpec spec, boolean network, int count) {
        Transfer t = current.get();
        if (t != null) t.received += count;
    }

    @Override public void onTransferEnd(DataSource source, DataSpec spec, boolean network) {
        Transfer t = current.get();
        if (t != null) trace.add(END, p, t.id, t.received);
        current.remove();
    }

    static int kind(Throwable error) {
        int kind = 0;
        for (int i = 0; error != null && i < 12; i++, error = error.getCause()) {
            if (error instanceof ParserException) {
                String message = error.getMessage();
                return message != null && message.contains("Invalid NAL length") ? 1 : 2;
            }
            if (error instanceof EOFException) return 3;
            if (error instanceof IOException) kind = 4;
        }
        return kind;
    }

    private synchronized void inputFailure(ExtractorInput input, Throwable error) {
        int fault = ++faultCount;
        faults[fault % faults.length] = error;
        Transfer t = current.get();
        trace.add(INPUT, p, fault, t == null ? 0 : t.id, t == null ? -1 : t.start,
                t == null ? -1 : t.end, t == null ? -1 : t.status, t == null ? -1 : t.first,
                t == null ? -1 : t.last, t == null ? -1 : t.total, t == null ? -1 : t.length,
                t == null ? -1 : t.received, input.getPosition(), input.getPeekPosition(), kind(error));
    }

    // Only correlate by exception identity, never by "last error" or position proximity.
    synchronized int fault(Throwable error) {
        for (int i = 0; error != null && i < 12; i++, error = error.getCause()) {
            for (int n = faultCount; n > 0 && n > faultCount - faults.length; n--) {
                if (faults[n % faults.length] == error) return n;
            }
        }
        return 0;
    }

    Extractor observe(Extractor delegate) {
        return new ForwardingExtractor(delegate) {
            @Override public boolean sniff(ExtractorInput input) throws IOException {
                try {
                    return super.sniff(input);
                } catch (IOException | RuntimeException error) {
                    inputFailure(input, error);
                    throw error;
                }
            }

            @Override public int read(ExtractorInput input, PositionHolder seek) throws IOException {
                try {
                    return super.read(input, seek);
                } catch (IOException | RuntimeException error) {
                    inputFailure(input, error);
                    throw error;
                }
            }
        };
    }

    private Extractor[] observe(Extractor[] delegates) {
        for (int i = 0; i < delegates.length; i++) delegates[i] = observe(delegates[i]);
        return delegates;
    }

    @Override public Extractor[] createExtractors() {
        return observe(factory.createExtractors());
    }

    @Override public Extractor[] createExtractors(Uri uri, Map<String, List<String>> headers) {
        Extractor[] result = factory.createExtractors(uri, headers);
        return fixture.equals(uri) ? observe(result) : result;
    }

    @Override public ExtractorsFactory experimentalSetTextTrackTranscodingEnabled(boolean enabled) {
        factory.experimentalSetTextTrackTranscodingEnabled(enabled);
        return this;
    }

    @Override public ExtractorsFactory setSubtitleParserFactory(SubtitleParser.Factory parsers) {
        factory.setSubtitleParserFactory(parsers);
        return this;
    }

    @Override public ExtractorsFactory experimentalSetCodecsToParseWithinGopSampleDependencies(int codecs) {
        factory.experimentalSetCodecsToParseWithinGopSampleDependencies(codecs);
        return this;
    }

    @Override public void onLoadError(EventTime time, LoadEventInfo load, MediaLoadData data,
            IOException error, boolean canceled) {
        if (!fixture.equals(load.dataSpec.uri)) return;
        int status = error instanceof HttpDataSource.InvalidResponseCodeException
                ? ((HttpDataSource.InvalidResponseCodeException) error).responseCode : -1;
        trace.add(LOAD_ERROR, p, fault(error), load.loadTaskId, load.dataSpec.position,
                load.dataSpec.length, load.bytesLoaded, kind(error), status);
    }

    @Override public void onPlayerError(EventTime time, PlaybackException error) {
        trace.playerError(p, error, fault(error), kind(error),
                time.currentPlaybackPositionMs, time.totalBufferedDurationMs);
    }

    @Override public void onAudioUnderrun(EventTime time, int size, long duration, long sinceFeed) {
        trace.add(UNDERRUN, p, time.currentPlaybackPositionMs, time.totalBufferedDurationMs,
                size, duration, sinceFeed, SystemClock.elapsedRealtime() - time.realtimeMs);
    }

    @Override public void onAudioTrackInitialized(EventTime time, AudioTrackConfig config) {
        trace.add(AUDIO_TRACK, p, 1, config.sampleRate, config.bufferSize);
    }

    @Override public void onAudioTrackReleased(EventTime time, AudioTrackConfig config) {
        trace.add(AUDIO_TRACK, p, 0, config.sampleRate, config.bufferSize);
    }

    @Override public void onPlaybackSuppressionReasonChanged(EventTime time, int reason) {
        trace.add(SUPPRESSION, p, reason);
    }

    @Override public void onPlayerReleased(EventTime time) {
        trace.add(PLAYER_RELEASED, p);
    }

    @Override public void onTracksChanged(EventTime time, Tracks tracks) {
        trace.add(TRACKS, p, bit(tracks.containsType(C.TRACK_TYPE_AUDIO)),
                bit(tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)));
    }

    @Override public void onRenderedFirstFrame(EventTime time, Object output, long renderTimeMs) {
        trace.add(FRAME, p, time.currentPlaybackPositionMs);
    }

    @Override public void onPlaybackStateChanged(EventTime time, int state) {
        state(time, state, 0);
    }

    @Override public void onIsPlayingChanged(EventTime time, boolean playing) {
        state(time, player.getPlaybackState(), 1);
    }

    @Override public void onPlayWhenReadyChanged(EventTime time, boolean ready, int reason) {
        state(time, player.getPlaybackState(), 2);
    }

    private void state(EventTime time, int state, int event) {
        trace.add(STATE, p, event, state, bit(player.getPlayWhenReady()), bit(player.isPlaying()),
                time.currentPlaybackPositionMs, time.totalBufferedDurationMs);
    }

    void snapshot(int event) {
        trace.add(STATE, p, event, player.getPlaybackState(), bit(player.getPlayWhenReady()),
                bit(player.isPlaying()), player.getCurrentPosition(), player.getTotalBufferedDuration());
    }
}
