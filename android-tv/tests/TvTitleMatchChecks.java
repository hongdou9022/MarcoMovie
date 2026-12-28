package com.cloud.movie.tv;

import android.util.LruCache;
import android.widget.TextView;
import java.io.*;
import java.lang.reflect.Field;
import java.util.*;
import java.util.concurrent.*;

public final class TvTitleMatchChecks {
    private static final String[] TITLES = {
        null,
        "",
        "\0\t\r\n",
        "　\u00a0",
        "1923",
        "请回答1988",
        "三体",
        "三体 第.2集",
        "三体_第_2_集",
        "三体 第十二季 S03",
        "庆余年 第二季",
        "流浪地球Ⅱ：再次出发",
        "三体【第2季】（更新至12集）",
        "【4K】国王排名(2021) S01E08",
        "<em>三体</em> Season 02",
        "斗罗大陆Ⅱ 绝世唐门",
        "英雄ⅧⅦⅥⅤⅣⅢⅡⅠⅨ X",
        "鬼灭之刃 剧场版 无限列车篇",
        "三体 动画版",
        "三体【动态漫画】真人版",
        "【漫剧】真人剧",
        "[短漫] 第一季",
        "金庸武侠世界·铁血丹心 2024",
        "花样年华 2000 蓝光原盘",
        "[2.77GB]Jack.Lou.A.Gangster.Love.Story.2026.1080p中英字幕.mp4",
        "Law & Order: SVU Season 12",
        "FROM 第二季",
        "The.Last.of.Us.S02E03.2160p.WEB-DL",
        "夸克网盘：疾风劲草2026 4K 臻彩视听 杜比全景声",
        "杜比视界",
        "【国语】",
        "[2021]",
        "4K",
        "（ ）.（2024）___",
        "四季【第二季][国语】",
        "三体 第\u00a0二\u3000季",
        "第２季 Ｓ０３",
        "第٢季S03",
        "Iİıi ſeason 04",
        "King 4K",
        "混合\u0085\u000B\u007f./📺\u2003Ⅶ",
        "甲\uD800乙\uDC00",
        "第三部 第十一季 第两百零三季",
        "十万个为什么（SEASON 2）",
        "🛰️<i>x</i>",
        "第4季【123456789012345678】",
        "第4季【1234567890123456789】",
        "A（(Ⅰ）.4K_2022)B",
        "【未闭合　【4K】.mkv",
        "2020/2021/电影",
        "第一季 第二部 Season 2 第02部",
        "海贼王 真人版2023"
    };
    private static final String[] YEARS = {
        null, "", "2024", "2019 中国大陆", "1939", "2040", "20２３", "1988-2022"
    };
    private static final String[] SCORES = {
        null, "", "0.00", "10.0", "9.9", "1.7", "评分 8.3分", "2", "4.50", "９.０"
    };
    private static final String[] TEXT = {
        null,
        "",
        "无评分",
        "豆瓣 7.1",
        "评分为 9.2分",
        "豆瓣评分：10.0，评分：8.5",
        "Douban\u00a0评分是 8.6",
        "烂番茄 87%",
        "98 % 的新鲜度",
        "豆瓣 8.4 / Tomatometer 90%",
        "评分",
        " 8.7",
        "Rotten Tomatoes 101%",
        "评分：2.３",
        "DOUBAN　7.9",
        "首播 2024 / 中国香港 / 喜剧",
        "Tomatometer ０８２%",
        "烂番茄指数 0%"
    };
    private static final String[] TAGS = {
        null,
        "",
        "剧情",
        "喜剧 / 动画",
        "动画电影",
        "电视剧",
        "综艺",
        "剧集",
        "番剧",
        "舞剧戏剧歌剧悲剧",
        "喜悲剧剧",
        "美剧 喜剧",
        "动漫",
        "中国大陆 / 国产； 内地"
    };
    private static final String[] NOISE = {
        "",
        "（未删减版）",
        ".2022",
        "【4K】",
        "_国语中字",
        ".mkv",
        " 更新至第20集",
        " [season 03]",
        "\n\t",
        " Dolby Vision",
        " 特别篇",
        "【动态漫】",
        " S01",
        ".第.12集",
        " 第十季",
        "　Ⅲ"
    };
    private static volatile int sink;

