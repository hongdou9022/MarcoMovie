package com.cloud.movie;

import android.util.LruCache;
import android.widget.TextView;
import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.FileOutputStream;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Offline CT-108 replay. All inputs, including cache entries, are synthetic. */
public final class MobileTitleMatchChecks {
    private static final String[] TITLES = {
        "星海",
        "星海【第二季】",
        "星海 Ⅷ：重逢",
        "旅人（真人版）2020",
        "剧场版 星际【动态漫】",
        "星海 Season 03",
        "海岸 (粤语版) 1080P",
        "Harbor S02 [HD]",
        "The Test: Part II",
        "<b>海岸</b>第十五部",
        "更新至12集",
        "夜航·电影版 [WEB-DL] 2024"
    };
    private static final String[] SCORES = {
        null, "", "0.0", "10.0", "9.9", "2.0", " 7.3分 ", "1.9 8.1", "8"
    };
    private static final String[] NOTES = {
        null,
        "",
        "未评分",
        "豆瓣评分：8.3",
        "Douban\u3000评分为 9.1 分",
        "评分 10.0 豆瓣 8.2",
        "68% 的烂番茄",
        "Tomatometer: 100%",
        "Rotten Tomatoes 0% 80%新鲜度",
        "烂番茄新鲜度 101%",
        "评分",
        "烂番茄",
        "8.6 烂番茄 83%",
        "豆瓣\u00a06.7",
        "99% Tomatometer"
    };
    private static boolean baseline;
    private static volatile long sink;

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    private static Cms.Video video(String title, int i) {
        Cms.Video v = new Cms.Video();
        v.title = title;
        v.year = i % 2 == 0 ? "首播 2023" : null;
        v.id = "id" + i;
        if (i % 7 == 0) v.tag = "动漫";
        if (i % 13 == 0) v.tag = "短剧";
        v.doubanScore = SCORES[i % SCORES.length];
        v.remarks = NOTES[i % NOTES.length];
        v.description = NOTES[(i / NOTES.length) % NOTES.length];
        v.doubanId = i % 3 == 0 ? " DOUBAN:1234567 " : "";
        return v;
    }

    private static List<String> corpus() {
        List<String> titles = new ArrayList<>(Arrays.asList(TITLES));
        Collections.addAll(
                titles,
                null,
                "",
                " \t\n",
                "【】",
                "1921",
                "ⅠⅡⅢⅣⅤⅥⅦⅧⅨⅩ",
                "星海Ⅳx",
                "影V海IX",
                "星海S001",
                "星海s2x",
                "第第二季季",
                "第十二季第1部",
                "【【动态漫】第二季】",
                "夜航〔特别篇〕（Season 2）",
                "片名 (第1季) （第一季）",
                "A (123456789012345678) B",
                "A (1234567890123456789) B",
                "前[国配）后",
                "中<em>国</em>版",
                "剧场版/OVA 第十六季",
                "未完【漫画",
                "Ｐａｒｔ　２");
        String[] seasons = {
            "一", "二", "三", "四", "五", "六", "七", "八", "九", "十", "十一", "十二", "十三", "十四", "十五", "十六"
        };
        for (int n = 1; n <= seasons.length; n++) {
            String key = "星海" + (n == 1 ? "" : n);
            String chinese = "星海 第 " + seasons[n - 1] + " 季";
            String english = "星海 SeaSon 00" + n;
            titles.add(chinese);
            titles.add(english);
            titles.add("星海【第" + n + "部】");
            if (n <= 15) {
                check(SearchVariants.canonicalSearchKey(chinese).equals(key), chinese);
                check(SearchVariants.canonicalSearchKey(english).equals(key), english);
            }
        }
        for (int n = 2; n <= 9; n++) {
            String roman = "星海 " + (char) ('Ⅰ' + n - 1);
            titles.add(roman);
            titles.add(roman + "x");
            check(SearchVariants.canonicalSearchKey(roman).equals("星海" + n), roman);
        }
        String[] pieces = {
            "星海",
            "电影",
            "Ⅰ",
            "电影Ⅱ",
            "第",
            "季",
            "第 一 部",
            "第十二季",
            "S02",
            "Season 01",
            "Ｓ０２",
            "VII",
            "星V",
            "s00015",
            "S01E02",
            "第 15 部",
            "二",
            "【",
            "】",
            "（",
            ")",
            "[",
            "】",
            "(第2季)",
            "[Season 2]",
            "高清",
            "1080P",
            "真人版",
            "真人剧",
            "国配",
            "短漫",
            "漫画",
            "漫剧",
            "动态漫",
            "有声漫",
            "剧场版",
            "导演剪辑版",
            "年番",
            "动画版",
            "<i>",
            "</i>",
            " < ",
            "\t",
            "\n",
            "·",
            "㊣",
            "😀",
            "İ",
            "ſ",
            " 2021",
            " 4K ",
            "Q&A",
            "$1",
            "\\",
            "\u0000",
            "更新至3集",
            " Finale "
        };
        Random rng = new Random(108);
        for (int i = 0; i < 3000; ++i) {
            StringBuilder s = new StringBuilder();
            int n = 1 + rng.nextInt(14);
            for (int j = 0; j < n; ++j) s.append(pieces[rng.nextInt(pieces.length)]);
            titles.add(s.toString());
        }
        titles.add(String.join("", Collections.nCopies(8192, "海Ⅷ:第十二季 ")));
        titles.add("【" + String.join("", Collections.nCopies(16384, "Test")) + "【未闭合");
        titles.add(String.join("", Collections.nCopies(512, "<（【[")));
        return titles;
    }

