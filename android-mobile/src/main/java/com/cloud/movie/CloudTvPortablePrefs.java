package com.cloud.movie;

import android.content.SharedPreferences;
import org.json.JSONObject;

/** Wire units are versioned; local UI capability bounds are independent of the six-platform contract. */
final class CloudTvPortablePrefs {
    private static String engineName(int value) {
        return value == 1 ? "native" : value == 2 ? "ijk" : value == 3 ? "mpv" : "exo";
    }

    private static void applyEngine(SharedPreferences p, SharedPreferences.Editor e, JSONObject f) {
        String engine = f.optString("videoEngine", "");
        if ("native".equals(engine)) e.putInt(Prefs.PLAYER_ENGINE, 1);
        else if ("ijk".equals(engine)) e.putInt(Prefs.PLAYER_ENGINE, 2);
        else if ("mpv".equals(engine)) e.putInt(Prefs.PLAYER_ENGINE, 3);
        else if ("exo".equals(engine)) e.putInt(Prefs.PLAYER_ENGINE, 0);
        if (f.has("hardwareDecode")) {
            int before = p.getInt(Prefs.DECODER_MODE, 0);
            boolean allow = f.optBoolean("hardwareDecode", true);
            if (!allow && before != 2) e.putInt(Prefs.DECODER_MODE, 2);
            else if (allow && before == 2) e.putInt(Prefs.DECODER_MODE, 0);
        }
    }

    private final MainActivity a;

    CloudTvPortablePrefs(MainActivity a) {
        this.a = a;
    }

    private static Number num(SharedPreferences p, String k, Number d) {
        // getAll also materializes the account's history and favorites. Only a
        // legacy numeric type needs that fallback during playback setting changes.
        try {
            if (Prefs.PLAY_SPEED.equals(k)) return p.getFloat(k, d.floatValue());
            return p.getInt(k, d.intValue());
        } catch (ClassCastException legacy) {
            Object value = p.getAll().get(k);
            return value instanceof Number ? (Number) value : d;
        }
    }

    JSONObject local() throws Exception {
        SharedPreferences p = a.prefs;
        int theme = num(a.mobilePrefs(), Prefs.THEME_MODE, 0).intValue();
        return CloudTvDanmuPrefs.observe(
                a,
                false,
                new JSONObject()
                        .put("resume", p.getBoolean("cloudtv.resume", true))
                        .put("videoEngine", engineName(num(p, Prefs.PLAYER_ENGINE, 0).intValue()))
                        .put("hardwareDecode", num(p, Prefs.DECODER_MODE, 0).intValue() != 2)
                        .put("playbackSpeed", num(p, Prefs.PLAY_SPEED, 1).doubleValue())
                        .put("skipIntroSeconds", num(p, Prefs.SKIP_INTRO, 0).intValue())
                        .put("skipOutroSeconds", num(p, Prefs.SKIP_OUTRO, 0).intValue())
                        .put("subtitleScale", num(p, Prefs.SUBTITLE_SIZE, 45).doubleValue() / 45d)
                        .put("danmuEnabled", p.getBoolean(Prefs.DANMAKU_DEFAULT, true))
                        .put("danmuOpacity", num(p, Prefs.DANMAKU_OPACITY, 80).doubleValue() / 100d)
                        .put("theme", theme == 1 ? "light" : theme == 2 ? "dark" : "system"));
    }

    void apply(JSONObject f) throws Exception {
        SharedPreferences.Editor e = a.prefs.edit();
        applyEngine(a.prefs, e, f);
        if (f.has("resume")) e.putBoolean("cloudtv.resume", f.getBoolean("resume"));
        if (f.has("playbackSpeed"))
            e.putFloat(
                    Prefs.PLAY_SPEED,
                    (float) Math.max(.5, Math.min(2, f.getDouble("playbackSpeed"))));
        if (f.has("skipIntroSeconds"))
            e.putInt(Prefs.SKIP_INTRO, Math.min(180, f.getInt("skipIntroSeconds")));
        if (f.has("skipOutroSeconds"))
            e.putInt(Prefs.SKIP_OUTRO, Math.min(180, f.getInt("skipOutroSeconds")));
        if (f.has("subtitleScale"))
            e.putInt(
                    Prefs.SUBTITLE_SIZE,
                    Math.max(
                            25, Math.min(65, (int) Math.round(45 * f.getDouble("subtitleScale")))));
        if (f.has("danmuEnabled"))
            e.putBoolean(Prefs.DANMAKU_DEFAULT, f.getBoolean("danmuEnabled"));
        if (f.has("danmuOpacity"))
            e.putInt(Prefs.DANMAKU_OPACITY, (int) Math.round(100 * f.getDouble("danmuOpacity")));
        if (f.has("theme")) {
            String v = f.getString("theme");
            a.mobilePrefs()
                    .edit()
                    .putInt(Prefs.THEME_MODE, "light".equals(v) ? 1 : "dark".equals(v) ? 2 : 0)
                    .apply();
        }
        e.apply();
        CloudTvDanmuPrefs.apply(a, false, f);
    }
}
