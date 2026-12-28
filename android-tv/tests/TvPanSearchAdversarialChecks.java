package com.pilipala.marcomovie;

import com.github.catvod.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.internal.http.HttpDate;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pure-JVM unit & adversarial checks for Android TV pan-search (盘搜 / 剧搜 / 聚搜) fixes:
 * search-only empty states, push_agent ranking vs PushShare shadowing, bounded cycle-safe push
 * expansion, Guard class fallback, Cms vod_ids / share-page / mirror relative ext resolution,
 * folder cycle guard, ListingRoute redirect arg order, and Proxy / HttpDate host ABI parity.
 */
public final class TvPanSearchAdversarialChecks {
    private static int passed = 0;

    private static void check(boolean cond, String label) {
        if (!cond) throw new AssertionError("FAILED: " + label);
        passed++;
    }

    private static Cms.Site makeSite(String key, String name, String api, boolean searchable) {
        Cms.Site s = new Cms.Site();
        s.key = key;
        s.name = name;
        s.api = api;
        s.type = 3;
        s.searchable = searchable;
        return s;
    }

    public static void main(String[] args) throws Exception {
        testConfigSiteClassification();
        testSearchOnlyEmptyState();
        testPushSiteRankingAdversarial();
        testDetailShareExpansionAndAdversarialLoops();
        testPushPlaybackCandidateSelection();
        testGuardClassResolution();
        testCmsVodIdsSharePageAndMirrorRelativeExt();
        testFolderCycleAndRedirectOrder();
        testHostAbiParity();
        testRegexFreeEligibilityAndClassificationSpeed();
        System.out.println("TV TvPanSearchAdversarialChecks: " + passed + " checks passed");
    }

    private static void testConfigSiteClassification() {
        String[][] panSites = {
            {"PanSouQuark", "夸克┃盘搜", "csp_PanSou"},
            {"PanSearch", "盘搜┃网盘", "csp_PanSearch"},
            {"pansou_fish", "pansou | fish", "csp_PanSouFish"},
            {"panyq", "盘友圈|网盘搜索", "csp_Panyq"},
            {"zpan", "盘搜┃四盘", "csp_S_zpsGuard"},
            {"ypanso", "盘她┃夸父", "csp_YpanSoGuard"},
            {"soai", "全盘┃综合", "csp_SoAiQuanPanGuard"},
            {"psfish", "飞鱼┃盘搜", "csp_PSfishAmns"},
            {"psdju", "觅寻┃盘搜", "csp_PSdjuAmns"},
            {"t4pan", "盘搜|集合", "https://search.example.test/wanpan.php?type=quark"}
        };
        for (String[] row : panSites) {
            Cms.Site s = makeSite(row[0], row[1], row[2], true);
            check(PanSearchSupport.isPanSearchSite(s), "TV pan-search recognized: " + row[2]);
            check(
                    !SourceController.isDedicatedConfigSite(s),
                    "TV pan-search must not be config center: " + row[2]);
        }

        Cms.Site cfg = makeSite("PanConfig", "配置中心", "csp_PanConfig", false);
        check(!PanSearchSupport.isPanSearchSite(cfg), "TV config center not pan-search");
        check(SourceController.isDedicatedConfigSite(cfg), "TV config center preserved");
    }

    private static void testSearchOnlyEmptyState() {
        Cms.Site pan = makeSite("ZPan", "盘搜┃四盘", "csp_S_zpsGuard", true);
        List<Cms.Category> placeholderCats =
                Collections.singletonList(new Cms.Category("1", "🍓本源是网盘搜索源，仅支持搜索"));
        check(
                PanSearchSupport.isSearchOnlyEmptyState(
                        pan, placeholderCats, Collections.emptyList()),
                "TV placeholder category triggers pan workbench");
        check(
                PanSearchSupport.isSearchOnlyEmptyState(
                        pan, Collections.emptyList(), Collections.emptyList()),
                "TV empty home triggers pan workbench");

        Cms.Site normalVod = makeSite("Vod1", "普通影视", "csp_AppYsV2", true);
        List<Cms.Category> realCats =
                Arrays.asList(new Cms.Category("1", "电影"), new Cms.Category("2", "剧集"));
        check(
                !PanSearchSupport.isSearchOnlyEmptyState(
                        normalVod, realCats, Collections.emptyList()),
                "TV normal VOD site does not trigger pan workbench");
    }

