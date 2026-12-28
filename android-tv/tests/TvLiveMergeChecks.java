package com.pilipala.marcomovie;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pure-JVM behavioral verification suite covering Codex plan L1, L2, L3, and L4:
 *
 * <ul>
 *   <li>L1: TXT / M3U / JSON single-source same-name merge ON -> OFF -> ON without accumulation,
 *       single-row multi-stream preservation, independent 2x2 matrix with cross-source merge, and
 *       one-time fresh-vs-upgrade default initialization.
 *   <li>L2: Strict alias/qualifier rules (CCTV-5 vs 5+, CCTV-4 Europe/America, dedicated 4K/8K,
 *       languages, timeshift, conflicting IDs with ID-less middle item, cross-group isolation,
 *       Emby distinct IDs, anonymous placeholders) + independent search/favorites.
 *   <li>L3: Exact stream dedup (same URL with distinct Referer/Cookie/Authorization/DRM/catchup)
 *       in both single-source and cross-source merge, no secret leakage, direct+webview selectable
 *       lines, bounded engine-safe failover, multicast guidance, per-line catchup & headers.
 *   <li>L4: Raw vs merged custom ordering separation & restoration, bidirectional focus mapping,
 *       stale config snapshot rejection, 12,000-row catalog scaling, and unified dual-entry
 *       settings & 46-key Prefs.KEYS contract.
 * </ul>
 */
public final class TvLiveMergeChecks {
    static int checks;

    static void check(boolean cond, String name) {
        if (!cond) throw new AssertionError("FAILED: " + name);
        checks++;
        System.out.println("PASS " + name);
    }

    static String readTvSrc(String fileName) throws Exception {
        Path p = Paths.get("android-tv/src/main/java/com/pilipala/marcomovie/" + fileName);
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }

    private static LiveCatalog.Catalog derive(LiveCatalog.Catalog raw, boolean merge) {
        return LiveQualityPolicy.deriveSingleSourceCatalog(
                raw, "测试源", "src://test", "", false, Collections.emptyMap(), true, merge);
    }

    private static LiveCatalog.Channel mkChannel(
            String name, String id, String url, String referer, String catchupSrc) {
        LiveCatalog.Channel ch = new LiveCatalog.Channel();
        ch.name = name;
        ch.id = id == null ? "" : id;
        if (catchupSrc != null && !catchupSrc.isEmpty()) {
            ch.options.put("catchup", "append");
            ch.options.put("catchup-source", catchupSrc);
        }
        LiveCatalog.Stream s = new LiveCatalog.Stream();
        s.url = url;
        if (referer != null && !referer.isEmpty()) s.headers.put("Referer", referer);
        ch.streams.add(s);
        return ch;
    }

    public static void main(String[] args) throws Exception {
        testL1FormatsToggleAndMatrix();
        testL2ConflictAndNormalizationRules();
        testL3ExactDedupMixedLinesAndCatchup();
        testL4OrderingScaleAndContracts();
        System.out.println("OK " + checks + " TV live merge checks (L1-L4) passed");
    }

    private static void testL1FormatsToggleAndMatrix() throws Exception {
        // TXT: 2 same-group same-name distinct URLs + 1 exact duplicate + 1 single-row multi-stream
        String txt =
                "新闻组,#genre#\n"
                        + "新闻,http://example.invalid/news1.m3u8\n"
                        + "新闻,http://example.invalid/news2.m3u8\n"
                        + "新闻,http://example.invalid/news1.m3u8\n"
                        + "单行多线,http://example.invalid/m1.m3u8#http://example.invalid/m2.m3u8\n";
        LiveCatalog.Catalog rawTxt =
                LiveCatalog.parse(txt, "http://example.invalid/list.txt", Collections.emptyMap());
        verifyL1Cycle("TXT", rawTxt);

        // M3U: 2 same-group same-name distinct URLs + 1 exact duplicate + 1 single-row multi-stream
        String m3u =
                "#EXTM3U\n"
                        + "#EXTINF:-1 group-title=\"新闻组\",新闻\n"
                        + "http://example.invalid/news1.m3u8\n"
                        + "#EXTINF:-1 group-title=\"新闻组\",新闻\n"
                        + "http://example.invalid/news2.m3u8\n"
                        + "#EXTINF:-1 group-title=\"新闻组\",新闻\n"
                        + "http://example.invalid/news1.m3u8\n"
                        + "#EXTINF:-1 group-title=\"新闻组\",单行多线\n"
                        + "http://example.invalid/m1.m3u8#http://example.invalid/m2.m3u8\n";
        LiveCatalog.Catalog rawM3u =
                LiveCatalog.parse(m3u, "http://example.invalid/list.m3u", Collections.emptyMap());
        verifyL1Cycle("M3U", rawM3u);

        // JSON: 2 same-group same-name distinct URLs + 1 exact duplicate + 1 single-row
        // multi-stream
        String json =
                "{\"groups\":[{\"name\":\"新闻组\",\"channels\":["
                        + "{\"name\":\"新闻\",\"url\":\"http://example.invalid/news1.m3u8\"},"
                        + "{\"name\":\"新闻\",\"url\":\"http://example.invalid/news2.m3u8\"},"
                        + "{\"name\":\"新闻\",\"url\":\"http://example.invalid/news1.m3u8\"},"
                        + "{\"name\":\"单行多线\",\"urls\":[\"http://example.invalid/m1.m3u8\",\"http://example.invalid/m2.m3u8\"]}"
                        + "]}]}";
        LiveCatalog.Catalog rawJson =
                LiveCatalog.parse(json, "http://example.invalid/list.json", Collections.emptyMap());
        verifyL1Cycle("JSON", rawJson);

        // 2x2 independence matrix: singleSourceMerge (ON/OFF) x crossSourceMerge (ON/OFF)
        LiveCatalog.Catalog src2 =
                LiveCatalog.parse(
                        "新闻组,#genre#\n新闻,http://example.invalid/news3.m3u8\n",
                        "http://example.invalid/s2.txt",
                        Collections.emptyMap());
        LiveCatalog.Catalog crossOn =
                LiveQualityPolicy.mergeCatalogs(
                        Arrays.asList(
                                new LiveQualityPolicy.NamedCatalog("源1", rawTxt),
                                new LiveQualityPolicy.NamedCatalog("源2", src2)),
                        "",
                        false,
                        Collections.emptyMap(),
                        true);
        LiveCatalog.Catalog singleOff = derive(rawTxt, false);
        LiveCatalog.Catalog singleOn = derive(rawTxt, true);
        check(
                singleOff.groups.get(0).channels.size() == 4
                        && singleOn.groups.get(0).channels.size() == 2
                        && crossOn.channelCount() == 2
                        && crossOn.groups.get(0).channels.get(0).streams.size() == 3,
                "L1 2x2 matrix: single-source merge and cross-source merge operate independently");

        // Fresh install default ON vs upgraded user default OFF + persistence across restart
        Map<String, String> freshMap = new HashMap<>();
        LiveLineMemory.Store freshStore =
                new LiveLineMemory.Store() {
                    @Override
                    public String read(String k) {
                        return freshMap.getOrDefault(k, "");
                    }

                    @Override
                    public void write(String k, String v) {
                        freshMap.put(k, v);
                    }
                };
        LiveLineMemory freshMem = new LiveLineMemory(freshStore);
        check(
                !freshMem.hasMergeSameNameSetting()
                        && freshMem.initMergeSameNameDefaultIfUnset(false)
                        && freshMem.mergeSameName(),
                "L1 fresh install initializes merge_same_name=true once");
        // Even after later writing live records, restart must NOT flip merge_same_name
        freshMem.rememberChannel("srcA", "ch1");
        LiveLineMemory freshReopen = new LiveLineMemory(freshStore);
        check(
                freshReopen.initMergeSameNameDefaultIfUnset(true) && freshReopen.mergeSameName(),
                "L1 fresh install keeps persisted merge_same_name=true after restart");

        Map<String, String> upgradeMap = new HashMap<>();
        upgradeMap.put("channel.existing", "old-ch");
        LiveLineMemory.Store upgradeStore =
                new LiveLineMemory.Store() {
                    @Override
                    public String read(String k) {
                        return upgradeMap.getOrDefault(k, "");
                    }

                    @Override
                    public void write(String k, String v) {
                        upgradeMap.put(k, v);
                    }
                };
        LiveLineMemory upgMem = new LiveLineMemory(upgradeStore);
        check(
                !upgMem.initMergeSameNameDefaultIfUnset(true) && !upgMem.mergeSameName(),
                "L1 upgraded user with prior live records initializes merge_same_name=false");
        upgMem.mergeSameName(true);
        check(
                new LiveLineMemory(upgradeStore).mergeSameName(),
                "L1 user explicitly toggling merge_same_name persists across reopen");
    }

    private static void verifyL1Cycle(String fmt, LiveCatalog.Catalog raw) {
        LiveCatalog.Catalog on1 = derive(raw, true);
        LiveCatalog.Catalog off = derive(raw, false);
        LiveCatalog.Catalog on2 = derive(raw, true);
        check(
                on1.mergedSingleSource
                        && on1.groups.size() == 1
                        && on1.groups.get(0).channels.size() == 2
                        && "新闻".equals(on1.groups.get(0).channels.get(0).name)
                        && on1.groups.get(0).channels.get(0).streams.size() == 2
                        && on1.groups.get(0).channels.get(1).streams.size() == 2,
                "L1 "
                        + fmt
                        + " merge ON yields 1 merged channel with 2 deduped lines + preserved multi-line row");
        check(
                !off.mergedSingleSource
                        && off.groups.size() == 1
                        && off.groups.get(0).channels.size() == 4
                        && off.groups.get(0).channels.get(3).streams.size() == 2,
                "L1 "
                        + fmt
                        + " merge OFF restores all 3 original rows and preserves single-row multi-stream");
        check(
                on2.groups.get(0).channels.size() == 2
                        && on2.groups.get(0).channels.get(0).streams.size() == 2
                        && raw.groups.get(0).channels.size() == 4,
                "L1 "
                        + fmt
                        + " re-enabling merge ON has zero accumulation and raw catalog stays immutable");
    }

