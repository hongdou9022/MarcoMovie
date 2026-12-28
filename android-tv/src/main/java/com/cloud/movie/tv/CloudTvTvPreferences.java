package com.cloud.movie.tv;

import android.content.SharedPreferences;
import org.json.JSONObject;
import java.util.Iterator;

/** Settings the TV currently exposes. Unsupported fields are left untouched on the service. */
final class CloudTvTvPreferences {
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

    private static boolean eq(Object a, Object b) {
        if (a instanceof Number && b instanceof Number)
            return Double.compare(((Number) a).doubleValue(), ((Number) b).doubleValue()) == 0;
        return String.valueOf(a).equals(String.valueOf(b));
    }

    private static Number n(SharedPreferences p, String k, Number fallback) {
        // Keep the normal remote-control path independent of the size of the TV library.
        try {
            if (Prefs.PLAY_SPEED.equals(k)) return p.getFloat(k, fallback.floatValue());
            return p.getInt(k, fallback.intValue());
        } catch (ClassCastException oldType) {
            Object v = p.getAll().get(k);
            return v instanceof Number ? (Number) v : fallback;
        }
    }

    static JSONObject read(MainActivity a, SharedPreferences p) throws Exception {
        return CloudTvDanmuPrefs.observe(
                a,
                true,
                new JSONObject()
                        .put("resume", p.getBoolean("cloudtv.resume", true))
                        .put("videoEngine", engineName(n(p, Prefs.PLAYER_ENGINE, 0).intValue()))
                        .put("hardwareDecode", n(p, Prefs.DECODER_MODE, 0).intValue() != 2)
                        .put("playbackSpeed", n(p, Prefs.PLAY_SPEED, 1).doubleValue())
                        .put("skipIntroSeconds", n(p, Prefs.SKIP_INTRO, 0).intValue())
                        .put("skipOutroSeconds", n(p, Prefs.SKIP_OUTRO, 0).intValue())
                        .put("subtitleScale", n(p, Prefs.SUBTITLE_SIZE, 45).doubleValue() / 45d)
                        .put("danmuEnabled", p.getBoolean(Prefs.DANMAKU_DEFAULT, true)));
    }

    static void sync(MainActivity a, CloudTvTvStation s) throws Exception {
        new TvAccountSettings(a).sync();
    }

    static void sync(MainActivity a, CloudTvTvStation s, int choice) throws Exception {
        sync(a, s);
    }

    static void apply(MainActivity a, JSONObject f) throws Exception {
        SharedPreferences target = a.prefs;
        SharedPreferences.Editor e = target.edit();
        applyEngine(target, e, f);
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
        e.apply();
        CloudTvDanmuPrefs.apply(a, true, f);
    }
}
