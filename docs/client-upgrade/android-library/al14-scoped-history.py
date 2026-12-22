"""Recompile each real WatchHistory against its own Android build and exercise local history."""
import json
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[3]
CHECK = r"""
package com.pilipala.marcomovie;

import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

final class ScopedHistoryChecks {
    static final String SITE = "ct@fixture@ct_A";
    static final String ORIGINAL = SITE + "\nv42";
    static int assertions;

    static void check(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
        assertions++;
    }

    static JSONObject row(int season, int position) throws Exception {
        int from = (season - 1) * 12 + 1;
        JSONObject range = new JSONObject().put("from", from).put("to", from + 11);
        JSONObject segment = new JSONObject(range.toString()).put("first", 1).put("season", season);
        JSONObject mapping = new JSONObject().put("formatVersion", 1).put("mode", "linear")
                .put("segments", new JSONArray().put(segment)).put("exceptions", new JSONArray());
        JSONObject binding = new JSONObject().put("vodId", "v42").put("editionId", "main")
                .put("status", "active").put("scope", range.put("kind", "absolute")).put("mapping", mapping);
        return new JSONObject().put("site", SITE).put("id", "v42").put("title", "Same title")
                .put("cloudMedia", "bc083b3f-8adb-479d-913d-98c1943c2b0" + season)
                .put("cloudEpisode", "s0" + season + "-e005").put("cloudEdition", "main")
                .put("cloudMapping", binding.toString()).put("episode", String.valueOf(from + 4))
                .put("position", position).put("duration", 900000).put("updated", 1800000000000L + season);
    }

    static void stored(WatchHistory.Entry e, JSONObject expected) throws Exception {
        check(expected.getString("cloudMedia").equals(e.cloudMedia), "changed media");
        check(expected.getString("cloudEpisode").equals(e.cloudEpisode), "changed episode");
        check(expected.getString("cloudMapping").equals(e.cloudMapping), "lost source range");
        check(expected.getInt("position") == e.position, "wrong position");
    }

    public static void main(String[] args) throws Exception {
        JSONObject first = row(1, 41000), second = row(2, 93000);
        String raw = new JSONArray().put(first).put(second).put(first).toString();
        List<WatchHistory.Entry> parsed = WatchHistory.read(raw);
        check(parsed.size() == 2, "collapse only the duplicate for the same media");
        WatchHistory.Entry one = parsed.get(0), two = parsed.get(1);
        check(!one.key().equals(two.key()), "separate storage keys");
        stored(one, first);
        stored(two, second);
        List<WatchHistory.Entry> visible = WatchHistory.collapseCrossDeviceDuplicates(parsed, Collections.emptyList());
        check(visible.size() == 2, "same title and site hid a season");
        stored(visible.get(0), second);
        stored(visible.get(1), first);
        WatchHistory.Entry copy = WatchHistory.cloneEntry(two);
        check(copy != two && copy.key().equals(two.key()), "clone lost owner");
        stored(copy, second);
        stored(WatchHistory.read(new JSONArray().put(copy.json()).toString()).get(0), second);
        List<String> selected = WatchHistory.matchingDuplicateKeys(parsed, two, Collections.emptyList());
        check(selected.equals(Collections.singletonList(two.key())), "delete selection crossed scopes");
        List<WatchHistory.Entry> kept = WatchHistory.read(WatchHistory.removeAll(raw, selected));
        check(kept.size() == 1, "wrong count after group removal");
        stored(kept.get(0), first);
        kept = WatchHistory.read(WatchHistory.remove(raw, one.key()));
        check(kept.size() == 1, "wrong count after single removal");
        stored(kept.get(0), second);
        copy.position = 22000;
        List<WatchHistory.Entry> changed = WatchHistory.read(WatchHistory.upsert(raw, copy));
        check(changed.size() == 2, "rewind must update only one owner");
        stored(changed.get(0), row(2, 22000));
        stored(changed.get(1), first);
        WatchHistory.Entry fresh = WatchHistory.cloneEntry(two);
        fresh.cloudMapping = fresh.cloudMedia = fresh.cloudEpisode = "";
        fresh.episode = "第17集";
        fresh.position = 34000;
        List<WatchHistory.Entry> live = WatchHistory.read(WatchHistory.upsert(raw, fresh));
        check(live.size() == 2, "a player save created a duplicate card");
        stored(live.get(0), row(2, 34000));
        stored(live.get(1), first);
        check(fresh.cloudMedia.isEmpty(), "modified the caller's playback record");
        fresh.episode = "第25集";
        live = WatchHistory.read(WatchHistory.upsert(raw, fresh));
        check(live.size() == 3 && live.get(0).cloudMedia.isEmpty(), "invented an owner for an uncovered episode");
        stored(live.get(1), first);
        stored(live.get(2), second);
        JSONObject plain = row(1, 41000);
        plain.remove("cloudMapping");
        JSONObject legacy = new JSONObject(plain.toString());
        legacy.remove("cloudMedia");
        List<WatchHistory.Entry> old = WatchHistory.read(new JSONArray().put(plain).put(legacy).toString());
        check(old.size() == 1 && ORIGINAL.equals(old.get(0).key()), "unmapped key changed");
        check(ORIGINAL.equals(WatchHistory.read(new JSONArray().put(legacy).toString()).get(0).key()), "v1 key changed");
        System.out.println(new JSONObject().put("assertions", assertions).put("visible", visible.size())
                .put("keptMs", kept.get(0).position).put("rewoundMs", changed.get(0).position));
    }
}
"""


def run(edition):
    project = ROOT / ("android-" + edition)
    history = project / "src/main/java/com/pilipala/marcomovie/WatchHistory.java"
    classes = project / "build/classes"
    if not (classes / "com/pilipala/marcomovie/Cms.class").exists():
        raise SystemExit(f"Build android-{edition} before running the history checks.")
    env_name = "MARCOMOVIE_ANDROID_JAR" if edition == "mobile" else "MARCOMOVIE_TV_ANDROID_JAR"
    fallback = ROOT / "tools" / ("android-35" if edition == "mobile" else "android-36") / "android.jar"
    with tempfile.TemporaryDirectory(prefix="al14-history-") as work:
        test = Path(work) / "ScopedHistoryChecks.java"
        test.write_text(CHECK, encoding="utf8")
        cp = os.pathsep.join(map(str, [work, project / "tests/lib/json-20240303.jar",
                                      classes, os.environ.get(env_name, fallback)]))
        projector = "MobileEpisodeScope.java" if edition == "mobile" else "TvSourceEdition.java"
        subprocess.run(["javac", "-encoding", "UTF-8", "-cp", cp, "-d", work,
                        history, history.with_name(projector), history.with_name("LibraryWire.java"), test], check=True)
        output = subprocess.check_output(["java", "-Dfile.encoding=UTF-8", "-cp", cp,
                                          "com.pilipala.marcomovie.ScopedHistoryChecks"], encoding="utf8")
        return json.loads(output)


if __name__ == "__main__":
    print(json.dumps({"basis": "Android WatchHistory host JVM, synthetic local rows",
                      "mobile": run("mobile"), "tv": run("tv")}))