    private static void testL2ConflictAndNormalizationRules() {
        // Normalization whitelist & strict separation checks
        check(
                LiveQualityPolicy.singleSourceMergeKey("CCTV-1")
                                .equals(LiveQualityPolicy.singleSourceMergeKey("CCTV1 综合 高清"))
                        && LiveQualityPolicy.singleSourceMergeKey("CCTV-1")
                                .equals(LiveQualityPolicy.singleSourceMergeKey("中央一台 [1080P]"))
                        && LiveQualityPolicy.singleSourceMergeKey("湖南卫视")
                                .equals(LiveQualityPolicy.singleSourceMergeKey("湖南卫视 HD"))
                        && LiveQualityPolicy.singleSourceMergeKey("HBO")
                                .equals(LiveQualityPolicy.singleSourceMergeKey("hbo  [FHD]"))
                        && LiveQualityPolicy.singleSourceMergeKey("CCTV-14")
                                .equals(LiveQualityPolicy.singleSourceMergeKey("CCTV14 少儿")),
                "L2 whitelisted HD/CCTV aliases normalize cleanly including two-digit CCTV-14");

        check(
                !LiveQualityPolicy.singleSourceMergeKey("CCTV-5")
                                .equals(LiveQualityPolicy.singleSourceMergeKey("CCTV-5+"))
                        && LiveQualityPolicy.singleSourceMergeKey("CCTV-5+")
                                .equals(LiveQualityPolicy.singleSourceMergeKey("CCTV5＋ 体育赛事")),
                "L2 CCTV-5 and CCTV-5+ remain separate while fullwidth ＋ unifies with +");

        check(
                !LiveQualityPolicy.singleSourceMergeKey("CCTV-4 欧洲")
                                .equals(LiveQualityPolicy.singleSourceMergeKey("CCTV-4 美洲"))
                        && !LiveQualityPolicy.singleSourceMergeKey("CCTV-4 欧洲")
                                .equals(LiveQualityPolicy.singleSourceMergeKey("CCTV-4")),
                "L2 CCTV-4 Europe, America, and default remain separate");

        check(
                !LiveQualityPolicy.singleSourceMergeKey("CCTV-4K")
                                .equals(LiveQualityPolicy.singleSourceMergeKey("CCTV-4"))
                        && !LiveQualityPolicy.singleSourceMergeKey("CCTV-8K")
                                .equals(LiveQualityPolicy.singleSourceMergeKey("CCTV-8"))
                        && !LiveQualityPolicy.singleSourceMergeKey("广东卫视4K")
                                .equals(LiveQualityPolicy.singleSourceMergeKey("广东卫视"))
                        && !LiveQualityPolicy.singleSourceMergeKey("电影4K")
                                .equals(LiveQualityPolicy.singleSourceMergeKey("电影")),
                "L2 dedicated 4K/8K channels never merge into non-4K/8K channels");

        check(
                !LiveQualityPolicy.singleSourceMergeKey("翡翠台 粤语")
                                .equals(LiveQualityPolicy.singleSourceMergeKey("翡翠台 国语"))
                        && !LiveQualityPolicy.singleSourceMergeKey("CCTV-1 粤语")
                                .equals(LiveQualityPolicy.singleSourceMergeKey("CCTV-1"))
                        && !LiveQualityPolicy.singleSourceMergeKey("CCTV-1 时移")
                                .equals(LiveQualityPolicy.singleSourceMergeKey("CCTV-1")),
                "L2 different languages and timeshift variants never merge");

        check(
                LiveQualityPolicy.singleSourceMergeKey("未命名频道").isEmpty()
                        && LiveQualityPolicy.singleSourceMergeKey("测试").isEmpty()
                        && LiveQualityPolicy.singleSourceMergeKey("频道 1").isEmpty()
                        && LiveQualityPolicy.singleSourceMergeKey("unknown").isEmpty(),
                "L2 anonymous and placeholder titles return empty merge key and stay unmerged");

        // Conflict pre-scan: id-a, id="" (middle row), id-b must NEVER bridge!
        LiveCatalog.Catalog cat = new LiveCatalog.Catalog();
        LiveCatalog.Group g1 = new LiveCatalog.Group();
        g1.name = "综合";
        g1.channels.add(mkChannel("新闻", "id-a", "http://example.invalid/a.m3u8", "", ""));
        g1.channels.add(mkChannel("新闻", "", "http://example.invalid/mid.m3u8", "", ""));
        g1.channels.add(mkChannel("新闻", "id-b", "http://example.invalid/b.m3u8", "", ""));
        g1.channels.add(mkChannel("新闻", "id-a", "http://example.invalid/a2.m3u8", "", ""));
        g1.channels.add(mkChannel("未命名频道", "", "http://example.invalid/anon1.m3u8", "", ""));
        g1.channels.add(mkChannel("未命名频道", "", "http://example.invalid/anon2.m3u8", "", ""));
        // Emby distinct channel IDs (even with blank ch.id)
        g1.channels.add(mkChannel("Emby电影", "", "mmemby://live?account=home&id=emby1", "", ""));
        g1.channels.add(mkChannel("Emby电影", "", "mmemby://live?account=home&id=emby2", "", ""));
        cat.groups.add(g1);

        // Cross-group same name ("新闻" in hidden/separate group)
        LiveCatalog.Group g2 = new LiveCatalog.Group();
        g2.name = "隐藏组";
        g2.channels.add(mkChannel("新闻", "", "http://example.invalid/g2.m3u8", "", ""));
        cat.groups.add(g2);

        LiveCatalog.Catalog merged = derive(cat, true);
        LiveCatalog.Group mg1 = merged.groups.get(0);
        LiveCatalog.Group mg2 = merged.groups.get(1);
        check(
                mg1.channels.size() == 7
                        && mg1.channels.get(0).id.equals("id-a")
                        && mg1.channels.get(0).streams.size() == 2
                        && mg1.channels.get(1).id.isEmpty()
                        && mg1.channels.get(1).streams.size() == 1
                        && mg1.channels.get(2).id.equals("id-b")
                        && mg1.channels.get(2).streams.size() == 1
                        && mg1.channels.get(3).streams.size() == 1
                        && mg1.channels.get(4).streams.size() == 1
                        && mg1.channels.get(5).streams.size() == 1
                        && mg1.channels.get(6).streams.size() == 1
                        && mg2.channels.size() == 1
                        && mg2.channels.get(0).streams.size() == 1,
                "L2 pre-scan keeps conflicting IDs, ID-less middle row, Emby distinct IDs, anonymous rows, and cross-group channels separate");

        // Search & favorites independently address conflict channels and cross-group channels
        LiveSession session =
                new LiveSession(
                        null,
                        merged,
                        Collections.emptySet(),
                        Collections.emptySet(),
                        Collections.emptyMap());
        List<LiveCatalog.Group> searchHits =
                LiveSession.buildDisplayGroups(
                        merged,
                        Collections.emptySet(),
                        Collections.emptySet(),
                        "新闻",
                        Collections.emptyMap());
        check(
                searchHits.size() == 1 && searchHits.get(0).channels.size() == 4,
                "L2 search returns all 3 conflict channels in 综合 plus separate 新闻 in 隐藏组");

        // Blocking 隐藏组 hides its 新闻 without leaking its stream into 综合
        List<LiveCatalog.Group> blockedSearch =
                LiveSession.buildDisplayGroups(
                        merged,
                        Collections.emptySet(),
                        Collections.singleton("隐藏组"),
                        "新闻",
                        Collections.emptyMap());
        check(
                blockedSearch.size() == 1 && blockedSearch.get(0).channels.size() == 3,
                "L2 hiding group prevents cross-group channel leakage in search and display");

        // Favoriting conflict channel id-a does NOT favorite id-b
        LiveCatalog.Channel chA = mg1.channels.get(0);
        LiveCatalog.Channel chB = mg1.channels.get(2);
        Set<String> favs = LivePreferences.toggleFavoriteChannel(Collections.emptySet(), chA);
        check(
                LiveSession.isFavorite(favs, chA)
                        && !LiveSession.isFavorite(favs, chB)
                        && !LiveLineMemory.channelKey(chA).equals(LiveLineMemory.channelKey(chB)),
                "L2 conflict channels are independently favoritable and have distinct channel keys");
        check(
                session.channels.size() == 8,
                "L2 LiveSession holds all distinct channels consistently");
    }

