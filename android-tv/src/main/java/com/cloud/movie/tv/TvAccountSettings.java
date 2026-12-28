package com.cloud.movie.tv;

import android.content.SharedPreferences;
import java.io.IOException;
import org.json.JSONObject;

/** Only the edited fields cross the wire. Separate locks serialize HTTP sync and local journal commits. */
final class TvAccountSettings {
    private static final Object LOCK = new Object(), SYNC = new Object();
    private final MainActivity a;
    private final CloudTvTvStation s;
    private final SharedPreferences store;

    TvAccountSettings(MainActivity a) {
        this.a = a;
        this.s = CloudTvTvStation.of(a);
        this.store = a.getSharedPreferences("tv_cloudtv_field_journal", 0);
    }

    private String owner() throws Exception {
        return s.accountScope() + "." + "android_tv";
    }

    private JSONObject local() throws Exception {
        return CloudTvTvPreferences.read(a, a.prefs);
    }

    private void apply(JSONObject f) throws Exception {
        CloudTvTvPreferences.apply(a, f);
    }

    private void ensure(long gen, SharedPreferences before) throws Exception {
        s.assertGeneration(gen);
        if (a.privateMode || before != a.prefs) throw new IOException("账号或空间已切换");
    }

    private void save(String k, TvPreferenceQueue q) throws IOException {
        if (!WorkerPreferences.persist(store.edit().putString(k, q.encode())))
            throw new IOException("无法保存待同步设置");
    }

    void detach() {
        synchronized (LOCK) {
            try {
                String old = store.getString("overlay", "");
                if (old.isEmpty() || a.privateMode) return;
                JSONObject original = new JSONObject(store.getString("original", "{}"));
                apply(original);
                WorkerPreferences.persist(
                        store.edit().remove(old).remove("overlay").remove("original"));
            } catch (Exception ignored) {
                /* A durable marker makes cleanup retryable on the next resume. */
            }
        }
    }

    private TvPreferenceQueue capture(String key) throws Exception {
        String old = store.getString("overlay", "");
        if (!old.isEmpty() && !old.equals(key)) detach();
        JSONObject obs = local();
        if (!key.equals(store.getString("overlay", ""))
                && !WorkerPreferences.persist(
                        store.edit()
                                .putString("overlay", key)
                                .putString("original", obs.toString())))
            throw new IOException("无法保存本机偏好");
        TvPreferenceQueue q = new TvPreferenceQueue(store.getString(key, ""));
        q.observe(obs);
        save(key, q);
        return q;
    }

    void changed() throws Exception {
        if (a.privateMode) return;
        long gen = s.generation();
        synchronized (LOCK) {
            s.assertGeneration(gen);
            capture(owner());
        }
    }

    int pending() throws Exception {
        synchronized (LOCK) {
            return capture(owner()).edits.length();
        }
    }

    JSONObject conflicts() throws Exception {
        synchronized (LOCK) {
            return capture(owner()).conflicts();
        }
    }

    void decide(String field, JSONObject shown, boolean local, long gen) throws Exception {
        synchronized (LOCK) {
            s.assertGeneration(gen);
            String k = owner();
            TvPreferenceQueue q = capture(k);
            q.decide(field, shown.get("remote"), shown.getLong("seq"), local);
            if (!local) {
                apply(new JSONObject().put(field, shown.get("remote")));
                q.project(local());
            }
            save(k, q);
        }
    }

    // A renderer writing back an already-applied setting is not a remote change or an edit.
    void syncEdits() throws Exception {
        synchronized (SYNC) {
            long gen = s.generation();
            SharedPreferences target = a.prefs;
            synchronized (LOCK) {
                ensure(gen, target);
                TvPreferenceQueue q = capture(owner());
                if (q.revision > 0 && q.edits.length() == 0) return;
            }
            sync();
        }
    }

    void sync() throws Exception {
        synchronized (SYNC) {
            long gen = s.generation();
            SharedPreferences target = a.prefs;
            ensure(gen, target);
            String k = owner();
            final String kind = "android_tv";
            String path = "me/settings/" + kind;
            TvPreferenceQueue q;
            JSONObject seed;
            synchronized (LOCK) {
                ensure(gen, target);
                q = capture(k);
                seed = new JSONObject(store.getString("original", "{}"));
                // Legacy builds projected remote settings into the general preference file with no
                // attribution.
                if (!a.getSharedPreferences("cloudtv_tv_settings", 0).getAll().isEmpty())
                    seed = new JSONObject();
            }
            JSONObject remote =
                    s.api(
                                    gen,
                                    q.revision > 0 ? path : "me/settings/bootstrap",
                                    q.revision > 0 ? "GET" : "POST",
                                    q.revision > 0 ? null : new JSONObject().put("fields", seed),
                                    null)
                            .object();
            for (int attempt = 0; attempt < 3; attempt++) {
                JSONObject patch;
                long revision;
                synchronized (LOCK) {
                    ensure(gen, target);
                    if (!kind.equals(remote.optString("kind"))
                            || remote.optInt("schema_version") != 1)
                        throw new IOException("不支持的设置档案");
                    q = capture(k);
                    q.received(remote.getJSONObject("fields"), remote.getLong("revision"));
                    apply(q.applicable());
                    q.project(local());
                    q.state.put("checked", System.currentTimeMillis());
                    save(k, q);
                    patch = q.patch();
                    revision = q.revision;
                }
                if (patch.length() == 0) return;
                CloudTvTvStation.R reply =
                        s.api(
                                gen,
                                path,
                                "PATCH",
                                new JSONObject().put("fields", patch),
                                "\"" + revision + "\"");
                if (reply.code == 412) {
                    if (attempt == 2) throw new IOException("设置已变化，稍后重试");
                    remote = s.api(gen, path, "GET", null, null).object();
                    continue;
                }
                reply.ok();
                remote = reply.object();
                synchronized (LOCK) {
                    ensure(gen, target);
                    q = capture(k);
                    JSONObject fields = remote.getJSONObject("fields");
                    for (String f : TvPreferenceQueue.keys(patch))
                        if (q.edits.has(f) && TvPreferenceQueue.eq(fields.opt(f), patch.opt(f)))
                            q.edits.getJSONObject(f).put("base", fields.get(f));
                    q.received(fields, remote.getLong("revision"));
                    apply(q.applicable());
                    q.project(local());
                    save(k, q);
                }
                return;
            }
        }
    }
}