    private static void testPushSiteRankingAdversarial() {
        Cms.Site pushShare = makeSite("PushShare", "我的资源分享", "csp_PushShare", false);
        Cms.Site pushAgent = makeSite("push_agent", "推送", "csp_Push", false);
        Cms.Site pushGuard = makeSite("push_g", "推送", "csp_PushGuard", false);

        Cms.Config cfg = new Cms.Config();
        cfg.sites.add(pushShare);
        cfg.sites.add(pushAgent);
        check(
                PanSearchSupport.findBestPushSiteInList(cfg, cfg.sites, (c, s) -> true)
                        == pushAgent,
                "TV push_agent beats earlier csp_PushShare");

        Cms.Config shareOnly = new Cms.Config();
        shareOnly.sites.add(pushShare);
        check(
                PanSearchSupport.findBestPushSiteInList(shareOnly, shareOnly.sites, (c, s) -> true)
                        == null,
                "TV csp_PushShare alone rejected");

        Cms.Config guardCfg = new Cms.Config();
        guardCfg.sites.add(pushShare);
        guardCfg.sites.add(pushGuard);
        check(
                PanSearchSupport.findBestPushSiteInList(guardCfg, guardCfg.sites, (c, s) -> true)
                        == pushGuard,
                "TV csp_PushGuard selected");
    }

    private static void testDetailShareExpansionAndAdversarialLoops() throws Exception {
        Cms.Site t4Site =
                makeSite("pansoui", "盘搜|集合", "https://search.example.test/wanpan.php", true);
        Cms.Site pushSite = makeSite("push_agent", "推送", "csp_Push", false);

        String t4DetailJson =
                "{\"list\":[{\"vod_ids\":\"ids88\",\"vod_name\":\"测试TV剧\",\"vod_pic\":\"https://img.example.test/tv.jpg\","
                        + "\"vod_play_from\":\"虎虎搜索\",\"vod_play_url\":\"虎虎搜索$https://pan.quark.cn/s/TvShare01\"}]}";
        Cms.Video v = Cms.listing(t4DetailJson).videos.get(0);
        check("ids88".equals(v.id), "TV vod_ids fallback parsed");
        List<String> targets = PanSearchSupport.extractExpandableShareTargets(v, "ids88");
        check(
                targets.size() == 1 && "https://pan.quark.cn/s/TvShare01".equals(targets.get(0)),
                "TV share URL extracted");

        String pushDetailJson =
                "{\"list\":[{\"vod_id\":\"https://pan.quark.cn/s/TvShare01\",\"vod_name\":\"测试TV剧\","
                        + "\"vod_play_from\":\"夸克原画$$$UC无限\","
                        + "\"vod_play_url\":\"第1集$q1#第2集$q2$$$第1集$u1#第2集$u2\"}]}";
        PanSearchSupport.PushExpansionResult res =
                PanSearchSupport.expandTargetsViaPush(
                        t4Site, pushSite, targets, (ps, t) -> pushDetailJson);
        check(res.expanded && res.lines.size() == 2, "TV expanded into 2 cloud lines");
        check(res.lines.get(0).playbackSite == pushSite, "TV expanded lines bound to pushSite");

        Cms.Video merged = PanSearchSupport.applyPushExpansion(v, "ids88", res);
        check("测试TV剧".equals(merged.title) && merged.lines.size() == 2, "TV merged lines");

        // Adversarial cyclic redirect A -> B -> A
        AtomicInteger calls = new AtomicInteger();
        PanSearchSupport.PushExpansionResult cyclic =
                PanSearchSupport.expandTargetsViaPush(
                        t4Site,
                        pushSite,
                        Collections.singletonList("https://pan.quark.cn/s/CycleA"),
                        (ps, t) -> {
                            int c = calls.incrementAndGet();
                            if (c > 10) throw new AssertionError("Infinite TV push recursion!");
                            String next =
                                    t.contains("CycleA")
                                            ? "push://https://pan.quark.cn/s/CycleB"
                                            : "push://https://pan.quark.cn/s/CycleA";
                            return "{\"list\":[{\"vod_id\":\""
                                    + t
                                    + "\",\"vod_name\":\"c\",\"vod_play_from\":\"L\",\"vod_play_url\":\"E$"
                                    + next
                                    + "\"}]}";
                        });
        check(!cyclic.expanded && calls.get() <= 2, "TV cyclic push:// bounded safely");
    }

    private static void testPushPlaybackCandidateSelection() {
        Cms.Line broken = new Cms.Line();
        broken.name = "网盘解析失败";
        Cms.Episode dummy = new Cms.Episode();
        dummy.name = "无效线路";
        dummy.url = "https://127.0.0.1/";
        broken.episodes.add(dummy);

        Cms.Line good = new Cms.Line();
        good.name = "UC无限";
        for (int i = 1; i <= 3; i++) {
            Cms.Episode ep = new Cms.Episode();
            ep.name = "E" + i;
            ep.url = "uc_tok_" + i;
            good.episodes.add(ep);
        }

        List<PanSearchSupport.PushLineCandidate> cands =
                PanSearchSupport.selectPushLineCandidates(Arrays.asList(broken, good), 1);
        check(cands.size() == 1, "TV skips broken push line");
        check("UC无限".equals(cands.get(0).flag), "TV keeps line flag");
        check("uc_tok_2".equals(cands.get(0).episode.url), "TV picks matching episode index");
    }