    private static void testL3ExactDedupMixedLinesAndCatchup() throws Exception {
        // Same URL with different Referer, Cookie, Authorization, DRM, and catchup must NOT dedup
        LiveCatalog.Catalog raw = new LiveCatalog.Catalog();
        LiveCatalog.Group g = new LiveCatalog.Group();
        g.name = "测试";
        LiveCatalog.Channel r1 =
                mkChannel(
                        "综合台",
                        "",
                        "http://example.invalid/live.m3u8?id=1&token=secretA",
                        "https://ref-a.example.invalid",
                        "");
        r1.streams.get(0).headers.put("Cookie", "sid=cookieA");
        LiveCatalog.Channel r2 =
                mkChannel(
                        "综合台",
                        "",
                        "http://example.invalid/live.m3u8?id=1&token=secretA",
                        "https://ref-b.example.invalid",
                        "");
        r2.streams.get(0).headers.put("Cookie", "sid=cookieA");
        LiveCatalog.Channel r3 =
                mkChannel(
                        "综合台",
                        "",
                        "http://example.invalid/live.m3u8?id=1&token=secretA",
                        "https://ref-a.example.invalid",
                        "");
        r3.streams.get(0).headers.put("Authorization", "Scheme " + "demo-hdr-b");
        LiveCatalog.Channel r4 =
                mkChannel(
                        "综合台",
                        "",
                        "http://example.invalid/live.m3u8?id=1&token=secretA",
                        "https://ref-a.example.invalid",
                        "");
        r4.streams.get(0).headers.put("Cookie", "sid=cookieA");
        r4.streams.get(0).options.put("inputstream.adaptive.license_type", "clearkey");
        r4.streams
                .get(0)
                .options
                .put(
                        "inputstream.adaptive.license_key",
                        "00001111222233334444555566667777:88889999aaaabbbbccccddddeeeeffff");
        // Exact duplicate of r1 with different header capitalization -> MUST dedup!
        LiveCatalog.Channel r1Dup =
                mkChannel("综合台", "", "http://example.invalid/live.m3u8?id=1&token=secretA", "", "");
        r1Dup.streams.get(0).headers.put("referer", "https://ref-a.example.invalid");
        r1Dup.streams.get(0).headers.put("cookie", "sid=cookieA");
        g.channels.addAll(Arrays.asList(r1, r2, r3, r4, r1Dup));
        raw.groups.add(g);

        String dk1 = LiveQualityPolicy.streamDedupKey(r1.streams.get(0), r1.options, "", "src1");
        String dk1Dup =
                LiveQualityPolicy.streamDedupKey(r1Dup.streams.get(0), r1Dup.options, "", "src1");
        String dk2 = LiveQualityPolicy.streamDedupKey(r2.streams.get(0), r2.options, "", "src1");
        check(
                dk1.equals(dk1Dup)
                        && !dk1.equals(dk2)
                        && !dk1.contains("secretA")
                        && !dk1.contains("cookieA")
                        && !dk1.contains("http://"),
                "L3 exact streamDedupKey normalizes header names, separates distinct headers, and hashes without secret leakage");

        LiveCatalog.Catalog mergedSingle = derive(raw, true);
        check(
                mergedSingle.groups.get(0).channels.size() == 1
                        && mergedSingle.groups.get(0).channels.get(0).streams.size() == 4,
                "L3 single-source merge keeps all 4 distinct header/auth/DRM lines and dedups only the exact duplicate");

        // Cross-source mergeCatalogs also fixes URL-only dedup bug
        LiveCatalog.Catalog sA = new LiveCatalog.Catalog();
        LiveCatalog.Group gA = new LiveCatalog.Group();
        gA.name = "默认";
        gA.channels.add(
                mkChannel(
                        "CCTV-1",
                        "",
                        "http://example.invalid/same.m3u8",
                        "https://a.example.invalid",
                        ""));
        sA.groups.add(gA);
        LiveCatalog.Catalog sB = new LiveCatalog.Catalog();
        LiveCatalog.Group gB = new LiveCatalog.Group();
        gB.name = "默认";
        gB.channels.add(
                mkChannel(
                        "CCTV-1",
                        "",
                        "http://example.invalid/same.m3u8",
                        "https://b.example.invalid",
                        ""));
        sB.groups.add(gB);
        LiveCatalog.Catalog cross =
                LiveQualityPolicy.mergeCatalogs(
                        Arrays.asList(
                                new LiveQualityPolicy.NamedCatalog("订阅A", sA),
                                new LiveQualityPolicy.NamedCatalog("订阅B", sB)),
                        "",
                        false,
                        Collections.emptyMap(),
                        true);
        check(
                cross.groups.get(0).channels.size() == 1
                        && cross.groups.get(0).channels.get(0).streams.size() == 2,
                "L3 cross-source mergeCatalogs preserves same-URL streams with different Referer headers");

        // Mixed direct + webview + multicast lines
        LiveCatalog.Stream direct1 = new LiveCatalog.Stream();
        direct1.url = "http://example.invalid/d1.m3u8";
        LiveCatalog.Stream direct2 = new LiveCatalog.Stream();
        direct2.url = "http://example.invalid/d2.m3u8";
        LiveCatalog.Stream web1 = new LiveCatalog.Stream();
        web1.url = "webview://https://example.invalid/watch";
        LiveCatalog.Stream mcast = new LiveCatalog.Stream();
        mcast.url = "udp://239.0.0.1:5000";
        List<LiveCatalog.Stream> mixed = Arrays.asList(web1, mcast, direct1, direct2);
        List<LiveQualityPolicy.QualityLine> selectable =
                LiveQualityPolicy.selectableLines(mixed, "", u -> u);
        check(
                selectable.size() == 3
                        && !selectable.get(0).webCompatible
                        && selectable.get(0).stream == direct1
                        && !selectable.get(1).webCompatible
                        && selectable.get(1).stream == direct2
                        && selectable.get(2).webCompatible
                        && selectable.get(2).stream == web1
                        && LiveQualityPolicy.unconfiguredMulticastCount(mixed, "") == 1
                        && LiveQualityPolicy.unconfiguredMulticastCount(
                                        mixed, "http://udpxy.example.invalid:4022")
                                == 0,
                "L3 selectableLines keeps direct lines first, preserves compatible webview lines, and tracks unconfigured multicast");

        // Bounded engine-isolated failover: direct1 fails -> direct2 -> stop (-1, never auto-opens
        // webview!)
        JSONArray qArr = new JSONArray();
        for (LiveQualityPolicy.QualityLine ql : selectable) {
            qArr.put(new JSONObject().put("url", ql.url).put("webCompatible", ql.webCompatible));
        }
        JSONObject media = new JSONObject().put("qualities", qArr).put("_qualityIdx", 0);
        int next1 = LiveQualityPolicy.nextLiveQuality(media);
        media.put("_liveTried", new JSONArray().put(0)).put("_qualityIdx", next1);
        int next2 = LiveQualityPolicy.nextLiveQuality(media);
        check(
                next1 == 1 && next2 == -1,
                "L3 bounded failover tries direct2 once after direct1 fails and terminates without crossing into webview");

        // Per-line catchup selection: Row 0 has no catchup (ref-a), Row 1 has catchup (ref-b)
        LiveCatalog.Catalog cuRaw = new LiveCatalog.Catalog();
        LiveCatalog.Group cuG = new LiveCatalog.Group();
        cuG.name = "回看组";
        LiveCatalog.Channel noCu =
                mkChannel(
                        "央视新闻",
                        "",
                        "http://example.invalid/live_nocu.m3u8",
                        "https://nocu.example.invalid",
                        "");
        LiveCatalog.Channel withCu =
                mkChannel(
                        "央视新闻",
                        "",
                        "http://example.invalid/live_cu.m3u8",
                        "https://cu.example.invalid",
                        "?start=${(b)timestamp}&end=${(e)timestamp}");
        cuG.channels.add(noCu);
        cuG.channels.add(withCu);
        cuRaw.groups.add(cuG);
        LiveCatalog.Catalog cuMerged = derive(cuRaw, true);
        LiveCatalog.Channel mergedCuCh = cuMerged.groups.get(0).channels.get(0);
        long t0 = 1_700_000_000_000L;
        long t1 = t0 + 1_800_000L;
        LiveEpgService.CatchupCandidate cand =
                LiveEpgService.resolveCatchupStream(
                        mergedCuCh, "", 0, t0, t1, TimeZone.getTimeZone("UTC"), t1 + 3_600_000L);
        check(
                LiveEpgService.supportsCatchup(mergedCuCh)
                        && cand != null
                        && cand.url.startsWith(
                                "http://example.invalid/live_cu.m3u8?start=1700000000")
                        && "https://cu.example.invalid".equals(cand.headers.get("Referer")),
                "L3 catchup picks the matching catchup-capable line with its own template and headers (never mixing headers from line 0)");

        // Per-line catchup-days window validation (Item 5): line 0 = 1 day, line 1 = 7 days
        LiveCatalog.Channel multiDaysCh = new LiveCatalog.Channel();
        multiDaysCh.name = "回看窗口测试";
        LiveCatalog.Stream day1 = new LiveCatalog.Stream();
        day1.url = "https://example.invalid/day1.m3u8";
        day1.headers.put("Referer", "https://r1.example.invalid/");
        day1.channelOptions.put("catchup", "append");
        day1.channelOptions.put("catchup-source", "?start={utc}&end={utcend}");
        day1.channelOptions.put("catchup-days", "1");
        LiveCatalog.Stream day7 = new LiveCatalog.Stream();
        day7.url = "https://example.invalid/day7.m3u8";
        day7.headers.put("Referer", "https://r7.example.invalid/");
        day7.channelOptions.put("catchup", "append");
        day7.channelOptions.put("catchup-source", "?s={utc}&e={utcend}");
        day7.channelOptions.put("catchup-days", "7");
        multiDaysCh.streams.add(day1);
        multiDaysCh.streams.add(day7);
        long nowMs = System.currentTimeMillis();
        long sixHoursAgo = nowMs - 6L * 3600_000L;
        long threeDaysAgo = nowMs - 3L * 86_400_000L;
        long tenDaysAgo = nowMs - 10L * 86_400_000L;
        LiveEpgService.CatchupCandidate hitRecent =
                LiveEpgService.resolveCatchupStream(
                        multiDaysCh, "", 0, sixHoursAgo, sixHoursAgo + 3600_000L, null, nowMs);
        LiveEpgService.CatchupCandidate hit3d =
                LiveEpgService.resolveCatchupStream(
                        multiDaysCh, "", 0, threeDaysAgo, threeDaysAgo + 3600_000L, null, nowMs);
        LiveEpgService.CatchupCandidate hit10d =
                LiveEpgService.resolveCatchupStream(
                        multiDaysCh, "", 0, tenDaysAgo, tenDaysAgo + 3600_000L, null, nowMs);
        LiveEpgService.CatchupCandidate hitFuture =
                LiveEpgService.resolveCatchupStream(
                        multiDaysCh, "", 0, nowMs + 3600_000L, nowMs + 7200_000L, null, nowMs);
        check(
                LiveEpgService.catchupDays(multiDaysCh) == 7
                        && hitRecent != null
                        && hitRecent.stream == day1
                        && "https://r1.example.invalid/".equals(hitRecent.headers.get("Referer"))
                        && hit3d != null
                        && hit3d.stream == day7
                        && "https://r7.example.invalid/".equals(hit3d.headers.get("Referer"))
                        && hit3d.url.startsWith("https://example.invalid/day7.m3u8?s=")
                        && hit10d == null
                        && hitFuture == null,
                "L3 catchup validates per-line catchup-days window (6h uses 1-day preferred, 3d switches to 7-day line with its own template+headers, 10d and future return null)");

        // Same URL with different channel-level playerType MUST NOT dedup (Item 3)
        String ptJson =
                "[{\"name\":\"News\",\"playerType\":1,\"url\":\"https://example.invalid/live\"},"
                        + "{\"name\":\"News\",\"playerType\":2,\"url\":\"https://example.invalid/live\"}]";
        LiveCatalog.Catalog ptRaw =
                LiveCatalog.parse(
                        ptJson, "https://example.invalid/pt.json", Collections.emptyMap());
        LiveCatalog.Catalog ptUnmerged = derive(ptRaw, false);
        LiveCatalog.Catalog ptMerged = derive(ptRaw, true);
        LiveCatalog.Catalog ptCross =
                LiveQualityPolicy.mergeCatalogs(
                        Collections.singletonList(new LiveQualityPolicy.NamedCatalog("S1", ptRaw)),
                        "",
                        false,
                        Collections.emptyMap(),
                        true);
        check(
                "1"
                                .equals(
                                        ptUnmerged
                                                .groups
                                                .get(0)
                                                .channels
                                                .get(0)
                                                .streams
                                                .get(0)
                                                .channelOptions
                                                .get("playerType"))
                        && "2"
                                .equals(
                                        ptUnmerged
                                                .groups
                                                .get(0)
                                                .channels
                                                .get(1)
                                                .streams
                                                .get(0)
                                                .channelOptions
                                                .get("playerType"))
                        && ptMerged.streamCount() == 2
                        && ptCross.streamCount() == 2,
                "L3 same URL with different channel playerType values preserves both lines in single-source and cross-source merge");

        // Unmerged search preserves distinct same-name ID-less rows & cross-group favorites stay
        // isolated (Item 2)
        String splitM3u =
                "#EXTM3U\n"
                        + "#EXTINF:-1 group-title=\"A\" tvg-id=\"\",新闻\nhttps://example.invalid/n1\n"
                        + "#EXTINF:-1 group-title=\"A\" tvg-id=\"\",新闻\nhttps://example.invalid/n2\n";
        LiveCatalog.Catalog splitRaw =
                LiveCatalog.parse(
                        splitM3u, "https://example.invalid/split.m3u", Collections.emptyMap());
        LiveCatalog.Catalog splitUnmerged = derive(splitRaw, false);
        LiveCatalog.Catalog splitMerged = derive(splitRaw, true);
        List<LiveCatalog.Group> unmergedSearch =
                LiveSession.buildDisplayGroups(splitUnmerged, null, null, "新闻", null);
        LiveCatalog.Channel splitRow0 = splitUnmerged.groups.get(0).channels.get(0);
        LiveCatalog.Channel splitRow1 = splitUnmerged.groups.get(0).channels.get(1);
        Set<String> favRow0 =
                LivePreferences.toggleFavoriteChannel(Collections.emptySet(), splitRow0);
        check(
                unmergedSearch.size() == 1
                        && unmergedSearch.get(0).channels.size() == 2
                        && LiveSession.isFavorite(favRow0, splitRow0)
                        && !LiveSession.isFavorite(favRow0, splitRow1)
                        && LiveSession.isFavorite(
                                favRow0, splitMerged.groups.get(0).channels.get(0)),
                "L2 unmerged search preserves both distinct ID-less rows and isolates row favorites while carrying over into merged mode");

        String crossGroupM3u =
                "#EXTM3U\n"
                        + "#EXTINF:-1 group-title=\"A\" tvg-id=\"N1\",新闻\nhttps://example.invalid/n1\n"
                        + "#EXTINF:-1 group-title=\"B\" tvg-id=\"N2\",新闻\nhttps://example.invalid/n2\n"
                        + "#EXTINF:-1 group-title=\"A\",地方台\nhttps://example.invalid/l1\n"
                        + "#EXTINF:-1 group-title=\"B\",地方台\nhttps://example.invalid/l2\n";
        LiveCatalog.Catalog cgCat =
                derive(
                        LiveCatalog.parse(
                                crossGroupM3u,
                                "https://example.invalid/cg.m3u",
                                Collections.emptyMap()),
                        true);
        LiveCatalog.Channel aN1 = cgCat.groups.get(0).channels.get(0);
        LiveCatalog.Channel bN2 = cgCat.groups.get(1).channels.get(0);
        LiveCatalog.Channel aLocal = cgCat.groups.get(0).channels.get(1);
        LiveCatalog.Channel bLocal = cgCat.groups.get(1).channels.get(1);
        Set<String> favAN1 = Collections.singleton(LiveSession.channelFavoriteKey(aN1));
        Set<String> favALocal = Collections.singleton(LiveSession.channelFavoriteKey(aLocal));
        check(
                LiveSession.isFavorite(favAN1, aN1)
                        && !LiveSession.isFavorite(favAN1, bN2)
                        && LiveSession.isFavorite(favALocal, aLocal)
                        && !LiveSession.isFavorite(favALocal, bLocal),
                "L2 cross-group same-name channels (both with distinct IDs and without IDs) never collide on favorites");

        // Round 4 P1-4: Merge OFF same-URL different Referer favorites stay isolated
        String sameUrlDiffRef =
                "#EXTM3U\n"
                        + "#EXTINF:-1 group-title=\"A\",新闻\n"
                        + "#EXTVLCOPT:http-referrer=https://one.example.invalid/\n"
                        + "https://example.invalid/n1\n"
                        + "#EXTINF:-1 group-title=\"A\",新闻\n"
                        + "#EXTVLCOPT:http-referrer=https://two.example.invalid/\n"
                        + "https://example.invalid/n1\n";
        LiveCatalog.Catalog refSplit =
                derive(
                        LiveCatalog.parse(
                                sameUrlDiffRef,
                                "https://example.invalid/ref.m3u",
                                Collections.emptyMap()),
                        false);
        LiveCatalog.Channel refRow0 = refSplit.groups.get(0).channels.get(0);
        LiveCatalog.Channel refRow1 = refSplit.groups.get(0).channels.get(1);
        Set<String> favRef0 = Collections.singleton(LiveSession.channelFavoriteKey(refRow0));
        check(
                LiveSession.isFavorite(favRef0, refRow0)
                        && !LiveSession.isFavorite(favRef0, refRow1),
                "L2 Round4 merge OFF same-URL different-Referer rows keep independent favorites");

        // Round 4 P1-4: Legacy bare-name favorite does NOT attach to both A/N1 and B/N2 (migrates
        // only when unique)
        Set<String> legacyNewsFav = Collections.singleton(LiveSession.channelFavoriteKey("新闻"));
        boolean attachedAN1 = LiveSession.isFavorite(legacyNewsFav, aN1);
        boolean attachedBN2 = LiveSession.isFavorite(legacyNewsFav, bN2);
        LiveCatalog.Catalog singleNewsCat =
                derive(
                        LiveCatalog.parse(
                                "#EXTM3U\n#EXTINF:-1 group-title=\"A\" tvg-id=\"N1\",新闻\nhttps://example.invalid/n1\n",
                                "https://example.invalid/s1.m3u",
                                Collections.emptyMap()),
                        true);
        boolean uniqueLegacyMigrates =
                LiveSession.isFavorite(legacyNewsFav, singleNewsCat.groups.get(0).channels.get(0));
        check(
                !(attachedAN1 && attachedBN2)
                        && !attachedAN1
                        && !attachedBN2
                        && uniqueLegacyMigrates,
                "L2 Round4 legacy bare-name favorite refuses ambiguous A/N1+B/N2 attachment and migrates when unique");

        // Round 4 P1-4: Different feeds reusing feed-local ID N1 do NOT share favorites
        LiveCatalog.Catalog feedTwoN1 =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        LiveCatalog.parse(
                                "#EXTM3U\n#EXTINF:-1 group-title=\"A\" tvg-id=\"N1\",新闻\nhttps://example.invalid/n2\n",
                                "https://example.invalid/s2.m3u",
                                Collections.emptyMap()),
                        "second",
                        "https://example.invalid/s2.m3u",
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        true);
        LiveCatalog.Channel origS1 = singleNewsCat.groups.get(0).channels.get(0);
        LiveCatalog.Channel otherS2 = feedTwoN1.groups.get(0).channels.get(0);
        check(
                !LiveSession.isFavorite(
                        Collections.singleton(LiveSession.channelFavoriteKey(origS1)), otherS2),
                "L2 Round4 different feeds reusing feed-local ID N1 keep isolated favorites");

