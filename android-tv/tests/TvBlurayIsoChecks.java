package com.pilipala.marcomovie;

import androidx.media3.common.C;
import androidx.media3.common.DataReader;
import androidx.media3.common.Format;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.extractor.DefaultExtractorInput;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.ExtractorsFactory;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.SeekPoint;
import androidx.media3.extractor.TrackOutput;
import androidx.media3.extractor.mp3.Mp3Extractor;
import androidx.media3.extractor.text.SubtitleParser;
import androidx.media3.datasource.ByteArrayDataSource;
import androidx.media3.datasource.DataSpec;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;

/**
 * Pure-JVM + loopback HTTP integration checks for Android TV Blu-ray / DVD {@code .iso}
 * mounting ({@link BlurayIsoProxy}), 192-byte BDAV {@code .m2ts} demuxing ({@link
 * BdavM2tsExtractor}), {@link MoviePlayer} extractor registration, and {@link PlaybackController}
 * ISO routing / error-3003 probe / lease cleanup.
 */
public final class TvBlurayIsoChecks {
    private static int passed;

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError("FAILED: " + label);
        }
        passed++;
    }

    private static void checkEquals(Object expected, Object actual, String label) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(
                    "FAILED: " + label + " (expected=" + expected + ", actual=" + actual + ")");
        }
        passed++;
    }

    public static void main(String[] args) throws Exception {
        testIsoTargetDetectionAndTvBudget();
        testSyntheticBlurayIsoHttpRangeAndSecurity();
        testDisguisedMkvFastPathAndEmptyIsoError();
        testSyntheticDvdVobFallback();
        testBdavM2tsExtractorAndMoviePlayerOrder();
        testPlaybackControllerErrorPredicatesAndCleanup();
        testRedTeamHardeningRegressions();
        System.out.println("TvBlurayIsoChecks: ALL " + passed + " CHECKS PASSED");
    }

    private static void testIsoTargetDetectionAndTvBudget() throws Exception {
        checkEquals(
                24,
                BlurayIsoProxy.MAX_CACHED_MOUNT_BLOCKS,
                "TV mount cache capped at 24 blocks (6 MiB) for low-RAM TV boxes");

        // Exact user-reported scenario: opaque local spider/netdisk URL + episode name ending .iso
        Cms.Episode shinchan = new Cms.Episode();
        shinchan.name = "[31.0GB]蜡笔小新1996：奇异乐园大冒险.iso";
        shinchan.url = "http://127.0.0.1:9978/proxy?do=quark&id=f8a712bc";
        check(
                BlurayIsoProxy.isIsoTarget(shinchan.url, shinchan),
                "Opaque spider proxy URL detected via .iso episode name");

        Cms.Episode viaMediaMeta = new Cms.Episode();
        viaMediaMeta.name = "";
        viaMediaMeta.media = new JSONObject().put("_episodeName", shinchan.name);
        check(
                BlurayIsoProxy.isIsoTarget(
                        "https://cdn.example.com/dl/8f91a2c3?auth=xyz", viaMediaMeta),
                "Opaque CDN URL detected via ep.media._episodeName");

        Cms.Episode directIso = new Cms.Episode();
        directIso.name = "正片";
        check(
                BlurayIsoProxy.isIsoTarget(
                        "https://cdn.example.com/movies/%E8%9C%A1%E7%AC%94%E5%B0%8F%E6%96%B0.iso?sig=1",
                        directIso),
                "Percent-encoded .iso URL detected");
        check(
                BlurayIsoProxy.isIsoTarget(
                        "https://cdn.example.com/download?filename=BDMV_DISC.ISO", directIso),
                "Query token .iso detected");

        Cms.Episode hinted = new Cms.Episode();
        hinted.name = "原画";
        hinted.media = new JSONObject().put("_isoHint", true);
        check(
                BlurayIsoProxy.isIsoTarget("https://cdn.example.com/opaque/12345", hinted),
                "_isoHint forces ISO target");

        Cms.Episode blurayTag = new Cms.Episode();
        blurayTag.name = "4K蓝光原盘";
        check(
                BlurayIsoProxy.isIsoTarget("https://cdn.example.com/opaque/56789", blurayTag),
                "Chinese Blu-ray disc hint detected");

        // Negative cases: explicit non-ISO container extensions or REMUX tags must not false-match
        Cms.Episode explicitMkvUrl = new Cms.Episode();
        explicitMkvUrl.name = "[31.0GB]蜡笔小新1996.iso";
        check(
                !BlurayIsoProxy.isIsoTarget(
                        "https://cdn.example.com/movie/file.mkv", explicitMkvUrl),
                "Explicit .mkv URL path overrides episode name");

        Cms.Episode remuxEp = new Cms.Episode();
        remuxEp.name = "蓝光原盘 REMUX 4K";
        check(
                !BlurayIsoProxy.isIsoTarget("https://cdn.example.com/opaque/remux", remuxEp),
                "REMUX release tag is not treated as ISO");

        check(
                BlurayIsoProxy.isIsoContentDisposition(
                        "attachment; filename*=UTF-8''%E8%9C%A1%E7%AC%94%E5%B0%8F%E6%96%B0.iso"),
                "RFC5987 Content-Disposition .iso detected");
        check(
                !BlurayIsoProxy.isIsoContentDisposition("attachment; filename=\"movie.mkv\""),
                "Content-Disposition .mkv rejected");

        check(
                !MediaDiskCache.isCacheableDirectUrl(
                        "https://cdn.example.com/disc/shinchan.iso", null),
                "MediaDiskCache refuses to cache raw .iso files");
        check(
                BlurayIsoProxy.isBlurayProxyUrl(
                        "http://127.0.0.1:41234/bluray/abc/tok/stream.m2ts"),
                "isBlurayProxyUrl recognizes loopback /bluray/ endpoint");
        check(
                !BlurayIsoProxy.isBlurayProxyUrl("https://evil.example/bluray/abc/tok/stream.m2ts"),
                "isBlurayProxyUrl rejects non-loopback host");
    }

    private static void testSyntheticBlurayIsoHttpRangeAndSecurity() throws Exception {
        byte[] clip0 = makeBdavM2tsPackets(16, (byte) 0xA1);
        byte[] clip1 = makeBdavM2tsPackets(12, (byte) 0xB2);
        byte[] expectedConcat = concat(clip0, clip1);

        // Short playlist (00001.mpls: 30s), fake loop playlist (00002.mpls), main feature
        // (00000.mpls: 5400s)
        byte[] shortMpls = buildMpls(new String[] {"00001"}, new int[] {30});
        byte[] mainMpls = buildMpls(new String[] {"00000", "00001"}, new int[] {3000, 2400});

        byte[] isoBytes = buildBlurayIso9660(clip0, clip1, mainMpls, shortMpls);

        RangeBytesServer server = new RangeBytesServer(isoBytes);
        server.start();
        try {
            // Serve at an opaque path WITHOUT .iso extension (just like Quark/UC cloud proxy)
            String opaqueUrl = server.url("/stream/opaque-cloud-id?sign=ok");
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Cookie", "sid=test-secret");
            headers.put("User-Agent", "MarcoTVTest/1.0");

            check(
                    BlurayIsoProxy.probeIsIsoStream(opaqueUrl, headers),
                    "probeIsIsoStream detects ISO-9660 CD001 signature on opaque URL");

            Cms.Episode ep = new Cms.Episode();
            ep.name = "[31.0GB]蜡笔小新1996：奇异乐园大冒险.iso";
            ep.url = opaqueUrl;
            ep.media = new JSONObject();

            String[] leaseOut = new String[1];
            String mountedUrl =
                    PlaybackController.preparePlayUrl(null, null, ep, headers, false, leaseOut);
            check(
                    BlurayIsoProxy.isBlurayProxyUrl(mountedUrl)
                            && mountedUrl.endsWith("/stream.m2ts"),
                    "preparePlayUrl mounts Blu-ray ISO into local /bluray/.../stream.m2ts");
            check(
                    leaseOut[0] != null && !leaseOut[0].isEmpty(),
                    "preparePlayUrl outputs mounted lease ID");
            checkEquals(
                    leaseOut[0],
                    ep.media.optString("_blurayLeaseId", ""),
                    "ep.media records _blurayLeaseId");
            check(
                    headers.isEmpty(),
                    "Upstream credentials cleared for local loopback proxy stream");
            check(
                    BlurayIsoProxy.hasActiveLease(leaseOut[0]),
                    "Mounted lease is active before release");
            check(
                    !PlaybackController.requiresMpvForMountedDiscStream(mountedUrl),
                    "Mounted .m2ts stays eligible for Media3 hardware decode on TV");

            // 1. Full GET returns exact concatenated main-feature M2TS bytes
            HttpResult full = httpGet(mountedUrl, null);
            checkEquals(200, full.status, "Full GET returns HTTP 200");
            check(
                    Arrays.equals(expectedConcat, full.body),
                    "Full GET streams exact concatenated 00000.m2ts + 00001.m2ts bytes");

            // 2. Cross-clip HTTP 206 Range request spanning end of clip0 into clip1
            int rangeStart = clip0.length - 192;
            int rangeEnd = clip0.length + 383;
            HttpResult partial = httpGet(mountedUrl, "bytes=" + rangeStart + "-" + rangeEnd);
            checkEquals(206, partial.status, "Range GET returns HTTP 206");
            checkEquals(
                    "bytes " + rangeStart + "-" + rangeEnd + "/" + expectedConcat.length,
                    partial.contentRange,
                    "Range GET returns accurate Content-Range");
            check(
                    Arrays.equals(
                            Arrays.copyOfRange(expectedConcat, rangeStart, rangeEnd + 1),
                            partial.body),
                    "Cross-clip Range GET returns exact stitched bytes across clip boundary");

            // 3. Loopback security checks: Origin, Sec-Fetch-Site, spoofed Host, bad token
            URL u = new URL(mountedUrl);
            checkEquals(
                    403,
                    rawHttpStatus(
                            u.getPort(),
                            u.getPath(),
                            "Host: 127.0.0.1:"
                                    + u.getPort()
                                    + "\r\nOrigin: https://evil.example\r\n"),
                    "Cross-origin Origin header rejected with 403");
            checkEquals(
                    403,
                    rawHttpStatus(
                            u.getPort(),
                            u.getPath(),
                            "Host: 127.0.0.1:"
                                    + u.getPort()
                                    + "\r\nSec-Fetch-Site: cross-site\r\n"),
                    "Cross-site Sec-Fetch-Site rejected with 403");
            checkEquals(
                    403,
                    rawHttpStatus(u.getPort(), u.getPath(), "Host: evil.example\r\n"),
                    "Non-loopback Host header rejected with 403");
            checkEquals(
                    400,
                    rawHttpStatus(
                            u.getPort(),
                            u.getPath(),
                            "Host: 127.0.0.1:"
                                    + u.getPort()
                                    + "\r\nOrigin: https://evil.example\r\nOrigin: \r\n"),
                    "Duplicate Origin headers rejected with 400 (anti-smuggling)");
            checkEquals(
                    400,
                    rawHttpStatus(
                            u.getPort(),
                            u.getPath(),
                            "Host: 127.0.0.1:" + u.getPort() + "\r\nHost: 127.0.0.1\r\n"),
                    "Duplicate Host headers rejected with 400");
            String wrongTokenPath =
                    u.getPath()
                            .replace(leaseOut[0], leaseOut[0])
                            .replaceAll("/bluray/([^/]+)/([^/]+)/", "/bluray/$1/deadbeef/");
            checkEquals(
                    410,
                    rawHttpStatus(
                            u.getPort(), wrongTokenPath, "Host: 127.0.0.1:" + u.getPort() + "\r\n"),
                    "Invalid lease token rejected with 410");

            // 4. Lease revocation cleanly drops access
            PlaybackController.clearBlurayIsoTransientState(ep);
            check(
                    !BlurayIsoProxy.hasActiveLease(leaseOut[0]),
                    "clearBlurayIsoTransientState revokes active lease");
            checkEquals(
                    "",
                    ep.media.optString("_blurayLeaseId", ""),
                    "clearBlurayIsoTransientState removes _blurayLeaseId");
            checkEquals(
                    410,
                    rawHttpStatus(
                            u.getPort(), u.getPath(), "Host: 127.0.0.1:" + u.getPort() + "\r\n"),
                    "Revoked lease URL returns 410 Gone");
        } finally {
            server.stop();
        }
    }

    private static void testDisguisedMkvFastPathAndEmptyIsoError() throws Exception {
        // 1. Disguised MKV renamed to .iso fast-paths at byte 0 (returns null)
        byte[] fakeMkv = new byte[8192];
        fakeMkv[0] = 0x1A;
        fakeMkv[1] = 0x45;
        fakeMkv[2] = (byte) 0xDF;
        fakeMkv[3] = (byte) 0xA3;
        RangeBytesServer mkvServer = new RangeBytesServer(fakeMkv);
        mkvServer.start();
        try {
            String mkvAsIsoUrl = mkvServer.url("/files/movie.iso");
            check(
                    BlurayIsoProxy.isPlayableContainerMagic(fakeMkv, 256),
                    "MKV EBML magic detected by isPlayableContainerMagic");
            BlurayIsoProxy.Lease lease = BlurayIsoProxy.shared().open(mkvAsIsoUrl, null);
            check(lease == null, "Disguised MKV renamed to .iso bypasses ISO mount cleanly");

            Cms.Episode ep = new Cms.Episode();
            ep.name = "movie.iso";
            ep.url = mkvAsIsoUrl;
            ep.media = new JSONObject();
            String prepared =
                    PlaybackController.preparePlayUrl(
                            null, null, ep, new LinkedHashMap<>(), false, new String[1]);
            checkEquals(mkvAsIsoUrl, prepared, "Disguised MKV .iso passes through directly");
        } finally {
            mkvServer.stop();
        }

        // 2. Valid ISO-9660 containing only README.TXT throws BlurayIsoException
        byte[] emptyIso = buildTextOnlyIso9660();
        RangeBytesServer emptyServer = new RangeBytesServer(emptyIso);
        emptyServer.start();
        try {
            Cms.Episode ep = new Cms.Episode();
            ep.name = "data_only.iso";
            ep.url = emptyServer.url("/files/data_only.iso");
            ep.media = new JSONObject();
            boolean threwBlurayIsoEx = false;
            try {
                PlaybackController.preparePlayUrl(
                        null, null, ep, new LinkedHashMap<>(), false, new String[1]);
            } catch (BlurayIsoProxy.BlurayIsoException ex) {
                threwBlurayIsoEx =
                        "iso_no_playable_video".equals(ex.code)
                                && ex.getMessage() != null
                                && ex.getMessage().contains("未找到可播放视频");
            }
            check(
                    threwBlurayIsoEx,
                    "Data-only ISO throws BlurayIsoException with clear Chinese message instead of generic 3003");
        } finally {
            emptyServer.stop();
        }
    }

    private static void testSyntheticDvdVobFallback() throws Exception {
        byte[] vob1 = new byte[4096];
        byte[] vob2 = new byte[2048];
        Arrays.fill(vob1, (byte) 0x33);
        Arrays.fill(vob2, (byte) 0x44);
        // MPEG-PS pack header at start of VOB1
        vob1[0] = 0x00;
        vob1[1] = 0x00;
        vob1[2] = 0x01;
        vob1[3] = (byte) 0xBA;

        byte[] dvdIso = buildDvdIso9660(vob1, vob2);
        RangeBytesServer server = new RangeBytesServer(dvdIso);
        server.start();
        try {
            Cms.Episode ep = new Cms.Episode();
            ep.name = "Classic_DVD.iso";
            ep.url = server.url("/files/Classic_DVD.iso");
            ep.media = new JSONObject();
            String[] leaseOut = new String[1];
            String mountedUrl =
                    PlaybackController.preparePlayUrl(
                            null, null, ep, new LinkedHashMap<>(), false, leaseOut);
            check(
                    BlurayIsoProxy.isBlurayProxyUrl(mountedUrl)
                            && mountedUrl.endsWith("/stream.vob"),
                    "DVD ISO mounts VIDEO_TS VOBs to /bluray/.../stream.vob");
            check(
                    PlaybackController.requiresMpvForMountedDiscStream(mountedUrl),
                    "Mounted DVD .vob routes to MPV when available");
            HttpResult full = httpGet(mountedUrl, null);
            checkEquals(200, full.status, "DVD VOB stream returns HTTP 200");
            check(
                    Arrays.equals(concat(vob1, vob2), full.body),
                    "DVD VOB stream stitches VTS_01_1.VOB + VTS_01_2.VOB accurately");
            PlaybackController.clearBlurayIsoTransientState(ep);
        } finally {
            server.stop();
        }
    }

    private static void testBdavM2tsExtractorAndMoviePlayerOrder() throws Exception {
        byte[] bdav = makeBdavM2tsPackets(10, (byte) 0x5C);
        byte[] plainTs = makePlainTsPackets(10, (byte) 0x7E);
        byte[] garbage = new byte[2048];
        Arrays.fill(garbage, (byte) 0x22);

        BdavM2tsExtractor extractor = new BdavM2tsExtractor((Extractor) null);
        check(
                extractor.sniff(inputFor(bdav)),
                "BdavM2tsExtractor.sniff accepts 192-byte BDAV M2TS stream");
        check(
                !extractor.sniff(inputFor(plainTs)),
                "BdavM2tsExtractor.sniff rejects standard 188-byte MPEG-TS");
        check(
                !extractor.sniff(inputFor(garbage)),
                "BdavM2tsExtractor.sniff rejects non-TS payload");

        // Verify BDAV header stripping + SeekMap coordinate translation
        final ByteArrayOutputStream strippedOut = new ByteArrayOutputStream();
        final AtomicReference<SeekMap> rewrittenSeekMap = new AtomicReference<>();
        Extractor recordingDelegate =
                new Extractor() {
                    private ExtractorOutput out;

                    @Override
                    public boolean sniff(ExtractorInput input) {
                        return true;
                    }

                    @Override
                    public void init(ExtractorOutput output) {
                        this.out = output;
                    }

                    @Override
                    public int read(ExtractorInput input, PositionHolder seekPosition)
                            throws IOException {
                        if (out != null && rewrittenSeekMap.get() == null) {
                            out.seekMap(
                                    new SeekMap() {
                                        @Override
                                        public boolean isSeekable() {
                                            return true;
                                        }

                                        @Override
                                        public long getDurationUs() {
                                            return 10_000_000L;
                                        }

                                        @Override
                                        public SeekPoints getSeekPoints(long timeUs) {
                                            return new SeekPoints(new SeekPoint(timeUs, 5L * 188L));
                                        }
                                    });
                        }
                        byte[] buf = new byte[188];
                        int n = input.read(buf, 0, buf.length);
                        if (n == C.RESULT_END_OF_INPUT) return RESULT_END_OF_INPUT;
                        strippedOut.write(buf, 0, n);
                        return RESULT_CONTINUE;
                    }

                    @Override
                    public void seek(long position, long timeUs) {}

                    @Override
                    public void release() {}
                };
        BdavM2tsExtractor active = new BdavM2tsExtractor(recordingDelegate);
        active.init(
                new ExtractorOutput() {
                    @Override
                    public TrackOutput track(int id, int type) {
                        return null;
                    }

                    @Override
                    public void endTracks() {}

                    @Override
                    public void seekMap(SeekMap seekMap) {
                        rewrittenSeekMap.set(seekMap);
                    }
                });
        ExtractorInput in = inputFor(bdav);
        PositionHolder holder = new PositionHolder();
        while (active.read(in, holder) != Extractor.RESULT_END_OF_INPUT) {}
        byte[] stripped = strippedOut.toByteArray();
        checkEquals(10 * 188, stripped.length, "Stripped BDAV stream has exact 10 * 188 bytes");
        for (int p = 0; p < 10; p++) {
            checkEquals(0x47, stripped[p * 188] & 0xFF, "Packet " + p + " starts with 0x47");
            checkEquals(
                    (byte) (0x5C + p),
                    stripped[p * 188 + 10],
                    "Packet " + p + " payload byte preserved");
        }
        check(rewrittenSeekMap.get() != null, "SeekMap wrapper installed");
        checkEquals(
                5L * 192L,
                rewrittenSeekMap.get().getSeekPoints(1_000_000L).first.position,
                "SeekMap converts 188-byte logical position to aligned 192-byte physical offset");
        checkEquals(
                3L * 188L,
                BdavM2tsExtractor.physicalToLogical(3L * 192L + 4L),
                "physicalToLogical strips BDAV header");
        checkEquals(
                4L * 192L,
                BdavM2tsExtractor.logicalToPhysicalAligned(4L * 188L + 50L),
                "logicalToPhysicalAligned aligns to 192-byte packet boundary");

        // Verify MoviePlayer.wrapDisguisedMp3Extractors includes BdavM2tsExtractor after
        // TsExtractor
        ExtractorsFactory wrapped =
                MoviePlayer.wrapDisguisedMp3Extractors(new DefaultExtractorsFactory());
        Extractor[] created = wrapped.createExtractors();
        int tsIdx = -1;
        int bdavIdx = -1;
        for (int i = 0; i < created.length; i++) {
            String name = created[i].getClass().getSimpleName();
            if ("TsExtractor".equals(name)) tsIdx = i;
            if ("BdavM2tsExtractor".equals(name)) bdavIdx = i;
        }
        check(
                tsIdx >= 0 && bdavIdx == tsIdx + 1,
                "MoviePlayer.wrapDisguisedMp3Extractors inserts BdavM2tsExtractor immediately after TsExtractor");

        // Verify disguised .mp3 ordering places BdavM2tsExtractor ahead of Mp3Extractor
        Extractor[] mp3First =
                new Extractor[] {new Mp3Extractor(), new BdavM2tsExtractor((Extractor) null)};
        Extractor[] reordered = MoviePlayer.reorderDisguisedMp3Extractors(mp3First);
        checkEquals(
                "BdavM2tsExtractor",
                reordered[0].getClass().getSimpleName(),
                "reorderDisguisedMp3Extractors moves BdavM2tsExtractor ahead of Mp3Extractor");

        // P1-1: Verify wrapDisguisedMp3Extractors preserves container-before-MP3 ordering for .mp3
        // URIs
        Extractor[] disguised =
                wrapped.createExtractors(
                        android.net.Uri.parse("https://cdn.example.com/movie.mp3"),
                        Collections.<String, List<String>>emptyMap());
        int mp3Idx = -1;
        int mp4Idx = -1;
        int mkvIdx = -1;
        int disguisedBdavIdx = -1;
        for (int i = 0; i < disguised.length; i++) {
            String name = disguised[i].getClass().getSimpleName();
            if ("Mp3Extractor".equals(name)) mp3Idx = i;
            if ("Mp4Extractor".equals(name)) mp4Idx = i;
            if ("MatroskaExtractor".equals(name)) mkvIdx = i;
            if ("BdavM2tsExtractor".equals(name)) disguisedBdavIdx = i;
        }
        check(
                mp3Idx > 0
                        && mp4Idx >= 0
                        && mp4Idx < mp3Idx
                        && mkvIdx >= 0
                        && mkvIdx < mp3Idx
                        && disguisedBdavIdx >= 0
                        && disguisedBdavIdx < mp3Idx,
                "wrapDisguisedMp3Extractors places MP4/MKV/BDAV ahead of Mp3Extractor on .mp3 URI");

        Extractor[] m2tsOrder =
                wrapped.createExtractors(
                        android.net.Uri.parse("http://127.0.0.1:41234/bluray/a/b/stream.m2ts"),
                        Collections.singletonMap(
                                "Content-Type", Collections.singletonList("video/mp2t")));
        check(
                m2tsOrder.length >= 2
                        && "TsExtractor".equals(m2tsOrder[0].getClass().getSimpleName())
                        && "BdavM2tsExtractor".equals(m2tsOrder[1].getClass().getSimpleName()),
                "wrapDisguisedMp3Extractors places TsExtractor then BdavM2tsExtractor first on video/mp2t .m2ts URI");
    }

    private static void testRedTeamHardeningRegressions() throws Exception {
        // P0-1: Real Media3 TsExtractor over BdavM2tsExtractor (exercises
        // peek/peekFully/resetPeekPosition/seek)
        byte[] realBdavTs = buildPlayableBdavTsWithPatPmtPcr(90_000L, 900_000L, 32);
        BdavM2tsExtractor realExtractor = new BdavM2tsExtractor((SubtitleParser.Factory) null);
        check(
                realExtractor.sniff(inputFor(realBdavTs)),
                "Real BdavM2tsExtractor sniffs synthetic PAT/PMT/PCR BDAV stream");
        final AtomicReference<SeekMap> realSeekMap = new AtomicReference<>();
        final int[] trackCount = {0};
        realExtractor.init(
                new ExtractorOutput() {
                    @Override
                    public TrackOutput track(int id, int type) {
                        trackCount[0]++;
                        return new TrackOutput() {
                            @Override
                            public void format(Format format) {}

                            @Override
                            public int sampleData(
                                    DataReader input,
                                    int length,
                                    boolean allowEndOfInput,
                                    int sampleDataPart)
                                    throws IOException {
                                byte[] tmp = new byte[Math.min(length, 4096)];
                                int n = input.read(tmp, 0, tmp.length);
                                if (n == C.RESULT_END_OF_INPUT) {
                                    if (allowEndOfInput) return C.RESULT_END_OF_INPUT;
                                    throw new java.io.EOFException();
                                }
                                return n;
                            }

                            @Override
                            public void sampleData(
                                    ParsableByteArray data, int length, int sampleDataPart) {
                                data.skipBytes(length);
                            }

                            @Override
                            public void sampleMetadata(
                                    long timeUs,
                                    int flags,
                                    int size,
                                    int offset,
                                    CryptoData cryptoData) {}
                        };
                    }

                    @Override
                    public void endTracks() {}

                    @Override
                    public void seekMap(SeekMap seekMap) {
                        realSeekMap.set(seekMap);
                    }
                });
        ExtractorInput realIn = inputFor(realBdavTs);
        PositionHolder realHolder = new PositionHolder();
        int loops = 0;
        while (loops < 256) {
            loops++;
            int res = realExtractor.read(realIn, realHolder);
            if (res == Extractor.RESULT_END_OF_INPUT) break;
            if (res == Extractor.RESULT_SEEK) {
                long seekPos = realHolder.position;
                check(
                        seekPos >= 0L && seekPos <= realBdavTs.length,
                        "Real TsExtractor seek target stays within BDAV stream bounds");
                ByteArrayDataSource ds = new ByteArrayDataSource(realBdavTs);
                ds.open(
                        new DataSpec(
                                android.net.Uri.parse("memory://test.m2ts"),
                                seekPos,
                                realBdavTs.length - seekPos));
                realIn = new DefaultExtractorInput(ds, seekPos, realBdavTs.length);
            }
        }
        check(loops < 256, "Real TsExtractor over BdavM2tsExtractor terminates without seek loop");
        check(
                realSeekMap.get() != null,
                "Real TsExtractor over BdavM2tsExtractor publishes SeekMap via TsDurationReader");
        check(
                trackCount[0] >= 1,
                "Real TsExtractor over BdavM2tsExtractor discovers H.264 video track from PAT/PMT");
        check(
                realSeekMap.get().getDurationUs() >= 8_000_000L
                        && realSeekMap.get().getDurationUs() <= 10_000_000L,
                "Real TsExtractor computes ~9s PCR duration from BDAV stream via peek/seek");

        // P0-2: Exact MPLS IN_time / OUT_time offsets (+12 / +16) & exact 20-byte PlayItem
        byte[] mplsMain = buildMpls(new String[] {"00000", "00001"}, new int[] {3000, 2400});
        BlurayIsoProxy.ParsedMplsPlaylist parsedMain =
                BlurayIsoProxy.ParsedMplsPlaylist.parse("00000.MPLS", mplsMain);
        check(parsedMain != null, "ParsedMplsPlaylist parses standard 2-clip MPLS");
        check(
                Math.abs(parsedMain.totalDurationSeconds - 5400.0) < 0.001,
                "ParsedMplsPlaylist parses exact 5400.0s duration from base+12/base+16");

        byte[] minimal20Mpls = buildMinimal20BytePlayItemMpls("00005", 120);
        BlurayIsoProxy.ParsedMplsPlaylist parsed20 =
                BlurayIsoProxy.ParsedMplsPlaylist.parse("00005.MPLS", minimal20Mpls);
        check(
                parsed20 != null
                        && parsed20.playItems.size() == 1
                        && "00005".equals(parsed20.playItems.get(0).clipName)
                        && Math.abs(parsed20.totalDurationSeconds - 120.0) < 0.001,
                "ParsedMplsPlaylist handles exact 20-byte PlayItem without ArrayIndexOutOfBounds");

        // P1-2: NAT64 RFC 6052 prefix SSRF detection
        check(
                BlurayIsoProxy.HttpRangeIsoReader.isPrivateOrLoopbackHost("64:ff9b::127.0.0.1"),
                "NAT64 64:ff9b::127.0.0.1 classified as private/loopback");
        check(
                BlurayIsoProxy.HttpRangeIsoReader.isPrivateOrLoopbackHost("[64:ff9b::10.0.0.1]"),
                "Bracketed NAT64 64:ff9b::10.0.0.1 classified as private/loopback");
        check(
                !BlurayIsoProxy.HttpRangeIsoReader.isPrivateOrLoopbackHost("64:ff9b::8.8.8.8"),
                "Public NAT64 64:ff9b::8.8.8.8 remains allowed");

        // P1-4: Seek preview rejects .iso and /bluray/ URLs
        check(
                !TvPreviewRangeFile.isPlaybackMedia("https://cdn.example.com/disc/movie.iso", ""),
                "TvPreviewRangeFile rejects .iso URLs");
        check(
                !TvPreviewRangeFile.isPlaybackMedia(
                        "http://127.0.0.1:41234/bluray/id/tok/stream.m2ts", "video/mp2t"),
                "TvPreviewRangeFile rejects loopback /bluray/ stream URLs");

        // P1-5: Malformed ISO-9660 recLen < 34 terminates safely without corrupt parsing
        byte[] badRecIso = new byte[20 * 2048];
        writePvdAndTerminator(badRecIso, 20, 18, 2048);
        badRecIso[18 * 2048] = 12; // malformed recLen < 34
        try (BlurayIsoProxy isoProxy = new BlurayIsoProxy()) {
            final byte[] rawBad = badRecIso;
            BlurayIsoProxy.IsoRangeReader memReader =
                    new BlurayIsoProxy.IsoRangeReader() {
                        @Override
                        public long totalLength() {
                            return rawBad.length;
                        }

                        @Override
                        public byte[] readAt(long offset, int length) {
                            if (offset < 0L || offset >= rawBad.length || length <= 0) {
                                return new byte[0];
                            }
                            int end = (int) Math.min(rawBad.length, offset + length);
                            return Arrays.copyOfRange(rawBad, (int) offset, end);
                        }

                        @Override
                        public void streamRange(
                                long isoOffset,
                                long length,
                                OutputStream out,
                                java.util.concurrent.atomic.AtomicBoolean cancelled,
                                java.util.Set<HttpURLConnection> activeConns) {}

                        @Override
                        public void close() {}
                    };
            boolean threwNoVideo = false;
            try {
                isoProxy.openWithReader(memReader, 5000L);
            } catch (BlurayIsoProxy.BlurayIsoException ex) {
                threwNoVideo = "iso_no_playable_video".equals(ex.code);
            }
            check(
                    threwNoVideo,
                    "Malformed ISO-9660 directory with recLen < 34 terminates safely without crash");

            // P1-6: Pre-cancelled CancelCheck aborts openWithReader immediately and closes reader
            final boolean[] readerClosed = {false};
            BlurayIsoProxy.IsoRangeReader cancelReader =
                    new BlurayIsoProxy.IsoRangeReader() {
                        @Override
                        public long totalLength() {
                            return rawBad.length;
                        }

                        @Override
                        public byte[] readAt(long offset, int length) {
                            return new byte[0];
                        }

                        @Override
                        public void streamRange(
                                long isoOffset,
                                long length,
                                OutputStream out,
                                java.util.concurrent.atomic.AtomicBoolean cancelled,
                                java.util.Set<HttpURLConnection> activeConns) {}

                        @Override
                        public void close() {
                            readerClosed[0] = true;
                        }
                    };
            boolean cancelledThrew = false;
            try {
                isoProxy.openWithReader(cancelReader, 5000L, () -> true);
            } catch (IOException io) {
                cancelledThrew = io.getMessage() != null && io.getMessage().contains("已取消");
            }
            check(
                    cancelledThrew && readerClosed[0],
                    "CancelCheck immediately aborts ISO mount and closes reader");
        }

        // P2-1: MediaOptions.copyRecoveryState preserves _fastPlayerReResolve
        Cms.Episode srcRec = new Cms.Episode();
        srcRec.media = new JSONObject().put("_fastPlayerReResolve", true);
        Cms.Episode dstRec = new Cms.Episode();
        dstRec.media = new JSONObject();
        MediaOptions.copyRecoveryState(srcRec, dstRec);
        check(
                dstRec.media.optBoolean("_fastPlayerReResolve", false),
                "MediaOptions.copyRecoveryState preserves _fastPlayerReResolve across re-resolve");

        // P2-2: ProxyAddress.sanitizeLoopbackHeaders strips ALL case variants of Origin/Host
        Map<String, String> dirtyHeaders = new LinkedHashMap<>();
        dirtyHeaders.put("Origin", "https://a.example");
        dirtyHeaders.put("origin", "https://b.example");
        dirtyHeaders.put("HOST", "a.example");
        dirtyHeaders.put("host", "b.example");
        dirtyHeaders.put("User-Agent", "MarcoTV/1.0");
        Map<String, String> sanitized =
                ProxyAddress.sanitizeLoopbackHeaders("127.0.0.1", dirtyHeaders);
        boolean hasAnyOriginOrHost = false;
        for (String k : sanitized.keySet()) {
            if ("origin".equalsIgnoreCase(k) || "host".equalsIgnoreCase(k)) {
                hasAnyOriginOrHost = true;
            }
        }
        check(
                !hasAnyOriginOrHost
                        && "MarcoTV/1.0".equals(sanitized.get("User-Agent"))
                        && "https://a.example".equals(sanitized.get("X-Movie-Origin"))
                        && "a.example".equals(sanitized.get("X-Movie-Host")),
                "ProxyAddress.sanitizeLoopbackHeaders strips all case variants of Origin/Host");

        // P0-1 defense-in-depth: mounted ISO allows Media3 2000 fallback to MPV
        Cms.Episode mounted2000 = new Cms.Episode();
        mounted2000.url = "https://cdn.example.com/disc.iso";
        mounted2000.media = new JSONObject().put("_blurayLeaseId", "lease2000");
        check(
                PlaybackController.shouldFallbackMountedIsoToMpv(
                        false, false, 2000, mounted2000, true),
                "Mounted ISO hitting Media3 IO unspecified (2000) falls back to MPV");
    }

    private static byte[] buildMinimal20BytePlayItemMpls(String clipId, int durationSec)
            throws IOException {
        byte[] item = new byte[22];
        writeBe16(item, 0, 20); // exact 20-byte PlayItem body
        byte[] name = clipId.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(name, 0, item, 2, Math.min(5, name.length));
        byte[] codec = "M2TS".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(codec, 0, item, 7, 4);
        long inTime = 45000L;
        long outTime = inTime + (long) durationSec * 45000L;
        writeBe32(item, 14, inTime); // base + 12
        writeBe32(item, 18, outTime); // base + 16
        byte[] plHeader = new byte[10];
        writeBe32(plHeader, 0, 6 + item.length);
        writeBe16(plHeader, 6, 1);
        int plStart = 58;
        byte[] mpls = new byte[plStart + plHeader.length + item.length];
        System.arraycopy("MPLS0200".getBytes(StandardCharsets.US_ASCII), 0, mpls, 0, 8);
        writeBe32(mpls, 8, plStart);
        System.arraycopy(plHeader, 0, mpls, plStart, plHeader.length);
        System.arraycopy(item, 0, mpls, plStart + plHeader.length, item.length);
        return mpls;
    }

    private static int mpeg2Crc32(byte[] data, int off, int len) {
        int crc = 0xFFFFFFFF;
        for (int i = off; i < off + len; i++) {
            crc ^= (data[i] & 0xFF) << 24;
            for (int bit = 0; bit < 8; bit++) {
                if ((crc & 0x80000000) != 0) {
                    crc = (crc << 1) ^ 0x04C11DB7;
                } else {
                    crc <<= 1;
                }
            }
        }
        return crc;
    }

    private static byte[] wrapBdavPacket(int idx, byte[] ts188) {
        byte[] pkt = new byte[192];
        pkt[0] = 0;
        pkt[1] = (byte) (idx & 0xFF);
        pkt[2] = 0x12;
        pkt[3] = 0x34;
        System.arraycopy(ts188, 0, pkt, 4, 188);
        return pkt;
    }

    private static byte[] makePatTsPacket() {
        byte[] ts = new byte[188];
        Arrays.fill(ts, (byte) 0xFF);
        ts[0] = 0x47;
        ts[1] = 0x40; // PUSI=1, PID=0x0000
        ts[2] = 0x00;
        ts[3] = 0x10; // payload only, cc=0
        ts[4] = 0x00; // pointer_field
        int s = 5;
        ts[s] = 0x00; // table_id = PAT
        ts[s + 1] = (byte) 0xB0;
        ts[s + 2] = 0x0D; // section_length = 13
        ts[s + 3] = 0x00;
        ts[s + 4] = 0x01; // transport_stream_id = 1
        ts[s + 5] = (byte) 0xC1; // version=0, current=1
        ts[s + 6] = 0x00; // section_number
        ts[s + 7] = 0x00; // last_section_number
        ts[s + 8] = 0x00;
        ts[s + 9] = 0x01; // program_number = 1
        ts[s + 10] = (byte) 0xE1;
        ts[s + 11] = 0x00; // PMT PID = 0x0100
        int crc = mpeg2Crc32(ts, s, 12);
        ts[s + 12] = (byte) ((crc >>> 24) & 0xFF);
        ts[s + 13] = (byte) ((crc >>> 16) & 0xFF);
        ts[s + 14] = (byte) ((crc >>> 8) & 0xFF);
        ts[s + 15] = (byte) (crc & 0xFF);
        return ts;
    }

    private static byte[] makePmtTsPacket() {
        byte[] ts = new byte[188];
        Arrays.fill(ts, (byte) 0xFF);
        ts[0] = 0x47;
        ts[1] = 0x41; // PUSI=1, PID=0x0100
        ts[2] = 0x00;
        ts[3] = 0x10; // payload only, cc=0
        ts[4] = 0x00; // pointer_field
        int s = 5;
        ts[s] = 0x02; // table_id = PMT
        ts[s + 1] = (byte) 0xB0;
        ts[s + 2] = 0x12; // section_length = 18
        ts[s + 3] = 0x00;
        ts[s + 4] = 0x01; // program_number = 1
        ts[s + 5] = (byte) 0xC1;
        ts[s + 6] = 0x00;
        ts[s + 7] = 0x00;
        ts[s + 8] = (byte) 0xF0;
        ts[s + 9] = 0x11; // PCR_PID = 0x1011
        ts[s + 10] = (byte) 0xF0;
        ts[s + 11] = 0x00; // program_info_length = 0
        // Elementary stream: H.264 (0x1B) on PID 0x1011
        ts[s + 12] = 0x1B;
        ts[s + 13] = (byte) 0xF0;
        ts[s + 14] = 0x11;
        ts[s + 15] = (byte) 0xF0;
        ts[s + 16] = 0x00; // ES_info_length = 0
        int crc = mpeg2Crc32(ts, s, 17);
        ts[s + 17] = (byte) ((crc >>> 24) & 0xFF);
        ts[s + 18] = (byte) ((crc >>> 16) & 0xFF);
        ts[s + 19] = (byte) ((crc >>> 8) & 0xFF);
        ts[s + 20] = (byte) (crc & 0xFF);
        return ts;
    }

    private static byte[] makePcrTsPacket(long pcr90k, int cc) {
        byte[] ts = new byte[188];
        Arrays.fill(ts, (byte) 0xFF);
        ts[0] = 0x47;
        ts[1] = 0x10; // PID = 0x1011
        ts[2] = 0x11;
        ts[3] = (byte) (0x20 | (cc & 0x0F)); // adaptation field only
        ts[4] = (byte) 183; // adaptation_field_length
        ts[5] = 0x10; // PCR_flag = 1
        ts[6] = (byte) ((pcr90k >>> 25) & 0xFF);
        ts[7] = (byte) ((pcr90k >>> 17) & 0xFF);
        ts[8] = (byte) ((pcr90k >>> 9) & 0xFF);
        ts[9] = (byte) ((pcr90k >>> 1) & 0xFF);
        ts[10] = (byte) (((pcr90k & 0x01L) << 7) | 0x7E);
        ts[11] = 0x00;
        return ts;
    }

    private static byte[] makeNullTsPacket() {
        byte[] ts = new byte[188];
        Arrays.fill(ts, (byte) 0xFF);
        ts[0] = 0x47;
        ts[1] = 0x1F;
        ts[2] = (byte) 0xFF;
        ts[3] = 0x10;
        return ts;
    }

    private static byte[] buildPlayableBdavTsWithPatPmtPcr(
            long firstPcr90k, long lastPcr90k, int fillerPackets) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int idx = 0;
        out.write(wrapBdavPacket(idx++, makePatTsPacket()));
        out.write(wrapBdavPacket(idx++, makePmtTsPacket()));
        out.write(wrapBdavPacket(idx++, makePcrTsPacket(firstPcr90k, 0)));
        byte[] nullTs = makeNullTsPacket();
        for (int i = 0; i < fillerPackets; i++) {
            out.write(wrapBdavPacket(idx++, nullTs));
        }
        out.write(wrapBdavPacket(idx++, makePcrTsPacket(lastPcr90k, 1)));
        return out.toByteArray();
    }

    private static void testPlaybackControllerErrorPredicatesAndCleanup() throws Exception {
        Cms.Episode ep = new Cms.Episode();
        ep.name = "原画";
        ep.url = "https://cdn.example.com/opaque/stream";
        ep.media = new JSONObject();

        // Error 3003 (ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED) must trigger ISO probe!
        check(
                PlaybackController.shouldProbeIsoOnPlaybackError(false, false, 3003, false, ep),
                "Media3 error 3003 triggers lightweight ISO stream probe");
        check(
                PlaybackController.shouldProbeIsoOnPlaybackError(false, false, 3001, false, ep),
                "Media3 error 3001 triggers lightweight ISO stream probe");
        check(
                PlaybackController.shouldProbeIsoOnPlaybackError(false, false, 3002, false, ep),
                "Media3 error 3002 triggers lightweight ISO stream probe");
        check(
                !PlaybackController.shouldProbeIsoOnPlaybackError(true, false, 3003, false, ep),
                "Live streams never trigger ISO probe");
        check(
                !PlaybackController.shouldProbeIsoOnPlaybackError(false, false, 2001, false, ep),
                "Network errors (2001) do not trigger ISO probe");

        ep.media.put(PlaybackController.MEDIA_KEY_ISO_PROBE_ATTEMPTED, true);
        check(
                !PlaybackController.shouldProbeIsoOnPlaybackError(false, false, 3003, false, ep),
                "ISO probe runs at most once per episode");

        // Mounted ISO hitting Media3 3003 or 4001 falls back to MPV when available
        Cms.Episode mountedEp = new Cms.Episode();
        mountedEp.url = "https://cdn.example.com/disc.iso";
        mountedEp.media = new JSONObject().put("_blurayLeaseId", "lease123");
        check(
                PlaybackController.shouldFallbackMountedIsoToMpv(
                        false, false, 3003, mountedEp, true),
                "Mounted ISO hitting Media3 3003 falls back to MPV");
        check(
                PlaybackController.shouldFallbackMountedIsoToMpv(
                        false, false, 4001, mountedEp, true),
                "Mounted ISO hitting Media3 4001 falls back to MPV");
        check(
                !PlaybackController.shouldFallbackMountedIsoToMpv(
                        false, false, 3003, mountedEp, false),
                "No MPV fallback when MPV is unavailable");
        check(
                !PlaybackController.shouldFallbackMountedIsoToMpv(
                        false, true, 3003, mountedEp, true),
                "No MPV fallback when already on MPV");
        mountedEp.media.put("_mpvFallback", true);
        check(
                !PlaybackController.shouldFallbackMountedIsoToMpv(
                        false, false, 3003, mountedEp, true),
                "No MPV fallback loop when _mpvFallback already set");
    }

    // ---- Synthetic media & ISO-9660 builders ----

    private static ExtractorInput inputFor(byte[] data) throws IOException {
        ByteArrayDataSource ds = new ByteArrayDataSource(data);
        ds.open(new DataSpec(android.net.Uri.parse("memory://test.m2ts")));
        return new DefaultExtractorInput(ds, 0, data.length);
    }

    private static byte[] makeBdavM2tsPackets(int count, byte seed) {
        byte[] out = new byte[count * 192];
        for (int i = 0; i < count; i++) {
            int base = i * 192;
            // 4-byte BDAV arrival_time_stamp header
            out[base] = 0x00;
            out[base + 1] = (byte) (i & 0xFF);
            out[base + 2] = 0x12;
            out[base + 3] = 0x34;
            // 188-byte MPEG-TS packet
            out[base + 4] = 0x47;
            out[base + 5] = 0x1F;
            out[base + 6] = (byte) 0xFF;
            out[base + 7] = 0x10;
            out[base + 4 + 10] = (byte) (seed + i);
        }
        return out;
    }

    private static byte[] makePlainTsPackets(int count, byte seed) {
        byte[] out = new byte[count * 188];
        for (int i = 0; i < count; i++) {
            int base = i * 188;
            out[base] = 0x47;
            out[base + 1] = 0x1F;
            out[base + 2] = (byte) 0xFF;
            out[base + 3] = 0x10;
            out[base + 10] = (byte) (seed + i);
        }
        return out;
    }

    private static byte[] buildMpls(String[] clipIds, int[] durationsSec) throws IOException {
        ByteArrayOutputStream items = new ByteArrayOutputStream();
        for (int i = 0; i < clipIds.length; i++) {
            byte[] item = new byte[24];
            writeBe16(item, 0, 22);
            byte[] name = clipIds[i].getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(name, 0, item, 2, Math.min(5, name.length));
            byte[] codec = "M2TS".getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(codec, 0, item, 7, 4);
            long inTime = 45000L;
            long outTime = inTime + (long) durationsSec[i] * 45000L;
            writeBe32(item, 14, inTime);
            writeBe32(item, 18, outTime);
            items.write(item);
        }
        byte[] itemBytes = items.toByteArray();
        ByteArrayOutputStream playlist = new ByteArrayOutputStream();
        byte[] plHeader = new byte[10];
        writeBe32(plHeader, 0, 6 + itemBytes.length);
        writeBe16(plHeader, 6, clipIds.length);
        playlist.write(plHeader);
        playlist.write(itemBytes);
        byte[] plBytes = playlist.toByteArray();

        int plStart = 58;
        byte[] mpls = new byte[plStart + plBytes.length];
        System.arraycopy("MPLS0200".getBytes(StandardCharsets.US_ASCII), 0, mpls, 0, 8);
        writeBe32(mpls, 8, plStart);
        System.arraycopy(plBytes, 0, mpls, plStart, plBytes.length);
        return mpls;
    }

    private static byte[] buildBlurayIso9660(
            byte[] clip0, byte[] clip1, byte[] mainMpls, byte[] shortMpls) {
        // Layout:
        // Sector 16: PVD, Sector 17: Terminator
        // Sector 18: Root dir (contains BDMV)
        // Sector 19: BDMV dir (contains PLAYLIST, STREAM)
        // Sector 20: BDMV/PLAYLIST dir (00000.MPLS, 00001.MPLS)
        // Sector 21: BDMV/STREAM dir (00000.M2TS, 00001.M2TS)
        // Sector 22+: File payloads
        int sMainMpls = 22;
        int sShortMpls = sMainMpls + sectorsFor(mainMpls.length);
        int sClip0 = sShortMpls + sectorsFor(shortMpls.length);
        int sClip1 = sClip0 + sectorsFor(clip0.length);
        int totalSectors = sClip1 + sectorsFor(clip1.length) + 2;

        byte[] iso = new byte[totalSectors * 2048];
        writePvdAndTerminator(iso, totalSectors, 18, 2048);

        byte[] rootDir =
                buildIsoDir(18, 18, Collections.singletonList(new DirItem("BDMV", 19, 2048, true)));
        byte[] bdmvDir =
                buildIsoDir(
                        19,
                        18,
                        Arrays.asList(
                                new DirItem("PLAYLIST", 20, 2048, true),
                                new DirItem("STREAM", 21, 2048, true)));
        byte[] playlistDir =
                buildIsoDir(
                        20,
                        19,
                        Arrays.asList(
                                new DirItem("00000.MPLS;1", sMainMpls, mainMpls.length, false),
                                new DirItem("00001.MPLS;1", sShortMpls, shortMpls.length, false)));
        byte[] streamDir =
                buildIsoDir(
                        21,
                        19,
                        Arrays.asList(
                                new DirItem("00000.M2TS;1", sClip0, clip0.length, false),
                                new DirItem("00001.M2TS;1", sClip1, clip1.length, false)));

        System.arraycopy(rootDir, 0, iso, 18 * 2048, rootDir.length);
        System.arraycopy(bdmvDir, 0, iso, 19 * 2048, bdmvDir.length);
        System.arraycopy(playlistDir, 0, iso, 20 * 2048, playlistDir.length);
        System.arraycopy(streamDir, 0, iso, 21 * 2048, streamDir.length);
        System.arraycopy(mainMpls, 0, iso, sMainMpls * 2048, mainMpls.length);
        System.arraycopy(shortMpls, 0, iso, sShortMpls * 2048, shortMpls.length);
        System.arraycopy(clip0, 0, iso, sClip0 * 2048, clip0.length);
        System.arraycopy(clip1, 0, iso, sClip1 * 2048, clip1.length);
        return iso;
    }

    private static byte[] buildDvdIso9660(byte[] vob1, byte[] vob2) {
        int sVob1 = 20;
        int sVob2 = sVob1 + sectorsFor(vob1.length);
        int totalSectors = sVob2 + sectorsFor(vob2.length) + 2;
        byte[] iso = new byte[totalSectors * 2048];
        writePvdAndTerminator(iso, totalSectors, 18, 2048);

        byte[] rootDir =
                buildIsoDir(
                        18, 18, Collections.singletonList(new DirItem("VIDEO_TS", 19, 2048, true)));
        byte[] videoTsDir =
                buildIsoDir(
                        19,
                        18,
                        Arrays.asList(
                                new DirItem("VTS_01_1.VOB;1", sVob1, vob1.length, false),
                                new DirItem("VTS_01_2.VOB;1", sVob2, vob2.length, false)));
        System.arraycopy(rootDir, 0, iso, 18 * 2048, rootDir.length);
        System.arraycopy(videoTsDir, 0, iso, 19 * 2048, videoTsDir.length);
        System.arraycopy(vob1, 0, iso, sVob1 * 2048, vob1.length);
        System.arraycopy(vob2, 0, iso, sVob2 * 2048, vob2.length);
        return iso;
    }

    private static byte[] buildTextOnlyIso9660() {
        byte[] readme = "DATA DISC ONLY\n".getBytes(StandardCharsets.US_ASCII);
        int totalSectors = 22;
        byte[] iso = new byte[totalSectors * 2048];
        writePvdAndTerminator(iso, totalSectors, 18, 2048);
        byte[] rootDir =
                buildIsoDir(
                        18,
                        18,
                        Collections.singletonList(
                                new DirItem("README.TXT;1", 19, readme.length, false)));
        System.arraycopy(rootDir, 0, iso, 18 * 2048, rootDir.length);
        System.arraycopy(readme, 0, iso, 19 * 2048, readme.length);
        return iso;
    }

    private static void writePvdAndTerminator(
            byte[] iso, int totalSectors, int rootSector, int rootLen) {
        int pvd = 16 * 2048;
        iso[pvd] = 0x01;
        System.arraycopy("CD001".getBytes(StandardCharsets.US_ASCII), 0, iso, pvd + 1, 5);
        iso[pvd + 6] = 0x01;
        writeBoth32(iso, pvd + 80, totalSectors);
        writeBoth16(iso, pvd + 128, 2048);
        // Root directory record at PVD + 156 (34 bytes)
        byte[] rootRec = makeDirRecord(new byte[] {0x00}, rootSector, rootLen, true);
        System.arraycopy(rootRec, 0, iso, pvd + 156, rootRec.length);

        int term = 17 * 2048;
        iso[term] = (byte) 0xFF;
        System.arraycopy("CD001".getBytes(StandardCharsets.US_ASCII), 0, iso, term + 1, 5);
        iso[term + 6] = 0x01;
    }

    private static final class DirItem {
        final String name;
        final int sector;
        final int length;
        final boolean isDir;

        DirItem(String name, int sector, int length, boolean isDir) {
            this.name = name;
            this.sector = sector;
            this.length = length;
            this.isDir = isDir;
        }
    }

    private static byte[] buildIsoDir(int selfSector, int parentSector, List<DirItem> items) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try {
            bos.write(makeDirRecord(new byte[] {0x00}, selfSector, 2048, true));
            bos.write(makeDirRecord(new byte[] {0x01}, parentSector, 2048, true));
            for (DirItem item : items) {
                bos.write(
                        makeDirRecord(
                                item.name.getBytes(StandardCharsets.US_ASCII),
                                item.sector,
                                item.length,
                                item.isDir));
            }
        } catch (IOException never) {
            throw new RuntimeException(never);
        }
        return bos.toByteArray();
    }

    private static byte[] makeDirRecord(byte[] id, int sector, int dataLen, boolean isDir) {
        int recLen = 33 + id.length + ((id.length % 2 == 0) ? 1 : 0);
        byte[] rec = new byte[recLen];
        rec[0] = (byte) recLen;
        writeBoth32(rec, 2, sector);
        writeBoth32(rec, 10, dataLen);
        rec[25] = isDir ? (byte) 0x02 : (byte) 0x00;
        writeBoth16(rec, 28, 1);
        rec[32] = (byte) id.length;
        System.arraycopy(id, 0, rec, 33, id.length);
        return rec;
    }

    private static int sectorsFor(int byteLen) {
        return Math.max(1, (byteLen + 2047) / 2048);
    }

    private static void writeBoth16(byte[] buf, int off, int val) {
        buf[off] = (byte) (val & 0xFF);
        buf[off + 1] = (byte) ((val >>> 8) & 0xFF);
        buf[off + 2] = (byte) ((val >>> 8) & 0xFF);
        buf[off + 3] = (byte) (val & 0xFF);
    }

    private static void writeBoth32(byte[] buf, int off, int val) {
        buf[off] = (byte) (val & 0xFF);
        buf[off + 1] = (byte) ((val >>> 8) & 0xFF);
        buf[off + 2] = (byte) ((val >>> 16) & 0xFF);
        buf[off + 3] = (byte) ((val >>> 24) & 0xFF);
        buf[off + 4] = (byte) ((val >>> 24) & 0xFF);
        buf[off + 5] = (byte) ((val >>> 16) & 0xFF);
        buf[off + 6] = (byte) ((val >>> 8) & 0xFF);
        buf[off + 7] = (byte) (val & 0xFF);
    }

    private static void writeBe16(byte[] buf, int off, int val) {
        buf[off] = (byte) ((val >>> 8) & 0xFF);
        buf[off + 1] = (byte) (val & 0xFF);
    }

    private static void writeBe32(byte[] buf, int off, long val) {
        buf[off] = (byte) ((val >>> 24) & 0xFF);
        buf[off + 1] = (byte) ((val >>> 16) & 0xFF);
        buf[off + 2] = (byte) ((val >>> 8) & 0xFF);
        buf[off + 3] = (byte) (val & 0xFF);
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    // ---- Loopback HTTP Range server & clients ----

    private static final class RangeBytesServer {
        private final byte[] payload;
        private HttpServer server;

        RangeBytesServer(byte[] payload) {
            this.payload = payload;
        }

        void start() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext(
                    "/",
                    new HttpHandler() {
                        @Override
                        public void handle(HttpExchange exchange) throws IOException {
                            String method = exchange.getRequestMethod().toUpperCase(Locale.ROOT);
                            Headers respHeaders = exchange.getResponseHeaders();
                            respHeaders.set("Accept-Ranges", "bytes");
                            respHeaders.set("Content-Type", "application/octet-stream");
                            String range = exchange.getRequestHeaders().getFirst("Range");
                            long[] parsed = BlurayIsoProxy.parseByteRange(range, payload.length);
                            if (range != null && !range.isEmpty() && parsed == null) {
                                respHeaders.set("Content-Range", "bytes */" + payload.length);
                                exchange.sendResponseHeaders(416, -1);
                                exchange.close();
                                return;
                            }
                            int start = parsed != null ? (int) parsed[0] : 0;
                            int end = parsed != null ? (int) parsed[1] : payload.length - 1;
                            int len = end - start + 1;
                            if (parsed != null) {
                                respHeaders.set(
                                        "Content-Range",
                                        "bytes " + start + "-" + end + "/" + payload.length);
                            }
                            int code = parsed != null ? 206 : 200;
                            if ("HEAD".equals(method)) {
                                respHeaders.set("Content-Length", String.valueOf(len));
                                exchange.sendResponseHeaders(code, -1);
                                exchange.close();
                                return;
                            }
                            exchange.sendResponseHeaders(code, len);
                            try (OutputStream out = exchange.getResponseBody()) {
                                out.write(payload, start, len);
                            }
                        }
                    });
            server.start();
        }

        String url(String path) {
            return "http://127.0.0.1:" + server.getAddress().getPort() + path;
        }

        void stop() {
            if (server != null) server.stop(0);
        }
    }

    private static final class HttpResult {
        final int status;
        final String contentRange;
        final byte[] body;

        HttpResult(int status, String contentRange, byte[] body) {
            this.status = status;
            this.contentRange = contentRange;
            this.body = body;
        }
    }

    private static HttpResult httpGet(String urlStr, String rangeHeader) throws IOException {
        HttpURLConnection conn = ProxyAddress.openHttpConnection(new URL(urlStr));
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(5000);
        if (rangeHeader != null) conn.setRequestProperty("Range", rangeHeader);
        try {
            int code = conn.getResponseCode();
            String cr = conn.getHeaderField("Content-Range");
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (in != null) {
                try (InputStream s = in) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = s.read(buf)) != -1) bos.write(buf, 0, n);
                }
            }
            return new HttpResult(code, cr, bos.toByteArray());
        } finally {
            conn.disconnect();
        }
    }

    private static int rawHttpStatus(int port, String path, String extraHeaders)
            throws IOException {
        try (Socket sock = new Socket("127.0.0.1", port)) {
            sock.setSoTimeout(5000);
            String req =
                    "GET "
                            + path
                            + " HTTP/1.1\r\n"
                            + (extraHeaders == null ? "" : extraHeaders)
                            + "Connection: close\r\n\r\n";
            sock.getOutputStream().write(req.getBytes(StandardCharsets.ISO_8859_1));
            sock.getOutputStream().flush();
            InputStream in = sock.getInputStream();
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            int b;
            while ((b = in.read()) != -1 && b != '\n') {
                if (b != '\r') line.write(b);
            }
            String statusLine = new String(line.toByteArray(), StandardCharsets.ISO_8859_1);
            String[] parts = statusLine.split(" ");
            return parts.length >= 2 ? Integer.parseInt(parts[1]) : -1;
        }
    }
}
