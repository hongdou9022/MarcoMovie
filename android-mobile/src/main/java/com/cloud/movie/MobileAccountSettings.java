package com.cloud.movie;

import android.content.SharedPreferences;
import java.io.IOException;
import org.json.JSONObject;

/** Only the edited fields cross the wire. Separate locks serialize HTTP sync and local journal commits. */
final class MobileAccountSettings {
    private static final Object LOCK = new Object(), SYNC = new Object();
    private static final java.util.concurrent.ExecutorService CLEANUP =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    // A failed commit can still update SharedPreferences' in-memory view. Under LOCK,
    // remember which journals need a real retry even when the next snapshot is identical.
    private static final java.util.Set<String> RETRY = new java.util.HashSet<>();
    private final MainActivity a;
    private final CloudTvSession s;
    private final SharedPreferences store;
    private final long generation;

    MobileAccountSettings(MainActivity a, long generation) {
        this.a = a;
        this.s = CloudTvSession.get(a);
        this.generation = generation;
        this.store = a.getSharedPreferences("mobile_cloudtv_field_journal", 0);
    }

    private String owner() throws Exception {
        String key = s.owner() + "." + s.kind();
        s.assertGeneration(generation);
        return key;
    }

    private JSONObject local() throws Exception {
        return new CloudTvPortablePrefs(a).local();
    }

    private void apply(JSONObject f) throws Exception {
        new CloudTvPortablePrefs(a).apply(f);
    }

    private void ensure(long gen, SharedPreferences before) throws Exception {
        s.assertGeneration(gen);
        if (a.privateMode || before != a.prefs) throw new IOException("账号或空间已切换");
    }

    private void save(String k, MobilePreferenceQueue q) throws IOException {
        String encoded = q.encode();
        if (encoded == null) throw new IOException("无法编码待同步设置");
        if (!RETRY.contains(k) && encoded.equals(store.getString(k, ""))) return;
        RETRY.add(k);
        if (!WorkerPreferences.persist(store.edit().putString(k, encoded)))
            throw new IOException("无法保存待同步设置");
        RETRY.remove(k);
    }

    /** Resume and error callbacks can arrive on the UI thread. Serialize cleanup off it. */
    static void detachSignedOutAsync(MainActivity a, Runnable completed) {
        CloudTvSession session = CloudTvSession.get(a);
        long generation = session.generation();
        CLEANUP.execute(
                () -> {
                    synchronized (LOCK) {
                        if (!a.privateMode
                                && session.generation() == generation
                                && session.username().isEmpty())
                            new MobileAccountSettings(a, generation).detach();
                    }
                    if (completed != null) a.runOnUiThread(completed);
                });
    }

    void detach() {
        synchronized (LOCK) {
            try {
                String old = store.getString("overlay", "");
                if (old.isEmpty() || a.privateMode || generation != s.generation()) return;
                JSONObject original = new JSONObject(store.getString("original", "{}"));
                apply(original);
                if (WorkerPreferences.persist(
                        store.edit().remove(old).remove("overlay").remove("original")))
                    RETRY.remove(old);
            } catch (IllegalStateException guard) {
                throw guard;
            } catch (Exception ignored) {
                /* A durable marker makes cleanup retryable on the next resume. */
            }
        }
    }

    private MobilePreferenceQueue capture(String key) throws Exception {
        s.assertGeneration(generation);
        String old = store.getString("overlay", "");
        if (!old.isEmpty() && !old.equals(key)) {
            detach();
            s.assertGeneration(generation);
            if (!store.getString("overlay", "").isEmpty()) throw new IOException("无法恢复本机偏好");
        }
        JSONObject obs = local();
        if (!key.equals(store.getString("overlay", ""))
                && !WorkerPreferences.persist(
                        store.edit()
                                .putString("overlay", key)
                                .putString("original", obs.toString())))
            throw new IOException("无法保存本机偏好");
        MobilePreferenceQueue q = new MobilePreferenceQueue(store.getString(key, ""));
        q.observe(obs);
        save(key, q);
        return q;
    }

    void changed() throws Exception {
        if (a.privateMode) return;
        synchronized (LOCK) {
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
            MobilePreferenceQueue q = capture(k);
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
            SharedPreferences target = a.prefs;
            synchronized (LOCK) {
                ensure(generation, target);
                MobilePreferenceQueue q = capture(owner());
                if (q.revision > 0 && q.edits.length() == 0) return;
            }
            sync();
        }
    }

    void sync() throws Exception {
        synchronized (SYNC) {
            long gen = generation;
            SharedPreferences target = a.prefs;
            ensure(gen, target);
            String k = owner();
            final String kind = s.kind();
            String path = "/api/v2/me/settings/" + kind;
            MobilePreferenceQueue q;
            JSONObject seed;
            synchronized (LOCK) {
                ensure(gen, target);
                q = capture(k);
                seed = new JSONObject(store.getString("original", "{}"));
                // Legacy builds projected remote settings into the general preference file with no
                // attribution.
                if (!a.getSharedPreferences("cloudtv_pref_baseline", 0).getAll().isEmpty())
                    seed = new JSONObject();
            }
            JSONObject remote =
                    fetch(
                            gen,
                            q.revision > 0 ? "GET" : "POST",
                            q.revision > 0 ? path : "/api/v2/me/settings/bootstrap",
                            q.revision > 0 ? null : new JSONObject().put("fields", seed));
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
                CloudTvSession.Reply reply =
                        s.call(
                                gen,
                                "PATCH",
                                path,
                                new JSONObject().put("fields", patch),
                                "If-Match",
                                "\"" + revision + "\"");
                if (reply.status == 412) {
                    if (attempt == 2) throw new IOException("设置已变化，稍后重试");
                    remote = fetch(gen, "GET", path, null);
                    continue;
                }
                reply.ok();
                remote = reply.json();
                synchronized (LOCK) {
                    ensure(gen, target);
                    q = capture(k);
                    JSONObject fields = remote.getJSONObject("fields");
                    for (String f : MobilePreferenceQueue.keys(patch))
                        if (q.edits.has(f) && MobilePreferenceQueue.eq(fields.opt(f), patch.opt(f)))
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

    private JSONObject fetch(long gen, String method, String path, JSONObject body)
            throws Exception {
        CloudTvSession.Reply r = s.call(gen, method, path, body, null, null);
        r.ok();
        return r.json();
    }
}
