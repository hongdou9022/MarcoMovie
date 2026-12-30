package com.cloud.movie.tv;

import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.common.ParserException;
import androidx.media3.common.PlaybackException;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException;
import androidx.media3.datasource.TransferListener;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import androidx.media3.extractor.DefaultExtractorInput;
import androidx.media3.extractor.DiscardingTrackOutput;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.TrackOutput;
import androidx.media3.extractor.mp4.Mp4Extractor;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Synthetic HTTP replies only. No Android player, decoder, subscription or credentials. */
public final class TvFirstPlayChecks {
    private final HttpServer origin;
    private final String base;
    private final byte[] mp4;
    private final int nal;
    private final File cacheDir;
    private final MediaDiskCache cache;
    private final DataSource source =
            new MoviePlayer.ChunkedProxyDataSource.Factory(
                            new OkHttpDataSource.Factory(MoviePlayer.mediaHttpClient()),
                            () -> false)
                    .createDataSource();
    private final List<String> ranges = Collections.synchronizedList(new ArrayList<>());

    TvFirstPlayChecks(byte[] sample, File dir) throws IOException {
        mp4 = sample;
        nal = sample.length - 8;
        cacheDir = new File(dir, "media-cache");
        cache = MediaDiskCache.getInstance(dir, 8);
        origin = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        base = "http://127.0.0.1:" + origin.getAddress().getPort();
    }

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    private void route(String path, com.sun.net.httpserver.HttpHandler handler) {
        origin.createContext(
                path,
                x -> {
                    try {
                        List<String> values = x.getRequestHeaders().get("Range");
                        ranges.add(values == null ? "-" : String.join(",", values));
                        handler.handle(x);
                    } finally {
                        x.close();
                    }
                });
    }

    private static void reply(
            HttpExchange x, int status, String range, byte[] data, int offset, int count)
            throws IOException {
        if (range != null) x.getResponseHeaders().add("Content-Range", range);
        x.sendResponseHeaders(status, count);
        x.getResponseBody().write(data, offset, count);
    }

    private static String span(int start, int end, int total) {
        return "bytes " + start + "-" + end + "/" + total;
    }

