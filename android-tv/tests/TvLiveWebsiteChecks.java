package com.cloud.movie.tv;

import android.content.SharedPreferences;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import org.json.JSONObject;

/** CT-87. Exercise the TV subscription, catalogue, confirmed playback and favourites together. */
public final class TvLiveWebsiteChecks {
    private static final Map<String, SharedPreferences> stores = new HashMap<>();
    private static final List<String> failures = new ArrayList<>();
    private static final CountDownLatch started = new CountDownLatch(1), resume = new CountDownLatch(1);
    private static volatile String response = "ok";
    private static int count;
    private static String base;

    private static synchronized SharedPreferences prefs(String name) {
        return stores.computeIfAbsent(name, file -> {
            Map<String,Object> values = new ConcurrentHashMap<>();
            return (SharedPreferences) Proxy.newProxyInstance(TvLiveWebsiteChecks.class.getClassLoader(),
                    new Class<?>[]{SharedPreferences.class, SharedPreferences.Editor.class}, (p, method, args) -> {
                        String op = method.getName();
                        if (op.equals("getAll")) return new HashMap<>(values);
                        if (op.startsWith("get")) return values.getOrDefault(args[0], args[1]);
                        if (op.startsWith("put")) values.put((String) args[0], args[1]);
                        if (op.equals("apply")) return null;
                        return p;
                    });
        });
    }

    private static void check(boolean ok, String message) {
        count++;
        if (!ok) failures.add(message);
    }

    private static CloudTvSnapshot publish(String tag, String... paths) throws Exception {
        org.json.JSONArray lives = new org.json.JSONArray();
        for (String path : paths) lives.put(new JSONObject().put("name","同名")
                .put("key", "ct_" + ("new".equals(path) ? "one" : path)).put("url", base + path));
        JSONObject body = new JSONObject().put("sites", new org.json.JSONArray()).put("lives", lives);
        return CloudTvSnapshot.receive(null, 200, body.toString(), tag, 2);
    }

    private static MainActivity open(String user, CloudTvSnapshot snapshot) throws Exception {
        Class<?> unsafe = Class.forName("sun.misc.Unsafe");
        Field field = unsafe.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        MainActivity a = (MainActivity) unsafe.getMethod("allocateInstance", Class.class)
                .invoke(field.get(null), MainActivity.class);
        a.prefs = prefs("settings");
        CloudTvTvStation station = CloudTvTvStation.of(a);
        if (!user.equals(station.name())) {
            Field generation = CloudTvTvStation.class.getDeclaredField("epoch");
            generation.setAccessible(true);
            generation.setLong(station, station.generation() + 1);
        }
        Field account = CloudTvTvStation.class.getDeclaredField("session");
        account.setAccessible(true);
        account.set(station, new JSONObject().put("name", user).put("id", user).put("url", "https://ct87.invalid"));
        Method identity = CloudTvTvStation.class.getDeclaredMethod("publishIdentity");
        identity.setAccessible(true);
        identity.invoke(station);
        Method parse = CloudTvTvStation.class.getDeclaredMethod("parseCatalog", CloudTvSnapshot.class);
        parse.setAccessible(true);
        TvWebsiteSources.install(a, station.accountScope(), station.generation(),
                (Cms.Config) parse.invoke(null, snapshot), snapshot.summary());
        return a;
    }

    private static LiveAutoPlayPolicy.ResolvedTarget target(MainActivity a, LiveCatalog.Catalog catalog) {
        List<LiveCatalog.Source> sources = LiveController.sourcesFor(a);
        LiveLineMemory.LastSuccessRecord record = LiveController.lineMemory(a).lastSuccessRecord();
        int index = LiveAutoPlayPolicy.resolveTargetSourceIndex(sources, record, true, false);
        if (index < 0) return null;
        LiveCatalog.Source source = sources.get(index);
        return LiveAutoPlayPolicy.resolveTargetChannel(source, index, LivePreferences.openSession(a, source, catalog),
                Collections.emptySet(), record, "", url -> url);
    }