        // Round 4 P0-3: Merged per-stream playerType & DASH/DRM isolation in BOTH forward AND
        // reverse row orders
        String ptForwardJson =
                "[{\"name\":\"News\",\"playerType\":1,\"url\":\"https://example.invalid/live\"},"
                        + "{\"name\":\"News\",\"url\":\"https://example.invalid/live\"}]";
        String ptReverseJson =
                "[{\"name\":\"News\",\"url\":\"https://example.invalid/live\"},"
                        + "{\"name\":\"News\",\"playerType\":1,\"url\":\"https://example.invalid/live\"}]";
        for (int dir = 0; dir < 2; dir++) {
            LiveCatalog.Catalog ptCat =
                    derive(
                            LiveCatalog.parse(
                                    dir == 0 ? ptForwardJson : ptReverseJson,
                                    "https://example.invalid/pt-mix.json",
                                    Collections.emptyMap()),
                            true);
            LiveCatalog.Channel ptCh = ptCat.groups.get(0).channels.get(0);
            LiveCatalog.Stream explicitLine = null;
            LiveCatalog.Stream defaultLine = null;
            for (LiveCatalog.Stream s : ptCh.streams) {
                if ("1".equals(s.channelOptions.get("playerType"))) explicitLine = s;
                else defaultLine = s;
            }
            Map<String, String> mMap = new HashMap<>();
            LiveLineMemory mMem =
                    new LiveLineMemory(
                            new LiveLineMemory.Store() {
                                @Override
                                public String read(String k) {
                                    return mMap.getOrDefault(k, "");
                                }

                                @Override
                                public void write(String k, String v) {
                                    mMap.put(k, v);
                                }
                            });
            LiveLineMemory.LastSuccessRecord defRec =
                    LiveLineMemory.buildRecord(
                            "src://test", "默认", ptCh, defaultLine, "", true, 1000L);
            mMem.rememberPreferredStream("src://test", "默认", defRec.channelKey, defRec.lineDigest);
            LiveCatalog.Stream restoredDef =
                    mMem.resolvePreferredStream(
                            "src://test",
                            "默认",
                            ptCh,
                            LiveQualityPolicy.selectableLines(ptCh.streams, "", u -> u),
                            "");
            check(
                    ptCh.streams.size() == 2
                            && explicitLine != null
                            && defaultLine != null
                            && "1"
                                    .equals(
                                            LiveQualityPolicy.effectiveStreamOption(
                                                    explicitLine, ptCh.options, "playerType"))
                            && LiveQualityPolicy.effectiveStreamOption(
                                            defaultLine, ptCh.options, "playerType")
                                    .isEmpty()
                            && restoredDef == defaultLine,
                    "L3 Round4 merged default playerType line does not inherit sibling playerType=1 ("
                            + (dir == 0 ? "forward" : "reverse")
                            + " order) and survives manual preference restore");
        }