    private static void expect(Object want, Object got) {
        if (!Objects.equals(want, got))
            throw new AssertionError("expected " + want + ", got " + got);
    }

    private static Cms.Video video(String title, int i) {
        Cms.Video v = new Cms.Video();
        v.title = title;
        v.year = YEARS[i % YEARS.length];
        v.tag = TAGS[i % TAGS.length];
        v.genre = TAGS[(i + 3) % TAGS.length];
        v.area = "中国大陆 / 大陆，中国香港、香港";
        v.id = i % 2 == 0 ? "curated:douban:1234567" : "curated:１２３４５";
        v.doubanId = i % 3 == 0 ? "7654321" : "";
        v.doubanScore = SCORES[i % SCORES.length];
        v.remarks = TEXT[i % TEXT.length];
        v.description = TEXT[(i + 1) % TEXT.length];
        return v;
    }

    private static List<Cms.Video> samples() {
        List<Cms.Video> list = new ArrayList<>();
        for (String title : TITLES) list.add(video(title, list.size()));
        list.addAll(TvCuratedHome.seedMovies());
        list.addAll(TvCuratedHome.seedDramas());
        list.addAll(TvCuratedHome.seedAnime());
        list.addAll(TvCuratedHome.seedVariety());
        Random r = new Random(107);
        for (int i = 0; i < 2048; ++i) {
            String title = TITLES[1 + r.nextInt(TITLES.length - 1)];
            for (int j = 0; j < 3; j++) {
                String noise = NOISE[r.nextInt(NOISE.length)];
                int at = r.nextInt(title.length() + 1);
                title = title.substring(0, at) + noise + title.substring(at);
            }
            list.add(video(title, i));
        }
        return list;
    }

    private static List<?> evaluate(Cms.Video v) {
        String t = v.title;
        ImmersivePoster.Ratings ratings = ImmersivePoster.extractImmediateRatings(v);
        return Arrays.asList(
                HotTitleCatalog.cleanHotTitle(t),
                TvCuratedHome.normalizeTitleForMatch(t),
                TvCuratedHome.extractSeasonNumber(t),
                TvCuratedHome.extractYearInt(t),
                TvCuratedHome.scoreSourceMatch(video("三体", 2), v),
                TvCuratedHome.looksLikeMetadataSubtitle(v.description),
                TvCuratedHome.deduplicateMetadataSegment(v.tag, "/", 2),
                TvSeriesScraper.cleanWorkTitle(t),
                TvSeriesScraper.normalizeCoreKey(t),
                TvSeriesScraper.extractSeasonNumber(t),
                TvSeriesScraper.buildSearchQueries(t),
                TvSeriesScraper.detectWorkForm(t),
                SearchVariants.normalizeUnicodeRoman(t),
                SearchVariants.canonicalSearchKey(t),
                SearchVariants.sequelVariants(t),
                ImmersivePoster.extractSequelPrefixBeforeSubtitle(t),
                ImmersivePoster.normalizeTitleForBackdrop(t),
                ImmersivePoster.normalizeForStrictCompare(t),
                ImmersivePoster.extractYearFallback(v.year, t),
                ImmersivePoster.extractDirectDoubanId(v),
                ImmersivePoster.extractEnglishTitleFromFilename(t),
                ImmersivePoster.likelySeries(v),
                ImmersivePoster.buildOfficialFactBadges(v, null, 2),
                ImmersivePoster.extractDoubanScoreFromText(v.remarks),
                ImmersivePoster.extractRtPercentFromText(v.description),
                Cms.parseValidDoubanScore(v.doubanScore),
                DoubanScoreRepository.normalizeLookupKey(t, v.year),
                DoubanScoreRepository.extractImmediateScore(v),
                ratings.douban,
                ratings.rtPercent);
    }

