package com.cloud.movie.tv;

import android.net.Uri;
import android.os.SystemClock;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.ParserException;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.Tracks;
import androidx.media3.common.util.StuckPlayerException;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.ExoTimeoutException;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime;
import androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig;
import androidx.media3.exoplayer.source.LoadEventInfo;
import androidx.media3.extractor.DefaultExtractorInput;
import androidx.media3.extractor.DiscardingTrackOutput;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.ExtractorsFactory;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.TrackOutput;
import androidx.media3.extractor.mp4.Mp4Extractor;
import java.io.EOFException;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.FutureTask;

public final class PlaybackChecks {
    private static final Uri FIXTURE = Uri.parse("http://127.0.0.1:18127/do-not-log.mp4?token=synthetic");
    private static final EventTime TIME = new EventTime(0, null, 0, null, 0, null, 0, null, 4400, 85600);
    private static int checks;

    static void check(boolean valid) {
        if (!valid) throw new AssertionError("check " + (checks + 1));
        checks++;
    }

    /** The only origin is an in-memory array. Deliberately split the 206s just before the NAL. */
    static final class Origin extends BaseDataSource implements HttpDataSource {
        final byte[] bytes;
        int pos, end;
        final Map<String, List<String>> headers = new HashMap<>();
        Origin(byte[] bytes) { super(true); this.bytes = bytes; }
        @Override public Uri getUri() { return FIXTURE; }
        @Override public int getResponseCode() { return 206; }
        @Override public Map<String, List<String>> getResponseHeaders() { return headers; }
        @Override public void setRequestProperty(String name, String value) { throw new AssertionError(); }
        @Override public void clearRequestProperty(String name) { throw new AssertionError(); }
        @Override public void clearAllRequestProperties() { throw new AssertionError(); }
        @Override public long open(DataSpec spec) {
            transferInitializing(spec);
            pos = (int) spec.position;
            end = pos < bytes.length - 8 ? bytes.length - 8 : bytes.length;
            check(spec.length == C.LENGTH_UNSET);
            check(pos == 0 ? "bytes=0-".equals(spec.httpRequestHeaders.get("Range"))
                    : !spec.httpRequestHeaders.containsKey("Range"));
            headers.put("content-range", Collections.singletonList("bytes " + pos + "-" + (end-1) + "/" + bytes.length));
            headers.put("CONTENT-LENGTH", Collections.singletonList(Integer.toString(end - pos)));
            headers.put("Set-Cookie", Collections.singletonList("do-not-log"));
            transferStarted(spec);
            return end - pos;
        }
        @Override public int read(byte[] data, int offset, int count) {
            if (pos == end) return C.RESULT_END_OF_INPUT;
            count = Math.min(count, end - pos);
            System.arraycopy(bytes, pos, data, offset, count);
            pos += count;
            bytesTransferred(count);
            return count;
        }
        @Override public void close() { transferEnded(); }
    }

    private static ParserException parse(byte[] bytes, LoopbackTrace trace) throws Exception {
        DataSource data = new MoviePlayer.ChunkedProxyDataSource.Factory(() -> new Origin(bytes)).createDataSource();
        if (trace != null) data.addTransferListener(trace);
        long size = data.open(new DataSpec(FIXTURE));
        check(size == bytes.length);
        DefaultExtractorInput input = new DefaultExtractorInput(data, 0, size);
        Extractor original = new Mp4Extractor();
        Extractor parser = trace == null ? original : trace.observe(original);
        try {
            check(parser.sniff(input));
            input.resetPeekPosition();
            parser.init(new ExtractorOutput() {
                @Override public TrackOutput track(int id, int type) { return new DiscardingTrackOutput(); }
                @Override public void endTracks() {}
                @Override public void seekMap(SeekMap seekMap) {}
            });
            for (int i = 0; i < 12; i++) {
                int result = parser.read(input, new PositionHolder());
                if (result == Extractor.RESULT_END_OF_INPUT) return null;
                check(result == Extractor.RESULT_CONTINUE);
            }
            throw new AssertionError("parser did not finish");
        } catch (ParserException malformed) {
            check(input.getPosition() == size - 4);
            check(LoopbackTrace.kind(malformed) == 1);
            return malformed;
        } finally {
            data.close();
            parser.release();
        }
    }

