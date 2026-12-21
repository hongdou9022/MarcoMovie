"""Focused JVM checks for search grouping. Android and season parsing are stubbed."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
source = root / "src/main/java/com/pilipala/marcomovie/SearchResultIdentity.java"
with tempfile.TemporaryDirectory() as tmp:
    folder = Path(tmp)
    pkg = folder / "com/pilipala/marcomovie"
    pkg.mkdir(parents=True)
    (pkg / "Cms.java").write_text("""package com.pilipala.marcomovie;
class Cms { static class Video { String title, year, doubanId, tmdbSeriesId, tmdbMovieId, actor, director, tag; } }
""", encoding="utf8")
    (pkg / "HistoryResumeMatcher.java").write_text("""package com.pilipala.marcomovie;
class HistoryResumeMatcher {
    static int extractSeasonNumber(String s) {
        return s != null && s.contains("第2季") ? 2 : s != null && s.contains("第3季") ? 3 : -1;
    }
}
""", encoding="utf8")
    (pkg / "IdentityCheck.java").write_text("""package com.pilipala.marcomovie;
import java.util.Arrays;
class IdentityCheck {
    static Cms.Video video(String title, String year, String id) {
        Cms.Video v = new Cms.Video(); v.title = title; v.year = year; v.doubanId = id; return v;
    }
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) {
        Cms.Video a = video("测试剧第2季", "2024", "123456");
        Cms.Video b = video("测试剧第2季", "2024", "123456");
        Cms.Video c = video("测试剧第3季", "2024", "123456");
        Cms.Video d = video("测试剧第2季", "2024", "");
        Cms.Video e = video("测试剧第2季", "2023", "123456");
        Cms.Video f = video("测试剧", "2024", "123456");
        check(!SearchResultIdentity.key(a).isEmpty());
        check(SearchResultIdentity.key(d).isEmpty());
        check(SearchResultIdentity.key(f).isEmpty());
        java.util.List<java.util.List<Cms.Video>> groups =
            SearchResultIdentity.group(Arrays.asList(a,b,c,d,e,f), v -> v);
        check(groups.size() == 5 && groups.get(0).size() == 2);
        check(groups.get(0).get(1) == b);
        System.out.println("PASS search identity grouping");
    }
}
""", encoding="utf8")
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", tmp, str(source),
                    *map(str, pkg.glob("*.java"))], check=True)
    subprocess.run(["java", "-cp", tmp, "com.pilipala.marcomovie.IdentityCheck"], check=True)
