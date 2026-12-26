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
            if ("offline".equals(action)) {
                request.sendResponseHeaders(503, -1);
                return;
            }
            String body = "/guide".equals(path) ? GUIDE : LIST;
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
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            if (action.startsWith("gzip")) {
                ByteArrayOutputStream zipped = new ByteArrayOutputStream();
                try (GZIPOutputStream gzip = new GZIPOutputStream(zipped)) { gzip.write(bytes); }
                bytes = zipped.toByteArray();
                if ("gzip-trailer".equals(action)) bytes = java.util.Arrays.copyOf(bytes, bytes.length - 7);
                request.getResponseHeaders().set("Content-Encoding", "gzip");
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
        LiveCatalog.Catalog before = LiveController.peekCachedCatalog(snap);
        for (String kind : new String[] {"cut", "gzip-cut", "gzip-trailer", "range", "206", "offline", "dangling"}) {
            scenario(kind);
            LiveController.CatalogRefresh kept = LiveController.loadCatalogKeepingSnapshot(a, source, snap, true);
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