    private static void testGuardClassResolution() throws Exception {
        List<String> c1 = PanSearchSupport.resolveSpiderClassNameCandidates("csp_PanSearch");
        check(
                c1.size() == 2
                        && "com.github.catvod.spider.PanSearch".equals(c1.get(0))
                        && "com.github.catvod.spider.PanSearchGuard".equals(c1.get(1)),
                "TV Guard suffix fallback");

        ClassLoader mockGuardLoader =
                new ClassLoader(TvPanSearchAdversarialChecks.class.getClassLoader()) {
                    @Override
                    protected Class<?> loadClass(String name, boolean resolve)
                            throws ClassNotFoundException {
                        if ("com.github.catvod.spider.FakePan".equals(name)) {
                            throw new ClassNotFoundException(name);
                        }
                        if ("com.github.catvod.spider.FakePanGuard".equals(name)) {
                            return com.github.catvod.crawler.Spider.class;
                        }
                        return super.loadClass(name, resolve);
                    }
                };
        check(
                CspEngine.loadSpiderClass(mockGuardLoader, "csp_FakePan")
                        == com.github.catvod.crawler.Spider.class,
                "TV CspEngine.loadSpiderClass resolves Guard-suffixed spider");
    }

    private static void testCmsVodIdsSharePageAndMirrorRelativeExt() throws Exception {
        check(
                Cms.isNetdiskSharePage("https://h5.cloud.189.cn/share.html?code=Abc123"),
                "TV recognizes h5.cloud.189.cn share");
        check(
                !Cms.isNetdiskSharePage("https://pan.quark.cn.spoof.invalid/s/Abc"),
                "TV rejects spoofed share host");

        // Multi-repo mirror inference: origin is mirror.example.test/tv/pg while spider + >=2 sites
        // point to upstream.example.test/p/ -> relative ./lib/yiso.txt MUST resolve against
        // upstream!
        JSONArray sites = new JSONArray();
        sites.put(
                new JSONObject()
                        .put("key", "s1")
                        .put("api", "csp_YiSo")
                        .put(
                                "ext",
                                "https://upstream.example.test/p/lib/tokenm.json$$$./lib/yiso.txt"));
        sites.put(
                new JSONObject()
                        .put("key", "s2")
                        .put("api", "csp_PanSearch")
                        .put("ext", "https://upstream.example.test/p/lib/tokenm.json"));
        String base =
                Cms.inferRelativeResourceBase(
                        "https://mirror.example.test/tv/pg",
                        "https://upstream.example.test/p/pg.jar;md5;deadbeef",
                        sites);
        check(
                "https://upstream.example.test/p/pg.jar".equals(base),
                "TV infers upstream directory base for mirror repos");
        Object resolved =
                Cms.resolveConfigExt(
                        "https://upstream.example.test/p/lib/tokenm.json$$$./lib/yiso.txt", base);
        check(
                "https://upstream.example.test/p/lib/tokenm.json$$$https://upstream.example.test/p/lib/yiso.txt"
                        .equals(resolved),
                "TV resolves relative $$$ ext against inferred upstream base");

        JSONObject jsonExt = new JSONObject().put("commonConfig", "./json/peizhi.json");
        Cms.resolveConfigExt(jsonExt, base);
        check(
                "https://upstream.example.test/p/json/peizhi.json"
                        .equals(jsonExt.getString("commonConfig")),
                "TV resolves relative commonConfig field");

        // T4 pan-search endpoints commonly carry unescaped '|' pipe delimiters in query params.
        String pipeQuery =
                Cms.query(
                        "http://search.example.test/wanpan.php?type=quark|uc|baidu",
                        "filter",
                        "true");
        check(
                pipeQuery.contains("type=quark%7Cuc%7Cbaidu") && pipeQuery.contains("filter=true"),
                "TV Cms.query encodes pipe delimiters cleanly instead of throwing URISyntaxException");
    }

