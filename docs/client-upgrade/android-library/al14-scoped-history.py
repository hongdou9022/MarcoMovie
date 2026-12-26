"""Recompile each real WatchHistory against its own Android build and exercise local history."""
import json
from pathlib import Path
from al14_android import AndroidProject, evidence
import subprocess
import tempfile

CHECK = r"""
package PACKAGE;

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

    static Cms.Config catalog() throws Exception {
        JSONObject other = new JSONObject().put("name", "Same label").put("key", "ct_other")
                .put("type", 1).put("api", "https://other.invalid/list");
        JSONObject chosen = new JSONObject().put("name", "Same label").put("key", "ct_current")
                .put("type", 1).put("api", "https://chosen.invalid/list")
                .put("ctAlternates", new JSONArray().put("ct_old").put("ct_older"));
        return Cms.parseConfig(new JSONObject().put("sites", new JSONArray().put(other).put(chosen)).toString(),
                "https://fixture.invalid/config");
    }

    static Cms.Site restore(Cms.Config cfg, String key) {
        return CatalogScreen.findSiteForHistory(HISTORY_SITES, key);
    }

    static JSONObject plain(String site, int ms) throws Exception {
        return new JSONObject().put("site", site).put("title", "Same title").put("id", "v42")
                .put("episode", "EP1").put("position", ms).put("updated", 1800000000000L + ms);
    }

    static JSONObject managedRoutes() throws Exception {
        int start = assertions;
        String ownerA = String.join("", Collections.nCopies(64, "a"));
        String ownerB = String.join("", Collections.nCopies(64, "b"));
        String prefixA = "ct@" + ownerA + "@", prefixB = "ct@" + ownerB + "@";
        Cms.Config a = catalog(), b = catalog();
        Cms.Site other = a.sites.get(0), active = a.sites.get(1);
        check(other.name.equals(active.name) && !other.api.equals(active.api), "fixture must have distinct providers");
        check(active.alternateKeys.length == 2 && other.alternateKeys.length == 0, "ctAlternates parsing");
        check(!CloudTvManagedSites.matchesPublished(active, "ct_old")
                && !CloudTvManagedSites.matchesStored(active, prefixA + "ct_old"), "unregistered alias acquired authority");
        for (Cms.Site site : a.sites) CloudTvManagedSites.remember(ownerA, site, 5);
        for (Cms.Site site : b.sites) CloudTvManagedSites.remember(ownerB, site, 6);
        check(CloudTvManagedSites.matchesPublished(active, "ct_current")
                && CloudTvManagedSites.matchesPublished(active, "ct_old")
                && CloudTvManagedSites.matchesPublished(active, "ct_older"), "published key and both alternates");
        check(!CloudTvManagedSites.matchesPublished(other, "ct_old")
                && !CloudTvManagedSites.matchesPublished(active, prefixA + "ct_old"), "published keys are not history ids");
        check(CloudTvManagedSites.matchesStored(active, prefixA + "ct_current")
                && CloudTvManagedSites.matchesStored(active, prefixA + "ct_old")
                && !CloudTvManagedSites.matchesStored(active, "ct_old"), "stored alias requires its owner");
        check(!CloudTvManagedSites.matchesStored(active, prefixB + "ct_current")
                && !CloudTvManagedSites.matchesStored(active, prefixB + "ct_old"), "foreign account accepted");
        check(restore(a, prefixA + "ct_old") == active && restore(a, prefixA + "ct_older") == active,
                "restore the second same-name provider by alias");
        check(restore(a, prefixA + "ct_other") == other && restore(a, prefixA + "ct_removed") == null,
                "exact source and retired source");
        check(restore(b, prefixA + "ct_old") == null && restore(b, active.key) == null
                && restore(b, prefixB + "ct_old") == b.sites.get(1), "cross-account restore");
        CloudTvManagedSites.remember(ownerB, active, 6);
        check(restore(a, prefixA + "ct_old") == active && !CloudTvManagedSites.matchesStored(active, prefixB + "ct_old"),
                "same instance was reassigned to a different account");
        JSONObject old = plain(prefixA + "ct_old", 42000);
        String rows = new JSONArray().put(old).put(plain(other.key, 25000))
                .put(plain(prefixB + "ct_old", 11000)).toString();
        List<WatchHistory.Entry> history = WatchHistory.read(rows);
        check(history.size() == 3 && WatchHistory.collapseCrossDeviceDuplicates(history, a.sites).size() == 3,
                "one VOD id and title on different accounts or providers must not collapse");
        check(restore(a, history.get(0).site) == active && history.get(0).position == 42000,
                "old source resume position lost");
        check(WatchHistory.matchingDuplicateKeys(history, history.get(0), a.sites)
                .equals(Collections.singletonList(history.get(0).key())), "removal crossed title or owner");
        String pair = new JSONArray().put(old).put(plain(active.key, 64000)).toString();
        List<WatchHistory.Entry> pairRows = WatchHistory.read(pair);
        List<WatchHistory.Entry> cards = WatchHistory.collapseCrossDeviceDuplicates(pairRows, a.sites);
        int pairCards = cards.size();
        check(pairCards == 1 && cards.get(0).position == 64000, "old and current routes should display the newer position");
        check(WatchHistory.matchingDuplicateKeys(pairRows, pairRows.get(0), a.sites).size() == 2,
                "the old and current rows must remain addressable as a group");
        return new JSONObject().put("assertions", assertions-start).put("restoredMs", history.get(0).position)
                .put("sameTitleDistinctSources", history.size()).put("oldAndCurrentCards", pairCards);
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
                .put("keptMs", kept.get(0).position).put("rewoundMs", changed.get(0).position)
                .put("managedRoutes", managedRoutes()));
    }
}
"""


def run(edition):
    project = AndroidProject(edition)
    history = project.source / "WatchHistory.java"
    with tempfile.TemporaryDirectory(prefix="al14-history-") as work:
        test = Path(work) / "ScopedHistoryChecks.java"
        sites = "cfg.sites" if edition == "mobile" else "cfg"
        test.write_text(CHECK.replace("PACKAGE", project.package).replace("HISTORY_SITES", sites), encoding="utf8")
        cp = project.classpath(work)
        projector = "MobileEpisodeScope.java" if edition == "mobile" else "TvSourceEdition.java"
        subprocess.run(["javac", "-encoding", "UTF-8", "-cp", cp, "-d", work,
                        history, history.with_name(projector), history.with_name("LibraryWire.java"),
                        history.with_name("CloudTvManagedSites.java"), test], check=True)
        output = subprocess.check_output(["java", "-Dfile.encoding=UTF-8", "-cp", cp,
                                          project.package + ".ScopedHistoryChecks"], encoding="utf8")
        return json.loads(output)


if __name__ == "__main__":
    report = {"basis": "Android WatchHistory host JVM, synthetic local rows",
              "mobile": run("mobile"), "tv": run("tv")}
    evidence("scoped-history.json").write_text(json.dumps(report, indent=2), encoding="utf8")
    print(json.dumps(report))
