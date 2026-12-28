package com.cloud.movie.schedule;

import android.content.SharedPreferences;
import com.cloud.movie.schedule.SeriesSchedule.Entry;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/** Exercises the same journal implementation used by both Android clients. */
public final class SeriesScheduleChecks {
    private static int passed;

    private static void check(boolean result, String message) {
        if (!result) throw new AssertionError(message);
        passed++;
    }

    private static Entry linked(String title, int days) {
        return new Entry(title, days, "2026", "ct_fixture", "vod-1");
    }

    private static JSONObject row(String title, int days) {
        return new JSONObject().put("title", title).put("days", days);
    }

    private static JSONObject find(JSONArray items, String title) {
        for (int i = 0; i < items.length(); i++) {
            JSONObject r = items.getJSONObject(i);
            if (title.equals(r.getString("title"))) return r;
        }
        return null;
    }

    // Mirrors the server's ETag/304 and If-Match/412 contract, copying the payload on each write.
    private static final class Server implements SeriesSchedule.Transport {
        long revision;
        int reads, writes;
        JSONArray items = new JSONArray();

        void publish(JSONArray next) {
            revision++;
            items = new JSONArray(next.toString());
        }

        @Override
        public JSONObject exchange(JSONObject body, long expected) throws Exception {
            if (body == null) {
                reads++;
                if (expected == revision) return null;
            } else {
                if (expected != revision) throw new SeriesSchedule.Stale();
                writes++;
                check(body.length() == 1 && body.has("items"), "only items in request envelope");
                JSONArray update = body.getJSONArray("items");
                check(update.length() <= SeriesSchedule.MAX, "no oversize request");
                Set<String> allowed =
                        new HashSet<>(Arrays.asList("title", "days", "year", "site", "vod"));
                for (int i = 0; i < update.length(); i++) {
                    JSONObject r = update.getJSONObject(i);
                    check(
                            allowed.containsAll(r.keySet())
                                    && r.has("title")
                                    && r.has("days")
                                    && r.has("site") == r.has("vod"),
                            "wire fields must be explicitly allowed");
                }
                publish(update);
            }
            return new JSONObject()
                    .put("revision", revision)
                    .put("items", new JSONArray(items.toString()));
        }
    }

    private static void masksAndPrivacy() throws Exception {
        Entry a = linked("  星河  ", 1 | 4 | 64);
        check(
                "星河".equals(a.title) && a.on(1) && a.on(3) && a.on(7) && !a.on(2),
                "Monday, Wednesday and Sunday have distinct bits");
        check("周一、周三、周日".equals(a.when()), "calendar order");
        check(
                "周一".equals(linked("甲", 1).when()) && "周日".equals(linked("乙", 64).when()),
                "week boundaries");
        Entry unknown = new Entry("未排期", 0, "TBD", "local", "local-file");
        check("未定档".equals(unknown.when()) && unknown.on(0) && !unknown.on(7), "unannounced");
        check("每天".equals(linked("剧", 127).when()), "all seven days");
        check(
                !linked("剧", -1).valid()
                        && !linked("剧", 128).valid()
                        && !linked("片名\n私有", 1).valid()
                        && !linked("   ", 2).valid(),
                "reject invalid entries");
        SharedPreferences first = new SharedPreferences(), second = new SharedPreferences();
        SeriesSchedule phone = new SeriesSchedule(first), other = new SeriesSchedule(second);
        Server remote = new Server();
        check(phone.save(null, a) && phone.save(null, unknown), "create");
        check(!phone.save(null, a) && !phone.save(unknown.title, a), "collision is atomic");
        check(
                phone.save(null, new Entry("本地", 2, null, "ct_fixture", "/private/file")),
                "unlinked");
        phone.observe(a, 8, false);
        phone.observe(a, 11, false);
        check(
                phone.checked(a) > 0 && phone.updates(a).contains("新 3 集"),
                "local new-episode badge");
        check(
                other.list().isEmpty() && !other.pending() && other.checked(a) == 0,
                "account isolation");
        check(new SeriesSchedule(first).pending(), "journal survives restart");
        phone.sync(remote);
        JSONObject visible = find(remote.items, a.title);
        check(
                visible.length() == 5
                        && "2026".equals(visible.getString("year"))
                        && visible.getInt("days") == 69
                        && a.site.equals(visible.getString("site"))
                        && a.vod.equals(visible.getString("vod")),
                "public binding and schedule only");
        check(
                find(remote.items, unknown.title).length() == 2
                        && find(remote.items, "本地").length() == 2,
                "strip local identifiers and invalid years");
        SeriesSchedule tv = new SeriesSchedule(new SharedPreferences());
        tv.sync(remote);
        check(
                tv.list().size() == 3 && tv.checked(a) == 0 && "待检查".equals(tv.updates(a)),
                "fresh client only receives schedule, no check time, read marker or episode count");
        phone.observe(a, 11, true);
        check(!phone.pending() && !phone.updates(a).contains("新 "), "marking viewed stays local");
        phone.sync(remote);
        check(remote.writes == 1 && remote.reads == 3, "304 without edits avoids PATCH");
        check(
                linked("　剧名　", 1).title.equals("剧名"),
                "full-width whitespace normalizes at the client");
        check(tv.replace(a, linked(a.title, 3)), "TV edits weekdays");
        tv.sync(remote);
        phone.sync(remote);
        check(
                !phone.replace(a, null) && phone.checked(a) > 0,
                "stale editor cannot remove new weekdays");
        check(tv.replace(tv.find(a.title), null), "delete new version");
        tv.sync(remote);
        phone.sync(remote);
        check(
                phone.find(a.title) == null && phone.checked(a) == 0,
                "remote removal forgets local check state");
    }

