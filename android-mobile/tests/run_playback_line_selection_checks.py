"""Focused playback selection JVM checks with Android dependencies stubbed."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
source = root / "src/main/java/com/pilipala/marcomovie/PlaybackLineSelection.java"
with tempfile.TemporaryDirectory() as tmp:
    folder = Path(tmp)
    pkg = folder / "com/pilipala/marcomovie"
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
    (pkg / "Cms.java").write_text("""package com.pilipala.marcomovie;
class Cms {
    static class Line {
        String name;
        String lineId() { return name; }
        java.util.List<Episode> episodes = new java.util.ArrayList<>();
    }
    static class Episode { String name, url; org.json.JSONObject media = new org.json.JSONObject(); }
}
""")
    (pkg / "HistoryResumeMatcher.java").write_text("""package com.pilipala.marcomovie;
class HistoryResumeMatcher { static int extractEpisodeNumber(String s) { return -1; } }
""")
    (pkg / "ViewingLibrary.java").write_text("""package com.pilipala.marcomovie;
class MainActivity {}
class ViewingLibrary {
    static boolean sameMedia(MainActivity a,String os,String ov,String ns,String nv) { return "confirmed".equals(nv); }
}
""")
    (pkg / "SelectionCheck.java").write_text("""package com.pilipala.marcomovie;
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
        check(PlaybackLineSelection.confirmedTransfer(null,"ct@a","old","ct@b","confirmed","2",line,line.episodes.get(0)));
        check(!PlaybackLineSelection.confirmedTransfer(null,"ct@a","old","ct@b","unknown","2",line,line.episodes.get(0)));
        check(!PlaybackLineSelection.confirmedTransfer(null,"ct@a","old","ct@b","confirmed","3",line,line.episodes.get(0)));
        System.out.println("PASS playback line selection");
    }
}
""")
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", tmp, str(source),
                    *map(str, folder.rglob("*.java"))], check=True)
    subprocess.run(["java", "-cp", tmp, "com.pilipala.marcomovie.SelectionCheck"], check=True)
