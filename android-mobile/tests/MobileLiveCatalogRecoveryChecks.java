package com.cloud.movie;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;

/** Real catalogue, progressive callbacks and cache paths. All HTTP responses are local fixtures. */
public final class MobileLiveCatalogRecoveryChecks {
    private static int passed;
    private static String base;
    private static final String ONE = "#EXTM3U\n#EXTINF:-1,CCTV-1\none.m3u8\n";
    private static final String GOOD = ONE + "#EXTINF:-1,CCTV-2\ntwo.m3u8\n";
    private static final AtomicInteger reads = new AtomicInteger();
    private static volatile String mode = "good";

    private static void check(boolean value, String name) {
        if (!value) throw new AssertionError(name);
        passed++;
    }

    private static MainActivity activity() throws Exception {
        Class<?> unsafe = Class.forName("sun.misc.Unsafe");
        Field singleton = unsafe.getDeclaredField("theUnsafe");
        singleton.setAccessible(true);
        return (MainActivity) unsafe.getMethod("allocateInstance", Class.class)
                .invoke(singleton.get(null), MainActivity.class);
    }

    private static Cms.Config config(String... entries) {
        Cms.Config cfg = new Cms.Config();
        StringBuilder json = new StringBuilder("{\"lives\":[");
        for (String entry : entries) {
            if (json.charAt(json.length() - 1) != '[') json.append(',');
            json.append("{\"key\":\"ct_").append(entry).append("\",\"url\":\"")
                    .append(base).append(entry).append("\"}");
        }
        cfg.raw = json.append("]}").toString();
        return cfg;
    }