    @SuppressWarnings("unchecked")
    private static <T> LruCache<String, T> ratingCache(String field) throws Exception {
        Field f = ImmersivePoster.class.getDeclaredField(field);
        f.setAccessible(true);
        return (LruCache<String, T>) f.get(null);
    }

    private static void checkTitles() {
        expect("庆余年第二季", TvCuratedHome.normalizeTitleForMatch("【4K】庆余年 第二季 HDR"));
        expect("请回答1988", TvSeriesScraper.cleanWorkTitle("请回答1988"));
        expect("三体2", ImmersivePoster.normalizeForStrictCompare("三体（第二季）"));
        expect("流浪地球2", ImmersivePoster.normalizeForStrictCompare("流浪地球Ⅱ"));
        expect("三体#dongtaiman", ImmersivePoster.normalizeForStrictCompare("三体【动态漫】"));
        expect("三体#liveaction", ImmersivePoster.normalizeForStrictCompare("三体 真人版"));
        expect("三体剧场版", ImmersivePoster.normalizeForStrictCompare("三体 剧场版"));
        expect(12, TvSeriesScraper.extractSeasonNumber("三体 第十二季"));
        expect(0, TvCuratedHome.extractSeasonNumber("三体 第十二季"));
        expect(3, TvCuratedHome.extractSeasonNumber("三体 第十二季 S03"));
        String json =
                "{\"items\":[{\"title\":\"三体  第二季\",\"id\":\"12345\","
                        + "\"card_subtitle\":\"2024 / 内地 大陆 / 科幻 科幻 动画 / 甲\","
                        + "\"description\":\"第一段\\r\\n  下一段\"}]}";
        Cms.Video item = TvCuratedHome.parseCollectionVideos(json, false).get(0);
        expect("三体 第二季", item.title);
        expect("12345", item.doubanId);
        expect("2024", item.year);
        expect("内地", item.area);
        expect("科幻 动画", item.genre);
        expect("第一段 下一段", item.description);
    }

    private static void checkRatings() throws Exception {
        expect("", DoubanScoreRepository.normalizeLookupKey(null, "2024"));
        expect("三体#2024", DoubanScoreRepository.normalizeLookupKey("三体 第.2集", "2024"));
        expect("三体#2021", DoubanScoreRepository.normalizeLookupKey("三体（2021）", null));
        expect(0.0, DoubanScoreRepository.extractImmediateScore(null));
        expect(-1, ImmersivePoster.extractImmediateRatings(null).rtPercent);
        LruCache<String, Double> db = ratingCache("DOUBAN_RATING_CACHE");
        LruCache<String, Integer> rt = ratingCache("RT_RATING_CACHE");
        Cms.Video v = video("三体", 2);
        v.remarks = v.description = null;
        expect(0.0, ImmersivePoster.extractImmediateRatings(v).douban);
        expect(-1, ImmersivePoster.extractImmediateRatings(v).rtPercent);
        rt.put("三体#2024", 95);
        expect(95, ImmersivePoster.extractImmediateRatings(v).rtPercent);
        rt.evictAll();
        db.put("三体#2024", 8.1);
        expect(8.1, ImmersivePoster.extractImmediateRatings(v).douban);
        db.put("三体#", 7.2);
        rt.put("三体#2024", 95);
        rt.put("三体#", 80);
        expect(8.1, ImmersivePoster.extractImmediateRatings(v).douban);
        expect(95, ImmersivePoster.extractImmediateRatings(v).rtPercent);
        v.year = "2025";
        expect(7.2, ImmersivePoster.extractImmediateRatings(v).douban);
        expect(80, ImmersivePoster.extractImmediateRatings(v).rtPercent);
        MainActivity host = new MainActivity();
        TextView badge = new TextView(host);
        String[] remarks = {null, "Douban 评分为 8.6", "评分", "评分：8.7"};
        String[] direct = {"", "10.0", "", "9.1"};
        double[] expected = {7.2, 8.6, 8.7, 9.1};
        for (int i = 0; i < expected.length; i++) {
            v.doubanScore = direct[i];
            v.remarks = remarks[i];
            v.description = "8.7 烂番茄 97%";
            DoubanScoreRepository.bindBadge(host, badge, v);
            expect("豆 " + expected[i], badge.getText());
            expect(0, badge.getVisibility());
            expect(expected[i], DoubanScoreRepository.getCached(null, "三体#2025").score);
        }
        db.evictAll();
        rt.evictAll();
        v.doubanScore = v.remarks = v.description = "";
        DoubanScoreRepository.bindBadge(host, badge, v);
        expect("豆 9.1", badge.getText());
        expect("9.1", v.doubanScore);
        v.doubanScore = "";
        expect(0.0, ImmersivePoster.extractImmediateRatings(v).douban);
    }

