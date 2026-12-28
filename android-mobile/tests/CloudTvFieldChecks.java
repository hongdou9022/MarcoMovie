package com.cloud.movie;

import org.json.*;

public final class CloudTvFieldChecks {
    private static int count;

    private static void ok(boolean b, String why) {
        if (!b) throw new AssertionError(why);
        count++;
    }

    private static JSONObject f(int speed, boolean enabled) throws Exception {
        return new JSONObject().put("speed", speed).put("enabled", enabled);
    }

    public static void main(String[] args) throws Exception {
        MobilePreferenceQueue q = new MobilePreferenceQueue("");
        q.project(f(1, true));
        q.received(f(1, true), 1);
        q.observe(f(2, true));
        ok(q.patch().getInt("speed") == 2, "local delta");
        ok(!q.patch().has("enabled"), "not whole-object patch");
        q = new MobilePreferenceQueue(q.encode());
        ok(q.edits.length() == 1, "offline restart");
        q.received(f(1, false), 2);
        ok(q.applicable().getBoolean("enabled") == false, "other field auto-merged");
        ok(!q.applicable().has("speed"), "dirty field not overwritten");
        q.received(f(3, false), 3);
        ok(q.conflicts().has("speed"), "same field conflict");
        ok(q.patch().length() == 0, "no overwrite on conflict");
        JSONObject conflict = q.conflicts().getJSONObject("speed");
        q = new MobilePreferenceQueue(q.encode());
        ok(q.conflicts().length() == 1, "cancel preserves");
        q.decide("speed", conflict.get("remote"), conflict.getLong("seq"), true);
        ok(q.patch().getInt("speed") == 2, "individual keep-local rebase");
        q.received(f(2, false), 4);
        ok(q.edits.length() == 0, "same value clears queue");
        q.project(f(2, false));
        q.observe(f(3, false));
        q.observe(f(4, false));
        ok(q.edits.getJSONObject("speed").getInt("value") == 4, "last edit wins offline");
        q.received(f(8, false), 5);
        conflict = q.conflicts().getJSONObject("speed");
        boolean stale = false;
        try {
            q.decide("speed", 1, conflict.getLong("seq"), false);
        } catch (Exception z) {
            stale = true;
        }
        ok(stale, "rejected stale decision");
        q.decide("speed", 8, conflict.getLong("seq"), false);
        ok(q.applicable().getInt("speed") == 8, "single accept-remote");
        MobilePreferenceQueue first = new MobilePreferenceQueue("");
        first.project(f(1, true));
        first.observe(f(2, true));
        first.received(f(1, false), 2);
        ok(first.conflicts().has("speed"), "edit before bootstrap has unknown base");
        ok(MobilePreferenceQueue.eq(1, 1.0), "numeric equivalence");
        ok(
                MobilePreferenceQueue.eq(new JSONArray("[1,2]"), new JSONArray("[1.0,2]")),
                "ordered arrays compare semantically");
        ok(
                !MobilePreferenceQueue.eq(new JSONArray("[1,2]"), new JSONArray("[2,1]")),
                "ordered words preserve order");
        System.out.println("PASS " + count + " production preference journal cases");
    }
}