    private static void fields(DataOutputStream out, String... values) throws Exception {
        // Length-prefixed UTF-16 also handles output longer than writeUTF's 65535-byte limit.
        for (String s : values) {
            out.writeInt(s.length());
            out.writeChars(s);
        }
    }

    private static void record(DataOutputStream out, Cms.Video v, int index) throws Exception {
        String t = v.title;
        fields(
                out,
                SearchVariants.normalizeUnicodeRoman(t),
                SearchVariants.canonicalSearchKey(t),
                ImmersivePoster.normalizeTitleForBackdrop(t),
                ImmersivePoster.normalizeForStrictCompare(t),
                ImmersivePoster.extractSequelPrefixBeforeSubtitle(t),
                MobileClearLogoAudit.normalizeForStrictCompare(t),
                TvCuratedHome.normalizeTitleForMatch(t),
                MobileDetailScreen.ratingLookupKey(v));
        fields(out, SearchVariants.sequelVariants(t).toString());
        out.writeInt(TvCuratedHome.extractSeasonNumber(t));
        out.writeInt(TvCuratedHome.scoreSourceMatch(video("星海 第二季", 2), v));
        out.writeInt(SearchVariants.scoreVideo("星海Ⅱ", v, "", false));
        out.writeInt(SearchVariants.scoreVideo("星海动态漫", v, "漫剧", true));
        if (index < 500) {
            out.writeInt(
                    MobileClearLogoAudit.scoreTmdbWorkMatch(
                            "星海Ⅱ", "2023", "tv", t, "", v.year, "tv"));
        }
        ImmersivePoster.Ratings r = ImmersivePoster.extractImmediateRatings(v);
        out.writeDouble(r.douban);
        out.writeInt(r.rtPercent);
        out.writeLong(r.fetchedAtMs);
        fields(out, r.doubanId, r.year, r.countries, r.genres, r.category);
        out.writeBoolean(r.hasMetadata());
    }

    @SuppressWarnings("unchecked")
    private static <V> LruCache<String, V> cache(String name) throws Exception {
        Field f = ImmersivePoster.class.getDeclaredField(name);
        f.setAccessible(true);
        return (LruCache<String, V>) f.get(null);
    }

    private static int reads() throws Exception {
        Object c = cache("DOUBAN_META_CACHE");
        return (Integer) LruCache.class.getMethod("reads").invoke(c);
    }