    static void ranges(byte[] sample) throws Exception {
        PlaybackTrace trace = new PlaybackTrace();
        LoopbackTrace media = new LoopbackTrace(trace, 1, FIXTURE, null, null);
        check(parse(sample, null) == null && parse(sample, media) == null);
        String clean = trace.drain();
        check(clean.contains("END p=1 r=2 received=8") && !clean.contains("INPUT"));
        sample[sample.length - 8] = (byte) 0xff;
        check(parse(sample, null) != null);
        ParserException nal = parse(sample, media);
        check(nal != null && media.fault(nal) == 1);
        // The latest response now belongs to a different request. Never substitute it.
        check(parse(sample, media) != null);
        check(media.fault(new IOException("do-not-log", nal)) == 1);
        check(media.fault(new EOFException()) == 0);
        LoopbackTrace next = new LoopbackTrace(trace, 2, FIXTURE, null, null);
        check(next.fault(nal) == 0);
        media.onLoadError(TIME, new LoadEventInfo(9, new DataSpec(FIXTURE), FIXTURE,
                Collections.emptyMap(), 0, 0, sample.length - 4), null, nal, false);
        media.onPlayerError(TIME, new PlaybackException("do-not-log", nal,
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED));
        String output = trace.finish(4, false);
        int start = sample.length - 8;
        check(trace.failed());
        check(output.contains("REQUEST p=1 r=3 start=0 end=-1 range=2"));
        check(output.contains("REQUEST p=1 r=4 start=" + start + " end=-1 range=1"));
        check(output.contains("INPUT p=1 fault=1 r=4 start=" + start + " end=-1 status=206 first=" + start
                + " last=" + (sample.length - 1) + " total=" + sample.length + " length=8 received=4"));
        check(output.contains("pos=" + (sample.length - 4) + " peek=" + (sample.length - 4) + " kind=1"));
        check(output.contains("INPUT p=1 fault=2 r=6"));
        check(output.contains("LOAD_ERROR p=1 fault=1 task=9"));
        check(output.contains("PLAYER_ERROR p=1 fault=1 code=3001 kind=1 pos=4400 buffered=85600"));
        check(!output.contains("://"));
        check(!output.contains("127.0.") && !output.contains("do-not-log")
                && !output.contains("synthetic") && !output.contains(".mp4"));
        System.out.print(output);
    }

    static void menu() {
        PlaybackTrace trace = new PlaybackTrace();
        for (int missing = 0; missing <= 7; missing++) {
            boolean ready = trace.menu(missing != 0, missing != 1, missing != 2, missing != 3,
                    missing != 4, missing != 5, missing != 6);
            check(ready == (missing == 7));
        }
        String output = trace.drain();
        check(output.contains("MENU owner=1 showing=1 laidOut=1 focus=0 window=1 heading=1 tab=1"));
        check(output.contains("focus=1 window=0 heading=1 tab=1"));
        check(output.contains("focus=1 window=1 heading=1 tab=0"));
        check(trace.menu(true, true, true, true, true, true, true) && trace.drain().isEmpty());
        check(!trace.menu(false, true, true, true, true, true, true));
    }

    static void parallel(byte[] sample) throws Exception {
        PlaybackTrace trace = new PlaybackTrace();
        LoopbackTrace media = new LoopbackTrace(trace, 3, FIXTURE, null, null);
        DataSource primary = new MoviePlayer.ChunkedProxyDataSource.Factory(
                () -> new Origin(sample)).createDataSource();
        primary.addTransferListener(media);
        primary.open(new DataSpec(FIXTURE));
        FutureTask<ParserException> other = new FutureTask<>(() -> parse(sample, media));
        new Thread(other).start();
        check(other.get() != null);
        check(primary.read(new byte[3], 0, 3) == 3);
        primary.close();
        String output = trace.drain();
        check(output.contains("INPUT p=3 fault=1 r=3"));
        check(output.contains("END p=3 r=1 received=3"));
        media.onTransferInitializing(primary, new DataSpec(Uri.parse("file:///do-not-log")), false);
        media.onTransferStart(primary, new DataSpec(FIXTURE), true);
        media.onTransferEnd(primary, new DataSpec(FIXTURE), true);
        check(trace.drain().isEmpty());
    }

