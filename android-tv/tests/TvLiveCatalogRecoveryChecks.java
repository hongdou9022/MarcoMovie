package com.cloud.movie.tv;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;

/** Exercise the production TV controller, HTTP adapter, XMLTV cache and per-source selection. */
public final class TvLiveCatalogRecoveryChecks {
    private static final String LIST = "#EXTM3U\n#EXTINF:-1,CCTV-1\none.ts\n#EXTINF:-1,CCTV-2\ntwo.ts\n";
    private static final String GUIDE = "<tv><programme channel=\"news\" start=\"20261211100000 +0000\""
            + " stop=\"20261211120000 +0000\"><title>完整节目</title></programme></tv>";
    private static final String JSON_GUIDE =
            "{\"news\":[{\"title\":\"新闻\",\"start\":\"10:00\",\"end\":\"12:00\"}]}";
    private static final AtomicInteger requests = new AtomicInteger();
    private static volatile String response;
    private static String base;
    private static int passed;

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        passed++;
    }

    private static void scenario(String name) {
        response = name;
        requests.set(0);
    }

    private static void serve(HttpExchange request) throws IOException {
        try {
            request.getResponseHeaders().set("Connection", "close");
            String path = request.getRequestURI().getPath();
            String action = response;
            int n = requests.incrementAndGet();
            if ("/healthy".equals(path)) action = "ok";
            if ("retry".equals(action)) action = n == 1 ? "cut"
                    : "identity".equals(request.getRequestHeaders().getFirst("Accept-Encoding"))
                            ? "ok" : "offline";
            if ("retry-format".equals(action)) action = n == 1 ? "dangling" : "ok";
            if ("crc-retry".equals(action))
                action = n == 1 ? "gzip-crc"
                        : "identity".equals(request.getRequestHeaders().getFirst("Accept-Encoding")) ? "new" : "offline";
            if ("offline".equals(action)) {
                request.sendResponseHeaders(503, -1);
                return;
            }
            String body = "/guide".equals(path) ? GUIDE : LIST;
            if ("/finance".equals(path)) body = GUIDE.replace("news", "CCTV2").replace("完整节目", "财经");
            if ("/empty".equals(path) || "empty-guide".equals(action)) body = "<tv/>";
            if ("/daily".equals(path)) body = "empty-day".equals(action) ? "{\"epg_data\":[]}"
                    : "{\"epg_data\":[{\"start\":\"12:00\",\"end\":\"12:30\",\"title\":\"恢复\"}]}";
            if ("/healthy".equals(path))
                body = body.replace("CCTV-1", "CCTV-3").replace("CCTV-2", "CCTV-4");
            if ("dangling".equals(action)) body += "#EXTINF:-1,Missing\n";
            if ("xml-cut".equals(action)) body = GUIDE.replace("</tv>", "");
            if ("xml-bad".equals(action)) body = GUIDE.replace("</title>", "");
            if ("wrapped".equals(action)) body = "<html>" + GUIDE + "</html>";
            if ("json-tail".equals(action)) body = JSON_GUIDE + "{";
            if ("new".equals(action)) body = body.replace("two.ts", "v2.ts").replace("完整节目", "更新节目");
            if ("cut".equals(action) && !"/guide".equals(path))
                body = "#EXTM3U\n#EXTINF:-1,Unexpected\nbad.ts\n";
            if ("txt".equals(action)) body = "CCTV-1,one.ts\nCCTV-2,https://";
            if ("classic".equals(action)) body = body.replace("\n", "\r");
            if ("missing".equals(action)) body = body.replace("one.ts", "# no address");
            if ("cut-url".equals(action)) body = body.replace("two.ts", "http:/");
            if ("charset".equals(action)) request.getResponseHeaders().set("Content-Type", "text/plain;charset=bad-charset");
            if ("gzip-gbk".equals(action)) body = body.replace("CCTV-2", "财经");
            byte[] bytes = "gzip-gbk".equals(action) ? body.getBytes("GBK") : body.getBytes(StandardCharsets.UTF_8);
            if (action.startsWith("gzip")) {
                ByteArrayOutputStream zipped = new ByteArrayOutputStream();
                try (GZIPOutputStream gzip = new GZIPOutputStream(zipped)) {
                    gzip.write(bytes);
                    if ("gzip-preview".equals(action)) {
                        byte[] spaces = new byte[1024 * 1024];
                        java.util.Arrays.fill(spaces, (byte) ' ');
                        for (int i = 0; i < 21; i++) gzip.write(spaces);
                    }
                }
                bytes = zipped.toByteArray();
                if ("gzip-crc".equals(action)) bytes[bytes.length - 8] ^= 1;
                if ("gzip-trailer".equals(action)) bytes = java.util.Arrays.copyOf(bytes, bytes.length - 7);
                if (!"gzip-gbk".equals(action)) request.getResponseHeaders().set("Content-Encoding", "gzip");
            }
            if ("range".equals(action)) request.getResponseHeaders().set("Content-Range", "bytes 0-10/20");
            int size = bytes.length + ("cut".equals(action) || "gzip-cut".equals(action) ? 100 : 0);
            request.sendResponseHeaders("206".equals(action) ? 206 : 200, "chunks".equals(action) ? 0 : size);
            request.getResponseBody().write(bytes);
        } finally {
            request.close();
        }
    }

    private static Cms.Config website(boolean includePrimary) {
        Cms.Config config = new Cms.Config();
        config.raw = "{\"lives\":[" + (includePrimary
                ? "{\"key\":\"ct_main\",\"name\":\"综合\",\"url\":\"" + base + "list\"}," : "")
                + "{\"key\":\"ct_other\",\"name\":\"对照\",\"url\":\"" + base + "healthy\"}]}";
        return config;
    }

    private static void catalog() throws Exception {
        Class<?> unsafe = Class.forName("sun.misc.Unsafe");
        Field instance = unsafe.getDeclaredField("theUnsafe");
        instance.setAccessible(true);
        MainActivity a = (MainActivity) unsafe.getMethod("allocateInstance", Class.class)
                .invoke(instance.get(null), MainActivity.class);
        a.config = website(true);
        LiveCatalog.Source source = LiveController.rawSourcesFor(a).get(0);
        LiveController.CatalogConfigSnapshot snap = LiveController.snapshotConfig(a, source);
        scenario("cut");
        try {
            LiveController.loadCatalogKeepingSnapshot(a, source, snap, true);
            throw new AssertionError("truncated first response accepted");
        } catch (IOException expected) {
            check(requests.get() == 2 && LiveController.peekCachedCatalog(snap) == null,
                    "no incomplete cache on first load and only one retry");
        }
        for (String kind : new String[] {"chunks", "gzip", "retry"}) {
            scenario(kind);
            LiveCatalog.Catalog result = LiveController.loadCatalog(a, source, snap, true);
            check(result.channelCount() == 2 && requests.get() == ("retry".equals(kind) ? 2 : 1),
                    "TV complete response " + kind);
        }
        scenario("classic");
        check(LiveCatalog.load(source).channelCount() == 2, "TV reads CR-separated EXTINF entries");
        scenario("crc-retry");
        check(LiveCatalog.load(source).groups.get(0).channels.get(1).streams.get(0).url.endsWith("v2.ts")
                        && requests.get() == 2, "TV discards CRC failure and uses only the new identity response");
        scenario("retry-format");
        check(LiveCatalog.load(source).channelCount() == 2 && requests.get() == 2,
                "TV drops missing final URL and uses the complete retry");
        scenario("gzip-gbk");
        check("财经".equals(LiveCatalog.load(source).groups.get(0).channels.get(1).name),
                "TV sniffs GBK after decompressing a gzip file");
        LiveCatalog.Catalog before = LiveController.peekCachedCatalog(snap);
        for (String kind : new String[] {"cut", "gzip-cut", "gzip-trailer", "range", "206", "offline", "dangling", "txt", "cut-url", "missing", "charset"}) {
            scenario(kind);
            LiveController.CatalogRefresh kept = LiveController.loadCatalogKeepingSnapshot(a, source, snap, true);
            String notice = LiveCatalog.loadFailure(kept.failure);
            if ("gzip-trailer".equals(kind)) check(notice.contains("压缩"), "TV identifies gzip truncation");
            if ("dangling".equals(kind)) check(notice.contains("播放地址"), "TV identifies missing URL");
            if ("charset".equals(kind)) check(notice.contains("编码"), "TV identifies charset failure");
            check(kept.catalog == before && kept.failure != null && requests.get() <= 2
                            && LiveController.peekCachedCatalog(snap) == before,
                    "TV keeps previous catalogue for " + kind);
        }
        scenario("new");
        LiveController.CatalogRefresh fresh = LiveController.loadCatalogKeepingSnapshot(a, source, snap, true);
        check(fresh.failure == null && fresh.catalog != before
                        && fresh.catalog.groups.get(0).channels.get(1).streams.get(0).url.endsWith("v2.ts"),
                "updated second channel replaces its old request");
        LiveSession session = new LiveSession(source, fresh.catalog);
        session.index = 0;
        check(session.queueStep(1) && session.peekQueuedTarget() == 1
                        && session.channels.get(session.peekQueuedTarget()).name.equals("CCTV-2"),
                "remote channel step follows the updated channel list");
        check(session.queueStep(1) && session.takeQueuedStep() == 0 && session.peekQueuedTarget() == -1,
                "rapid steps wrap at the last channel and settle once");
        previewAfterEmpty(a, session, snap);
        scenario("ok");
        LiveCatalog.Source aggregate = new LiveCatalog.Source();
        aggregate.url = LiveQualityPolicy.MERGED_SOURCE_URL;
        LiveCatalog.Catalog full = LiveController.loadCatalog(a, aggregate, true);
        check(full.channelCount() == 4, "complete aggregate has both feeds");
        scenario("cut");
        LiveCatalog.Catalog healthy = LiveController.loadCatalog(a, aggregate, true);
        check(healthy.channelCount() == 2 && requests.get() == 3, "healthy sibling still available");
        check(LiveController.peekCachedCatalog(a, aggregate) == full,
                "a partial TV aggregate cannot replace the full cached catalogue");
        a.config = website(true);
        a.config.raw = a.config.raw.replace(base + "list", base + "replaced");
        LiveController.CatalogConfigSnapshot replaced = LiveController.snapshotConfig(a, source);
        scenario("ok");
        try {
            LiveController.loadCatalogKeepingSnapshot(a, source, replaced, true);
            throw new AssertionError("old chooser submitted its URL under the new key");
        } catch (IOException expected) {
            check(requests.get() == 0 && LiveController.peekCachedCatalog(replaced) == null,
                    "same-key replacement rejects an old selection even with a fresh snapshot");
        }
        LiveCatalog.Source active = LiveController.rawSourcesFor(a).get(0);
        LiveCatalog.Catalog replacement = LiveController.loadCatalog(a, active, replaced, true);
        check(requests.get() == 1 && replacement.origin.endsWith("replaced"),
                "the new selection can fetch the replacement URL");
        try {
            LiveController.loadCatalogKeepingSnapshot(a, source, replaced, false);
            throw new AssertionError("obsolete picker consumed the new feed's cache");
        } catch (IOException expected) {
            check(requests.get() == 1 && LiveController.peekCachedCatalog(replaced) == replacement,
                    "stale chooser cannot consume or evict the valid replacement cache");
        }
        a.config = website(false);
        scenario("offline");
        try {
            LiveController.loadCatalogKeepingSnapshot(a, source, snap, true);
            throw new AssertionError("retired subscription returned a fallback");
        } catch (IOException expected) {
            check(requests.get() == 0 && LiveController.peekCachedCatalog(a, aggregate) == null
                            && LiveCatalog.findSourceIndex(LiveController.rawSourcesFor(a), "ct_main") < 0,
                    "old snapshot is ineligible once a feed has been disabled");
        }
        check(LiveController.loadCatalog(a, LiveController.rawSourcesFor(a).get(0), true).channelCount() == 2,
                "retained source still works");
        listenerRecovery(a);
    }

    private static void previewAfterEmpty(MainActivity a, LiveSession session,
            LiveController.CatalogConfigSnapshot snapshot) throws Exception {
        a.liveSession = session;
        String url = base + "finance";
        session.catalog.options.put("x-tvg-url", url);
        long now = Instant.parse("2026-12-11T11:00:00Z").toEpochMilli();
        java.lang.reflect.Method publish = LiveController.class.getDeclaredMethod("publishEpg",
                MainActivity.class, LiveSession.class, String.class, LiveEpgService.Request.class,
                String.class, LiveEpgService.Guide.class, boolean.class);
        publish.setAccessible(true);
        LiveEpgService.Guide[] observed = new LiveEpgService.Guide[1];
        LiveEpgService.Guide preview = null;
        for (String state : new String[] {"empty-guide", "gzip-preview", "ok", "later-preview"}) {
            LiveEpgService.Request request = new LiveEpgService.Request(url, Collections.emptyMap(), null);
            observed[0] = null;
            session.beginEpgRequest(request, (guide, update) -> {
                if (update == LiveSession.EpgUpdate.COMPLETE) observed[0] = guide;
            });
            scenario(state);
            LiveEpgService.Guide fresh = "later-preview".equals(state) ? preview
                    : LiveEpgService.refresh(url, Collections.emptyMap(), null, now);
            publish.invoke(null, a, session, session.source.selectionKey(), request, snapshot.cacheKey(), fresh, true);
            check(observed[0] == session.epgGuide && !session.epgLoading && !session.epgLoadFailed,
                    "TV callback completes with current guide after " + state);
            if ("empty-guide".equals(state)) {
                check(observed[0] == fresh && fresh.isEmpty(), "initial valid empty guide delivered");
            } else if ("gzip-preview".equals(state)) {
                preview = fresh;
                check(fresh.truncated() && observed[0] == fresh
                                && observed[0].currentProgram("", "", "CCTV-2", now) != null,
                        "usable preview replaces the empty session guide in the listener");
                check(LiveController.peekCachedGuide(a, session.source) == null
                                && LiveEpgService.peekMemoryCached(url, now) == null,
                        "neither catalogue nor EPG cache stores the preview as a complete guide");
            } else {
                check(!observed[0].truncated() && !observed[0].isEmpty()
                                && LiveController.peekCachedGuide(a, session.source) == observed[0]
                                && LiveEpgService.peekMemoryCached(url, now) == observed[0],
                        "complete guide replaces the preview and survives a later preview");
            }
        }
        a.liveSession = null;
    }

    private static void listenerRecovery(MainActivity a) throws Exception {
        HttpServer origin = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        InetSocketAddress address = origin.getAddress();
        origin.createContext("/", TvLiveCatalogRecoveryChecks::serve);
        a.config = website(true);
        a.config.raw = a.config.raw.replace(base + "list", "http://127.0.0.1:" + address.getPort() + "/tv");
        LiveCatalog.Source live = LiveController.rawSourcesFor(a).get(0);
        LiveController.CatalogConfigSnapshot revision = LiveController.snapshotConfig(a, live);
        LiveCatalog.Catalog prior;
        origin.start();
        try {
            scenario("ok");
            prior = LiveController.loadCatalog(a, live, revision, true);
        } finally {
            origin.stop(0);
        }
        LiveController.CatalogRefresh offline = LiveController.loadCatalogKeepingSnapshot(a, live, revision, true);
        check(offline.catalog == prior && offline.failure instanceof java.net.ConnectException,
                "TV retains its last complete snapshot on real TCP refusal");
        HttpServer recovery = HttpServer.create(address, 0);
        recovery.createContext("/", TvLiveCatalogRecoveryChecks::serve);
        recovery.start();
        try {
            scenario("new");
            LiveController.CatalogRefresh reloaded = LiveController.loadCatalogKeepingSnapshot(a, live, revision, true);
            check(reloaded.failure == null && reloaded.catalog != prior
                            && reloaded.catalog.groups.get(0).channels.get(1).streams.get(0).url.endsWith("v2.ts"),
                    "TV explicitly refreshes the updated channel on reconnection");
        } finally {
            recovery.stop(0);
        }
    }

    private static void guide(File cache) throws Exception {
        long now = Instant.parse("2026-12-11T11:00:00Z").toEpochMilli();
        String url = base + "guide";
        check(!LiveEpgService.parseXmltv(JSON_GUIDE.getBytes(StandardCharsets.UTF_8), now).isEmpty(),
                "complete multi-channel JSON still loads");
        scenario("gzip");
        LiveEpgService.Guide original = LiveEpgService.refresh(url, Collections.emptyMap(), cache, now);
        check(!original.isEmpty(), "complete gzip EPG accepted");
        for (String kind : new String[] {"cut", "range", "206", "gzip-trailer", "xml-cut", "xml-bad", "wrapped", "json-tail"}) {
            scenario(kind);
            try {
                LiveEpgService.refresh(url, Collections.emptyMap(), cache, now + 1);
                throw new AssertionError("invalid EPG accepted " + kind);
            } catch (IOException expected) {
                check(LiveEpgService.peekMemoryCached(url, now + 2) == original
                                && "完整节目".equals(LiveEpgService.readCached(url, cache, now + 2)
                                        .currentProgram("news", "", "", now).title),
                        "old EPG survives " + kind);
            }
        }
        scenario("empty-guide");
        check(LiveEpgService.refresh(url, Collections.emptyMap(), cache, now + 2).isEmpty()
                        && LiveEpgService.peekMemoryCached(url, now + 2) == original
                        && !LiveEpgService.readCached(url, cache, now + 2).isEmpty(),
                "valid empty XMLTV differs from transport failure and preserves complete EPG caches");
        scenario("ok");
        LiveEpgService.Guide fallback = LiveEpgService.refresh(base + "empty," + url,
                Collections.emptyMap(), cache, now);
        check(fallback.currentProgram("news", "", "", now) != null,
                "a valid empty first mirror cannot win over a complete second schedule");
        LiveCatalog.Channel target = new LiveCatalog.Channel();
        target.name = "CCTV-2";
        String mirrors = url + "," + base + "finance";
        LiveEpgService.Guide channelRetry = LiveEpgService.refresh(
                mirrors, Collections.emptyMap(), cache, now, target);
        check("财经".equals(channelRetry.currentProgram("", "", "CCTV-2", now).title)
                        && LiveEpgService.peekMemoryCached(mirrors, now) == channelRetry,
                "manual retry selects a full mirror covering the requested channel");
        target.name = "CCTV-12";
        check(!LiveEpgService.refresh(mirrors, Collections.emptyMap(), cache, now + 1, target).isEmpty()
                        && LiveEpgService.peekMemoryCached(mirrors, now + 1) == channelRetry,
                "no matching mirror preserves the previous cached guide");
        String pair = "<tv><channel id=\"1\"><display-name>中央一套</display-name></channel>"
                + "<channel id=\"22\"><display-name>央视二套</display-name></channel>"
                + GUIDE.substring(4, GUIDE.length() - 5).replace("news", "1").replace("完整节目", "综合")
                + GUIDE.substring(4).replace("news", "22").replace("完整节目", "财经");
        LiveEpgService.Guide mapped = LiveEpgService.parseXmltv(pair.getBytes(StandardCharsets.UTF_8), now);
        check("综合".equals(mapped.currentProgram("", "", "CCTV-1", now).title)
                        && "财经".equals(mapped.currentProgram("1", "", "CCTV-2", now).title),
                "CCTV channel names correct a numeric ID pointing to the wrong channel");
        check(mapped.currentProgram("1", "", "CCTV-12", now) == null,
                "a conflicting ID cannot re-enter via compact, relaxed or canonical aliases");
        String daily = base + "daily?ch={name}&date={date}";
        scenario("empty-day");
        LiveEpgService.ChannelProgramsResult noRows = LiveEpgService.fetchChannelProgramsResult(
                daily, "", "", "Station", now, Collections.emptyMap());
        check(noRows.success && noRows.programs.isEmpty() && requests.get() == 1,
                "confirmed empty provider response starts a short cooldown");
        scenario("ok");
        check(LiveEpgService.fetchChannelProgramsResult(daily, "", "", "Station", now,
                        Collections.emptyMap()).programs.isEmpty() && requests.get() == 0,
                "automatic query honours the successful empty cache");
        check("恢复".equals(LiveEpgService.fetchChannelProgramsResult(daily, "", "", "Station", now,
                        Collections.emptyMap(), true).programs.get(0).title) && requests.get() == 1,
                "manual day refresh ignores the old empty cache");
        scenario("offline");
        check(!LiveEpgService.fetchChannelProgramsResult(daily, "", "", "Station", now,
                        Collections.emptyMap(), true).success
                        && !LiveEpgService.fetchChannelProgramsResult(daily, "", "", "Station", now,
                                Collections.emptyMap()).programs.isEmpty(),
                "failed explicit refresh leaves the just recovered day readable");
        scenario("new");
        check("更新节目".equals(LiveEpgService.refresh(url, Collections.emptyMap(), cache, now + 3)
                        .currentProgram("news", "", "", now).title),
                "reconnected TV can fetch a fresh schedule");
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        base = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        server.createContext("/", TvLiveCatalogRecoveryChecks::serve);
        server.start();
        try {
            catalog();
            guide(new File(args[0]));
            System.out.println("TvLiveCatalogRecoveryChecks " + passed + " passed");
        } finally {
            server.stop(0);
        }
    }
}
