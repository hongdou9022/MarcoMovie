package com.pilipala.marcomovie;

import com.github.catvod.crawler.Spider;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pure-JVM unit & adversarial checks for Android Mobile pan-search (盘搜 / 剧搜 / 聚搜) fixes:
 * Config-site misclassification, search-only empty states, push_agent ranking vs PushShare
 * shadowing, bounded cycle-safe push expansion, Guard class fallback, Cms vod_ids / share-page /
 * relative ext resolution, folder cycle guard, and ListingRoute redirect arg order.
 */
public final class PanSearchAdversarialChecks {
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
        testResolvedLineOwnership();
        testMobileControlsAndGrants();
        testGuardClassResolution();
        testCmsVodIdsSharePageAndRelativeExt();
        testFolderCycleAndCuratedRedirectOrder();
        System.out.println("Mobile PanSearchAdversarialChecks: " + passed + " checks passed");
    }

    private static void testMobileControlsAndGrants() throws Exception {
        for (int width : new int[] {240, 280, 320, 360, 600, 840, 1024}) {
            for (int font : new int[] {39, 52, 65, 78}) {
                boolean stacked = MobileSearchPage.stackSearchModes(width, 48, font, 8);
                int each = stacked ? (width - 6) / 2 : (width - 8 - 12) / 4;
                check(each >= 48 && each >= font + 8, "search label fits at " + width + "/" + font);
                if (width >= 600) check(!stacked, "wide modes share one row");
            }
        }
        check(
                NetdiskCookieSync.isGuardCloudDriveSite("csp_UuSsGuard")
                        && NetdiskCookieSync.isGuardCloudDriveSite("csp_PushGuard")
                        && !NetdiskCookieSync.isGuardCloudDriveSite("csp_UnknownGuard"),
                "known pan adapters accept scoped cloud config");
        HashMap<String, String> grants = new HashMap<>();
        grants.put("quark", "dummy");
        check(
                !NetdiskCookieSync.hasPlaybackGrant(grants, "uc")
                        && !NetdiskCookieSync.hasPlaybackGrant(grants, "baidu"),
                "other drives do not grant access");
        grants.put("uc_tv", "dummy");
        check(
                NetdiskCookieSync.hasPlaybackGrant(grants, "uc")
                        && !NetdiskCookieSync.hasPlaybackGrant(grants, "baidu"),
                "UC TV grant is UC only");
        check(
                PlaybackController.netdiskLoginRequired(new JSONObject().put("msg", "扫码超时请退出重进"))
                        && !PlaybackController.netdiskLoginRequired(
                                new JSONObject().put("msg", "获取到无效链接")),
                "distinguish QR timeout from invalid link");
    }

    private static void testResolvedLineOwnership() throws Exception {
        Cms.Site search = makeSite("search", "盘搜", "csp_S_zpsGuard", true);
        Cms.Site push = makeSite("push_agent", "推送", "csp_Push", false);
        String detail =
                "{\"list\":[{\"vod_id\":\"id\",\"vod_name\":\"影片\","
                        + "\"vod_play_from\":\"优汐无限1$$$嘟嘟无限3$$$UC无限1$$$阿里云盘\","
                        + "\"vod_play_url\":\"第10集$uc-id$$$第3集$bd-id$$$正片$uc2-id$$$正片$ali-id\"}]}";
        PanSearchSupport.PushExpansionResult expansion =
                PanSearchSupport.expandTargetsViaPush(
                        search,
                        push,
                        Collections.singletonList("https://drive.uc.cn/s/abc12345"),
                        (ps, t) -> detail);
        String mobile = "https://yun.139.com/w/i/demo";
        check(
                "139".equals(PanSearchHub.detectDriveType(mobile, ""))
                        && Cms.isNetdiskSharePage(mobile)
                        && PanSearchHub.isShareLink(mobile),
                "139 delegated share");
        Cms.Video mixed =
                Cms.listing(
                                "{\"list\":[{\"vod_id\":\"v\",\"vod_name\":\"电影\","
                                        + "\"vod_play_from\":\"阿里直连$$$移动云盘\",\"vod_play_url\":\"第一集$mmshare:one$$$第二集$push://"
                                        + mobile
                                        + "\"}]}")
                        .videos
                        .get(0);
        List<String> targets = PanSearchSupport.extractExpandableShareTargets(mixed, "v");
        check(
                targets.equals(Collections.singletonList(mobile)),
                "only mobile subscription link sent for expansion");
        PanSearchSupport.PushExpansionResult cm =
                PanSearchSupport.expandTargetsViaPush(
                        search,
                        push,
                        targets,
                        (ps, t) ->
                                "{\"list\":[{\"vod_id\":\"m\",\"vod_name\":\"电影\",\"vod_play_from\":\"移动云盘\","
                                        + "\"vod_play_url\":\"第二集$https://media.fixture.invalid/second.mp4\"}]}");
        Cms.Video combined = PanSearchSupport.applyPushExpansion(mixed, "v", cm);
        check(
                combined.lines.size() == 2
                        && combined.lines.get(0).playbackSite == null
                        && combined.lines.get(0).episodes.get(0).url.equals("mmshare:one")
                        && combined.lines.get(1).playbackSite == push
                        && combined.lines.get(1).episodes.get(0).url.endsWith("second.mp4"),
                "139 and native share coexist");
        Cms.Video video = PanSearchSupport.applyPushExpansion(null, "id", expansion);
        JSONObject rule =
                new JSONObject()
                        .put("aliases", new JSONObject().put("嘟嘟无限3", "我的线路"))
                        .put("order", new JSONArray().put("嘟嘟无限3"));
        List<Cms.Line> lines = PlaybackLineRules.applyToLines(video.lines, rule);
        lines = PlaybackLineRules.applyToLines(lines, rule);
        check(lines.size() == 4 && "我的线路".equals(lines.get(0).name), "renamed Baidu first");
        for (Cms.Line line : lines) {
            check(
                    line.playbackSite == push,
                    "line rules preserve the actual player and account scope");
        }
        check(
                "bd-id".equals(lines.get(0).episodes.get(0).url)
                        && "嘟嘟无限3".equals(lines.get(0).rawName()),
                "Baidu plugin flag and exact episode remain intact");
        check(
                PlaybackLineRules.applyToLines(Collections.singletonList(new Cms.Line()), null)
                                .get(0)
                                .playbackSite
                        == null,
                "ordinary source still uses its own engine");
    }

    private static void testConfigSiteClassification() {
        // Every pan-search site must NOT be misclassified as Config Center or utility site.
        String[][] panSites = {
            {"PanSouQuark", "夸克┃盘搜", "csp_PanSou"},
            {"PanSearch", "盘搜┃网盘", "csp_PanSearch"},
            {"pansou_fish", "pansou | fish", "csp_PanSouFish"},
            {"panyq", "盘友圈|网盘搜索", "csp_Panyq"},
            {"panse_guard", "夸搜┃夸父", "csp_PanSearchGuard"},
            {"zpan", "盘搜┃四盘", "csp_S_zpsGuard"},
            {"ypanso", "盘她┃夸父", "csp_YpanSoGuard"},
            {"soai", "全盘┃综合", "csp_SoAiQuanPanGuard"},
            {"psfish", "飞鱼┃盘搜", "csp_PSfishAmns"},
            {"psdju", "觅寻┃盘搜", "csp_PSdjuAmns"},
            {"t4pan", "盘搜|集合", "https://search.example.test/wanpan.php?type=quark"}
        };
        for (String[] row : panSites) {
            Cms.Site s = makeSite(row[0], row[1], row[2], true);
            check(PanSearchSupport.isPanSearchSite(s), "pan-search recognized: " + row[2]);
            check(
                    !SourceController.isDedicatedConfigSite(s),
                    "pan-search must not be dedicated config site: " + row[2]);
            check(
                    !SourceController.isConfigOrNetdiskSite(s),
                    "pan-search must not be config/netdisk center: " + row[2]);
            check(
                    !MobileSearchPage.isNonMediaUtilitySite(s),
                    "pan-search must stay searchable in MobileSearchPage: " + row[2]);
        }

        // Genuine Config Center sites must STILL be classified as dedicated config sites.
        String[][] configSites = {
            {"PanConfig", "配置中心", "csp_PanConfig"},
            {"WexConfig", "网盘配置", "csp_WexConfig"},
            {"MyDrive", "我的云盘", "csp_MyDrive"},
            {"exact_pan", "配置┃中心", "csp_Pan"},
            {"exact_panguard", "设置中心", "csp_PanGuard"}
        };
        for (String[] row : configSites) {
            Cms.Site s = makeSite(row[0], row[1], row[2], false);
            check(!PanSearchSupport.isPanSearchSite(s), "config center not pan-search: " + row[2]);
            check(SourceController.isDedicatedConfigSite(s), "config center preserved: " + row[2]);
        }
    }

    private static void testSearchOnlyEmptyState() {
        Cms.Site pan = makeSite("ZPan", "盘搜┃四盘", "csp_S_zpsGuard", true);
        List<Cms.Category> placeholderCats =
                Collections.singletonList(new Cms.Category("1", "🍓本源是网盘搜索源，仅支持搜索"));
        check(
                PanSearchSupport.isSearchOnlyEmptyState(
                        pan, placeholderCats, Collections.emptyList()),
                "placeholder category with empty videos triggers search workbench");
        check(
                PanSearchSupport.isSearchOnlyEmptyState(
                        pan, Collections.emptyList(), Collections.emptyList()),
                "empty categories + empty videos triggers search workbench");

        Cms.Site jarSearch = makeSite("TG", "搜索 | TG", "csp_TGYunPanLocal", true);
        check(
                PanSearchSupport.isSearchOnlyEmptyState(
                        jarSearch,
                        Collections.singletonList(new Cms.Category("JARSEARCH", "搜索")),
                        Collections.emptyList()),
                "JARSEARCH placeholder triggers search workbench");

        // Regular VOD site with real categories and empty list should NOT be treated as search-only
        Cms.Site normalVod = makeSite("Vod1", "普通影视", "csp_AppYsV2", true);
        List<Cms.Category> realCats =
                Arrays.asList(new Cms.Category("1", "电影"), new Cms.Category("2", "剧集"));
        check(
                !PanSearchSupport.isSearchOnlyEmptyState(
                        normalVod, realCats, Collections.emptyList()),
                "normal VOD site with real categories does not trigger pan workbench");

        // Non-empty videos never trigger empty workbench
        Cms.Video v = new Cms.Video();
        v.id = "123";
        v.title = "测试影片";
        check(
                !PanSearchSupport.isSearchOnlyEmptyState(
                        pan, placeholderCats, Collections.singletonList(v)),
                "non-empty videos never trigger empty workbench");

        // Config center never triggers pan workbench
        Cms.Site cfg = makeSite("Cfg", "配置中心", "csp_Config", true);
        check(
                !PanSearchSupport.isSearchOnlyEmptyState(
                        cfg, Collections.emptyList(), Collections.emptyList()),
                "config center never triggers pan workbench");
    }

    private static void testPushSiteRankingAdversarial() {
        Cms.Site pushShare = makeSite("PushShare", "我的资源分享", "csp_PushShare", false);
        Cms.Site pushAgent = makeSite("push_agent", "推送", "csp_Push", false);
        Cms.Site pushGuard = makeSite("push_g", "推送", "csp_PushGuard", false);
        Cms.Config cfg = new Cms.Config();
        cfg.sites.add(pushShare);
        cfg.sites.add(pushAgent);

        Cms.Site picked = PanSearchSupport.findBestPushSiteInList(cfg, cfg.sites, (c, s) -> true);
        check(picked == pushAgent, "push_agent must win even when csp_PushShare appears earlier");

        // Repo with ONLY csp_PushShare must NOT return PushShare
        Cms.Config shareOnly = new Cms.Config();
        shareOnly.sites.add(pushShare);
        check(
                PanSearchSupport.findBestPushSiteInList(shareOnly, shareOnly.sites, (c, s) -> true)
                        == null,
                "csp_PushShare alone must never be selected as push resolver");

        // Repo with csp_PushGuard (without push_agent key) still works
        Cms.Config guardCfg = new Cms.Config();
        guardCfg.sites.add(pushShare);
        guardCfg.sites.add(pushGuard);
        check(
                PanSearchSupport.findBestPushSiteInList(guardCfg, guardCfg.sites, (c, s) -> true)
                        == pushGuard,
                "csp_PushGuard selected when push_agent key absent");
    }

    private static void testDetailShareExpansionAndAdversarialLoops() throws Exception {
        Cms.Site t4Site =
                makeSite("pansoui", "盘搜|集合", "https://search.example.test/wanpan.php", true);
        Cms.Site pushSite = makeSite("push_agent", "推送", "csp_Push", false);

        // Case 1: T4 pan-search returns raw share URL in vod_play_url -> expanded into
        // multi-episode lines
        String t4DetailJson =
                "{\"list\":[{\"vod_ids\":\"ids99\",\"vod_name\":\"测试剧集\",\"vod_pic\":\"https://img.example.test/p.jpg\","
                        + "\"vod_play_from\":\"虎虎搜索\",\"vod_play_url\":\"虎虎搜索$https://pan.quark.cn/s/SampleShare01\"}]}";
        Cms.Video v = Cms.listing(t4DetailJson).videos.get(0);
        check("ids99".equals(v.id), "vod_ids fallback parsed");
        List<String> targets = PanSearchSupport.extractExpandableShareTargets(v, "ids99");
        check(
                targets.size() == 1
                        && "https://pan.quark.cn/s/SampleShare01".equals(targets.get(0)),
                "raw share URL extracted for expansion");

        String pushDetailJson =
                "{\"list\":[{\"vod_id\":\"https://pan.quark.cn/s/SampleShare01\",\"vod_name\":\"测试剧集\","
                        + "\"vod_play_from\":\"夸克原画$$$夸克预览\","
                        + "\"vod_play_url\":\"第1集$tok_ep1#第2集$tok_ep2$$$第1集$pre_ep1#第2集$pre_ep2\"}]}";
        PanSearchSupport.PushExpansionResult res =
                PanSearchSupport.expandTargetsViaPush(
                        t4Site, pushSite, targets, (ps, t) -> pushDetailJson);
        check(res.expanded && res.lines.size() == 2, "expanded into 2 lines");
        check(res.lines.get(0).episodes.size() == 2, "expanded full multi-episode list");
        check(
                res.lines.get(0).playbackSite == pushSite
                        && res.lines.get(1).playbackSite == pushSite,
                "expanded lines stamped with pushSite playback engine");

        Cms.Video merged = PanSearchSupport.applyPushExpansion(v, "ids99", res);
        check("测试剧集".equals(merged.title), "preserved original video title");
        check("https://img.example.test/p.jpg".equals(merged.poster), "preserved original poster");
        check(
                merged.lines.size() == 2 && merged.lines.get(0).episodes.size() == 2,
                "merged lines applied");

        // Case 2: Source detail returned placeholder failure ("网盘解析失败" / 127.0.0.1) while vod_id is
        // share URL
        String failDetailJson =
                "{\"list\":[{\"vod_id\":\"https://pan.baidu.com/s/SampleBd01\",\"vod_name\":\"失效壳\","
                        + "\"vod_play_from\":\"网盘解析失败\",\"vod_play_url\":\"未解析到可播放媒体文件$https://127.0.0.1/\"}]}";
        Cms.Video failV = Cms.listing(failDetailJson).videos.get(0);
        check(PanSearchSupport.isPlaceholderFailureDetail(failV), "placeholder failure detected");
        List<String> fallbackTargets =
                PanSearchSupport.extractExpandableShareTargets(
                        failV, "https://pan.baidu.com/s/SampleBd01");
        check(
                fallbackTargets.size() == 1
                        && "https://pan.baidu.com/s/SampleBd01".equals(fallbackTargets.get(0)),
                "placeholder failure falls back to requested share vod_id");

        // Case 3 (Adversarial): Cyclic push:// redirect A -> B -> A must terminate cleanly!
        AtomicInteger calls = new AtomicInteger();
        PanSearchSupport.PushExpansionResult cyclic =
                PanSearchSupport.expandTargetsViaPush(
                        t4Site,
                        pushSite,
                        Collections.singletonList("https://pan.quark.cn/s/LoopA"),
                        (ps, t) -> {
                            int c = calls.incrementAndGet();
                            if (c > 10) throw new AssertionError("Infinite push recursion!");
                            String next =
                                    t.contains("LoopA")
                                            ? "push://https://pan.quark.cn/s/LoopB"
                                            : "push://https://pan.quark.cn/s/LoopA";
                            return "{\"list\":[{\"vod_id\":\""
                                    + t
                                    + "\",\"vod_name\":\"loop\",\"vod_play_from\":\"L\",\"vod_play_url\":\"E$"
                                    + next
                                    + "\"}]}";
                        });
        check(!cyclic.expanded && calls.get() <= 2, "cyclic push:// bounded and terminated safely");

        // Case 4 (Adversarial): Self-recursion when sourceSite == pushSite is refused
        PanSearchSupport.PushExpansionResult selfCall =
                PanSearchSupport.expandTargetsViaPush(
                        pushSite,
                        pushSite,
                        Collections.singletonList("https://pan.quark.cn/s/Self01"),
                        (ps, t) -> {
                            throw new AssertionError("Should never self-call pushSite");
                        });
        check(!selfCall.expanded, "self-recursion into pushSite blocked");

        // Case 5 (Adversarial): Mixed detail with direct playable stream + share URL must NOT
        // clobber direct stream
        String mixedJson =
                "{\"list\":[{\"vod_id\":\"m1\",\"vod_name\":\"混合源\",\"vod_play_from\":\"直连$$$网盘\","
                        + "\"vod_play_url\":\"正片$https://cdn.example.test/v.m3u8$$$分享$https://pan.quark.cn/s/Mixed01\"}]}";
        check(
                PanSearchSupport.extractExpandableShareTargets(
                                Cms.listing(mixedJson).videos.get(0), "m1")
                        .isEmpty(),
                "mixed detail with existing direct streams does not overwrite lines");

        // Case 6 (Adversarial): Flood of 20 share URLs is strictly capped at
        // MAX_SHARE_TARGETS_PER_DETAIL
        StringBuilder floodUrls = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            if (i > 0) floodUrls.append("#");
            floodUrls.append("集").append(i).append("$https://pan.quark.cn/s/Flood").append(i);
        }
        String floodJson =
                "{\"list\":[{\"vod_id\":\"f1\",\"vod_name\":\"flood\",\"vod_play_from\":\"网盘\","
                        + "\"vod_play_url\":\""
                        + floodUrls
                        + "\"}]}";
        List<String> floodTargets =
                PanSearchSupport.extractExpandableShareTargets(
                        Cms.listing(floodJson).videos.get(0), "f1");
        check(
                floodTargets.size() == PanSearchSupport.MAX_SHARE_TARGETS_PER_DETAIL,
                "share target flood capped at " + PanSearchSupport.MAX_SHARE_TARGETS_PER_DETAIL);
    }

    private static void testPushPlaybackCandidateSelection() {
        Cms.Line broken = new Cms.Line();
        broken.name = "网盘解析失败";
        broken.rawName = "网盘解析失败";
        Cms.Episode dummy = new Cms.Episode();
        dummy.name = "未解析到可播放媒体文件";
        dummy.url = "https://127.0.0.1/";
        broken.episodes.add(dummy);

        Cms.Line good = new Cms.Line();
        good.name = "夸克原画 (1)";
        good.rawName = "夸克原画";
        for (int i = 1; i <= 4; i++) {
            Cms.Episode ep = new Cms.Episode();
            ep.name = "第" + i + "集";
            ep.url = "tok_" + i;
            good.episodes.add(ep);
        }

        List<PanSearchSupport.PushLineCandidate> cands =
                PanSearchSupport.selectPushLineCandidates(Arrays.asList(broken, good), 2);
        check(cands.size() == 1, "broken placeholder line filtered out");
        check("夸克原画".equals(cands.get(0).flag), "uses rawName() flag for spider player()");
        check("tok_3".equals(cands.get(0).episode.url), "selects matching episode index 2");
    }

    private static void testGuardClassResolution() throws Exception {
        List<String> c1 = PanSearchSupport.resolveSpiderClassNameCandidates("csp_KkSs");
        check(
                c1.size() == 2
                        && "com.github.catvod.spider.KkSs".equals(c1.get(0))
                        && "com.github.catvod.spider.KkSsGuard".equals(c1.get(1)),
                "adds Guard suffix fallback");

        List<String> c2 = PanSearchSupport.resolveSpiderClassNameCandidates("csp_KkSsGuard");
        check(
                c2.size() == 2
                        && "com.github.catvod.spider.KkSsGuard".equals(c2.get(0))
                        && "com.github.catvod.spider.KkSs".equals(c2.get(1)),
                "strips Guard suffix fallback");

        check(
                PanSearchSupport.resolveSpiderClassNameCandidates("http://example.test/x.js")
                        .isEmpty(),
                "non-csp api returns empty candidates");

        ClassLoader mockGuardLoader =
                new ClassLoader(PanSearchAdversarialChecks.class.getClassLoader()) {
                    @Override
                    protected Class<?> loadClass(String name, boolean resolve)
                            throws ClassNotFoundException {
                        if ("com.github.catvod.spider.FakePan".equals(name)) {
                            throw new ClassNotFoundException(name);
                        }
                        if ("com.github.catvod.spider.FakePanGuard".equals(name)) {
                            return Spider.class;
                        }
                        return super.loadClass(name, resolve);
                    }
                };
        check(
                CspEngine.loadSpiderClass(mockGuardLoader, "csp_FakePan") == Spider.class,
                "CspEngine.loadSpiderClass resolves Guard-suffixed spider");
    }

    private static void testCmsVodIdsSharePageAndRelativeExt() throws Exception {
        for (String share :
                new String[] {
                    "https://pan.quark.cn/s/AbCd1234",
                    "https://drive.uc.cn/s/Uc123456?public=1",
                    "https://pan.baidu.com/s/1AbCdEfG?pwd=1234",
                    "https://www.alipan.com/s/AliShare01",
                    "https://cloud.189.cn/t/TyShare01",
                    "https://h5.cloud.189.cn/share.html?code=TyCode01",
                    "https://123pan.com/s/P123-01.html",
                    "https://pan.xunlei.com/s/XlShare01",
                    "https://115cdn.com/s/S115Share",
                    "https://yun.139.com/w/i/YdShare01"
                }) {
            check(Cms.isNetdiskSharePage(share), "recognizes share page: " + share);
        }
        for (String nonShare :
                new String[] {
                    "https://pan.quark.cn/download/file.mp4",
                    "https://pan.quark.cn.attacker.invalid/s/Fake01",
                    "https://cdn.example.test/proxy?url=https://pan.quark.cn/s/AbCd",
                    "http://127.0.0.1:9978/proxy?do=quark",
                    "magnet:?xt=urn:btih:0123456789abcdef"
                }) {
            check(!Cms.isNetdiskSharePage(nonShare), "rejects non-share URL: " + nonShare);
        }

        // Mirror relative ext resolution with commonConfig and $$$ segments
        JSONObject extObj = new JSONObject();
        extObj.put("commonConfig", "./json/cfg.json");
        extObj.put("siteUrl", "https://pan.example.test/");
        Object resolvedObj =
                Cms.resolveConfigExt(extObj, "https://upstream.example.test/repo/index.json");
        check(
                "https://upstream.example.test/repo/json/cfg.json"
                        .equals(((JSONObject) resolvedObj).getString("commonConfig")),
                "resolves relative commonConfig in JSON ext");
        Object resolvedStr =
                Cms.resolveConfigExt(
                        "https://upstream.example.test/repo/lib/tok.json$$$./lib/yiso.txt",
                        "https://upstream.example.test/repo/index.json");
        check(
                "https://upstream.example.test/repo/lib/tok.json$$$https://upstream.example.test/repo/lib/yiso.txt"
                        .equals(resolvedStr),
                "resolves relative $$$ segment");

        String pipeQuery =
                Cms.query(
                        "http://search.example.test/wanpan.php?type=quark|uc|baidu",
                        "filter",
                        "true");
        check(
                pipeQuery.contains("type=quark%7Cuc%7Cbaidu") && pipeQuery.contains("filter=true"),
                "Mobile Cms.query encodes pipe delimiters cleanly");
    }

    private static void testFolderCycleAndCuratedRedirectOrder() {
        check(
                PanSearchSupport.shouldGuardFolderCycle("uc_folder", "uc_folder", 1),
                "blocks direct self-loop folder");
        check(
                PanSearchSupport.shouldGuardFolderCycle(
                        "f1", "f2", PanSearchSupport.MAX_FOLDER_DEPTH),
                "blocks excessive folder nesting depth");
        check(
                !PanSearchSupport.shouldGuardFolderCycle("movie_52761", "uc_folder", 2),
                "allows normal 2-3 level pan-search folders");

        // Verify TvCuratedHome.scoreSourceMatch fixed ListingRoute.isRedirect(tag, action, id) arg
        // order!
        Cms.Video target = new Cms.Video();
        target.title = "庆余年";
        Cms.Video folderCandidate = new Cms.Video();
        folderCandidate.id = "uc";
        folderCandidate.title = "庆余年";
        folderCandidate.tag = "folder";
        folderCandidate.action = "";
        check(
                TvCuratedHome.scoreSourceMatch(target, folderCandidate) <= -100,
                "TvCuratedHome rejects folder candidate (arg order fixed)");

        Cms.Video normalCandidate = new Cms.Video();
        normalCandidate.id = "9988";
        normalCandidate.title = "庆余年";
        normalCandidate.tag = "";
        normalCandidate.action = "";
        check(
                TvCuratedHome.scoreSourceMatch(target, normalCandidate) > 0,
                "TvCuratedHome accepts normal title match");
    }
}
