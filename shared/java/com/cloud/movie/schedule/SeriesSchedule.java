package com.cloud.movie.schedule;

import android.content.SharedPreferences;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Per-account schedule and an offline journal. Only the explicitly listed fields travel. */
public final class SeriesSchedule {
    public static final String[] DAYS = {"周一", "周二", "周三", "周四", "周五", "周六", "周日"};
    public static final int MAX = 200;
    private static final Object LOCK = new Object();
    private static final Object SYNC = new Object();
    private final SharedPreferences prefs;

    public SeriesSchedule(SharedPreferences prefs) {
        this.prefs = prefs;
    }

    public static final class Entry {
        public final String title, year, site, vod;

        public static String cleanTitle(String value) {
            return value == null
                    ? ""
                    : value.replaceAll("^[\\s\\p{Z}\\uFEFF]+|[\\s\\p{Z}\\uFEFF]+$", "");
        }

        public final int days;

        public Entry(String title, int days, String year, String site, String vod) {
            this.title = cleanTitle(title);
            this.days = days;
            this.year = year != null && year.matches("[0-9]{4}") ? year : "";
            boolean managed =
                    site != null
                            && site.matches("ct_[A-Za-z0-9_-]{1,100}")
                            && vod != null
                            && vod.matches("[A-Za-z0-9._-]{1,128}");
            this.site = managed ? site : "";
            this.vod = managed ? vod : "";
        }

        public boolean valid() {
            return !title.isEmpty()
                    && title.length() <= 100
                    && !title.contains("://")
                    && !title.matches("(?s).*[\\x00-\\x1f\\x7f].*")
                    && days >= 0
                    && days <= 127;
        }

        public boolean on(int day) {
            return day == 0 || (days & (1 << (day - 1))) != 0;
        }

        public String when() {
            if (days == 127) return "每天";
            if (days == 0) return "未定档";
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < 7; i++)
                if (on(i + 1)) {
                    if (out.length() > 0) out.append("、");
                    out.append(DAYS[i]);
                }
            return out.toString();
        }

        private JSONObject json() throws Exception {
            if (!valid()) throw new IOException("无效追剧排期");
            JSONObject obj = new JSONObject().put("title", title).put("days", days);
            if (!year.isEmpty()) obj.put("year", year);
            if (!site.isEmpty()) obj.put("site", site).put("vod", vod);
            return obj;
        }

        private static Entry parse(JSONObject v) {
            return new Entry(
                    v.optString("title", ""),
                    v.optInt("days", -1),
                    v.optString("year", ""),
                    v.optString("site", ""),
                    v.optString("vod", ""));
        }

