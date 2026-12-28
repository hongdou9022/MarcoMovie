package com.pilipala.marcomovie;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Adversarial & regression suite for Android Mobile initial-letter / pinyin search suggestions:
 * - Prebuilt inverted bucket index, polyphonic overrides, curated alias resolution, latency budget
 * - Exact-over-prefix/hot ranking and archaic-reading rejection
 * - Multi-backend online suggestion parsers (iQIYI, Youku Soku, 360影视), SEO filtering,
 *   title recovery, sequel promotion, cascade budget guard, and merge deduplication
 * - Safe auto-prediction protecting literal English/numeric searches while resolving pure initials
 * - Strict private-mode isolation (zero online network/cache access, read-only offline dictionary)
 * - MobileSearchPage / MobileHomePage IME apostrophe normalization, layout columns, and wiring
 */
public final class MobilePinyinSuggestChecks {
    private static int checks;

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError("FAIL: " + label);
        checks++;
        System.out.println("PASS " + label);
    }

    public static void main(String[] args) throws Exception {
        Path root = Paths.get(args.length > 0 ? args[0] : ".").toAbsolutePath().normalize();
        Path assets = root.resolve("android-mobile/src/main/assets/search");
        Path srcDir = root.resolve("android-mobile/src/main/java/com/pilipala/marcomovie");

        long loadStartNs = System.nanoTime();
        PhoneticSearchIndex master =
                new PhoneticSearchIndex(
                        Files.newInputStream(assets.resolve("pinyin-characters.tsv")),
                        Files.newInputStream(assets.resolve("pinyin-phrases.dict.yaml")),
                        Files.newInputStream(assets.resolve("title-phrases.txt")));
        long loadMs = (System.nanoTime() - loadStartNs) / 1_000_000L;

        int dictCount = master.dictionaryTitleCount();
        int aliasCount = master.dictionaryAliasCount();
        System.out.println(
                "INFO mobile dictionaryTitles="
                        + dictCount
                        + " aliases="
                        + aliasCount
                        + " loadMs="
                        + loadMs);
        check(
                dictCount >= 1000,
                "mobile offline title catalog has >= 1000 curated titles (" + dictCount + ")");
        check(
                aliasCount >= 60,
                "mobile offline title catalog includes >= 60 common aliases (" + aliasCount + ")");

        // 1. Cold-start offline initials & full-pinyin accuracy
        PhoneticSearchIndex cold = master.newSession(true);
        String[][] exactFirstCases = {
            {"ttnkh", "泰坦尼克号"},
            {"TTNKH", "泰坦尼克号"},
            {"xskdjs", "肖申克的救赎"},
            {"lldq", "流浪地球"},
            {"ll dq", "流浪地球"},
            {"LL  DQ", "流浪地球"},
            {"zhz", "甄嬛传"},
            {"zl2", "战狼2"},
            {"bwbj", "霸王别姬"},
            {"dmkj", "盗梦空间"},
            {"xjcy", "星际穿越"},
            {"qyqx", "千与千寻"},
            {"agzz", "阿甘正传"},
            {"rzdf", "让子弹飞"},
            {"gh", "光环"},
            {"hgf", "黑寡妇"},
            {"ghz", "古惑仔"},
            {"guanghuan", "光环"},
            {"heiguafu", "黑寡妇"},
            {"wbsys", "我不是药神"},
        };
        for (String[] pair : exactFirstCases) {
            List<String> res = cold.suggestTitles(pair[0], 8, true);
            check(
                    !res.isEmpty() && pair[1].equals(res.get(0)),
                    "cold offline exact first: '"
                            + pair[0]
                            + "' -> "
                            + pair[1]
                            + " (got "
                            + res
                            + ")");
        }

        // Archaic low-weight single-char readings (戏=hu, 红=gong, 轧=ga) must never pollute 'gh'
        List<String> ghSugs = cold.suggestTitles("gh", 8, true);
        check(
                !ghSugs.contains("轧戏") && !ghSugs.contains("红海行动") && ghSugs.contains("古惑仔"),
                "cold offline 'gh' rejects archaic false positives while keeping 光环/古惑仔 (got "
                        + ghSugs
                        + ")");

        // Prefix & alias resolution without duplicates
        List<String> ttn = cold.suggestTitles("ttn", 8, true);
        check(
                !ttn.isEmpty() && "泰坦尼克号".equals(ttn.get(0)),
                "cold offline prefix: 'ttn' ranks 泰坦尼克号 #1 (got " + ttn + ")");
        check(
                "肖申克的救赎".equals(cold.suggestTitles("cj1995", 8, true).get(0))
                        && "泰坦尼克号".equals(cold.suggestTitles("tdnh", 8, true).get(0))
                        && cold.suggestTitles("xpq", 8, true).contains("流浪地球")
                        && "复仇者联盟4：终局之战".equals(cold.suggestTitles("fl4", 8, true).get(0))
                        && "甄嬛传".equals(cold.suggestTitles("hgzhz", 8, true).get(0)),
                "curated aliases resolve to canonical titles");
        check(
                Collections.frequency(cold.suggestTitles("zhz", 8, true), "甄嬛传") == 1,
                "canonical title deduplicated when alias also matches");
        check(
                cold.suggestTitles("qingyn", 8, true).contains("庆余年")
                        && "流浪地球".equals(cold.suggestTitles("lldiqiu", 8, true).get(0))
                        && cold.suggestTitles("nezha", 8, true).get(0).contains("哪吒"),
                "mixed pinyin+initials and polyphonic full-pinyin resolve accurately");

        // 2. Exact initials strictly beat hot + preferred + history prefixes
        PhoneticSearchIndex hotSession = master.newSession(true);
        hotSession.learnHotTitles(
                Arrays.asList("流浪地球：飞跃特别篇", "泰坦尼克号：重映版", "肖申克的救赎幕后纪录片", "星际迷航：全新热剧测试"));
        hotSession.prefer("流浪地球：飞跃特别篇");
        hotSession.prefer("泰坦尼克号：重映版");
        List<String> lldqHot =
                hotSession.suggestTitles("lldq", 8, true, Arrays.asList("流浪地球：飞跃特别篇"));
        check(
                !lldqHot.isEmpty()
                        && "流浪地球".equals(lldqHot.get(0))
                        && lldqHot.contains("流浪地球：飞跃特别篇"),
                "exact 'lldq' strictly outranks hot+preferred+history prefix (got "
                        + lldqHot
                        + ")");
        check(
                "星际迷航：全新热剧测试".equals(hotSession.suggestTitles("xjmhqxrjcs", 8, true).get(0)),
                "learnHotTitles immediately indexes brand-new trending title");
        hotSession.learnHotTitles(Collections.<String>emptyList());
        check(
                "泰坦尼克号".equals(hotSession.suggestTitles("ttnkh", 8, true).get(0))
                        && "星际迷航：全新热剧测试"
                                .equals(hotSession.suggestTitles("xjmhqxrjcs", 8, true).get(0)),
                "empty hot refresh preserves offline catalog and existing hot titles");

        // 3. Prebuilt inverted index candidate narrowing & sub-5ms latency
        cold.suggestTitles("ttnkh", 8, true);
        int ttnkhScored = cold.lastScoredCandidateCount();
        cold.suggestTitles("lldq", 8, true);
        int lldqScored = cold.lastScoredCandidateCount();
        check(
                ttnkhScored < 50 && lldqScored < 50,
                "inverted bucket index narrows scored candidates (ttnkh="
                        + ttnkhScored
                        + ", lldq="
                        + lldqScored
                        + ")");
        String[] bench = {"ttnkh", "ttn", "xskdjs", "lldq", "zhz", "zl2", "qingyn", "dmkj"};
        for (int w = 0; w < 20; w++) {
            for (String q : bench) cold.suggestTitles(q, 8, true);
        }
        long t0 = System.nanoTime();
        for (int r = 0; r < 150; r++) {
            for (String q : bench) cold.suggestTitles(q, 8, true);
        }
        double avgUs = (System.nanoTime() - t0) / 1000.0 / (150 * bench.length);
        check(
                avgUs < 5000.0,
                "average indexed query latency < 5ms (actual "
                        + String.format(Locale.US, "%.1f", avgUs)
                        + "us)");

        // 4. Online suggest parsers (iQIYI, Youku Soku, 360影视), SEO filtering & title recovery
        String iqiyiJson =
                "{\"data\":["
                        + "{\"name\":\"三叉戟免费观看全集\",\"aid\":0},"
                        + "{\"name\":\"三叉戟电视剧\",\"aid\":12345},"
                        + "{\"name\":\"三叉戟2\",\"aid\":12346},"
                        + "{\"name\":\"SCJ创作者\",\"aid\":0,\"presentation_element\":{\"tags\":[{\"name\":\"创作者\"}]}},"
                        + "{\"name\":\"影\",\"aid\":998},"
                        + "{\"name\":\"x\",\"aid\":0}"
                        + "]}";
        MobileOnlineSuggest.Result iqiyi =
                MobileOnlineSuggest.parseIqiyiSuggestDetailed(iqiyiJson, "scj", cold, 8);
        check(
                iqiyi.titles.contains("三叉戟")
                        && iqiyi.titles.contains("三叉戟2")
                        && iqiyi.titles.contains("影")
                        && !iqiyi.titles.contains("SCJ创作者")
                        && !iqiyi.titles.contains("x")
                        && !iqiyi.titles.contains("三叉戟免费观看全集")
                        && iqiyi.isCatalog("三叉戟"),
                "iQIYI parser recovers clean title, keeps single-CJK '影', drops spam & creator accounts: "
                        + iqiyi.titles);

        String youkuJson =
                "{\"r\":["
                        + "{\"w\":\"庆余年完整版\",\"k\":1},"
                        + "{\"w\":\"庆余年第二季\",\"k\":1},"
                        + "{\"w\":\"庆余年在线观看\",\"k\":0}"
                        + "]}";
        MobileOnlineSuggest.Result youku =
                MobileOnlineSuggest.parseYoukuSuggestDetailed(youkuJson, "qyn", cold, 8);
        check(
                youku.titles.size() == 2
                        && "庆余年".equals(youku.titles.get(0))
                        && "庆余年第二季".equals(youku.titles.get(1))
                        && youku.isCatalog("庆余年"),
                "Youku Soku parser strips recoverable suffixes, drops SEO noise, keeps catalog flags: "
                        + youku.titles);

        String so360Json =
                "{\"data\":{\"longData\":{\"rows\":[{\"titleTxt\":\"黑寡妇\"}]},\"suglist\":[{\"word\":\"黑寡妇高清版\",\"en_id\":\"e1\"},\"黑寡妇夸克网盘\",\"黑寡妇2\"]}}";
        MobileOnlineSuggest.Result so360 =
                MobileOnlineSuggest.parse360KanSuggestDetailed(so360Json, "hgf", cold, 8);
        check(
                so360.titles.contains("黑寡妇")
                        && so360.titles.contains("黑寡妇2")
                        && !so360.titles.contains("黑寡妇夸克网盘")
                        && Collections.frequency(so360.titles, "黑寡妇") == 1,
                "360影视 parser parses rows+suglist, deduplicates recovered titles, drops netdisk spam: "
                        + so360.titles);

        // Cascade fallback budget guard
        check(
                MobileOnlineSuggest.shouldQueryNextSuggestBackend(0, 500L, false)
                        && MobileOnlineSuggest.shouldQueryNextSuggestBackend(3, 1900L, false)
                        && !MobileOnlineSuggest.shouldQueryNextSuggestBackend(4, 500L, false)
                        && !MobileOnlineSuggest.shouldQueryNextSuggestBackend(
                                1, MobileOnlineSuggest.MAX_FALLBACK_BUDGET_MS, false)
                        && !MobileOnlineSuggest.shouldQueryNextSuggestBackend(0, 100L, true),
                "online suggest cascade respects count cap, latency budget, and thread interruption");

        // Sequel promotion in mergeDetailedSuggestions
        List<String> mergedQyn =
                MobileOnlineSuggest.mergeDetailedSuggestions(
                        youku, cold.suggestTitles("qyn", 8, true), "qyn", cold, 8);
        check(
                mergedQyn.size() >= 2
                        && "庆余年".equals(mergedQyn.get(0))
                        && "庆余年第二季".equals(mergedQyn.get(1)),
                "mergeDetailedSuggestions promotes active catalog sequels directly behind exact hit: "
                        + mergedQyn);

        // 5. Auto-prediction safety (protects literal English/numeric, resolves pure Chinese
        // initials)
        check(
                "三叉戟"
                                .equals(
                                        MobileOnlineSuggest.selectAutoPrediction(
                                                iqiyi.titles, "scj", cold, false, true))
                        && "流浪地球"
                                .equals(
                                        MobileOnlineSuggest.selectAutoPrediction(
                                                cold.suggestTitles("lldq", 8, true),
                                                "lldq",
                                                cold,
                                                false,
                                                false))
                        && "战狼2"
                                .equals(
                                        MobileOnlineSuggest.selectAutoPrediction(
                                                cold.suggestTitles("zl2", 8, true),
                                                "zl2",
                                                cold,
                                                true,
                                                false))
                        && "复仇者联盟4"
                                .equals(
                                        MobileOnlineSuggest.selectAutoPrediction(
                                                Collections.singletonList("复仇者联盟4"),
                                                "fl4",
                                                cold,
                                                true,
                                                true)),
                "selectAutoPrediction resolves strong Chinese initials & sequel initials");
        check(
                ""
                                .equals(
                                        MobileOnlineSuggest.selectAutoPrediction(
                                                Collections.singletonList("JOJO的奇妙冒险"),
                                                "jojo",
                                                cold,
                                                false,
                                                true))
                        && ""
                                .equals(
                                        MobileOnlineSuggest.selectAutoPrediction(
                                                Collections.singletonList("NBA总决赛"),
                                                "nba",
                                                cold,
                                                false,
                                                true))
                        && ""
                                .equals(
                                        MobileOnlineSuggest.selectAutoPrediction(
                                                Collections.singletonList("F1狂飙飞车"),
                                                "f1",
                                                cold,
                                                true,
                                                true))
                        && ""
                                .equals(
                                        MobileOnlineSuggest.selectAutoPrediction(
                                                Collections.singletonList("Batman Begins"),
                                                "batman",
                                                cold,
                                                false,
                                                true)),
                "selectAutoPrediction protects literal English/alphanumeric queries (JOJO/NBA/F1/Batman)");

        // 6. Strict private-mode isolation
        MobileOnlineSuggest.clearCache();
        check(
                MobileOnlineSuggest.fetchDetailed("qyn", true, cold, 8).isEmpty()
                        && MobileOnlineSuggest.peekCachedDetailed("qyn", true).isEmpty(),
                "MobileOnlineSuggest enforces zero network/cache activity in private mode");
        PhoneticSearchIndex priv = master.newSession(false);
        priv.learn("隐私禁学片测试");
        priv.learnHotTitles(Collections.singletonList("隐私禁学热剧"));
        check(
                "泰坦尼克号".equals(priv.suggestTitles("ttnkh", 8, true).get(0))
                        && !priv.suggestTitles("ysjxpc", 8, true).contains("隐私禁学片测试")
                        && !priv.suggestTitles("ysjxrj", 8, true).contains("隐私禁学热剧")
                        && !priv.suggestTitles("xjmhqxrjcs", 8, true).contains("星际迷航：全新热剧测试"),
                "private PhoneticSearchIndex keeps offline curated suggestions while blocking learning & public hot titles");

        // 7. MobileSearchPage pure-JVM helpers (IME apostrophe normalization, explicit submit,
        // layout)
        check(
                "qyn".equals(MobileSearchPage.sanitizeSuggestInput("q'y'n"))
                        && "ll dq".equals(MobileSearchPage.sanitizeSuggestInput(" ll   dq "))
                        && "lldq".equals(MobileSearchPage.sanitizeSuggestInput("l’l’d’q")),
                "sanitizeSuggestInput strips IME composing apostrophes and normalizes whitespace");
        check(
                MobileSearchPage.shouldResolveInitialsOnSubmit("lldq", false)
                        && MobileSearchPage.shouldResolveInitialsOnSubmit("q'y'n", false)
                        && MobileSearchPage.shouldResolveInitialsOnSubmit("zl2", false)
                        && !MobileSearchPage.shouldResolveInitialsOnSubmit("lldq", true)
                        && !MobileSearchPage.shouldResolveInitialsOnSubmit("庆余年", false)
                        && !MobileSearchPage.shouldResolveInitialsOnSubmit("2012", false)
                        && !MobileSearchPage.shouldResolveInitialsOnSubmit("a", false),
                "shouldResolveInitialsOnSubmit gates initials resolution and honors literalOnly bypass");
        check(
                "庆余年"
                                .equals(
                                        MobileSearchPage.resolveExplicitSubmitSync(
                                                "q'y'n",
                                                false,
                                                false,
                                                cold,
                                                Collections.<String>emptyList()))
                        && "lldq"
                                .equals(
                                        MobileSearchPage.resolveExplicitSubmitSync(
                                                "lldq",
                                                true,
                                                false,
                                                cold,
                                                Collections.<String>emptyList()))
                        && "战狼2"
                                .equals(
                                        MobileSearchPage.resolveExplicitSubmitSync(
                                                "zl2",
                                                false,
                                                true,
                                                priv,
                                                Collections.<String>emptyList())),
                "resolveExplicitSubmitSync resolves IME initials & offline private initials while honoring literalOnly");
        check(
                MobileSearchPage.suggestGridColumns(390f) == 1
                        && MobileSearchPage.suggestGridColumns(559f) == 1
                        && MobileSearchPage.suggestGridColumns(560f) == 2
                        && MobileSearchPage.suggestGridColumns(900f) == 2,
                "suggestGridColumns adapts 1-col on phones and 2-col on tablets");

        // 8. Static wiring & API 23 safety checks on MobileSearchPage & MobileHomePage
        String searchPageSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("MobileSearchPage.java")),
                        StandardCharsets.UTF_8);
        String homePageSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("MobileHomePage.java")),
                        StandardCharsets.UTF_8);
        check(
                searchPageSrc.contains("search-suggest-panel")
                        && searchPageSrc.contains("search-suggest-item:")
                        && searchPageSrc.contains("search-suggest-direct:")
                        && searchPageSrc.contains("HotTitleCatalog.ensureLoadedAsync(")
                        && searchPageSrc.contains("MobileOnlineSuggest.fetchDetailed(")
                        && searchPageSrc.contains("MobileOnlineSuggest.clearCache()")
                        && !searchPageSrc.contains("java.util.function."),
                "MobileSearchPage wires live suggest panel, hot catalog warmup, online suggest, privacy clear, and API 23 safe callbacks");
        check(
                homePageSrc.contains("pan-search-suggest-strip")
                        && homePageSrc.contains("pan-search-suggest-item:")
                        && homePageSrc.contains("MobileOnlineSuggest")
                        && homePageSrc.contains(".fetchDetailed(")
                        && homePageSrc.contains("!a.privateMode && a.prefs != null")
                        && !homePageSrc.contains("java.util.function."),
                "MobileHomePage wires pan-search live suggestions, private history guard, and API 23 safe callbacks");

        System.out.println("ALL PASS (" + checks + " Mobile pinyin/initials suggest checks)");
    }
}
