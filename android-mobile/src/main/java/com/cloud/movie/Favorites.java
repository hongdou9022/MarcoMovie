package com.cloud.movie;

import java.util.*;
import org.json.*;

/** Local title references only; refresh details before playback. */
final class Favorites {
    static final int LIMIT = 500;

    static final class Entry {
        String site, id, title, poster;
        String doubanId="", mediaYear="";

        String key() {
            return site + "\n" + id;
        }

        Cms.Video video() {
            Cms.Video v = new Cms.Video();
            v.id = id;
            v.title = title;
            v.poster = poster;
            v.doubanId=doubanId;
            v.year=mediaYear;
            v.remarks = "";
            v.action = "";
            v.tag = "";
            return v;
        }

        JSONObject json() throws JSONException {
            JSONObject saved = new JSONObject()
                    .put("site", site)
                    .put("id", id)
                    .put("title", title)
                    .put("poster", poster);
            if(doubanId!=null && doubanId.matches("[0-9]{5,12}"))saved.put("doubanId",doubanId);
            if(mediaYear!=null && mediaYear.matches("(19|20)[0-9]{2}"))saved.put("mediaYear",mediaYear);
            return saved;
        }
    }

    private static final class CachedFavorites {
        final String raw;
        final List<Entry> entries;
        final Set<String> keys;

        CachedFavorites(String raw, List<Entry> entries, Set<String> keys) {
            this.raw = raw;
            this.entries = entries;
            this.keys = keys;
        }
    }

    private static volatile CachedFavorites cachedFavorites;

    private static Entry copyEntry(Entry src) {
        Entry e = new Entry();
        e.site = src.site;
        e.id = src.id;
        e.title = src.title;
        e.poster = src.poster;
        e.doubanId=src.doubanId;
        e.mediaYear=src.mediaYear;
        return e;
    }

    private static CachedFavorites parseCached(String raw) {
        String safeRaw = raw == null ? "" : raw;
        CachedFavorites snap = cachedFavorites;
        if (snap != null && safeRaw.equals(snap.raw)) {
            return snap;
        }
        List<Entry> parsed = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        try {
            if (!safeRaw.isEmpty() && !"[]".equals(safeRaw)) {
                JSONArray list = new JSONArray(safeRaw);
                for (int i = 0; i < list.length() && parsed.size() < LIMIT; i++) {
                    JSONObject o = list.optJSONObject(i);
                    if (o == null) continue;
                    Entry e = new Entry();
                    e.site = o.optString("site");
                    e.id = o.optString("id");
                    e.title = o.optString("title");
                    e.poster = o.optString("poster");
                    e.doubanId=o.optString("doubanId");
                    e.mediaYear=o.optString("mediaYear");
                    if (!e.site.isEmpty() && !e.id.isEmpty() && seen.add(e.key())) {
                        parsed.add(e);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        CachedFavorites next =
                new CachedFavorites(
                        safeRaw,
                        Collections.unmodifiableList(parsed),
                        Collections.unmodifiableSet(seen));
        cachedFavorites = next;
        return next;
    }

    static List<Entry> read(String raw) {
        CachedFavorites snap = parseCached(raw);
        List<Entry> out = new ArrayList<>(snap.entries.size());
        for (int i = 0; i < snap.entries.size(); i++) {
            out.add(copyEntry(snap.entries.get(i)));
        }
        return out;
    }

    static boolean contains(String raw, String site, String id) {
        if (site == null || site.isEmpty() || id == null || id.isEmpty()) return false;
        return parseCached(raw).keys.contains(site + "\n" + id);
    }

    static String toggle(String raw, String site, Cms.Video video) {
        List<Entry> list = read(raw);
        boolean removed = false;
        for (Iterator<Entry> it = list.iterator(); it.hasNext(); ) {
            Entry cur = it.next();
            if (cur.site.equals(site) && cur.id.equals(video.id)) {
                it.remove();
                removed = true;
            }
        }
        if (!removed) {
            if (list.size() >= LIMIT) return raw;
            Entry e = new Entry();
            e.site = site;
            e.id = video.id;
            e.title = video.title;
            e.poster = video.poster;
            e.doubanId=video.doubanId;
            e.mediaYear=video.year;
            list.add(0, e);
        }
        JSONArray out = new JSONArray();
        for (int i = 0; i < Math.min(LIMIT, list.size()); i++)
            try {
                out.put(list.get(i).json());
            } catch (Exception ignored) {
            }
        return out.toString();
    }

    private static int unique(JSONArray rows, String site, String id) {
        int found = -1;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null || !site.equals(row.optString("site")) || !id.equals(row.optString("id"))) continue;
            if (found >= 0) return -1;
            found = i;
        }
        return found;
    }

    // A removal may never turn into an add, or delete a different season of the same title.
    static String removeShown(String visible, String latest, String site, String id) {
        if (site == null || site.isEmpty() || id == null || id.isEmpty()) return null;
        try {
            JSONArray rows = new JSONArray(latest);
            int index = unique(rows, site, id);
            if (index < 0) return null;
            if (!visible.equals(latest)) {
                JSONArray previous = new JSONArray(visible);
                int old = unique(previous, site, id);
                if (old < 0 || !previous.getJSONObject(old).toString().equals(rows.getJSONObject(index).toString()))
                    return null;
                if (old != index) {
                    // A re-add normally moves the item to the front. Keep independent edits.
                    previous.remove(old);
                    rows.remove(index);
                    String remaining = rows.toString();
                    return previous.toString().equals(remaining) ? null : remaining;
                }
            }
            rows.remove(index);
            return rows.toString();
        } catch (JSONException malformed) {
            return null;
        }
    }

    /** Idempotent deletion for callers without a UI confirmation. */
    static String remove(String raw, String site, String id) {
        String value = raw == null ? "[]" : raw;
        String removed = removeShown(value, value, site, id);
        return removed == null ? value : removed;
    }
}
