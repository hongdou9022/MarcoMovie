package com.cloud.movie.tv;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.json.*;

/** Executes real CMS HTTP pagination, coordinator limits and revocation; no Android UI/device. */
public final class TvSearchHostChecks {
    static int checks;

    static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        checks++;
        System.out.println("PASS " + label);
    }

    static Cms.Listing page(int page, int pages, int first, int count) {
        Cms.Listing out = new Cms.Listing();
        out.page = page;
        out.pageCount = pages;
        for (int i = first; i < first + count; i++) {
            Cms.Video v = new Cms.Video();
            v.id = "v" + i;
            v.title = "Title " + i;
            out.videos.add(v);
        }
        return out;
    }

    static void checkNativeSearchPage() throws Exception {
        for (String owner :
                Arrays.asList(
                        "GlobalSearchScreen",
                        "TvDetailAllSourceSearchDialog",
                        "TvDetailHost",
                        "TvInPlayerSourceSwitcher",
                        "CatalogScreen",
                        "PlaybackController",
                        "DetailScreen")) {
            java.nio.file.Path ownerFile =
                    java.nio.file.Paths.get(
                            "android-tv",
                            "src",
                            "main",
                            "java",
                            TvSearchHostChecks.class
                                    .getPackage()
                                    .getName()
                                    .replace('.', java.io.File.separatorChar),
                            owner + ".java");
            String source =
                    new String(java.nio.file.Files.readAllBytes(ownerFile), StandardCharsets.UTF_8);
            boolean routesThroughSelector = source.contains("TvNativeCheckClient.fetchPage(");
            if ("CatalogScreen".equals(owner)) {
                String detailHost =
                        new String(
                                java.nio.file.Files.readAllBytes(
                                        ownerFile.resolveSibling("TvDetailHost.java")),
                                StandardCharsets.UTF_8);
                int methodStart = detailHost.indexOf("static List<Cms.Video> searchCardMatches(");
                int methodEnd = detailHost.indexOf("\n    }", methodStart);
                routesThroughSelector =
                        source.contains(
                                        "(site, q) -> TvDetailHost.searchCardMatches(a, ctx, site, work, q)")
                                && methodStart >= 0
                                && methodEnd > methodStart
                                && detailHost
                                        .substring(methodStart, methodEnd)
                                        .contains("TvNativeCheckClient.fetchPage(");
            }
            check(
                    routesThroughSelector && !source.contains("eng.search("),
                    owner + " routes background TV search through the private-process selector");
        }
        check(
                TvNativeSearchPage.affected(3, "csp_Bili")
                        && !TvNativeSearchPage.affected(3, "csp_BiliOther")
                        && !TvNativeSearchPage.affected(1, "csp_Bili")
                        && !TvNativeSearchPage.affected(3, null),
                "private-process route follows the actual native Bili entry and type");
        Cms.Config config = new Cms.Config();
        Cms.Site bili = new Cms.Site();
        bili.type = 3;
        bili.api = "csp_Bili";
        bili.jar = "https://One.example:443/pkg/../base.jar;md5;AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
        config.sites.add(bili);
        TvNativeSearchPage.Family family = new TvNativeSearchPage.Family(config);
        TvNativeSearchPage.Family.Cache empty = d -> null;
        check(
                family.contains(
                        "https://one.example/base.jar;MD5;aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                        empty,
                        0),
                "Different native entries with the same normalized package stay outside the UI process");
        check(
                !family.contains("https://two.example/base.jar", empty, 0),
                "The same site or package filename from another warehouse is not an identity");
        check(
                !family.contains("//two.example/base.jar", empty, 0),
                "A scheme-relative declaration preserves its original scope without an exception");
        check(
                TvNativeSearchPage.canRun(200, 199) && !TvNativeSearchPage.canRun(200, 200),
                "An isolated page that has already expired cannot begin plugin work");
        Thread.currentThread().interrupt();
        try {
            check(!TvNativeSearchPage.canRun(200, 100), "An interrupted queued job cannot start");
        } finally {
            Thread.interrupted();
        }
        check(
                !family.contains(
                        "https://one.example/base.jar;md5;bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                        empty,
                        0),
                "A distinct declared digest must not match based on its filename");
        TvNativeSearchPage.Family.Cache cached =
                declaration ->
                        declaration.equals(bili.jar)
                                        || declaration.equals("https://mirror.example/plugin.jar")
                                ? "verified-content"
                                : null;
        check(
                family.contains("https://mirror.example/plugin.jar", cached, 6000),
                "Verified cached package aliases are recognized even after a first cold lookup");
        check(
                !new TvNativeSearchPage.Family(new Cms.Config()).contains(bili.jar, cached, 6000),
                "A source replacement starts with a separate family index");
        String raw =
                new JSONObject()
                        .put("page", 2)
                        .put("pagecount", 5)
                        .put(
                                "list",
                                new JSONArray()
                                        .put(
                                                new JSONObject()
                                                        .put("vod_id", "v2")
                                                        .put("vod_name", "片中")
                                                        .put("vod_remarks", "第2集")))
                        .toString();
        java.io.ByteArrayOutputStream packet = new java.io.ByteArrayOutputStream();
        TvNativeSearchPage.write(raw, packet);
        byte[] body = packet.toByteArray();
        String parsed = TvNativeSearchPage.read(new java.io.ByteArrayInputStream(body));
        Cms.Listing result = Cms.listing(parsed);
        check(
                parsed.equals(raw)
                        && result.page == 2
                        && result.pageCount == 5
                        && result.videos.size() == 1
                        && "v2".equals(result.videos.get(0).id),
                "real search page, UTF-8 fields and pagination survive private-process transport");
        for (int n : new int[] {0, 3, body.length - 1}) {
            try {
                TvNativeSearchPage.read(new java.io.ByteArrayInputStream(body, 0, n));
                throw new AssertionError("accepted an incomplete native search page");
            } catch (java.io.EOFException expected) {
                checks++;
            }
        }
        byte[] oversize = java.nio.ByteBuffer.allocate(4).putInt(Cms.MAX_JSON + 1).array();
        try {
            TvNativeSearchPage.read(new java.io.ByteArrayInputStream(oversize));
            throw new AssertionError("accepted an invalid page length");
        } catch (java.io.IOException expected) {
            checks++;
        }
    }

    private static Cms.Video video(String id, String remarks) {
        Cms.Video v = new Cms.Video();
        v.id = id;
        v.title = "测试影片";
        v.remarks = remarks;
        return v;
    }

    private static Cms.Line line(String label, String address) {
        Cms.Line l = new Cms.Line();
        l.name = label;
        Cms.Episode ep = new Cms.Episode();
        ep.url = address;
        l.episodes.add(ep);
        return l;
    }

    private static void checkVaultChanges() throws Exception {
        java.lang.reflect.Field field = TvDriveSearch.class.getDeclaredField("CHANGES");
        field.setAccessible(true);
        android.content.SharedPreferences.OnSharedPreferenceChangeListener callback =
                (android.content.SharedPreferences.OnSharedPreferenceChangeListener)
                        field.get(null);
        Map<String, String> values = new HashMap<>();
        android.content.SharedPreferences prefs =
                (android.content.SharedPreferences)
                        java.lang.reflect.Proxy.newProxyInstance(
                                TvSearchHostChecks.class.getClassLoader(),
                                new Class<?>[] {android.content.SharedPreferences.class},
                                (proxy, method, args) -> values.get(args[0]));
        long start = TvDriveSearch.localRevision();
        String key = NetdiskCookieSync.KEY_CRED_PREFIX + "ali";
        values.put(key, "syntheticlocalfixturevalue");
        callback.onSharedPreferenceChanged(prefs, key);
        check(
                TvDriveSearch.localRevision() == start + 1,
                "new local drive invalidates search snapshots");
        callback.onSharedPreferenceChanged(prefs, key);
        check(
                TvDriveSearch.localRevision() == start + 1,
                "repeated writes with same availability do not invalidate");
        values.clear();
        callback.onSharedPreferenceChanged(prefs, null);
        check(
                TvDriveSearch.localRevision() == start + 2,
                "local vault removal invalidates search snapshots");
    }

    private static void checkDriveVisibility() throws Exception {
        Cms.Site site = new Cms.Site();
        site.name = "常规聚合";
        site.key = "ordinary";
        Cms.Site driveSite = new Cms.Site();
        driveSite.name = "网盘搜索";
        driveSite.api = "csp_WoGG";
        TvDriveSearch none = new TvDriveSearch(site, 0, null);
        int quark = TvDriveSearch.mask(Collections.singleton("quark"), null);
        int uc = TvDriveSearch.mask(Collections.singleton("uc"), null);
        TvDriveSearch quarkOnly = new TvDriveSearch(site, quark, null);
        TvDriveSearch ucOnly = new TvDriveSearch(site, uc, null);
        for (String[] test :
                new String[][] {
                    {"uc", "UC TV", "drive.uc.cn", "/s/fixture"},
                    {"quark", "夸父", "pan.quark.cn", "/s/fixture"},
                    {"baidu", "百度", "pan.baidu.com", "/s/fixture"},
                    {"ali", "阿狸", "www.alipan.com", "/s/fixture"},
                    {"115", "115网盘", "anxia.com", "/s/fixture"},
                    {"189", "天翼云盘", "cloud.189.cn", "/t/fixture"},
                    {"139", "和彩云", "caiyun.139.com", "/w/i/fixture"},
                    {"123", "123云盘", "www.123684.com", "/s/fixture"},
                    {"thunder", "迅雷", "pan.xunlei.com", "/s/fixture"},
                    {"pikpak", "光鸭", "mypikpak.com", "/s/fixture"}
                }) {
            int mask = TvDriveSearch.mask(Collections.singleton(test[0]), null);
            TvDriveSearch configured = new TvDriveSearch(site, mask, null);
            TvDriveSearch other = "uc".equals(test[0]) ? quarkOnly : ucOnly;
            Cms.Video named = video("opaque", test[1]);
            Cms.Video link =
                    video(new java.net.URI("https", test[2], test[3], null).toString(), "");
            Cms.Video byLine = video("opaque", "");
            byLine.lines.add(line(test[1], "opaque"));
            for (Cms.Video item : Arrays.asList(named, link, byLine)) {
                check(
                        !none.test(item) && !other.test(item) && configured.test(item),
                        test[0] + " requires corresponding drive");
            }
        }
        TvWebsiteDrives profile =
                TvWebsiteDrives.read(
                        new JSONObject()
                                .put("schemaVersion", 1)
                                .put("revision", 5)
                                .put(
                                        "drives",
                                        new JSONObject()
                                                .put("uc", "synthetic")
                                                .put("uc_tv", "synthetic")));
        check(
                TvDriveSearch.mask(Collections.singleton("quark"), profile) == (quark | uc)
                        && !profile.granted(site),
                "website and local configuration without an implicit plugin grant");
        TvWebsiteDrives newOwner =
                TvWebsiteDrives.read(
                        new JSONObject()
                                .put("schemaVersion", 1)
                                .put("revision", 5)
                                .put("drives", new JSONObject().put("quark", "synthetic2")));
        int before = TvDriveSearch.mask(Collections.emptySet(), profile);
        int after = TvDriveSearch.mask(Collections.emptySet(), newOwner);
        Cms.Video prior = video("prior", "UC");
        check(
                new TvDriveSearch(site, before, null).test(prior)
                        && !new TvDriveSearch(site, after, null).test(prior)
                        && !new TvDriveSearch(site, 0, null).test(prior),
                "same website revision cannot transfer UC availability to another account");
        check(
                none.test(
                        video(new java.net.URI("https", "drive.uc.cn", "", null).toString(), "HD")),
                "a bare provider origin is not a share or a path error");
        check(
                !none.test(video("id", "多盘")) && quarkOnly.test(video("id", "多盘")),
                "generic drive remarks require a primary login");
        check(
                !none.test(video("mmshare://quark/opaque", ""))
                        && quarkOnly.test(video("mmshare://quark/opaque", ""))
                        && !ucOnly.test(video("mmshare://quark", "")),
                "structured provider id with and without path");
        check(
                !none.test(video("id", "QK"))
                        && !none.test(video("id", "bdwp"))
                        && none.test(video("id", "Lucky")),
                "short aliases without false UC substring match");
        Cms.Site namedRelease = new Cms.Site();
        namedRelease.name = "夸克秒播";
        namedRelease.api = "csp_Quark";
        check(
                new TvDriveSearch(namedRelease, 0, null).test(video("id", "HD")),
                "explicit direct station remains usable");
        Cms.Site numbered = new Cms.Site();
        numbered.key = "ct@123";
        check(
                new TvDriveSearch(numbered, 0, null).test(video("id", "HD")),
                "numeric managed site ID is not a cloud provider");
        check(
                TvDriveSearch.mask(new HashSet<>(Arrays.asList("uc_tv", "bili")), null) == 0,
                "UC TV acceleration token and Bilibili are not primary drive logins");
        for (String description :
                Arrays.asList(
                        "更新至123集",
                        "更新至123",
                        "更新至 123",
                        "全115话",
                        "HD 115分钟",
                        "第139期",
                        "189 分钟",
                        "第189",
                        "2023123")) {
            check(none.test(video("id", description)), "ordinary number in " + description);
        }
        Cms.Video numberedFlags = video("opaque", "HD");
        numberedFlags.searchPlayFrom = "123$$$115";
        check(
                !none.test(numberedFlags)
                        && new TvDriveSearch(
                                        site,
                                        TvDriveSearch.mask(Collections.singleton("115"), null),
                                        null)
                                .test(numberedFlags),
                "standalone numeric provider flags remain identifiable");
        check(
                !new TvDriveSearch(driveSite, 0, null).test(video("id", "HD"))
                        && new TvDriveSearch(driveSite, uc, null).test(video("id", "HD")),
                "untyped drive catalog needs at least one configured drive");
        driveSite.name = "夸克网盘";
        check(
                !new TvDriveSearch(driveSite, uc, null).test(video("id", "高清"))
                        && new TvDriveSearch(driveSite, uc, null).test(video("id", "UC")),
                "explicit row provider overrides station hint");
        Cms.Video mixed = video("opaque", "");
        mixed.lines.add(line("夸克", "opaque1"));
        mixed.lines.add(line("UC", "opaque2"));
        check(
                ucOnly.test(mixed) && quarkOnly.test(mixed) && !none.test(mixed),
                "one matching drive keeps mixed provider result");
        mixed.lines.add(line("夸克直链", "https://example.test/watch.m3u8"));
        check(
                new TvDriveSearch(driveSite, 0, null).test(mixed) && mixed.lines.size() == 3,
                "direct route wins without mutating playback data");
        Cms.Video badge = video("opaque", "");
        badge.title = "测试影片【夸克】";
        check(!none.test(badge) && quarkOnly.test(badge), "bracketed provider suffix");
        driveSite.api = "alist://mount/test";
        check(
                new TvDriveSearch(driveSite, 0, null).test(badge),
                "AList mounts keep independent access");
        Cms.Video hints =
                Cms.listing(
                                new JSONObject()
                                        .put(
                                                "list",
                                                new JSONArray()
                                                        .put(
                                                                new JSONObject()
                                                                        .put("vod_id", "hint")
                                                                        .put("vod_name", "测试影片")
                                                                        .put(
                                                                                "vod_play_from",
                                                                                "夸克$$$百度")))
                                        .toString())
                        .videos
                        .get(0);
        check(
                !ucOnly.test(hints) && quarkOnly.test(hints) && hints.lines.isEmpty(),
                "provider-only CMS row checked before detail without creating fake lines");
        TvDriveSearch match =
                new TvDriveSearch(site, uc, TvSearchMatcher.queryRelevantMatcher("测试影片"));
        TvSearchPages.Fetch fetch =
                (query, index) -> {
                    Cms.Listing list = page(index, 3, 0, 0);
                    list.videos.add(video("hidden" + index, "夸克"));
                    if (index != 2) list.videos.add(video("visible" + index, "UC"));
                    return list;
                };
        TvSearchPages first =
                TvSearchPages.firstVideos(
                        "测试影片", Collections.singletonList("测试影片"), match, fetch, 4, 0);
        TvSearchPages next = first.nextVideos(match, fetch, 4, 8);
        check(
                first.videos.size() == 1
                        && first.hasMore()
                        && next.videos.size() == 2
                        && "visible3".equals(next.videos.get(1).id),
                "hidden-only intermediate page does not block later visible rows");
    }

    public static void main(String[] args) throws Exception {
        checkNativeSearchPage();
        checkDriveVisibility();
        checkVaultChanges();
        Object config = new Object();
        TvSearchContext publicContext = new TvSearchContext(config, false, 7);
        check(publicContext.matches(config, false, 7), "same public context remains reusable");
        check(
                !publicContext.matches(new Object(), false, 7),
                "equal-looking replacement config invalidates");
        check(!publicContext.matches(config, true, 7), "space flag mismatch invalidates");
        check(!publicContext.matches(config, false, 8), "engine epoch mismatch invalidates");
        TvSearchContext.revokeAll();
        check(
                !publicContext.matches(config, false, 7),
                "revocation blocks old Activity before its fields change");
        TvSearchContext privateContext = new TvSearchContext(config, true, 7);
        TvSearchContext.revokeAll();
        check(
                !privateContext.matches(config, true, 7),
                "exit invalidates retained private context too");

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        List<Integer> requested = Collections.synchronizedList(new ArrayList<>());
        server.createContext(
                "/cms",
                exchange -> {
                    try {
                        int number =
                                exchange.getRequestURI().getRawQuery().contains("pg=2") ? 2 : 1;
                        requested.add(number);
                        JSONArray list = new JSONArray();
                        int first = number == 1 ? 0 : 500, end = number == 1 ? 500 : 501;
                        for (int i = first; i < end; i++)
                            list.put(
                                    new JSONObject()
                                            .put("vod_id", "v" + i)
                                            .put("vod_name", "Title " + i));
                        byte[] bytes =
                                new JSONObject()
                                        .put("page", number)
                                        .put("pagecount", 2)
                                        .put("list", list)
                                        .toString()
                                        .getBytes(StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(200, bytes.length);
                        exchange.getResponseBody().write(bytes);
                    } catch (Exception failure) {
                        throw new RuntimeException(failure);
                    } finally {
                        exchange.close();
                    }
                });
        server.start();
        try {
            Cms.Site site = new Cms.Site();
            site.key = "fixture";
            site.name = "Fixture";
            site.type = 1;
            site.api = "http://127.0.0.1:" + server.getAddress().getPort() + "/cms";
            JsonCmsEngine engine = new JsonCmsEngine(site);
            TvSearchPages.Fetch fetch = (term, p) -> Cms.listing(engine.search(term, p));
            TvSearchPages first =
                    TvSearchPages.first("Title", Arrays.asList("Title"), t -> true, fetch);
            check(
                    first.videos.size() == 500 && first.hasMore(),
                    "first legal 500-item page is fully retained");
            TvSearchPages second = first.next(t -> true, fetch);
            check(
                    second.videos.size() == 501 && !second.hasMore(),
                    "real engine appends page two and observes terminal metadata");
            check(
                    requested.equals(Arrays.asList(1, 2)),
                    "HTTP fixture received pg=1 then pg=2, not two first-page requests");
            check(
                    first.videos.size() == 500 && first.hasMore(),
                    "page transaction does not mutate cached predecessor");
            CountDownLatch legacyDone = new CountDownLatch(1), tvDone = new CountDownLatch(1);
            AtomicInteger legacy = new AtomicInteger(), tv = new AtomicInteger();
            try (SearchCoordinator old =
                            new SearchCoordinator(
                                    (s, q) -> first.videos,
                                    (s, v, o) -> {
                                        legacy.set(v.size());
                                        legacyDone.countDown();
                                    });
                    SearchCoordinator expanded =
                            new SearchCoordinator(
                                    (s, q) -> first.videos,
                                    (s, v, o) -> {
                                        tv.set(v.size());
                                        tvDone.countDown();
                                    },
                                    2000,
                                    5000,
                                    TvSearchPages.MAX_RESULTS)) {
                old.start(Arrays.asList(site), "Title");
                expanded.start(Arrays.asList(site), "Title");
                check(
                        legacyDone.await(5, TimeUnit.SECONDS) && tvDone.await(5, TimeUnit.SECONDS),
                        "both coordinator policies finish");
                check(
                        legacy.get() == 24 && tv.get() == 500,
                        "mobile/default 24 policy preserved while TV receives all 500");
            }
        } finally {
            server.stop(0);
        }

        TvSearchPages base =
                TvSearchPages.first(
                        "q", Arrays.asList("q"), t -> true, (t, p) -> page(1, 4, 0, 25));
        check(base.videos.size() == 25, "25th single-source result is not lost");
        check(
                !base.next(t -> true, (t, p) -> page(p, 4, 0, 25)).hasMore(),
                "repeated page stops without duplicating cards");
        check(
                !base.next(t -> true, (t, p) -> page(p, 4, 0, 0)).hasMore(),
                "empty next page terminates advertised endless pagination");
        try {
            base.next(
                    t -> true,
                    (t, p) -> {
                        throw new java.io.IOException("fixture failure");
                    });
            throw new AssertionError();
        } catch (java.io.IOException expected) {
            check(
                    base.hasMore() && base.videos.size() == 25,
                    "failed request leaves retry cursor and first results intact");
        }
        check(
                base.next(t -> true, (t, p) -> page(p, 2, 25, 1)).videos.size() == 26,
                "retry requests same missing page and appends once");
        try {
            base.next(t -> true, (t, p) -> page(1, 4, 25, 1));
            throw new AssertionError();
        } catch (java.io.IOException expected) {
            check(base.hasMore(), "wrong returned page is rejected without advancing cursor");
        }
        TvSearchPages noMetadata =
                TvSearchPages.first(
                        "q", Arrays.asList("q"), t -> true, (t, p) -> page(1, 1, 0, 25));
        check(
                !noMetadata.hasMore(),
                "no invented remote pages when source supplies no more-page evidence");
        try {
            TvSearchPages.first("q", Arrays.asList("q"), t -> true, (t, p) -> page(1, 2, 0, 501));
            throw new AssertionError();
        } catch (java.io.IOException expected) {
            check(true, "single-page 500 limit is preserved");
        }
        TvSearchPages many =
                TvSearchPages.first(
                        "q", Arrays.asList("q"), t -> true, (t, p) -> page(1, 100, 0, 500));
        while (many.hasMore())
            many = many.next(t -> true, (t, p) -> page(p, 100, (p - 1) * 500, 500));
        check(
                many.limited && many.videos.size() == 5000,
                "bounded retained search explicitly marks its 5000-item limit");

        Object cfg = new Object();
        TvSearchContext oldContext = new TvSearchContext(cfg, false, 1);
        CountDownLatch started = new CountDownLatch(1),
                release = new CountDownLatch(1),
                delivered = new CountDownLatch(1);
        AtomicInteger accepted = new AtomicInteger();
        Cms.Site stub = new Cms.Site();
        stub.key = "late";
        stub.type = 1;
        stub.api = "http://fixture.invalid";
        try (SearchCoordinator work =
                new SearchCoordinator(
                        (s, q) -> {
                            started.countDown();
                            release.await();
                            return page(1, 1, 0, 1).videos;
                        },
                        (s, v, o) -> {
                            if (oldContext.matches(cfg, false, 1)) accepted.incrementAndGet();
                            delivered.countDown();
                        })) {
            work.start(Arrays.asList(stub), "q");
            check(started.await(5, TimeUnit.SECONDS), "late response fixture actually started");
            TvSearchContext.revokeAll();
            release.countDown();
            check(
                    delivered.await(5, TimeUnit.SECONDS) && accepted.get() == 0,
                    "late response cannot publish with revoked scope despite unchanged Activity fields");
        }
        System.out.println("ALL PASS (" + checks + " search host checks; no Android UI/device)");
    }
}