    private static void conflictsAndRemovals() throws Exception {
        SeriesSchedule phone = new SeriesSchedule(new SharedPreferences());
        Server remote = new Server();
        remote.publish(new JSONArray().put(row("旧剧", 1)).put(row("改名", 1)));
        phone.sync(remote);
        check(phone.save("旧剧", null) && phone.save("改名", linked("新名", 64)), "delete and rename");
        int[] stale = {0};
        phone.sync(
                (body, rev) -> {
                    if (body != null && stale[0]++ == 0) {
                        remote.publish(
                                new JSONArray()
                                        .put(row("旧剧", 2))
                                        .put(row("改名", 3))
                                        .put(row("远端", 4)));
                    }
                    return remote.exchange(body, rev);
                });
        check(
                remote.reads == 3 && remote.writes == 1 && stale[0] == 2,
                "412 triggers fresh GET and rebase");
        check(
                remote.items.length() == 2
                        && find(remote.items, "旧剧") == null
                        && find(remote.items, "改名") == null
                        && find(remote.items, "新名").getInt("days") == 64
                        && phone.find("远端").days == 4
                        && !phone.pending(),
                "tombstones and concurrent remote insert");
        remote.publish(new JSONArray());
        phone.sync(remote);
        check(phone.list().isEmpty(), "remote deletion reaches a clean device");
    }

    private static void editDuringWrite() throws Exception {
        SeriesSchedule client = new SeriesSchedule(new SharedPreferences());
        Server remote = new Server();
        check(client.save(null, linked("本剧", 1)), "first edit");
        client.sync(
                (body, rev) -> {
                    if (body != null && remote.writes == 0) {
                        FutureTask<Boolean> edit =
                                new FutureTask<>(() -> client.save("本剧", linked("本剧", 64)));
                        new Thread(edit, "schedule-ui").start();
                        check(
                                edit.get(2, TimeUnit.SECONDS),
                                "network I/O must not lock the UI editor");
                        check(
                                find(body.getJSONArray("items"), "本剧").getInt("days") == 1,
                                "request is immutable");
                    }
                    return remote.exchange(body, rev);
                });
        check(
                remote.revision == 2
                        && remote.writes == 2
                        && !client.pending()
                        && find(remote.items, "本剧").getInt("days") == 64,
                "late ACK cannot clear a newer edit");
    }

    private static void outage() throws Exception {
        SharedPreferences prefs = new SharedPreferences();
        SeriesSchedule client = new SeriesSchedule(prefs);
        Server remote = new Server();
        check(client.save(null, linked("离线", 1)), "offline edit");
        for (boolean read : new boolean[] {true, false}) {
            try {
                client.sync(
                        (body, rev) -> {
                            if (read == (body == null)) throw new IOException("simulated offline");
                            return remote.exchange(body, rev);
                        });
                throw new AssertionError("transport failure swallowed");
            } catch (IOException expected) {
                check(
                        new SeriesSchedule(prefs).pending() && client.find("离线") != null,
                        "offline edits remain pending");
            }
        }
        int[] attempts = {0};
        try {
            client.sync(
                    (body, rev) -> {
                        if (body == null) return null;
                        attempts[0]++;
                        throw new SeriesSchedule.Stale();
                    });
            throw new AssertionError("permanent 412 was ignored");
        } catch (IOException expected) {
            check(
                    attempts[0] == 3 && client.pending(),
                    "bounded stale retry leaves the journal intact");
        }
        client.sync(remote);
        check(!client.pending() && remote.writes == 1, "recovery");
    }

    private static void oldLocalMetadata() throws Exception {
        SharedPreferences prefs = new SharedPreferences();
        SeriesSchedule client = new SeriesSchedule(prefs);
        check(client.save(null, linked("旧记录", 1)), "seed local journal");
        JSONObject journal = new JSONObject(prefs.getString("schedule", "{}"));
        journal.getJSONObject("rows")
                .getJSONObject("旧记录")
                .put("episodeCount", 42)
                .put("seen", 40)
                .put("privateNote", "仅此设备");
        prefs.edit().putString("schedule", journal.toString()).apply();
        Server remote = new Server();
        client.sync(remote);
        check(
                remote.items.length() == 1 && !client.pending(),
                "project even legacy rows onto wire fields");
    }

    private static void rebasedLimit() throws Exception {
        SeriesSchedule client = new SeriesSchedule(new SharedPreferences());
        Server remote = new Server();
        for (int i = 0; i < SeriesSchedule.MAX; ++i) remote.items.put(row("目录" + i, 1));
        remote.revision++;
        check(
                client.save(null, linked("离线甲", 2)) && client.save(null, linked("离线乙", 4)),
                "offline rows");
        try {
            client.sync(remote);
            throw new AssertionError("oversized rebase should not be submitted");
        } catch (IOException expected) {
            check(client.pending() && remote.writes == 0, "oversize merge remains pending");
        }
        check(client.save("离线甲", null) && client.save("离线乙", null), "user can resolve the limit");
        client.sync(remote);
        check(
                !client.pending() && client.list().size() == SeriesSchedule.MAX,
                "rebase after removing extras");
    }

    public static void main(String[] args) throws Exception {
        masksAndPrivacy();
        conflictsAndRemovals();
        editDuringWrite();
        outage();
        System.out.println(
                "PASS schedule ownership, remote contract, offline edits and conflicts ("
                        + passed
                        + ")");
        oldLocalMetadata();
        rebasedLimit();
        System.out.println("PASS series schedule (" + passed + " assertions)");
    }
}
