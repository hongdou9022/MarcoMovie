"""Focused playback selection JVM checks with Android dependencies stubbed."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
source = root / "src/main/java/com/cloud/movie/tv/PlaybackLineSelection.java"
with tempfile.TemporaryDirectory() as tmp:
    folder = Path(tmp)
    pkg = folder / "com/cloud/movie/tv"
    pkg.mkdir(parents=True)
    json = folder / "org/json"
    json.mkdir(parents=True)
    (json / "JSONException.java").write_text("package org.json; public class JSONException extends Exception {}")
    (json / "JSONArray.java").write_text("""package org.json;
public class JSONArray {
    private final java.util.List<String> a = new java.util.ArrayList<>();
    public void put(String s) { a.add(s); }
    public int length() { return a.size(); }
    public String optString(int i,String fallback) { return i<a.size()?a.get(i):fallback; }
}
""")
    (json / "JSONObject.java").write_text("""package org.json;
public class JSONObject {
    public JSONArray optJSONArray(String k) { return null; }
    public int optInt(String k,int v) { return v; }
    public void put(String k,Object v) throws JSONException {}
}
""")
    (pkg / "Cms.java").write_text("""package com.cloud.movie.tv;
class Cms {
    static class Video { java.util.List<Line> lines = new java.util.ArrayList<>(); }
    static class Line {
        String name;
        String lineId() { return name; }
        java.util.List<Episode> episodes = new java.util.ArrayList<>();
    }
    static class Episode { String name, url; org.json.JSONObject media = new org.json.JSONObject(); }
}
""")
    (pkg / "HistoryResumeMatcher.java").write_text("""package com.cloud.movie.tv;
class HistoryResumeMatcher {
    static int extractEpisodeNumber(String s) { return -1; }
    static int extractSeasonNumber(String s) { return 0; }
    static int extractExplicitLineSeasonNumber(String s) { return 0; }
}
""")
    (pkg / "ViewingLibrary.java").write_text("""package com.cloud.movie.tv;
class MainActivity {}
class TvSeriesScraper {
    static String cleanLineDisplayName(String raw) { return raw == null ? "" : raw.trim(); }
}
class ViewingLibrary {
    static boolean sameMedia(MainActivity a,String os,String ov,String ns,String nv) { return "confirmed".equals(nv); }
}
""")
    (pkg / "SelectionCheck.java").write_text("""package com.cloud.movie.tv;
class SelectionCheck {
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    static Cms.Episode ep(String name) {
        Cms.Episode e = new Cms.Episode(); e.name=name; e.url="video"; return e;
    }
    public static void main(String[] args) {
        Cms.Line x4=new Cms.Line(), x1=new Cms.Line(), x2=new Cms.Line(), x8=new Cms.Line();
        x4.name="蓝光4K【推荐】"; x1.name="蓝光"; x2.name="1080P"; x8.name="HEVC 2160p";
        java.util.List<Cms.Line> ranked=java.util.Arrays.asList(x4,x1,x8,x2);
        check(PlaybackLineSelection.decoderOrder(ranked,false)==ranked);
        check(PlaybackLineSelection.decoderOrder(ranked,true).equals(java.util.Arrays.asList(x1,x2,x4,x8)));
        check(ranked.get(0)==x4);
        check(PlaybackLineSelection.sameEpisode("第2集","EP02"));
        check(!PlaybackLineSelection.sameEpisode("S02E02","S01E02"));
        check(!PlaybackLineSelection.sameEpisode("S02E02","第2集"));
        check(!PlaybackLineSelection.sameEpisode("预告","预告"));
        Cms.Line line = new Cms.Line(); line.episodes.add(ep("第2集"));
        check(PlaybackLineSelection.matching(line,ep("EP02")) != null);
        line.episodes.add(ep("2"));
        check(PlaybackLineSelection.matching(line,ep("EP02")) == null);
        line.episodes.remove(1);
        check(!PlaybackLineSelection.confirmedTransfer(null,"ct@a","old","ct@a","unlinked","EP02",line,line.episodes.get(0)));
        check(PlaybackLineSelection.confirmedTransfer(null,"ct@a","old","ct@a","confirmed","EP02",line,line.episodes.get(0)));
        check(PlaybackLineSelection.confirmedTransfer(null,"ct@a","old","ct@b","confirmed","2",line,line.episodes.get(0)));
        check(!PlaybackLineSelection.confirmedTransfer(null,"ct@a","old","ct@b","unknown","2",line,line.episodes.get(0)));
        check(!PlaybackLineSelection.confirmedTransfer(null,"ct@a","old","ct@b","confirmed","3",line,line.episodes.get(0)));
        Cms.Video film = new Cms.Video();
        Cms.Line one = new Cms.Line(), two = new Cms.Line();
        one.name="蓝光-1"; two.name="蓝光-2";
        Cms.Episode playing=ep("HD国语版");
        Cms.Episode backup=ep("HD国语");
        one.episodes.add(backup); two.episodes.add(playing);
        film.lines.add(two);
        check(PlaybackLineSelection.matchBackup(film,two,playing,one)==null);
        film.lines.add(one);
        check(PlaybackLineSelection.matchBackup(film,two,playing,one)==backup);
        check(PlaybackLineSelection.matchBackup(film,one,backup,two)==playing);
        check(PlaybackLineSelection.matchBackup(film,two,playing,two)==null);
        check(PlaybackLineSelection.matchBackup(film,two,ep("HD国语版"),one)==null);
        check(!PlaybackLineSelection.sameEpisode(playing.name,backup.name));
        check(!PlaybackLineSelection.confirmedTransfer(null,"ct@a","old","ct@b","confirmed",
                playing.name,one,backup));
        for (String label : new String[]{"国语","HD粤语版","1080P","第1集","HD国语导演剪辑","预告",""}) {
            backup.name=label;
            check(PlaybackLineSelection.matchBackup(film,two,playing,one)==null);
        }
        backup.name="HD国语版"; backup.url="";
        check(PlaybackLineSelection.matchBackup(film,two,playing,one)==null);
        backup.url="video"; one.name="蓝光 先导";
        check(PlaybackLineSelection.matchBackup(film,two,playing,one)==null);
        one.name="蓝光-1"; two.episodes.add(ep("第2集"));
        check(PlaybackLineSelection.matchBackup(film,two,playing,one)==null);
        two.episodes.remove(1); one.episodes.add(ep("EP02"));
        check(PlaybackLineSelection.matchBackup(film,two,playing,one)==null);
        System.out.println("PASS playback line selection including TV movie backups");
    }
}
""")
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", tmp, str(source),
                    *map(str, folder.rglob("*.java"))], check=True)
    subprocess.run(["java", "-cp", tmp, "com.cloud.movie.tv.SelectionCheck"], check=True)