    private static void reply(HttpExchange request) throws IOException {
        String path = request.getRequestURI().getPath();
        int n = reads.incrementAndGet();
        String action = "/healthy".equals(path) ? "good" : mode;
        if ("recover".equals(action)) {
            action = n == 1 ? "short"
                    : "identity".equals(request.getRequestHeaders().getFirst("Accept-Encoding"))
                            ? "good" : "unavailable";
        }
        try {
            request.getResponseHeaders().set("Connection", "close");
            if ("unavailable".equals(action)) {
                request.sendResponseHeaders(503, -1);
                return;
            }
            String text = "dangling".equals(action) ? ONE + "#EXTINF:-1,CCTV-2"
                    : "short".equals(action) ? ONE.replace("CCTV-1", "discarded")
                    : "updated".equals(action) ? GOOD.replace("two.m3u8", "new-two.m3u8") : GOOD;
            if ("/healthy".equals(path))
                text = text.replace("CCTV-1", "CCTV-3").replace("CCTV-2", "CCTV-4");
            if ("/guide".equals(path)) {
                java.text.SimpleDateFormat date = new java.text.SimpleDateFormat(
                        "yyyyMMddHHmmss Z", java.util.Locale.ROOT);
                long now = System.currentTimeMillis();
                text = "<tv><programme channel=\"CCTV-1\" start=\"" + date.format(new java.util.Date(now - 60000))
                        + "\" stop=\"" + date.format(new java.util.Date(now + 60000))
                        + "\"><title>恢复节目</title></programme></tv>";
            }
            byte[] body = text.getBytes(StandardCharsets.UTF_8);
            if (action.startsWith("gzip")) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (GZIPOutputStream stream = new GZIPOutputStream(out)) { stream.write(body); }
                body = out.toByteArray();
                request.getResponseHeaders().add("Content-Encoding", "gzip");
                if ("gzip-cut".equals(action)) body = java.util.Arrays.copyOf(body, body.length - 4);
            }
            if ("ranged".equals(action)) request.getResponseHeaders().add("Content-Range", "bytes 0-7/20");
            int length = body.length + ("short".equals(action) || "gzip-short".equals(action) ? 50 : 0);
            request.sendResponseHeaders("partial".equals(action) ? 206 : 200,
                    "chunked".equals(action) ? 0 : length);
            request.getResponseBody().write(body);
        } finally {
            request.close();
        }
    }

    private static void scenario(String value) {
        mode = value;
        reads.set(0);
    }

    private static class Waves implements LiveController.CatalogWaveListener {
        final List<LiveCatalog.Catalog> seen = new ArrayList<>();
        int finals;
        Exception failure;
        public void onCatalogWave(LiveCatalog.Catalog catalog, boolean last) {
            seen.add(catalog);
            if (last) finals++;
        }
        public void onRefreshFailed(Exception error) { failure = error; }
    }

    private static void exercise(MainActivity a) throws Exception {
        a.config = config("primary", "healthy");
        LiveCatalog.Source source = LiveController.rawSourcesFor(a).get(0);
        for (String action : new String[] {"gzip", "chunked", "recover"}) {
            scenario(action);
            LiveCatalog.Catalog cat = LiveCatalog.load(source);
            check(cat.channelCount() == 2 && "CCTV-1".equals(cat.groups.get(0).channels.get(0).name)
                    && reads.get() == ("recover".equals(action) ? 2 : 1), action + " complete GET");
        }
        scenario("short");
        try {
            LiveController.loadCatalog(a, source, true);
            throw new AssertionError("first truncated load succeeded");
        } catch (EOFException expected) {
            check(reads.get() == 2 && LiveController.peekCachedCatalog(a, source) == null,
                    "first failed load is bounded and leaves no cache");
        }
        scenario("good");
        LiveCatalog.Catalog good = LiveController.loadCatalog(a, source, true);
        check(good.channelCount() == 2, "both channels loaded");
        long until = System.nanoTime() + 3_000_000_000L;
        while (LiveController.readDiskSnapshot(a, source) == null && System.nanoTime() < until)
            Thread.sleep(10);
        check(LiveController.readDiskSnapshot(a, source) != null, "complete snapshot persisted");
        for (String action : new String[] {"short", "gzip-short", "gzip-cut", "partial",
                "ranged", "dangling", "unavailable"}) {
            scenario(action);
            Waves waves = new Waves();
            LiveCatalog.Catalog kept = LiveController.loadCatalogProgressive(a, source, true, waves);
            check(kept == good && waves.finals == 1 && waves.failure != null
                            && waves.seen.size() == 2 && waves.seen.get(0) == good
                            && waves.seen.get(1) == good && reads.get() <= 2,
                    action + " retains the complete first and final wave");
            check(LiveController.peekCachedCatalog(a, source) == good
                            && LiveController.readDiskSnapshot(a, source).channelCount() == 2,
                    action + " does not overwrite RAM or disk");
        }
        scenario("updated");
        LiveCatalog.Catalog updated = LiveController.loadCatalog(a, source, true);
        check(updated != good && updated.groups.get(0).channels.get(1).streams.get(0).url.endsWith("new-two.m3u8"),
                "explicit refresh after reconnect publishes the updated second channel");
        LiveCatalog.Source merged = new LiveCatalog.Source();
        merged.url = LiveQualityPolicy.MERGED_SOURCE_URL;
        scenario("good");
        LiveCatalog.Catalog complete = LiveController.loadCatalog(a, merged, true);
        check(complete.channelCount() == 4, "both feeds contribute to the complete aggregate");
        until = System.nanoTime() + 3_000_000_000L;
        while (LiveController.readDiskSnapshot(a, merged) == null && System.nanoTime() < until)
            Thread.sleep(10);
        scenario("short");
        LiveCatalog.Catalog partial = LiveController.loadCatalog(a, merged, true);
        check(partial.channelCount() == 2 && reads.get() == 3, "healthy sibling survives broken directory");
        check(LiveController.peekCachedCatalog(a, merged) == complete
                        && LiveController.readDiskSnapshot(a, merged).channelCount() == 4,
                "partial aggregate cannot replace full RAM or disk snapshots");
        int previousRevision = LiveController.catalogRevision();
        scenario("updated");
        Waves changing = new Waves() {
            @Override public void onCatalogWave(LiveCatalog.Catalog catalog, boolean last) {
                super.onCatalogWave(catalog, last);
                if (!last) {
                    a.config = config("healthy");
                    LiveController.onWebsiteSourcesChanged(a);
                }
            }
        };
        try {
            LiveController.loadCatalogProgressive(a, merged, true, changing);
            throw new AssertionError("old aggregate won after disable");
        } catch (IOException expected) {
            check(reads.get() == 0 && previousRevision != LiveController.catalogRevision() && changing.finals == 0
                            && LiveController.peekCachedCatalog(a, merged) == null
                            && LiveController.readDiskSnapshot(a, merged) == null,
                    "old aggregate cannot be delivered or written to a changed subscription");
        }
        scenario("good");
        try {
            LiveController.loadCatalog(a, merged, true);
            throw new AssertionError("retired aggregate reopened");
        } catch (IOException expected) {
            check(reads.get() == 0, "retired aggregate cannot be loaded with a single remaining source");
        }
        try {
            LiveController.loadCatalog(a, source, false);
            throw new AssertionError("disabled source reopened");
        } catch (IOException expected) {
            check(reads.get() == 0, "disabled source cannot read its old cache or start another request");
        }
        check(LiveController.loadCatalog(a, LiveController.rawSourcesFor(a).get(0), true).channelCount() == 2,
                "remaining feed still loads after disabling a sibling");
        try {
            LiveCatalog.parse("{\"channels\":[{\"name\":\"A\",\"url\":\"https://fixture.invalid/a\"}]}{",
                    base, Collections.emptyMap());
            throw new AssertionError("trailing partial JSON accepted");
        } catch (org.json.JSONException expected) {
            check(true, "JSON suffix checked");
        }
    }

    private static void refreshGuide(MainActivity a) throws Exception {
        Field ui = MainActivity.class.getDeclaredField("ui");
        ui.setAccessible(true);
        ui.set(a, new android.os.Handler());
        LiveCatalog.Source source = LiveController.rawSourcesFor(a).get(0);
        LiveCatalog.Catalog catalog = LiveCatalog.parse(GOOD, base, Collections.emptyMap());
        String url = base + "guide";
        catalog.options.put("x-tvg-url", url);
        a.liveSession = new LiveSession(source, catalog);
        scenario("unavailable");
        for (String endpoint : new String[] {url, base + "other-guide"}) {
            try {
                LiveEpgService.loadWithCooldown(endpoint, System.currentTimeMillis());
                throw new AssertionError("fixture should be offline");
            } catch (IOException expected) {
                check(LiveEpgService.isRecentlyFailed(endpoint, System.currentTimeMillis()), "cooldown registered");
            }
        }
        scenario("good");
        LiveController.enrichCatalogWithEpgAsync(a, source, catalog, false, null);
        java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(1);
        LiveController.enrichCatalogWithEpgAsync(a, source, catalog, true, ready::countDown);
        check(ready.await(5, java.util.concurrent.TimeUnit.SECONDS) && reads.get() == 1
                        && a.liveSession.epgGuide != null && catalog.groups.get(0).channels.get(0)
                                .options.get("epg").contains("恢复节目"),
                "manual catalogue refresh retries through the background cooldown and delivers the guide");
        check(!LiveEpgService.isRecentlyFailed(url, System.currentTimeMillis())
                        && LiveEpgService.isRecentlyFailed(base + "other-guide", System.currentTimeMillis()),
                "manual retry clears only the requested guide's failure");
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        base = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        server.createContext("/", MobileLiveCatalogRecoveryChecks::reply);
        server.start();
        try {
            MainActivity a = activity();
            exercise(a);
            refreshGuide(a);
            System.out.println("MobileLiveCatalogRecoveryChecks " + passed + " passed");
        } finally {
            server.stop(0);
        }
    }
}
