package com.cloud.movie.tv;

import org.json.JSONArray;
import org.json.JSONObject;

final class TvSourceEditChecks {
    interface Check {
        void run() throws Exception;
    }

    private static int count;

    static void check(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
        count++;
    }

    static void rejected(Check check, String why) throws Exception {
        try {
            check.run();
        } catch (IllegalArgumentException | ViewingLibrary.IdentityHold expected) {
            count++;
            return;
        }
        throw new AssertionError(why);
    }

    static JSONObject exception(String from, String to) {
        return new JSONObject().put("from", from).put("to", to);
    }

    static JSONObject media(int season) {
        return new JSONObject()
                .put("_rev", season)
                .put("mediaId", LibraryWire.uuid())
                .put("season", season)
                .put("title", "试验剧")
                .put("mediaType", "series");
    }

    static JSONObject copy(JSONObject v) {
        return new JSONObject(v.toString());
    }

    public static void main(String[] args) throws Exception {
        JSONObject m1 = media(1), m2 = media(2);
        JSONObject src =
                new JSONObject()
                        .put("sourceId", LibraryWire.uuid())
                        .put("mediaId", m1.get("mediaId"))
                        .put("lineId", "line")
                        .put("vodId", "v42")
                        .put("editionId", "main")
                        .put("_rev", 4);
        JSONObject a =
                TvSourceEdit.part(
                        m1, TvSourceEdit.absolute(1, 12), TvSourceEdit.linear(1, 12, 1, 1));
        JSONObject b =
                TvSourceEdit.part(
                        m2, TvSourceEdit.absolute(13, 24), TvSourceEdit.linear(13, 24, 2, 1));
        JSONArray parts = new JSONArray().put(a).put(b);
        JSONObject split = TvSourceEdit.split(src, 6, parts);
        check(
                split.getString("type").equals("source.split")
                        && split.getLong("baseRevision") == 4
                        && split.getLong("observedRevision") == 6
                        && !split.has("mediaRevision"),
                "split baseline");
        check(
                split.getJSONArray("parts").getJSONObject(1).getLong("mediaRevision") == 2
                        && !split.toString().contains("title")
                        && !split.toString().contains("_rev"),
                "no local profile");
        check(TvSourceEdition.resolve(b, "17", "ep-17").equals("s02-e005"), "absolute round trip");
        check(
                TvSourceEdition.resolve(a, "17", "ep-17").isEmpty()
                        && TvSourceEdition.resolve(b, "25", "ep-25").isEmpty(),
                "outside both sides");
        rejected(() -> TvSourceEdit.split(src, 6, new JSONArray().put(a)), "single part");
        rejected(
                () -> TvSourceEdit.split(src, 6, new JSONArray().put(b).put(b)), "duplicate owner");
        rejected(
                () -> TvSourceEdit.split(copy(src).put("mediaId", LibraryWire.uuid()), 6, parts),
                "lost owner");
        rejected(
                () ->
                        TvSourceEdit.split(
                                copy(src).put("scope", TvSourceEdit.absolute(1, 18)), 6, parts),
                "expand");
        rejected(
                () -> TvSourceEdit.split(copy(src).put("status", "disputed"), 6, parts),
                "disputed");
        rejected(() -> TvSourceEdit.split(src, 3, parts), "future revision");
        rejected(
                () ->
                        TvSourceEdit.split(
                                src,
                                6,
                                new JSONArray()
                                        .put(a)
                                        .put(copy(b).put("scope", TvSourceEdit.absolute(12, 24)))),
                "inclusive overlap");
        rejected(
                () ->
                        TvSourceEdit.part(
                                m1, TvSourceEdit.absolute(1, 12), TvSourceEdit.linear(1, 13, 1, 1)),
                "outside");
        rejected(
                () ->
                        TvSourceEdit.part(
                                m1, TvSourceEdit.absolute(1, 12), TvSourceEdit.linear(1, 12, 2, 1)),
                "wrong season");
        JSONObject rule = TvSourceEdit.linear(1, 4, 1, 1);
        rule.getJSONArray("exceptions").put(exception("7", "sp-001"));
        JSONObject op = TvSourceEdit.map(src, m1, 6, rule);
        check(
                op.getString("type").equals("source.map")
                        && op.getLong("mediaRevision") == 1
                        && op.getJSONArray("evidence").getString(0).equals("manual"),
                "map baseline");
        check(
                "sp-001".equals(TvSourceEdition.resolve(op, "7", "ep-7"))
                        && TvSourceEdition.resolve(op, "5", "ep-5").isEmpty(),
                "explicit gap");
        rejected(() -> TvSourceEdit.map(src, m2, 6, rule), "wrong media");
        rejected(
                () ->
                        TvSourceEdit.map(
                                src,
                                m1,
                                6,
                                copy(rule)
                                        .put(
                                                "exceptions",
                                                new JSONArray().put(exception("2", "sp-002")))),
                "segment input collision");
        rejected(
                () ->
                        TvSourceEdit.map(
                                src,
                                m1,
                                6,
                                copy(rule)
                                        .put(
                                                "exceptions",
                                                new JSONArray().put(exception("5", "s01-e002")))),
                "segment output collision");
        rejected(
                () ->
                        TvSourceEdit.map(
                                src,
                                m1,
                                6,
                                copy(rule)
                                        .put(
                                                "exceptions",
                                                new JSONArray()
                                                        .put(exception("5", "9"))
                                                        .put(exception("9", "5")))),
                "cycle");
        rejected(
                () ->
                        TvSourceEdit.map(
                                src,
                                m1,
                                6,
                                copy(rule)
                                        .put(
                                                "exceptions",
                                                new JSONArray()
                                                        .put(exception("5", "sp-001"))
                                                        .put(exception("6", "sp-001")))),
                "duplicate target");
        rejected(
                () ->
                        TvSourceEdit.map(
                                src,
                                m1,
                                6,
                                copy(rule)
                                        .put(
                                                "exceptions",
                                                new JSONArray()
                                                        .put(
                                                                exception(
                                                                        "https://example.com",
                                                                        "sp-001")))),
                "unsafe key");
        JSONArray many = new JSONArray();
        String pad = "abcdefghijklmnopqrstuvwxyzabcdefghijklmnopqrstuvwxyz";
        for (int i = 0; i < 16; i++) many.put(exception(pad + i, pad + "-to-" + i));
        rejected(
                () -> TvSourceEdit.map(src, m1, 6, copy(rule).put("exceptions", many)),
                "extra bytes");
        many.put(exception("extra", "another"));
        rejected(
                () -> TvSourceEdit.map(src, m1, 6, copy(rule).put("exceptions", many)),
                "exception quota");
        check(!TvSourceEdit.eligible(m1, m2, "cut"), "unknown edition");
        check(
                !TvSourceEdit.eligible(
                        copy(m1).put("externalIds", new JSONObject().put("tmdb", "a")),
                        copy(m2).put("externalIds", new JSONObject().put("tmdb", "b")),
                        "main"),
                "conflicting strong IDs");
        JSONObject season = new JSONObject().put("kind", "season").put("season", 2);
        JSONObject sp = TvSourceEdit.part(m2, season, TvSourceEdit.linear(3, 7, 2, 1));
        check(
                TvSourceEdition.resolve(sp, "s02-e005", "").equals("s02-e003")
                        && TvSourceEdition.resolve(sp, "5", "").isEmpty(),
                "no implicit season");
        JSONObject date =
                new JSONObject().put("kind", "date").put("from", "20261201").put("to", "20261231");
        JSONObject explicit =
                TvSourceEdit.mapping(
                        "explicit",
                        new JSONArray(),
                        new JSONArray()
                                .put(exception("20261218-a", "s02-e008"))
                                .put(exception("20261218-b", "s02-e009")));
        JSONObject d = TvSourceEdit.part(m2, date, explicit);
        check(
                TvSourceEdition.resolve(d, "d20261218-a", "").equals("s02-e008")
                        && TvSourceEdition.resolve(d, "d20261218-b", "").equals("s02-e009"),
                "date parts");
        rejected(
                () -> TvSourceEdit.part(m2, copy(date).put("from", "20260229"), explicit),
                "invalid date");
        rejected(
                () -> TvSourceEdit.part(m2, copy(date).put("to", "20261217"), explicit),
                "date outside");
        rejected(() -> TvSourceEdit.number("1000001"), "wire upper limit");
        check(TvSourceEdit.number("1000000") == 1000000, "inclusive upper limit");
        ViewingLibrary queue = new ViewingLibrary(src, m1, m2);
        JSONObject request = queue.request(copy(split));
        check(
                request.getInt("schemaVersion") == 2
                        && request.getLong("cursor") == 11
                        && request.getJSONArray("operations").length() == 1
                        && request.getJSONArray("operations").getJSONObject(0).similar(split),
                "split isolated after unrelated delta");
        check(
                queue.request(copy(op)).getJSONArray("operations").getJSONObject(0).similar(op),
                "map roundtrip");
        queue.excluded = true;
        rejected(() -> queue.request(copy(split)), "local freeze");
        queue.excluded = false;
        queue.wireVersion = 1;
        rejected(() -> queue.request(copy(op)), "v1");
        queue.wireVersion = 2;
        m2.put("_rev", 7);
        rejected(() -> queue.request(copy(split)), "updated target");
        m1.put("_rev", 8);
        rejected(() -> queue.request(copy(op)), "updated owner");
        src.put("_rev", 9);
        rejected(() -> queue.request(copy(split)), "updated source");
        TvScopedFavoriteChecks.run();
        System.out.println(
                "PASS " + count + " TV source editing, outbox and scoped favorite checks");
    }
}