    private static void testFolderCycleAndRedirectOrder() {
        check(PanSearchSupport.shouldGuardFolderCycle("f1", "f1", 0), "TV blocks folder self-loop");
        check(
                PanSearchSupport.shouldGuardFolderCycle(
                        "f1", "f2", PanSearchSupport.MAX_FOLDER_DEPTH),
                "TV blocks deep folder loop");
        check(
                !PanSearchSupport.shouldGuardFolderCycle("f1", "f2", 2),
                "TV permits normal 2-level pan-search folder");

        Cms.Video target = new Cms.Video();
        target.title = "庆余年";
        Cms.Video folderCandidate = new Cms.Video();
        folderCandidate.id = "uc";
        folderCandidate.title = "庆余年";
        folderCandidate.tag = "folder";
        folderCandidate.action = "";
        check(
                TvCuratedHome.scoreSourceMatch(target, folderCandidate) <= -100,
                "TV TvCuratedHome rejects folder candidate (arg order fixed)");

        Cms.Site site = makeSite("S1", "盘搜", "csp_PanSou", true);
        List<Cms.Video> ranked =
                TvDetailHost.rankedSiteMatches(
                        site, target, Collections.singletonList(folderCandidate));
        check(ranked.isEmpty(), "TV TvDetailHost rejects folder candidate (arg order fixed)");
    }

    private static void testHostAbiParity() {
        Proxy.init();
        Proxy.set(9978);
        check("http://127.0.0.1:9978/proxy".equals(Proxy.getUrl(true)), "TV Proxy.getUrl(boolean)");
        check(
                "http://127.0.0.1:9978/proxy?do=js&site=pan&x=1".equals(Proxy.getUrl("pan", "x=1")),
                "TV Proxy.getUrl(siteKey, param)");
        check(
                "http://127.0.0.1:9978".equals(Proxy.getHostUrl(true)),
                "TV Proxy.getHostUrl(boolean)");

        Date parsed = HttpDate.parse("Wed, 21 Oct 2015 07:28:00 GMT");
        check(parsed != null, "TV HttpDate.parse RFC1123");
        check(
                "Wed, 21 Oct 2015 07:28:00 GMT".equals(HttpDate.format(parsed)),
                "TV HttpDate.format RFC1123");
    }

    private static void testRegexFreeEligibilityAndClassificationSpeed() {
        // CspEngine.eligible edge cases (regex-free)
        check(
                CspEngine.eligible(makeSite("k1", "S", "csp_AppYsV2$1.Inner", true)),
                "CspEngine.eligible accepts alphanumeric _ $ .");
        check(
                !CspEngine.eligible(makeSite("k2", "S", "csp_", true)),
                "CspEngine.eligible rejects bare csp_");
        check(
                !CspEngine.eligible(makeSite("k3", "S", "csp_Bad-Name", true)),
                "CspEngine.eligible rejects dash");
        check(
                !CspEngine.eligible(makeSite("k4", "S", "https://example.test/a.js", true)),
                "CspEngine.eligible rejects http");

        // JsEngine.eligible edge cases (regex-free query/fragment stripping)
        check(
                JsEngine.eligible(makeSite("j1", "S", "file:///data/rule.js?v=1#frag", true)),
                "JsEngine.eligible accepts file .js with query+frag");
        check(
                JsEngine.eligible(makeSite("j2", "S", "file:///data/rule.mjs#top", true)),
                "JsEngine.eligible accepts file .mjs with fragment");
        check(
                !JsEngine.eligible(makeSite("j3", "S", "file:///data/rule.txt?x=.js", true)),
                "JsEngine.eligible rejects non-script file extension disguised in query");
        check(
                JsEngine.eligible(
                        makeSite("j4", "S", "https://example.test/spider.js?token=1", true)),
                "JsEngine.eligible accepts http script");
        check(
                !JsEngine.eligible(makeSite("j5", "S", "https://example.test/app.jar?v=2", true)),
                "JsEngine.eligible rejects http .jar");

        // Zero-regex classification throughput across 300 sites x 10 passes
        Cms.Site[] fleet = new Cms.Site[300];
        for (int i = 0; i < fleet.length; i++) {
            fleet[i] =
                    (i % 15 == 0)
                            ? makeSite("pan_" + i, "全盘 ┃ 综合·" + i, "csp_SoAiGuard", true)
                            : makeSite("vod_" + i, "高清·影视-" + i, "csp_AppYsV2_" + i, true);
        }
        // Warm JIT briefly
        for (Cms.Site s : fleet) {
            PanSearchSupport.isPanSearchSite(s);
            SourceController.isDedicatedConfigSite(s);
            CspEngine.eligible(s);
        }
        long startNs = System.nanoTime();
        int panCount = 0;
        for (int round = 0; round < 10; round++) {
            for (Cms.Site s : fleet) {
                if (PanSearchSupport.isPanSearchSite(s)) panCount++;
                SourceController.isDedicatedConfigSite(s);
                CspEngine.eligible(s);
            }
        }
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
        check(panCount == 200, "Pan classification count exact across 10x300 sites");
        check(
                elapsedMs < 250L,
                "Regex-free classification 10x300 sites must stay fast (took " + elapsedMs + "ms)");
    }
}
