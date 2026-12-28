package com.cloud.movie.sync;

import java.util.Iterator;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Legacy LAN peers have no website session or per-entity revisions. */
public final class LanLibrary {
    private LanLibrary() {}

    public static boolean publicKey(String siteOrKey) {
        if (siteOrKey == null) return false;
        String key = siteOrKey.trim();
        return !key.isEmpty() && !key.startsWith("ct@") && !key.startsWith("ct_");
    }

    public static JSONArray rows(JSONArray input) {
        if (input == null) return null;
        JSONArray out = new JSONArray();
        for (int i = 0; i < input.length(); i++) {
            JSONObject row = input.optJSONObject(i);
            if (row == null) continue;
            // Check every alias, including old backups with both site and siteKey.
            if (managed(row, "site") || managed(row, "siteKey") || managed(row, "site_key"))
                continue;
            out.put(row);
        }
        return out;
    }

    private static boolean managed(JSONObject row, String field) {
        String site = row.optString(field, "");
        return !site.isEmpty() && !publicKey(site);
    }

    public static JSONObject markers(JSONObject input) throws JSONException {
        if (input == null) return null;
        JSONObject result = new JSONObject();
        Iterator<String> keys = input.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (key.startsWith("sub:")
                    || ((key.startsWith("add:")
                                    || key.startsWith("fav:")
                                    || key.startsWith("hist:"))
                            && publicKey(key.substring(key.indexOf(':') + 1)))) {
                result.put(key, input.optLong(key));
            }
        }
        return result;
    }
}