        String drmForwardJson =
                "[{\"name\":\"News\",\"url\":\"https://example.invalid/first\","
                        + "\"inputstream.adaptive.manifest_type\":\"mpd\","
                        + "\"inputstream.adaptive.license_type\":\"com.widevine.alpha\","
                        + "\"inputstream.adaptive.license_key\":\"https://example.invalid/license\"},"
                        + "{\"name\":\"News\",\"url\":\"https://example.invalid/plain\"}]";
        String drmReverseJson =
                "[{\"name\":\"News\",\"url\":\"https://example.invalid/plain\"},"
                        + "{\"name\":\"News\",\"url\":\"https://example.invalid/first\","
                        + "\"inputstream.adaptive.manifest_type\":\"mpd\","
                        + "\"inputstream.adaptive.license_type\":\"com.widevine.alpha\","
                        + "\"inputstream.adaptive.license_key\":\"https://example.invalid/license\"}]";
        for (int dir = 0; dir < 2; dir++) {
            LiveCatalog.Catalog drmCat =
                    derive(
                            LiveCatalog.parse(
                                    dir == 0 ? drmForwardJson : drmReverseJson,
                                    "https://example.invalid/drm-mix.json",
                                    Collections.emptyMap()),
                            true);
            LiveCatalog.Channel drmCh = drmCat.groups.get(0).channels.get(0);
            LiveCatalog.Stream dashLine = null;
            LiveCatalog.Stream plainLine = null;
            for (LiveCatalog.Stream s : drmCh.streams) {
                if (s.url.endsWith("/first")) dashLine = s;
                else if (s.url.endsWith("/plain")) plainLine = s;
            }
            check(
                    drmCh.streams.size() == 2
                            && dashLine != null
                            && plainLine != null
                            && "application/dash+xml"
                                    .equals(
                                            LiveQualityPolicy.effectiveMime(
                                                    dashLine, drmCh.options))
                            && LiveQualityPolicy.effectiveDrm(dashLine, drmCh.options) != null
                            && LiveQualityPolicy.effectiveMime(plainLine, drmCh.options).isEmpty()
                            && LiveQualityPolicy.effectiveDrm(plainLine, drmCh.options) == null,
                    "L3 Round4 plain stream does not inherit sibling DASH MIME or DRM ("
                            + (dir == 0 ? "forward" : "reverse")
                            + " order)");
        }

        // Round 4 P0-1: Fast table-based sha256Hex and metricKey match JDK reference byte-for-byte
        String shaSample = "src:https://example.invalid/feed?a=1&b=2";
        byte[] refDigest =
                java.security.MessageDigest.getInstance("SHA-256")
                        .digest(shaSample.getBytes(StandardCharsets.UTF_8));
        StringBuilder refHex = new StringBuilder(64);
        for (byte b : refDigest) refHex.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
        String metricUrl = "https://example.invalid/live.m3u8?ch=5&token=secret99";
        byte[] refMetricDigest =
                java.security.MessageDigest.getInstance("SHA-256")
                        .digest(
                                "https://example.invalid/live.m3u8?ch=5"
                                        .getBytes(StandardCharsets.UTF_8));
        StringBuilder refMetricHex = new StringBuilder(24);
        for (int i = 0; i < 12; i++) {
            refMetricHex.append(String.format(Locale.ROOT, "%02x", refMetricDigest[i] & 0xFF));
        }
        check(
                refHex.toString().equals(LiveQualityPolicy.sha256Hex(shaSample))
                        && refMetricHex.toString().equals(LiveQualityPolicy.metricKey(metricUrl)),
                "L3 Round4 table-based sha256Hex and metricKey match byte-for-byte with String.format reference");

        // Round 4 P1-6: Redacted merge audit maps raw rows -> merged channels + ID conflicts with
        // zero secret leakage
        String auditM3u =
                "#EXTM3U\n"
                        + "#EXTINF:-1 group-title=\"备选线路\" tvg-id=\"b1\",CCTV-1（备选）\nhttps://secret-host.invalid/a?token=tok1\n"
                        + "#EXTINF:-1 group-title=\"备选线路\" tvg-id=\"b2\",CCTV-1（备选）\nhttps://secret-host.invalid/b?token=tok2\n"
                        + "#EXTINF:-1 group-title=\"央视频道\",CCTV-2\nhttps://secret-host.invalid/c1?token=tok3\n"
                        + "#EXTINF:-1 group-title=\"央视频道\",CCTV-2 高清\nhttps://secret-host.invalid/c2?token=tok4\n";
        LiveCatalog.Catalog auditRaw =
                LiveCatalog.parse(
                        auditM3u, "https://secret-host.invalid/list.m3u", Collections.emptyMap());
        LiveCatalog.Catalog auditMerged = derive(auditRaw, true);
        String auditReport =
                LiveQualityPolicy.formatRedactedMergeAudit(auditRaw, auditMerged, "", "src://test");
        check(
                auditReport.contains("rawRows=4")
                        && auditReport.contains("mergedChannels=3")
                        && auditReport.contains("status=ID_CONFLICT")
                        && auditReport.contains("status=MERGED")
                        && auditReport.contains("CCTV-1（备选）")
                        && !auditReport.contains("secret-host.invalid")
                        && !auditReport.contains("tok1")
                        && !auditReport.contains("http://")
                        && !auditReport.contains("https://"),
                "L3 Round4 formatRedactedMergeAudit reports ID_CONFLICT and MERGED row mappings with zero URL or token leakage");

        // Round 5 P1-4: Mixed quality suffixes inside semantic brackets merge safely & preserve
        // line labels
        String q1 = "CCTV-1（备选·1920×1080·隔行）";
        String q2 = "CCTV-1（备选·720×576·隔行）";
        String qMain = "CCTV-1（1920×1080·隔行）";
        String q4k = "CCTV-1（备选·4K）";
        String q5 = "CCTV-5（备选·1920×1080·隔行）";
        String q5p = "CCTV-5+（备选·1920×1080·隔行）";
        String qEu = "CCTV-4（欧洲·1920×1080·隔行）";
        String qAm = "CCTV-4（美洲·1920×1080·隔行）";
        String qYue = "CCTV-1（备选·粤语·1920×1080·隔行）";
        String qGuo = "CCTV-1（备选·国语·1920×1080·隔行）";
        String qShift = "CCTV-1（备选·时移·720×576·隔行）";
        check(
                LiveQualityPolicy.singleSourceMergeKey(q1)
                                .equals(LiveQualityPolicy.singleSourceMergeKey(q2))
                        && !LiveQualityPolicy.singleSourceMergeKey(q1)
                                .equals(LiveQualityPolicy.singleSourceMergeKey(qMain))
                        && !LiveQualityPolicy.singleSourceMergeKey(q1)
                                .equals(LiveQualityPolicy.singleSourceMergeKey(q4k))
                        && !LiveQualityPolicy.singleSourceMergeKey(q5)
                                .equals(LiveQualityPolicy.singleSourceMergeKey(q5p))
                        && !LiveQualityPolicy.singleSourceMergeKey(qEu)
                                .equals(LiveQualityPolicy.singleSourceMergeKey(qAm))
                        && !LiveQualityPolicy.singleSourceMergeKey(qYue)
                                .equals(LiveQualityPolicy.singleSourceMergeKey(qGuo))
                        && !LiveQualityPolicy.singleSourceMergeKey(qShift)
                                .equals(LiveQualityPolicy.singleSourceMergeKey(q1)),
                "L2 Round5 mixed-quality brackets normalize resolution/scan tokens while preserving backup, 4K, 5+, region, language, and timeshift boundaries");

