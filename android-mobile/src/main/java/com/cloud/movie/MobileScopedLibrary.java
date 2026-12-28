package com.cloud.movie;

import android.content.SharedPreferences;
import java.util.*;
import org.json.*;

/** Presents public history/favorites and the current website's rows. Old or foreign rows remain on disk, never silently adopted. */
final class MobileScopedLibrary implements SharedPreferences {
    // All accounts share one movie file. On API 23-25 the disk queue needs the file's
    // monitor to finish earlier writes while commit() waits. Use one process lock even
    // across recreated activities, Context lookups and different views of that file.
    private static final Object LEGACY_MOVIE_LOCK = new Object();

    static Object writeLock(SharedPreferences file) {
        if (file instanceof MobileScopedLibrary) file = ((MobileScopedLibrary) file).raw;
        return android.os.Build.VERSION.SDK_INT < 26 ? LEGACY_MOVIE_LOCK : file;
    }

    private final SharedPreferences raw;
    private final String owner;
    private final MainActivity a;

    MobileScopedLibrary(MainActivity a, SharedPreferences raw, String owner) {
        this.a = a;
        this.raw = raw;
        this.owner = owner == null ? "" : owner;
    }

    private String activeOwner() {
        if (a.privateMode) return "";
        try {
            return owner.equals(CloudTvSession.get(a).owner()) ? owner : "";
        } catch (Exception signedOut) {
            return "";
        }
    }

    static SharedPreferences wrap(MainActivity a, SharedPreferences raw) {
        try {
            return new MobileScopedLibrary(
                    a, raw, a.privateMode ? "" : CloudTvSession.get(a).owner());
        } catch (Exception signedOut) {
            return new MobileScopedLibrary(a, raw, "");
        }
    }

    // Use an empty owner on BOTH reads and writes. The ordinary activity view also
    // contains the current account; a LAN merge must never see or replace those rows.
    static SharedPreferences forLan(MainActivity a, SharedPreferences raw) {
        return new MobileScopedLibrary(a, raw, "");
    }

    private String selected() {
        String scope = activeOwner();
        return scope.isEmpty()
                ? ""
                : a.getSharedPreferences("cloudtv_mobile_selection", 0).getString(scope, "");
    }

    private void select(String key) {
        String scope = activeOwner();
        if (key == null
                || scope.isEmpty()
                || !key.startsWith("ct@" + scope + "@")
                || a.config == null) return;
        for (Cms.Site item : a.config.sites)
            if (key.equals(item.key)) {
                a.getSharedPreferences("cloudtv_mobile_selection", 0)
                        .edit()
                        .putString(scope, key)
                        .apply();
                return;
            }
    }

    private static boolean list(String k) {
        return Prefs.WATCH_HISTORY.equals(k) || Prefs.FAVORITES.equals(k);
    }

    private static String site(JSONObject row) {
        return row.optString("site", row.optString("siteKey", row.optString("site_key", "")));
    }

    static boolean visible(String site, String owner) {
        if (site.startsWith("ct@"))
            return owner != null && !owner.isEmpty() && site.startsWith("ct@" + owner + "@");
        // No historic account attribution can be proved for old ct_ entries; preserve their bytes
        // but never activate.
        return !site.startsWith("ct_");
    }

    // One immutable projection per list. Compare the actual preferences value, since a
    // background cloud merge can replace it without going through this wrapper.
    private static final class Projection {
        final String source, scope, text;

        Projection(String source, String scope, String text) {
            this.source = source;
            this.scope = scope;
            this.text = text;
        }
    }

    private volatile Projection history, favorites;

    static final class FavoriteSnapshot {
        private final String source;
        final String visible;

        FavoriteSnapshot(String source, String visible) {
            this.source = source;
            this.visible = visible;
        }

        // A scoped view can be regenerated. Compare the backing string without exposing foreign
        // rows.
        boolean replacedWithSameContent(FavoriteSnapshot latest) {
            return source != latest.source && source.equals(latest.source);
        }
    }

    // Bind the revision and the filtered list in a single preferences read.
    static FavoriteSnapshot favoriteSnapshot(SharedPreferences prefs) {
        if (prefs instanceof MobileScopedLibrary) {
            MobileScopedLibrary scope = (MobileScopedLibrary) prefs;
            String source = scope.raw.getString(Prefs.FAVORITES, "[]");
            return new FavoriteSnapshot(source, scope.view(Prefs.FAVORITES, source));
        }
        String source = prefs.getString(Prefs.FAVORITES, "[]");
        return new FavoriteSnapshot(source, source);
    }