    private static void ratings(DataOutputStream out) throws Exception {
        ImmersivePoster.Ratings none = ImmersivePoster.extractImmediateRatings(null);
        check(none.douban == 0 && none.rtPercent == -1 && !none.hasMetadata(), "null video");
        for (String id :
                new String[] {
                    null,
                    "1234",
                    "12345",
                    "DOUBAN: 1234567890123",
                    "12345678901234",
                    "00000",
                    "douban:douban:123456",
                    "１２３４５"
                }) {
            fields(out, WatchHistory.sanitizeDoubanId(id));
        }
        for (String text : NOTES) {
            out.writeDouble(ImmersivePoster.extractDoubanScoreFromText(text));
            out.writeInt(ImmersivePoster.extractRtPercentFromText(text));
        }
        Cms.Video v = video("样本【第二季】", 0);
        v.doubanId = "";
        String key = "样本2#2023";
        ImmersivePoster.seedKnownDoubanScore("样本 S02", "2023", "7.5");
        cache("DOUBAN_SUBJECT_ID_CACHE").put(key, "douban:123456");
        cache("RT_RATING_CACHE").put(key, 91);
        cache("DOUBAN_META_CACHE").put(key, new ImmersivePoster.DoubanMeta("2023", "甲", "乙", "剧集"));
        ImmersivePoster.Ratings cached = ImmersivePoster.extractImmediateRatings(v);
        check(
                cached.douban == 7.5
                        && cached.rtPercent == 91
                        && "123456".equals(cached.doubanId)
                        && "甲".equals(cached.countries),
                "cached fallback");
        record(out, v, 0);
        v.year = "2022";
        check(!ImmersivePoster.extractImmediateRatings(v).hasMetadata(), "remake year");
        v.year = "2023";
        v.title = "样本 第三季";
        check(ImmersivePoster.extractImmediateRatings(v).douban == 0.0, "other season");
        v.title = "样本 第二季";
        v.remarks = "豆瓣评分";
        v.description = "8.6分 烂番茄 73%";
        v.doubanId = "654321";
        check(ImmersivePoster.extractImmediateRatings(v).douban == 8.6, "text before cache");
        v.doubanScore = "9.2";
        ImmersivePoster.Ratings direct = ImmersivePoster.extractImmediateRatings(v);
        check(
                direct.douban == 9.2 && direct.rtPercent == 73 && "654321".equals(direct.doubanId),
                "declared first");
        record(out, v, 1);
        check(ImmersivePoster.peekCachedDoubanId(v).equals("654321"), "declared subject");
        if (!baseline) {
            MobileRatingBadges.State state = new MobileRatingBadges.State();
            check(state.effectiveScores(v, true, true).douban == 9.2, "first render");
            v.doubanScore = "7.4";
            check(state.effectiveScores(v, true, true).douban == 7.4, "updated same video");
            v.doubanScore = "9.2";
        }
        badges(out, v);
        v.title = "无评分";
        v.doubanId = v.doubanScore = v.remarks = v.description = "";
        check(ImmersivePoster.extractImmediateRatings(v).douban == 0.0, "no score");
        badges(out, v);

        // A synchronous completion can replace the title before the second cache lookup.
        v.remarks = "豆瓣 7.1";
        cache("MEDIA_RATINGS_CACHE")
                .put(
                        "替换#2023",
                        new ImmersivePoster.Ratings(
                                6.5, 85, System.currentTimeMillis(), "2023", "甲", "", ""));
        List<Integer> seen = new ArrayList<>();
        ImmersivePoster.resolveMediaRatings(
                new MainActivity(),
                v,
                result -> {
                    seen.add(result.rtPercent);
                    v.title = "替换";
                });
        check(seen.equals(Arrays.asList(-1, 85)), "callback changed title " + seen);
    }

    private static void badges(DataOutputStream out, Cms.Video v) throws Exception {
        MobileRatingBadges.State state = new MobileRatingBadges.State();
        for (double db : new double[] {0, 2, 6.1, 9.9, 10, Double.NaN}) {
            for (int rt : new int[] {-1, 0, 1, 62, 100, 101}) {
                state.doubanScore = db;
                state.rtPercent = rt;
                for (int flags = 0; flags < 4; flags++) {
                    boolean showDb = (flags & 1) != 0;
                    boolean showRt = (flags & 2) != 0;
                    int before = reads();
                    if (baseline) {
                        if (showDb)
                            out.writeDouble(
                                    (Double)
                                            state.getClass()
                                                    .getDeclaredMethod(
                                                            "effectiveDouban", Cms.Video.class)
                                                    .invoke(state, v));
                        if (showRt)
                            out.writeInt(
                                    (Integer)
                                            state.getClass()
                                                    .getDeclaredMethod(
                                                            "effectiveRtPercent", Cms.Video.class)
                                                    .invoke(state, v));
                    } else {
                        MobileRatingBadges.Scores scores = state.effectiveScores(v, showDb, showRt);
                        if (showDb) out.writeDouble(scores.douban);
                        if (showRt) out.writeInt(scores.rtPercent);
                    }
                    int needed =
                            (showDb && !(db >= 2 && db <= 9.9) ? 1 : 0)
                                    + (showRt && (rt <= 0 || rt > 100) ? 1 : 0);
                    check(
                            reads() - before == (baseline ? needed : Math.min(needed, 1)),
                            "fallback count");
                }
                TextView a = new TextView(null), b = new TextView(null);
                int before = reads();
                MobileDetailScreen.updateRatingBadges(a, b, v, db, rt);
                check(reads() - before == (!baseline && db >= 2 && rt > 0 ? 0 : 1), "legacy reads");
                fields(out, a.getText().toString(), b.getText().toString());
                out.writeInt(a.getVisibility());
                out.writeInt(b.getVisibility());
            }
        }
    }

