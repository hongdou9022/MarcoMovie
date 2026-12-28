package com.cloud.movie.tv;

import org.json.JSONArray;
import org.json.JSONObject;

final class TvSourceEditionChecks {
    private int total;
    private final JSONObject source = new JSONObject().put("status", "active");

    private void set(String range, String mode, String blocks, String corrections) {
        source.put("scope", new JSONObject(range));
        source.put(
                "mapping",
                new JSONObject()
                        .put("mode", mode)
                        .put("formatVersion", 1)
                        .put("segments", new JSONArray(blocks))
                        .put("exceptions", new JSONArray(corrections)));
    }

    private void verify(boolean result, String why) {
        if (!result) throw new AssertionError(why + " " + source);
        ++total;
    }

    private void play(String episode, String wanted, boolean mayReadOld) {
        JSONObject data = new JSONObject().put("id", "series").put("episode", episode);
        String wire = LibraryWire.episode(data);
        String resolved =
                TvSourceEdition.resolve(
                        source,
                        TvSourceEdition.sourceKey(data),
                        TvSourceEdition.canonical(episode, wire));
        verify(
                wanted.equals(resolved),
                episode + " projected to " + resolved + ", expected " + wanted);
        verify(TvSourceEdition.allowLegacy(source, episode) == mayReadOld, "legacy for " + episode);
        if (!resolved.isEmpty()) accept(resolved);
        if (mayReadOld) accept(wire);
    }

    private void accept(String... episodes) {
        for (String ep : episodes)
            verify(TvSourceEdition.covers(source, ep), "missing output " + ep);
    }

    private void reject(String... episodes) {
        for (String ep : episodes)
            verify(!TvSourceEdition.covers(source, ep), "unexpected output " + ep);
    }

    private void scenarios() {
        play("S02E05", "s02-e005", true);
        String interval = "{kind:'absolute',from:13,to:24}";
        set(
                interval,
                "linear",
                "[{season:2,first:1,from:13,to:18},{season:2,first:7,from:20,to:24}]",
                "[{from:'19',to:'sp-001'}]");
        play("13", "s02-e001", false);
        play("017", "s02-e005", false);
        play("19", "sp-001", false);
        play("第20集", "s02-e007", false);
        play("Episode 24", "s02-e011", false);
        play("12", "", false);
        play("25", "", false);
        play("S02E17", "", false);
        reject("ep-17", "s02-e012", "s01-e001", "s02e01");
        set(interval, "identity", "[]", "[{from:'017',to:'ep-14'}]");
        play("第17集", "ep-14", false);
        play("14", "", false);
        play("第13集", "ep-13", true);
        play("25", "", false);
        accept("13", "e024", "ep-15");
        reject("ep-12", "25", "d20261218-a");

        String season = "{kind:'season',season:2}";
        set(
                season,
                "linear",
                "[{season:2,first:5,from:2,to:7}]",
                "[{from:'s02-e008',to:'special'}]");
        play("S02E02", "s02-e005", false);
        play("第2季第7集", "s02-e010", false);
        play("S2E8", "special", false);
        play("第2集", "", false);
        play("S01E02", "", false);
        play("S02E01", "", false);
        reject("s02-e004", "s02-e011", "s01-e005");
        set(season, "identity", "[]", "[]");
        play("S02E02", "s02-e002", true);
        play("S02-E002", "s02-e002", false);
        play("第2集", "", false);
        play("S03E02", "", false);
        reject("ep-2", "s3e02");
        set(season, "explicit", "[]", "[{from:'s2e2',to:'sp-003'}]");
        play("S02E02", "sp-003", false);
        play("S02E03", "", false);
        reject("s02-e002", "s02-e003");
        set(season, "linear", "[{season:2,first:5,from:999999,to:1000000}]", "[]");
        play("S02E1000000", "s02-e006", false);
        play("S02E1000001", "", false);

        set(
                "{kind:'date',from:'20240201',to:'20240229'}",
                "date",
                "[]",
                "[{from:'20240229-a',to:'s01-e010'}]");
        play("2024年02月29日上", "s01-e010", false);
        play("20240229-b", "d20240229-b", false);
        play("20240230", "", false);
        play("20240131", "", false);
        reject("d20240230", "d20240229-unknown", "20240229", "d20240301");
        source.put("status", "disputed");
        play("20240229-a", "", false);
        reject("s01-e010", "d20240229-b");
    }

    public static void main(String[] args) {
        TvSourceEditionChecks checks = new TvSourceEditionChecks();
        checks.scenarios();
        System.out.println("PASS TV source edition " + checks.total + " assertions");
    }
}
