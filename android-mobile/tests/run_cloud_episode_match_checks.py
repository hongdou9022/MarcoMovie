"""Exercise production cloud episode matching against reordered lines."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1] / "src/main/java/com/pilipala/marcomovie"
library = (root / "ViewingLibrary.java").read_text("utf8")
matcher = (root / "HistoryResumeMatcher.java").read_text("utf8")
selection = (root / "PlaybackLineSelection.java").read_text("utf8")
assert 'row.put("cloudEpisode",ep)' in library
assert "return ViewingLibrary.cloudMatch(video, bookmark)" in matcher
assert "crossSourceFailover && bookmark.cloudEpisode.startsWith" in matcher
method = library[library.index("    static HistoryResumeMatcher.EpisodeMatch cloudMatch("):library.index("    static void bindEpisode(")]
method += library[library.index("    static boolean canConfirm("):library.index("    static void bindConfirmed(")]
patterns = selection[selection.index("    private static final Pattern SEASON_EP"):selection.index("    private PlaybackLineSelection()")]
key = selection[selection.index("    static String episodeKey("):selection.index("    static boolean managedCrossSource(")]
with tempfile.TemporaryDirectory() as tmp:
    d = Path(tmp)
    (d / "CloudTest.java").write_text(r"""
import java.util.*;
import java.util.regex.*;
class MainActivity {}
class CloudTvManagedSites { static boolean managed(MainActivity a, Cms.Site s){return s != null;} }
class Cms {
    static class Site {}
    static boolean hasEpisodeTarget(String u) { return u != null && !u.isEmpty(); }
    static class Video { String id="id",title="series",year="2026",doubanId="123456",tmdbSeriesId="",tmdbMovieId=""; List<Line> lines=new ArrayList<>(); }
    static class Line { String name; List<Episode> episodes=new ArrayList<>(); }
    static class Episode { String name,url; Episode(String n,String u){name=n;url=u;} }
}
class WatchHistory { static class Entry { String tmdbKey="",cloudEpisode="",line="",site="ct@sample",title="series",episode="第2集",mediaYear="2026",doubanId="123456"; } }
class LibraryWire { static boolean safe(String s,int limit){return !s.isEmpty();}  static String localEpisode(String id,String name,int i){return "local-"+id+"-"+name+"-"+i;} }
class HistoryResumeMatcher {
    static int extractEpisodeNumber(String s){return s.equals("第二集")?2:-1;}
    static class EpisodeMatch {
        Cms.Line line; Cms.Episode episode; int score;
        EpisodeMatch(Cms.Line l,Cms.Episode e,int s){line=l;episode=e;score=s;}
    }
}
class PlaybackLineSelection {
""" + patterns + key + "\n}\nclass ViewingLibrary {\n" + method + r"""
    static void check(boolean b) { if(!b) throw new AssertionError(); }
    static Cms.Line line(String name, String... eps) {
        Cms.Line l=new Cms.Line();l.name=name;
        for(String e:eps) l.episodes.add(new Cms.Episode(e,"video"));
        return l;
    }
    public static void main(String[] args) {
        Cms.Video v=new Cms.Video();Cms.Line a=line("a","第1集","第2集");
        Cms.Line b=line("b","第3集","EP02","第1集");
        v.lines.add(a);v.lines.add(b);
        WatchHistory.Entry e=new WatchHistory.Entry();e.cloudEpisode="ep-2";e.line="b";
        check(cloudMatch(v,e).line==b && cloudMatch(v,e).episode==b.episodes.get(1));
        Cms.Site managed=new Cms.Site();
        check(canConfirm(null,e,managed,v,cloudMatch(v,e)));
        check(!canConfirm(null,e,null,v,cloudMatch(v,e)));
        v.year="2015";check(!canConfirm(null,e,managed,v,cloudMatch(v,e)));v.year="2026";
        v.doubanId="654321";check(!canConfirm(null,e,managed,v,cloudMatch(v,e)));v.doubanId="";
        e.episode="第3集";check(!canConfirm(null,e,managed,v,cloudMatch(v,e)));
        check(!canConfirm(null,e,managed,v,null));
        e.episode="";check(canConfirm(null,e,managed,v,null));
        v.title="series 2";check(!canConfirm(null,e,managed,v,null));
        v.title="series";e.episode="第2集";
        b.episodes.get(1).url="";
        check(cloudMatch(v,e).line==a);
        a.episodes.add(new Cms.Episode("2","video"));
        check(cloudMatch(v,e)==null);
        e.cloudEpisode="ep-4";check(cloudMatch(v,e)==null);
        e.cloudEpisode="s2e2";a.episodes.add(new Cms.Episode("S01E02","video"));
        check(cloudMatch(v,e)==null);
        a.episodes.add(new Cms.Episode("S02E02","video"));
        check(cloudMatch(v,e).episode.name.equals("S02E02"));
        e.cloudEpisode="local-id-第1集-0";check(cloudMatch(v,e).episode==a.episodes.get(0));
        Cms.Video legacy=new Cms.Video(); legacy.lines.add(line("orig","Episode 01","Episode 02"));
        e.cloudEpisode="local-id-Episode 02-1";
        check(cloudMatch(legacy,e).episode.name.equals("Episode 02"));
        check(!canConfirm(null,e,managed,legacy,cloudMatch(legacy,e)));
        // An opaque foreign slug has no episode identity. Unknown labels cannot prove a match.
        Cms.Video specials=new Cms.Video(); specials.lines.add(line("a","预告片"));
        e.cloudEpisode="foreign-special-id"; check(cloudMatch(specials,e)==null);
        specials.lines.clear(); specials.lines.add(line("b","导演访谈","EP02"));
        check(cloudMatch(specials,e)==null);
        e.cloudEpisode="ep-2"; check(cloudMatch(specials,e).episode.name.equals("EP02"));
        System.out.println("PASS cloud episode identity and reordered lines");
    }
}
""", encoding="utf8")
    subprocess.run(["javac","-encoding","UTF-8","-d",tmp,str(d/"CloudTest.java")],check=True)
    subprocess.run(["java","-cp",tmp,"ViewingLibrary"],check=True)