        public String localKey() {
            return title + "\n" + year + "\n" + site + "\n" + vod;
        }
    }

    private JSONObject state() throws Exception {
        return new JSONObject(prefs.getString("schedule", "{}"));
    }

    private static JSONObject map(JSONObject state, String name) throws Exception {
        if (!state.has(name)) state.put(name, new JSONObject());
        return state.getJSONObject(name);
    }

    private static List<String> keys(JSONObject obj) {
        List<String> result = new ArrayList<String>();
        for (Iterator<String> it = obj.keys(); it.hasNext(); ) result.add(it.next());
        return result;
    }

    public List<Entry> list() {
        List<Entry> out = new ArrayList<Entry>();
        synchronized (LOCK) {
            try {
                JSONObject rows = map(state(), "rows");
                for (String title : keys(rows)) out.add(Entry.parse(rows.getJSONObject(title)));
            } catch (Exception ignored) {
                /* never overwrite an unreadable journal */
            }
        }
        return out;
    }

    public Entry find(String title) {
        synchronized (LOCK) {
            try {
                JSONObject row = map(state(), "rows").optJSONObject(Entry.cleanTitle(title));
                if (row != null) return Entry.parse(row);
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    public boolean pending() {
        synchronized (LOCK) {
            try {
                return map(state(), "edits").length() != 0;
            } catch (Exception bad) {
                return true;
            }
        }
    }

    /** Reject a stale dialog, including a concurrent weekday edit or removal. */
    public boolean replace(Entry original, Entry next) {
        synchronized (LOCK) {
            if (original == null) return next != null && save("", next);
            Entry row = find(original.title);
            if (row == null
                    || row.days != original.days
                    || !row.localKey().equals(original.localKey())) return false;
            return save(original.title, next);
        }
    }

    private static void forget(SharedPreferences.Editor edit, Entry old) {
        String key = old.localKey();
        edit.remove("seen." + key).remove("check." + key).remove("count." + key);
    }

    public boolean save(String original, Entry next) {
        synchronized (LOCK) {
            try {
                JSONObject s = state(), rows = map(s, "rows"), edits = map(s, "edits");
                long serial = s.optLong("serial", 0) + 1;
                SharedPreferences.Editor edit = prefs.edit();
                if (original != null && rows.has(original)) {
                    Entry previous = Entry.parse(rows.getJSONObject(original));
                    if (next == null || !previous.localKey().equals(next.localKey()))
                        forget(edit, previous);
                }
                if (next != null && !next.title.equals(original) && rows.has(next.title))
                    return false;
                if (original != null
                        && !original.isEmpty()
                        && (next == null || !original.equals(next.title))) {
                    rows.remove(original);
                    edits.put(original, serial);
                }
                if (next != null) {
                    rows.put(next.title, next.json());
                    edits.put(next.title, serial);
                }
                if (rows.length() > MAX) return false;
                edit.putString("schedule", s.put("serial", serial).toString()).apply();
                return true;
            } catch (Exception invalid) {
                return false;
            }
        }
    }

    public long checked(Entry e) {
        return prefs.getLong("check." + e.localKey(), 0L);
    }

    public void observe(Entry e, int count, boolean opened) {
        if (count <= 0) return;
        synchronized (LOCK) {
            String key = e.localKey();
            int seen = prefs.getInt("seen." + key, 0);
            SharedPreferences.Editor edit =
                    prefs.edit()
                            .putInt("count." + key, count)
                            .putLong("check." + key, System.currentTimeMillis());
            if (opened || seen == 0) edit.putInt("seen." + key, count);
            edit.apply();
        }
    }

    public String updates(Entry e) {
        if (e.site.isEmpty()) return "搜索片名关联片源";
        int count = prefs.getInt("count." + e.localKey(), 0);
        if (count <= 0) return "待检查";
        int seen = prefs.getInt("seen." + e.localKey(), 0);
        return (seen > 0 && count > seen ? "新 " + (count - seen) + " 集 · " : "")
                + "共 "
                + count
                + " 集";
    }

    /** Return null for a 304, throw Stale for a 412. All calls happen off the UI thread. */
    public interface Transport {
        JSONObject exchange(JSONObject body, long revision) throws Exception;
    }

    public static final class Stale extends IOException {}

    public void sync(Transport transport) throws Exception {
        synchronized (SYNC) {
            for (int attempt = 0; attempt < 3; attempt++) {
                long rev;
                synchronized (LOCK) {
                    rev = state().optLong("revision", 0);
                }
                JSONObject response = transport.exchange(null, rev);
                JSONObject send, sent;
                synchronized (LOCK) {
                    JSONObject s = state(), edits = map(s, "edits"), rows = map(s, "rows");
                    if (response != null) {
                        JSONObject merged = new JSONObject();
                        JSONArray received = response.getJSONArray("items");
                        for (int i = 0; i < received.length(); i++) {
                            Entry row = Entry.parse(received.getJSONObject(i));
                            merged.put(row.title, row.json());
                        }
                        // Rebase only titles explicitly edited on this device, including removals.
                        for (String name : keys(edits)) {
                            if (rows.has(name)) merged.put(name, rows.getJSONObject(name));
                            else merged.remove(name);
                        }
                        if (merged.length() > MAX) throw new IOException("追剧片单合并后超过 200 部，请先精简");
                        rev = response.getLong("revision");
                        SharedPreferences.Editor persist = prefs.edit();
                        for (String title : keys(rows)) {
                            Entry old = Entry.parse(rows.getJSONObject(title));
                            if (!merged.has(title)
                                    || !old.localKey()
                                            .equals(
                                                    Entry.parse(merged.getJSONObject(title))
                                                            .localKey())) forget(persist, old);
                        }
                        rows = merged;
                        s.put("revision", rev).put("rows", rows);
                        persist.putString("schedule", s.toString()).apply();
                    }
                    if (edits.length() == 0) return;
                    sent = new JSONObject(edits.toString());
                    JSONArray items = new JSONArray();
                    for (String name : keys(rows))
                        items.put(Entry.parse(rows.getJSONObject(name)).json());
                    send = new JSONObject().put("items", items);
                }
                try {
                    response = transport.exchange(send, rev);
                } catch (Stale race) {
                    continue;
                }
                synchronized (LOCK) {
                    JSONObject s = state(), edits = map(s, "edits");
                    for (String name : keys(sent))
                        if (sent.getLong(name) == edits.optLong(name, -1)) edits.remove(name);
                    s.put("revision", response.getLong("revision"));
                    prefs.edit().putString("schedule", s.toString()).apply();
                    if (edits.length() == 0) return;
                }
            }
            throw new IOException("追剧设置已更新，请稍后刷新");
        }
    }
}
