"""CT-86. Run the same offline inputs against one independently compiled Android project."""
import argparse
import os
from pathlib import Path
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]

CASES = r"""
package PACKAGE;
import java.util.*;
import org.json.*;

final class IdentityChecks {
    static final Cms.Site site = new Cms.Site();
    static final String title = "寻星 第二季";
    static final int position = 76000;
    static int checks, failures;

    static void check(boolean ok, String label) {
        checks++;
        if (!ok) {
            System.out.println("FAIL " + label);
            failures++;
        }
    }

    static Cms.Video video(String line, String... names) {
        Cms.Video v = new Cms.Video();
        v.id = "listing";
        v.title = title;
        v.doubanId = "123456";
        v.tmdbSeriesId = "712";
        v.year = "2025";
        Cms.Line route = new Cms.Line();
        route.name = line;
        v.lines.add(route);
        for (String name : names) {
            Cms.Episode episode = new Cms.Episode();
            episode.name = name;
            episode.url = "fixture-" + route.episodes.size();
            route.episodes.add(episode);
        }
        return v;
    }

    static WatchHistory.Entry history() {
        WatchHistory.Entry e = new WatchHistory.Entry();
        e.site = site.key;
        e.id = "listing";
        e.cloudMedia = "season-two";
        e.title = title;
        e.mediaYear = "2025";
        e.doubanId = "123456";
        e.tmdbKey = "tv:712";
        e.cloudEpisode = "ep-5";
        e.episode = "第5集";
        e.line = "";
        e.position = position;
        e.duration = 3188000;
        return e;
    }

    static void route(String label, WatchHistory.Entry original, Cms.Video v, boolean alternate, String expected) {
        WatchHistory.Entry e = WatchHistory.cloneEntry(original);
        if (!alternate) ViewingLibrary.bindEpisode(site, v, e);
        HistoryResumeMatcher.EpisodeMatch match = alternate
                ? HistoryResumeMatcher.ALTERNATE(v, e) : HistoryResumeMatcher.DIRECT(v, e);
        int resume = match == null ? 0 : RESUME;
        String actual = match == null ? "" : match.line.name + "/" + match.episode.name;
        check(expected.equals(actual) && resume == (expected.isEmpty() ? 0 : position)
                && e.position == position && e.cloudMedia.equals(original.cloudMedia)
                && e.cloudEpisode.equals(original.cloudEpisode)
                && (!expected.isEmpty() || e.episode.equals(original.episode) && e.line.equals(original.line)),
                label + " got=" + actual + " resume=" + resume + " bound=" + e.line + "/" + e.episode);
    }

    static void mapped() {
        WatchHistory.Entry e = history();
        e.cloudEpisode = e.episode = "s02-e005";
        JSONObject segment = new JSONObject().put("from", 13).put("to", 24).put("season", 2).put("first", 1);
        JSONObject source = new JSONObject().put("vodId", e.id).put("editionId", "main")
                .put("scope", new JSONObject().put("kind", "absolute").put("from", 13).put("to", 24))
                .put("mapping", new JSONObject().put("formatVersion", 1).put("mode", "linear")
                        .put("segments", new JSONArray().put(segment)).put("exceptions", new JSONArray()));
        e.cloudMapping = source.toString();
        Cms.Video v = video("A", "第18集", "第17集");
        route("mapped S2E5", e, v, false, "A/第17集");
        route("mapping never follows another site", e, v, true, "");
        route("no extrapolation", e, video("A", "第25集"), false, "");
        route("ambiguous origin", e, video("A", "第17集", "17"), false, "");
        v.year = "2012";
        route("mapped remake", e, v, false, "");
        v.year = "2025";
        v.tmdbSeriesId = "713";
        route("mapped TMDB conflict despite equal Douban", e, v, false, "");
        v.tmdbSeriesId = "";
        v.tmdbMovieId = "712";
        route("mapped movie vs series", e, v, false, "");
        v = video("A", "第17集");
        v.doubanId = "123457";
        route("mapped Douban conflict", e, v, false, "");
        v = video("A", "第17集");
        v.title = "寻星 第一季";
        route("mapped conflicting title", e, v, false, "");
        route("mapped different cut", e, video("导演版", "第17集"), false, "");
        route("mapped conflicting line", e, video("第一季", "第17集"), false, "");
        v.title = "寻星";
        route("verified absolute mapping, unlabelled collection", e, v, false, "A/第17集");
        e.cloudEdition = "other";
        route("different edition", e, v, false, "");
        e.cloudEdition = "main";
        e.cloudMapping = source.put("status", "disputed").toString();
        route("disputed mapping", e, v, false, "");
    }

    static void search() {
        Cms.Video a = video("A"), b = video("B"), conflict = video("C");
        conflict.tmdbSeriesId = "714";
        b.tmdbSeriesId = "";
        for (List<Cms.Video> order : Arrays.asList(Arrays.asList(a, b, conflict), Arrays.asList(conflict, b, a),
                Arrays.asList(a, conflict, b))) {
            List<List<Cms.Video>> groups = SearchResultIdentity.group(order, v -> v);
            List<Cms.Video> all = new ArrayList<>();
            for (List<Cms.Video> g : groups) {
                check(!(g.contains(a) && g.contains(conflict)), "no transitive ID conflict");
                all.addAll(g);
            }
            check(all.size() == 3 && all.containsAll(order), "keep every source");
        }
        b.title = "寻星 S02";
        check(SearchResultIdentity.same(a, b), "same explicit season");
        b.title = "寻星";
        check(!SearchResultIdentity.same(a, b), "unknown season");
        b.title = "寻星 第一季";
        check(!SearchResultIdentity.same(a, b), "other season");
        b.title = title;
        for (String tag : new String[]{"番外篇", "特别篇", "导演版", "Director's Cut"}) {
            b.tag = tag;
            check(SearchResultIdentity.group(Arrays.asList(a, b), v -> v).size() == 2, "search " + tag);
        }
        b.tag = "4K";
        check(SearchResultIdentity.same(a, b), "quality is not a cut");
        b.tag = "";
        b.year = "2012";
        check(!SearchResultIdentity.same(a, b), "remake");
        a.title = b.title = "寻星";
        a.year = b.year = a.tmdbSeriesId = a.doubanId = b.doubanId = "";
        check(!SearchResultIdentity.same(a, b), "title alone");
    }

    static void episodes() {
        WatchHistory.Entry e = history();
        route("reordered", e, video("B", "第6集", "EP05"), false, "B/EP05");
        route("confirmed same episode", e, video("B", "第6集", "EP05"), true, "B/EP05");
        Cms.Video unknown = video("B", "EP05");
        unknown.title = "寻星";
        route("missing target season", e, unknown, true, "");
        e.title = "寻星";
        route("missing origin season", e, video("B", "EP05"), true, "");
        e.title = title;
        for (String line : new String[]{"番外篇", "特别篇", "导演版"}) {
            Cms.Video tagged = video("B", "第5集");
            tagged.tag = line;
            route("cloud tag " + line, e, tagged, false, "");
            route("alternate tag " + line, e, tagged, true, "");
            tagged.tag = "";
            tagged.title += " " + line;
            route("cloud title " + line, e, tagged, false, "");
            route("cloud line " + line, e, video(line, "第5集"), false, "");
            route("alternate line " + line, e, video(line, "第5集"), true, "");
        }
        e.line = "导演版";
        e.cloudEdition = "cut";
        route("same saved cut", e, video("导演版", "第5集"), false, "导演版/第5集");
        route("cut cannot fall back to main", e, video("B", "第5集"), false, "");
        Cms.Video cut = video("导演版", "第5集");
        cut.tag = "导演版";
        route("known cut repeated in tag", e, cut, false, "导演版/第5集");
        e = history();
        Cms.Video mix = video("番外篇", "第5集");
        mix.lines.addAll(video("B", "EP05").lines);
        route("prefer valid line", e, mix, false, "B/EP05");
        e.cloudEpisode = "sp-005";
        e.episode = "特别篇5";
        route("explicit special", e, video("A", "第5集", "特别篇5"), false, "A/特别篇5");
        e.episode = e.cloudEpisode;
        route("canonical special", e, video("A", "特别篇5"), true, "A/特别篇5");
        e.cloudEpisode = e.cloudMedia = "";
        e.episode = "第5集";
        route("legacy direct missing season", e, unknown, false, "");
        route("legacy direct explicit season", e, video("A", "第5集"), false, "A/第5集");
        Cms.Video changed = video("A", "第5集");
        changed.tmdbSeriesId = "713";
        route("legacy direct TMDB conflict", e, changed, false, "");
        changed = video("A", "第5集");
        changed.tag = "导演版";
        route("legacy direct cut", e, changed, false, "");
        route("legacy alternate cut", e, changed, true, "");
        route("legacy direct special line", e, video("番外篇", "第5集"), false, "");
        route("legacy alternate special line", e, video("番外篇", "第5集"), true, "");
        for (String name : new String[]{"特别篇5", "第5集 上", "第5.5集", "第5-6集", "番外篇 第5集",
                "特别篇 第5集", "第5集 导演版", "第5集上", "第5集下"}) {
            route("legacy direct " + name, e, video("B", name), false, "");
            route("legacy alternate " + name, e, video("B", name), true, "");
        }
        e.episode = "番外篇 第5集";
        route("different special categories", e, video("A", "第5集 导演版"), false, "");
    }

    public static void main(String[] args) throws Exception {
        site.key = "ct_example";
        CloudTvManagedSites.remember(String.join("", Collections.nCopies(64, "a")), site, 1);
        search();
        mapped();
        episodes();
        System.out.println("PACKAGE CT86 checks=" + checks + " failures=" + failures);
        if (failures != 0) throw new AssertionError("identity mismatches");
    }
}
"""


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("edition", choices=("mobile", "tv"))
    parser.add_argument("--baseline", action="store_true",
                        help="Run the same checks with the four original CT-86 classes (expected failure)")
    args = parser.parse_args()
    project = ROOT / ("android-" + args.edition)
    sys.path.insert(0, str(project / "tests"))
    from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

    tv = args.edition == "tv"
    package = "com.cloud.movie.tv" if tv else "com.cloud.movie"
    cases = CASES.replace("PACKAGE", package)
    cases = cases.replace("DIRECT", "matchHistoryEpisode" if tv else "matchEpisode")
    cases = cases.replace("ALTERNATE", "matchAlternativeEpisode" if tv else "matchEpisodeForFailover")
    cases = cases.replace("RESUME", "e.resume()" if tv else
                          "alternate ? HistoryResumeMatcher.resolveFailoverResumePositionMs(match, e) : "
                          "HistoryResumeMatcher.resolveResumePositionMs(match.line, match.episode, e.index, e)")
    (project / "build").mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="ct86-", dir=project / "build") as tmp:
        work = Path(tmp)
        test = work / "IdentityChecks.java"
        test.write_text(cases, "utf8")
        cp = compile_real_android_sources(work / "classes", work, [test])
        if args.baseline:
            # Prepend only the original decision code. No checkout, reset or dependency changes.
            base = work / "baseline"
            base.mkdir()
            sources = []
            src = project / "src/main/java" / package.replace(".", "/")
            for name in ("PlaybackLineSelection", "SearchResultIdentity", "ViewingLibrary", "HistoryResumeMatcher"):
                file = base / (name + ".java")
                rel = (src / file.name).relative_to(ROOT).as_posix()
                file.write_bytes(subprocess.check_output(["git", "show", "60587fa9:" + rel], cwd=ROOT))
                sources.append(file)
            subprocess.run([resolve_jdk_bin() / ("javac" + SUFFIX), "-encoding", "UTF-8",
                            "-source", "8", "-target", "8", "-Xlint:-options",
                            "-cp", os.pathsep.join(map(str, cp)), "-d", base, *sources], check=True)
            cp = [base, *cp]
        result = subprocess.run([resolve_jdk_bin() / ("java" + SUFFIX), "-Dfile.encoding=UTF-8",
                        "-cp", os.pathsep.join(map(str, cp)), package + ".IdentityChecks"])
        raise SystemExit(result.returncode)


if __name__ == "__main__":
    main()
