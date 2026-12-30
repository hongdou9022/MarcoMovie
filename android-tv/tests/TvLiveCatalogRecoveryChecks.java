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
    private static final String LIST =
            "#EXTM3U\n#EXTINF:-1,CCTV-1\none.ts\n#EXTINF:-1,CCTV-2\ntwo.ts\n";
    private static final String GUIDE =
            "<tv><programme channel=\"news\" start=\"20261211100000 +0000\""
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
            if ("retry".equals(action))
                action =
                        n == 1
                                ? "cut"
                                : "identity"
                                                .equals(
                                                        request.getRequestHeaders()
                                                                .getFirst("Accept-Encoding"))
                                        ? "ok"
                                        : "offline";
            if ("resume".equals(action)) {
                boolean partial =
                        request.getRequestHeaders().containsKey("Range")
                                || request.getRequestHeaders().containsKey("If-Range");
                action = n == 1 || partial ? "206" : "new";
            }
            if ("retry-format".equals(action)) action = n == 1 ? "dangling" : "ok";
            if ("crc-retry".equals(action))
                action =
                        n == 1
                                ? "gzip-crc"
                                : "identity"
                                                .equals(
                                                        request.getRequestHeaders()
                                                                .getFirst("Accept-Encoding"))
                                        ? "new"
                                        : "offline";
            if ("drop".equals(action)) return;
            if ("before-status".equals(action)
                    && !"identity".equals(request.getRequestHeaders().getFirst("Accept-Encoding")))
                return;
            if ("denied".equals(action) || path.startsWith("/refused")) {
                request.sendResponseHeaders(403, -1);
                return;
            }
            if ("offline".equals(action)) {
                request.sendResponseHeaders(503, -1);
                return;
            }
            String body = "/guide".equals(path) ? GUIDE : LIST;
            if ("/finance".equals(path))
                body = GUIDE.replace("news", "CCTV2").replace("完整节目", "财经");
            if ("/empty".equals(path) || "empty-guide".equals(action)) body = "<tv/>";
            if ("/daily".equals(path))
                body =
                        "empty-day".equals(action)
                                ? "{\"epg_data\":[]}"
                                : "{\"epg_data\":[{\"start\":\"12:00\",\"end\":\"12:30\",\"title\":\"恢复\"}]}";
            if ("/healthy".equals(path))
                body = body.replace("CCTV-1", "CCTV-3").replace("CCTV-2", "CCTV-4");
            if ("/invalid".equals(path)) body = "<tv><private>";
            if ("/stale".equals(path)) body = GUIDE.replace("20261211", "20001211");
            if (path.equals("/live-a") || path.equals("/live-b")) {
                boolean archive = path.equals("/live-b");
                body =
                        "#EXTM3U url-tvg=\""
                                + base
                                + (archive ? "lineup" : "refused")
                                + "\"\n"
                                + "#EXTINF:-1 tvg-id=\"12\""
                                + (archive
                                        ? " catchup=\"append\" catchup-days=\"1\""
                                                + " catchup-source=\"&begin={utc}&duration={duration}\""
                                        : "")
                                + ",CCTV-2\n"
                                + "#EXTVLCOPT:http-referrer="
                                + base
                                + (archive ? "archive" : "normal")
                                + "\n"
                                + (archive ? "replay.ts" : "live.ts")
                                + "\n";
            }
            if (path.equals("/lineup")) {
                body =
                        "<tv><channel id='12'><display-name>中央十二套</display-name></channel>"
                                + "<channel id='f'><display-name>央视二套</display-name></channel>"
                                + "<programme channel='12' start='20261211010000Z'><title>错台</title></programme>"
                                + "<programme channel='f' start='20261211185930 +0800'><title>快讯</title></programme>"
                                + "<programme channel='f' start='20261211073000 -03:30' stop='20261211120000Z'><title>财经</title></programme>"
                                + "<programme channel='f' start='20261211120000Z' stop='20261211130000Z'><title>预告</title></programme></tv>";
            }
            if ("dangling".equals(action)) body += "#EXTINF:-1,Missing\n";
            if ("xml-cut".equals(action)) body = GUIDE.replace("</tv>", "");
            if ("xml-bad".equals(action)) body = GUIDE.replace("</title>", "");
            if ("wrapped".equals(action)) body = "<html>" + GUIDE + "</html>";
            if ("json-tail".equals(action)) body = JSON_GUIDE + "{";
            if ("new".equals(action))
                body = body.replace("two.ts", "v2.ts").replace("完整节目", "更新节目");
            if ("cut".equals(action) && !"/guide".equals(path))
                body = "#EXTM3U\n#EXTINF:-1,Unexpected\nbad.ts\n";
            if ("txt".equals(action)) body = "CCTV-1,one.ts\nCCTV-2,https://";
            if ("classic".equals(action)) body = body.replace("\n", "\r");
            if ("missing".equals(action)) body = body.replace("one.ts", "# no address");
            if ("cut-url".equals(action)) body = body.replace("two.ts", "http:/");
            if ("charset".equals(action))
                request.getResponseHeaders().set("Content-Type", "text/plain;charset=bad-charset");
            if ("gzip-gbk".equals(action)) body = body.replace("CCTV-2", "财经");
            byte[] bytes =
                    "gzip-gbk".equals(action)
                            ? body.getBytes("GBK")
                            : body.getBytes(StandardCharsets.UTF_8);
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
                if ("gzip-trailer".equals(action))
                    bytes = java.util.Arrays.copyOf(bytes, bytes.length - 7);
                if (!"gzip-gbk".equals(action))
                    request.getResponseHeaders().set("Content-Encoding", "gzip");
            }
            if ("range".equals(action))
                request.getResponseHeaders().set("Content-Range", "bytes 0-10/20");
            int size = bytes.length + ("cut".equals(action) || "gzip-cut".equals(action) ? 100 : 0);
            request.sendResponseHeaders(
                    "206".equals(action) ? 206 : 200, "chunks".equals(action) ? 0 : size);
            request.getResponseBody().write(bytes);
        } finally {
            request.close();
        }
    }

    private static Cms.Config website(boolean includePrimary) {
        Cms.Config config = new Cms.Config();
        config.raw =
                "{\"lives\":["
                        + (includePrimary
                                ? "{\"key\":\"ct_main\",\"name\":\"综合\",\"url\":\""
                                        + base
                                        + "list\"},"
                                : "")
                        + "{\"key\":\"ct_other\",\"name\":\"对照\",\"url\":\""
                        + base
                        + "healthy\"}]}";
        return config;
    }

    private static void catalog() throws Exception {
        Class<?> unsafe = Class.forName("sun.misc.Unsafe");
        Field instance = unsafe.getDeclaredField("theUnsafe");
        instance.setAccessible(true);
        MainActivity a =
                (MainActivity)
                        unsafe.getMethod("allocateInstance", Class.class)
                                .invoke(instance.get(null), MainActivity.class);
        a.config = website(true);
        LiveCatalog.Source source = LiveController.rawSourcesFor(a).get(0);
        LiveController.CatalogConfigSnapshot snap = LiveController.snapshotConfig(a, source);
        scenario("cut");
        try {
            LiveController.loadCatalogKeepingSnapshot(a, source, snap, true);
            throw new AssertionError("truncated first response accepted");
        } catch (IOException expected) {
            check(
                    requests.get() == 2 && LiveController.peekCachedCatalog(snap) == null,
                    "no incomplete cache on first load and only one retry");
        }
        for (String kind : new String[] {"chunks", "gzip", "retry"}) {
            scenario(kind);
            LiveCatalog.Catalog result = LiveController.loadCatalog(a, source, snap, true);
            check(
                    result.channelCount() == 2 && requests.get() == ("retry".equals(kind) ? 2 : 1),
                    "TV complete response " + kind);
        }
        LiveCatalog.Source bounded = source.copy();
        bounded.headers.put("range", "bytes=5-");
        bounded.headers.put("if-range", "opaque");
        scenario("resume");
        check(
                LiveCatalog.load(bounded)
                                .groups
                                .get(0)
                                .channels
                                .get(1)
                                .streams
                                .get(0)
                                .url
                                .endsWith("v2.ts")
                        && requests.get() == 2
                        && bounded.headers.containsKey("range"),
                "TV recovery starts a full GET even if the source provided a media range");
        scenario("classic");
        check(LiveCatalog.load(source).channelCount() == 2, "TV reads CR-separated EXTINF entries");
        scenario("crc-retry");
        check(
                LiveCatalog.load(source)
                                .groups
                                .get(0)
                                .channels
                                .get(1)
                                .streams
                                .get(0)
                                .url
                                .endsWith("v2.ts")
                        && requests.get() == 2,
                "TV discards CRC failure and uses only the new identity response");
        scenario("retry-format");
        check(
                LiveCatalog.load(source).channelCount() == 2 && requests.get() == 2,
                "TV drops missing final URL and uses the complete retry");
        scenario("gzip-gbk");
        check(
                "财经".equals(LiveCatalog.load(source).groups.get(0).channels.get(1).name),
                "TV sniffs GBK after decompressing a gzip file");
        LiveCatalog.Catalog before = LiveController.peekCachedCatalog(snap);
        scenario("drop");
        LiveController.CatalogRefresh interrupted =
                LiveController.loadCatalogKeepingSnapshot(a, source, snap, true);
        check(
                interrupted.catalog == before
                        && LiveCatalog.loadFailure(interrupted.failure).contains("响应前"),
                "TV repeated status EOF retains the complete catalogue and reports the correct stage");
        for (String kind :
                new String[] {
                    "cut",
                    "gzip-cut",
                    "gzip-trailer",
                    "range",
                    "206",
                    "offline",
                    "dangling",
                    "txt",
                    "cut-url",
                    "missing",
                    "charset"
                }) {
            scenario(kind);
            LiveController.CatalogRefresh kept =
                    LiveController.loadCatalogKeepingSnapshot(a, source, snap, true);
            String notice = LiveCatalog.loadFailure(kept.failure);
            if ("gzip-trailer".equals(kind))
                check(notice.contains("压缩"), "TV identifies gzip truncation");
            if ("dangling".equals(kind))
                check(notice.contains("播放地址"), "TV identifies missing URL");
            if ("charset".equals(kind))
                check(notice.contains("编码"), "TV identifies charset failure");
            check(
                    kept.catalog == before
                            && kept.failure != null
                            && requests.get() <= 2
                            && LiveController.peekCachedCatalog(snap) == before,
                    "TV keeps previous catalogue for " + kind);
        }
        scenario("new");
        LiveController.CatalogRefresh fresh =
                LiveController.loadCatalogKeepingSnapshot(a, source, snap, true);
        check(
                fresh.failure == null
                        && fresh.catalog != before
                        && fresh.catalog
                                .groups
                                .get(0)
                                .channels
                                .get(1)
                                .streams
                                .get(0)
                                .url
                                .endsWith("v2.ts"),
                "updated second channel replaces its old request");
        LiveSession session = new LiveSession(source, fresh.catalog);
        session.index = 0;
        check(
                session.queueStep(1)
                        && session.peekQueuedTarget() == 1
                        && session.channels.get(session.peekQueuedTarget()).name.equals("CCTV-2"),
                "remote channel step follows the updated channel list");
        check(
                session.queueStep(1)
                        && session.takeQueuedStep() == 0
                        && session.peekQueuedTarget() == -1,
                "rapid steps wrap at the last channel and settle once");
        previewAfterEmpty(a, session, snap);
        scenario("ok");
        LiveCatalog.Source aggregate = new LiveCatalog.Source();
        aggregate.url = LiveQualityPolicy.MERGED_SOURCE_URL;
        LiveCatalog.Catalog full = LiveController.loadCatalog(a, aggregate, true);
        check(full.channelCount() == 4, "complete aggregate has both feeds");
        scenario("cut");
        LiveCatalog.Catalog healthy = LiveController.loadCatalog(a, aggregate, true);
        check(
                healthy.channelCount() == 2 && requests.get() == 3 && healthy.missingSources == 1,
                "healthy sibling still available with a missing-source warning");
        check(
                LiveController.peekCachedCatalog(a, aggregate) == full,
                "a partial TV aggregate cannot replace the full cached catalogue");
        scenario("ok");
        LiveCatalog.Catalog repaired = LiveController.loadCatalog(a, aggregate, true);
        check(
                repaired.channelCount() == 4
                        && repaired.missingSources == 0
                        && LiveController.peekCachedCatalog(a, aggregate) == repaired,
                "TV replaces the cached aggregate and clears the notice when both feeds recover");
        a.config = website(true);
        a.config.raw = a.config.raw.replace(base + "list", base + "replaced");
        LiveController.CatalogConfigSnapshot replaced = LiveController.snapshotConfig(a, source);
        scenario("ok");
        try {
            LiveController.loadCatalogKeepingSnapshot(a, source, replaced, true);
            throw new AssertionError("old chooser submitted its URL under the new key");
        } catch (IOException expected) {
            check(
                    requests.get() == 0 && LiveController.peekCachedCatalog(replaced) == null,
                    "same-key replacement rejects an old selection even with a fresh snapshot");
        }
        LiveCatalog.Source active = LiveController.rawSourcesFor(a).get(0);
        LiveCatalog.Catalog replacement = LiveController.loadCatalog(a, active, replaced, true);
        check(
                requests.get() == 1 && replacement.origin.endsWith("replaced"),
                "the new selection can fetch the replacement URL");
        try {
            LiveController.loadCatalogKeepingSnapshot(a, source, replaced, false);
            throw new AssertionError("obsolete picker consumed the new feed's cache");
        } catch (IOException expected) {
            check(
                    requests.get() == 1
                            && LiveController.peekCachedCatalog(replaced) == replacement,
                    "stale chooser cannot consume or evict the valid replacement cache");
        }
        a.config = website(false);
        scenario("offline");
        try {
            LiveController.loadCatalogKeepingSnapshot(a, source, snap, true);
            throw new AssertionError("retired subscription returned a fallback");
        } catch (IOException expected) {
            check(
                    requests.get() == 0
                            && LiveController.peekCachedCatalog(a, aggregate) == null
                            && LiveCatalog.findSourceIndex(
                                            LiveController.rawSourcesFor(a), "ct_main")
                                    < 0,
                    "old snapshot is ineligible once a feed has been disabled");
        }
        check(
                LiveController.loadCatalog(a, LiveController.rawSourcesFor(a).get(0), true)
                                .channelCount()
                        == 2,
                "retained source still works");
        listenerRecovery(a);
        replay(a);
    }

    private static void previewAfterEmpty(
            MainActivity a, LiveSession session, LiveController.CatalogConfigSnapshot snapshot)
            throws Exception {
        a.liveSession = session;
        String url = base + "finance";
        session.catalog.options.put("x-tvg-url", url);
        long now = Instant.parse("2026-12-11T11:00:00Z").toEpochMilli();
        java.lang.reflect.Method publish =
                LiveController.class.getDeclaredMethod(
                        "publishEpg",
                        MainActivity.class,
                        LiveSession.class,
                        String.class,
                        LiveEpgService.Request.class,
                        String.class,
                        LiveEpgService.Guide.class,
                        boolean.class,
                        LiveEpgService.Issue.class);
        publish.setAccessible(true);
        LiveEpgService.Guide[] observed = new LiveEpgService.Guide[1];
        LiveEpgService.Request denied =
                new LiveEpgService.Request(url, Collections.emptyMap(), null);
        session.beginEpgRequest(denied, null);
        publish.invoke(
                null,
                a,
                session,
                session.source.selectionKey(),
                denied,
                snapshot.cacheKey(),
                null,
                true,
                LiveEpgService.Issue.REFUSED);
        check(
                session.epgLoadFailed
                        && session.missingProgramme().contains("拒绝")
                        && session.epgIssue.label.contains("授权"),
                "TV refusal reaches the inspector and dialog");
        LiveEpgService.Guide preview = null;
        for (String state : new String[] {"empty-guide", "gzip-preview", "ok", "later-preview"}) {
            LiveEpgService.Request request =
                    new LiveEpgService.Request(url, Collections.emptyMap(), null);
            observed[0] = null;
            session.beginEpgRequest(
                    request,
                    (guide, update) -> {
                        if (update == LiveSession.EpgUpdate.COMPLETE) observed[0] = guide;
                    });
            scenario(state);
            LiveEpgService.Guide fresh =
                    "later-preview".equals(state)
                            ? preview
                            : LiveEpgService.refresh(url, Collections.emptyMap(), null, now);
            publish.invoke(
                    null,
                    a,
                    session,
                    session.source.selectionKey(),
                    request,
                    snapshot.cacheKey(),
                    fresh,
                    true,
                    null);
            publish.invoke(
                    null,
                    a,
                    session,
                    session.source.selectionKey(),
                    denied,
                    snapshot.cacheKey(),
                    null,
                    true,
                    LiveEpgService.Issue.REFUSED);
            check(session.epgIssue == null, "superseded refusal cannot replace " + state);
            check(
                    observed[0] == session.epgGuide
                            && !session.epgLoading
                            && !session.epgLoadFailed,
                    "TV callback completes with current guide after " + state);
            if ("empty-guide".equals(state)) {
                check(
                        observed[0] == fresh && fresh.isEmpty(),
                        "initial valid empty guide delivered");
            } else if ("gzip-preview".equals(state)) {
                preview = fresh;
                check(
                        fresh.truncated()
                                && observed[0] == fresh
                                && observed[0].currentProgram("", "", "CCTV-2", now) != null,
                        "usable preview replaces the empty session guide in the listener");
                check(
                        LiveController.peekCachedGuide(a, session.source) == null
                                && LiveEpgService.peekMemoryCached(url, now) == null,
                        "neither catalogue nor EPG cache stores the preview as a complete guide");
            } else {
                check(
                        !observed[0].truncated()
                                && !observed[0].isEmpty()
                                && LiveController.peekCachedGuide(a, session.source) == observed[0]
                                && LiveEpgService.peekMemoryCached(url, now) == observed[0],
                        "complete guide replaces the preview and survives a later preview");
            }
        }
        LiveEpgService.Guide original = session.epgGuide;
        LiveCatalog.Channel absent = new LiveCatalog.Channel();
        absent.name = "CCTV-12";
        LiveEpgService.Guide unrelated =
                LiveEpgService.refresh(url, Collections.emptyMap(), null, now, absent);
        LiveEpgService.Request other =
                new LiveEpgService.Request(url, Collections.emptyMap(), null);
        session.beginEpgRequest(other, null);
        publish.invoke(
                null,
                a,
                session,
                session.source.selectionKey(),
                other,
                snapshot.cacheKey(),
                unrelated,
                true,
                null);
        check(
                unrelated.unmatched
                        && session.epgGuide == original
                        && LiveController.peekCachedGuide(a, session.source) == original,
                "unmatched manual response leaves a complete TV session and cache intact");
        a.liveSession = null;
    }

    private static void listenerRecovery(MainActivity a) throws Exception {
        HttpServer origin = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        InetSocketAddress address = origin.getAddress();
        origin.createContext("/", TvLiveCatalogRecoveryChecks::serve);
        a.config = website(true);
        a.config.raw =
                a.config.raw.replace(
                        base + "list", "http://127.0.0.1:" + address.getPort() + "/tv");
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
        LiveController.CatalogRefresh offline =
                LiveController.loadCatalogKeepingSnapshot(a, live, revision, true);
        check(
                offline.catalog == prior && offline.failure instanceof java.net.ConnectException,
                "TV retains its last complete snapshot on real TCP refusal");
        HttpServer recovery = HttpServer.create(address, 0);
        recovery.createContext("/", TvLiveCatalogRecoveryChecks::serve);
        recovery.start();
        try {
            scenario("new");
            LiveController.CatalogRefresh reloaded =
                    LiveController.loadCatalogKeepingSnapshot(a, live, revision, true);
            check(
                    reloaded.failure == null
                            && reloaded.catalog != prior
                            && reloaded.catalog
                                    .groups
                                    .get(0)
                                    .channels
                                    .get(1)
                                    .streams
                                    .get(0)
                                    .url
                                    .endsWith("v2.ts"),
                    "TV explicitly refreshes the updated channel on reconnection");
        } finally {
            recovery.stop(0);
        }
    }

    private static void guide(File cache) throws Exception {
        long now = Instant.parse("2026-12-11T11:00:00Z").toEpochMilli();
        String url = base + "guide";
        check(
                !LiveEpgService.parseXmltv(JSON_GUIDE.getBytes(StandardCharsets.UTF_8), now)
                        .isEmpty(),
                "complete multi-channel JSON still loads");
        scenario("gzip");
        LiveEpgService.Guide original =
                LiveEpgService.refresh(url, Collections.emptyMap(), cache, now);
        check(!original.isEmpty(), "complete gzip EPG accepted");
        for (String kind :
                new String[] {
                    "cut",
                    "range",
                    "206",
                    "gzip-trailer",
                    "xml-cut",
                    "xml-bad",
                    "wrapped",
                    "json-tail"
                }) {
            scenario(kind);
            try {
                LiveEpgService.refresh(url, Collections.emptyMap(), cache, now + 1);
                throw new AssertionError("invalid EPG accepted " + kind);
            } catch (IOException expected) {
                check(
                        LiveEpgService.peekMemoryCached(url, now + 2) == original
                                && "完整节目"
                                        .equals(
                                                LiveEpgService.readCached(url, cache, now + 2)
                                                        .currentProgram("news", "", "", now)
                                                        .title),
                        "old EPG survives " + kind);
            }
        }
        scenario("empty-guide");
        check(
                LiveEpgService.refresh(url, Collections.emptyMap(), cache, now + 2).isEmpty()
                        && LiveEpgService.peekMemoryCached(url, now + 2) == original
                        && !LiveEpgService.readCached(url, cache, now + 2).isEmpty(),
                "valid empty XMLTV differs from transport failure and preserves complete EPG caches");
        scenario("ok");
        LiveEpgService.Guide fallback =
                LiveEpgService.refresh(base + "empty," + url, Collections.emptyMap(), cache, now);
        check(
                fallback.currentProgram("news", "", "", now) != null,
                "a valid empty first mirror cannot win over a complete second schedule");
        LiveCatalog.Channel target = new LiveCatalog.Channel();
        target.name = "CCTV-2";
        String mirrors = url + "," + base + "finance";
        LiveEpgService.Guide channelRetry =
                LiveEpgService.refresh(mirrors, Collections.emptyMap(), cache, now, target);
        check(
                "财经".equals(channelRetry.currentProgram("", "", "CCTV-2", now).title)
                        && LiveEpgService.peekMemoryCached(mirrors, now) == channelRetry,
                "manual retry selects a full mirror covering the requested channel");
        target.name = "CCTV-12";
        check(
                !LiveEpgService.refresh(mirrors, Collections.emptyMap(), cache, now + 1, target)
                                .isEmpty()
                        && LiveEpgService.peekMemoryCached(mirrors, now + 1) == channelRetry,
                "no matching mirror preserves the previous cached guide");
        String pair =
                "<tv><channel id=\"1\"><display-name>中央一套</display-name></channel>"
                        + "<channel id=\"22\"><display-name>央视二套</display-name></channel>"
                        + GUIDE.substring(4, GUIDE.length() - 5)
                                .replace("news", "1")
                                .replace("完整节目", "综合")
                        + GUIDE.substring(4).replace("news", "22").replace("完整节目", "财经");
        LiveEpgService.Guide mapped =
                LiveEpgService.parseXmltv(pair.getBytes(StandardCharsets.UTF_8), now);
        check(
                "综合".equals(mapped.currentProgram("", "", "CCTV-1", now).title)
                        && "财经".equals(mapped.currentProgram("1", "", "CCTV-2", now).title),
                "CCTV channel names correct a numeric ID pointing to the wrong channel");
        check(
                mapped.currentProgram("1", "", "CCTV-12", now) == null,
                "a conflicting ID cannot re-enter via compact, relaxed or canonical aliases");
        String daily = base + "daily?ch={name}&date={date}";
        scenario("empty-day");
        LiveEpgService.ChannelProgramsResult noRows =
                LiveEpgService.fetchChannelProgramsResult(
                        daily, "", "", "Station", now, Collections.emptyMap());
        check(
                noRows.success && noRows.programs.isEmpty() && requests.get() == 1,
                "confirmed empty provider response starts a short cooldown");
        scenario("ok");
        check(
                LiveEpgService.fetchChannelProgramsResult(
                                        daily, "", "", "Station", now, Collections.emptyMap())
                                .programs
                                .isEmpty()
                        && requests.get() == 0,
                "automatic query honours the successful empty cache");
        check(
                "恢复"
                                .equals(
                                        LiveEpgService.fetchChannelProgramsResult(
                                                        daily,
                                                        "",
                                                        "",
                                                        "Station",
                                                        now,
                                                        Collections.emptyMap(),
                                                        true)
                                                .programs
                                                .get(0)
                                                .title)
                        && requests.get() == 1,
                "manual day refresh ignores the old empty cache");
        scenario("offline");
        check(
                !LiveEpgService.fetchChannelProgramsResult(
                                        daily, "", "", "Station", now, Collections.emptyMap(), true)
                                .success
                        && !LiveEpgService.fetchChannelProgramsResult(
                                        daily, "", "", "Station", now, Collections.emptyMap())
                                .programs
                                .isEmpty(),
                "failed explicit refresh leaves the just recovered day readable");
        scenario("new");
        check(
                "更新节目"
                        .equals(
                                LiveEpgService.refresh(url, Collections.emptyMap(), cache, now + 3)
                                        .currentProgram("news", "", "", now)
                                        .title),
                "reconnected TV can fetch a fresh schedule");
    }

    private static void diagnostics(File cache) throws Exception {
        java.util.List<?> events =
                (java.util.List<?>) Class.forName("android.util.Log").getField("events").get(null);
        check(events.isEmpty(), "TV live diagnostics default off");
        System.setProperty("ct60.tv", "true");
        LiveCatalog.Source source = LiveCatalog.sources(website(true).raw, "").get(0);
        try {
            source.url += "?private=secret";
            source.headers.put("Authorization", "secret");
            scenario("before-status");
            LiveCatalog.Catalog full = LiveCatalog.load(source);
            String output = events.toString();
            check(
                    full.channelCount() == 2
                            && output.contains("stage=STATUS reason=EOF")
                            && output.contains("status=200 retry=1"),
                    "real TV adapter retries before status");
            for (String kind : new String[] {"cut", "gzip-crc", "dangling", "charset"}) {
                scenario(kind);
                try {
                    LiveCatalog.load(source);
                    throw new AssertionError("TV accepted damaged content");
                } catch (IOException expected) {
                    check(
                            !LiveCatalog.loadFailure(expected).contains("secret")
                                    && !LiveCatalog.loadFailure(expected).contains("响应前"),
                            "sanitized body failure notice");
                }
            }
            long now = Instant.parse("2026-12-11T11:00:00Z").toEpochMilli();
            String first = base + "refused1";
            String pair = first + "," + base + "refused2";
            for (String other : new String[] {"refused2", "invalid", "empty", "finance"}) {
                scenario("ok");
                try {
                    LiveEpgService.Guide result =
                            LiveEpgService.refresh(
                                    first + "," + base + other, Collections.emptyMap(), cache, now);
                    check(
                            ("empty".equals(other) && result.isEmpty())
                                    || ("finance".equals(other) && !result.isEmpty()),
                            "a valid alternate wins over a 403");
                    result.reportCoverage(full, now);
                    result.reportCoverage(full, now + 4 * 3600_000L);
                } catch (LiveEpgService.GuideFailure failure) {
                    check(
                            ("refused2".equals(other)
                                            && failure.issue == LiveEpgService.Issue.REFUSED
                                            && failure.issue.label.contains("授权"))
                                    || ("invalid".equals(other)
                                            && failure.issue == LiveEpgService.Issue.PARTIAL),
                            "all refusals vs mixed failure");
                }
                check(
                        requests.get() == 2,
                        "TV does not probe rejected guides with different headers");
            }
            LiveEpgService.Flights flights = new LiveEpgService.Flights();
            LiveEpgService.Request request =
                    new LiveEpgService.Request(pair, Collections.emptyMap(), null);
            AtomicInteger replies = new AtomicInteger();
            LiveEpgService.Flights.Receiver verify =
                    (guide, complete, issue) -> {
                        if (guide == null && complete && issue == LiveEpgService.Issue.REFUSED)
                            replies.incrementAndGet();
                    };
            check(
                    flights.join(request, verify) && !flights.join(request, verify),
                    "TV guide errors coalesce");
            LiveEpgService.loadWithOutcome(
                    null,
                    () -> LiveEpgService.refresh(pair, Collections.emptyMap(), cache, now),
                    (guide, complete, issue) -> flights.publish(request, guide, complete, issue));
            check(replies.get() == 2, "both waiting sessions receive a typed refusal");
            try {
                LiveEpgService.refresh(base + "invalid", Collections.emptyMap(), cache, now);
                throw new AssertionError("malformed TV guide accepted");
            } catch (LiveEpgService.GuideFailure failure) {
                check(
                        failure.issue == LiveEpgService.Issue.FORMAT,
                        "format failure independent of refusal");
            }
            check(
                    LiveEpgService.parseXmltv(
                                    "<tv><programme channel='hidden'/></tv>"
                                            .getBytes(StandardCharsets.UTF_8),
                                    now)
                            .emptyNotice()
                            .contains("无效"),
                    "invalid TV rows are not a date miss");
            check(
                    LiveEpgService.refresh(base + "stale", Collections.emptyMap(), cache, now)
                            .emptyNotice()
                            .contains("时段"),
                    "stale programmes outside supported window");
            String url = base + "guide";
            LiveEpgService.Guide good =
                    LiveEpgService.refresh(url, Collections.emptyMap(), cache, now);
            good.reportCoverage(full, now);
            scenario("denied");
            try {
                LiveEpgService.refresh(url, Collections.emptyMap(), cache, now + 1);
                throw new AssertionError("TV 403 expected");
            } catch (LiveEpgService.GuideFailure failure) {
                check(
                        failure.issue == LiveEpgService.Issue.REFUSED
                                && requests.get() == 1
                                && LiveEpgService.peekMemoryCached(url, now + 2) == good
                                && !LiveEpgService.readCached(url, cache, now + 2).isEmpty(),
                        "TV preserves complete RAM and disk after denial");
            }
            scenario("new");
            check(
                    "更新节目"
                            .equals(
                                    LiveEpgService.refresh(
                                                    url, Collections.emptyMap(), cache, now + 3)
                                            .currentProgram("news", "", "", now)
                                            .title),
                    "manual XMLTV refresh after recovery");
            for (String marker : new String[] {"{date}", "%7Bdate%7D"}) {
                String template = base + "daily?date=" + marker;
                scenario("206");
                check(
                        !LiveEpgService.fetchChannelProgramsResult(
                                                template,
                                                "cctv1.cn",
                                                "CCTV1",
                                                "CCTV-1",
                                                now,
                                                Collections.emptyMap(),
                                                true)
                                        .success
                                && requests.get() == 2,
                        "date-only template has exactly one retry across three aliases");
                scenario("denied");
                LiveEpgService.ChannelProgramsResult rejected =
                        LiveEpgService.fetchChannelProgramsResult(
                                template,
                                "cctv1.cn",
                                "CCTV1",
                                "CCTV-1",
                                now,
                                Collections.emptyMap(),
                                true);
                check(
                        !rejected.success && rejected.error.contains("拒绝") && requests.get() == 1,
                        "per-day denial stops alias probing");
            }
            output = events.toString();
            for (String required :
                    new String[] {
                        "stage=BODY",
                        "stage=HTTP_GZIP",
                        "stage=CHARSET",
                        "stage=FORMAT",
                        "status=403",
                        "state=REFUSED",
                        "state=PARTIAL",
                        "state=FORMAT",
                        "state=EMPTY",
                        "state=OUTSIDE_WINDOW",
                        "state=INVALID_ROWS",
                        "state=UNMATCHED",
                        "state=NO_CURRENT",
                        "checked=2 matched=1 current=1"
                    }) check(output.contains(required), "TV diagnostic " + required);
            for (String forbidden :
                    new String[] {
                        base,
                        "http",
                        "secret",
                        "private",
                        "Authorization",
                        "CCTV",
                        "完整节目",
                        "更新节目",
                        "财经",
                        "news",
                        "refused1",
                        "Exception",
                        "<tv"
                    })
                check(
                        !output.contains(forbidden),
                        "TV diagnostics avoid all provider and request content");
        } finally {
            System.clearProperty("ct60.tv");
        }
        int size = events.size();
        scenario("ok");
        LiveCatalog.load(source);
        check(events.size() == size, "TV log level changes take effect immediately");
    }

    private static void replay(MainActivity a) throws Exception {
        scenario("ok");
        a.config = website(true);
        a.config.raw =
                a.config
                        .raw
                        .replace(base + "list", base + "live-a")
                        .replace(base + "healthy", base + "live-b");
        LiveCatalog.Source source = new LiveCatalog.Source();
        source.url = LiveQualityPolicy.MERGED_SOURCE_URL;
        LiveCatalog.Catalog catalog = LiveController.loadCatalog(a, source, true);
        LiveCatalog.Channel channel = catalog.groups.get(0).channels.get(0);
        String mirrors = LiveEpgService.joinEpgUrls(LiveCatalog.declaredEpgUrls(catalog));
        check(
                catalog.channelCount() == 1
                        && channel.streams.size() == 2
                        && LiveEpgService.splitEpgUrls(mirrors).length == 2,
                "TV aggregates both live and replay M3Us");
        long now = Instant.parse("2026-12-11T11:00:00Z").toEpochMilli();
        scenario("denied");
        try {
            LiveEpgService.refresh(mirrors, Collections.emptyMap(), null, now, channel);
            throw new AssertionError("both XMLTV endpoints refused");
        } catch (LiveEpgService.GuideFailure failure) {
            check(
                    requests.get() == 2 && failure.issue == LiveEpgService.Issue.REFUSED,
                    "TV 403 on both declared mirrors needs a manual refresh");
        }
        scenario("ok");
        LiveEpgService.Guide guide =
                LiveEpgService.refresh(mirrors, Collections.emptyMap(), null, now, channel);
        check(
                "财经".equals(guide.currentProgram("12", "", channel.name, now).title)
                        && guide.upcomingPrograms("12", "", channel.name, now, 2).size() == 1,
                "TV uses the recovered guide's matching channel at the exact programme boundary");
        LiveEpgService.Program item = guide.pastPrograms("12", "", channel.name, now, 1).get(0);
        int preferred = channel.streams.get(0).url.endsWith("live.ts") ? 0 : 1;
        LiveEpgService.CatchupCandidate selected =
                LiveEpgService.resolveCatchupStream(
                        channel, "", preferred, item.startMs, item.stopMs, null, now);
        check(
                selected != null
                        && selected.stream == channel.streams.get(1 - preferred)
                        && selected.url.equals(
                                base + "replay.ts?begin=" + (now / 1000 - 30) + "&duration=30")
                        && (base + "archive").equals(selected.headers.get("Referer")),
                "TV replays the exact 30-second interval with the archive line's headers");
        check(
                LiveEpgService.resolveCatchupStream(
                                        channel, "", preferred, item.startMs, 0L, null, now)
                                == null
                        && LiveEpgService.resolveCatchupStream(
                                        channel,
                                        "",
                                        preferred,
                                        item.startMs,
                                        item.stopMs,
                                        null,
                                        now + 86400000L)
                                == null,
                "TV rejects unknown ends and expired archive windows");
        String revision = LiveController.snapshotConfig(a, source).subRevision;
        LiveSession session = new LiveSession(source, catalog);
        session.enterReplay(channel, -1);
        check(
                session.index == 0 && session.returnStreamFor(channel) == null,
                "standalone TV guide binds replay to the selected channel before the first live tune");
        session.enterReplay(channel, preferred);
        session.enterReplay(channel, -1);
        check(
                session.returnStreamFor(channel) == channel.streams.get(preferred)
                        && session.returnStreamFor(channel) != selected.stream,
                "replaying twice preserves the original live line, not the archive line");
        session.leaveReplay();
        check(
                session.returnStreamFor(channel) == null,
                "a new live tune clears transient replay state");
        a.liveSession = session;
        a.pendingLiveAttempt =
                new LiveController.LivePlaybackAttempt(
                        3,
                        revision,
                        session,
                        source.selectionKey(),
                        "",
                        channel,
                        Collections.emptyList(),
                        selected.stream,
                        true,
                        false,
                        false,
                        "");
        Cms.Episode episode = new Cms.Episode();
        episode.media.put("live", true).put("_liveAttemptId", 2);
        check(
                !LiveController.ownsLiveAttempt(a, episode),
                "late callback cannot fail over a newer tune");
        episode.media.put("_liveAttemptId", 3);
        check(
                LiveController.ownsLiveAttempt(a, episode),
                "current attempt owns failover and memory");
        Cms.Site site = new Cms.Site();
        site.key = "live";
        a.config = website(false);
        check(
                !LiveController.ownsLiveAttempt(a, episode)
                        && !LiveController.commitConfirmedLiveSuccess(a, site, episode, 0, 0, true),
                "a disabled subscription revokes the playing attempt before teardown");
        a.pendingLiveAttempt = null;
        a.liveSession = null;
    }

    private static void race(File cache, boolean disable) throws Exception {
        HttpServer mirror = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        java.util.concurrent.ExecutorService workers =
                java.util.concurrent.Executors.newFixedThreadPool(3);
        mirror.setExecutor(workers);
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        AtomicInteger arrivals = new AtomicInteger();
        mirror.createContext(
                "/",
                exchange -> {
                    try {
                        boolean slow = arrivals.incrementAndGet() == 1;
                        if (slow) {
                            entered.countDown();
                            if (!release.await(8, java.util.concurrent.TimeUnit.SECONDS)) return;
                        }
                        byte[] xml =
                                GUIDE.replace("完整节目", slow ? "old" : "new")
                                        .getBytes(StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(200, xml.length);
                        exchange.getResponseBody().write(xml);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    } finally {
                        exchange.close();
                    }
                });
        mirror.start();
        String url = "http://127.0.0.1:" + mirror.getAddress().getPort() + "/guide";
        long time = Instant.parse("2026-12-11T11:00:00Z").toEpochMilli();
        try {
            java.util.concurrent.Future<LiveEpgService.Guide> slow =
                    workers.submit(
                            () -> LiveEpgService.refresh(url, Collections.emptyMap(), cache, time));
            check(
                    entered.await(5, java.util.concurrent.TimeUnit.SECONDS),
                    "first TV XMLTV GET in flight");
            if (disable) {
                LiveController.invalidateFeedCache();
                release.countDown();
                slow.get(5, java.util.concurrent.TimeUnit.SECONDS);
                check(
                        LiveEpgService.peekMemoryCached(url, time) == null
                                && LiveEpgService.readCached(url, cache, time) == null,
                        "TV invalidation prevents late EPG writes even without a replacement request");
                return;
            }
            // Fill the four cache slots, then simulate a small backwards wall-clock correction.
            for (int i = 0; i < 4; i++) {
                LiveEpgService.refresh(
                        url + "?copy=" + i, Collections.emptyMap(), cache, time + 1000 + i);
            }
            LiveEpgService.Guide latest =
                    LiveEpgService.refresh(url, Collections.emptyMap(), cache, time);
            release.countDown();
            check(
                    "old"
                            .equals(
                                    slow.get(5, java.util.concurrent.TimeUnit.SECONDS)
                                            .currentProgram("news", "", "", time)
                                            .title),
                    "late request completed last");
            LiveEpgService.Guide disk = LiveEpgService.readCached(url, cache, time);
            check(
                    disk != null && new File(cache, "live-epg").listFiles().length == 4,
                    "cache eviction keeps the just-committed guide despite a backwards clock step");
            check(
                    LiveEpgService.peekMemoryCached(url, time) == latest
                            && "new".equals(disk.currentProgram("news", "", "", time).title),
                    "overlapping TV XMLTV downloads with identical timestamps keep newer RAM and disk");
        } finally {
            release.countDown();
            mirror.stop(0);
            workers.shutdownNow();
        }
    }

    private static void timeAndReplay() throws Exception {
        long now = Instant.parse("2026-12-11T11:00:00Z").toEpochMilli();
        check(
                LiveEpgService.parseXmltvTime("2026-12-11T16:45:00+05:45") == now
                        && LiveEpgService.parseXmltvTime("20261211073000 -0330") == now,
                "TV guide interprets both positive and negative fractional hour offsets");
        check(
                LiveEpgService.parseXmltvTime("20260229120000Z") == 0
                        && LiveEpgService.parseXmltvTime("20261211100000 +0800junk") == 0
                        && LiveEpgService.parseXmltvTime("20261211100000 -0060") == 0,
                "invalid civil dates and malformed timezones are not active programmes");
        String broken = GUIDE.replace("120000 +0000", "090000 +0000");
        check(
                LiveEpgService.parseXmltvString(broken, now).isEmpty()
                        && LiveEpgService.parseXmltvString(
                                        GUIDE.replace("120000 +0000", "bad"), now)
                                .isEmpty(),
                "explicit invalid stops are not open-ended programmes");
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        base = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        server.createContext("/", TvLiveCatalogRecoveryChecks::serve);
        server.start();
        try {
            catalog();
            guide(new File(args[0]));
            diagnostics(new File(args[0]));
            timeAndReplay();
            race(new File(args[0]), true);
            race(new File(args[0]), false);
            System.out.println("TvLiveCatalogRecoveryChecks " + passed + " passed");
        } finally {
            server.stop(0);
        }
    }
}
