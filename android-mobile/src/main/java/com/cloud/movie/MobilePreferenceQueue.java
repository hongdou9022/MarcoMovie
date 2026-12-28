package com.cloud.movie;

import org.json.*;
import java.util.*;

/** Durable field-level three-way comparison. Projection is the last physically representable local value. */
final class MobilePreferenceQueue {
    final JSONObject state, edits;
    JSONObject remote, projection;
    long revision;

    MobilePreferenceQueue(String raw) throws Exception {
        state = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
        edits = obj("edits");
        remote = obj("remote");
        projection = obj("projection");
        revision = state.optLong("revision", 0);
    }

    private JSONObject obj(String k) throws Exception {
        JSONObject j = state.optJSONObject(k);
        if (j == null) {
            j = new JSONObject();
            state.put(k, j);
        }
        return j;
    }

    static boolean eq(Object a, Object b) {
        if (a == null || b == null || a == JSONObject.NULL || b == JSONObject.NULL) return a == b;
        if (a instanceof Number && b instanceof Number)
            return Math.abs(((Number) a).doubleValue() - ((Number) b).doubleValue()) < 0.000001;
        if (a instanceof JSONArray && b instanceof JSONArray) {
            JSONArray x = (JSONArray) a, y = (JSONArray) b;
            if (x.length() != y.length()) return false;
            for (int i = 0; i < x.length(); i++) if (!eq(x.opt(i), y.opt(i))) return false;
            return true;
        }
        return a.equals(b);
    }

    static List<String> keys(JSONObject o) {
        ArrayList<String> ks = new ArrayList<>();
        for (Iterator<String> it = o.keys(); it.hasNext(); ) ks.add(it.next());
        return ks;
    }

    void observe(JSONObject now) throws Exception {
        for (String k : keys(now)) {
            Object v = now.get(k);
            if (!projection.has(k) || eq(projection.opt(k), v)) continue;
            JSONObject row = edits.optJSONObject(k);
            if (row == null) {
                row = new JSONObject();
                row.put("base", remote.has(k) ? remote.get(k) : JSONObject.NULL);
                edits.put(k, row);
            }
            if (eq(row.opt("base"), v)) {
                edits.remove(k);
                continue;
            }
            long seq = state.optLong("seq") + 1;
            state.put("seq", seq);
            row.put("value", v).put("seq", seq);
        }
        project(now);
    }

    void project(JSONObject now) throws Exception {
        projection = new JSONObject(now.toString());
        state.put("projection", projection);
    }

    void received(JSONObject fields, long rev) throws Exception {
        if (rev < 1) throw new java.io.IOException("无效设置版本");
        remote = new JSONObject(fields.toString());
        revision = rev;
        state.put("remote", remote).put("revision", rev);
        for (String k : keys(edits))
            if (eq(edits.getJSONObject(k).get("value"), remote.opt(k))) edits.remove(k);
    }

    JSONObject patch() throws Exception {
        JSONObject out = new JSONObject();
        for (String k : keys(edits)) {
            JSONObject e = edits.getJSONObject(k);
            if (remote.has(k) && eq(e.opt("base"), remote.opt(k))) out.put(k, e.get("value"));
        }
        return out;
    }

    JSONObject conflicts() throws Exception {
        JSONObject out = new JSONObject();
        for (String k : keys(edits)) {
            JSONObject e = edits.getJSONObject(k);
            if (!remote.has(k) || eq(e.opt("base"), remote.opt(k))) continue;
            out.put(
                    k,
                    new JSONObject()
                            .put("local", e.get("value"))
                            .put("remote", remote.get(k))
                            .put("seq", e.getLong("seq")));
        }
        return out;
    }

    JSONObject applicable() throws Exception {
        JSONObject out = new JSONObject();
        for (String k : keys(remote)) if (!edits.has(k)) out.put(k, remote.get(k));
        return out;
    }

    void decide(String key, Object shown, long seq, boolean keepLocal) throws Exception {
        JSONObject row = edits.optJSONObject(key);
        if (row == null || row.optLong("seq") != seq || !eq(remote.opt(key), shown))
            throw new java.io.IOException("设置已变化，请重新选择");
        if (keepLocal) row.put("base", remote.get(key));
        else edits.remove(key);
    }

    String encode() {
        return state.toString();
    }
}