        String mixedQualM3u =
                "#EXTM3U\n"
                        + "#EXTINF:-1 group-title=\"备选线路\" tvg-id=\"same\","
                        + q1
                        + "\nhttps://example.invalid/line1\n"
                        + "#EXTINF:-1 group-title=\"备选线路\" tvg-id=\"same\","
                        + q2
                        + "\nhttps://example.invalid/line2\n";
        LiveCatalog.Catalog mixedQualMerged =
                derive(
                        LiveCatalog.parse(
                                mixedQualM3u,
                                "https://example.invalid/q.m3u",
                                Collections.emptyMap()),
                        true);
        LiveCatalog.Channel mqCh = mixedQualMerged.groups.get(0).channels.get(0);
        String disp1 =
                LiveQualityPolicy.formatStreamDisplayLabel(
                        0, mqCh.streams.get(0), "", Collections.emptyMap());
        String disp2 =
                LiveQualityPolicy.formatStreamDisplayLabel(
                        1, mqCh.streams.get(1), "", Collections.emptyMap());
        String mixedQualConflictM3u =
                "#EXTM3U\n"
                        + "#EXTINF:-1 group-title=\"备选线路\" tvg-id=\"id1\","
                        + q1
                        + "\nhttps://example.invalid/line1\n"
                        + "#EXTINF:-1 group-title=\"备选线路\" tvg-id=\"id2\","
                        + q2
                        + "\nhttps://example.invalid/line2\n";
        LiveCatalog.Catalog mixedQualConflict =
                derive(
                        LiveCatalog.parse(
                                mixedQualConflictM3u,
                                "https://example.invalid/qc.m3u",
                                Collections.emptyMap()),
                        true);
        check(
                mixedQualMerged.channelCount() == 1
                        && mixedQualMerged.streamCount() == 2
                        && "CCTV-1（备选）".equals(mqCh.name)
                        && disp1.contains("1920×1080")
                        && disp1.contains("隔行")
                        && !disp1.contains("1080P")
                        && disp2.contains("720×576")
                        && disp2.contains("隔行")
                        && !disp2.contains("720P")
                        && mixedQualConflict.channelCount() == 2,
                "L2 Round5 mixed-quality backup rows merge into 1 channel/2 lines with accurate resolution+scan labels while conflicting IDs stay split");

        // Round 5 P1-4: Redacted merge audit explains same-display-base rows that stayed split
        // across merge keys
        String splitAuditM3u =
                "#EXTM3U\n"
                        + "#EXTINF:-1 group-title=\"央视\" tvg-id=\"main\",CCTV-1\nhttps://secret-host.invalid/m1?token=secA\n"
                        + "#EXTINF:-1 group-title=\"央视\" tvg-id=\"bak\","
                        + q1
                        + "\nhttps://secret-host.invalid/b1?token=secB\n"
                        + "#EXTINF:-1 group-title=\"央视\" tvg-id=\"bak\","
                        + q2
                        + "\nhttps://secret-host.invalid/b2?token=secC\n";
        LiveCatalog.Catalog splitAuditRaw =
                LiveCatalog.parse(
                        splitAuditM3u,
                        "https://secret-host.invalid/split.m3u",
                        Collections.emptyMap());
        LiveCatalog.Catalog splitAuditMerged = derive(splitAuditRaw, true);
        String splitAuditReport =
                LiveQualityPolicy.formatRedactedMergeAudit(
                        splitAuditRaw, splitAuditMerged, "", "src://test");
        check(
                splitAuditMerged.channelCount() == 2
                        && splitAuditReport.contains("splitDisplayBuckets=1")
                        && splitAuditReport.contains("SPLIT_DISPLAY[0]=央视")
                        && splitAuditReport.contains(
                                "reason=MAIN_VS_BACKUP_OR_QUALIFIER+ID_CONFLICT")
                        && !splitAuditReport.contains("secret-host.invalid")
                        && !splitAuditReport.contains("secA"),
                "L3 Round5 redacted merge audit explains why same-display-base main vs backup stayed separate without secret leaks");

        // Round 5 P1-5: Favorites continuity across same-ID split rows, duplicate deletion,
        // reorder, toggle, and prior candidate migration
        String sameIdSplitM3u =
                "#EXTM3U\n"
                        + "#EXTINF:-1 group-title=\"A\" tvg-id=\"N1\",新闻\nhttps://example.invalid/n1\n"
                        + "#EXTINF:-1 group-title=\"A\" tvg-id=\"N1\",新闻\nhttps://example.invalid/n2\n";
        LiveCatalog.Catalog sameIdSplit =
                derive(
                        LiveCatalog.parse(
                                sameIdSplitM3u,
                                "https://example.invalid/sid.m3u",
                                Collections.emptyMap()),
                        false);
        LiveCatalog.Channel sidRow0 = sameIdSplit.groups.get(0).channels.get(0);
        LiveCatalog.Channel sidRow1 = sameIdSplit.groups.get(0).channels.get(1);
        Set<String> favSidRow0 =
                LivePreferences.toggleFavoriteChannel(Collections.emptySet(), sidRow0);
        LiveCatalog.Catalog sameIdMerged =
                derive(
                        LiveCatalog.parse(
                                sameIdSplitM3u,
                                "https://example.invalid/sid.m3u",
                                Collections.emptyMap()),
                        true);
        LiveCatalog.Channel sidMergedCh = sameIdMerged.groups.get(0).channels.get(0);
        Set<String> unfavMerged = LivePreferences.toggleFavoriteChannel(favSidRow0, sidMergedCh);
        check(
                LiveSession.isFavorite(favSidRow0, sidRow0)
                        && !LiveSession.isFavorite(favSidRow0, sidRow1)
                        && LiveSession.isFavorite(favSidRow0, sidMergedCh)
                        && !LiveSession.isFavorite(unfavMerged, sidMergedCh)
                        && !LiveSession.isFavorite(unfavMerged, sidRow0),
                "L2 Round5 merge OFF same-ID split rows stay isolated in favorites and survive OFF->ON->unfavorite round-trip");

        // Deleting sibling row or reordering in merge OFF must keep row identity & favorite intact
        String twoIdlessM3u =
                "#EXTM3U\n"
                        + "#EXTINF:-1 group-title=\"A\" tvg-id=\"\",新闻\nhttps://example.invalid/n1\n"
                        + "#EXTINF:-1 group-title=\"A\" tvg-id=\"\",新闻\nhttps://example.invalid/n2\n";
        String oneIdlessM3u =
                "#EXTM3U\n"
                        + "#EXTINF:-1 group-title=\"A\" tvg-id=\"\",新闻\nhttps://example.invalid/n1\n";
        String reorderedIdlessM3u =
                "#EXTM3U\n"
                        + "#EXTINF:-1 group-title=\"A\" tvg-id=\"\",新闻\nhttps://example.invalid/n2\n"
                        + "#EXTINF:-1 group-title=\"A\" tvg-id=\"\",新闻\nhttps://example.invalid/n1\n";
        LiveCatalog.Catalog twoIdlessCat =
                derive(
                        LiveCatalog.parse(
                                twoIdlessM3u,
                                "https://example.invalid/dup.m3u",
                                Collections.emptyMap()),
                        false);
        LiveCatalog.Catalog oneIdlessCat =
                derive(
                        LiveCatalog.parse(
                                oneIdlessM3u,
                                "https://example.invalid/dup.m3u",
                                Collections.emptyMap()),
                        false);
        LiveCatalog.Catalog reorderedIdlessCat =
                derive(
                        LiveCatalog.parse(
                                reorderedIdlessM3u,
                                "https://example.invalid/dup.m3u",
                                Collections.emptyMap()),
                        false);
        Set<String> favFirstDup =
                LivePreferences.toggleFavoriteChannel(
                        Collections.emptySet(), twoIdlessCat.groups.get(0).channels.get(0));
        LiveCatalog.Channel survivedN1 = oneIdlessCat.groups.get(0).channels.get(0);
        LiveCatalog.Channel reorderedN2 = reorderedIdlessCat.groups.get(0).channels.get(0);
        LiveCatalog.Channel reorderedN1 = reorderedIdlessCat.groups.get(0).channels.get(1);
        Set<String> unfavSurvived = LivePreferences.toggleFavoriteChannel(favFirstDup, survivedN1);
        check(
                LiveSession.isFavorite(favFirstDup, survivedN1)
                        && !LiveSession.isFavorite(favFirstDup, reorderedN2)
                        && LiveSession.isFavorite(favFirstDup, reorderedN1)
                        && !LiveSession.isFavorite(unfavSurvived, survivedN1),
                "L2 Round5 fixed unmerged row favorite survives sibling deletion, reordering, and clean unfavorite");

        // Prior candidate (5b82d6c3) keys base|id:<sid> and base|g:<grp> restore when unique and
        // refuse when ambiguous
        String newsBase = LiveSession.channelFavoriteKey("新闻");
        LiveCatalog.Channel uniqueIdCh =
                derive(
                                LiveCatalog.parse(
                                        "#EXTM3U\n#EXTINF:-1 group-title=\"A\" tvg-id=\"N1\",新闻\nhttps://example.invalid/n1\n",
                                        "https://example.invalid/u1.m3u",
                                        Collections.emptyMap()),
                                true)
                        .groups
                        .get(0)
                        .channels
                        .get(0);
        LiveCatalog.Channel uniqueGrpCh =
                derive(
                                LiveCatalog.parse(
                                        "#EXTM3U\n#EXTINF:-1 group-title=\"A\" tvg-id=\"\",新闻\nhttps://example.invalid/n1\n",
                                        "https://example.invalid/u2.m3u",
                                        Collections.emptyMap()),
                                true)
                        .groups
                        .get(0)
                        .channels
                        .get(0);
        Set<String> priorIdSet = Collections.singleton(newsBase + "|id:n1");
        Set<String> priorGrpSet = Collections.singleton(newsBase + "|g:a");
        Set<String> unfavPriorId = LivePreferences.toggleFavoriteChannel(priorIdSet, uniqueIdCh);
        check(
                LiveSession.isFavorite(priorIdSet, uniqueIdCh)
                        && LiveSession.isFavorite(priorGrpSet, uniqueGrpCh)
                        && !LiveSession.isFavorite(priorIdSet, sidRow0)
                        && !LiveSession.isFavorite(priorIdSet, sidRow1)
                        && !LiveSession.isFavorite(
                                priorGrpSet, twoIdlessCat.groups.get(0).channels.get(0))
                        && unfavPriorId.isEmpty(),
                "L2 Round5 prior-candidate base|id and base|g favorites restore when unique, refuse when ambiguous, and unfavorite cleanly");