    private static void confirm(MainActivity a, LiveCatalog.Source source, LiveCatalog.Catalog catalog)
            throws Exception {
        LiveSession session = LivePreferences.openSession(a, source, catalog);
        LiveCatalog.Channel channel = session.channels.get(0);
        session.index = 0;
        a.liveSession = session;
        a.pendingLiveAttempt = new LiveController.LivePlaybackAttempt(7,
                LiveController.snapshotConfig(a, source).subRevision, session, source.selectionKey(),
                catalog.groups.get(0).name, channel, Collections.emptyList(), channel.streams.get(0),
                false, false, catalog.mergedSingleSource, "");
        Cms.Site site = new Cms.Site();
        site.key = "live";
        Cms.Episode ep = new Cms.Episode();
        ep.media.put("live", true).put("_liveAttemptId", 7);
        check(LiveController.commitConfirmedLiveSuccess(a, site, ep, 0, 0, true), "confirmed selection");
        check(LivePreferences.toggleFavorite(a, channel), "favourite added");
    }

    private static void exercise() throws Exception {
        CloudTvSnapshot initial = publish("start", "one", "two");
        MainActivity a = open("A", initial);
        LiveCatalog.Source first = LiveController.rawSourcesFor(a).get(0);
        LiveController.CatalogConfigSnapshot before = LiveController.snapshotConfig(a, first);
        LiveCatalog.Catalog catalog = LiveController.loadCatalog(a, first, before, false);
        confirm(a, first, catalog);
        check(target(a, catalog) != null, "original auto-play");
        response = "503";
        LiveController.CatalogRefresh update = LiveController.loadCatalogKeepingSnapshot(a, first, before, true);
        check(update.failure != null && update.catalog == catalog, "503 keeps current complete playlist");
        response = "ok";

        LiveController.clearCatalogCache();
        CloudTvSnapshot disk = new CloudTvSnapshot(new JSONObject(new String(initial.encode(), StandardCharsets.UTF_8)));
        a = open("A", CloudTvSnapshot.receive(disk, 304, "", "start", 1));
        LiveCatalog.Source restored = LiveController.rawSourcesFor(a).get(0);
        check(LiveController.peekCachedCatalog(a, restored) == null && !LivePreferences.loadFavorites(a).isEmpty(),
                "TV restart retains subscription and favourites, no fabricated channel cache");
        LiveCatalog.Catalog fresh = LiveController.loadCatalog(a, restored, false);
        check(target(a, fresh) != null, "304 retains confirmed target");
        MainActivity sorted = open("A", publish("sort", "two", "one"));
        check(target(sorted, fresh) != null && !LivePreferences.loadFavorites(sorted).isEmpty(),
                "reorder preserves confirmed target and favourite");
        LiveLineMemory.LastSuccessRecord captured = LiveController.lineMemory(a).lastSuccessRecord();
        MainActivity b = open("B", initial);
        check(LiveAutoPlayPolicy.resolveTargetSourceIndex(LiveController.sourcesFor(b), captured, true, false) < 0,
                "late A record accepted for B");
        check(LiveController.rawSourcesFor(a).isEmpty(), "A picker still active after switch");
        check(LivePreferences.loadFavorites(a).isEmpty(), "old activity exposed favourites after switch");
        LiveCatalog.Catalog other = LiveController.loadCatalog(b, LiveController.rawSourcesFor(b).get(0), false);
        check(target(b, other) == null, "B auto-played A's channel");
        check(LivePreferences.loadFavorites(b).isEmpty(), "B inherited A's favourites");
        check(LiveController.lineMemory(b).lastSuccessRecord() == null, "B inherited A's success record");
        String vod = "{\"sites\":[{\"key\":\"ct_vod\",\"type\":1,\"name\":\"VOD\","
                + "\"api\":\"https://ct87.invalid/cms\"}],\"lives\":";
        CloudTvSnapshot removed = publish("removed", "two");
        String mixed = vod + new JSONObject(removed.raw).getJSONArray("lives") + "}";
        MainActivity remaining = open("A", CloudTvSnapshot.receive(initial, 200, mixed, "mixed", 3));
        check(remaining.config.sites.size() == 1 && LiveController.rawSourcesFor(remaining).size() == 1,
                "mixed VOD and remaining live feed");
        check(LiveController.rawSourcesFor(a).isEmpty(), "A-B-A revived first A picker");
        LiveCatalog.Source sibling = LiveController.rawSourcesFor(remaining).get(0);
        LiveCatalog.Catalog siblingCatalog = LiveController.loadCatalog(remaining, sibling, false);
        check(target(remaining, siblingCatalog) == null, "retired key cannot select sibling");
        LiveSession visible = LivePreferences.openSession(remaining, sibling, siblingCatalog);
        check(visible.displayGroups.size() == 1 && !LivePreferences.loadFavorites(remaining).isEmpty(),
                "absent favourite creates no playable row and remains saved");
        MainActivity vodOnly = open("A", CloudTvSnapshot.receive(removed, 200, vod + "[]}", "vod", 4));
        check(vodOnly.config.sites.size() == 1 && LiveController.sourcesFor(vodOnly).isEmpty()
                && target(vodOnly, fresh) == null, "VOD survives empty lives");

        MainActivity replaced = open("A", publish("changed", "new", "two"));
        LiveCatalog.Source current = LiveController.rawSourcesFor(replaced).get(0);
        LiveCatalog.Catalog newList = LiveController.loadCatalog(replaced, current, false);
        check(newList.groups.get(0).channels.get(0).streams.get(0).url.endsWith("new.ts"), "new URL only");
        check(target(replaced, newList) == null, "same ID and name auto-played replacement URL");
        check(LiveController.peekCachedCatalog(replaced, first) == null, "old choice peeked replacement");
        check(LivePreferences.openSession(replaced, current, newList).displayGroups.size() == 1,
                "same-key replacement inherited favourite row");
        LiveCatalog.Source merged = LiveController.sourcesFor(replaced).get(0);
        LiveCatalog.Catalog aggregate = LiveController.loadCatalog(replaced, merged, true);
        confirm(replaced, merged, aggregate);
        check(target(replaced, aggregate) != null, "aggregate has a confirmed channel");
        MainActivity changed = open("A", publish("new-merge", "one", "two"));
        LiveCatalog.Source newMerge = LiveController.sourcesFor(changed).get(0);
        LiveCatalog.Catalog changedList = LiveController.loadCatalog(changed, newMerge, true);
        check(target(changed, changedList) == null, "changed aggregate auto-played retired selection");
        LiveController.CatalogConfigSnapshot pending = LiveController.snapshotConfig(changed, newMerge);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            response = "wait";
            Future<?> old = worker.submit(() ->
                    LiveController.loadCatalogKeepingSnapshot(changed, newMerge, pending, true));
            check(started.await(5, TimeUnit.SECONDS), "refresh in flight");
            changed.config = null;
            LiveController.onWebsiteCatalogChanged(changed);
            resume.countDown();
            try { old.get(5, TimeUnit.SECONDS); check(false, "late playlist returned after removal"); }
            catch (ExecutionException ex) { check(ex.getCause() instanceof IOException, "late response refused"); }
            CloudTvSnapshot empty = publish("empty");
            MainActivity cold = open("A", CloudTvSnapshot.receive(empty, 304, "", "empty", 2));
            check(LiveController.sourcesFor(cold).isEmpty() && target(cold, newList) == null,
                    "empty publication plus 304 prevents auto-play");
        } finally { resume.countDown(); worker.shutdownNow(); }
        if (!failures.isEmpty()) throw new AssertionError(failures);
        System.out.println("CT-87 TV website checks passed: " + count);
    }

    public static void main(String[] args) throws Exception {
        android.app.Activity.class.getField("livePrefs").set(null,
                (Function<String, SharedPreferences>) TvLiveWebsiteChecks::prefs);
        HttpServer site = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        base = "http://127.0.0.1:" + site.getAddress().getPort() + "/";
        site.createContext("/", request -> {
            try {
                if ("503".equals(response)) { request.sendResponseHeaders(503, -1); return; }
                if ("wait".equals(response)) { started.countDown(); resume.await(8, TimeUnit.SECONDS); }
                String path = request.getRequestURI().getPath();
                String name = "/two".equals(path) ? "Radio" : "News";
                byte[] data = ("#EXTM3U\n#EXTINF:-1 tvg-id=\"" + name + "\" group-title=\"G\","
                        + name + "\n" + path + ".ts\n").getBytes(StandardCharsets.UTF_8);
                request.sendResponseHeaders(200, data.length);
                request.getResponseBody().write(data);
            } catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
            finally { request.close(); }
        });
        site.start();
        try { exercise(); } finally { site.stop(0); }
    }
}
