package com.cloud.movie;

import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONObject;

public final class MobileSourceEditorChecks {
    private static int checks;

    private static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
        checks++;
    }

    private interface Action {
        void run() throws Exception;
    }

    private static void reject(Action action, String name) throws Exception {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            checks++;
            return;
        }
        throw new AssertionError("unexpected success: " + name);
    }

    private static JSONObject media(String id, int season) throws Exception {
        return new JSONObject()
                .put("mediaId", id)
                .put("_rev", 2)
                .put("season", season)
                .put("title", "Private title");
    }

    private static JSONObject bound(JSONObject part, String id) throws Exception {
        return new JSONObject(part.toString())
                .put("editionId", "main")
                .put("_rev", 6)
                .put("sourceId", id);
    }

    private static String target(JSONObject src, String name) throws Exception {
        JSONObject row = new JSONObject().put("episode", name);
        return MobileEpisodeScope.target(
                src,
                MobileEpisodeScope.coordinate(row),
                MobileEpisodeScope.nice(name, LibraryWire.episode(row)));
    }

    public static void main(String[] args) throws Exception {
        JSONObject one = media("first", 1), two = media("second", 2);
        JSONObject src =
                new JSONObject()
                        .put("mediaId", "first")
                        .put("sourceId", "orig")
                        .put("_rev", 4)
                        .put("editionId", "main")
                        .put("lineId", "line")
                        .put("vodId", "local")
                        .put("status", "active");
        JSONObject[] targets = {one, two};
        String[] ranges = {"1-12 1 1", "13-24 2 1"};
        JSONObject split = MobileSourceRules.split(src, targets, "absolute", ranges);
        JSONArray parts = split.getJSONArray("parts");
        check(
                "source.split".equals(split.getString("type"))
                        && split.getLong("baseRevision") == 4
                        && parts.length() == 2,
                "split shape");
        check(
                !split.toString().contains("Private")
                        && !split.toString().contains("local")
                        && !split.toString().contains("_rev"),
                "no device fields");
        check(
                MobileSourceRules.current(split, src, Arrays.asList(targets), 4),
                "unchanged after offline");
        check(
                !MobileSourceRules.current(
                        split,
                        src,
                        Arrays.asList(one, new JSONObject(two.toString()).put("_rev", 5)),
                        6),
                "target changed offline");
        check(
                !MobileSourceRules.current(
                        split,
                        new JSONObject(src.toString()).put("_rev", 5),
                        Arrays.asList(targets),
                        6),
                "source changed offline");
        check(
                !MobileSourceRules.current(split, null, Arrays.asList(targets), 6),
                "unbound while offline");
        check(
                !MobileSourceRules.current(split, src, Arrays.asList(one, null), 6),
                "media removed while offline");
        check(
                !MobileSourceRules.current(split, src, Arrays.asList(targets), 3),
                "snapshot behind edit");
        JSONObject s1 = bound(parts.getJSONObject(0), "orig"),
                s2 = bound(parts.getJSONObject(1), "new");
        check(target(s1, "第12集").equals("s01-e012") && target(s1, "第13集").isEmpty(), "first range");
        check(
                target(s2, "第17集").equals("s02-e005") && target(s2, "第25集").isEmpty(),
                "second range");
        JSONObject map = MobileSourceRules.map(s2, two, "13-16 2 1\n18-24 2 6", "17 s02-e005");
        check(
                "source.map".equals(map.getString("type"))
                        && map.getLong("mediaRevision") == 2
                        && map.getLong("baseRevision") == 6,
                "map shape");
        check(
                MobileSourceRules.current(map, s2, Arrays.asList(two), 9),
                "unrelated changes allowed");
        check(!MobileSourceRules.current(map, s2, Arrays.asList(one), 9), "source owner changed");
        JSONObject projected =
                new JSONObject(s2.toString()).put("mapping", map.getJSONObject("mapping"));
        check(
                target(projected, "第17集").equals("s02-e005")
                        && target(projected, "第18集").equals("s02-e006"),
                "segment and exception");
        JSONObject explicit = MobileSourceRules.map(s2, two, "", "17 s02-e005");
        projected.put("mapping", explicit.getJSONObject("mapping"));
        check(
                target(projected, "第17集").equals("s02-e005") && target(projected, "第18集").isEmpty(),
                "no extrapolation");
        check(
                "identity"
                        .equals(
                                MobileSourceRules.map(s2, two, "", "")
                                        .getJSONObject("mapping")
                                        .getString("mode")),
                "reset");
        JSONObject dates =
                MobileSourceRules.split(
                        src,
                        targets,
                        "date",
                        new String[] {"20250101-20251231", "20260101-20261231"});
        JSONObject date = bound(dates.getJSONArray("parts").getJSONObject(1), "day");
        date.put(
                "mapping",
                MobileSourceRules.map(date, two, "", "20261218-a s02-e008\n20261218-b s02-e009")
                        .getJSONObject("mapping"));
        check(
                target(date, "2026年12月18日上").equals("s02-e008")
                        && target(date, "2026年12月18日下").equals("s02-e009"),
                "date parts");
        check(target(date, "2026年12月19日上").isEmpty(), "unverified date");
        JSONObject seasons =
                MobileSourceRules.split(src, targets, "season", new String[] {"1", "2"});
        JSONObject season = bound(seasons.getJSONArray("parts").getJSONObject(1), "season");
        check(
                target(season, "S02E01").equals("s02-e001") && target(season, "第1集").isEmpty(),
                "season must be explicit");
        season.put(
                "mapping",
                MobileSourceRules.map(season, two, "2-8 2 4", "s02-e001 s02-e002")
                        .getJSONObject("mapping"));
        check(
                target(season, "S02E01").equals("s02-e002")
                        && target(season, "S02E08").equals("s02-e010"),
                "season exception and linear");
        reject(
                () ->
                        MobileSourceRules.split(
                                src, targets, "absolute", new String[] {"1-13 1 1", "13-24 2 1"}),
                "overlap");
        reject(
                () -> MobileSourceRules.split(src, targets, "season", new String[] {"1", "1"}),
                "season mismatch");
        reject(
                () ->
                        MobileSourceRules.split(
                                src,
                                targets,
                                "date",
                                new String[] {"20250229-20251231", "20261201-20261231"}),
                "invalid day");
        reject(
                () ->
                        MobileSourceRules.split(
                                src,
                                new JSONObject[] {one, one},
                                "absolute",
                                new String[] {"1-12 1 1", "13-24 1 13"}),
                "original media twice");
        reject(() -> MobileSourceRules.split(s2, targets, "absolute", ranges), "out of old scope");
        reject(
                () ->
                        MobileSourceRules.split(
                                new JSONObject(src.toString()).put("editionId", "director"),
                                targets,
                                "absolute",
                                ranges),
                "edition missing");
        reject(
                () ->
                        MobileSourceRules.map(
                                new JSONObject(src.toString()).put("status", "disputed"),
                                one,
                                "",
                                ""),
                "disputed");
        reject(() -> MobileSourceRules.map(s2, two, "12-18 2 1", ""), "segment outside scope");
        reject(
                () -> MobileSourceRules.map(s2, two, "13-18 2 1\n19-24 2 6", ""),
                "duplicate canonical episode");
        reject(
                () -> MobileSourceRules.map(s2, two, "13-24 2 1", "24 s02-e024"),
                "origin collision");
        reject(
                () -> MobileSourceRules.map(s2, two, "13-22 2 1", "23 s02-e002"),
                "target collision");
        reject(() -> MobileSourceRules.map(s2, two, "13-22 1 1", ""), "season drift");
        reject(
                () -> MobileSourceRules.map(s2, two, "", "17 s02-e001\n18 s02-e001"),
                "duplicate exception");
        reject(() -> MobileSourceRules.map(s2, two, "", "17 18\n18 17"), "cycle");
        reject(
                () -> MobileSourceRules.map(date, two, "", "20260230-a s02-e008"),
                "invalid day in exception");
        reject(() -> MobileSourceRules.map(date, two, "", "20270220-a s02-e008"), "outside date");
        reject(
                () -> MobileSourceRules.map(season, two, "2-8 2 2", "s02-e003 s02-e009"),
                "season origin collision");
        reject(() -> MobileSourceRules.map(src, one, "", "17 https://example.invalid"), "no URL");
        StringBuilder seg = new StringBuilder(),
                ex = new StringBuilder(),
                large = new StringBuilder();
        for (int i = 1; i <= 17; i++) {
            if (i <= 9) seg.append(i + "-" + i + " 1 " + i + "\n");
            ex.append(i + " ep-" + i + "\n");
            if (i <= 16)
                large.append(
                        "source"
                                + i
                                + "-abcdefghijklmnopqrstuvwxyz012345678901234567890123456789012345 "
                                + "target"
                                + i
                                + "-abcdefghijklmnopqrstuvwxyz012345678901234567890123456789012345\n");
        }
        reject(() -> MobileSourceRules.map(src, one, seg.toString(), ""), "segment count");
        reject(() -> MobileSourceRules.map(src, one, "", ex.toString()), "exception count");
        reject(() -> MobileSourceRules.map(src, one, "", large.toString()), "byte budget");
        System.out.println("MobileSourceEditorChecks passed: " + checks);
    }
}