        // Round 6 P1: Mixed-quality backup rows (both CCTV and non-CCTV, with same ID or empty ID)
        // preserve favorites across OFF -> ON -> OFF, serialize/restart, 1-click unfavorite, and
        // repeated toggling.
        String[][] mixPairs = {
            {"CCTV-1（备选·1920×1080·隔行）", "CCTV-1（备选·720×576·隔行）"},
            {"翡翠台（备选·1920×1080·隔行）", "翡翠台（备选·720×576·隔行）"}
        };
        for (String[] pair : mixPairs) {
            for (String idVal : new String[] {"same", ""}) {
                String m3u =
                        "#EXTM3U\n"
                                + "#EXTINF:-1 group-title=\"A\" tvg-id=\""
                                + idVal
                                + "\","
                                + pair[0]
                                + "\nhttps://example.invalid/line1\n"
                                + "#EXTINF:-1 group-title=\"A\" tvg-id=\""
                                + idVal
                                + "\","
                                + pair[1]
                                + "\nhttps://example.invalid/line2\n";
                LiveCatalog.Catalog split =
                        derive(
                                LiveCatalog.parse(
                                        m3u,
                                        "https://example.invalid/mix.m3u",
                                        Collections.emptyMap()),
                                false);
                LiveCatalog.Catalog merged =
                        derive(
                                LiveCatalog.parse(
                                        m3u,
                                        "https://example.invalid/mix.m3u",
                                        Collections.emptyMap()),
                                true);
                LiveCatalog.Channel row1 = split.groups.get(0).channels.get(0);
                LiveCatalog.Channel row2 = split.groups.get(0).channels.get(1);
                LiveCatalog.Channel mergedCh = merged.groups.get(0).channels.get(0);

                // Favorite row 2 while merge OFF, persist through JSON restart, verify OFF -> ON ->
                // OFF
                Set<String> favs =
                        LivePreferences.toggleFavoriteChannel(Collections.emptySet(), row2);
                Set<String> persisted =
                        LivePreferences.readStringSet(LivePreferences.serializeStringSet(favs));
                int gOff1 = LiveSession.buildDisplayGroups(split, persisted, null, "", null).size();
                int gOn = LiveSession.buildDisplayGroups(merged, persisted, null, "", null).size();
                int gOff2 = LiveSession.buildDisplayGroups(split, persisted, null, "", null).size();
                Set<String> cleared = LivePreferences.toggleFavoriteChannel(persisted, mergedCh);
                // Re-favorite in merged mode, persist, check reverse continuity & 1-click
                // unfavorite from split row
                Set<String> reFav = LivePreferences.toggleFavoriteChannel(cleared, mergedCh);
                Set<String> rePersisted =
                        LivePreferences.readStringSet(LivePreferences.serializeStringSet(reFav));
                int gRevOff =
                        LiveSession.buildDisplayGroups(split, rePersisted, null, "", null).size();
                Set<String> clearedSplit = LivePreferences.toggleFavoriteChannel(rePersisted, row1);

                check(
                        LiveSession.isFavorite(persisted, row2)
                                && !LiveSession.isFavorite(persisted, row1)
                                && LiveSession.isFavorite(persisted, mergedCh)
                                && gOff1 == 2
                                && gOn == 2
                                && gOff2 == 2
                                && cleared.isEmpty()
                                && !LiveSession.isFavorite(cleared, row2)
                                && !LiveSession.isFavorite(cleared, mergedCh)
                                && LiveSession.isFavorite(rePersisted, row1)
                                && LiveSession.isFavorite(rePersisted, row2)
                                && gRevOff == 2
                                && clearedSplit.isEmpty()
                                && !LiveSession.isFavorite(clearedSplit, mergedCh),
                        "L2 Round6 mixed-quality favorite continuity + restart + 1-click unfavorite ("
                                + pair[0]
                                + ", id='"
                                + idVal
                                + "')");
            }
        }

        // Round 6 P1: Single multi-stream TXT row reordered (1#2 -> 2#1) keeps favorite in merge
        // OFF and ON,
        // while partial-overlap rows (1#2 vs 2#3), different-Referer rows, and different-source
        // same-ID rows stay isolated.
        String multiRow1 = "新闻,https://example.invalid/1#https://example.invalid/2\n";
        String multiRow1Reordered = "新闻,https://example.invalid/2#https://example.invalid/1\n";
        String multiRowPartialOverlap =
                "新闻,https://example.invalid/1#https://example.invalid/2\n"
                        + "新闻,https://example.invalid/2#https://example.invalid/3\n";
        LiveCatalog.Catalog mrOrig =
                derive(
                        LiveCatalog.parse(
                                multiRow1,
                                "https://example.invalid/multi.txt",
                                Collections.emptyMap()),
                        false);
        LiveCatalog.Catalog mrReordered =
                derive(
                        LiveCatalog.parse(
                                multiRow1Reordered,
                                "https://example.invalid/multi.txt",
                                Collections.emptyMap()),
                        false);
        LiveCatalog.Catalog mrReorderedMerged =
                derive(
                        LiveCatalog.parse(
                                multiRow1Reordered,
                                "https://example.invalid/multi.txt",
                                Collections.emptyMap()),
                        true);
        LiveCatalog.Catalog mrOverlap =
                derive(
                        LiveCatalog.parse(
                                multiRowPartialOverlap,
                                "https://example.invalid/multi.txt",
                                Collections.emptyMap()),
                        false);
        LiveCatalog.Channel mrChOrig = mrOrig.groups.get(0).channels.get(0);
        LiveCatalog.Channel mrChNext = mrReordered.groups.get(0).channels.get(0);
        LiveCatalog.Channel mrChMerged = mrReorderedMerged.groups.get(0).channels.get(0);
        LiveCatalog.Channel mrOverlapA = mrOverlap.groups.get(0).channels.get(0);
        LiveCatalog.Channel mrOverlapB = mrOverlap.groups.get(0).channels.get(1);
        Set<String> favMulti =
                LivePreferences.toggleFavoriteChannel(Collections.emptySet(), mrChOrig);
        Set<String> unfavMultiMerged = LivePreferences.toggleFavoriteChannel(favMulti, mrChMerged);

