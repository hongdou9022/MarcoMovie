package com.cloud.movie.tv;

import org.json.*;

public final class LibraryWireChecks {
    static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) throws Exception {
        String id = args[0], line = LibraryWire.line("ct@mine@ct_test-library", "mine");
        check(line.equals("test-library"));
        check(LibraryWire.line("ct@mine@ct_test-library", "other").isEmpty());
        check(!LibraryWire.safe("https://invalid.example/private", 256));
        check(LibraryWire.seconds(90) == 90 && LibraryWire.seconds(60) == 60);
        JSONObject row =
                new JSONObject()
                        .put("id", "demo")
                        .put("title", "Test")
                        .put("episode", "第02集")
                        .put("position", 120000)
                        .put("duration", 2400000)
                        .put("poster", "private-poster")
                        .put("shareUrl", "private-path");
        String ep = LibraryWire.episode(row);
        check(ep.equals("ep-2") && ep.equals(LibraryWire.episode(row.put("episode", "第2集"))));
        check(ep.equals(LibraryWire.episode(new JSONObject().put("episode", "EP02"))));
        check(ep.equals(LibraryWire.episode(new JSONObject().put("episode", "Episode 02"))));
        check(ep.equals(LibraryWire.episode(new JSONObject().put("episode", "第02話"))));
        JSONObject opaque =
                new JSONObject().put("id", "101").put("episode", "Special 02").put("index", 1);
        String local = LibraryWire.episode(opaque);
        check(local.equals(LibraryWire.localEpisode("101", " Special 02 ", 1)));
        check(!local.equals(LibraryWire.localEpisode("101", "Special 01", 1)));
        check(!local.equals(LibraryWire.localEpisode("101", "Special 02", 0)));
        check(!local.equals(LibraryWire.localEpisode("102", "Special 02", 1)));
        JSONArray create = new JSONArray();
        LibraryWire.create(create, id, line, row);
        create.put(LibraryWire.op("favorite.add", id, 0));
        check(!create.toString().contains("private"));
        String session = LibraryWire.uuid();
        JSONObject tick = LibraryWire.play(id, "main", ep, row, null, 0, session, "tick");
        JSONObject take =
                LibraryWire.play(
                        id,
                        "main",
                        ep,
                        row.put("position", 0),
                        tick,
                        2,
                        LibraryWire.uuid(),
                        "takeover");
        check(take.getLong("positionMs") == 120000);
        JSONObject synced =
                new JSONObject(take.toString())
                        .put("progressId", LibraryWire.uuid())
                        .put("_rev", 3);
        JSONObject fromCard =
                new JSONObject()
                        .put("tvCheckpoint", LibraryWire.tvCheckpoint("tv-card", synced, 3));
        check(LibraryWire.tvCanResume("tv-card", synced, fromCard));
        check(!LibraryWire.tvCanResume("other-card", synced, fromCard));
        check(!LibraryWire.tvCanResume("tv-card", synced, new JSONObject()));
        check(
                !LibraryWire.tvCanResume(
                        "tv-card",
                        synced,
                        new JSONObject(fromCard.toString()).put("conflict", "previous")));
        check(
                !LibraryWire.tvCanResume(
                        "tv-card", synced, new JSONObject(fromCard.toString()).put("local", true)));
        check(
                !LibraryWire.tvCanResume(
                        "tv-card", new JSONObject(synced.toString()).put("_rev", 4), fromCard));
        check(
                !LibraryWire.tvCanResume(
                        "tv-card",
                        new JSONObject(synced.toString()).put("positionMs", 120001),
                        fromCard));
        check(
                !LibraryWire.tvCanResume(
                        "tv-card",
                        new JSONObject(synced.toString()).put("completed", true),
                        fromCard));
        check(
                !LibraryWire.tvCanResume(
                        "tv-card",
                        new JSONObject(synced.toString()).put("playSessionId", LibraryWire.uuid()),
                        fromCard));
        check(
                !LibraryWire.tvCanResume(
                        "tv-card",
                        new JSONObject(synced.toString()).put("progressId", LibraryWire.uuid()),
                        fromCard));
        JSONObject seek =
                LibraryWire.play(
                        id,
                        "main",
                        ep,
                        row.put("position", 90000),
                        take,
                        3,
                        take.getString("playSessionId"),
                        "seek");
        JSONObject done =
                LibraryWire.play(
                        id,
                        "main",
                        ep,
                        row.put("position", 2399500),
                        seek,
                        4,
                        take.getString("playSessionId"),
                        "tick");
        check(done.getString("type").equals("progress.complete"));
        JSONObject committed =
                new JSONObject()
                        .put("completed", true)
                        .put("durationMs", 3900040)
                        .put("positionMs", 3898605)
                        .put("playSessionId", "local")
                        .put("sourceId", "a")
                        .put("sourceRevision", 17);
        JSONObject shadow = new JSONObject().put("position", 3900040).put("duration", 3900040),
                origin = new JSONObject().put("sourceId", "a").put("_rev", 17),
                flag = new JSONObject();
        check(LibraryWire.isTerminalReplay(committed, shadow, "local", origin, flag));
        check(!LibraryWire.isTerminalReplay(committed, shadow, "other", origin, flag));
        check(
                !LibraryWire.isTerminalReplay(
                        committed, shadow, "local", origin, flag.put("seek", true)));
        flag.remove("seek");
        check(
                !LibraryWire.isTerminalReplay(
                        committed, shadow, "local", origin, flag.put("explicit", "restart")));
        flag.remove("explicit");
        check(
                !LibraryWire.isTerminalReplay(
                        committed, shadow, "local", origin.put("_rev", 18), flag));
        origin.put("_rev", 17);
        check(
                !LibraryWire.isTerminalReplay(
                        committed, shadow, "local", origin.put("sourceId", "b"), flag));
        origin.put("sourceId", "a");
        check(!LibraryWire.isTerminalReplay(committed, shadow, "local", null, flag));
        check(
                !LibraryWire.isTerminalReplay(
                        committed, shadow.put("duration", 3900041), "local", origin, flag));
        shadow.put("duration", 3900040);
        check(
                !LibraryWire.isTerminalReplay(
                        committed, shadow.put("position", 3897000), "local", origin, flag));
        shadow.put("position", 3900040);
        check(
                !LibraryWire.isTerminalReplay(
                        committed.put("completed", false), shadow, "local", origin, flag));
        committed.put("completed", true);
        committed.remove("sourceId");
        check(LibraryWire.isTerminalReplay(committed, shadow, "local", null, flag));
        System.out.println(
                new JSONArray()
                        .put(LibraryWire.batch(0, 1, create))
                        .put(LibraryWire.batch(1, 2, new JSONArray().put(tick)))
                        .put(LibraryWire.batch(2, 1, new JSONArray().put(take)))
                        .put(LibraryWire.batch(3, 2, new JSONArray().put(seek)))
                        .put(LibraryWire.batch(4, 3, new JSONArray().put(done))));
    }
}