    private String view(String key, String src) {
        String scope = activeOwner();
        boolean playback = Prefs.WATCH_HISTORY.equals(key);
        Projection hit = playback ? history : favorites;
        if (hit != null && src == hit.source && scope.equals(hit.scope)) return hit.text;
        try {
            JSONArray rows = new JSONArray(src), out = new JSONArray();
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row != null && visible(site(row), scope)) out.put(row);
            }
            String result = out.length() == rows.length() ? src : out.toString();
            if (!scope.equals(activeOwner())) return "[]";
            Projection fresh = new Projection(src, scope, result);
            if (playback) history = fresh;
            else favorites = fresh;
            return result;
        } catch (JSONException malformed) {
            return "[]";
        }
    }

    private void replaceVisible(Editor editor, String key, String changed) {
        String scope = activeOwner();
        if (!owner.equals(scope)) return;
        try {
            String before = raw.getString(key, "[]");
            JSONArray rows = new JSONArray(before.isEmpty() ? "[]" : before);
            JSONArray next = new JSONArray(changed == null || changed.isEmpty() ? "[]" : changed),
                    out = new JSONArray();
            for (int i = 0; i < next.length(); i++) {
                JSONObject row = next.optJSONObject(i);
                if (row != null && visible(site(row), scope)) out.put(row);
            }
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row != null && !visible(site(row), scope)) out.put(row);
            }
            if (!scope.equals(activeOwner())) return;
            String merged = out.toString();
            if (merged == null) return;
            if (!scope.isEmpty()) ViewingLibrary.record(a, scope, editor, key, rows, out);
            editor.putString(key, merged);
        } catch (JSONException malformed) {
            /* Keep the original list and its pending edits. */
        }
    }

    public Map<String, ?> getAll() {
        Map<String, Object> r = new HashMap<>(raw.getAll());
        for (String key : new ArrayList<>(r.keySet()))
            if (key.startsWith("library.")) r.remove(key);
        r.put(Prefs.SELECTED_SITE, selected());
        for (String k : new String[] {Prefs.WATCH_HISTORY, Prefs.FAVORITES})
            if (r.get(k) instanceof String) r.put(k, view(k, (String) r.get(k)));
        return r;
    }

    public String getString(String k, String d) {
        if (Prefs.SELECTED_SITE.equals(k)) return selected();
        String v = raw.getString(k, d);
        return list(k) && v != null ? view(k, v) : v;
    }

    public Set<String> getStringSet(String k, Set<String> d) {
        return raw.getStringSet(k, d);
    }

    public int getInt(String k, int d) {
        return raw.getInt(k, d);
    }

    public long getLong(String k, long d) {
        return raw.getLong(k, d);
    }

    public boolean getBoolean(String k, boolean d) {
        return raw.getBoolean(k, d);
    }

    public float getFloat(String k, float d) {
        return raw.getFloat(k, d);
    }

    public boolean contains(String k) {
        return Prefs.SELECTED_SITE.equals(k) ? !selected().isEmpty() : raw.contains(k);
    }

    private final Map<OnSharedPreferenceChangeListener, OnSharedPreferenceChangeListener>
            listeners = new IdentityHashMap<>();

    public synchronized void registerOnSharedPreferenceChangeListener(
            OnSharedPreferenceChangeListener l) {
        if (l == null || listeners.containsKey(l)) return;
        OnSharedPreferenceChangeListener bridge = (p, k) -> l.onSharedPreferenceChanged(this, k);
        listeners.put(l, bridge);
        raw.registerOnSharedPreferenceChangeListener(bridge);
    }

    public synchronized void unregisterOnSharedPreferenceChangeListener(
            OnSharedPreferenceChangeListener l) {
        OnSharedPreferenceChangeListener bridge = listeners.remove(l);
        if (bridge != null) raw.unregisterOnSharedPreferenceChangeListener(bridge);
    }

    interface FavoriteGuard {
        boolean current();
    }

    // Observe the raw edits after replaceVisible has combined the owner's rows and
    // staged any website event. Replaying a scoped edit to undo it would mint another event.
    Editor favoriteEdit(FavoriteGuard guard) {
        return new Edit(new FavoriteWrite(raw, raw.edit(), guard));
    }

    static final class FavoriteWrite implements Editor {
        private final SharedPreferences file;
        private final Editor edit;
        private final Map<String, String> changes = new LinkedHashMap<>();
        private final FavoriteGuard guard;

        FavoriteWrite(SharedPreferences file, Editor edit, FavoriteGuard guard) {
            this.file = file;
            this.edit = edit;
            this.guard = guard;
        }

        public Editor putString(String key, String value) {
            changes.put(key, value);
            edit.putString(key, value);
            return this;
        }

        public Editor remove(String key) {
            changes.put(key, null);
            edit.remove(key);
            return this;
        }

        // The only non-string affected by a favorite toggle is a removed pin rank.
        private Object read(String key) {
            if (!file.contains(key)) return null;
            if (key.contains(".rank.")) return file.getInt(key, 0);
            return file.getString(key, null);
        }

        public boolean commit() {
            if (!changes.containsKey(Prefs.FAVORITES) || (guard != null && !guard.current()))
                return false;
            Map<String, Object> before = new LinkedHashMap<>();
            for (String key : changes.keySet()) before.put(key, read(key));
            boolean saved = false;
            try {
                saved = WorkerPreferences.persist(edit);
                return saved;
            } finally {
                // API 23+ can publish the in-memory map before a negative disk receipt.
                // Keep the movie lock until restoration, and never replace a newer value.
                if (!saved) {
                    Editor undo = null;
                    for (String key : changes.keySet()) {
                        Object previous = before.get(key);
                        if (Objects.equals(previous, changes.get(key))
                                || !Objects.equals(read(key), changes.get(key))) continue;
                        if (undo == null) undo = file.edit();
                        if (previous == null) undo.remove(key);
                        else if (previous instanceof Integer) undo.putInt(key, (Integer) previous);
                        else undo.putString(key, (String) previous);
                    }
                    if (undo != null) WorkerPreferences.persist(undo);
                }
            }
        }

        public void apply() {
            throw new UnsupportedOperationException();
        }

        public Editor clear() {
            throw new UnsupportedOperationException();
        }

        public Editor putInt(String k, int v) {
            throw new UnsupportedOperationException();
        }

        public Editor putLong(String k, long v) {
            throw new UnsupportedOperationException();
        }

        public Editor putBoolean(String k, boolean v) {
            throw new UnsupportedOperationException();
        }

        public Editor putFloat(String k, float v) {
            throw new UnsupportedOperationException();
        }

        public Editor putStringSet(String k, Set<String> v) {
            throw new UnsupportedOperationException();
        }
    }

    public Editor edit() {
        return new Edit(raw.edit());
    }

    private final class Edit implements Editor {
        private final Editor e;
        private final LinkedHashMap<String, String> changes = new LinkedHashMap<>();
        private boolean clear;

        Edit(Editor editor) {
            e = editor;
        }

        public Editor putString(String k, String v) {
            if (Prefs.SELECTED_SITE.equals(k)) {
                changes.put(k, v);
                return this;
            }
            if (list(k)) changes.put(k, v);
            else e.putString(k, v);
            return this;
        }

        public Editor putStringSet(String k, Set<String> v) {
            e.putStringSet(k, v);
            return this;
        }

        public Editor putFloat(String k, float v) {
            e.putFloat(k, v);
            return this;
        }

        public Editor putInt(String k, int v) {
            e.putInt(k, v);
            return this;
        }

        public Editor putLong(String k, long v) {
            e.putLong(k, v);
            return this;
        }

        public Editor putBoolean(String k, boolean v) {
            e.putBoolean(k, v);
            return this;
        }

        public Editor remove(String k) {
            if (Prefs.SELECTED_SITE.equals(k)) return this;
            if (list(k)) changes.put(k, null);
            else e.remove(k);
            return this;
        }

        public Editor clear() {
            clear = true;
            return this;
        }

        private void prepare() {
            if (clear) {
                // A UI preference reset cannot destroy another account's offline work.
                for (String k : raw.getAll().keySet())
                    if (!list(k) && !k.startsWith("library.")) e.remove(k);
                // Only explicit list edits may generate remote deletions.
            }
            for (Map.Entry<String, String> ent : changes.entrySet()) {
                if (Prefs.SELECTED_SITE.equals(ent.getKey())) select(ent.getValue());
                else replaceVisible(e, ent.getKey(), ent.getValue());
            }
        }

        // A playback projection may hold the write lock while merging and persisting a library.
        // Unrelated settings, including crash markers, must not wait for that monitor.
        public boolean commit() {
            if (!clear && changes.isEmpty()) return e.commit();
            synchronized (writeLock(raw)) {
                prepare();
                return e.commit();
            }
        }

        public void apply() {
            if (!clear && changes.isEmpty()) {
                e.apply();
                return;
            }
            // The selected website source has its own owner-scoped preference file.
            // A navigation tap must not wait for the history writer.
            if (!clear && changes.size() == 1 && changes.containsKey(Prefs.SELECTED_SITE)) {
                select(changes.get(Prefs.SELECTED_SITE));
                e.apply();
                return;
            }
            synchronized (writeLock(raw)) {
                prepare();
                e.apply();
            }
        }
    }
}
