"""Focused playback selection JVM checks with Android dependencies stubbed."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
source = root / "src/main/java/com/cloud/movie/PlaybackLineSelection.java"
with tempfile.TemporaryDirectory() as tmp:
    folder = Path(tmp)
    pkg = folder / "com/cloud/movie"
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
    (pkg / "Cms.java").write_text("""package com.cloud.movie;
class Cms {
    static class Line {
        String name, rawName;
        String rawName() { return rawName != null ? rawName : name == null ? "" : name; }
        String lineId() { return rawName(); }
        java.util.List<Episode> episodes = new java.util.ArrayList<>();
    }
    static class Episode { String name, url; org.json.JSONObject media = new org.json.JSONObject(); }
}
""")
    (pkg / "HistoryResumeMatcher.java").write_text("""package com.cloud.movie;
class HistoryResumeMatcher {
    static int extractEpisodeNumber(String s) { return -1; }
    static int extractSeasonNumber(String s) { return 0; }
    static int extractExplicitLineSeasonNumber(String s) { return 0; }
}
""")
    (pkg / "ViewingLibrary.java").write_text("""package com.cloud.movie;
class MainActivity {}
class ViewingLibrary {
    static boolean sameMedia(MainActivity a,String os,String ov,String ns,String nv) { return "confirmed".equals(nv); }
}
""")
    (pkg / "SelectionCheck.java").write_text("""package com.cloud.movie;
class SelectionCheck {
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    static Cms.Episode ep(String name) {
        Cms.Episode e = new Cms.Episode(); e.name=name; e.url="video"; return e;
    }
    public static void main(String[] args) {
        check(PlaybackLineSelection.sameEpisode("第2集","EP02"));
        check(!PlaybackLineSelection.sameEpisode("S02E02","S01E02"));
        check(!PlaybackLineSelection.sameEpisode("S02E02","第2集"));
        check(!PlaybackLineSelection.sameEpisode("预告","预告"));
        check("2".equals(PlaybackLineSelection.displayLocator("Episode 02",2,false)));
        check("E02".equals(PlaybackLineSelection.displayLocator("Episode 02",2,true)));
        check("S2E1".equals(PlaybackLineSelection.displayLocator("S02E01",5,true)));
        check("#3".equals(PlaybackLineSelection.displayLocator("幕后访谈",2,true)));
        check("E02".equals(PlaybackLineSelection.displayLocator("E02",8,true)));
        Cms.Line line = new Cms.Line(); line.episodes.add(ep("第2集"));
        check(PlaybackLineSelection.matching(line,ep("EP02")) != null);
        line.episodes.add(ep("2"));
        check(PlaybackLineSelection.matching(line,ep("EP02")) == null);
        line.episodes.remove(1);
        check(!PlaybackLineSelection.confirmedTransfer(null,"ct@a","old","ct@a","new","2",line,line.episodes.get(0)));
        check(PlaybackLineSelection.confirmedTransfer(null,"ct@a","old","ct@a","confirmed","2",line,line.episodes.get(0)));
        check(PlaybackLineSelection.confirmedTransfer(null,"ct@a","old","ct@a","old","2",line,line.episodes.get(0)));
        check(PlaybackLineSelection.confirmedTransfer(null,"ct@a","old","ct@b","confirmed","2",line,line.episodes.get(0)));
        check(!PlaybackLineSelection.confirmedTransfer(null,"ct@a","old","ct@b","unknown","2",line,line.episodes.get(0)));
        check(!PlaybackLineSelection.confirmedTransfer(null,"ct@a","old","ct@b","confirmed","3",line,line.episodes.get(0)));
        Cms.Line hd = new Cms.Line(), spare = new Cms.Line();
        hd.name="蓝光-2"; spare.name="蓝光-1";
        Cms.Episode original=ep("HD国语版"), candidate=ep("HD国语");
        hd.episodes.add(original); spare.episodes.add(candidate);
        check(PlaybackLineSelection.sibling(spare,hd,original) == candidate);
        check(PlaybackLineSelection.sibling(hd,spare,candidate) == original);
        check(PlaybackLineSelection.sibling(hd,hd,original) == null);
        check(PlaybackLineSelection.sibling(spare,hd,ep("HD国语版")) == null);
        check(PlaybackLineSelection.matching(spare,original) == null);
        check(!PlaybackLineSelection.confirmedTransfer(null,"ct@a","old","ct@b","confirmed",
                original.name,spare,candidate));
        for (String label : new String[]{"预告","HD国语花絮","HD粤语","HD","4K","HD国语加长版","第2集",""}) {
            candidate.name=label;
            check(PlaybackLineSelection.sibling(spare,hd,original) == null);
        }
        candidate.name="hd 国语";
        check(PlaybackLineSelection.sibling(spare,hd,original) == candidate);
        candidate.url="待补链";
        check(PlaybackLineSelection.sibling(spare,hd,original) == null);
        candidate.url="video"; spare.name="蓝光-1 预告";
        check(PlaybackLineSelection.sibling(spare,hd,original) == null);
        spare.name="蓝光-1"; spare.episodes.add(ep("HD国语"));
        check(PlaybackLineSelection.sibling(spare,hd,original) == null);
        spare.episodes.remove(1); hd.episodes.add(ep("花絮"));
        check(PlaybackLineSelection.sibling(spare,hd,original) == null);
        System.out.println("PASS playback line selection including single-feature recovery");
    }
}
""")
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", tmp, str(source),
                    *map(str, folder.rglob("*.java"))], check=True)
    subprocess.run(["java", "-cp", tmp, "com.cloud.movie.SelectionCheck"], check=True)
