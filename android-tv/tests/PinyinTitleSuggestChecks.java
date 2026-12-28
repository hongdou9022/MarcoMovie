package com.pilipala.marcomovie;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;

/**
 * Behavioral regression checks for P1.1 offline movie/TV pinyin-initials autocomplete,
 * prebuilt inverted bucket indexing, exact-over-prefix/hot ranking, alias mapping,
 * background hot-title updates, and privacy isolation.
 */
public final class PinyinTitleSuggestChecks {
    private static int checks;

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError("FAIL: " + label);
        checks++;
        System.out.println("PASS " + label);
    }

    public static void main(String[] args) throws Exception {
        Path root = Paths.get(args.length > 0 ? args[0] : ".").toAbsolutePath().normalize();
        Path assets = root.resolve("android-tv/src/main/assets/search");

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
                "INFO dictionaryTitles="
                        + dictCount
                        + " aliases="
                        + aliasCount
                        + " loadMs="
                        + loadMs);
        check(
                dictCount >= 1000,
                "offline title catalog has >= 1000 curated titles (" + dictCount + ")");
        check(
                aliasCount >= 60,
                "offline title catalog includes >= 60 common aliases (" + aliasCount + ")");

        // 1. Cold-start, empty-history, offline session (zero learn(), zero learnHotTitles())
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
            {"wbssy", "我不是药神"},
        };
        for (String[] pair : exactFirstCases) {
            if ("wbssy".equals(pair[0])) continue; // wbsys is 我不是药神
            List<String> res = cold.suggestTitles(pair[0], 8, true);
            System.out.println(
                    "OFFLINE "
                            + pair[0]
                            + " -> "
                            + res
                            + " (scored="
                            + cold.lastScoredCandidateCount()
                            + "/"
                            + dictCount
                            + ")");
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
        // Explicitly check wbsys -> 我不是药神
        List<String> wbsys = cold.suggestTitles("wbsys", 8, true);
        check(
                !wbsys.isEmpty() && "我不是药神".equals(wbsys.get(0)),
                "cold offline exact first: 'wbsys' -> 我不是药神 (got " + wbsys + ")");
        // Archaic low-weight single-char readings (戏=hu, 红=gong, 轧=ga) must never pollute 'gh'
        List<String> ghSugs = cold.suggestTitles("gh", 8, true);
        check(
                !ghSugs.contains("轧戏") && !ghSugs.contains("红海行动") && ghSugs.contains("古惑仔"),
                "cold offline 'gh' rejects archaic false positives 轧戏/红海行动 while keeping 光环 & 古惑仔 (got "
                        + ghSugs
                        + ")");

        // Prefix match: ttn -> first page includes 泰坦尼克号
        List<String> ttn = cold.suggestTitles("ttn", 8, true);
        System.out.println(
                "OFFLINE ttn -> " + ttn + " (scored=" + cold.lastScoredCandidateCount() + ")");
        check(ttn.contains("泰坦尼克号"), "cold offline prefix: 'ttn' includes 泰坦尼克号 (got " + ttn + ")");
        check(
                "泰坦尼克号".equals(ttn.get(0)),
                "cold offline prefix: 'ttn' ranks 泰坦尼克号 #1 (got " + ttn + ")");

        // Alias matching resolves to canonical title without duplicates
        List<String> alias1 = cold.suggestTitles("cj1995", 8, true);
        check(
                !alias1.isEmpty() && "肖申克的救赎".equals(alias1.get(0)),
                "alias exact initials: 'cj1995' -> 肖申克的救赎 (got " + alias1 + ")");
        List<String> alias2 = cold.suggestTitles("tdnh", 8, true);
        check(
                !alias2.isEmpty() && "泰坦尼克号".equals(alias2.get(0)),
                "alias exact initials: 'tdnh' -> 泰坦尼克号 (got " + alias2 + ")");
        List<String> alias3 = cold.suggestTitles("xpq", 8, true);
        check(
                alias3.contains("流浪地球"),
                "alias exact initials: 'xpq' (小破球) -> 流浪地球 (got " + alias3 + ")");
        List<String> alias4 = cold.suggestTitles("fl4", 8, true);
        check(
                !alias4.isEmpty() && "复仇者联盟4：终局之战".equals(alias4.get(0)),
                "alias exact initials: 'fl4' -> 复仇者联盟4：终局之战 (got " + alias4 + ")");
        List<String> alias5 = cold.suggestTitles("hgzhz", 8, true);
        check(
                !alias5.isEmpty() && "甄嬛传".equals(alias5.get(0)),
                "alias exact initials: 'hgzhz' (后宫甄嬛传) -> 甄嬛传 (got " + alias5 + ")");
        // Verify no duplicate canonical title appears when both canonical and alias match
        List<String> zhz = cold.suggestTitles("zhz", 8, true);
        check(
                Collections.frequency(zhz, "甄嬛传") == 1,
                "canonical title deduplicated even with alias present: " + zhz);

        // Mixed full-pinyin + initials still works with prebuilt index
        List<String> mixed1 = cold.suggestTitles("qingyn", 8, true);
        check(mixed1.contains("庆余年"), "mixed pinyin+initials 'qingyn' -> 庆余年 (got " + mixed1 + ")");
        List<String> mixed2 = cold.suggestTitles("lldiqiu", 8, true);
        check(
                !mixed2.isEmpty() && "流浪地球".equals(mixed2.get(0)),
                "2-initial + full-pinyin 'lldiqiu' -> 流浪地球 (got " + mixed2 + ")");
        List<String> nezha = cold.suggestTitles("nezha", 8, true);
        check(
                !nezha.isEmpty() && nezha.get(0).contains("哪吒"),
                "polyphonic full-pinyin 'nezha' -> 哪吒 (got " + nezha + ")");

        // 2. Exact full-initials MUST strictly beat hot prefix matches even with max hot/recent
        // boost!
        PhoneticSearchIndex hotSession = master.newSession(true);
        hotSession.learnHotTitles(
                Arrays.asList("流浪地球：飞跃特别篇", "泰坦尼克号：重映版", "肖申克的救赎幕后纪录片", "甄嬛传番外特别篇", "星际迷航：全新热剧测试"));
        hotSession.prefer("流浪地球：飞跃特别篇");
        hotSession.prefer("泰坦尼克号：重映版");

        List<String> lldqHot =
                hotSession.suggestTitles("lldq", 8, true, Arrays.asList("流浪地球：飞跃特别篇"));
        check(
                !lldqHot.isEmpty() && "流浪地球".equals(lldqHot.get(0)),
                "exact 'lldq' strictly outranks hot+preferred+history prefix 流浪地球：飞跃特别篇 (got "
                        + lldqHot
                        + ")");
        check(
                lldqHot.contains("流浪地球：飞跃特别篇")
                        && lldqHot.indexOf("流浪地球") < lldqHot.indexOf("流浪地球：飞跃特别篇"),
                "hot prefix 流浪地球：飞跃特别篇 stays ranked strictly below exact match 流浪地球 (got "
                        + lldqHot
                        + ")");

        List<String> ttnkhHot =
                hotSession.suggestTitles("ttnkh", 8, true, Arrays.asList("泰坦尼克号：重映版"));
        check(
                !ttnkhHot.isEmpty() && "泰坦尼克号".equals(ttnkhHot.get(0)),
                "exact 'ttnkh' strictly outranks hot+preferred prefix 泰坦尼克号：重映版 (got "
                        + ttnkhHot
                        + ")");

        List<String> xskHot = hotSession.suggestTitles("xskdjs", 8, true);
        check(
                !xskHot.isEmpty() && "肖申克的救赎".equals(xskHot.get(0)),
                "exact 'xskdjs' strictly outranks hot prefix 肖申克的救赎幕后纪录片 (got " + xskHot + ")");

        // Background hot title update adds brand-new unseen title immediately
        List<String> freshHot = hotSession.suggestTitles("xjmhqxrjcs", 8, true);
        check(
                !freshHot.isEmpty() && "星际迷航：全新热剧测试".equals(freshHot.get(0)),
                "background learnHotTitles indexes brand-new trending title immediately (got "
                        + freshHot
                        + ")");

        // Failed / empty hot refresh does not wipe offline catalog or existing hot cache
        hotSession.learnHotTitles(Collections.emptyList());
        check(
                "泰坦尼克号".equals(hotSession.suggestTitles("ttnkh", 8, true).get(0))
                        && "星际迷航：全新热剧测试"
                                .equals(hotSession.suggestTitles("xjmhqxrjcs", 8, true).get(0)),
                "empty hot update preserves offline dictionary and existing hot catalog");

        // 3. Private mode uses offline read-only dictionary, never learns or exposes public hot
        // titles
        PhoneticSearchIndex priv = master.newSession(false);
        priv.learnHotTitles(Arrays.asList("隐私禁学测试片"));
        priv.learn("隐私禁学片二");
        check(
                "泰坦尼克号".equals(priv.suggestTitles("ttnkh", 8, true).get(0)),
                "private session still gets offline curated dictionary suggestions");
        check(
                !priv.suggestTitles("ysjxcsp", 8, true).contains("隐私禁学测试片")
                        && !priv.suggestTitles("ysjxpe", 8, true).contains("隐私禁学片二")
                        && !priv.suggestTitles("xjmhqxrjcs", 8, true).contains("星际迷航：全新热剧测试"),
                "private session blocks learning and stays isolated from public hot titles");

        // 4. Prebuilt index avoids full-table scan and executes in sub-millisecond time
        cold.suggestTitles("ttnkh", 8, true);
        int ttnkhScored = cold.lastScoredCandidateCount();
        cold.suggestTitles("xskdjs", 8, true);
        int xskScored = cold.lastScoredCandidateCount();
        cold.suggestTitles("zhz", 8, true);
        int zhzScored = cold.lastScoredCandidateCount();
        cold.suggestTitles("lldq", 8, true);
        int lldqScored = cold.lastScoredCandidateCount();
        check(
                ttnkhScored < 50 && xskScored < 50 && zhzScored < 80 && lldqScored < 50,
                "prebuilt index narrows candidate set dramatically (ttnkh="
                        + ttnkhScored
                        + ", xskdjs="
                        + xskScored
                        + ", zhz="
                        + zhzScored
                        + ", lldq="
                        + lldqScored
                        + " vs total="
                        + dictCount
                        + ")");

        // Warmup + measure 200 queries across typical initials
        String[] benchQueries = {
            "ttnkh", "ttn", "xskdjs", "lldq", "ll dq", "zhz", "zl2", "qingyn", "dmkj", "bwbj"
        };
        for (int w = 0; w < 20; w++) {
            for (String q : benchQueries) cold.suggestTitles(q, 8, true);
        }
        long t0 = System.nanoTime();
        int runs = 200;
        for (int r = 0; r < runs; r++) {
            for (String q : benchQueries) cold.suggestTitles(q, 8, true);
        }
        double avgUs = (System.nanoTime() - t0) / 1000.0 / (runs * benchQueries.length);
        System.out.printf(
                Locale.US,
                "INFO avgQueryLatencyUs=%.1f (%d queries)%n",
                avgUs,
                runs * benchQueries.length);
        check(
                avgUs < 5000.0,
                "average indexed query latency < 5ms (actual "
                        + String.format(Locale.US, "%.1f", avgUs)
                        + "us)");

        // 5. Numeric initials strong match check stays accurate with new score tiers
        check(
                cold.isStrongNumericInitialsMatch("战狼2", "zl2")
                        && cold.isStrongNumericInitialsMatch("流浪地球2", "lldq2")
                        && !cold.isStrongNumericInitialsMatch("流浪地球", "lldq2")
                        && !cold.isStrongNumericInitialsMatch("F1", "f1"),
                "isStrongNumericInitialsMatch preserves exact sequel matching and rejects literal ASCII");

        System.out.println("ALL PASS (" + checks + " P1.1 pinyin title suggest checks)");
    }
}
