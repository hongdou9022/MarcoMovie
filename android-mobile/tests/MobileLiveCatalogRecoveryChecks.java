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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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

    // The live pool uses an unbounded FIFO. Hold one marker per core worker so an
    // idle worker cannot pass the barrier while another is still writing a snapshot.
    private static void parkSnapshotWorkers(CompletableFuture<Void> release)
            throws InterruptedException {
        int workers = LiveController.LIVE_EXECUTOR.getCorePoolSize();
        CountDownLatch parked = new CountDownLatch(workers);
        for (int i = 0; i < workers; i++) {
            LiveController.LIVE_EXECUTOR.execute(
                    () -> {
                        parked.countDown();
                        release.join();
                    });
        }
        if (!parked.await(3, TimeUnit.SECONDS))
            throw new AssertionError("snapshot workers did not reach the queue barrier");
    }

    static void awaitSnapshotWrites() throws InterruptedException {
        CompletableFuture<Void> release = new CompletableFuture<>();
        try {
            parkSnapshotWorkers(release);
        } finally {
            release.complete(null);
        }
    }

    private static boolean persisted(MainActivity a, LiveCatalog.Source source, int expected) {
        LiveCatalog.Catalog disk = LiveController.readDiskSnapshot(a, source);
        return disk != null && disk.channelCount() == expected;
    }

    private static MainActivity activity() throws Exception {
        Class<?> unsafe = Class.forName("sun.misc.Unsafe");
        Field singleton = unsafe.getDeclaredField("theUnsafe");
        singleton.setAccessible(true);
        return (MainActivity)
                unsafe.getMethod("allocateInstance", Class.class)
                        .invoke(singleton.get(null), MainActivity.class);
    }

    private static Cms.Config config(String... entries) {
        Cms.Config cfg = new Cms.Config();
        StringBuilder json = new StringBuilder("{\"lives\":[");
        for (String entry : entries) {
            if (json.charAt(json.length() - 1) != '[') json.append(',');
            json.append("{\"key\":\"ct_")
                    .append(entry)
                    .append("\",\"url\":\"")
                    .append(base)
                    .append(entry)
                    .append("\"}");
        }
        cfg.raw = json.append("]}").toString();
        return cfg;
    }

    private static void reply(HttpExchange request) throws IOException {
        String path = request.getRequestURI().getPath();
        int n = reads.incrementAndGet();
        String action = "/healthy".equals(path) ? "good" : mode;
        if ("recover".equals(action)) {
            action =
                    n == 1
                            ? "short"
                            : "identity"
                                            .equals(
                                                    request.getRequestHeaders()
                                                            .getFirst("Accept-Encoding"))
                                    ? "good"
                                    : "unavailable";
        }
        if ("range-retry".equals(action)) {
            action =
                    n == 1
                            ? "partial"
                            : request.getRequestHeaders().containsKey("Range")
                                            || request.getRequestHeaders().containsKey("If-Range")
                                    ? "partial"
                                    : "updated";
        }
        if ("retry-tail".equals(action)) action = n == 1 ? "dangling" : "good";
        if ("retry-zipped".equals(action))
            action =
                    n == 1
                            ? "gzip-cut"
                            : "identity"
                                            .equals(
                                                    request.getRequestHeaders()
                                                            .getFirst("Accept-Encoding"))
                                    ? "updated"
                                    : "unavailable";
        try {
            request.getResponseHeaders().set("Connection", "close");
            if ("/denied".equals(path) || "/denied2".equals(path) || "blocked".equals(action)) {
                request.sendResponseHeaders(403, -1);
                return;
            }
            if ("disconnect".equals(action)) return;
            if ("status".equals(action)
                    && !"identity".equals(request.getRequestHeaders().getFirst("Accept-Encoding")))
                return;
            if ("unavailable".equals(action)) {
                request.sendResponseHeaders(503, -1);
                return;
            }
            String text =
                    "dangling".equals(action)
                            ? ONE + "#EXTINF:-1,CCTV-2"
                            : "short".equals(action)
                                    ? ONE.replace("CCTV-1", "discarded")
                                    : "updated".equals(action)
                                            ? GOOD.replace("two.m3u8", "new-two.m3u8")
                                            : GOOD;
            if ("/healthy".equals(path))
                text = text.replace("CCTV-1", "CCTV-3").replace("CCTV-2", "CCTV-4");
            if ("/guide".equals(path)
                    && request.getRequestURI().getRawQuery() != null
                    && !"channels=1,2".equals(request.getRequestURI().getRawQuery())) {
                request.sendResponseHeaders(400, -1);
                return;
            }
            if ("/guide".equals(path)) {
                java.text.SimpleDateFormat date =
                        new java.text.SimpleDateFormat("yyyyMMddHHmmss Z", java.util.Locale.ROOT);
                long now = System.currentTimeMillis();
                text =
                        "<tv><programme channel=\"CCTV-1\" start=\""
                                + date.format(new java.util.Date(now - 60000))
                                + "\" stop=\""
                                + date.format(new java.util.Date(now + 60000))
                                + "\"><title>恢复节目</title></programme></tv>";
            }
            if ("/east".equals(path) || "/west".equals(path)) {
                boolean west = "/west".equals(path);
                text =
                        "#EXTM3U x-tvg-url=\""
                                + base
                                + (west ? "xml" : "denied")
                                + "\"\n"
                                + "#EXTINF:-1 tvg-id=\"1\""
                                + (west
                                        ? " catchup=\"append\" catchup-days=\"2\""
                                                + " catchup-source=\"?from={utc}&len={duration}\""
                                        : "")
                                + ",CCTV-2\n"
                                + "#EXTVLCOPT:http-referrer="
                                + base
                                + (west ? "west" : "east")
                                + "\n"
                                + (west ? "west.ts" : "east.ts")
                                + "\n";
            }
            if ("/xml".equals(path)) {
                text =
                        "<tv><channel id='1'><display-name>中央一套</display-name></channel>"
                                + "<channel id='f'><display-name>央视二套</display-name></channel>"
                                + "<programme channel='1' start='20261211000000Z'><title>错台</title></programme>"
                                + "<programme channel='f' start='20261211073000 +08:00'><title>早间</title></programme>"
                                + "<programme channel='f' start='20261211000000Z' stop='20261211010000 UTC'><title>财经</title></programme>"
                                + "<programme channel='f' start='20261211020000Z' stop='20261211010000Z'><title>逆序</title></programme>"
                                + "<programme channel='f' start='20261211030000Z' stop='invalid'><title>坏时间</title></programme>"
                                + "<programme channel='f' start='20261211010000Z' stop='20261211020000Z'><title>下期</title></programme></tv>";
            }
            if ("txt-cut".equals(action)) text = "CCTV-1,first.ts\nCCTV-2,";
            if ("cr".equals(action)) text = text.replace('\n', '\r');
            if ("bad-charset".equals(action))
                request.getResponseHeaders().set("Content-Type", "text/plain; charset=bogus");
            if ("bad-tail".equals(action)) text = GOOD.replace("two.m3u8", "https://");
            if ("broken-entry".equals(action)) text = ONE + "#EXTINF:-1,X\n" + GOOD;
            if ("gzip-file".equals(action)) text = text.replace("CCTV-1", "央视一套");
            if ("/empty".equals(path) || "empty".equals(action)) text = "<tv/>";
            if ("/invalid".equals(path)) text = "<tv><private>";
            if ("/old".equals(path))
                text =
                        "<tv><programme start='20000101120000 +0000' channel='hidden'><title>secret</title></programme></tv>";
            if ("/second".equals(path)) {
                java.text.SimpleDateFormat clock =
                        new java.text.SimpleDateFormat("yyyyMMddHHmmss Z", java.util.Locale.ROOT);
                String start = clock.format(new java.util.Date(System.currentTimeMillis() - 5000));
                text =
                        "<tv><channel id=\"1\"><display-name>中央一套</display-name></channel>"
                                + "<channel id=\"22\"><display-name>央视二套</display-name></channel>"
                                + "<programme channel=\"1\" start=\""
                                + start
                                + "\"><title>综合</title></programme>"
                                + "<programme channel=\"22\" start=\""
                                + start
                                + "\"><title>财经</title></programme></tv>";
            }
            byte[] body =
                    "gzip-file".equals(action)
                            ? text.getBytes("GB18030")
                            : text.getBytes(StandardCharsets.UTF_8);
            if (action.startsWith("gzip")) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (GZIPOutputStream stream = new GZIPOutputStream(out)) {
                    stream.write(body);
                }
                body = out.toByteArray();
                if (!"gzip-file".equals(action))
                    request.getResponseHeaders().add("Content-Encoding", "gzip");
                if ("gzip-cut".equals(action))
                    body = java.util.Arrays.copyOf(body, body.length - 4);
            }
            if ("ranged".equals(action))
                request.getResponseHeaders().add("Content-Range", "bytes 0-7/20");
            int length =
                    body.length + ("short".equals(action) || "gzip-short".equals(action) ? 50 : 0);
            request.sendResponseHeaders(
                    "partial".equals(action) ? 206 : 200, "chunked".equals(action) ? 0 : length);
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

        public void onRefreshFailed(Exception error) {
            failure = error;
        }
    }

    private static void exercise(MainActivity a) throws Exception {
        a.config = config("primary", "healthy");
        LiveCatalog.Source source = LiveController.rawSourcesFor(a).get(0);
        for (String action : new String[] {"gzip", "chunked", "recover"}) {
            scenario(action);
            LiveCatalog.Catalog cat = LiveCatalog.load(source);
            check(
                    cat.channelCount() == 2
                            && "CCTV-1".equals(cat.groups.get(0).channels.get(0).name)
                            && reads.get() == ("recover".equals(action) ? 2 : 1),
                    action + " complete GET");
        }
        LiveCatalog.Source ranged = source.copy();
        ranged.headers.put("Range", "bytes=0-20");
        ranged.headers.put("If-Range", "opaque");
        scenario("range-retry");
        check(
                LiveCatalog.load(ranged)
                                .groups
                                .get(0)
                                .channels
                                .get(1)
                                .streams
                                .get(0)
                                .url
                                .endsWith("new-two.m3u8")
                        && reads.get() == 2
                        && ranged.headers.size() == source.headers.size() + 2,
                "a fresh full retry ignores inherited byte ranges without mutating the source");
        scenario("cr");
        check(
                LiveCatalog.load(source).channelCount() == 2,
                "CR-only playlist retains channel boundaries");
        scenario("gzip-file");
        check(
                "央视一套".equals(LiveCatalog.load(source).groups.get(0).channels.get(0).name),
                "gzip file without encoding metadata uses the playlist charset detector");
        scenario("retry-zipped");
        check(
                LiveCatalog.load(source)
                                .groups
                                .get(0)
                                .channels
                                .get(1)
                                .streams
                                .get(0)
                                .url
                                .endsWith("new-two.m3u8")
                        && reads.get() == 2,
                "failed compressed body discarded before independent identity GET");
        scenario("retry-tail");
        check(
                LiveCatalog.load(source).channelCount() == 2 && reads.get() == 2,
                "structural short response retries once with an independent complete body");
        scenario("short");
        try {
            LiveController.loadCatalog(a, source, true);
            throw new AssertionError("first truncated load succeeded");
        } catch (EOFException expected) {
            check(
                    reads.get() == 2 && LiveController.peekCachedCatalog(a, source) == null,
                    "first failed load is bounded and leaves no cache");
        }
        scenario("good");
        LiveCatalog.Catalog good = LiveController.loadCatalog(a, source, true);
        check(good.channelCount() == 2, "both channels loaded");
        scenario("disconnect");
        Waves down = new Waves();
        check(
                LiveController.loadCatalogProgressive(a, source, true, down) == good
                        && down.failure != null
                        && LiveCatalog.loadFailure(down.failure).contains("响应前")
                        && LiveController.peekCachedCatalog(a, source) == good,
                "both GETs lost before HTTP status keep the last complete mobile catalogue");
        check(
                LiveCatalog.toSnapshotJson(good, 1).isEmpty(),
                "snapshot cap cannot persist a complete-looking prefix");
        awaitSnapshotWrites();
        check(persisted(a, source, 2), "complete snapshot persisted");
        for (String action :
                new String[] {
                    "short",
                    "gzip-short",
                    "gzip-cut",
                    "partial",
                    "ranged",
                    "dangling",
                    "txt-cut",
                    "bad-tail",
                    "broken-entry",
                    "bad-charset",
                    "unavailable"
                }) {
            scenario(action);
            Waves waves = new Waves();
            LiveCatalog.Catalog kept =
                    LiveController.loadCatalogProgressive(a, source, true, waves);
            String notice = LiveCatalog.loadFailure(waves.failure);
            if ("dangling".equals(action))
                check(notice.contains("播放地址"), "missing entry distinguished from transport");
            if ("gzip-cut".equals(action))
                check(notice.contains("压缩"), "compressed trailer distinguished from wire EOF");
            if ("bad-charset".equals(action))
                check(notice.contains("编码"), "bad charset distinguished from empty list");
            check(
                    kept == good
                            && waves.finals == 1
                            && waves.failure != null
                            && waves.seen.size() == 2
                            && waves.seen.get(0) == good
                            && waves.seen.get(1) == good
                            && reads.get() <= 2,
                    action + " retains the complete first and final wave");
            awaitSnapshotWrites();
            check(
                    LiveController.peekCachedCatalog(a, source) == good && persisted(a, source, 2),
                    action + " does not overwrite RAM or disk");
        }
        scenario("updated");
        LiveCatalog.Catalog updated = LiveController.loadCatalog(a, source, true);
        check(
                updated != good
                        && updated.groups
                                .get(0)
                                .channels
                                .get(1)
                                .streams
                                .get(0)
                                .url
                                .endsWith("new-two.m3u8"),
                "explicit refresh after reconnect publishes the updated second channel");
        LiveCatalog.Source merged = new LiveCatalog.Source();
        merged.url = LiveQualityPolicy.MERGED_SOURCE_URL;
        scenario("good");
        LiveCatalog.Catalog complete = LiveController.loadCatalog(a, merged, true);
        check(complete.channelCount() == 4, "both feeds contribute to the complete aggregate");
        awaitSnapshotWrites();
        check(persisted(a, merged, 4), "complete aggregate persisted before partial refresh");
        scenario("short");
        LiveCatalog.Catalog partial = LiveController.loadCatalog(a, merged, true);
        check(
                partial.channelCount() == 2
                        && reads.get() == 3
                        && partial.missingSources == 1
                        && LiveCatalog.toSnapshotJson(partial, 10).isEmpty(),
                "healthy sibling survives a broken directory without persisting an incomplete list");
        awaitSnapshotWrites();
        check(
                LiveController.peekCachedCatalog(a, merged) == complete && persisted(a, merged, 4),
                "partial aggregate cannot replace full RAM or disk snapshots");
        scenario("good");
        LiveCatalog.Catalog repaired = LiveController.loadCatalog(a, merged, true);
        check(
                repaired.channelCount() == 4
                        && repaired.missingSources == 0
                        && LiveController.peekCachedCatalog(a, merged) == repaired,
                "recovered aggregate replaces the complete snapshot and clears the missing-source warning");
        int previousRevision = LiveController.catalogRevision();
        scenario("updated");
        Waves changing =
                new Waves() {
                    @Override
                    public void onCatalogWave(LiveCatalog.Catalog catalog, boolean last) {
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
            check(
                    reads.get() == 0
                            && previousRevision != LiveController.catalogRevision()
                            && changing.finals == 0
                            && LiveController.peekCachedCatalog(a, merged) == null
                            && LiveController.readDiskSnapshot(a, merged) == null,
                    "old aggregate cannot be delivered or written to a changed subscription");
        }
        scenario("good");
        try {
            LiveController.loadCatalog(a, merged, true);
            throw new AssertionError("retired aggregate reopened");
        } catch (IOException expected) {
            check(
                    reads.get() == 0,
                    "retired aggregate cannot be loaded with a single remaining source");
        }
        try {
            LiveController.loadCatalog(a, source, false);
            throw new AssertionError("disabled source reopened");
        } catch (IOException expected) {
            check(
                    reads.get() == 0,
                    "disabled source cannot read its old cache or start another request");
        }
        check(
                LiveController.loadCatalog(a, LiveController.rawSourcesFor(a).get(0), true)
                                .channelCount()
                        == 2,
                "remaining feed still loads after disabling a sibling");
        try {
            LiveCatalog.parse(
                    "{\"channels\":[{\"name\":\"A\",\"url\":\"https://fixture.invalid/a\"}]}{",
                    base,
                    Collections.emptyMap());
            throw new AssertionError("trailing partial JSON accepted");
        } catch (org.json.JSONException expected) {
            check(true, "JSON suffix checked");
        }
    }

    private static void mapping(MainActivity a) throws Exception {
        LiveEpgService.clearCache();
        scenario("good");
        String selected = Cms.normalizeHttp(base + "guide?channels=1,2");
        List<String> configured = LiveEpgService.guideUrls(null, selected);
        check(
                configured.equals(Collections.singletonList(selected)),
                "user URL keeps comma-separated channel query");
        check(
                !LiveEpgService.loadGuide(
                                        configured, null, false, false, System.currentTimeMillis())
                                .isEmpty()
                        && reads.get() == 1,
                "exact comma query reaches the loopback guide");
        String backup = base + "a,b.xml";
        check(
                LiveEpgService.guideUrls(null, selected + ", " + backup)
                        .equals(java.util.Arrays.asList(selected, backup)),
                "only a comma before another URL separates mirrors");
        LiveCatalog.Catalog declared =
                LiveCatalog.parse(
                        GOOD.replace(
                                "#EXTM3U", "#EXTM3U url-tvg=\"./guide?channels=1,2,./a,b.xml\""),
                        base,
                        Collections.emptyMap());
        check(
                LiveEpgService.guideUrls(declared, "")
                        .equals(java.util.Arrays.asList(selected, backup)),
                "relative guide declarations keep both query and path commas");
        a.config = config("primary", "healthy");
        a.config.raw =
                a.config
                        .raw
                        .replace("\"lives\"", "\"epg\":\"./empty\",\"lives\"")
                        .replace("\"ct_healthy\"", "\"ct_healthy\",\"epg-url\":\"./second\"");
        List<LiveCatalog.Source> feeds = LiveCatalog.sources(a.config.raw, base + "index");
        LiveCatalog.Catalog first = LiveCatalog.load(feeds.get(0));
        LiveCatalog.Catalog other = LiveCatalog.load(feeds.get(1));
        check(
                (base + "empty").equals(LiveEpgService.firstEpgUrl(first, "")),
                "root XMLTV declaration resolves relative to subscription");
        check(
                (base + "second").equals(LiveEpgService.firstEpgUrl(other, "")),
                "local source declaration has priority over the root");
        LiveCatalog.Catalog merged =
                LiveQualityPolicy.mergeCatalogs(
                        java.util.Arrays.asList(
                                new LiveQualityPolicy.NamedCatalog("first", first),
                                new LiveQualityPolicy.NamedCatalog("second", other)),
                        "",
                        false,
                        Collections.emptyMap(),
                        true);
        List<String> urls = LiveEpgService.guideUrls(merged, "");
        check(
                urls.equals(java.util.Arrays.asList(base + "empty", base + "second")),
                "aggregate preserves resolved mirror order");
        check(
                LiveEpgService.guideUrls(merged, base + "guide")
                        .equals(Collections.singletonList(base + "guide")),
                "explicit user XMLTV supersedes inherited feeds");
        LiveCatalog.Catalog m3u =
                LiveCatalog.parse(
                        GOOD.replace("#EXTM3U", "#EXTM3U URL-TVG=\"/guide,./second\""),
                        base + "list",
                        Collections.emptyMap());
        check(
                LiveEpgService.guideUrls(m3u, "")
                        .equals(java.util.Arrays.asList(base + "guide", base + "second")),
                "relative URL-TVG declarations survive M3U parsing");
        scenario("good");
        long now = System.currentTimeMillis();
        LiveEpgService.Guide g = LiveEpgService.loadGuide(urls, null, false, true, now);
        check(!g.isEmpty() && reads.get() == 2, "complete empty XMLTV falls back to another guide");
        check(
                "综合".equals(g.currentProgram("", "", "CCTV-1 HD", now).title)
                        && "财经".equals(g.currentProgram("1", "", "CCTV-2", now).title)
                        && g.currentProgram("1", "", "CCTV-12", now) == null,
                "name mapping corrects conflicting numeric IDs and forbids wrong-channel aliases");
        LiveCatalog.Channel target = m3u.groups.get(0).channels.get(1);
        scenario("good");
        check(
                LiveEpgService.loadGuide(
                                        LiveEpgService.guideUrls(m3u, ""),
                                        target,
                                        false,
                                        false,
                                        now)
                                == g
                        && reads.get() == 1,
                "valid first schedule with no current channel falls back to cached match");
        check(
                LiveEpgService.applyGuideToCatalog(m3u, g, now) == 2
                        && target.options.get("epg").startsWith("财经"),
                "two matched programme titles reach the correct channel rows");
        scenario("unavailable");
        try {
            LiveEpgService.loadGuide(urls, target, true, false, now + 1);
            throw new AssertionError("failed explicit refresh reported success");
        } catch (IOException expected) {
            check(
                    LiveEpgService.peekCached(base + "second", now + 1) == g && reads.get() == 2,
                    "offline manual refresh preserves prior complete guide");
        }
        scenario("good");
        check(
                LiveEpgService.covers(
                                LiveEpgService.loadGuide(urls, target, true, false, now + 2),
                                target)
                        && reads.get() == 2,
                "manual guide refresh bypasses both failure cooldowns");
        LiveEpgService.clearCache();
        a.config = config("primary", "healthy");
        LiveCatalog.Source original = LiveController.rawSourcesFor(a).get(0);
        LiveController.loadCatalog(a, original, true);
        a.config = config("primary", "healthy");
        a.config.raw =
                a.config.raw.replace(
                        "\"ct_primary\"", "\"ct_primary\",\"epg\":\"" + base + "second\"");
        LiveController.onWebsiteSourcesChanged(a);
        LiveCatalog.Source replaced = LiveController.rawSourcesFor(a).get(0);
        scenario("good");
        check(
                LiveController.peekCachedCatalog(a, replaced) == null
                        && LiveController.readDiskSnapshot(a, replaced) == null,
                "same key + URL with changed guide cannot inherit the prior snapshot");
        try {
            LiveController.loadCatalog(a, original, false);
            throw new AssertionError("stale source consumed a new guide");
        } catch (IOException expected) {
            check(reads.get() == 0, "stale chooser rejected without a request");
        }
        check(
                (base + "second")
                        .equals(
                                LiveEpgService.firstEpgUrl(
                                        LiveController.loadCatalog(a, replaced, false), "")),
                "same-key EPG update reaches live catalogue");
        a.config = config("primary", "healthy");
        a.config.raw = a.config.raw.replace(base + "primary", base + "different");
        LiveController.onWebsiteSourcesChanged(a);
        scenario("good");
        try {
            LiveController.loadCatalog(a, original, false);
            throw new AssertionError("same-key URL change reused prior selection");
        } catch (IOException expected) {
            check(reads.get() == 0, "stale address cannot be fetched after same-key update");
        }
        LiveCatalog.Source changed = LiveController.rawSourcesFor(a).get(0);
        check(
                LiveController.loadCatalog(a, changed, false).origin.endsWith("different")
                        && reads.get() == 1,
                "new URL fetched under retained source key");
    }

    private static void disconnected(MainActivity a) throws Exception {
        HttpServer local = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        InetSocketAddress endpoint = local.getAddress();
        local.createContext("/", MobileLiveCatalogRecoveryChecks::reply);
        local.start();
        a.config = config("isolated");
        a.config.raw = a.config.raw.replace(base, "http://127.0.0.1:" + endpoint.getPort() + "/");
        LiveCatalog.Source selected = LiveController.rawSourcesFor(a).get(0);
        LiveCatalog.Catalog complete;
        try {
            scenario("good");
            complete = LiveController.loadCatalog(a, selected, true);
        } finally {
            local.stop(0);
        }
        Waves failed = new Waves();
        check(
                LiveController.loadCatalogProgressive(a, selected, true, failed) == complete
                        && failed.failure instanceof java.net.ConnectException,
                "refused TCP connection preserves the current list");
        HttpServer again = HttpServer.create(endpoint, 0);
        again.createContext("/", MobileLiveCatalogRecoveryChecks::reply);
        again.start();
        try {
            scenario("updated");
            check(
                    LiveController.loadCatalog(a, selected, true)
                            .groups
                            .get(0)
                            .channels
                            .get(1)
                            .streams
                            .get(0)
                            .url
                            .endsWith("new-two.m3u8"),
                    "manual refresh reaches the recovered listener");
        } finally {
            again.stop(0);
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
                check(
                        LiveEpgService.isRecentlyFailed(endpoint, System.currentTimeMillis()),
                        "cooldown registered");
            }
        }
        scenario("good");
        LiveController.enrichCatalogWithEpgAsync(a, source, catalog, false, null);
        java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(1);
        LiveController.enrichCatalogWithEpgAsync(a, source, catalog, true, ready::countDown);
        check(
                ready.await(5, java.util.concurrent.TimeUnit.SECONDS)
                        && reads.get() == 1
                        && a.liveSession.epgGuide != null
                        && catalog.groups
                                .get(0)
                                .channels
                                .get(0)
                                .options
                                .get("epg")
                                .contains("恢复节目"),
                "manual catalogue refresh retries through the background cooldown and delivers the guide");
        check(
                !LiveEpgService.isRecentlyFailed(url, System.currentTimeMillis())
                        && LiveEpgService.isRecentlyFailed(
                                base + "other-guide", System.currentTimeMillis()),
                "manual retry clears only the requested guide's failure");
        LiveSession owner = a.liveSession;
        LiveCatalog.Channel row = catalog.groups.get(0).channels.get(0);
        long stale = owner.epgRequestToken.getAndIncrement();
        row.options.put("epg", "新节目");
        LiveController.publishCatalogGuide(
                a,
                source,
                catalog,
                owner.epgGuide,
                LiveController.catalogRevision(),
                owner,
                stale,
                () -> {
                    throw new AssertionError("obsolete repaint");
                });
        check(
                "新节目".equals(row.options.get("epg")),
                "late prewarm cannot replace a newer channel label");
    }

    private static void diagnostics(MainActivity a) throws Exception {
        List<?> events = (List<?>) Class.forName("android.util.Log").getField("events").get(null);
        check(events.isEmpty(), "diagnostics off by default");
        System.setProperty("ct60.mobile", "true");
        try {
            LiveEpgService.clearCache();
            a.config = config("isolated");
            LiveCatalog.Source source = LiveController.rawSourcesFor(a).get(0);
            scenario("status");
            LiveCatalog.Catalog full = LiveController.loadCatalog(a, source, true);
            check(
                    full.channelCount() == 2
                            && events.toString().contains("stage=STATUS reason=EOF")
                            && events.toString().contains("status=200 retry=1"),
                    "early status close and recovery traced");
            scenario("short");
            Waves waves = new Waves();
            check(
                    LiveController.loadCatalogProgressive(a, source, true, waves) == full
                            && waves.failure != null
                            && LiveCatalog.loadFailure(waves.failure).contains("不完整")
                            && events.toString().contains("stage=LENGTH")
                            && events.toString().contains("stage=FALLBACK"),
                    "short fixed-length body classified separately from status failure");
            LiveCatalog.Source sensitive = source.copy();
            sensitive.url += "?private=secret";
            sensitive.headers.put("Authorization", "secret");
            for (String mode : new String[] {"gzip-cut", "bad-charset", "dangling"}) {
                scenario(mode);
                try {
                    LiveCatalog.load(sensitive);
                    throw new AssertionError("malformed fixture accepted");
                } catch (IOException expected) {
                    check(
                            !LiveCatalog.loadFailure(expected).contains("secret"),
                            "no provider details in notices");
                }
            }
            scenario("good");
            long now = System.currentTimeMillis();
            LiveEpgService.reportMissing(full, "");
            LiveEpgService.reportMissing(full, base + "day?ch={name}");
            for (String path : new String[] {"denied2", "invalid", "empty", "guide"}) {
                scenario("good");
                List<String> mirrors = java.util.Arrays.asList(base + "denied", base + path);
                try {
                    LiveEpgService.Guide guide =
                            LiveEpgService.loadGuide(mirrors, null, true, false, now);
                    check(
                            ("empty".equals(path) && guide.isEmpty())
                                    || ("guide".equals(path) && !guide.isEmpty()),
                            "a valid mirror has priority over a denial");
                } catch (Exception failure) {
                    String label = LiveEpgService.failureMessage(failure);
                    check(
                            ("denied2".equals(path) && label.contains("拒绝") && label.contains("授权"))
                                    || ("invalid".equals(path) && label.contains("部分")),
                            "all vs mixed refusal");
                }
                check(reads.get() == 2, "one GET per mirror on denial");
            }
            try {
                LiveEpgService.loadGuide(
                        Collections.singletonList(base + "invalid"), null, true, false, now);
                throw new AssertionError("invalid guide accepted");
            } catch (IOException error) {
                check(
                        LiveEpgService.failureMessage(error).contains("格式"),
                        "format failure is not a refusal");
            }
            LiveEpgService.Guide valid = LiveEpgService.peekCached(base + "guide", now);
            check(
                    valid != null && LiveEpgService.applyGuideToCatalog(full, valid, now) == 1,
                    "one current match among two channels");
            LiveCatalog.Channel unmatched = full.groups.get(0).channels.get(1);
            LiveEpgService.Guide unrelated =
                    LiveEpgService.loadGuide(
                            Collections.singletonList(base + "guide"), unmatched, true, false, now);
            check(
                    !LiveEpgService.covers(unrelated, unmatched)
                            && LiveEpgService.peekCached(base + "guide", now) == valid,
                    "manual unmatched response preserves a complete cached guide");
            check(
                    LiveEpgService.applyGuideToCatalog(full, valid, now + 3600_000L) == 0,
                    "known station with no current slot differs from an unrelated station");
            scenario("empty");
            check(
                    LiveEpgService.refresh(base + "guide", now + 1).isEmpty()
                            && LiveEpgService.peekCached(base + "guide", now + 1) == valid,
                    "a valid empty schedule does not evict a complete one");
            scenario("blocked");
            try {
                LiveEpgService.refresh(base + "guide", now + 2);
                throw new AssertionError("refusal expected");
            } catch (IOException failure) {
                check(
                        reads.get() == 1
                                && LiveEpgService.peekCached(base + "guide", now + 2) == valid,
                        "no retry or cache replacement on refusal");
            }
            scenario("good");
            check(
                    LiveEpgService.refresh(base + "old", now).emptyNotice().contains("时段"),
                    "old guide has no in-window rows");
            check(
                    LiveEpgService.parseXmltvString("<tv><programme channel='bad'/></tv>", now)
                            .emptyNotice()
                            .contains("无效"),
                    "invalid programme rows distinguished from no rows");
            check(
                    !LiveEpgService.refresh(base + "guide", now + 3).isEmpty(),
                    "explicit retry after refusal");
            String output = events.toString();
            for (String required :
                    new String[] {
                        "stage=HTTP_GZIP",
                        "stage=CHARSET",
                        "stage=FORMAT",
                        "state=UNCONFIGURED",
                        "state=UNSUPPORTED",
                        "state=OUTSIDE_WINDOW",
                        "state=EMPTY",
                        "state=INVALID_ROWS",
                        "state=UNMATCHED",
                        "state=NO_CURRENT",
                        "state=REFUSED",
                        "status=403",
                        "state=PARTIAL",
                        "state=FORMAT",
                        "checked=2 matched=1 current=1"
                    }) check(output.contains(required), "missing diagnostic " + required);
            for (String sensitiveText :
                    new String[] {
                        base,
                        "http",
                        "secret",
                        "private",
                        "Authorization",
                        "CCTV",
                        "恢复节目",
                        "hidden",
                        "isolated",
                        "Exception",
                        "<tv"
                    })
                check(
                        !output.contains(sensitiveText),
                        "events contain only counters and fixed categories");
        } finally {
            System.clearProperty("ct60.mobile");
        }
        int count = events.size();
        scenario("good");
        LiveCatalog.load(LiveController.rawSourcesFor(a).get(0));
        check(events.size() == count, "restoring the tag disables tracing in the same process");
    }

    private static void replay(MainActivity a) throws Exception {
        scenario("good");
        a.config = config("east", "west");
        LiveCatalog.Source merged = new LiveCatalog.Source();
        merged.url = LiveQualityPolicy.MERGED_SOURCE_URL;
        LiveCatalog.Catalog catalog = LiveController.loadCatalog(a, merged, true);
        LiveCatalog.Channel channel = catalog.groups.get(0).channels.get(0);
        List<String> urls = LiveEpgService.guideUrls(catalog, "");
        check(
                catalog.channelCount() == 1 && channel.streams.size() == 2 && urls.size() == 2,
                "two M3Us merge one channel with both XMLTV declarations");
        long now = java.time.Instant.parse("2026-12-11T00:15:00Z").toEpochMilli();
        scenario("blocked");
        try {
            LiveEpgService.loadGuide(urls, channel, true, false, now);
            throw new AssertionError("expected two refusals");
        } catch (IOException expected) {
            check(
                    reads.get() == 2 && LiveEpgService.failureMessage(expected).contains("拒绝"),
                    "403 on both declared XMLTV sources, no alternate header probe");
        }
        scenario("good");
        LiveEpgService.Guide guide = LiveEpgService.loadGuide(urls, channel, true, false, now);
        check(
                reads.get() == 2 && !LiveEpgService.isRecentlyFailed(base + "xml", now),
                "same address recovered after manual refresh, other mirror still refused");
        check(
                LiveEpgService.parseXmltvTime("20261211081500 +08:00") == now
                        && LiveEpgService.parseXmltvTime("20261210184500 -0530") == now
                        && LiveEpgService.parseXmltvTime("20261211001500Z") == now,
                "explicit XMLTV offsets and Z agree across midnight on a non-UTC device");
        check(
                LiveEpgService.parseXmltvTime("20260230101500 +0800") == 0
                        && LiveEpgService.parseXmltvTime("20261211001500 +0160") == 0,
                "impossible dates and offsets cannot roll into the valid programme window");
        check(
                guide.programsFor("1", "", channel.name).size() == 3
                        && "财经".equals(guide.currentProgram("1", "", channel.name, now).title)
                        && guide.upcomingPrograms("1", "", channel.name, now, 6).size() == 1,
                "only valid shows survive an ID collision and a missing stop");
        List<LiveEpgService.Program> past = guide.pastPrograms("1", "", channel.name, now, 2);
        check(
                past.size() == 1 && past.get(0).stopMs == now - 900000L,
                "adjacent start closes previous show");
        LiveCatalog.Channel restored =
                LiveCatalog.fromSnapshotJson(LiveCatalog.toSnapshotJson(catalog, 10))
                        .groups
                        .get(0)
                        .channels
                        .get(0);
        int east = restored.streams.get(0).url.endsWith("east.ts") ? 0 : 1;
        LiveEpgService.Replay replay =
                LiveEpgService.resolveReplay(restored, east, "", past.get(0), now);
        check(
                replay != null
                        && replay.stream == restored.streams.get(1 - east)
                        && (base + "west").equals(replay.stream.headers.get("Referer"))
                        && replay.url.equals(
                                base
                                        + "west.ts?from="
                                        + (past.get(0).startMs / 1000L)
                                        + "&len=1800"),
                "disk restore keeps the preferred live-only line separate from the replay template and headers");
        check(
                LiveEpgService.resolveReplay(restored, east, "", past.get(0), now + 2 * 86400000L)
                                == null
                        && LiveEpgService.resolveReplay(
                                        restored,
                                        east,
                                        "",
                                        guide.currentProgram("1", "", channel.name, now),
                                        now)
                                == null,
                "expired and live programmes have no replay action");
        String same =
                "#EXTM3U\n#EXTINF:-1,CCTV-2\n"
                        + base
                        + "dup.ts\n"
                        + "#EXTINF:-1 catchup=\"append\" catchup-days=\"2\" catchup-source=\"&s={utc}\",CCTV-2\n"
                        + base
                        + "dup.ts\n";
        LiveCatalog.Catalog duplicates =
                LiveQualityPolicy.mergeChannelsInCatalog(
                        LiveCatalog.parse(same, base, Collections.emptyMap()),
                        "",
                        false,
                        Collections.emptyMap(),
                        false);
        LiveCatalog.Channel two = duplicates.groups.get(0).channels.get(0);
        LiveEpgService.Replay picked = LiveEpgService.resolveReplay(two, 0, "", past.get(0), now);
        check(
                two.streams.size() == 2
                        && picked != null
                        && picked.url.equals(base + "dup.ts?s=" + past.get(0).startMs / 1000L),
                "equal live URLs can have distinct replay options");
        org.json.JSONObject old =
                new org.json.JSONObject(LiveCatalog.toSnapshotJson(duplicates, 10));
        old.remove("lineReplay");
        org.json.JSONObject row =
                old.getJSONArray("g").getJSONObject(0).getJSONArray("c").getJSONObject(0);
        row.put(
                "o",
                new org.json.JSONObject()
                        .put("catchup-source", "?s={utc}")
                        .put("catchup", "append"));
        for (int i = 0; i < 2; i++) row.getJSONArray("s").getJSONObject(i).remove("o");
        LiveCatalog.Channel legacy =
                LiveCatalog.fromSnapshotJson(old.toString()).groups.get(0).channels.get(0);
        check(
                legacy.streams.size() == 2
                        && LiveEpgService.resolveReplay(legacy, 0, "", past.get(0), now) == null,
                "legacy snapshot keeps live lines without guessing archive ownership");
    }

    private static void revokedQueuedWrite(MainActivity a) throws Exception {
        a.config = config("queued");
        LiveCatalog.Source source = LiveController.rawSourcesFor(a).get(0);
        CompletableFuture<Void> release = new CompletableFuture<>();
        try {
            parkSnapshotWorkers(release);
            scenario("good");
            check(
                    LiveController.loadCatalog(a, source, true).channelCount() == 2
                            && LiveController.LIVE_EXECUTOR.getQueue().size() == 1,
                    "a complete playlist is queued for persistence before revocation");
            a.config = config("healthy");
            LiveController.onWebsiteSourcesChanged(a);
        } finally {
            release.complete(null);
        }
        awaitSnapshotWrites();
        // Re-select the same key and URL to test the file itself, independently of chooser guards.
        a.config = config("queued");
        LiveCatalog.Source restored = LiveController.rawSourcesFor(a).get(0);
        check(
                LiveController.readDiskSnapshot(a, restored) == null,
                "a queued writer from a revoked publication cannot commit");
    }

    private static void lateResponses(MainActivity a) throws Exception {
        HttpServer origin = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(3);
        origin.setExecutor(pool);
        String local = "http://127.0.0.1:" + origin.getAddress().getPort() + "/";
        long now = java.time.Instant.parse("2026-12-11T11:00:00Z").toEpochMilli();
        a.config = config("slow");
        a.config.raw = a.config.raw.replace(base, local);
        LiveCatalog.Source source = LiveController.rawSourcesFor(a).get(0);
        CompletableFuture<Void> releaseWrites = new CompletableFuture<>();
        origin.start();
        try {
            for (String path : new String[] {"slow", "xml", "refusal", "revoked"}) {
                java.util.concurrent.CountDownLatch started =
                        new java.util.concurrent.CountDownLatch(1);
                java.util.concurrent.CountDownLatch finish =
                        new java.util.concurrent.CountDownLatch(1);
                AtomicInteger n = new AtomicInteger();
                boolean list = path.equals("slow");
                if (list) parkSnapshotWorkers(releaseWrites);
                String url = local + path;
                origin.createContext(
                        "/" + path,
                        request -> {
                            try {
                                boolean first = n.incrementAndGet() == 1;
                                if (first) {
                                    started.countDown();
                                    if (!finish.await(8, java.util.concurrent.TimeUnit.SECONDS))
                                        return;
                                    if (path.equals("refusal")) {
                                        request.sendResponseHeaders(403, -1);
                                        return;
                                    }
                                }
                                String body =
                                        list
                                                ? (first ? ONE : GOOD)
                                                : "<tv><programme channel='x' start='20261211100000Z'><title>"
                                                        + (first ? "old" : "new")
                                                        + "</title></programme></tv>";
                                byte[] data = body.getBytes(StandardCharsets.UTF_8);
                                request.sendResponseHeaders(200, data.length);
                                request.getResponseBody().write(data);
                            } catch (InterruptedException stopped) {
                                Thread.currentThread().interrupt();
                            } finally {
                                request.close();
                            }
                        });
                java.util.concurrent.Future<?> old =
                        pool.submit(
                                () -> {
                                    if (list) return LiveController.loadCatalog(a, source, true);
                                    try {
                                        return LiveEpgService.refresh(url, now);
                                    } catch (IOException denied) {
                                        if (!path.equals("refusal")
                                                || !LiveEpgService.failureMessage(denied)
                                                        .contains("拒绝")) throw denied;
                                        return null;
                                    }
                                });
                check(
                        started.await(5, java.util.concurrent.TimeUnit.SECONDS),
                        "first request reached fixture " + path);
                Object current;
                try {
                    if (path.equals("revoked")) {
                        a.config = config("healthy");
                        LiveController.onWebsiteSourcesChanged(a);
                        current = null;
                    } else
                        current =
                                list
                                        ? LiveController.loadCatalog(a, source, true)
                                        : LiveEpgService.refresh(url, now);
                } finally {
                    finish.countDown();
                }
                Object late = old.get(5, TimeUnit.SECONDS);
                if (list) {
                    check(
                            late instanceof LiveCatalog.Catalog
                                    && ((LiveCatalog.Catalog) late).channelCount() == 1,
                            "the one-channel prewarm really completed after the two-channel refresh");
                    check(
                            current == LiveController.peekCachedCatalog(a, source)
                                    && ((LiveCatalog.Catalog) current).channelCount() == 2,
                            "late prewarm cannot overwrite refreshed catalogue");
                    check(
                            LiveController.LIVE_EXECUTOR.getQueue().size() == 1
                                    && LiveController.readDiskSnapshot(a, source) == null,
                            "only the fresh writer is queued after both HTTP responses");
                    releaseWrites.complete(null);
                    awaitSnapshotWrites();
                    check(
                            persisted(a, source, 2),
                            "late prewarm cannot overwrite refreshed disk snapshot");
                } else {
                    check(
                            current == LiveEpgService.peekCached(url, now)
                                    && !LiveEpgService.isRecentlyFailed(url, now),
                            "stale response cannot overwrite guide or start a cooldown: " + path);
                }
            }
        } finally {
            releaseWrites.complete(null);
            origin.stop(0);
            pool.shutdownNow();
        }
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        base = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        server.createContext("/", MobileLiveCatalogRecoveryChecks::reply);
        server.start();
        try {
            MainActivity a = activity();
            exercise(a);
            disconnected(a);
            mapping(a);
            refreshGuide(a);
            diagnostics(a);
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("GMT+05:45"));
            replay(a);
            lateResponses(a);
            revokedQueuedWrite(a);
            System.out.println("MobileLiveCatalogRecoveryChecks " + passed + " passed");
        } finally {
            server.stop(0);
        }
    }
}