    private static String snapshot(Cms.Video v) {
        ImmersivePoster.Ratings r = ImmersivePoster.extractImmediateRatings(v);
        return ImmersivePoster.normalizeForStrictCompare(v.title)
                + "|"
                + r.douban
                + "|"
                + r.rtPercent
                + "|"
                + r.doubanId
                + "|"
                + TvCuratedHome.normalizeTitleForMatch(v.title);
    }

    private static void concurrent(List<String> titles) throws Exception {
        int n = 256;
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < n; i++) expected.add(snapshot(video(titles.get(i), i)));
        ExecutorService pool = Executors.newFixedThreadPool(6);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> jobs = new ArrayList<>();
        try {
            for (int k = 0; k < 6; k++) {
                int offset = k * 31;
                jobs.add(
                        pool.submit(
                                () -> {
                                    start.await();
                                    for (int j = 0; j < n * 3; j++) {
                                        int i = (j + offset) % n;
                                        check(
                                                expected.get(i)
                                                        .equals(snapshot(video(titles.get(i), i))),
                                                "thread " + i);
                                    }
                                    return null;
                                }));
            }
            start.countDown();
            for (Future<?> job : jobs) job.get();
        } finally {
            pool.shutdownNow();
        }
    }

    private static void batch(int operation, Cms.Video[] videos, int rounds) {
        long sum = 0;
        for (int i = 0; i < rounds; i++) {
            for (Cms.Video v : videos) {
                if (operation == 0)
                    sum += ImmersivePoster.normalizeForStrictCompare(v.title).hashCode();
                else if (operation == 1) {
                    ImmersivePoster.Ratings r = ImmersivePoster.extractImmediateRatings(v);
                    sum += Double.doubleToLongBits(r.douban) + r.rtPercent;
                } else sum += TvCuratedHome.normalizeTitleForMatch(v.title).hashCode();
            }
        }
        sink = sum;
    }

    private static void benchmark(String label) {
        Cms.Video[] videos = new Cms.Video[TITLES.length];
        for (int i = 0; i < videos.length; i++) videos[i] = video(TITLES[i], i);
        ThreadMXBean thread = ManagementFactory.getThreadMXBean();
        check(
                thread.isCurrentThreadCpuTimeSupported() && thread.isThreadCpuTimeEnabled(),
                "CPU clock");
        String[] methods = {"strict", "ratings", "curated"};
        for (int op = 0; op < methods.length; op++) {
            final int rounds = 400;
            batch(op, videos, 200);
            long[] times = new long[9];
            long cpu = thread.getCurrentThreadCpuTime();
            for (int j = 0; j < times.length; ++j) {
                long start = System.nanoTime();
                batch(op, videos, rounds);
                times[j] = System.nanoTime() - start;
            }
            cpu = thread.getCurrentThreadCpuTime() - cpu;
            Arrays.sort(times);
            System.out.printf(
                    Locale.ROOT,
                    "%s %s wall median %.3f us/12, CPU mean %.3f us/12, sink %d%n",
                    label,
                    methods[op],
                    times[4] / (rounds * 1000.0),
                    cpu / (times.length * rounds * 1000.0),
                    sink);
        }
    }

    public static void main(String[] args) throws Exception {
        baseline = args[0].equals("baseline");
        List<String> titles = corpus();
        check("2".equals(SearchVariants.canonicalSearchKey("第第二季季")), "pass order");
        check("星海8".equals(ImmersivePoster.normalizeForStrictCompare("星海Ⅷ")), "roman");
        check(
                "样本#dongtaiman".equals(ImmersivePoster.normalizeForStrictCompare("样本【动态漫】")),
                "format");
        check(TvCuratedHome.scoreSourceMatch(null, video(null, 0)) == -100, "null target");
        check(TvCuratedHome.scoreSourceMatch(video(null, 0), null) == -100, "null candidate");
        try (DataOutputStream out =
                new DataOutputStream(new BufferedOutputStream(new FileOutputStream(args[1])))) {
            for (int i = 0; i < titles.size(); i++) record(out, video(titles.get(i), i), i);
            List<Cms.Video> rows = new ArrayList<>();
            for (int i = 0; i < 64; i++) rows.add(video(titles.get(i), i));
            rows.add(rows.get(0));
            rows.add(null);
            SearchVariants.rankVideos("星海第二季", rows, "");
            for (Cms.Video row : rows) fields(out, row == null ? "null" : row.id);
            ratings(out);
        }
        concurrent(titles);
        System.out.println(
                "PASS "
                        + args[0]
                        + " "
                        + titles.size()
                        + " titles, 288 badge combinations, 4608 concurrent reads");
        benchmark(args[0]);
    }
}
