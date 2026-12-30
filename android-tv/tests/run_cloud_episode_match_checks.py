"""Exercise production cloud episode matching against reordered lines."""
from pathlib import Path
import os
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1] / "src/main/java/com/cloud/movie/tv"
library = (root / "ViewingLibrary.java").read_text("utf8")
matcher = (root / "HistoryResumeMatcher.java").read_text("utf8")
selection = (root / "PlaybackLineSelection.java").read_text("utf8")
projection = (root / "TvHistoryProjection.java").read_text("utf8")
assert "TvHistoryProjection.displayEpisode(row, ep)" in library
assert 'row.put("cloudEpisode", episode)' in projection
assert "resumeBindings = index;" in library
assert "known.current(lib.owner, lib.generation)" in library
assert "known.canBorrow(target,ref" in "".join(library.split())
for screen in ["TvDetailHost", "TvV17DetailScreen"]:
    code = (root / (screen + ".java")).read_text("utf8")
    assert "ViewingLibrary.resumeHistory(" in code
assert "return ViewingLibrary.cloudMatch(video, bookmark)" in matcher
assert "alternative && bookmark.cloudEpisode.startsWith" in matcher
method = library[library.index("    static HistoryResumeMatcher.EpisodeMatch cloudMatch("):library.index("    static void bindEpisode(")]
method += library[library.index("    static boolean canConfirm("):library.index("    static void bindConfirmed(")]
patterns = selection[selection.index("    private static final Pattern SEASON_EP"):selection.index("    private PlaybackLineSelection()")]
key = selection[selection.index("    static String episodeKey("):selection.index("    static boolean managedCrossSource(")]
key += selection[selection.index("    private static final Pattern SPECIAL_LINE"):selection.index("    private static String streamLabel(")]
scope = root / "TvSourceEdition.java"
bindings = root / "TvManagedResumeBindings.java"
json_jar = Path(__file__).resolve().parent / "lib/json-20240303.jar"
with tempfile.TemporaryDirectory() as tmp:
    d = Path(tmp)
    (d / "CloudTest.java").write_text(r"""
package com.cloud.movie.tv;
import java.util.*;
import java.util.regex.*;
class MainActivity {}
class TvSeriesScraper { static String cleanLineDisplayName(String s){return s == null ? "" : s;} }
class CloudTvManagedSites { static boolean managed(MainActivity a, Cms.Site s){return s != null;} }
class Cms {
    static class Site {}
    static boolean hasEpisodeTarget(String u) { return u != null && !u.isEmpty(); }
    static class Video { String id="id",title="series",tag="",year="2026",doubanId="123456",tmdbSeriesId="",tmdbMovieId=""; List<Line> lines=new ArrayList<>(); }
    static class Line { String name; List<Episode> episodes=new ArrayList<>(); }
    static class Episode { String name,url; Episode(String n,String u){name=n;url=u;} }
}
class WatchHistory { static class Entry { String tmdbKey="",cloudEpisode="",line="",site="ct@sample",title="series",episode="第2集",mediaYear="2026",doubanId="123456"; } }
class LibraryWire { static boolean safe(String s,int limit){return !s.isEmpty();}  static String localEpisode(String id,String name,int i){return "local-"+id+"-"+name+"-"+i;} }
class HistoryResumeMatcher {
    static int extractSeasonNumber(String s){
        Matcher m=Pattern.compile("第([0-9]+)季").matcher(s == null ? "" : s);
        return m.find()?Integer.parseInt(m.group(1)):-1;
    }
    static int extractExplicitLineSeasonNumber(String s){return extractSeasonNumber(s);}
    static int extractEpisodeNumber(String s){return s.equals("第二集")?2:-1;}
    static class EpisodeMatch {
        Cms.Line line; Cms.Episode episode; int score;
        EpisodeMatch(Cms.Line l,Cms.Episode e,int s){line=l;episode=e;score=s;}
    }
}
class PlaybackLineSelection {
""" + patterns + key + "\n}\nclass ViewingLibrary {\n" + method + r"""
    static int checks;
    static void check(boolean b) { if(!b) throw new AssertionError(); checks++; }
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
        // Protocol 2 projects canonical IDs even on a whole-work identity binding.
        Cms.Video seasons=new Cms.Video();
        seasons.lines.add(line("orig","S01E05","S02E06","第2季第5集"));
        e.cloudEpisode="s02-e005"; e.episode=e.cloudEpisode;
        check(cloudMatch(seasons,e)!=null && cloudMatch(seasons,e).episode==seasons.lines.get(0).episodes.get(2));
        e.cloudEpisode="s2e5";
        check(cloudMatch(seasons,e)!=null);
        e.cloudEpisode="s02-e005";
        seasons.lines.get(0).episodes.add(new Cms.Episode("S02E05","video"));
        check(cloudMatch(seasons,e)==null);
        seasons.lines.get(0).episodes.get(2).url="";
        check(cloudMatch(seasons,e).episode.name.equals("S02E05"));
        e.title="series 第1季"; check(cloudMatch(seasons,e)==null);
        e.title="series"; seasons.title="series 第1季"; check(cloudMatch(seasons,e)==null);
        seasons.title="series"; seasons.lines.clear();
        seasons.lines.add(line("orig","2026年12月18日下","20261218上","第12.5集","第12集","特别篇1","第1-2集"));
        String[] keys={"d20261218-b","d20261218-a","e012-5","ep-12","sp-001","r001-002"};
        for (int i=0;i<keys.length;i++) {
            e.episode=e.cloudEpisode=keys[i];
            check(cloudMatch(seasons,e)!=null && cloudMatch(seasons,e).episode==seasons.lines.get(0).episodes.get(i));
        }
        e.cloudEpisode="d20261218"; check(cloudMatch(seasons,e)==null);
        e.cloudEpisode="d20260230-a"; check(cloudMatch(seasons,e)==null);
        // Same ordinal under two different seasons must not follow the old route's display name.
        seasons.lines.clear();
        seasons.lines.add(line("first 第1季","第5集"));
        seasons.lines.add(line("second 第2季","第5集"));
        e.episode="第5集";e.cloudEpisode="ep-5";e.line="";
        check(cloudMatch(seasons,e)==null);
        e.title="series 第2季";
        check(cloudMatch(seasons,e)!=null && cloudMatch(seasons,e).line==seasons.lines.get(1));
        seasons.lines.remove(1); check(cloudMatch(seasons,e)==null);
        seasons.title="series 第1季"; seasons.lines.clear(); seasons.lines.add(line("other","EP05"));
        check(cloudMatch(seasons,e)==null);
        seasons.title=e.title; check(cloudMatch(seasons,e)!=null);
        seasons.year="2015"; check(cloudMatch(seasons,e)==null);
        seasons.year="2026"; seasons.doubanId="654321"; check(cloudMatch(seasons,e)==null);
        seasons.doubanId="123456"; e.tmdbKey="tv:123"; seasons.tmdbSeriesId="456";
        check(cloudMatch(seasons,e)==null);
        seasons.tmdbSeriesId="123"; check(cloudMatch(seasons,e)!=null);
        TvManagedResumeBindings bindings = new TvManagedResumeBindings("viewer", 2);
        check(bindings.current("viewer", 2));
        check(!bindings.current("other", 2));
        check(!bindings.current("viewer", 3));
        Set<String> blocked = new HashSet<>();
        bindings.add("first", "show", "sa", true);
        bindings.add("second", "show", "sb", true);
        bindings.add("similar", "different", "sc", true);
        bindings.add("disputed", "show", "sd", false);
        bindings.add("obsolete", "show", "", true);
        check(bindings.canBorrow("first", "second", "show", "main", "ep-5", "", blocked::contains));
        for (String ref : Arrays.asList("similar", "disputed", "obsolete", "absent"))
            check(!bindings.canBorrow("first", ref, "", "main", "ep-5", "", blocked::contains));
        check(!bindings.canBorrow("first", "second", "old", "main", "ep-5", "", blocked::contains));
        check(!bindings.canBorrow("first", "second", "show", "other", "ep-5", "", blocked::contains));
        check(!bindings.canBorrow("first", "second", "show", "main", "local-id", "", blocked::contains));
        check(!bindings.canBorrow("first", "second", "show", "main", "ep-5", "{}", blocked::contains));
        for (String id : Arrays.asList("sa","sb")) {
            blocked.add(id);
            check(!bindings.canBorrow("first", "second", "show", "main", "ep-5", "", blocked::contains));
            blocked.remove(id);
        }
        bindings.add("second", "show", "se", true);
        check(!bindings.canBorrow("first", "second", "show", "main", "ep-5", "", blocked::contains));
        System.out.println("PASS " + checks + " cloud episode identity, seasons, metadata and source bindings");
    }
}
""", encoding="utf8")
    subprocess.run(["javac","-encoding","UTF-8","-cp",str(json_jar),"-d",tmp,str(d/"CloudTest.java"),str(scope),str(bindings)],check=True)
    subprocess.run(["java","-cp",os.pathsep.join([tmp,str(json_jar)]),"com.cloud.movie.tv.ViewingLibrary"],check=True)