    private static ExoPlayer statePlayer(int[] state) {
        return (ExoPlayer) Proxy.newProxyInstance(PlaybackChecks.class.getClassLoader(),
                new Class<?>[]{ExoPlayer.class}, (obj, method, args) -> {
                    switch (method.getName()) {
                        case "getPlayWhenReady": return true;
                        case "isPlaying": return state[0] == Player.STATE_READY;
                        case "getPlaybackState": return state[0];
                        case "getCurrentPosition": return 4400L;
                        case "getTotalBufferedDuration": return 85600L;
                        default: throw new AssertionError(method);
                    }
                });
    }

    static void pressure() {
        PlaybackTrace trace = new PlaybackTrace();
        check(trace.beginPing());
        SystemClock.now += 19435;
        check(!trace.beginPing());
        trace.delivered();
        ExoPlayer player = statePlayer(new int[]{Player.STATE_BUFFERING});
        LoopbackTrace media = new LoopbackTrace(trace, 1, FIXTURE, player, null);
        media.onPlaybackStateChanged(TIME, 2);
        media.snapshot(3);
        for (int i = 0; i < 1000; i++) media.onAudioUnderrun(TIME, 256, 10, 75);
        check(trace.beginPing());
        SystemClock.now += 800;
        String output = trace.finish(9, false);
        check(output.contains("WAIT posted=0 delay=19435"));
        check(output.contains("QUEUE samples=1 max=19435 pending=800"));
        check(output.contains("UNDERRUN p=1 pos=4400 buffered=85600 size=256 duration=10 sinceFeed=75 age=19435"));
        check(output.contains("event=0 state=2 intent=1 playing=0 pos=4400 buffered=85600"));
        check(output.contains("event=3 state=2 intent=1 playing=0 pos=4400 buffered=85600"));
        check(output.contains("phase=preFrame starts=1 carryIn=0 sumMs=800 maxMs=800 open=0 cut=1"));
        check(output.contains("TOTAL underruns=1000 states=2 errors=0 dropped=234 stage=9 ok=0"));
        check(trace.drain().isEmpty());
    }

    private static void sampleBudget() {
        PlaybackTrace sampling = new PlaybackTrace();
        check(sampling.takeStackDelay() == -1 && sampling.beginPing());
        SystemClock.now += 2999;
        check(sampling.takeStackDelay() == -1);
        SystemClock.now++;
        check(sampling.takeStackDelay() == 3000);
        for (int i = 1; i <= 5; i++) {
            SystemClock.now += 4999;
            check(sampling.takeStackDelay() == -1);
            SystemClock.now++;
            check(sampling.takeStackDelay() == 3000 + i * 5000);
        }
        SystemClock.now += 5000;
        check(sampling.takeStackDelay() == -1);
        sampling.delivered();
        check(sampling.takeStackDelay() == -1);
    }

    static PlaybackException timeout(Throwable cause) {
        return new PlaybackException("do-not-log StuckPlayerException", cause,
                PlaybackException.ERROR_CODE_TIMEOUT);
    }

    private static void detachOrigin() {
        for (boolean control : new boolean[]{false, true}) {
            PlaybackTrace trace = new PlaybackTrace(control);
            String base = "com.cloud.movie.tv.";
            String[] types = {"PlaybackController", "PlaybackController", "PlaybackController$8",
                    "PlaybackController$8", "VideoOutput", "VideoOutput", "Other"};
            String[] methods = {"clock", "clock", "destroyed", "available", "gone", "ready", "clock"};
            int[] expected = {1, 1, 2, 3, 2, 3, 0};
            for (int i = 0; i < methods.length; i++) {
                ExoTimeoutException cause = new ExoTimeoutException(
                        ExoTimeoutException.TIMEOUT_OPERATION_DETACH_SURFACE);
                cause.setStackTrace(new StackTraceElement[]{
                        new StackTraceElement(base + types[i], methods[i], "do-not-log", 42),
                        new StackTraceElement(base + "PlaybackController$PlayerListeners",
                                i == 0 ? "onPrepared" : "other", "private-file", 9)});
                trace.playerError(i, timeout(cause), 0, 0, 0, 0);
            }
            String output = trace.finish(4, false);
            for (int i = 0; i < methods.length; i++) {
                check(output.contains("DETACH p=" + i + " origin=" + expected[i] + " preparing=" + (i == 0 ? 1 : 0)));
            }
            check(!output.contains("private-file") && !output.contains("do-not-log")
                    && !output.contains("PlaybackController"));
        }
    }

