package com.pilipala.marcomovie;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pure-JVM regression checks for:
 *
 * <ol>
 *   <li>PanSearch key collision fix ({@code pansou::<8-hex>} / {@code panapi::<8-hex>} vs {@link
 *       TvMultiSourceStore}) and detail all-source search {@code 订阅源 / 盘搜} mode resolution.
 *   <li>fnOS ({@code trim.media} / 飞牛影视) Authx signing, URL normalization, mock HTTP engine
 *       flows (mediadb, items, continue watching, favorites, search, multi-season detail, direct
 *       Range stream + subtitles, progress &amp; watched reporting), image header scoping, and
 *       Home double-MENU key detection ({@link HomeKeyTracker#menuTap(long, int)}).
 * </ol>
 */
public final class TvFnosAndPanSearchChecks {
    private static int passed;

    private static void check(boolean cond, String label) {
        if (!cond) throw new AssertionError("FAILED: " + label);
        passed++;
    }

    private static void checkEquals(Object expected, Object actual, String label) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(
                    "FAILED: " + label + " (expected=" + expected + ", actual=" + actual + ")");
        }
        passed++;
    }

    public static void main(String[] args) throws Exception {
        testPanSearchKeyCollisionAndDetailPopupModes();
        testHomeDoubleMenuKeyTracker();
        testFnosClientAuthxAndUrls();
        testFnosEngineEndToEndWithMockServer();
        testFnosAdversarialSecurityAndBoundaryInputs();
        testFnosAdversarialNetworkLoopsAndReporter();
        testPanSearchAndHomeKeyAdversarialEdgeCases();
        System.out.println("TvFnosAndPanSearchChecks: ALL " + passed + " CHECKS PASSED");
    }

    private static void testPanSearchKeyCollisionAndDetailPopupModes() throws Exception {
        PanSearchHub.PanSouInstance inst = new PanSearchHub.PanSouInstance();
        inst.id = "a1b2c3d4"; // 8 lowercase hex chars (UUID prefix)
        inst.name = "自建 PanSou";
        inst.baseUrl = "http://127.0.0.1:8888";
        Cms.Site psSite = inst.toSite();

        PanSearchHub.CustomPanApi api = new PanSearchHub.CustomPanApi();
        api.id = "deadbeef";
        api.name = "自定义盘搜";
        api.url = "https://pan.example/search?wd={wd}";
        Cms.Site apiSite = api.toSite();

        check(PanSearchHub.isManagedSiteKey(psSite.key), "isManagedSiteKey matches pansou::<8hex>");
        check(
                PanSearchHub.isManagedSiteKey(apiSite.key),
                "isManagedSiteKey matches panapi::<8hex>");
        check(
                !PanSearchHub.isManagedSiteKey("siteA::a1b2c3d4"),
                "Regular subscription key not managed");

        check(
                !TvMultiSourceStore.isStableScopedKey(psSite.key),
                "TvMultiSourceStore.isStableScopedKey must NOT treat pansou::<8hex> as subscription key");
        check(
                !TvMultiSourceStore.isStableScopedKey(apiSite.key),
                "TvMultiSourceStore.isStableScopedKey must NOT treat panapi::<8hex> as subscription key");
        check(
                TvMultiSourceStore.isStableScopedKey("siteA::a1b2c3d4"),
                "Genuine subscription scoped key remains recognized");
        checkEquals(
                psSite.key,
                TvMultiSourceStore.extractRawKeyFromStable(psSite.key),
                "extractRawKeyFromStable preserves pansou::<8hex> intact");

        // Verify TvMultiSourceStore.isSiteCurrentlyEnabled returns true for PanSearch even with 0
        // enabled subscriptions
        File tmpDir = Files.createTempDirectory("mm-pansou-store-").toFile();
        try {
            TvMultiSourceStore store = new TvMultiSourceStore(tmpDir);
            TvMultiSourceStore.State st = new TvMultiSourceStore.State();
            st.initialized = true;
            TvMultiSourceStore.SubscriptionRecord disabledSub =
                    new TvMultiSourceStore.SubscriptionRecord();
            disabledSub.id = "1122334455667788";
            disabledSub.name = "DisabledSub";
            disabledSub.enabled = false;
            st.subscriptions.add(disabledSub);
            store.saveState(st);

            check(
                    store.isSiteCurrentlyEnabled(psSite.key),
                    "PanSou site stays enabled in TvMultiSourceStore even when 0 subscriptions are enabled");
            check(
                    store.isSiteCurrentlyEnabled(apiSite.key),
                    "CustomPanApi site stays enabled in TvMultiSourceStore even when 0 subscriptions are enabled");
            check(
                    store.isSiteCurrentlyEnabled("fnos_abc123456789"),
                    "fnOS site stays enabled in TvMultiSourceStore");
            check(
                    !store.isSiteCurrentlyEnabled("foo::11223344"),
                    "Disabled subscription site remains properly blocked");
        } finally {
            deleteRecursive(tmpDir);
        }

        // Verify TvDetailAllSourceSearchDialog mode partition & PanSou loose matching
        Cms.Site vodSite = new Cms.Site();
        vodSite.key = "vod1";
        vodSite.name = "4K影视";
        vodSite.api = "csp_Vod";
        vodSite.searchable = true;

        Cms.Site panSubSite = new Cms.Site();
        panSubSite.key = "pansou_sub";
        panSubSite.name = "盘搜聚合";
        panSubSite.api = "csp_PanSou";
        panSubSite.searchable = true;

        List<Cms.Site> allSubs = Arrays.asList(vodSite, panSubSite);
        List<Cms.Site> subResult =
                TvDetailAllSourceSearchDialog.resolvePopupSitesForMode(
                        null, allSubs, PanSearchHub.MODE_SUBSCRIPTION, "");
        List<Cms.Site> panResult =
                TvDetailAllSourceSearchDialog.resolvePopupSitesForMode(
                        null, allSubs, PanSearchHub.MODE_PAN_SEARCH, "");
        checkEquals(1, subResult.size(), "Detail popup 订阅源 mode keeps VOD site only");
        checkEquals("vod1", subResult.get(0).key, "Detail popup 订阅源 mode contains vod1");
        checkEquals(1, panResult.size(), "Detail popup 盘搜 mode extracts pan-search site");
        checkEquals("pansou_sub", panResult.get(0).key, "Detail popup 盘搜 mode contains pansou_sub");

        Cms.Video panHit = new Cms.Video();
        panHit.id = "mmps://test1";
        panHit.title = "泥面人2026 1080 外挂中英字幕";
        SearchVariants.VideoMatch panMatcher =
                TvDetailAllSourceSearchDialog.matcherForPopupSite(
                        "泥面人", PanSearchHub.MODE_PAN_SEARCH, psSite);
        check(
                panMatcher.test(panHit),
                "Detail popup 盘搜 matcher accepts noisy PanSou release titles");
    }

    private static void testHomeDoubleMenuKeyTracker() {
        HomeKeyTracker tracker = new HomeKeyTracker();
        check(!tracker.menuTap(1000L, 0), "First MENU tap does not trigger double-tap");
        check(tracker.menuTap(1300L, 0), "Second MENU tap within 450ms triggers NAS/Marco chooser");
        check(!tracker.menuTap(1400L, 0), "Third tap starts fresh sequence after reset");
        check(!tracker.menuTap(2000L, 0), "Tap outside 450ms window does not trigger");
        check(!tracker.menuTap(2100L, 1), "Long-press repeat MENU event never triggers double-tap");
        check(!tracker.menuTap(2200L, 0), "Tap after repeat reset starts fresh");
        check(tracker.menuTap(2500L, 0), "Second discrete tap after reset triggers cleanly");
    }

    private static void testFnosClientAuthxAndUrls() {
        String authx = FnosClient.genAuthx("/v/api/v1/mediadb/list", "", "123456", 1700000000000L);
        String expectedDataMd5 = FnosClient.md5Hex("");
        String expectedSign =
                FnosClient.md5Hex(
                        FnosClient.API_KEY
                                + "_/v/api/v1/mediadb/list_123456_1700000000000_"
                                + expectedDataMd5
                                + "_"
                                + FnosClient.API_SECRET);
        checkEquals(
                "nonce=123456&timestamp=1700000000000&sign=" + expectedSign,
                authx,
                "FnosClient.genAuthx matches exact fnOS MD5 signature vector");

        checkEquals(
                "http://nas.test:5666",
                FnosClient.normalizeBaseUrl("nas.test"),
                "Bare LAN host defaults to default port 5666");
        checkEquals(
                "http://nas.test:5666",
                FnosClient.normalizeBaseUrl("http://nas.test:5666/v/"),
                "Strips trailing /v/");
        checkEquals(
                "https://nas.example",
                FnosClient.normalizeBaseUrl("https://nas.example/v/api/v1"),
                "Preserves explicit HTTPS and strips /v/api/v1");
        check(FnosClient.isFnId("myfnosnas123"), "isFnId detects bare FN ID");
        check(!FnosClient.isFnId("nas.test:5666"), "isFnId rejects host:port");
        check(!FnosClient.isFnId("http://nas.test"), "isFnId rejects HTTP URL");

        FnosAccounts.Account acct = new FnosAccounts.Account();
        acct.id = "acct01";
        acct.baseUrl = "http://nas.test:5666";
        acct.token = "tok_secret_123";
        String imgUrl = FnosClient.buildImageUrl(acct.baseUrl, "/posters/p1.webp", 400, acct.id);
        checkEquals(
                "http://nas.test:5666/v/api/v1/sys/img/posters/p1.webp?w=400#mm-fnos=acct01",
                imgUrl,
                "buildImageUrl produces fnOS /sys/img URL with #mm-fnos fragment");
        Map<String, String> sameOriginHdrs =
                FnosAccounts.resolveImageHeadersForAccount(acct, imgUrl);
        checkEquals(
                "tok_secret_123",
                sameOriginHdrs.get("Authorization"),
                "Same-origin fnOS image gets Authorization header");
        check(
                sameOriginHdrs.get("Authx") != null
                        && sameOriginHdrs.get("Authx").contains("sign="),
                "Same-origin fnOS image gets signed Authx header");
        Map<String, String> crossOriginHdrs =
                FnosAccounts.resolveImageHeadersForAccount(
                        acct, "http://evil.example/v/api/v1/sys/img/p.webp#mm-fnos=acct01");
        check(
                crossOriginHdrs.isEmpty(),
                "Cross-origin image URL never leaks fnOS Authorization token");
    }

    private static void testFnosEngineEndToEndWithMockServer() throws Exception {
        final AtomicInteger mediaDbHits = new AtomicInteger(0);
        final List<String> recordedPayloads = new CopyOnWriteArrayList<>();
        final List<String> recordedReferers = new CopyOnWriteArrayList<>();
        final List<String> watchedPayloads = new CopyOnWriteArrayList<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/v/api/v1/",
                exchange -> {
                    String path = exchange.getRequestURI().getPath();
                    String query = exchange.getRequestURI().getRawQuery();
                    String reqBody = readUtf8(exchange.getRequestBody());
                    String authx = exchange.getRequestHeaders().getFirst("Authx");
                    String client = exchange.getRequestHeaders().getFirst("x-trim-client");
                    String cookie = exchange.getRequestHeaders().getFirst("Cookie");
                    if (authx == null
                            || !authx.contains("sign=")
                            || !"web".equals(client)
                            || cookie == null
                            || !cookie.contains("mode=relay")) {
                        sendJson(exchange, 400, "{\"code\":400,\"msg\":\"missing auth headers\"}");
                        return;
                    }
                    if ("/v/api/v1/login".equals(path)) {
                        sendJson(exchange, 200, "{\"code\":0,\"data\":{\"token\":\"fn_tok_999\"}}");
                        return;
                    }
                    String token = exchange.getRequestHeaders().getFirst("Authorization");
                    if (!"fn_tok_999".equals(token)) {
                        sendJson(exchange, 401, "{\"code\":401,\"msg\":\"unauthorized\"}");
                        return;
                    }
                    if ("/v/api/v1/mediadb/list".equals(path)) {
                        if (mediaDbHits.incrementAndGet() == 1) {
                            // Verify automatic single retry on transient code == -2
                            sendJson(exchange, 200, "{\"code\":-2,\"msg\":\"transient\"}");
                            return;
                        }
                        sendJson(
                                exchange,
                                200,
                                "{\"code\":0,\"data\":[{\"guid\":\"db_movies\",\"title\":\"电影\",\"poster\":\"/p/m.jpg\",\"category\":\"Movie\"},{\"guid\":\"db_tv\",\"title\":\"电视剧\",\"posters\":[\"/p/t.jpg\"],\"category\":\"TV\"}]}");
                    } else if ("/v/api/v1/play/list".equals(path)) {
                        sendJson(
                                exchange,
                                200,
                                "{\"code\":0,\"data\":[{\"guid\":\"ep_1\",\"title\":\"第一集\",\"tv_title\":\"三体\",\"type\":\"Episode\",\"poster\":\"/p/santi.jpg\",\"episode_number\":1,\"ts\":620,\"duration\":2700,\"watched\":0}]}");
                    } else if ("/v/api/v1/favorite/list".equals(path)) {
                        sendJson(
                                exchange,
                                200,
                                "{\"code\":0,\"data\":{\"list\":[{\"guid\":\"mv_1\",\"title\":\"流浪地球2\",\"type\":\"Movie\",\"poster\":\"/p/ld2.jpg\",\"vote_average\":\"8.3\"}],\"total\":1}}");
                    } else if ("/v/api/v1/item/list".equals(path)) {
                        sendJson(
                                exchange,
                                200,
                                "{\"code\":0,\"data\":{\"list\":[{\"guid\":\"tv_1\",\"title\":\"三体\",\"type\":\"TV\",\"poster\":\"/p/tv1.jpg\",\"number_of_episodes\":30,\"air_date\":\"2023-01-15\",\"vote_average\":\"8.7\"}],\"total\":1}}");
                    } else if ("/v/api/v1/search/list".equals(path)) {
                        check(query != null && query.startsWith("q="), "Search passes q= query");
                        sendJson(
                                exchange,
                                200,
                                "{\"code\":0,\"data\":[{\"guid\":\"tv_1\",\"title\":\"三体\",\"type\":\"TV\",\"poster\":\"/p/tv1.jpg\"}]}");
                    } else if ("/v/api/v1/item/tv_1".equals(path)) {
                        sendJson(
                                exchange,
                                200,
                                "{\"code\":0,\"data\":{\"guid\":\"tv_1\",\"type\":\"TV\",\"title\":\"三体\",\"poster\":\"/p/tv1.jpg\",\"backdrops\":\"/b/tv1.jpg\",\"overview\":\"纳米科学家汪淼进入三体游戏\",\"release_date\":\"2023-01-15\",\"vote_average\":\"8.7\",\"production_countries\":[\"中国大陆\"]}}");
                    } else if ("/v/api/v1/season/list/tv_1".equals(path)) {
                        sendJson(
                                exchange,
                                200,
                                "{\"code\":0,\"data\":[{\"guid\":\"season_1\",\"title\":\"第一季\",\"season_number\":1}]}");
                    } else if ("/v/api/v1/episode/list/season_1".equals(path)) {
                        sendJson(
                                exchange,
                                200,
                                "{\"code\":0,\"data\":[{\"guid\":\"ep_1\",\"title\":\"科学边界\",\"episode_number\":1,\"watched\":1,\"ts\":2650,\"duration\":2700},{\"guid\":\"ep_2\",\"title\":\"射手与农场主\",\"episode_number\":2,\"watched\":0,\"ts\":320,\"duration\":2700}]}");
                    } else if ("/v/api/v1/play/info".equals(path)) {
                        sendJson(
                                exchange,
                                200,
                                "{\"code\":0,\"data\":{\"guid\":\"ep_2\",\"type\":\"Episode\",\"media_guid\":\"media_002\",\"video_guid\":\"v_2\",\"audio_guid\":\"a_2\",\"subtitle_guid\":\"s_2\",\"ts\":320,\"item\":{\"title\":\"射手与农场主\",\"duration\":2700}}}");
                    } else if ("/v/api/v1/stream".equals(path)) {
                        sendJson(
                                exchange,
                                200,
                                "{\"code\":0,\"data\":{\"video_stream\":{\"width\":3840,\"height\":2160,\"bps\":18000000,\"duration\":2700},\"file_stream\":{\"file_name\":\"S01E02.mkv\",\"path\":\"/vol1/tv/S01E02.mkv\",\"duration\":2700},\"subtitle_streams\":[{\"guid\":\"sub_ext_1\",\"title\":\"简中\",\"language\":\"chi\",\"codec_name\":\"ass\",\"is_external\":1,\"is_default\":1}]}}");
                    } else if ("/v/api/v1/play/record".equals(path)) {
                        recordedPayloads.add(reqBody);
                        String ref = exchange.getRequestHeaders().getFirst("Referer");
                        recordedReferers.add(ref == null ? "" : ref);
                        sendJson(exchange, 200, "{\"code\":0,\"data\":true}");
                    } else if ("/v/api/v1/item/watched".equals(path)) {
                        watchedPayloads.add(reqBody);
                        sendJson(exchange, 200, "{\"code\":0,\"data\":true}");
                    } else {
                        sendJson(exchange, 404, "{\"code\":404,\"msg\":\"not found\"}");
                    }
                });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            String token = FnosClient.login(baseUrl, "admin", "secret");
            checkEquals("fn_tok_999", token, "FnosClient.login obtains fnOS token");

            FnosAccounts.Account acct = new FnosAccounts.Account();
            acct.id = "nas01";
            acct.name = "客厅飞牛";
            acct.baseUrl = baseUrl;
            acct.username = "admin";
            acct.password = "secret";
            acct.token = token;

            FnosEngine engine = new FnosEngine(acct);

            // 1. home() retries transient -2 and returns Continue Watching + Favorites + Libraries
            JSONObject home = new JSONObject(engine.home());
            checkEquals(
                    2, mediaDbHits.get(), "FnosClient auto-retried mediadb/list once on code=-2");
            JSONArray classes = home.getJSONArray("class");
            checkEquals(4, classes.length(), "home() includes 继续观看, 我的收藏, and 2 NAS libraries");
            checkEquals(
                    1,
                    home.getJSONArray("list").length(),
                    "home() populates Continue Watching cards");

            // 2. category() & search()
            JSONObject cat = new JSONObject(engine.category("db_tv", 1));
            checkEquals(
                    1, cat.getJSONArray("list").length(), "category(db_tv) returns library items");
            JSONObject fav = new JSONObject(engine.category(FnosEngine.CAT_FAVORITE, 1));
            checkEquals(
                    "流浪地球2",
                    fav.getJSONArray("list").getJSONObject(0).getString("vod_name"),
                    "favorites tab works");
            JSONObject sr = new JSONObject(engine.search("三体", 1));
            checkEquals(1, sr.getJSONArray("list").length(), "search() returns matching NAS items");

            // 3. detail() builds multi-season lines with watched & progress labels
            JSONObject detail = new JSONObject(engine.detail("tv_1"));
            JSONObject vod = detail.getJSONArray("list").getJSONObject(0);
            checkEquals(
                    "飞牛 · 第 1 季",
                    vod.getString("vod_play_from"),
                    "detail() builds season play line");
            String playUrl = vod.getString("vod_play_url");
            check(playUrl.contains("已看$ep_1"), "detail() marks watched episode");
            check(
                    playUrl.contains("05:20$ep_2"),
                    "detail() shows resume time on in-progress episode");
            check(
                    vod.getString("vod_pic").contains("#mm-fnos=nas01"),
                    "detail() tags poster with #mm-fnos");

            // 4. player() builds direct Range stream + signed headers + fnosSession + resume + subs
            JSONObject play = new JSONObject(engine.player("飞牛 · 第 1 季", "ep_2"));
            checkEquals(
                    baseUrl + "/v/api/v1/media/range/media_002",
                    play.getString("url"),
                    "player() resolves fnOS direct Range URL");
            checkEquals(
                    320_000, play.getInt("fnosResumeMs"), "player() carries fnOS server resume ms");
            JSONObject hdr = play.getJSONObject("header");
            checkEquals(
                    "fn_tok_999", hdr.getString("Authorization"), "player() attaches token header");
            check(hdr.getString("Authx").contains("sign="), "player() attaches Authx signature");
            JSONArray subs = play.getJSONArray("subs");
            checkEquals(1, subs.length(), "player() attaches external fnOS subtitles");
            checkEquals(
                    baseUrl + "/v/api/v1/subtitle/dl/sub_ext_1",
                    subs.getJSONObject(0).getString("url"),
                    "player() builds /v/api/v1/subtitle/dl/<id> URL");

            // 5. Reporter posts play/record + Referer and marks watched at >= 90%
            FnosEngine.Reporter reporter =
                    FnosEngine.Reporter.fromSession(play.getJSONObject("fnosSession"));
            check(reporter != null, "Reporter created from fnosSession");
            reporter.stop(2_500_000, 2_700_000); // 2500s / 2700s = 92.6% -> triggers watched!
            long deadline = System.currentTimeMillis() + 5000L;
            while ((recordedPayloads.isEmpty() || watchedPayloads.isEmpty())
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(30L);
            }
            checkEquals(1, recordedPayloads.size(), "Reporter posted /v/api/v1/play/record");
            JSONObject recJson = new JSONObject(recordedPayloads.get(0));
            checkEquals("ep_2", recJson.getString("item_guid"), "play/record item_guid");
            checkEquals("media_002", recJson.getString("media_guid"), "play/record media_guid");
            checkEquals(2500L, recJson.getLong("ts"), "play/record ts in seconds");
            check(
                    recordedReferers.get(0).contains("/v/video/ep_2?media_guid=media_002"),
                    "play/record sets fnOS Referer header");
            checkEquals(
                    1, watchedPayloads.size(), "Reporter marks item watched at >= 90% completion");
        } finally {
            server.stop(0);
        }
    }

    private static void testFnosAdversarialSecurityAndBoundaryInputs() {
        // 1. Strict FN ID validation blocks path/query/fragment/CRLF/unicode injection
        check(FnosClient.isFnId("abc123"), "isFnId accepts min 6-char ASCII ID");
        check(
                FnosClient.isFnId("a1_b2-c3d4e5f6g7h8i9j0k1l2m3n4"),
                "isFnId accepts max 30-char ASCII ID with _ and -");
        check(!FnosClient.isFnId(null), "isFnId rejects null");
        check(!FnosClient.isFnId(""), "isFnId rejects empty");
        check(!FnosClient.isFnId("abc12"), "isFnId rejects 5-char ID");
        check(!FnosClient.isFnId("a123456789012345678901234567890"), "isFnId rejects 31-char ID");
        check(!FnosClient.isFnId("../admin"), "isFnId rejects path traversal");
        check(!FnosClient.isFnId("myfnid?x=1"), "isFnId rejects query injection");
        check(!FnosClient.isFnId("myfnid#frag"), "isFnId rejects fragment injection");
        check(!FnosClient.isFnId("my fnid"), "isFnId rejects whitespace");
        check(!FnosClient.isFnId("myfnid\r\nX:1"), "isFnId rejects CRLF");
        check(!FnosClient.isFnId("飞牛账号1234"), "isFnId rejects non-ASCII");

        // 2. Hostile URL normalization & IPv6 support
        checkEquals("", FnosClient.normalizeBaseUrl(null), "normalizeBaseUrl rejects null");
        checkEquals("", FnosClient.normalizeBaseUrl(""), "normalizeBaseUrl rejects empty");
        checkEquals(
                "",
                FnosClient.normalizeBaseUrl("javascript:alert(1)"),
                "normalizeBaseUrl rejects javascript:");
        checkEquals(
                "",
                FnosClient.normalizeBaseUrl("file:///etc/passwd"),
                "normalizeBaseUrl rejects file:");
        checkEquals(
                "",
                FnosClient.normalizeBaseUrl("ftp://nas.test:5666"),
                "normalizeBaseUrl rejects ftp:");
        checkEquals(
                "",
                FnosClient.normalizeBaseUrl("intent://open#Intent;end"),
                "normalizeBaseUrl rejects intent:");
        checkEquals(
                "",
                FnosClient.normalizeBaseUrl("http://" + "user:pass@" + "nas.test:5666"),
                "normalizeBaseUrl rejects userinfo credentials");
        checkEquals(
                "",
                FnosClient.normalizeBaseUrl("http://nas.test@evil.example:5666"),
                "normalizeBaseUrl rejects userinfo host spoofing");
        checkEquals(
                "",
                FnosClient.normalizeBaseUrl("http://nas.test:99999"),
                "normalizeBaseUrl rejects out-of-range port");
        checkEquals(
                "",
                FnosClient.normalizeBaseUrl("http://nas.test:5666\r\nX-Injected: 1"),
                "normalizeBaseUrl rejects CRLF control chars");
        checkEquals(
                "http://" + "[::1]:5666",
                FnosClient.normalizeBaseUrl("http://" + "[::1]:5666/v/"),
                "normalizeBaseUrl preserves IPv6 literal with explicit port");
        checkEquals(
                "http://" + "[::1]:5666",
                FnosClient.normalizeBaseUrl("[::1]"),
                "normalizeBaseUrl appends default port 5666 to bare IPv6");

        // 3. Header CRLF sanitization
        checkEquals(
                "tok_123X-Evil: 1",
                FnosClient.sanitizeHeaderValue("tok_123\r\nX-Evil: 1\0"),
                "sanitizeHeaderValue strips CR/LF/NUL");
        Map<String, String> cleanHdrs =
                FnosClient.buildSignedHeaders(
                        "tok\r\nInjected: yes", "/v/api/v1/login", "", "http://nas.test\r\nBad: 1");
        check(
                !cleanHdrs.get("Authorization").contains("\r")
                        && !cleanHdrs.get("Authorization").contains("\n"),
                "Authorization header cannot contain CR/LF");
        check(
                !cleanHdrs.get("Referer").contains("\r")
                        && !cleanHdrs.get("Referer").contains("\n"),
                "Referer header cannot contain CR/LF");

        // 4. GUID traversal & injection guards
        check(FnosClient.isValidGuid("media_002-abc.1"), "isValidGuid accepts normal GUID");
        check(!FnosClient.isValidGuid(null), "isValidGuid rejects null");
        check(!FnosClient.isValidGuid(""), "isValidGuid rejects empty");
        check(!FnosClient.isValidGuid("../etc"), "isValidGuid rejects ..");
        check(!FnosClient.isValidGuid("a/b"), "isValidGuid rejects /");
        check(!FnosClient.isValidGuid("a\\b"), "isValidGuid rejects backslash");
        check(!FnosClient.isValidGuid("a?x=1"), "isValidGuid rejects query ?");
        check(!FnosClient.isValidGuid("a#frag"), "isValidGuid rejects fragment #");
        check(!FnosClient.isValidGuid("%2f..%2fadmin"), "isValidGuid rejects percent encoding");
        check(!FnosClient.isValidGuid("id\r\nX:1"), "isValidGuid rejects CRLF");
        check(!FnosClient.isValidGuid("id with space"), "isValidGuid rejects space");
        checkEquals(
                "",
                FnosClient.buildStreamRangeUrl("http://nas.test:5666", "../secret"),
                "buildStreamRangeUrl rejects traversal GUID");
        checkEquals(
                "",
                FnosClient.buildSubtitleDownloadUrl("http://nas.test:5666", "sub?x=1"),
                "buildSubtitleDownloadUrl rejects query-injected GUID");
        checkEquals(
                "",
                FnosClient.buildImageUrl("http://nas.test:5666", "/../../etc/passwd", 400, "a1"),
                "buildImageUrl rejects path traversal");

        // 5. Image header origin isolation adversarial cases
        FnosAccounts.Account acct = new FnosAccounts.Account();
        acct.id = "acct01";
        acct.baseUrl = "http://nas.test:5666";
        acct.token = "tok_secret_123";
        check(
                FnosAccounts.resolveImageHeadersForAccount(
                                acct, "http://nas.test:5667/v/api/v1/sys/img/p.webp")
                        .isEmpty(),
                "Different port never receives fnOS Authorization");
        check(
                FnosAccounts.resolveImageHeadersForAccount(
                                acct, "https://nas.test:5666/v/api/v1/sys/img/p.webp")
                        .isEmpty(),
                "Different scheme never receives fnOS Authorization");
        check(
                FnosAccounts.resolveImageHeadersForAccount(
                                acct, "http://evil.example@nas.test:5666/v/api/v1/sys/img/p.webp")
                        .isEmpty(),
                "Userinfo-spoofed URL never receives fnOS Authorization");
        check(
                FnosAccounts.resolveImageHeadersForAccount(acct, "file://nas.test:5666/etc/passwd")
                        .isEmpty(),
                "file:// URL never receives fnOS Authorization");

        // 6. FN ID WebView URL/Origin helper hardening
        check(TvFnosConnectDialog.isHttpOrHttpsUrl("https://nas.example/v/"), "allows https");
        check(TvFnosConnectDialog.isHttpOrHttpsUrl("http://nas.test:5666"), "allows http");
        check(!TvFnosConnectDialog.isHttpOrHttpsUrl("file:///etc/passwd"), "blocks file://");
        check(!TvFnosConnectDialog.isHttpOrHttpsUrl("javascript:alert(1)"), "blocks javascript:");
        check(!TvFnosConnectDialog.isHttpOrHttpsUrl("intent://scan/#Intent;end"), "blocks intent:");
        check(!TvFnosConnectDialog.isHttpOrHttpsUrl("content://settings"), "blocks content:");
        checkEquals(
                "",
                TvFnosConnectDialog.extractOrigin("https://" + "user:pass@" + "nas.example/v/"),
                "extractOrigin rejects userinfo");
        checkEquals(
                "https://nas.example:8443",
                TvFnosConnectDialog.extractOrigin("https://nas.example:8443/v/signin?code=1"),
                "extractOrigin keeps scheme/host/port cleanly");
        check(
                TvFnosConnectDialog.isFnConnectOrigin("https://" + "5ddd.com"),
                "isFnConnectOrigin matches 5ddd.com");
        check(
                TvFnosConnectDialog.isFnConnectOrigin("https://" + "relay.5ddd.com"),
                "isFnConnectOrigin matches subdomain of 5ddd.com");
        check(
                !TvFnosConnectDialog.isFnConnectOrigin("https://5ddd.com.evil.example"),
                "isFnConnectOrigin rejects suffix-spoofed host");
    }

    private static void testFnosAdversarialNetworkLoopsAndReporter() throws Exception {
        final AtomicInteger persistentNeg2Hits = new AtomicInteger(0);
        final AtomicInteger loginHits = new AtomicInteger(0);
        final AtomicInteger protectedHits = new AtomicInteger(0);
        final AtomicInteger recordHits = new AtomicInteger(0);
        final AtomicInteger watchedHits = new AtomicInteger(0);
        final boolean[] acceptFreshToken = {false};

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/v/api/v1/",
                exchange -> {
                    String path = exchange.getRequestURI().getPath();
                    if ("/v/api/v1/login".equals(path)) {
                        int n = loginHits.incrementAndGet();
                        sendJson(
                                exchange,
                                200,
                                "{\"code\":0,\"data\":{\"token\":\"fresh_tok_" + n + "\"}}");
                    } else if ("/v/api/v1/mediadb/list".equals(path)) {
                        String tok = exchange.getRequestHeaders().getFirst("Authorization");
                        if ("trigger_neg2".equals(tok)) {
                            persistentNeg2Hits.incrementAndGet();
                            sendJson(exchange, 200, "{\"code\":-2,\"msg\":\"still busy\"}");
                        } else if (acceptFreshToken[0]
                                && tok != null
                                && tok.startsWith("fresh_tok_")) {
                            protectedHits.incrementAndGet();
                            sendJson(exchange, 200, "{\"code\":0,\"data\":[]}");
                        } else {
                            protectedHits.incrementAndGet();
                            sendJson(exchange, 401, "{\"code\":401,\"msg\":\"expired\"}");
                        }
                    } else if ("/v/api/v1/play/list".equals(path)) {
                        sendJson(exchange, 200, "{\"code\":0,\"data\":[]}");
                    } else if ("/v/api/v1/play/info".equals(path)) {
                        sendJson(
                                exchange,
                                200,
                                "{\"code\":0,\"data\":{\"guid\":\"ep_strm\",\"type\":\"Movie\",\"media_guid\":\"m_strm\",\"ts\":0,\"item\":{\"title\":\"STRM片\",\"duration\":3600}}}");
                    } else if ("/v/api/v1/stream".equals(path)) {
                        sendJson(
                                exchange,
                                200,
                                "{\"code\":0,\"data\":{\"file_stream\":{\"file_name\":\"film.strm\",\"path\":\"/vol/film.strm\",\"duration\":3600},\"direct_link_qualities\":[{\"url\":\"https://cdn.example/v.mkv?a=1\\u0026b=2\",\"resolution\":\"4K\",\"bitrate\":20000000}],\"header\":{\"Cookie\":[\"k1=v1\\r\\nInjected:1\",\"k2=v2\"]}}}");
                    } else if ("/v/api/v1/play/record".equals(path)) {
                        recordHits.incrementAndGet();
                        sendJson(exchange, 200, "{\"code\":0,\"data\":true}");
                    } else if ("/v/api/v1/item/watched".equals(path)) {
                        watchedHits.incrementAndGet();
                        sendJson(exchange, 200, "{\"code\":0,\"data\":true}");
                    } else {
                        sendJson(exchange, 404, "{\"code\":404}");
                    }
                });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

            // 1. Persistent code == -2 retries EXACTLY once (2 total hits) then throws IOException
            boolean neg2Threw = false;
            try {
                FnosClient.listMediaDbs(baseUrl, "trigger_neg2");
            } catch (IOException expected) {
                neg2Threw = true;
            }
            check(neg2Threw, "Persistent code=-2 throws IOException");
            checkEquals(
                    2,
                    persistentNeg2Hits.get(),
                    "Persistent code=-2 makes exactly 2 attempts (1 retry), never loops");

            // 2. Persistent 401 re-logins EXACTLY once then throws AuthExpiredException
            FnosAccounts.Account failingAcct = new FnosAccounts.Account();
            failingAcct.id = "adv1";
            failingAcct.baseUrl = baseUrl;
            failingAcct.username = "u";
            failingAcct.password = "p";
            failingAcct.token = "stale_tok";
            FnosEngine failingEngine = new FnosEngine(failingAcct);
            boolean authThrew = false;
            try {
                failingEngine.home();
            } catch (FnosClient.AuthExpiredException expected) {
                authThrew = true;
            }
            check(authThrew, "Persistent 401 propagates AuthExpiredException");
            checkEquals(1, loginHits.get(), "Persistent 401 re-logins exactly once");
            checkEquals(2, protectedHits.get(), "Persistent 401 attempts protected API twice max");

            // 3. Successful auto-relogin recovers seamlessly and updates token
            acceptFreshToken[0] = true;
            loginHits.set(0);
            protectedHits.set(0);
            failingAcct.token = "stale_tok_2";
            String recoveredHome = failingEngine.home();
            check(recoveredHome.contains("\"class\""), "Auto-relogin recovers home() cleanly");
            checkEquals(1, loginHits.get(), "Auto-relogin called login once");
            check(
                    failingAcct.token.startsWith("fresh_tok_"),
                    "Auto-relogin updated account token in place");

            // 4. STRM direct link preserves sanitized cloud Cookie and decodes \u0026
            JSONObject strmPlay = new JSONObject(failingEngine.player("飞牛直连", "ep_strm"));
            checkEquals(
                    "https://cdn.example/v.mkv?a=1&b=2",
                    strmPlay.getString("url"),
                    "STRM direct link decodes \\u0026 cleanly");
            String strmCookie = strmPlay.getJSONObject("header").getString("Cookie");
            check(
                    strmCookie.contains("k1=v1")
                            && strmCookie.contains("k2=v2")
                            && !strmCookie.contains("\r")
                            && !strmCookie.contains("\n"),
                    "STRM Cookie header preserves multi-cookie value with CRLF stripped");
            check(
                    !strmPlay.getJSONObject("fnosSession").optBoolean("directRange", true),
                    "STRM session marks directRange=false");

            // 5. Reporter rejects malformed sessions and deduplicates pause/stop
            check(
                    FnosEngine.Reporter.fromSession(
                                    new JSONObject()
                                            .put("baseUrl", "javascript:alert(1)")
                                            .put("itemGuid", "ep1")
                                            .put("mediaGuid", "m1"))
                            == null,
                    "Reporter rejects hostile baseUrl");
            check(
                    FnosEngine.Reporter.fromSession(
                                    new JSONObject()
                                            .put("baseUrl", baseUrl)
                                            .put("itemGuid", "../evil")
                                            .put("mediaGuid", "m1"))
                            == null,
                    "Reporter rejects traversal itemGuid");

            JSONObject validSess =
                    new JSONObject()
                            .put("accountId", "adv1")
                            .put("baseUrl", baseUrl)
                            .put("token", "fresh_tok_1")
                            .put("itemGuid", "ep_strm")
                            .put("mediaGuid", "m_strm")
                            .put("durationSec", 3600);
            FnosEngine.Reporter repZero = FnosEngine.Reporter.fromSession(validSess);
            repZero.stop(0, 3_600_000);
            repZero.stop(-5000, 3_600_000);

            FnosEngine.Reporter repPartial = FnosEngine.Reporter.fromSession(validSess);
            repPartial.update(60_000, 3_600_000, true);
            repPartial.update(60_000, 3_600_000, true); // duplicate pause at same second -> skipped
            repPartial.stop(1_000_000, 3_600_000); // 27.7% -> record only, NOT watched
            repPartial.stop(1_000_000, 3_600_000); // duplicate stop -> skipped

            long deadline = System.currentTimeMillis() + 4000L;
            while (recordHits.get() < 2 && System.currentTimeMillis() < deadline) {
                Thread.sleep(30L);
            }
            Thread.sleep(200L);
            checkEquals(
                    2,
                    recordHits.get(),
                    "Reporter sends exactly 2 records (1 deduped pause + 1 deduped stop; 0 for <=0ms)");
            checkEquals(
                    0,
                    watchedHits.get(),
                    "Reporter never marks watched when progress is below 90%");
        } finally {
            server.stop(0);
        }
    }

    private static void testPanSearchAndHomeKeyAdversarialEdgeCases() {
        // Subscription site whose raw key happens to start with pansou_ must STILL be treated as
        // subscription scoped key (only exact prefix "pansou::" / "panapi::" are managed keys)
        check(
                TvMultiSourceStore.isStableScopedKey("pansou_sub::a1b2c3d4"),
                "Subscription key pansou_sub::<8hex> remains stable-scoped");
        check(
                !TvMultiSourceStore.isStableScopedKey("pansou::01234567"),
                "Managed PanSou key pansou::<8hex> is never treated as subscription-scoped");
        check(
                !TvMultiSourceStore.isStableScopedKey("panapi::89abcdef"),
                "Managed CustomPanApi key panapi::<8hex> is never treated as subscription-scoped");

        // Null-safe detail popup helpers
        check(
                TvDetailAllSourceSearchDialog.resolvePopupSitesForMode(
                                null, null, PanSearchHub.MODE_PAN_SEARCH, "")
                        .isEmpty(),
                "resolvePopupSitesForMode handles null site list cleanly");
        checkEquals(
                "",
                TvDetailAllSourceSearchDialog.cleanPopupSearchQuery(null),
                "cleanPopupSearchQuery handles null");
        checkEquals(
                "九品芝麻官",
                TvDetailAllSourceSearchDialog.cleanPopupSearchQuery("九品芝麻官 [4K原盘] (国语)"),
                "cleanPopupSearchQuery strips quality/audio brackets");

        // HomeKeyTracker adversarial clock & rapid-tap checks
        HomeKeyTracker tracker = new HomeKeyTracker();
        check(!tracker.menuTap(1000L, 0), "Initial tap 1000ms");
        check(!tracker.menuTap(500L, 0), "Backwards clock jump never falsely triggers double-tap");
        check(!tracker.menuTap(0L, 0), "Zero timestamp never falsely triggers");
        check(tracker.menuTap(200L, 0), "Valid tap within 450ms after 0ms triggers");
        // Rapid 4 taps: triggers ONLY on #2 and #4
        HomeKeyTracker rapid = new HomeKeyTracker();
        check(!rapid.menuTap(100L, 0), "Rapid tap #1 false");
        check(rapid.menuTap(200L, 0), "Rapid tap #2 true");
        check(!rapid.menuTap(300L, 0), "Rapid tap #3 false");
        check(rapid.menuTap(400L, 0), "Rapid tap #4 true");
        // Interleaving up() never corrupts menuTap() state
        HomeKeyTracker mixed = new HomeKeyTracker();
        check(!mixed.menuTap(1000L, 0), "Mixed menu tap #1");
        mixed.up(1050L, 0);
        check(mixed.menuTap(1200L, 0), "Mixed menu tap #2 still triggers despite up()");
    }

    private static String readUtf8(InputStream in) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) >= 0) bos.write(buf, 0, n);
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void sendJson(HttpExchange exchange, int code, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteRecursive(c);
        }
        f.delete();
    }
}
