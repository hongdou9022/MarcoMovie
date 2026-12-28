package com.cloud.movie;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Exercise the production offline title index with the packaged mobile assets. */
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

        PhoneticSearchIndex mixed = master.newSession(true);
        mixed.learn("JOJO");
        mixed.learn("JOJO 特别篇");
        check(
                "JOJO".equals(mixed.suggestTitles("jojo", 8, true).get(0))
                        && mixed.searchTerms("JOJO").contains("JOJO"),
                "literal English title remains selectable");
        check(mixed.searchTerms("2012").contains("2012"), "numeric literal retained");

        // 4. Private spaces only use the offline catalog.
        PhoneticSearchIndex priv = master.newSession(false);
        priv.learn("隐私禁学片测试");
        priv.learnHotTitles(Collections.singletonList("隐私禁学热剧"));
        check(
                "泰坦尼克号".equals(priv.suggestTitles("ttnkh", 8, true).get(0))
                        && !priv.suggestTitles("ysjxpc", 8, true).contains("隐私禁学片测试")
                        && !priv.suggestTitles("ysjxrj", 8, true).contains("隐私禁学热剧")
                        && !priv.suggestTitles("xjmhqxrjcs", 8, true).contains("星际迷航：全新热剧测试"),
                "private PhoneticSearchIndex keeps offline curated suggestions while blocking learning & public hot titles");
        System.out.println("Mobile pinyin checks: " + checks);
    }
}