    private byte[] read(String url, long start, long length) throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        try {
            source.open(new DataSpec(Uri.parse(url), start, length));
            byte[] buf = new byte[8192];
            int n;
            while ((n = source.read(buf, 0, buf.length)) != C.RESULT_END_OF_INPUT) {
                check(n > 0 && result.size() < 1024 * 1024, "unexpected response size");
                result.write(buf, 0, n);
            }
            return result.toByteArray();
        } finally {
            source.close();
        }
    }

    private boolean parse(String url) throws IOException {
        Mp4Extractor parser = new Mp4Extractor();
        try {
            long size = source.open(new DataSpec(Uri.parse(url)));
            check(size == mp4.length, "wrong open length " + size);
            DefaultExtractorInput input = new DefaultExtractorInput(source, 0, size);
            check(parser.sniff(input), "MP4 sniff");
            input.resetPeekPosition();
            parser.init(
                    new ExtractorOutput() {
                        @Override
                        public TrackOutput track(int id, int type) {
                            return new DiscardingTrackOutput();
                        }

                        @Override
                        public void endTracks() {}

                        @Override
                        public void seekMap(SeekMap map) {}
                    });
            try {
                for (int i = 0; i < 12; i++) {
                    int result = parser.read(input, new PositionHolder());
                    if (result == Extractor.RESULT_END_OF_INPUT) {
                        check(input.getPosition() == size, "premature parser EOF");
                        return true;
                    }
                    check(result == Extractor.RESULT_CONTINUE, "unexpected seek");
                }
                throw new AssertionError("parser stalled");
            } catch (ParserException bad) {
                check(
                        bad.getMessage().contains("Invalid NAL length")
                                && bad.dataType == C.DATA_TYPE_MEDIA
                                && bad.contentIsMalformed
                                && PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED == 3001,
                        "different parser failure");
                System.out.println(
                        "Invalid NAL length pos="
                                + input.getPosition()
                                + " peek="
                                + input.getPeekPosition()
                                + " requests="
                                + ranges);
                check(input.getPosition() == nal + 4, "NAL input position");
                return false;
            }
        } finally {
            source.close();
            parser.release();
        }
    }

    private void firstPlay() throws IOException {
        AtomicInteger calls = new AtomicInteger();
        // Move only the second response. Its bytes are from the original avcC, not the sample.
        int wrong = 0;
        while (wrong < nal && mp4[wrong] != (byte) 0xff) wrong++;
        check(wrong < nal, "fixture must contain an invalid NAL prefix before mdat");
        final int displaced = wrong;
        route(
                "/video",
                x -> {
                    if ("bytes=0-".equals(x.getRequestHeaders().getFirst("Range"))) {
                        reply(x, 206, span(0, nal - 1, mp4.length), mp4, 0, nal);
                    } else {
                        int attempt = calls.incrementAndGet();
                        boolean shifted = attempt == 3;
                        boolean corrupt = x.getRequestURI().getQuery() != null;
                        reply(
                                x,
                                206,
                                shifted ? null : span(nal, mp4.length - 1, mp4.length),
                                mp4,
                                shifted || corrupt ? displaced : nal,
                                8);
                    }
                });
        String url = base + "/video";
        for (int play = 0; play < 2; play++) {
            ranges.clear();
            check(
                    parse(url) && ranges.equals(Arrays.asList("bytes=0-", "bytes=" + nal + "-")),
                    "cold / replay exact requests");
        }
        ranges.clear();
        boolean recovered = parse(url);
        System.out.println(
                "missing second Content-Range, recovered=" + recovered + " requests=" + ranges);
        String resume = "bytes=" + nal + "-";
        check(
                recovered && ranges.equals(Arrays.asList("bytes=0-", resume, resume)),
                "reopen at NAL boundary before feeding misplaced bytes");
        ranges.clear();
        check(
                !parse(url + "?broken") && ranges.size() == 2,
                "valid headers cannot repair a bad NAL");
    }

    private void responses() throws IOException {
        route("/ignored", x -> reply(x, 200, null, mp4, 0, mp4.length));
        check(
                Arrays.equals(
                        read(base + "/ignored", nal, -1), Arrays.copyOfRange(mp4, nal, mp4.length)),
                "ignored Range skips once");
        route(
                "/aligned",
                x -> reply(x, 206, span(nal - 1, mp4.length - 1, mp4.length), mp4, nal - 1, 9));
        check(
                Arrays.equals(
                        read(base + "/aligned", nal, -1), Arrays.copyOfRange(mp4, nal, mp4.length)),
                "aligned covering range");
        route(
                "/unknown",
                x -> {
                    if ("bytes=0-".equals(x.getRequestHeaders().getFirst("Range"))) {
                        reply(x, 206, "bytes 0-464/*", mp4, 0, nal);
                    } else {
                        reply(x, 206, "bytes 465-472/473", mp4, nal, 8);
                    }
                });
        check(Arrays.equals(read(base + "/unknown", 0, -1), mp4), "total becomes known on resume");
        route("/bad", x -> reply(x, 206, "bytes 0-7/7", mp4, 0, 8));
        ranges.clear();
        try {
            read(base + "/bad", 0, -1);
            throw new AssertionError("range extends past total");
        } catch (IOException expected) {
            check(ranges.equals(Arrays.asList("bytes=0-", "bytes=0-")), "startup retry budget");
        }
        route(
                "/changed",
                x -> {
                    if ("bytes=0-".equals(x.getRequestHeaders().getFirst("Range"))) {
                        reply(x, 206, "bytes 0-464/473", mp4, 0, nal);
                    } else {
                        reply(x, 206, "bytes 465-471/472", mp4, nal, 7);
                    }
                });
        ranges.clear();
        try {
            read(base + "/changed", 0, -1);
            throw new AssertionError("silently accepted different total");
        } catch (IOException expected) {
            check(ranges.size() == 5, "bounded reopens");
        }
    }

    private void bounded() throws IOException {
        route(
                "/slice",
                x -> {
                    String type = x.getRequestURI().getQuery();
                    String expected = span(nal, mp4.length - 1, mp4.length);
                    if ("shift".equals(type)) {
                        reply(x, 206, span(nal - 1, mp4.length - 2, mp4.length), mp4, nal - 1, 8);
                    } else if ("short".equals(type)) {
                        reply(x, 206, span(nal, nal + 3, mp4.length), mp4, nal, 4);
                    } else if ("cut".equals(type)) {
                        x.getResponseHeaders().add("Content-Range", expected);
                        x.sendResponseHeaders(206, 0);
                        x.getResponseBody().write(mp4, nal, 4);
                    } else {
                        if ("duplicate".equals(type))
                            x.getResponseHeaders().add("Content-Range", expected);
                        reply(x, 206, expected, mp4, nal, 8);
                    }
                });
        for (String invalid : new String[] {"shift", "duplicate", "short", "cut"}) {
            ranges.clear();
            try {
                read(base + "/slice?" + invalid, nal, 8);
                throw new AssertionError("bounded read accepted " + invalid);
            } catch (IOException expected) {
                check(
                        ranges.equals(Collections.singletonList("bytes=465-472")),
                        "one bounded request");
            }
        }
        check(
                Arrays.equals(
                        read(base + "/slice", nal, 8), Arrays.copyOfRange(mp4, nal, mp4.length)),
                "next valid bounded input");
        check(
                Arrays.equals(
                        read(base + "/slice", nal, 16), Arrays.copyOfRange(mp4, nal, mp4.length)),
                "bounded request extending past EOF");
        route(
                "/eof",
                x -> {
                    x.getResponseHeaders().add("Content-Range", "bytes */" + mp4.length);
                    x.sendResponseHeaders(416, -1);
                });
        check(read(base + "/eof", mp4.length, -1).length == 0, "exact EOF");
    }

    private void failedOpen() throws IOException {
        route("/tiny", x -> reply(x, 200, null, mp4, 0, 4));
        AtomicInteger active = new AtomicInteger();
        source.addTransferListener(
                new TransferListener() {
                    @Override
                    public void onTransferInitializing(DataSource s, DataSpec spec, boolean net) {}

                    @Override
                    public void onTransferStart(DataSource s, DataSpec spec, boolean net) {
                        active.incrementAndGet();
                    }

                    @Override
                    public void onBytesTransferred(
                            DataSource s, DataSpec spec, boolean net, int bytes) {}

                    @Override
                    public void onTransferEnd(DataSource s, DataSpec spec, boolean net) {
                        active.decrementAndGet();
                    }
                });
        try {
            read(base + "/tiny", nal, 8);
            throw new AssertionError("ignored range cannot skip past EOF");
        } catch (IOException expected) {
            check(active.get() == 0, "unclosed transfer after failed skip");
        }
        check(read(base + "/tiny", 0, 4).length == 4 && active.get() == 0, "clean next transfer");
    }

    private void cachedInputs() throws IOException {
        byte[] other = mp4.clone();
        other[other.length - 1] = 37;
        route(
                "/shared",
                x -> {
                    byte[] data =
                            "A".equals(x.getRequestHeaders().getFirst("X-Line")) ? mp4 : other;
                    reply(x, 206, span(0, data.length - 1, data.length), data, 0, data.length);
                });
        ranges.clear();
        for (String line : new String[] {"A", "B", "A"}) {
            java.util.Map<String, String> headers = new java.util.LinkedHashMap<>();
            headers.put(ranges.isEmpty() ? "X-Line" : "x-line", line);
            if (!ranges.isEmpty()) headers.put("Range", "bytes=3-5");
            String local = cache.register(base + "/shared", headers);
            byte[] bytes = read(local, 0, -1);
            check(
                    Arrays.equals(bytes, "A".equals(line) ? mp4 : other),
                    "same URL different header returned previous bytes on line " + line);
        }
        check(ranges.size() == 2, "two variants, then reuse first block");
    }

    private void cacheMiss() throws IOException {
        route("/partial", x -> reply(x, 200, "bytes 0-7/473", mp4, 0, 8));
        MediaDiskCache.Session partial =
                new MediaDiskCache.Session(
                        "partial", base + "/partial", Collections.emptyMap(), "partial");
        try {
            cache.serveSession(partial, "GET", "bytes=0-", new ByteArrayOutputStream());
            throw new AssertionError("partial 200 published as whole file");
        } catch (IOException expected) {
            check(!new File(cacheDir, "partial/meta.json").exists(), "no invalid cold metadata");
        }
        int block = MediaDiskCache.BLOCK_SIZE;
        byte[] data = new byte[block + 8192];
        new java.util.Random(135).nextBytes(data);
        AtomicInteger stage = new AtomicInteger();
        route(
                "/miss",
                x -> {
                    switch (stage.get()) {
                        case 0:
                            reply(x, 206, span(0, block - 1, data.length), data, 0, block);
                            break;
                        case 1:
                            reply(x, 206, null, data, 0, 8192);
                            break;
                        case 2:
                            reply(
                                    x,
                                    206,
                                    span(block, data.length - 1, data.length + 1),
                                    data,
                                    0,
                                    8192);
                            break;
                        case 3:
                            reply(x, 206, span(block, block + 16, data.length), data, 0, 8192);
                            break;
                        case 4:
                            if (x.getRequestHeaders().containsKey("Range"))
                                x.sendResponseHeaders(416, -1);
                            else reply(x, 206, null, data, 0, data.length);
                            break;
                        case 5:
                            reply(x, 200, null, data, 0, data.length - 1);
                            break;
                        case 6:
                            if (("bytes=" + block + "-")
                                    .equals(x.getRequestHeaders().getFirst("Range"))) {
                                x.getResponseHeaders()
                                        .add("Content-Range", span(block, block + 16, data.length));
                                x.sendResponseHeaders(206, 0);
                                x.getResponseBody().write(data, block, 17);
                                x.getResponseBody().write(new byte[8192 - 17]);
                            } else {
                                reply(
                                        x,
                                        206,
                                        span(block + 17, data.length - 1, data.length),
                                        data,
                                        block + 17,
                                        8192 - 17);
                            }
                            break;
                        default:
                            reply(
                                    x,
                                    206,
                                    span(block, data.length - 1, data.length),
                                    data,
                                    block,
                                    8192);
                    }
                });
        MediaDiskCache.Session session =
                new MediaDiskCache.Session("miss", base + "/miss", Collections.emptyMap(), "miss");
        cache.serveSession(session, "GET", "bytes=0-" + (block - 1), new ByteArrayOutputStream());
        for (int i = 1; i <= 5; i++) {
            stage.set(i);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try {
                cache.serveSession(session, "GET", "bytes=" + block + "-", out);
                throw new AssertionError("accepted malformed response on cache miss " + i);
            } catch (IOException expected) {
                check(
                        out.toString("ISO-8859-1").endsWith("\r\n\r\n"),
                        "only headers before failure");
            }
        }
        for (int i = 6; i <= 8; i++) {
            stage.set(i);
            ranges.clear();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            cache.serveSession(session, "GET", "bytes=0-", out);
            byte[] raw = out.toByteArray();
            check(
                    Arrays.equals(
                            data, Arrays.copyOfRange(raw, raw.length - data.length, raw.length)),
                    "clean reread after rejected miss");
            if (i == 6)
                check(
                        ranges.equals(Arrays.asList("bytes=262144-", "bytes=262161-")),
                        "discard overrun and resume after 17 validated bytes");
            if (i == 8) check(ranges.isEmpty(), "replay from complete blocks only");
        }
    }

    private void resume() throws Exception {
        int block = MediaDiskCache.BLOCK_SIZE;
        byte[] data = new byte[block * 2 + 29];
        new java.util.Random(136).nextBytes(data);
        AtomicInteger attempt = new AtomicInteger();
        route(
                "/resume",
                x -> {
                    long[] r =
                            MediaDiskCache.parseRangeHeader(
                                    x.getRequestHeaders().getFirst("Range"), data.length);
                    int from = (int) r[0], to = (int) r[1];
                    if (attempt.incrementAndGet() == 1) {
                        x.getResponseHeaders().add("Connection", "close");
                        x.getResponseHeaders().add("Content-Range", span(from, to, data.length));
                        x.sendResponseHeaders(206, to - from + 1);
                        x.getResponseBody().write(data, 0, block + 37);
                        x.getResponseBody().flush();
                    } else {
                        reply(x, 206, span(from, to, data.length), data, from, to - from + 1);
                    }
                });
        ranges.clear();
        String local = cache.register(base + "/resume", Collections.emptyMap());
        check(Arrays.equals(read(local, 0, -1), data), "interrupted first request");
        int fetches = ranges.size();
        System.out.println("cache interruption upstream=" + ranges);
        check(
                fetches == 2 && ranges.get(1).equals("bytes=" + block + "-"),
                "resume at first missing block");
        check(
                Arrays.equals(read(local, 0, -1), data) && ranges.size() == fetches,
                "cache replay after interruption");
        String id = Uri.parse(local).getPath().substring("/kcache/".length());
        MediaDiskCache.Session session = cache.getSession(id);
        File entry = new File(cacheDir, session.cacheKey);
        // A hit may come from the asynchronous write queue. Check the actual persisted blocks too.
        long deadline = System.nanoTime() + 3_000_000_000L;
        for (int i = 0; i < 3; i++) {
            File file = new File(entry, "b_" + i + ".bin");
            while (!file.isFile() && System.nanoTime() < deadline) Thread.sleep(10);
            byte[] expected =
                    Arrays.copyOfRange(data, i * block, Math.min(data.length, (i + 1) * block));
            check(
                    Arrays.equals(expected, Files.readAllBytes(file.toPath())),
                    "persisted block " + i);
        }
        ByteArrayOutputStream cold = new ByteArrayOutputStream();
        new MediaDiskCache(cacheDir, 8L << 20).serveSession(session, "GET", "bytes=0-", cold);
        byte[] raw = cold.toByteArray();
        check(
                Arrays.equals(data, Arrays.copyOfRange(raw, raw.length - data.length, raw.length))
                        && ranges.size() == fetches,
                "new cache reader makes no upstream request");
    }

    private void segments() throws IOException {
        route(
                "/series",
                x -> {
                    String part = x.getRequestURI().getQuery();
                    byte[] list =
                            ("#EXTM3U\n#EXTINF:4,\n/" + part + ".m4s\n#EXT-X-ENDLIST\n")
                                    .getBytes(StandardCharsets.UTF_8);
                    reply(x, 200, null, list, 0, list.length);
                });
        route("/expired.m4s", x -> x.sendResponseHeaders(403, -1));
        route("/gone.m4s", x -> x.sendResponseHeaders(404, -1));
        route("/next.m4s", x -> reply(x, 200, null, mp4, 0, mp4.length));
        String previous = null;
        TvSegmentRecovery recovery = new TvSegmentRecovery();
        for (String part : new String[] {"expired", "gone", "next"}) {
            String playlist =
                    HlsStreamProxy.register(
                            base + "/series?" + part, Collections.emptyMap(), false);
            HlsStreamProxy.Playback owner = HlsStreamProxy.attach(playlist);
            try {
                ranges.clear();
                String segment =
                        new String(read(playlist, 0, -1), StandardCharsets.UTF_8).split("\n")[2];
                recovery.reset();
                recovery.playing(true, 0);
                check(
                        owner.ownsSegment(segment, 1) && !owner.ownsSegment(previous, 1),
                        "same index, new playlist owner");
                if ("next".equals(part)) {
                    check(Arrays.equals(read(segment, 0, -1), mp4), "new episode bytes");
                } else {
                    try {
                        read(segment, 0, -1);
                        throw new AssertionError("missing HTTP error");
                    } catch (InvalidResponseCodeException ex) {
                        int code = part.equals("expired") ? 403 : 404;
                        boolean owned = owner.ownsSegment(ex.dataSpec.uri.toString(), 1);
                        check(
                                ex.responseCode == code
                                        && !recovery.take(code, owned, 59999)
                                        && recovery.take(code, owned, 60000)
                                        && !recovery.take(code, owned, 120000),
                                "one renewal after active playback");
                    }
                }
                check(
                        ranges.equals(Arrays.asList("-", "-")),
                        "no synthetic segment Range or hidden retry");
                previous = segment;
            } finally {
                owner.close();
            }
            check(!owner.ownsSegment(previous, 1), "closed episode cannot renew");
        }
    }

    public static void main(String[] args) throws Exception {
        TvFirstPlayChecks tests =
                new TvFirstPlayChecks(Files.readAllBytes(Paths.get(args[0])), new File(args[1]));
        tests.origin.start();
        try (LocalProxy proxy = new LocalProxy(null, new Cms.Config())) {
            tests.firstPlay();
            tests.responses();
            tests.bounded();
            tests.failedOpen();
            tests.resume();
            tests.cacheMiss();
            tests.cachedInputs();
            tests.segments();
            System.out.println(
                    "PASS CT-135 first play, range validation, cache resume, switch and renewal");
        } finally {
            tests.origin.stop(0);
            MoviePlayer.mediaHttpClient().dispatcher().executorService().shutdown();
        }
    }
}
