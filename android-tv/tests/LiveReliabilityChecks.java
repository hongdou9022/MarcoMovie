package com.cloud.movie.tv;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;
import org.json.JSONArray;
import org.json.JSONObject;

public final class LiveReliabilityChecks {
    private static int checks;

    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            if ("bad-payload".equals(args[0])) perChannelBadPayloadCanRetry();
            if ("request-headers".equals(args[0])) equivalentRequestHeaders();
            if ("channel-candidates".equals(args[0])) channelCandidateIsolation();
            return;
        }
        doubleDigitGuideAliases();
        commaGuideUrls();
        lineMemoryAndWrapping();
        pauseAndStablePlayback();
        sharedGuideRequests();
        guideFailureAndReplacement();
        epgDiskAndTruncation();
        epgRequestCacheIsolation();
        perChannelHeaderIsolation();
        perChannelFailureCanRetry();
        perChannelBadPayloadCanRetry();
        equivalentRequestHeaders();
        channelCandidateIsolation();
        System.out.println(
                "PASS "
                        + checks
                        + " TV live reliability checks: retries, preferences, XMLTV and DIYP recovery");
    }

    private static void doubleDigitGuideAliases() throws Exception {
        String[] names = {"十", "十一", "十二", "十三", "十四", "十五", "十六", "十七"};
        long now = Instant.parse("2026-12-11T11:00:00Z").toEpochMilli();
        for (int number = 10; number <= 17; number++) {
            String name = "CCTV-" + number;
            String xml =
                    "<tv><channel id=\""
                            + number
                            + "\"><display-name>中央"
                            + names[number - 10]
                            + "套</display-name></channel><programme channel=\""
                            + number
                            + "\" start=\"20261211100000 +0000\" stop=\"20261211120000 +0000\">"
                            + "<title>节目</title></programme></tv>";
            LiveEpgService.Guide guide =
                    LiveEpgService.parseXmltv(xml.getBytes(StandardCharsets.UTF_8), now);
            LiveCatalog.Channel row =
                    LiveCatalog.parse(
                                    "#EXTM3U\n#EXTINF:-1 tvg-id=\""
                                            + number
                                            + "\","
                                            + name
                                            + "\nstream.ts",
                                    null,
                                    java.util.Collections.emptyMap())
                            .groups
                            .get(0)
                            .channels
                            .get(0);
            check(
                    guide.currentProgram(row.id, "", row.name, now) != null
                            && guide.currentProgram("", "", row.name, now) != null,
                    "TV Chinese channel alias matches " + name + " with and without ID");
            check(
                    guide.currentProgram(row.id, "", "CCTV-1", now) == null
                            && guide.currentProgram(row.id, "", "CCTV-" + (number - 1), now)
                                    == null,
                    "TV rejects numeric ID conflicts for " + name);
        }
    }

    private static void commaGuideUrls() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/g",
                exchange -> {
                    try {
                        if (!"channels=1,2".equals(exchange.getRequestURI().getRawQuery())) {
                            exchange.sendResponseHeaders(400, -1);
                            return;
                        }
                        byte[] guide =
                                ("<tv><programme channel=\"1\" start=\"20261211100000 +0000\">"
                                                + "<title>节目</title></programme></tv>")
                                        .getBytes(StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(200, guide.length);
                        exchange.getResponseBody().write(guide);
                    } finally {
                        exchange.close();
                    }
                });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
            String single = base + "g?channels=1,2";
            String second = base + "a,b.xml";
            check(
                    single.equals(LiveEpgService.firstEpgUrl(null, single)),
                    "TV keeps comma inside user URL");
            check(
                    (single + "," + second)
                            .equals(
                                    LiveEpgService.normalizeEpgUrlForStorage(
                                            single + ", " + second)),
                    "TV storage preserves comma queries and paths across multiple mirrors");
            LiveCatalog.Catalog list = new LiveCatalog.Catalog();
            list.origin = base;
            list.options.put("url-tvg", "./g?channels=1,2,./a,b.xml");
            check(
                    LiveEpgService.candidateEpgUrls(list, "")
                            .equals(java.util.Arrays.asList(single, second)),
                    "TV resolves complete relative URLs with literal commas");
            long now = Instant.parse("2026-12-11T11:00:00Z").toEpochMilli();
            LiveEpgService.Guide loaded =
                    LiveEpgService.refresh(single, java.util.Collections.emptyMap(), null, now);
            check(
                    !loaded.isEmpty() && LiveEpgService.peekMemoryCached(single, now) == loaded,
                    "TV sends the original channel query and can look up its guide");
            check(
                    LiveEpgService.peekMemoryCached(base + "g?channels=1", now) == null,
                    "TV cannot share the guide with the shorter query");
        } finally {
            server.stop(0);
        }
    }

    private static void lineMemoryAndWrapping() throws Exception {
        LiveCatalog.Stream web = new LiveCatalog.Stream();
        web.url = "webview://http://127.0.0.1/page";
        LiveCatalog.Stream direct = new LiveCatalog.Stream();
        direct.url = "http://127.0.0.1/stream.m3u8";
        LiveCatalog.Stream multicast = new LiveCatalog.Stream();
        multicast.url = "udp://239.1.2.3:4000";
        java.util.List<LiveQualityPolicy.QualityLine> playable =
                LiveQualityPolicy.qualityLines(
                        java.util.Arrays.asList(web, multicast, direct), "", url -> url);
        check(
                playable.size() == 1 && playable.get(0).stream == direct,
                "direct line indexes stay independent of WebView and unsupported multicast");
        java.util.List<LiveQualityPolicy.QualityLine> webOnly =
                LiveQualityPolicy.qualityLines(
                        java.util.Arrays.asList(web, multicast), "", url -> url);
        check(
                webOnly.size() == 1 && webOnly.get(0).stream == web,
                "WebView lines participate in retries when a channel has no direct lines");
        JSONObject media = new JSONObject();
        JSONArray lines = new JSONArray();
        for (int i = 0; i < 3; i++) {
            lines.put(new JSONObject().put("url", "http://127.0.0.1/line" + i));
        }
        media.put("qualities", lines).put("_qualityIdx", 2);
        JSONArray tried = new JSONArray().put(2);
        check(
                LiveQualityPolicy.nextUntriedQuality(lines, 2, tried) == 0,
                "last line wraps to first");
        tried.put(0);
        check(
                LiveQualityPolicy.nextUntriedQuality(lines, 0, tried) == 1,
                "second failure takes only untried line");
        check(
                LiveQualityPolicy.liveStartupTimeout(media) == 7500L,
                "startup window when a fallback remains");
        media.put("_liveTried", tried).put("_qualityIdx", 1);
        check(
                LiveQualityPolicy.liveStartupTimeout(media) == 15000L,
                "last untried line gets a full startup window");
        JSONObject preferred =
                new JSONObject()
                        .put("qualities", lines)
                        .put("_qualityIdx", 1)
                        .put("_livePreferredStart", true);
        check(
                LiveQualityPolicy.nextLiveQuality(preferred) == 0,
                "restored line falls back to the top-ranked alternative");
        tried.put(1);
        check(
                LiveQualityPolicy.nextUntriedQuality(lines, 1, tried) == -1,
                "exhaustion terminates without another wrap");
        JSONObject unknown = new JSONObject().put("qualities", lines).put("_qualityIdx", -1);
        check(
                LiveQualityPolicy.nextLiveQuality(unknown) == 0,
                "unknown line starts at the first candidate");
        unknown.put("_liveTried", new JSONArray().put(0).put(1));
        check(
                LiveQualityPolicy.nextLiveQuality(unknown) == 2,
                "unknown line can reach the final candidate");
        check(
                LiveQualityPolicy.nextLiveQuality(
                                        new JSONObject()
                                                .put(
                                                        "qualities",
                                                        new JSONArray().put(lines.get(0))))
                                == 0
                        && "—".equals(LiveQualityPolicy.lineNumberLabel(-1))
                        && "1".equals(LiveQualityPolicy.lineNumberLabel(0)),
                "a single candidate can be tried and the unknown label never reports line one");

        Map<String, String> preferences = new HashMap<>();
        LiveLineMemory.Store store =
                new LiveLineMemory.Store() {
                    @Override
                    public String read(String key) {
                        return preferences.getOrDefault(key, "");
                    }

                    @Override
                    public void write(String key, String value) {
                        preferences.put(key, value);
                    }
                };
        LiveLineMemory memory = new LiveLineMemory(store);
        check(
                !memory.autoPlayLastChannel() && !memory.reverseSteps(),
                "live settings have safe defaults");
        memory.rememberChannel("subscription-a", "channel-a");
        memory.rememberChannel("subscription-b", "channel-b");
        memory.rememberStream("channel-a", "preferred-a");
        memory.reverseSteps(true);
        memory.autoPlayLastChannel(true);
        LiveLineMemory reopened = new LiveLineMemory(store);
        check(
                "channel-a".equals(reopened.lastChannel("subscription-a"))
                        && "channel-b".equals(reopened.lastChannel("subscription-b")),
                "last channel is scoped to each source");
        check(
                "preferred-a".equals(reopened.preferredStream("channel-a"))
                        && reopened.preferredStream("channel-b").isEmpty(),
                "manual stream memory is scoped by channel");
        check(
                reopened.reverseSteps() && reopened.autoPlayLastChannel(),
                "live settings survive reopening");
    }

    private static void pauseAndStablePlayback() {
        LiveRecoveryClock clock = new LiveRecoveryClock();
        clock.start(1_000L, 7_500L);
        clock.playIntent(false, 2_000L);
        check(clock.startupDelay(22_000L) < 0, "startup cannot expire during intentional pause");
        clock.playIntent(true, 22_000L);
        check(clock.startupDelay(22_000L) == 6_500L, "resume keeps the unused startup budget");
        clock.ready(23_000L);
        check(
                clock.startupDelay(23_000L) < 0
                        && clock.stableDelay(52_999L) == 1L
                        && clock.stableDelay(53_000L) == 0L,
                "a rendered line earns a reset only after 30 stable seconds");
        clock.buffering(true, 30_000L);
        check(
                clock.stableDelay(32_000L) < 0 && clock.bufferDelay(32_000L) == 10_000L,
                "buffering cancels stable time and arms recovery");
        clock.playIntent(false, 35_000L);
        check(
                clock.bufferDelay(55_000L) < 0,
                "a stalled but paused line cannot reconnect by itself");
        clock.playIntent(true, 55_000L);
        check(
                clock.bufferDelay(55_000L) == 12_000L && clock.bufferDelay(67_000L) == 0L,
                "resume requires a new 12-second continuous stall");
        clock.buffering(false, 67_000L);
        check(
                clock.stableDelay(96_000L) == 1_000L && clock.bufferDelay(96_000L) < 0,
                "recovering starts a fresh stability window");
    }

    private static void sharedGuideRequests() {
        LiveEpgService.Flights requests = new LiveEpgService.Flights();
        String url = "http://127.0.0.1/guide.xml";
        LiveEpgService.Request first =
                new LiveEpgService.Request(url, java.util.Collections.emptyMap(), null);
        LiveEpgService.Request same =
                new LiveEpgService.Request(url, java.util.Collections.emptyMap(), null);
        LiveEpgService.Request other =
                new LiveEpgService.Request(
                        url,
                        java.util.Collections.singletonMap("Referer", "http://127.0.0.1/source"),
                        null);
        AtomicInteger disk = new AtomicInteger();
        AtomicInteger finished = new AtomicInteger();
        LiveEpgService.Flights.Subscriber subscriber =
                (guide, complete) -> {
                    if (complete) finished.incrementAndGet();
                    else disk.incrementAndGet();
                };
        check(
                requests.join(first, subscriber)
                        && !requests.join(same, subscriber)
                        && requests.join(other, subscriber),
                "identical XMLTV requests coalesce, source headers isolate others");
        requests.publish(first, new LiveEpgService.Guide(), false);
        check(
                !requests.join(same, subscriber) && disk.get() == 3,
                "a session joining late can immediately use the shared disk snapshot");
        requests.publish(first, null, true);
        check(finished.get() == 3, "failure publishes once to each waiting session");
        check(requests.join(same, subscriber), "failure releases the flight so it can be retried");
    }

    private static void guideFailureAndReplacement() {
        Map<String, String> headers = java.util.Collections.emptyMap();
        LiveEpgService.Request first =
                new LiveEpgService.Request("http://127.0.0.1/a", headers, null);
        LiveEpgService.Request next =
                new LiveEpgService.Request("http://127.0.0.1/b", headers, null);
        LiveEpgService.Flights flights = new LiveEpgService.Flights();
        AtomicInteger terminal = new AtomicInteger();
        flights.join(
                first,
                (guide, complete) -> {
                    if (complete && guide == null) terminal.incrementAndGet();
                });
        AtomicInteger refreshes = new AtomicInteger();
        LiveEpgService.loadGuide(
                () -> {
                    throw new IllegalStateException("disk");
                },
                () -> {
                    refreshes.incrementAndGet();
                    throw new IllegalArgumentException("parser");
                },
                (guide, complete) -> flights.publish(first, guide, complete));
        check(
                refreshes.get() == 1
                        && terminal.get() == 1
                        && flights.join(first, (guide, complete) -> {}),
                "exceptions leave exactly one terminal result and release the flight for retry");

        LiveSession session = new LiveSession(null, new LiveCatalog.Catalog());
        AtomicInteger superseded = new AtomicInteger();
        session.beginEpgRequest(
                first,
                (guide, update) -> {
                    if (guide == null && update == LiveSession.EpgUpdate.SUPERSEDED)
                        superseded.incrementAndGet();
                });
        session.addEpgListener(
                (guide, update) -> {
                    if (guide == null && update == LiveSession.EpgUpdate.SUPERSEDED)
                        superseded.incrementAndGet();
                });
        AtomicInteger completed = new AtomicInteger();
        session.beginEpgRequest(
                next,
                (guide, update) -> {
                    if (guide == null && update == LiveSession.EpgUpdate.COMPLETE)
                        completed.incrementAndGet();
                });
        check(
                superseded.get() == 2 && session.epgLoading,
                "both old listeners receive terminal null on replacement");
        session.completeEpgRequest(null, 1L);
        check(
                completed.get() == 1 && !session.epgLoading && session.epgLoadFailed,
                "network failure without a usable schedule exposes retry");
        session.beginEpgRequest(next, null);
        LiveEpgService.Guide cached = new LiveEpgService.Guide();
        cached.addProgram("news", new LiveEpgService.Program("News", "", 1L, 2L));
        session.epgGuide = cached;
        session.completeEpgRequest(null, 2L);
        check(
                !session.epgLoadFailed && session.epgGuide == cached && session.epgCheckedAt == 2L,
                "network failure leaves a usable disk or older guide visible without entering retry");
        session.beginEpgRequest(next, null);
        session.epgGuide = new LiveEpgService.Guide();
        session.completeEpgRequest(null, 3L);
        check(session.epgLoadFailed, "an empty cached guide does not suppress retry");
    }

    private static void epgDiskAndTruncation() throws Exception {
        File cache = Files.createTempDirectory("live-epg-check").toFile();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger requests = new AtomicInteger();
        byte[] plain =
                ("<tv><channel id=\"test\"><display-name>测试台</display-name></channel>"
                                + "<programme channel=\"test\" start=\"20261211100000 +0000\" "
                                + "stop=\"20261211120000 +0000\"><title>新闻</title></programme></tv>")
                        .getBytes(StandardCharsets.UTF_8);
        byte[] compressed = gzip(plain);
        server.createContext(
                "/epg.xml",
                request -> {
                    requests.incrementAndGet();
                    if (!"Fixture-UA".equals(request.getRequestHeaders().getFirst("User-Agent"))
                            || !"http://127.0.0.1/source"
                                    .equals(request.getRequestHeaders().getFirst("Referer"))) {
                        request.sendResponseHeaders(403, -1);
                    } else {
                        request.getResponseHeaders().add("Content-Encoding", "gzip");
                        request.sendResponseHeaders(200, compressed.length);
                        request.getResponseBody().write(compressed);
                    }
                    request.close();
                });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/epg.xml";
            long now = Instant.parse("2026-12-11T11:00:00Z").toEpochMilli();
            Map<String, String> headers = new HashMap<>();
            headers.put("User-Agent", "Fixture-UA");
            headers.put("Referer", "http://127.0.0.1/source");
            check(LiveEpgService.readCached(url, headers, cache, now) == null, "new cache misses");
            check(
                    !LiveEpgService.refresh(url, headers, cache, now).isEmpty(),
                    "network guide loads with source headers");
            File[] files = new File(cache, "live-epg").listFiles();
            check(
                    files != null
                            && files.length == 1
                            && files[0].getName().matches("[a-f0-9]{40}\\.gz"),
                    "SHA-1 names a gzip disk cache entry");
            LiveEpgService.Guide hit =
                    LiveEpgService.readCached(url, headers, cache, now + 60_000L);
            check(
                    hit != null
                            && "新闻".equals(hit.currentProgram("test", "", "", now).title)
                            && requests.get() == 1,
                    "reading the disk hit does not issue another HTTP request");
            check(
                    LiveEpgService.readCached(url, headers, cache, now + 30 * 60_000L) == null,
                    "disk guide expires after 30 minutes");
            for (int i = 1; i <= 5; i++) {
                LiveEpgService.refresh(url + "?copy=" + i, headers, cache, now + i * 1_000L);
            }
            File[] retained = new File(cache, "live-epg").listFiles();
            check(
                    retained != null
                            && retained.length == 4
                            && LiveEpgService.readCached(url, headers, cache, now) == null,
                    "the four newest cache entries remain after adding more sources");
            File newest =
                    java.util.Collections.max(
                            java.util.Arrays.asList(retained),
                            java.util.Comparator.comparingLong(File::lastModified));
            Files.write(newest.toPath(), new byte[] {1, 2, 3});
            check(
                    LiveEpgService.readCached(url + "?copy=5", headers, cache, now + 6_000L) == null
                            && !newest.exists(),
                    "a corrupt cache entry is removed on read");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
                gzip.write(plain);
                byte[] chunk = new byte[1024 * 1024];
                java.util.Arrays.fill(chunk, (byte) ' ');
                for (int i = 0; i < 21; i++) gzip.write(chunk);
            }
            LiveEpgService.Guide truncated = LiveEpgService.parseXmltv(out.toByteArray(), now);
            check(
                    truncated.truncated() && !truncated.isEmpty(),
                    "oversized XMLTV keeps the usable prefix and raises a warning");
        } finally {
            server.stop(0);
            File[] files = new File(cache, "live-epg").listFiles();
            if (files != null) for (File file : files) Files.deleteIfExists(file.toPath());
            Files.deleteIfExists(new File(cache, "live-epg").toPath());
            Files.deleteIfExists(cache.toPath());
        }
    }

    private static byte[] gzip(byte[] plain) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream zipped = new GZIPOutputStream(out)) {
            zipped.write(plain);
        }
        return out.toByteArray();
    }

    private static void epgRequestCacheIsolation() throws Exception {
        File cache = Files.createTempDirectory("live-epg-mirrors").toFile();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/guide.xml",
                request -> {
                    String title =
                            "B".equals(request.getRequestHeaders().getFirst("User-Agent"))
                                    ? "B"
                                    : "A";
                    byte[] raw =
                            ("<tv><programme channel=\"one\" start=\"20261211100000 +0000\" "
                                            + "stop=\"20261211120000 +0000\"><title>"
                                            + title
                                            + "</title></programme></tv>")
                                    .getBytes(StandardCharsets.UTF_8);
                    request.sendResponseHeaders(200, raw.length);
                    request.getResponseBody().write(raw);
                    request.close();
                });
        server.createContext(
                "/missing",
                request -> {
                    request.sendResponseHeaders(404, -1);
                    request.close();
                });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            long now = Instant.parse("2026-12-11T11:00:00Z").toEpochMilli();
            String first = base + "/guide.xml," + base + "/missing?a";
            String changed = base + "/guide.xml," + base + "/missing?b";
            LiveEpgService.refresh(first, java.util.Collections.emptyMap(), cache, now);
            check(
                    LiveEpgService.readCached(changed, cache, now) == null,
                    "changing a fallback EPG mirror cannot reuse another request's disk cache");
            String url = base + "/guide.xml";
            Map<String, String> headersA = java.util.Collections.singletonMap("User-Agent", "A");
            Map<String, String> headersB = java.util.Collections.singletonMap("User-Agent", "B");
            LiveEpgService.refresh(url, headersA, cache, now);
            check(
                    LiveEpgService.readCached(url, headersB, cache, now) == null
                            && LiveEpgService.readStaleCached(url, headersB, cache, now) == null
                            && !LiveEpgService.isDiskCacheFresh(url, headersB, cache, now)
                            && LiveEpgService.peekMemoryCached(url, headersB, now) == null,
                    "changed source headers cannot reuse fresh, stale, or memory XMLTV snapshots");
            LiveEpgService.refresh(url, headersB, cache, now + 1L);
            LiveEpgService.Guide memoryA = LiveEpgService.peekMemoryCached(url, headersA, now);
            check(
                    "A"
                                    .equals(
                                            LiveEpgService.readCached(url, headersA, cache, now)
                                                    .currentProgram("one", "", "", now)
                                                    .title)
                            && "B"
                                    .equals(
                                            LiveEpgService.readCached(url, headersB, cache, now)
                                                    .currentProgram("one", "", "", now)
                                                    .title)
                            && (memoryA == null
                                    || "A".equals(memoryA.currentProgram("one", "", "", now).title))
                            && "B"
                                    .equals(
                                            LiveEpgService.peekMemoryCached(url, headersB, now)
                                                    .currentProgram("one", "", "", now)
                                                    .title),
                    "same endpoint preserves independent source snapshots in memory and on disk");
            check(
                    LiveEpgService.readCached(
                                    url,
                                    java.util.Collections.singletonMap("user-agent", "A"),
                                    cache,
                                    now)
                            != null,
                    "HTTP header name casing does not split equivalent guide caches");
            Map<String, String> aThenB = new java.util.LinkedHashMap<>();
            aThenB.put("User-Agent", "A");
            aThenB.put("user-agent", "B");
            Map<String, String> bThenA = new java.util.LinkedHashMap<>();
            bThenA.put("user-agent", "B");
            bThenA.put("User-Agent", "A");
            check(
                    "B"
                                    .equals(
                                            LiveEpgService.readCached(url, aThenB, cache, now)
                                                    .currentProgram("one", "", "", now)
                                                    .title)
                            && "A"
                                    .equals(
                                            LiveEpgService.readCached(url, bThenA, cache, now)
                                                    .currentProgram("one", "", "", now)
                                                    .title),
                    "duplicate header casing follows the downloader's final insertion rather than sorted values");
        } finally {
            server.stop(0);
            deleteEpgCache(cache);
        }
    }

    private static void perChannelHeaderIsolation() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger requests = new AtomicInteger();
        server.createContext(
                "/diyp",
                request -> {
                    requests.incrementAndGet();
                    String title =
                            "B".equals(request.getRequestHeaders().getFirst("User-Agent"))
                                    ? "B"
                                    : "A";
                    byte[] raw =
                            ("{\"epg_data\":[{\"start\":\"10:00\",\"end\":\"12:00\",\"title\":\""
                                            + title
                                            + "\"}]}")
                                    .getBytes(StandardCharsets.UTF_8);
                    request.sendResponseHeaders(200, raw.length);
                    request.getResponseBody().write(raw);
                    request.close();
                });
        server.start();
        try {
            String url =
                    "http://127.0.0.1:"
                            + server.getAddress().getPort()
                            + "/diyp?ch={name}&date={date}";
            long now = System.currentTimeMillis();
            java.util.List<LiveEpgService.Program> a =
                    LiveEpgService.fetchChannelPrograms(
                            url,
                            "",
                            "",
                            "CCTV-1",
                            now,
                            java.util.Collections.singletonMap("User-Agent", "A"));
            java.util.List<LiveEpgService.Program> b =
                    LiveEpgService.fetchChannelPrograms(
                            url,
                            "",
                            "",
                            "CCTV-1",
                            now,
                            java.util.Collections.singletonMap("User-Agent", "B"));
            check(
                    a.size() == 1
                            && b.size() == 1
                            && "A".equals(a.get(0).title)
                            && "B".equals(b.get(0).title)
                            && requests.get() == 2,
                    "per-channel EPG separates same-URL sources with different headers");
        } finally {
            server.stop(0);
        }
    }

    private static void deleteEpgCache(File cache) throws Exception {
        File folder = new File(cache, "live-epg");
        File[] files = folder.listFiles();
        if (files != null) for (File file : files) Files.deleteIfExists(file.toPath());
        Files.deleteIfExists(folder.toPath());
        Files.deleteIfExists(cache.toPath());
    }

    private static void perChannelFailureCanRetry() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        java.util.concurrent.atomic.AtomicBoolean offline =
                new java.util.concurrent.atomic.AtomicBoolean(true);
        AtomicInteger requests = new AtomicInteger();
        server.createContext(
                "/diyp",
                request -> {
                    requests.incrementAndGet();
                    if (offline.get()) request.sendResponseHeaders(503, -1);
                    else {
                        byte[] raw =
                                "{\"epg_data\":[{\"start\":\"10:00\",\"end\":\"12:00\",\"title\":\"Recovered\"}]}"
                                        .getBytes(StandardCharsets.UTF_8);
                        request.sendResponseHeaders(200, raw.length);
                        request.getResponseBody().write(raw);
                    }
                    request.close();
                });
        server.createContext(
                "/empty",
                request -> {
                    requests.incrementAndGet();
                    byte[] raw = "{\"epg_data\":[]}".getBytes(StandardCharsets.UTF_8);
                    request.sendResponseHeaders(200, raw.length);
                    request.getResponseBody().write(raw);
                    request.close();
                });
        server.start();
        try {
            String url =
                    "http://127.0.0.1:"
                            + server.getAddress().getPort()
                            + "/diyp?ch={name}&date={date}";
            long now = System.currentTimeMillis();
            check(
                    LiveEpgService.fetchChannelPrograms(
                                    url, "", "", "Test", now, java.util.Collections.emptyMap())
                            .isEmpty(),
                    "provider failure has no usable EPG");
            int failedRequests = requests.get();
            offline.set(false);
            java.util.List<LiveEpgService.Program> recovered =
                    LiveEpgService.fetchChannelPrograms(
                            url, "", "", "Test", now, java.util.Collections.emptyMap());
            check(
                    recovered.size() == 1
                            && "Recovered".equals(recovered.get(0).title)
                            && requests.get() > failedRequests,
                    "provider recovery retries immediately rather than keeping a five-minute negative cache");
            int recoveredRequests = requests.get();
            LiveEpgService.fetchChannelPrograms(
                    url, "", "", "Test", now, java.util.Collections.emptyMap());
            check(
                    requests.get() == recoveredRequests,
                    "recovered channel schedule still uses its positive cache");
            String emptyUrl = url.replace("/diyp?", "/empty?");
            int beforeEmpty = requests.get();
            check(
                    LiveEpgService.fetchChannelPrograms(
                                            emptyUrl,
                                            "",
                                            "",
                                            "Test",
                                            now,
                                            java.util.Collections.emptyMap())
                                    .isEmpty()
                            && LiveEpgService.fetchChannelPrograms(
                                            emptyUrl,
                                            "",
                                            "",
                                            "Test",
                                            now,
                                            java.util.Collections.emptyMap())
                                    .isEmpty()
                            && requests.get() == beforeEmpty + 1,
                    "successful empty schedules retain negative caching to avoid repeated requests");
        } finally {
            server.stop(0);
        }
    }

    private static void check(boolean result, String label) {
        if (!result) throw new AssertionError(label);
        checks++;
    }

    private static void perChannelBadPayloadCanRetry() throws Exception {
        for (String invalid :
                new String[] {
                    "{\"epg_data\":[",
                    "{\"error\":\"unavailable\"}",
                    "<html>service unavailable</html>",
                    "{\"unrelated\":[]}",
                    "{\"epg_data\":[{}]}"
                }) {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            java.util.concurrent.atomic.AtomicBoolean recovered =
                    new java.util.concurrent.atomic.AtomicBoolean();
            server.createContext(
                    "/diyp",
                    request -> {
                        String body =
                                recovered.get()
                                        ? "{\"epg_data\":[{\"start\":\"10:00\",\"end\":\"12:00\",\"title\":\"Recovered\"}]}"
                                        : invalid;
                        byte[] raw = body.getBytes(StandardCharsets.UTF_8);
                        request.sendResponseHeaders(200, raw.length);
                        request.getResponseBody().write(raw);
                        request.close();
                    });
            server.start();
            try {
                String url =
                        "http://127.0.0.1:" + server.getAddress().getPort() + "/diyp?ch={name}";
                long now = System.currentTimeMillis();
                LiveEpgService.ChannelProgramsResult failed =
                        LiveEpgService.fetchChannelProgramsResult(
                                url, "", "", "Test", now, java.util.Collections.emptyMap());
                check(
                        !failed.success && !failed.error.isEmpty() && failed.programs.isEmpty(),
                        "bad EPG responses expose failure rather than a successful empty schedule");
                recovered.set(true);
                java.util.List<LiveEpgService.Program> result =
                        LiveEpgService.fetchChannelPrograms(
                                url, "", "", "Test", now, java.util.Collections.emptyMap());
                check(
                        result.size() == 1 && "Recovered".equals(result.get(0).title),
                        "HTTP 200 malformed/error/HTML EPG must retry after recovery: " + invalid);
            } finally {
                server.stop(0);
            }
        }
    }

    private static void equivalentRequestHeaders() {
        Map<String, String> duplicate = new java.util.LinkedHashMap<>();
        duplicate.put("User-Agent", "old");
        duplicate.put("ua", "new");
        duplicate.put("Referrer", "old-ref");
        duplicate.put("referer", "new-ref");
        Map<String, String> canonical = new java.util.LinkedHashMap<>();
        canonical.put("User-Agent", "new");
        canonical.put("Referer", "new-ref");
        LiveEpgService.Request a =
                new LiveEpgService.Request("http://fixture.invalid/epg", duplicate, null);
        LiveEpgService.Request b =
                new LiveEpgService.Request("http://fixture.invalid/epg", canonical, null);
        check(
                a.equals(b) && a.hashCode() == b.hashCode(),
                "EPG flights compare final effective header aliases and duplicate casing");
        LiveEpgService.Flights flights = new LiveEpgService.Flights();
        check(
                flights.join(a, (guide, complete) -> {})
                        && !flights.join(b, (guide, complete) -> {}),
                "equivalent final request headers join the same EPG flight");
        Map<String, String> reversed = new java.util.LinkedHashMap<>();
        reversed.put("ua", "new");
        reversed.put("User-Agent", "old");
        reversed.put("referer", "new-ref");
        reversed.put("Referrer", "old-ref");
        check(
                !a.equals(new LiveEpgService.Request("http://fixture.invalid/epg", reversed, null)),
                "different final header values remain distinct EPG flights");
    }

    private static void channelCandidateIsolation() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/diyp",
                request -> {
                    String query = request.getRequestURI().getRawQuery();
                    String title =
                            query.contains("First")
                                    ? "First"
                                    : query.contains("Second") ? "Second" : "";
                    String body =
                            title.isEmpty()
                                    ? "{\"epg_data\":[]}"
                                    : "{\"epg_data\":[{\"start\":\"10:00\",\"title\":\""
                                            + title
                                            + "\"}]}";
                    byte[] raw = body.getBytes(StandardCharsets.UTF_8);
                    request.sendResponseHeaders(200, raw.length);
                    request.getResponseBody().write(raw);
                    request.close();
                });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/diyp?ch={name}";
            long now = System.currentTimeMillis();
            java.util.List<LiveEpgService.Program> first =
                    LiveEpgService.fetchChannelPrograms(
                            url,
                            "FirstId",
                            "Shared",
                            "First",
                            now,
                            java.util.Collections.emptyMap());
            java.util.List<LiveEpgService.Program> second =
                    LiveEpgService.fetchChannelPrograms(
                            url,
                            "SecondId",
                            "Shared",
                            "Second",
                            now,
                            java.util.Collections.emptyMap());
            check(
                    first.size() == 1
                            && "First".equals(first.get(0).title)
                            && second.size() == 1
                            && "Second".equals(second.get(0).title),
                    "same tvgName keeps different ordered channel candidates in separate EPG caches");
            java.util.List<LiveEpgService.Program> firstId =
                    LiveEpgService.fetchChannelPrograms(
                            url,
                            "FirstId",
                            "Shared",
                            "SharedName",
                            now,
                            java.util.Collections.emptyMap());
            java.util.List<LiveEpgService.Program> secondId =
                    LiveEpgService.fetchChannelPrograms(
                            url,
                            "SecondId",
                            "Shared",
                            "SharedName",
                            now,
                            java.util.Collections.emptyMap());
            check(
                    firstId.size() == 1
                            && "First".equals(firstId.get(0).title)
                            && secondId.size() == 1
                            && "Second".equals(secondId.get(0).title),
                    "different tvgId fallbacks remain isolated when both display names match");
        } finally {
            server.stop(0);
        }
    }
}
