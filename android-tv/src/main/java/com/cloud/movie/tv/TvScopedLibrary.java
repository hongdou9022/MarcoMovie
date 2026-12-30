package com.cloud.movie.tv;

import android.content.SharedPreferences;
import java.util.*;
import org.json.*;

/** Presents public history/favorites and the current website's rows. Old or foreign rows remain on disk, never silently adopted. */
final class TvScopedLibrary implements SharedPreferences {
    private final SharedPreferences raw;
    private final String owner;
    private final MainActivity a;
    private final long generation;

    private TvScopedLibrary(MainActivity a, SharedPreferences raw, String owner, long generation) {
        this.a = a;
        this.raw = raw;
        this.owner = owner;
        this.generation = generation;
    }

    private String activeOwner() {
        if (a.privateMode || owner.isEmpty()) return "";
        try {
            CloudTvTvStation session = CloudTvTvStation.of(a);
            return owner.equals(session.accountScope()) && session.generation() == generation
                    ? owner
                    : "";
        } catch (Exception signedOut) {
            return "";
        }
    }

    static SharedPreferences wrap(MainActivity a, SharedPreferences raw) {
        CloudTvTvStation session = CloudTvTvStation.of(a);
        long generation = session.generation();
        try {
            return new TvScopedLibrary(
                    a, raw, a.privateMode ? "" : session.accountScope(), generation);
        } catch (Exception signedOut) {
            return new TvScopedLibrary(a, raw, "", generation);
        }
    }

    // Use an empty owner on BOTH reads and writes. The ordinary activity view also
    // contains the current account; a LAN merge must never see or replace those rows.
    static SharedPreferences forLan(MainActivity a, SharedPreferences raw) {
        return new TvScopedLibrary(a, raw, "", 0L);
    }

    private String selected() {
        String scope = activeOwner();
        return scope.isEmpty()
                ? ""
                : a.getSharedPreferences("cloudtv_tv_selection", 0).getString(scope, "");
    }

    private void select(String key) {
        String scope = activeOwner();
        if (key == null
                || scope.isEmpty()
                || !key.startsWith("ct@" + scope + "@")
                || a.config == null) return;
        for (Cms.Site item : a.config.sites)
            if (key.equals(item.key)) {
                a.getSharedPreferences("cloudtv_tv_selection", 0)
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

    // The TV dock and focus callbacks repeatedly request the same list. Retain only
    // the latest immutable result, never parsed rows or a process-wide activity cache.
    private static final class LastList {
        final String rawText, viewer, filtered;

        LastList(String text, String scope, String result) {
            rawText = text;
            viewer = scope;
            filtered = result;
        }
    }

    private volatile LastList last;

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
        if (prefs instanceof TvScopedLibrary) {
            TvScopedLibrary scope = (TvScopedLibrary) prefs;
            String source = scope.raw.getString(Prefs.FAVORITES, "[]");
            return new FavoriteSnapshot(source, scope.view(source));
        }
        String source = prefs.getString(Prefs.FAVORITES, "[]");
        return new FavoriteSnapshot(source, source);
    }

    private String view(String src) {
        String scope = activeOwner();
        LastList previous = last;
        if (previous != null && src == previous.rawText && scope.equals(previous.viewer))
            return previous.filtered;
        try {
            JSONArray rows = new JSONArray(src), out = new JSONArray();
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row != null && visible(site(row), scope)) out.put(row);
            }
            String result = rows.length() == out.length() ? src : out.toString();
            if (!scope.equals(activeOwner())) return "[]";
            last = new LastList(src, scope, result);
            return result;
        } catch (JSONException malformed) {
            return "[]";
        }
    }

    private static void appendRows(JSONArray out, JSONArray rows, String scope, boolean selected) {
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row != null && visible(site(row), scope) == selected) out.put(row);
        }
    }

    public Map<String, ?> getAll() {
        Map<String, Object> r = new HashMap<>(raw.getAll());
        for (String key : new ArrayList<>(r.keySet()))
            if (key.startsWith("library.")) r.remove(key);
        r.put(Prefs.SELECTED_SITE, selected());
        for (String k : new String[] {Prefs.WATCH_HISTORY, Prefs.FAVORITES})
            if (r.get(k) instanceof String) r.put(k, view((String) r.get(k)));
        return r;
    }

    public String getString(String k, String d) {
        if (Prefs.SELECTED_SITE.equals(k)) return selected();
        String v = raw.getString(k, d);
        return list(k) && v != null ? view(v) : v;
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

    public Editor edit() {
        return new Edit();
    }

    private final class Edit implements Editor {
        private final Editor e = raw.edit();
        private final LinkedHashMap<String, String> changes = new LinkedHashMap<>();
        private boolean clear;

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
                String k = ent.getKey();
                if (Prefs.SELECTED_SITE.equals(k)) {
                    select(ent.getValue());
                    continue;
                }
                if (!owner.equals(activeOwner())) continue;
                try {
                    String original = raw.getString(k, "[]"), updated = ent.getValue();
                    JSONArray old = new JSONArray(original.isEmpty() ? "[]" : original);
                    JSONArray input =
                            new JSONArray(updated == null || updated.isEmpty() ? "[]" : updated);
                    JSONArray combined = new JSONArray();
                    appendRows(combined, input, owner, true);
                    appendRows(combined, old, owner, false);
                    String result = combined.toString();
                    if (result == null || !owner.equals(activeOwner())) continue;
                    if (!owner.isEmpty()) ViewingLibrary.record(a, owner, e, k, old, combined);
                    e.putString(k, result);
                } catch (JSONException malformed) {
                    /* Do not erase a recoverable list. */
                }
            }
        }

        // Ordinary settings must not queue behind library projection or its disk acknowledgement.
        // A list merge, in contrast, must stay atomic with the matching outbox changes.
        public boolean commit() {
            WorkerPreferences.requireWorker();
            if (!clear && changes.isEmpty()) return WorkerPreferences.persist(e);
            synchronized (raw) {
                prepare();
                return WorkerPreferences.persist(e);
            }
        }

        public void apply() {
            if (!clear && changes.isEmpty()) {
                e.apply();
                return;
            }
            synchronized (raw) {
                prepare();
                e.apply();
            }
        }
    }
}