    private static void timeoutCauses() {
        PlaybackTrace trace = new PlaybackTrace();
        LoopbackTrace media = new LoopbackTrace(trace, 7, FIXTURE, null, null);
        media.onPlayerError(TIME, timeout(new StuckPlayerException(
                StuckPlayerException.STUCK_PLAYING_NO_PROGRESS, 30000)));
        media.onPlayerError(TIME, timeout(new ExoTimeoutException(
                ExoTimeoutException.TIMEOUT_OPERATION_RELEASE)));
        media.onPlayerError(TIME, timeout(new IllegalStateException("StuckPlayerException do-not-log")));
        media.onPlayerError(TIME, timeout(null));
        String output = trace.finish(4, false);
        System.out.print(output);
        check(output.contains("PLAYER_ERROR p=7 fault=0 code=1003 kind=0 pos=4400 buffered=85600"));
        check(output.contains("TIMEOUT_CAUSE p=7 type=1 depth=1 stuck=2 operation=-1"));
        check(output.contains("TIMEOUT_CAUSE p=7 type=2 depth=1 stuck=-1 operation=1"));
        check(output.contains("TIMEOUT_CAUSE p=7 type=3 depth=1 stuck=-1 operation=-1"));
        check(output.contains("TIMEOUT_CAUSE p=7 type=0 depth=0 stuck=-1 operation=-1"));
        check(!output.contains("do-not-log") && !output.contains("StuckPlayerException"));
        check(output.contains("errors=4 dropped=0 stage=4 ok=0"));
    }

