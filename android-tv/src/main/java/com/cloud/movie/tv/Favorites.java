package com.cloud.movie.tv;

import java.util.*;
import org.json.*;

/** Local title references only; refresh details before playback. */
final class Favorites {
    static final int LIMIT = 500;

    static final class Entry {
        String site, id, title, poster;
        String doubanId = "", mediaYear = "";

        String key() {
            return site + "\n" + id;
        }

        Cms.Video video() {
            Cms.Video v = new Cms.Video();
            v.id = id;
            v.title = title;
            v.poster = poster;
            v.doubanId = doubanId;
            v.year = mediaYear;
            v.remarks = "";
            v.action = "";
            v.tag = "";
            return v;
        }

        JSONObject json() throws JSONException {
            JSONObject saved =
                    new JSONObject()
                            .put("site", site)
                            .put("id", id)
                            .put("title", title)
                            .put("poster", poster);
            if (doubanId != null && doubanId.matches("[0-9]{5,12}"))
                saved.put("doubanId", doubanId);
            if (mediaYear != null && mediaYear.matches("(19|20)[0-9]{2}"))
                saved.put("mediaYear", mediaYear);
            return saved;
        }
    }

    static List<Entry> read(String raw) {
        List<Entry> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        try {
            JSONArray list = new JSONArray(raw);
            for (int i = 0; i < list.length() && out.size() < LIMIT; i++) {
                JSONObject o = list.optJSONObject(i);
                if (o == null) continue;
                Entry e = new Entry();
                e.site = o.optString("site");
                e.id = o.optString("id");
                e.title = o.optString("title");
                e.poster = o.optString("poster");
                e.doubanId = o.optString("doubanId");
                e.mediaYear = o.optString("mediaYear");
                if (!e.site.isEmpty() && !e.id.isEmpty() && seen.add(e.key())) out.add(e);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    static boolean contains(String raw, String site, String id) {
        for (Entry e : read(raw)) if (e.site.equals(site) && e.id.equals(id)) return true;
        return false;
    }

    static String toggle(String raw, String site, Cms.Video video) {
        // Keep the original rows, including unshown cards and their source metadata.
        // Rebuilding from read() truncates large projections and strips unknown fields.
        try {
            JSONArray rows = new JSONArray(raw);
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row != null
                        && site.equals(row.optString("site"))
                        && video.id.equals(row.optString("id"))) {
                    if (unique(rows, site, video.id) < 0) return raw;
                    rows.remove(i);
                    return rows.toString();
                }
            }
            if (rows.length() >= LIMIT && read(raw).size() >= LIMIT) return raw;
            Entry e = new Entry();
            e.site = site;
            e.id = video.id;
            e.title = video.title;
            e.poster = video.poster;
            e.doubanId = video.doubanId;
            e.mediaYear = video.year;
            JSONArray out = new JSONArray().put(e.json());
            for (int i = 0; i < rows.length(); i++) out.put(rows.get(i));
            return out.toString();
        } catch (JSONException malformed) {
            return raw;
        }
    }

    private static int unique(JSONArray rows, String site, String id) {
        int found = -1;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null
                    || !site.equals(row.optString("site"))
                    || !id.equals(row.optString("id"))) continue;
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
                if (old < 0
                        || !previous.getJSONObject(old)
                                .toString()
                                .equals(rows.getJSONObject(index).toString())) return null;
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
}
