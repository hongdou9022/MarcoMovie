"""Offline CT-07A checks using real engine label formats. No Android or network dependencies."""

import os
from pathlib import Path
import shutil
import subprocess
import tempfile

SOURCE = Path(__file__).resolve().parents[1] / "src/main/java/com/cloud/movie/tv/TvDanmuMatch.java"
JDK = os.environ.get("MARCOMOVIE_JDK") or os.environ.get("JAVA_HOME")

CHECKS = r"""
package com.cloud.movie.tv;

import static com.cloud.movie.tv.TvDanmuMatch.*;
import static java.util.Arrays.asList;

public final class TvDanmuMatchChecks {
    private static int count = 0;

    private static void check(Object expected, Object got) {
        ++count;
        if (!expected.equals(got)) {
            throw new AssertionError("Check " + count + " expected " + expected + " but got " + got);
        }
    }

    private static void ep(int expected, String wanted, String... rows) {
        check(expected, episode(wanted, 0, 2026, asList(rows)));
    }

    public static void main(String[] args) {
        check("追光 第二季", query(" 追光 第二季（2026）【高清】 "));
        check("1921", query("1921(2021)【电影】from tencent"));
        check("追光2", query("追光2(N/A)【其他】from qiyi"));
        check("", query("https://example.test/movie/123"));
        check(2, season("追光 第二季", "S02E04"));
        check(0, season("追光2", "04"));
        check(-1, season("追光 第1季", "S02E04"));
        check(12, season("追光 第十二季", null));

        check(2, series("追光 第二季", 0, 2026,
                asList("追光", "追光第一季", "追光 S02(2026)【电视剧】from tencent", "追光第二季·加长版"), null));
        check(-1, series("追光", 0, 2026, asList("追光2", "追光第二季", "追光之旅", "追光特别篇"), null));
        check(-1, series("追光", 2, 0, asList("追光", "追光1", "追光 2"), null));
        check(-1, series("追光第三部", 2, 0, asList("追光第2部"), null));
        check(1, series("追光", 2, 0, asList(null, "追光第二季"), null));
        check(2, series("追光", 0, 2026, asList("追光(2021)", "追光", "追光"),
                asList(null, "N/A", "2026-09-04")));
        check(-1, series("追光", 0, 2026, asList("追光(2026)"), asList("2025-02-01")));
        check(-1, series("追光", 0, 0, asList("追光(2021)", "追光(2026)"), null));
        check(-1, series("追光(2026)", 0, 2025, asList("追光(2026)"), null));
        check(-1, series("追光", 0, 2026, asList("追光", "追光"), asList("2026", "2026")));
        check(-1, series(null, 0, 0, asList("追光"), null));
        check(-1, series("追光", 0, 0, asList("追光"), asList()));
        check(1, series("1921", 0, 2021, asList("192", "1921(2021)"), null));
        check(1, series("追光", 0, 2020, asList("追光 第二季(2021)", "追光 第一季(2020)【电视剧】from youku"), null));
        check(-1, series("追光", 0, 0, asList("追光 第一季(2020)"), null));
        check(-1, series("追光", 0, 2020, asList("追光 第一季(2021)", "追光 第二季(2020)", "追光 第一部(2020)"), null));
        check(1, series("追光", 0, 2020, asList("追光 第一季(2020)", "追光(2020)"), null));
        check(-1, series("追光", 0, 2020, asList("追光 第一季(2020)", "追光 S01(2020)"), null));
        check(0, series("追光 第一季", 1, 2020, asList("追光(2020)"), null));
        check(0, series("追光", 1, 2020, asList("追光(2020)"), null, "S01E05"));
        check(1, series("追光 第一季", 1, 2020, asList("追光(2020)", "追光第一季(2020)"), null));
        check(-1, series("追光 第一季", 1, 2020, asList("追光(2021)"), null));
        check(-1, series("追光 第二季", 2, 2020, asList("追光(2020)"), null));
        check(-1, series("追光 第一部", 1, 2020, asList("追光(2020)"), null));
        check(-1, series("追光 第一季", 1, 0, asList("追光(2020)"), null));
        check("01", episodeLabel("追光 第一季(2020)【电视剧】from youku", "【youku】 追光 01"));
        check("第1集 正片", episodeLabel("追光", "【qiyi】 追光第1集 正片"));
        check("追光2", episodeLabel("追光", "追光2"));
        check("追光 2020", episodeLabel("追光", "追光 2020"));
        check("追光 精简版 02", episodeLabel("追光", "追光 精简版 02"));
        check("另一剧 02", episodeLabel("追光", "另一剧 02"));

        ep(1, "第十二集", "【qq】 第2集", "【bilibili1】 第12话 剧情");
        ep(1, "02", "第12集", "【qiyi】 第２集");
        ep(1, "第2季04", "S01E04", "【qq】 第4集");
        ep(1, "S02E03", "第2集", "Episode 3");
        check(1, episode("第3集", 2, 0, asList("S01E03", "S02E03")));
        check(-1, episode("S02E03", 1, 0, asList("第3集")));
        ep(-1, "第3集", "S01E03", "S02E03");
        ep(-1, "第1集", "第1期", "第11集", "预告第1集", "第1集番外", "第1集花絮");
        ep(-1, "EP3", "第3集", "03");
        ep(-1, "第3集", "第3-4集", "第3集/第4集", "第3集 上下", "第3.5集", "E03.5");
        ep(-1, "第1集", "【hongguo】 全集（共25集）", null, "", "第2集");
        ep(-1, "第0集", "第0集");
        ep(-1, "未知", "未知");
        ep(1, "第3期上", "第3期下", "【imgo】 第3期（上）", "第3期");
        ep(1, "第1期上（一）", "【qiyi】 第0集 第1期上(二) 现场 第1期上 现场",
                "【qiyi】 第0集 第1期上(一) 首场 第1期上 首场", "第1期下(一)", "第1期上");
        ep(0, "第2期下(2)", "第0集 第2期下（二） 新闻", "第2期上(二)");
        ep(-1, "第1期上", "第0集 第1期上(一)", "第0集 第1期上(二)");
        ep(-1, "第1期", "第0集 第1期上(一)");
        ep(-1, "第1期上(一)", "第1期上(一) 第1期上(二)", "第1期上(一) 花絮");
        ep(-1, "第1期上(一)", "第1期上(一) 首场", "第1期上(1) 再看");
        ep(-1, "第1期上(一)", "第0集 第1期上(0)", "第0集 第1期上(一) 纯享");
        ep(1, "20240106上", "【youku】 下：半决赛 2024-01-06期", "【youku】 上：舞台 2024-01-06期");
        ep(-1, "20240106上", "【youku】 上：加更 2024-01-06期", "上：舞台 2024-01-07期");
        ep(-1, "20240106上", "上：舞台 2024-01-06期", "上：选手 2024-01-06期");
        ep(-1, "20240106上", "上：回顾 2024-01-06期", "上：舞台 2024-01-06期下");
        ep(-1, "20240106", "上：舞台 2024-01-06期");
        ep(-1, "第1期上", "上：舞台 2024-01-06期");
        ep(-1, episodeLabel("追光", new String(new char[513]).replace('\0', 'x')), "正片");
        ep(-1, "第3期", "第3期上", "第3期(下)");
        ep(-1, "第3期上", "第3期上班记");
        ep(-1, "第3期上", "第3期上（下）");
        ep(1, "第2集（中）", "第2集下", "第2集中");
        ep(1, "番外 第1集", "第1集", "【qq】番外第1集");

        ep(1, "20261022", "2026-10-21", "【imgo】 第1期 2026-10-22期");
        ep(1, "2026年1月9日", "20260108", "2026.1.9");
        ep(1, "S01E20261025", "20261024", "2026-10-25");
        ep(1, "20261022第1期", "1022第2期", "1022第1期：初见");
        ep(0, "第1期", "1022第1期：初见", "1022第2期");
        ep(0, "20270103第9期", "0103第9期：团圆");
        ep(1, "1029第3期（上）", "20261029第3期下", "20261029第3期上");
        ep(-1, "20261029第1期", "1022第1期：初见", "第1期");
        ep(-1, "20261022第1期", "1022第1期（上）", "1022第1期加更");
        ep(-1, "20261022", "1022第1期", "1022第2期");
        ep(-1, "1022", "1022第1期");
        ep(-1, "第1期", "0230第1期");
        ep(-1, "1022第1期", "1029第1期", "1022第1期 2026-10-23");
        ep(0, "261022", "20261022");
        check(-1, episode("261022", 0, 0, asList("20261022")));
        check(-1, episode("261022", 0, 2025, asList("20261022")));
        ep(-1, "20261022", "第1期：再见朋友 2026-10-22期", "20261022加更");
        ep(-1, "20261022", "20261022 20261023", "第1期 第2期 20261022");
        ep(-1, "第2期 20261022", "第3期 20261022", "第2期 20261029");
        ep(-1, "20261022", "第1期 20261022", "第2期 20261022");
        ep(-1, "261022", "20261022 第1期", "20261022 第2期：相聚");
        ep(-1, "20261022", "20261022 第2期：相聚", "20261022 第1期");
        ep(-1, "20261022", "第2期 相聚 20261022", "20261022 第1期");
        ep(-1, "20261022", "20261022", "20261022 第2期：相聚");
        ep(0, "20261022", "20261022 第1期", "20261022 第2期加更", "第二季 20261022 第2期：相聚");
        ep(1, "20261029下", "20261029 第3期上：重逢", "20261029 第3期下");
        ep(1, withIssue("后会友期", "20261022", 2026, asList("20261022第2期")),
                "20261022 第1期", "20261022 第2期：相聚");
        ep(-1, "20261029中", "20261029 第3期中", "20261029 第4期中：相聚");
        ep(1, "20261029中", "20261029 第3期上", "20261029 第3期中", "20261029 第3期下：相聚");
        ep(2, "20261022第2期加更", "20261022 第1期", "20261022 第2期：相聚", "20261022 第2期加更");
        ep(-1, "20260229", "20260229");
        ep(0, "20240229", "2024-02-29");
        ep(-1, "20260431", "20260431");
        ep(-1, "20261022上", "20261022上班记", "20261022下", "20261022");
        ep(1, "20261022上", "第3期下 20261022", "【imgo】第3期（上）2026-10-22期");
        ep(1, "20260904首映篇", "送机篇第1期 20260904", "首映篇第1期 20260904");
        ep(1, "沉浸版20261022", "20261022", "20261022沉浸版");
        ep(-1, "20261022还有加更", "20261022加更", "20261022");

        ep(1, "", "预告", "【imgo】 正片");
        ep(1, "正片", "正片花絮", "HD国语");
        ep(-1, null, "", "第1集", "1", "预告", "番外");
        ep(-1, "正片", "高清", "HD");
        check(1, episode("正片", 0, 2026, asList("【qq】 追光(2021)", "【qq】 追光(2026)"), "追光"));
        check(-1, episode("正片", 0, 2026, asList("【qq】 追光2(2026)"), "追光"));
        System.out.println("TvDanmuMatch passed " + count + " checks");
    }
}
"""


def tool(name: str) -> str:
    if JDK:
        return str(Path(JDK) / "bin" / (name + (".exe" if os.name == "nt" else "")))
    return shutil.which(name) or name


def main() -> None:
    with tempfile.TemporaryDirectory(prefix="tv-danmu-match-") as directory:
        harness = Path(directory) / "TvDanmuMatchChecks.java"
        harness.write_text(CHECKS, encoding="utf-8")
        subprocess.run([tool("javac"), "--release", "8", "-encoding", "UTF-8",
                        "-d", directory, str(SOURCE), str(harness)], check=True)
        subprocess.run([tool("java"), "-cp", directory,
                        "com.cloud.movie.tv.TvDanmuMatchChecks"], check=True)


if __name__ == "__main__":
    main()