    private static Tracks tracks(boolean selected) {
        TrackGroup audio = new TrackGroup(new Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_AAC).build());
        return new Tracks(Collections.singletonList(new Tracks.Group(audio, false,
                new int[]{C.FORMAT_HANDLED}, new boolean[]{selected})));
    }

    private static void control() throws IOException {
        PlaybackTrace trace = new PlaybackTrace(true);
        AnalyticsListener[] installed = new AnalyticsListener[1];
        Tracks[] current = {Tracks.EMPTY};
        ExoPlayer player = (ExoPlayer) Proxy.newProxyInstance(PlaybackChecks.class.getClassLoader(),
                new Class<?>[]{ExoPlayer.class}, (obj, method, args) -> {
                    switch (method.getName()) {
                        case "addAnalyticsListener":
                            check(installed[0] == null);
                            installed[0] = (AnalyticsListener) args[0];
                            return null;
                        case "removeAnalyticsListener":
                            check(installed[0] == args[0]);
                            installed[0] = null;
                            return null;
                        case "getCurrentTracks": return current[0];
                        default: throw new AssertionError(method);
                    }
                });
        ExtractorsFactory factory = () -> { throw new AssertionError("unexpected extractor access"); };
        ProbeMedia media = new ProbeMedia(trace, 1, player);
        // Any transfer-listener installation dereferences the deliberately missing data factory.
        check(media.attach(FIXTURE, null, factory) == factory);
        check(installed[0] == media);
        check(media.matchesTracks(false) && !media.matchesTracks(true));
        current[0] = tracks(false);
        installed[0].onTracksChanged(TIME, current[0]);
        check(!media.matchesTracks(false) && !media.matchesTracks(true));
        current[0] = tracks(true);
        installed[0].onTracksChanged(TIME, current[0]);
        check(media.matchesTracks(true) && !media.matchesTracks(false));
        media.snapshot(3);
        media.snapshot(4);
        check(trace.beginPing());
        SystemClock.now += 10000;
        check(!trace.beginPing() && trace.takeStackDelay() == -1);
        trace.delivered();
        for (int i = 0; i < 1000; i++) {
            installed[0].onTracksChanged(TIME, current[0]);
            installed[0].onPlaybackStateChanged(TIME, Player.STATE_BUFFERING);
            installed[0].onAudioUnderrun(TIME, 100, 100, 100);
            trace.add(PlaybackTrace.Event.FOCUS, 1);
        }
        check(!trace.failed());
        installed[0].onPlayerError(TIME, timeout(new IllegalArgumentException("do-not-log",
                new StuckPlayerException(StuckPlayerException.STUCK_BUFFERING_NO_PROGRESS, 600000))));
        check(trace.failed());
        installed[0].onTracksChanged(TIME, Tracks.EMPTY);
        media.detach();
        check(installed[0] == null);
        String output = trace.finish(4, false);
        System.out.print(output);
        check(output.contains("CONTROL p=1 audio=1 selected=1"));
        check(output.contains("PLAYER_ERROR p=1 fault=-1 code=1003 kind=-1 pos=4400 buffered=85600"));
        check(output.contains("TIMEOUT_CAUSE p=1 type=1 depth=2 stuck=1 operation=-1"));
        check(output.contains("QUEUE samples=1 max=10000 pending=-1"));
        check(output.contains("TOTAL underruns=-1 states=-1 errors=1 dropped=0 stage=4 ok=0"));
        check(output.contains("phase=preFrame starts=-1 carryIn=-1 sumMs=-1 maxMs=-1 open=-1 cut=-1"));
        check(output.contains("phase=postFrame starts=-1"));
        check(!output.contains("do-not-log") && !output.contains("://") && !output.contains("FOCUS")
                && !output.contains("STATE") && !output.contains("WAIT") && !output.contains("REQUEST"));

        PlaybackTrace video = new PlaybackTrace(true);
        ProbeMedia next = new ProbeMedia(video, 2, player);
        check(next.attach(FIXTURE, null, factory) == factory);
        current[0] = Tracks.EMPTY;
        check(next.matchesTracks(false));
        check(video.finish(11, true).contains("CONTROL p=2 audio=0 selected=0"));
        next.detach();
        check(new PlaybackTrace(true).finish(11, true).contains("CONTROL p=0 audio=-1 selected=-1"));

        // The default arm must still install both observers and require a real fixture transfer.
        PlaybackTrace normal = new PlaybackTrace();
        ProbeMedia detailed = new ProbeMedia(normal, 3, player);
        DefaultDataSource.Factory data = new DefaultDataSource.Factory(
                new android.content.Context(), () -> new Origin(new byte[16]));
        ExtractorsFactory wrapped = detailed.attach(FIXTURE, data, factory);
        check(wrapped != factory && wrapped == installed[0] && wrapped instanceof LoopbackTrace);
        current[0] = tracks(true);
        check(!detailed.matchesTracks(true));
        DataSource source = data.createDataSource();
        try {
            source.open(new DataSpec.Builder().setUri(FIXTURE)
                    .setHttpRequestHeaders(Collections.singletonMap("Range", "bytes=0-")).build());
            check(detailed.matchesTracks(true));
        } finally {
            source.close();
        }
        installed[0].onAudioUnderrun(TIME, 100, 100, 100);
        detailed.detach();
        String full = normal.finish(11, true);
        check(full.contains("REQUEST p=3 r=1 start=0 end=-1 range=2")
                && full.contains("RESPONSE p=3 r=1 status=206"));
        check(!full.contains("CONTROL") && full.contains("TOTAL underruns=1 states=0 errors=0"));
    }

    private static void menuBoundaries() {
        for (boolean control : new boolean[]{false, true}) {
            PlaybackTrace trace = new PlaybackTrace(control);
            for (int missing = 0; missing <= 6; missing++) {
                check(trace.beforeMenu(missing != 0, missing != 1, missing != 2,
                        missing != 3, missing != 4, missing != 5) == (missing == 6));
            }
            for (int missing = 0; missing <= 4; missing++) {
                check(trace.afterMenu(missing != 0, missing != 1, missing != 2,
                        missing != 3) == (missing == 4));
            }
            for (int i = 0; i < 300; i++) trace.afterMenu(true, true, true, true);
            String data = trace.finish(10, true);
            check(data.contains("BEFORE_MENU window=0 lineFree=1 episodeFree=1 bookmarkFree=1 player=1 controls=1"));
            check(data.contains("AFTER_MENU hidden=1 cleared=1 window=1 focus=0"));
            check(data.split("AFTER_MENU", -1).length == 6 && data.contains("dropped=0"));
        }
    }

    private static void callbackBuffering() {
        PlaybackTrace trace = new PlaybackTrace();
        PlaybackSoak soak = new PlaybackSoak(25, trace);
        int[] state = {Player.STATE_BUFFERING};
        LoopbackTrace media = new LoopbackTrace(trace, 1, FIXTURE, statePlayer(state), null);
        // Both detail budgets exhausted before the first transition. Draining never refills them.
        for (int i = 0; i < 768; i++) media.onAudioUnderrun(TIME, 256, 10, 75);
        for (int i = 0; i < 256; i++) media.onTracksChanged(TIME, Tracks.EMPTY);
        trace.drain();
        media.onPlaybackStateChanged(TIME, state[0]);
        SystemClock.now += 1845;
        media.onRenderedFirstFrame(TIME, null, 0);
        SystemClock.now += 22;
        media.onPlaybackStateChanged(TIME, state[0] = Player.STATE_READY);
        media.onIsPlayingChanged(TIME, true);
        long start = SystemClock.now;
        check(!soak.record(start, 1643, 16, 6));
        for (int i = 0; i < 1003; i++) {
            SystemClock.now += 20;
            media.onPlaybackStateChanged(TIME, state[0] = Player.STATE_BUFFERING);
            media.onIsPlayingChanged(TIME, false);
            int duration = i == 0 ? 2 : i == 1 ? 114 : i == 2 ? 0 : 3;
            SystemClock.now += duration;
            if (i == 1) {
                media.onRenderedFirstFrame(TIME, null, 0);
                media.onPlaybackStateChanged(TIME, Player.STATE_BUFFERING);
            }
            media.onPlaybackStateChanged(TIME, state[0] = Player.STATE_READY);
            media.onIsPlayingChanged(TIME, true);
        }
        SystemClock.now = start + 30000;
        check(soak.record(SystemClock.now, 26643, 200, 80));
        check(soak.report().equals("CT135 SAMPLE n=2 elapsed=30000 advanced=25000 position=26643"
                + " audio=200 video=80 sampledBuffering=0 complete=1\n"
                + "CT135 BUFFERING n=2 wallMinusMediaMs=5000 starts=1003 carryIn=0 sumMs=3116 maxMs=114 open=0 cut=0"));
        trace.beforeMenu(true, true, true, true, true, true);
        media.onPlaybackStateChanged(TIME, Player.STATE_BUFFERING);
        SystemClock.now += 9000;
        check(trace.drain().isEmpty() && !trace.failed());
        String output = trace.finish(11, true);
        check(output.contains("phase=preFrame starts=1 carryIn=0 sumMs=1845 maxMs=1845 open=0 cut=1"));
        check(output.contains("phase=postFrame starts=1003 carryIn=1 sumMs=3138 maxMs=114 open=0 cut=0"));
        check(output.contains("phase=soak starts=1003 carryIn=0 sumMs=3116 maxMs=114 open=0 cut=0 complete=1 elapsedMs=30000"));
        check(output.contains("TOTAL underruns=768 states=4017 errors=0 dropped=") && !output.contains("dropped=0"));
    }

    private static void interruptedBuffering() {
        PlaybackTrace trace = new PlaybackTrace();
        PlaybackSoak soak = new PlaybackSoak(60, trace);
        int[] state = {Player.STATE_READY};
        ExoPlayer player = statePlayer(state);
        LoopbackTrace first = new LoopbackTrace(trace, 1, FIXTURE, player, null);
        first.onPlaybackStateChanged(TIME, Player.STATE_BUFFERING);
        SystemClock.now += 80;
        LoopbackTrace media = new LoopbackTrace(trace, 2, FIXTURE, player, null);
        media.onPlaybackStateChanged(TIME, Player.STATE_READY);
        media.onRenderedFirstFrame(TIME, null, 0);
        media.onPlaybackStateChanged(TIME, Player.STATE_BUFFERING);
        SystemClock.now += 15;
        check(!soak.record(SystemClock.now, 3000, 1, 2, true));
        check(soak.report().contains("starts=0 carryIn=1 sumMs=0 maxMs=0 open=1 cut=0"));
        first.onPlaybackStateChanged(TIME, Player.STATE_READY);
        first.onPlayerReleased(TIME);
        media.onIsPlayingChanged(TIME, true);
        media.onPlayWhenReadyChanged(TIME, true, 0);
        media.snapshot(3);
        media.snapshot(4);
        SystemClock.now += 100;
        check(!soak.record(SystemClock.now, 3090, 3, 4, true));
        check(soak.report().contains("starts=0 carryIn=1 sumMs=100 maxMs=100 open=1 cut=0"));
        SystemClock.now += 25;
        media.onPlaybackStateChanged(TIME, Player.STATE_READY);
        media.onPlaybackStateChanged(TIME, Player.STATE_BUFFERING);
        SystemClock.now += 70;
        trace.add(PlaybackTrace.Event.TIMEOUT, 13);
        SystemClock.now += 10000;
        media.onPlayerReleased(TIME);
        String output = trace.finish(13, false);
        check(output.contains("phase=preFrame starts=1 carryIn=0 sumMs=80 maxMs=80 open=0 cut=1"));
        check(output.contains("phase=postFrame starts=2 carryIn=0 sumMs=210 maxMs=140 open=0 cut=1"));
        check(output.contains("phase=soak starts=1 carryIn=1 sumMs=195 maxMs=125 open=0 cut=1 complete=0 elapsedMs=195"));
    }

    private static void continuousPlayback() {
        PlaybackTrace trace = new PlaybackTrace();
        PlaybackSoak soak = new PlaybackSoak(7200, trace);
        long start = 810000, position = 445;
        check(soak.timeoutMs() == 9000000);
        for (int n = 0; n <= 240; n++) {
            // Wall time has reached two hours, media time is still one second short.
            check(!soak.record(start + 30000L * n, position + 30000L * n - (n == 0 ? 0 : 1000),
                    11 + 210 * n, 15 + 90 * n));
            check(soak.nextDelayMs() == (n == 240 ? 1000 : 30000));
        }
        check(soak.record(start + 7201000, position + 7200000, 50500, 21700));
        check(soak.report().contains("elapsed=7201000 advanced=7200000"));
        check(soak.report().contains("complete=1\nCT135 BUFFERING n=242 wallMinusMediaMs=1000 starts=-1"));
        for (int invalid : new int[]{-1, 0, 86401, Integer.MAX_VALUE}) {
            try {
                new PlaybackSoak(invalid, trace);
                check(false);
            } catch (IllegalArgumentException expected) {
                checks++;
            }
        }
        check(soak.rejection().isEmpty());
        try {
            soak.record(start + 7203000, position + 7202000, 50501, 21701);
            check(false);
        } catch (IllegalStateException expected) {
            check(soak.rejection().startsWith("CT135 REJECT n=243 gate=COMPLETE "));
        }
        PlaybackSoak invalidData = new PlaybackSoak(30, trace);
        try {
            invalidData.record(500, 200, -1, 2);
            check(false);
        } catch (IllegalStateException expected) {
            check(invalidData.rejection().startsWith("CT135 REJECT n=1 gate=INVALID "));
            check(!invalidData.rejection().contains("Step="));
        }
        for (PlaybackSoak.Gate gate : PlaybackSoak.Gate.values()) {
            PlaybackSoak checked = new PlaybackSoak(30, trace);
            checked.check(true, gate);
            check(checked.rejection().isEmpty());
            try {
                checked.check(false, gate);
                check(false);
            } catch (IllegalStateException expected) {
                check(checked.rejection().equals("CT135 REJECT n=1 gate=" + gate + "\n"));
            }
        }
        String[] gates = {"CLOCK", "POSITION", "JUMP", "AUDIO", "VIDEO", "VIDEO"};
        for (int bad = 0; bad < gates.length; bad++) {
            PlaybackSoak sample = new PlaybackSoak(30, trace);
            check(!sample.record(1000, 5000, 2, 3));
            try {
                sample.record(bad == 0 ? 1000 : 31000, bad == 1 ? 5000 : bad == 2 ? 50000 : 35000,
                        bad == 3 ? 2 : 55, bad == 4 ? 3 : bad == 5 ? 0 : 66);
                check(false);
            } catch (IllegalStateException expected) {
                check(sample.rejection().startsWith("CT135 REJECT n=2 gate=" + gates[bad] + " "));
                check(sample.report().contains("n=1 elapsed=0 advanced=0 position=5000 audio=2 video=3"));
            }
        }
        // Synthetic freeze on the first observation past the target, 13 ms short on the prior sample.
        PlaybackSoak last = new PlaybackSoak(60, trace);
        check(!last.record(1000, 2945, 42, 11));
        check(!last.record(99844, 62932, 495, 134));
        try {
            last.record(102071, 64901, 510, 134, true);
            check(false);
        } catch (IllegalStateException expected) {
            check(last.rejection().equals("CT135 REJECT n=3 gate=VIDEO now=102071 position=64901"
                    + " audio=510 video=134 buffering=1 elapsedStep=2227 positionStep=1969"
                    + " audioStep=15 videoStep=0\n"));
            check(last.report().contains("n=2 elapsed=98844 advanced=59987"));
        }
        PlaybackSoak buffering = new PlaybackSoak(30, trace);
        check(!buffering.record(400, 50, 3, 4));
        check(!buffering.record(30400, 30100, 88, 93, true));
        check(buffering.report().contains("sampledBuffering=1 complete=0\nCT135 BUFFERING n=2 wallMinusMediaMs=-50 "));
        check(buffering.record(31400, 31080, 90, 96, false));
        check(buffering.report().contains("sampledBuffering=1 complete=1\nCT135 BUFFERING n=3 wallMinusMediaMs=-30 "));
        PlaybackSoak stuck = new PlaybackSoak(30, trace);
        check(!stuck.record(1000, 100, 8, 10));
        try {
            stuck.record(31000, 30000, 8, 11, true);
            check(false);
        } catch (IllegalStateException expected) {
            checks++;
        }
        PlaybackSoak fast = new PlaybackSoak(30, trace);
        check(!fast.record(400, 50, 3, 4));
        check(!fast.record(29400, 30050, 33, 34));
        check(fast.record(30400, 31000, 34, 35));
    }

    private static void exitBoundaries() {
        long initial = SystemClock.now;
        for (boolean control : new boolean[]{false, true}) {
            PlaybackTrace trace = new PlaybackTrace(control);
            LoopbackTrace audio = new LoopbackTrace(trace, 5, FIXTURE, null, null);
            audio.onAudioTrackInitialized(TIME, new AudioTrackConfig(2, 8000, 4, false, false, 4096));
            trace.add(PlaybackTrace.Event.ACTIVITY_WINDOW, 0, 1);
            audio.onPlaybackSuppressionReasonChanged(TIME, Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS);
            trace.add(PlaybackTrace.Event.EXIT, 5);
            SystemClock.now += 3100;
            audio.onPlayerReleased(TIME);
            for (int missing = 0; missing <= 3; missing++)
                check(trace.afterExit(5, 3100, 19, missing != 0, missing != 1, missing != 2) == (missing == 3));
            SystemClock.now += 500;
            audio.onAudioTrackReleased(TIME, new AudioTrackConfig(2, 8000, 4, false, false, 4096));
            String data = trace.finish(11, true);
            check(data.contains("EXIT p=5") && data.contains(
                    "EXIT_DONE p=5 elapsed=3100 cpu=19 playerFree=1 controlsFree=1 clockFree=1"));
            check(data.contains("AUDIO_TRACK p=5 init=1 rate=8000 bytes=4096") == !control);
            check(data.contains("ACTIVITY_WINDOW present=0 focus=1") == !control);
            check(data.contains("SUPPRESSION p=5 reason=1") == !control);
            check(data.contains("PLAYER_RELEASED p=5") == !control);
            check(data.contains("t=3600 AUDIO_TRACK p=5 init=0") == !control);
        }
        SystemClock.now = initial;
    }

    public static void main(String[] args) throws Exception {
        byte[] sample = Files.readAllBytes(Paths.get(args[0]));
        ranges(sample);
        parallel(sample);
        menu();
        menuBoundaries();
        exitBoundaries();
        pressure();
        sampleBudget();
        timeoutCauses();
        detachOrigin();
        control();
        continuousPlayback();
        callbackBuffering();
        interruptedBuffering();
        System.out.println("PASS CT127 " + checks + " assertions");
    }
}
