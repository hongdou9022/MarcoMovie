package com.cloud.movie;

import org.json.JSONArray;
import org.json.JSONObject;

final class MobileEpisodeScopeChecks {
    private static int checks;

    private static JSONObject source(
            String scope, String mode, String segments, String exceptions) {
        JSONObject mapping =
                new JSONObject()
                        .put("formatVersion", 1)
                        .put("mode", mode)
                        .put("segments", new JSONArray(segments))
                        .put("exceptions", new JSONArray(exceptions));
        return new JSONObject()
                .put("scope", new JSONObject(scope))
                .put("mapping", mapping)
                .put("status", "active");
    }

    private static void expect(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
        checks++;
    }

    private static void route(JSONObject src, String name, String expected, boolean legacy) {
        JSONObject row = new JSONObject().put("episode", name).put("id", "v42").put("index", 7);
        String old = LibraryWire.episode(row);
        String actual =
                MobileEpisodeScope.target(
                        src,
                        MobileEpisodeScope.coordinate(row),
                        MobileEpisodeScope.nice(name, old));
        expect(expected.equals(actual), name + " expected " + expected + ", got " + actual);
        expect(legacy == MobileEpisodeScope.allowLegacy(src, name), "legacy " + name);
        if (!actual.isEmpty()) expect(MobileEpisodeScope.covers(src, actual), "reverse " + actual);
        if (legacy) expect(MobileEpisodeScope.covers(src, old), "legacy coverage " + old);
    }

    public static void main(String[] args) {
        String s2 = "{kind:'season',season:2}";
        JSONObject numbered =
                source(
                        s2,
                        "linear",
                        "[{from:1,to:6,season:2,first:3}]",
                        "[{from:'s02-e009',to:'sp-001'}]");
        route(numbered, "第2季第5集", "s02-e007", false);
        route(numbered, "S02E06", "s02-e008", false);
        route(numbered, "S02E07", "", false);
        route(numbered, "S02E09", "sp-001", false);
        route(numbered, "S01E05", "", false);
        route(numbered, "第5集", "", false);
        expect(!MobileEpisodeScope.covers(numbered, "s02-e002"), "before first target");
        expect(
                !MobileEpisodeScope.covers(numbered, "s02e05"),
                "compact key outside linear outputs");
        expect(!MobileEpisodeScope.covers(numbered, "s01-e005"), "wrong target season");

        JSONObject oldKeys = source(s2, "identity", "[]", "[]");
        route(oldKeys, "S02E05", "s02-e005", true);
        route(oldKeys, "第2季第5集", "s02-e005", false);
        route(oldKeys, "第5集", "", false);
        route(oldKeys, "S03E05", "", false);
        expect(!MobileEpisodeScope.covers(oldKeys, "ep-5"), "seasonless progress");

        String abs = "{kind:'absolute',from:13,to:24}";
        JSONObject split = source(abs, "linear", "[{from:13,to:24,season:2,first:1}]", "[]");
        route(split, "Episode 13", "s02-e001", false);
        route(split, "第17集", "s02-e005", false);
        route(split, "24", "s02-e012", false);
        route(split, "25", "", false);
        route(split, "第12集", "", false);
        expect(!MobileEpisodeScope.covers(split, "s02-e013"), "outside target interval");
        expect(!MobileEpisodeScope.covers(split, "ep-17"), "upstream is not a canonical episode");
        JSONObject fixed = source(abs, "identity", "[]", "[{from:'17',to:'ep-18'}]");
        route(fixed, "17", "ep-18", false);
        route(fixed, "18", "", false);
        route(fixed, "19", "ep-19", true);
        route(fixed, "25", "", false);
        expect(MobileEpisodeScope.covers(fixed, "e013"), "old absolute key");
        JSONObject whole = source("{kind:'whole'}", "identity", "[]", "[{from:'5',to:'ep-17'}]");
        route(whole, "第17集", "", false);
        route(whole, "5", "ep-17", false);
        JSONObject explicit = source(abs, "explicit", "[]", "[{from:'17',to:'s02-e005'}]");
        route(explicit, "017", "s02-e005", false);
        route(explicit, "16", "", false);
        expect(!MobileEpisodeScope.covers(explicit, "ep-16"), "unmapped input");
        explicit.put("status", "disputed");
        route(explicit, "17", "", false);
        expect(!MobileEpisodeScope.covers(explicit, "s02-e005"), "frozen source");

        JSONObject dates =
                source(
                        "{kind:'date',from:'20260101',to:'20261231'}",
                        "date",
                        "[]",
                        "[{from:'20261218-b',to:'special-b'}]");
        route(dates, "20261218-a", "d20261218-a", false);
        route(dates, "2026年12月18日下", "special-b", false);
        route(dates, "20260229", "", false);
        route(dates, "20270101", "", false);
        expect(!MobileEpisodeScope.covers(dates, "d20260229"), "non-leap February");
        expect(!MobileEpisodeScope.covers(dates, "d20261218-unverified"), "unknown date part");
        route(new JSONObject(), "S02E05", "s02-e005", true);
        System.out.println("PASS mobile episode scope " + checks + " assertions");
    }
}