        // Two sources with identical channel name, group, ID, and streams must stay strictly
        // isolated
        LiveCatalog.Catalog srcOther =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        LiveCatalog.parse(
                                multiRow1Reordered,
                                "https://example.invalid/other-source.txt",
                                Collections.emptyMap()),
                        "other",
                        "https://example.invalid/other-source.txt",
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        false);
        LiveCatalog.Channel otherSrcCh = srcOther.groups.get(0).channels.get(0);

        check(
                mrChOrig.streams.size() == 2
                        && mrChNext.streams.size() == 2
                        && LiveSession.channelFavoriteKey(mrChOrig)
                                .equals(LiveSession.channelFavoriteKey(mrChNext))
                        && LiveSession.isFavorite(favMulti, mrChNext)
                        && LiveSession.isFavorite(favMulti, mrChMerged)
                        && LiveSession.isFavorite(favMulti, mrOverlapA)
                        && !LiveSession.isFavorite(favMulti, mrOverlapB)
                        && !LiveSession.isFavorite(favMulti, otherSrcCh)
                        && unfavMultiMerged.isEmpty(),
                "L2 Round6 reordered multi-stream row keeps favorite across OFF/ON while partial overlap and other sources stay isolated");

        // Historical single-first-stream key (from older candidates) migrates ONLY when uniquely
        // owned
        LiveCatalog.Catalog singleLine1Cat =
                derive(
                        LiveCatalog.parse(
                                "新闻,https://example.invalid/1\n",
                                "https://example.invalid/multi.txt",
                                Collections.emptyMap()),
                        false);
        String legacyFirstLineKey =
                LiveSession.channelFavoriteKey(singleLine1Cat.groups.get(0).channels.get(0));
        Set<String> legacyFirstFav = Collections.singleton(legacyFirstLineKey);
        LiveCatalog.Catalog sharedWithSingle =
                derive(
                        LiveCatalog.parse(
                                "新闻,https://example.invalid/1#https://example.invalid/2\n"
                                        + "新闻,https://example.invalid/1\n",
                                "https://example.invalid/multi.txt",
                                Collections.emptyMap()),
                        false);
        LiveCatalog.Channel sharedMultiRow = sharedWithSingle.groups.get(0).channels.get(0);
        LiveCatalog.Channel sharedSingleRow = sharedWithSingle.groups.get(0).channels.get(1);
        Set<String> unfavLegacyMulti =
                LivePreferences.toggleFavoriteChannel(legacyFirstFav, mrChNext);
        check(
                LiveSession.isFavorite(legacyFirstFav, mrChOrig)
                        && LiveSession.isFavorite(legacyFirstFav, mrChNext)
                        && LiveSession.isFavorite(legacyFirstFav, mrChMerged)
                        && unfavLegacyMulti.isEmpty()
                        && !LiveSession.isFavorite(legacyFirstFav, sharedMultiRow)
                        && LiveSession.isFavorite(legacyFirstFav, sharedSingleRow)
                        && !LiveSession.isFavorite(legacyFirstFav, mrOverlapB),
                "L2 Round6 legacy first-stream favorite key migrates uniquely on multi-stream rows without cross-matching shared streams");
    }

    private static void testL4OrderingScaleAndContracts() throws Exception {
        // Raw vs merged ordering separation and legacy restoration
        LiveCatalog.Catalog raw = new LiveCatalog.Catalog();
        LiveCatalog.Group g = new LiveCatalog.Group();
        g.name = "央视";
        g.channels.add(mkChannel("CCTV-1", "", "http://example.invalid/c1a.m3u8", "", ""));
        g.channels.add(mkChannel("CCTV-1 高清", "", "http://example.invalid/c1b.m3u8", "", ""));
        g.channels.add(mkChannel("CCTV-2", "", "http://example.invalid/c2.m3u8", "", ""));
        g.channels.add(mkChannel("CCTV-3", "", "http://example.invalid/c3.m3u8", "", ""));
        raw.groups.add(g);

        LiveCatalog.Catalog unmerged = derive(raw, false);
        LiveCatalog.Catalog merged = derive(raw, true);

        // User customized raw order: [cctv-3, cctv-2, cctv-1, cctv-1 高清]
        Map<String, List<String>> rawOrders = new LinkedHashMap<>();
        rawOrders.put("央视", Arrays.asList("cctv-3", "cctv-2", "cctv-1", "cctv-1 高清"));

        // Inheriting raw order into merged mode when no merged order saved yet
        Map<String, List<String>> inheritedMerged =
                LivePreferences.resolveEffectiveGroupOrders(
                        merged, rawOrders, Collections.emptyMap(), Collections.emptySet());
        LiveSession mergedSession =
                new LiveSession(
                        null,
                        merged,
                        Collections.emptySet(),
                        Collections.emptySet(),
                        inheritedMerged);
        check(
                mergedSession.channels.size() == 3
                        && "CCTV-3".equals(mergedSession.channels.get(0).name)
                        && "CCTV-2".equals(mergedSession.channels.get(1).name)
                        && "CCTV-1".equals(mergedSession.channels.get(2).name),
                "L4 legacy raw order maps cleanly onto merged group when merge is turned ON");

        // User reorders differently in merged mode: [cctv-2, cctv-1, cctv-3]
        Map<String, List<String>> mergedOrders = new LinkedHashMap<>();
        mergedOrders.put("央视", Arrays.asList("cctv-2", "cctv-1", "cctv-3"));
        Map<String, List<String>> effMerged =
                LivePreferences.resolveEffectiveGroupOrders(
                        merged, rawOrders, mergedOrders, Collections.emptySet());
        LiveSession reorderedMerged =
                new LiveSession(
                        null, merged, Collections.emptySet(), Collections.emptySet(), effMerged);
        // Turning merge OFF restores exact rawOrders without corruption
        Map<String, List<String>> effRaw =
                LivePreferences.resolveEffectiveGroupOrders(
                        unmerged, rawOrders, mergedOrders, Collections.emptySet());
        LiveSession restoredRaw =
                new LiveSession(
                        null, unmerged, Collections.emptySet(), Collections.emptySet(), effRaw);
        check(
                "CCTV-2".equals(reorderedMerged.channels.get(0).name)
                        && restoredRaw.channels.size() == 4
                        && "CCTV-3".equals(restoredRaw.channels.get(0).name)
                        && "CCTV-1 高清".equals(restoredRaw.channels.get(3).name),
                "L4 merged-mode custom ordering stays isolated and turning merge OFF restores original raw order");

        // Bidirectional raw-key -> merged-channel lookup + numeric tune consistency
        LiveCatalog.Channel resolvedFromRaw =
                reorderedMerged.resolveByAnyOrderKey("央视", "cctv-1 高清");
        reorderedMerged.digit(2);
        check(
                resolvedFromRaw == reorderedMerged.channels.get(1)
                        && reorderedMerged.selectedNumber() == 1,
                "L4 bidirectional raw-key lookup and numeric tuning align on the same LiveSession");

        // Config snapshot stale-result protection
        LiveController.CatalogConfigSnapshot s1 =
                new LiveController.CatalogConfigSnapshot("src1", "rev1", 1, true, "", true, "");
        LiveController.CatalogConfigSnapshot s2 =
                new LiveController.CatalogConfigSnapshot("src1", "rev1", 1, false, "", true, "");
        LiveController.CatalogConfigSnapshot s3 =
                new LiveController.CatalogConfigSnapshot("src1", "rev2", 1, true, "", true, "");
        check(
                !s1.equals(s2)
                        && !s1.equals(s3)
                        && !s1.cacheKey().equals(s2.cacheKey())
                        && s1.rawKey().equals(s2.rawKey())
                        && !s1.rawKey().equals(s3.rawKey()),
                "L4 CatalogConfigSnapshot distinguishes merge mode & revision while sharing rawKey across merge toggle");

        // 12,000-row directory scaling benchmark (must be linear, accurate, and immutable)
        LiveCatalog.Catalog big = new LiveCatalog.Catalog();
        for (int gi = 0; gi < 20; gi++) {
            LiveCatalog.Group grp = new LiveCatalog.Group();
            grp.name = "分组" + gi;
            for (int ci = 0; ci < 150; ci++) {
                String chName = "频道_" + gi + "_" + ci;
                for (int r = 0; r < 4; r++) {
                    grp.channels.add(
                            mkChannel(
                                    r == 0 ? chName : (chName + (r == 1 ? " HD" : " 高清")),
                                    "",
                                    "http://example.invalid/"
                                            + gi
                                            + "/"
                                            + ci
                                            + "/"
                                            + (r % 3)
                                            + ".m3u8",
                                    "",
                                    ""));
                }
            }
            big.groups.add(grp);
        }
        check(big.channelCount() == 12_000, "L4 constructed 12,000-row synthetic live catalog");
        long tStart = System.nanoTime();
        LiveCatalog.Catalog bigMerged = derive(big, true);
        long elapsedMs = (System.nanoTime() - tStart) / 1_000_000L;
        check(
                bigMerged.channelCount() == 3_000
                        && bigMerged.streamCount() == 9_000
                        && big.channelCount() == 12_000
                        && elapsedMs < 3000L,
                "L4 12,000-row catalog derives 3,000 merged channels / 9,000 deduped lines without mutating raw ("
                        + elapsedMs
                        + " ms)");

        // Worst-case 4,000 identical name + identical ID rows: assignGroupChannelKeys must stay
        // linear (Item 8)
        List<LiveCatalog.Channel> dupGroup = new ArrayList<>(4000);
        for (int i = 0; i < 4000; i++) {
            LiveCatalog.Channel dch = new LiveCatalog.Channel();
            dch.name = "dup";
            dch.id = "same";
            dupGroup.add(dch);
        }
        // Warm up JIT once before measuring 4,000-row pathological group
        LiveQualityPolicy.assignGroupChannelKeys(dupGroup.subList(0, 200));
        long keyStart = System.nanoTime();
        List<String> dupKeys = LiveQualityPolicy.assignGroupChannelKeys(dupGroup);
        long keyElapsedMs = (System.nanoTime() - keyStart) / 1_000_000L;
        check(
                dupKeys.size() == 4000
                        && "dup|same".equals(dupKeys.get(0))
                        && "dup|same#2".equals(dupKeys.get(1))
                        && "dup|same#4000".equals(dupKeys.get(3999))
                        && keyElapsedMs < 50L,
                "L4 assignGroupChannelKeys handles 4,000 same-name same-ID rows linearly ("
                        + keyElapsedMs
                        + " ms)");

        // Versioned CatalogCache stale-request protection (Item 11)
        LiveController.CatalogCache cache = new LiveController.CatalogCache(60_000L);
        LiveController.CatalogCache.LoadToken slowTok = cache.beginLoad("src-a");
        LiveController.CatalogCache.LoadToken freshTok = cache.beginLoad("src-a");
        LiveCatalog.Catalog oldRaw = new LiveCatalog.Catalog();
        LiveCatalog.Catalog newRaw = new LiveCatalog.Catalog();
        LiveCatalog.Catalog oldDerived = new LiveCatalog.Catalog();
        LiveCatalog.Catalog newDerived = new LiveCatalog.Catalog();
        boolean committedFreshRaw = cache.commitRaw(freshTok, "raw-a", newRaw, 1000L);
        boolean committedFreshDerived =
                cache.commitDerived(freshTok, "der-a-off", newDerived, null, 1000L);
        boolean committedStaleRaw = cache.commitRaw(slowTok, "raw-a", oldRaw, 1005L);
        boolean committedStaleDerived =
                cache.commitDerived(slowTok, "der-a-on", oldDerived, null, 1005L);
        check(
                committedFreshRaw
                        && committedFreshDerived
                        && !committedStaleRaw
                        && !committedStaleDerived
                        && cache.peekRaw("raw-a", 1010L) == newRaw
                        && cache.peekDerived("der-a-off", 1010L) == newDerived
                        && cache.peekDerived("der-a-on", 1010L) == null,
                "L4 versioned CatalogCache rejects late stale raw/derived writes and never evicts newer mode snapshot");
        cache.clear();
        check(
                !cache.commitRaw(freshTok, "raw-a", newRaw, 1020L)
                        && !cache.commitDerived(freshTok, "der-a-off", newDerived, null, 1020L)
                        && cache.peekDerived("der-a-off", 1020L) == null,
                "L4 CatalogCache.clear bumps epoch so pre-clear in-flight requests cannot resurrect stale entries");

        // Dual settings entries, TvSettingsRegistry tags, and invariant 46-key Prefs.KEYS contract
        String liveScreenSrc = readTvSrc("TvV17LiveScreen.java");
        String settingsSrc = readTvSrc("SettingsScreen.java");
        String registrySrc = readTvSrc("TvSettingsRegistry.java");
        check(
                Prefs.KEYS.length == 46
                        && liveScreenSrc.contains("同名频道合并多线路")
                        && liveScreenSrc.contains("跨源同名频道智能聚合")
                        && liveScreenSrc.contains("点击直播自动播放上次频道")
                        && settingsSrc.contains("live_merge_same_name")
                        && settingsSrc.contains("live_auto_play_last")
                        && registrySrc.contains("setting-live_merge_same_name")
                        && registrySrc.contains("setting-live_auto_play_last")
                        && TvSettingsRegistry.CAT_SOURCES.equals(
                                TvSettingsRegistry.categoryIdForRowTag(
                                        "setting-live_merge_same_name"))
                        && TvSettingsRegistry.CAT_SOURCES.equals(
                                TvSettingsRegistry.categoryIdForRowTag(
                                        "setting-live_auto_play_last")),
                "L4 unified settings entries wired in Live Settings, System Settings, and TvSettingsRegistry with Prefs.KEYS invariant at 46");
    }
}
