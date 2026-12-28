package com.cloud.movie;

import android.content.SharedPreferences;
import com.cloud.movie.MobileLivePage.EmptyState;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;

/** CT-87. Published website payload -> real live picker, GZIP cache and preview memory. */
public final class MobileLiveWebsiteChecks {
    private static final Map<String, Map<String, Object>> files = new HashMap<>();
    private static final List<String> failures = new ArrayList<>();
    private static int checks;
    private static String base;
    private static final AtomicInteger requests = new AtomicInteger();
    private static final CountDownLatch entered = new CountDownLatch(1),
            finish = new CountDownLatch(1);
    private static volatile boolean offline, delay;

    public static synchronized SharedPreferences preferences(String name) {
        Map<String, Object> values =
                files.computeIfAbsent(name, ignored -> new ConcurrentHashMap<>());
        return (SharedPreferences)
                Proxy.newProxyInstance(
                        MobileLiveWebsiteChecks.class.getClassLoader(),
                        new Class<?>[] {SharedPreferences.class, SharedPreferences.Editor.class},
                        (p, method, args) -> {
                            String op = method.getName();
                            if ("getAll".equals(op)) return new HashMap<>(values);
                            if (op.startsWith("get")) return values.getOrDefault(args[0], args[1]);
                            if (op.startsWith("put")) values.put((String) args[0], args[1]);
                            if ("apply".equals(op)) return null;
                            return p;
                        });
    }

    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) failures.add(what);
    }

    private static String feed(String key, String path) {
        return "{\"key\":\"ct_" + key + "\",\"name\":\"同名\",\"url\":\"" + base + path + "\"}";
    }

    private static CloudTvSnapshot publication(String revision, String... feeds) throws Exception {
        String body = "{\"sites\":[],\"lives\":[" + String.join(",", feeds) + "]}";
        return CloudTvSnapshot.receive(null, 200, body, revision, 1);
    }

    // Only inject a local identity, never a credential or HTTP login.
    private static MainActivity open(String user, CloudTvSnapshot data) throws Exception {
        Class<?> unsafe = Class.forName("sun.misc.Unsafe");
        Field singleton = unsafe.getDeclaredField("theUnsafe");
        singleton.setAccessible(true);
        MainActivity a =
                (MainActivity)
                        unsafe.getMethod("allocateInstance", Class.class)
                                .invoke(singleton.get(null), MainActivity.class);
        a.prefs = preferences("main");
        CloudTvSession session = CloudTvSession.get(a);
        if (!user.equals(session.username())) {
            Field epoch = CloudTvSession.class.getDeclaredField("epoch");
            epoch.setAccessible(true);
            epoch.setLong(session, session.generation() + 1);
        }
        Field active = CloudTvSession.class.getDeclaredField("active");
        active.setAccessible(true);
        active.set(
                session,
                new JSONObject()
                        .put("origin", "https://ct87.invalid")
                        .put("userId", user)
                        .put("username", user)
                        .put("kind", "android_phone"));
        Method publish = CloudTvSession.class.getDeclaredMethod("publishIdentity");
        publish.setAccessible(true);
        publish.invoke(session);
        CloudTvManagedCatalog.Snapshot parsed =
                new CloudTvManagedCatalog.Snapshot(session.owner(), data);
        MobileWebsiteSources.install(
                a, parsed.owner, session.generation(), parsed.config, data.summary());
        MobileLivePage.subscriptionResult(a, session.generation(), parsed, false, false);
        return a;
    }

    private static void rejected(MainActivity a, LiveCatalog.Source old) throws Exception {
        int before = requests.get();
        try {
            LiveController.loadCatalog(a, old, false);
            check(false, "retired choice returned a catalogue");
        } catch (IOException revoked) {
            check(requests.get() == before, "retired choice fetched playlist");
        }
    }

    private static EmptyState message(MainActivity a) {
        return MobileLivePage.emptyState(a, LiveController.sourcesFor(a));
    }

    private static void emptyLivePage(CloudTvSnapshot vod, CloudTvSnapshot mixed) throws Exception {
        EmptyState vodOnly = message(open("A", vod));
        check(
                vodOnly == EmptyState.EMPTY
                        && !vodOnly.hint.contains("登录")
                        && vodOnly.hint.contains("账号与设备")
                        && vodOnly.hint.contains("刷新订阅和设置"),
                "VOD-only subscription explains where to refresh without prompting sign-in");
        CloudTvSnapshot none = publication("none");
        MainActivity a = open("A", none);
        CloudTvSession session = CloudTvSession.get(a);
        long gen = session.generation();
        CloudTvManagedCatalog.Snapshot empty =
                new CloudTvManagedCatalog.Snapshot(session.owner(), none);
        check(
                a.config == null && message(a) == EmptyState.EMPTY,
                "published empty is not a failure");

        // Keep the same null Config on screen across failure, cached fallback and successful retry.
        List<EmptyState> renders = new ArrayList<>();
        Field ui = MainActivity.class.getDeclaredField("ui");
        ui.setAccessible(true);
        ui.set(a, new android.os.Handler());
        a.formFactor = TvLayoutPolicy.FORM_PHONE;
        a.current = new MainActivity.Screen(() -> renders.add(message(a)));
        a.current.home = true;
        MobileRootShell.activeTab = MobileRootShell.TAB_LIVE;
        MobileLivePage.subscriptionResult(a, gen, null, false, true);
        check(
                message(a) == EmptyState.UNAVAILABLE
                        && message(a).title.contains("失败")
                        && message(a).hint.contains("刷新订阅和设置"),
                "failed subscription has retry guidance");
        empty.fromCache = true;
        MobileLivePage.subscriptionResult(a, gen, empty, false, true);
        empty.fromCache = false;
        MobileLivePage.subscriptionResult(a, gen, empty, false, true);
        MobileLivePage.subscriptionResult(a, gen, empty, false, true);
        check(
                renders.equals(
                        Arrays.asList(EmptyState.UNAVAILABLE, EmptyState.CACHED, EmptyState.EMPTY)),
                "only changed notices refresh the visible empty tab: " + renders);
        MobileLivePage.subscriptionResult(a, gen, null, true, false);
        check(message(a) == EmptyState.DENIED && message(a).title.contains("未授权"), "access denied");
        CloudTvManagedCatalog.Snapshot restored =
                new CloudTvManagedCatalog.Snapshot(session.owner(), mixed);
        MobileWebsiteSources.install(a, restored.owner, gen, restored.config, mixed.summary());
        MobileLivePage.subscriptionResult(a, gen, restored, false, false);
        check(
                message(a) == null && LiveController.sourcesFor(a).size() == 1,
                "restored feed replaces the notice");

        // Model the UI after sign-out. The HTTPS suite exercises actual credential invalidation.
        Field identity = CloudTvSession.class.getDeclaredField("currentIdentity");
        identity.setAccessible(true);
        identity.set(session, null);
        Field epoch = CloudTvSession.class.getDeclaredField("epoch");
        epoch.setAccessible(true);
        epoch.setLong(session, gen + 1);
        check(
                message(a) == EmptyState.GUEST && message(a).hint.contains("登录大会员"),
                "explicit logout");
        CloudTvMobilePanel.sessionExpired(session, gen + 1);
        check(
                message(a) == EmptyState.EXPIRED && message(a).hint.contains("重新登录"),
                "expired login");
        MainActivity next = open("B", vod);
        MobileLivePage.subscriptionResult(next, gen, null, true, false);
        check(
                message(next) == EmptyState.EMPTY && message(a) == EmptyState.UNKNOWN,
                "old account publication, denial and login expiry do not follow the new owner");
    }

    private static void run() throws Exception {
        String one = feed("one", "list"), two = feed("two", "other");
        CloudTvSnapshot both = publication("initial", one, two);
        MainActivity a = open("A", both);
        List<LiveCatalog.Source> sources = LiveController.rawSourcesFor(a);
        check(
                sources.size() == 2 && LiveCatalog.findSourceIndex(sources, "ct_one") == 0,
                "live-only picker");
        LiveCatalog.Source src = sources.get(0);
        LiveCatalog.Catalog catalog = LiveController.loadCatalog(a, src, true);
        LiveCatalog.Group group = catalog.groups.get(0);
        LiveCatalog.Channel watched = group.channels.get(1);
        MobileLivePage.saveLastChannel(a, src, group, 0, watched, watched.streams.get(0));
        MobileLiveCatalogRecoveryChecks.awaitSnapshotWrites();
        LiveCatalog.Catalog saved = LiveController.readDiskSnapshot(a, src);
        check(saved != null && saved.channelCount() == 2, "saved complete disk copy");

        // Simulate process-local memory loss without calling clearCatalogCache (also deletes disk).
        Field cache = LiveController.class.getDeclaredField("CATALOG_CACHE");
        cache.setAccessible(true);
        Map<?, ?> ram = (Map<?, ?>) cache.get(null);
        synchronized (ram) {
            ram.clear();
        }
        offline = true;
        CloudTvSnapshot disk =
                new CloudTvSnapshot(
                        new JSONObject(new String(both.encode(), StandardCharsets.UTF_8)));
        CloudTvSnapshot same = CloudTvSnapshot.receive(disk, 304, "", "initial", 2);
        MainActivity reopened = open("A", same);
        List<LiveCatalog.Source> again = LiveController.rawSourcesFor(reopened);
        LiveCatalog.Source current = again.get(0);
        LiveCatalog.Catalog cached = LiveController.loadCatalog(reopened, current, true);
        MobileLivePage.LiveRelayoutState memory =
                MobileLivePage.readLastChannelState(reopened, again, current);
        check(
                memory != null
                        && MobileLivePage.resolveRestoredChannel(cached, 0, memory)
                                == cached.groups.get(0).channels.get(1),
                "same account offline channel after 304");

        MainActivity reordered = open("A", publication("sort", two, one.replace("同名", "改名")));
        List<LiveCatalog.Source> renamed = LiveController.rawSourcesFor(reordered);
        check(
                LiveCatalog.findSourceIndex(renamed, "ct_one") == 1
                        && MobileLivePage.readLastChannelState(reordered, renamed, renamed.get(1))
                                != null,
                "a rename or reorder preserves a valid channel");

        MainActivity b = open("B", both);
        check(
                LiveController.rawSourcesFor(reopened).isEmpty(),
                "A activity still offers live feeds after switch");
        List<LiveCatalog.Source> theirs = LiveController.rawSourcesFor(b);
        check(LiveController.peekCachedCatalog(b, theirs.get(0)) == null, "B inherited A RAM");
        check(LiveController.readDiskSnapshot(b, theirs.get(0)) == null, "B inherited A disk");
        check(
                MobileLivePage.readLastChannelState(b, theirs, theirs.get(0)) == null,
                "B inherited A channel");
        try {
            LiveController.loadCatalog(b, theirs.get(0), true);
            check(false, "B returned A playlist on 503");
        } catch (IOException expected) {
            check(
                    message(b) == null && LiveCatalog.loadFailure(expected).contains("503"),
                    "playlist failure stays on the channel retry path");
        }

        String vod =
                "{\"sites\":[{\"key\":\"ct_vod\",\"type\":1,\"name\":\"VOD\","
                        + "\"api\":\"https://ct87.invalid/cms\"}],\"lives\":";
        CloudTvSnapshot mixed =
                CloudTvSnapshot.receive(both, 200, vod + "[" + two + "]}", "mixed", 3);
        MainActivity only = open("A", mixed);
        check(only.config.sites.size() == 1, "mixed retains VOD");
        check(LiveController.rawSourcesFor(reopened).isEmpty(), "A-B-A revived first A picker");
        check(LiveController.rawSourcesFor(only).size() == 1, "remaining source");
        rejected(only, src);
        check(
                LiveController.peekCachedCatalog(only, src) == null
                        && !LiveController.isCachedCatalogSoftFresh(only, src),
                "peek exposed removed source");
        check(LiveController.readDiskSnapshot(only, src) == null, "removed disk copy reachable");
        check(
                MobileLivePage.readLastChannelState(only, LiveController.rawSourcesFor(only), src)
                        == null,
                "retired picker returned channel");

        CloudTvSnapshot noFeeds = CloudTvSnapshot.receive(mixed, 200, vod + "[]}", "vod", 4);
        MainActivity vodOnly = open("A", noFeeds);
        check(
                vodOnly.config.sites.size() == 1 && LiveController.sourcesFor(vodOnly).isEmpty(),
                "empty lives keeps VOD and hides all feeds");
        rejected(vodOnly, src);

        offline = false;
        MainActivity replacement = open("A", publication("new", feed("one", "new"), two));
        List<LiveCatalog.Source> updated = LiveController.rawSourcesFor(replacement);
        rejected(replacement, src);
        check(
                MobileLivePage.readLastChannelState(replacement, updated, updated.get(0)) == null,
                "same key new URL inherited old channel");
        check(
                LiveController.loadCatalog(replacement, updated.get(0), false)
                        .groups
                        .get(0)
                        .channels
                        .get(1)
                        .streams
                        .get(0)
                        .url
                        .endsWith("/new.ts"),
                "new address used");

        List<LiveCatalog.Source> multi = LiveController.sourcesFor(replacement);
        LiveCatalog.Source merged = multi.get(0);
        LiveCatalog.Catalog all = LiveController.loadCatalog(replacement, merged, true);
        LiveCatalog.Group top = all.groups.get(0);
        LiveCatalog.Channel first = top.channels.get(0);
        MobileLivePage.saveLastChannel(replacement, merged, top, 0, first, first.streams.get(0));
        check(
                MobileLivePage.readLastChannelState(replacement, multi, merged) != null,
                "aggregate remembered");
        MainActivity changed = open("A", publication("changed-merge", two, feed("third", "third")));
        List<LiveCatalog.Source> next = LiveController.sourcesFor(changed);
        check(
                MobileLivePage.readLastChannelState(changed, next, next.get(0)) == null,
                "aggregate inherited a removed member's channel");
        rejected(changed, merged);

        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            delay = true;
            Future<?> late =
                    worker.submit(() -> LiveController.loadCatalog(changed, next.get(1), true));
            check(entered.await(5, TimeUnit.SECONDS), "refresh reached loopback");
            CloudTvSnapshot empty = publication("empty");
            changed.config =
                    new CloudTvManagedCatalog.Snapshot(CloudTvSession.get(changed).owner(), empty)
                            .config;
            LiveController.onWebsiteSourcesChanged(changed);
            finish.countDown();
            try {
                late.get(5, TimeUnit.SECONDS);
                check(false, "late refresh accepted");
            } catch (ExecutionException ex) {
                check(ex.getCause() instanceof IOException, "late refresh rejected");
            }
            MainActivity cold = open("A", CloudTvSnapshot.receive(empty, 304, "", "empty", 1));
            check(LiveController.sourcesFor(cold).isEmpty(), "valid empty list survives 304");
            check(
                    LiveController.peekCachedCatalog(cold, updated.get(0)) == null,
                    "empty exposed old memory");
            rejected(cold, updated.get(0));
        } finally {
            finish.countDown();
            worker.shutdownNow();
        }
        emptyLivePage(noFeeds, mixed);
        if (!failures.isEmpty()) throw new AssertionError(failures);
        System.out.println("CT-87/93 mobile website checks passed: " + checks);
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        base = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        server.createContext(
                "/",
                exchange -> {
                    requests.incrementAndGet();
                    try {
                        if (delay) {
                            entered.countDown();
                            finish.await(8, TimeUnit.SECONDS);
                        }
                        if (offline) {
                            exchange.sendResponseHeaders(503, -1);
                            return;
                        }
                        byte[] data =
                                ("#EXTM3U\n#EXTINF:-1,First\nfirst.ts\n#EXTINF:-1,News\n"
                                                + exchange.getRequestURI().getPath()
                                                + ".ts\n")
                                        .getBytes(StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(200, data.length);
                        exchange.getResponseBody().write(data);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    } finally {
                        exchange.close();
                    }
                });
        server.start();
        try {
            run();
        } finally {
            server.stop(0);
        }
    }
}
