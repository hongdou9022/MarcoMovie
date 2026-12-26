package com.cloud.movie;

import android.content.SharedPreferences;
import java.lang.reflect.Proxy;
import org.json.JSONObject;

/** Host-only UI boundary for the production HTTPS session and account journal tests. */
final class MainActivity extends android.content.Context {
    boolean privateMode;
    Cms.Config config;
    final SharedPreferences prefs;
    final JSONObject fields = new JSONObject();
    int journalWrites;
    boolean failJournal;

    MainActivity(java.io.File disk) {
        super(disk);
        prefs = getSharedPreferences("library", 0);
    }

    boolean isFinishing() { return false; }
    boolean isDestroyed() { return false; }
    void runOnUiThread(Runnable callback) { callback.run(); }

    @Override
    public SharedPreferences getSharedPreferences(String name, int mode) {
        SharedPreferences backing = super.getSharedPreferences(name, mode);
        if (!"mobile_cloudtv_field_journal".equals(name)) return backing;
        return (SharedPreferences) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{SharedPreferences.class}, (p, method, args) -> {
                    if (!method.getName().equals("edit")) return method.invoke(backing, args);
                    SharedPreferences.Editor editor = backing.edit();
                    return Proxy.newProxyInstance(getClass().getClassLoader(),
                            new Class<?>[]{SharedPreferences.Editor.class}, (proxy, op, data) -> {
                                Object result = op.invoke(editor, data);
                                if (op.getName().equals("commit")) {
                                    journalWrites++;
                                    // Android can expose the new in-memory value even if the disk write fails.
                                    if (failJournal) return false;
                                }
                                return result == editor ? proxy : result;
                            });
                });
    }
}

final class CloudTvPortablePrefs {
    private final MainActivity activity;
    CloudTvPortablePrefs(MainActivity activity) { this.activity = activity; }
    JSONObject local() { return new JSONObject(activity.fields.toString()); }
    void apply(JSONObject fields) {
        for (String key : fields.keySet()) activity.fields.put(key, fields.get(key));
    }
}

final class Prefs {
    static final String WATCH_HISTORY = "watch_history";
    static final String FAVORITES = "favorites";
    static final String SELECTED_SITE = "selected_site";
}