    // Preserve each element boundary, including titles with commas, brackets and lone surrogates.
    private static String encode(Object value) {
        if (!(value instanceof List<?>)) return value.toString();
        StringBuilder result = new StringBuilder();
        for (Object item : (List<?>) value) {
            String text = item.toString();
            result.append(text.length()).append(':').append(text);
        }
        return result.toString();
    }

    private static void verify(List<Cms.Video> input, String mode, String path) throws Exception {
        List<List<?>> serial = new ArrayList<>();
        int checks = 0;
        try (DataOutputStream out =
                        mode.equals("base")
                                ? new DataOutputStream(
                                        new BufferedOutputStream(new FileOutputStream(path)))
                                : null;
                DataInputStream in =
                        mode.equals("compare")
                                ? new DataInputStream(
                                        new BufferedInputStream(new FileInputStream(path)))
                                : null) {
            for (Cms.Video v : input) {
                List<?> values = evaluate(v);
                serial.add(values);
                for (int i = 0; i < values.size(); i++) {
                    String value = encode(values.get(i));
                    if (out != null) out.writeUTF(value);
                    if (in != null) {
                        String want = in.readUTF();
                        if (!want.equals(value))
                            throw new AssertionError(
                                    "row "
                                            + serial.size()
                                            + ", field "
                                            + i
                                            + ", title "
                                            + v.title
                                            + ": "
                                            + want
                                            + " != "
                                            + value);
                    }
                    checks++;
                }
            }
            if (in != null) expect(-1, in.read());
        }
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<?>> jobs = new ArrayList<>();
            for (int worker = 0; worker < 4; worker++) {
                final int offset = worker * 13;
                jobs.add(
                        pool.submit(
                                () -> {
                                    for (int j = 0; j < input.size(); j++) {
                                        int i = (j + offset) % input.size();
                                        expect(serial.get(i), evaluate(input.get(i)));
                                    }
                                }));
            }
            for (Future<?> job : jobs) job.get();
        } finally {
            pool.shutdownNow();
        }
        System.out.printf(
                "%s PASS %d videos, %d fields, 4 concurrent replays, badge and cache checks%n",
                mode, input.size(), checks);
    }

    private interface Task {
        int run(Cms.Video v);
    }

    // Host-side only. Allocation counters are less sensitive to machine load than wall time.
    private static com.sun.management.ThreadMXBean allocationCounter() {
        java.lang.management.ThreadMXBean bean =
                java.lang.management.ManagementFactory.getThreadMXBean();
        if (!(bean instanceof com.sun.management.ThreadMXBean)) return null;
        com.sun.management.ThreadMXBean counter = (com.sun.management.ThreadMXBean) bean;
        return counter.isThreadAllocatedMemorySupported()
                        && counter.isThreadAllocatedMemoryEnabled()
                ? counter
                : null;
    }

    private static void measure(String method, List<Cms.Video> input, Task task) {
        com.sun.management.ThreadMXBean counter = allocationCounter();
        long tid = Thread.currentThread().getId();
        long[] times = new long[7];
        long[] bytes = new long[times.length];
        for (int i = -3; i < times.length; ++i) {
            int hash = 0;
            long before = counter == null ? 0 : counter.getThreadAllocatedBytes(tid);
            long start = System.nanoTime();
            for (Cms.Video v : input) hash = 31 * hash + task.run(v);
            long elapsed = System.nanoTime() - start;
            sink = hash;
            if (i >= 0) {
                times[i] = elapsed;
                if (counter != null) bytes[i] = counter.getThreadAllocatedBytes(tid) - before;
            }
        }
        Arrays.sort(times);
        Arrays.sort(bytes);
        System.out.printf(
                Locale.ROOT,
                "  %-28s %8.3f ms / %d, %s B/item, checksum %d%n",
                method,
                times[3] / 1e6,
                input.size(),
                counter == null ? "n/a" : Long.toString(bytes[3] / input.size()),
                sink);
    }

    public static void main(String[] args) throws Exception {
        checkTitles();
        checkRatings();
        List<Cms.Video> input = samples();
        ratingCache("DOUBAN_RATING_CACHE").put("三体#", 8.3);
        ratingCache("RT_RATING_CACHE").put("三体#", 88);
        verify(input, args[0], args[1]);
        if (!Boolean.parseBoolean(args[2])) return;
        ratingCache("DOUBAN_RATING_CACHE").evictAll();
        ratingCache("RT_RATING_CACHE").evictAll();
        measure(
                "normalizeTitleForMatch",
                input,
                v -> TvCuratedHome.normalizeTitleForMatch(v.title).hashCode());
        measure("cleanWorkTitle", input, v -> TvSeriesScraper.cleanWorkTitle(v.title).hashCode());
        measure(
                "normalizeForStrictCompare",
                input,
                v -> ImmersivePoster.normalizeForStrictCompare(v.title).hashCode());
        measure(
                "normalizeTitleForBackdrop",
                input,
                v -> ImmersivePoster.normalizeTitleForBackdrop(v.title).hashCode());
        measure(
                "normalizeLookupKey",
                input,
                v -> DoubanScoreRepository.normalizeLookupKey(v.title, v.year).hashCode());
        measure(
                "buildOfficialFactBadges",
                input,
                v -> ImmersivePoster.buildOfficialFactBadges(v, null, 2).hashCode());
        measure(
                "extractImmediateScore",
                input,
                v -> Double.hashCode(DoubanScoreRepository.extractImmediateScore(v)));
        Task immediate =
                v -> {
                    ImmersivePoster.Ratings r = ImmersivePoster.extractImmediateRatings(v);
                    return Double.hashCode(r.douban) + r.rtPercent;
                };
        measure("immediate (empty caches)", input, immediate);
        ratingCache("DOUBAN_RATING_CACHE").put("三体#", 8.3);
        ratingCache("RT_RATING_CACHE").put("三体#", 88);
        measure("immediate (populated)", input, immediate);
        MainActivity host = new MainActivity();
        TextView badge = new TextView(host);
        List<Cms.Video> cards = new ArrayList<>();
        for (Cms.Video v : input) {
            if (!DoubanScoreRepository.normalizeLookupKey(v.title, v.year).isEmpty()) {
                v.doubanScore = "8.1";
                cards.add(v);
            }
        }
        measure(
                "bindBadge (CMS hit)",
                cards,
                v -> {
                    DoubanScoreRepository.bindBadge(host, badge, v);
                    return badge.getText().hashCode();
                });
    }
}
