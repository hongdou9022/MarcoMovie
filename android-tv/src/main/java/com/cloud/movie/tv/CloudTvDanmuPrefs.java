package com.cloud.movie.tv;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

/** Reads the native renderer's settings, never syncing the source URLs or app credentials. */
final class CloudTvDanmuPrefs {
    private CloudTvDanmuPrefs() {}

    static JSONObject observe(Context context, boolean tv, JSONObject f) throws Exception {
        DanmuSettingsPanel.DanmuConfig d = DanmuSettingsPanel.loadConfig(context, tv);
        JSONArray words = new JSONArray();
        for (String word : d.blockRules)
            if (word != null && word.length() <= 80 && words.length() < 100) words.put(word);
        return f.put("danmuEnabled", d.enabled)
                .put("danmuOpacity", (double) d.opacity)
                .put("danmuArea", Math.max(.1, Math.min(1, d.displayArea)))
                .put("danmuSize", Math.max(.5, Math.min(3, d.fontSizeSp / (tv ? 24d : 20d))))
                .put("danmuBlockedWords", words);
    }

    static void apply(Context c, boolean tv, JSONObject f) throws Exception {
        SharedPreferences.Editor e =
                c.getSharedPreferences(DanmuSettingsPanel.PREFS_FILE, 0).edit();
        if (f.has("danmuEnabled"))
            e.putBoolean(DanmuSettingsPanel.KEY_ENABLED, f.getBoolean("danmuEnabled"));
        if (f.has("danmuOpacity"))
            e.putFloat(DanmuSettingsPanel.KEY_OPACITY, (float) f.getDouble("danmuOpacity"));
        if (f.has("danmuArea"))
            e.putFloat(DanmuSettingsPanel.KEY_DISPLAY_AREA, (float) f.getDouble("danmuArea"));
        if (f.has("danmuSize"))
            e.putFloat(
                    DanmuSettingsPanel.KEY_FONT_SIZE,
                    (float) Math.max(10, Math.min(30, (tv ? 24 : 20) * f.getDouble("danmuSize"))));
        if (f.has("danmuBlockedWords")) {
            JSONArray raw = f.getJSONArray("danmuBlockedWords");
            List<String> words = new ArrayList<>();
            for (int i = 0; i < Math.min(100, raw.length()); i++) {
                String w = raw.getString(i);
                if (w.length() <= 80 && w.indexOf('\n') < 0 && w.indexOf('\r') < 0) words.add(w);
            }
            e.putString(
                    DanmuSettingsPanel.KEY_BLOCK_RULES,
                    android.text.TextUtils.join(
                            "\n", DanmuSettingsPanel.sanitizeBlockRules(words)));
        }
        e.apply();
    }
}
