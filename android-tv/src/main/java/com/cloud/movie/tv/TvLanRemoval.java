package com.cloud.movie.tv;

import android.content.SharedPreferences;
import com.cloud.movie.sync.LanLibrary;
import java.io.IOException;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** Explicit removals from TV's old, public library. Never called from playback or reset. */
final class TvLanRemoval {
    private TvLanRemoval() {}

    static boolean publicKey(String key) {
        return LanLibrary.publicKey(key);
    }

    interface Current {
        boolean valid();
    }

    static void confirmHistory(
            MainActivity a,
            WatchHistory.Entry target,
            Collection<String> matches,
            Runnable reload) {
        if (a.privateMode || a.prefs == null) return;
        final SharedPreferences prefs = a.prefs;
        final Object screen = a.current;
        final int page = a.generation;
        final long account = CloudTvTvStation.of(a).generation();
        final long epoch = WatchHistory.restoreEpoch();
        final String shown = prefs.getString(Prefs.WATCH_HISTORY, "[]");
        final String targetKey = target.key();
        final long updated = target.updated;
        final int position = target.position;
        final Set<String> keys = new HashSet<>();
        for (String key : matches) if (publicKey(key)) keys.add(key);
        keys.add(targetKey);
        Current current =
                () ->
                        !a.privateMode
                                && a.current == screen
                                && a.generation == page
                                && a.prefs == prefs
                                && !a.isFinishing()
                                && !a.isDestroyed()
                                && account == CloudTvTvStation.of(a).generation()
                                && epoch == WatchHistory.restoreEpoch();
        new AppDialog.Builder(a)
                .setTitle("移除观看记录？")
                .setMessage("移除本机这组记录中的 " + keys.size() + " 条普通来源记录。下次局域网同步也会移除这些记录，不影响网站账号。")
                .setNegativeButton("取消", null)
                .setPositiveButton(
                        "移除",
                        (d, n) ->
                                WatchHistory.STORAGE_EXECUTOR.execute(
                                        () -> {
                                            if (!current.valid()) return;
                                            try {
                                                SharedPreferences raw =
                                                        a.getSharedPreferences(Prefs.FILE, 0);
                                                synchronized (WatchHistory.PERSISTENCE_LOCK) {
                                                    synchronized (raw) {
                                                        if (!current.valid()) return;
                                                        if (!shown.equals(
                                                                        prefs.getString(
                                                                                Prefs.WATCH_HISTORY,
                                                                                "[]"))
                                                                || WatchHistory.isCorrupted()
                                                                || raw.getBoolean(
                                                                        WatchHistory.CORRUPTED_PREF,
                                                                        false)) {
                                                            throw new IOException();
                                                        }
                                                        boolean unchanged = false;
                                                        for (WatchHistory.Entry entry :
                                                                WatchHistory.read(shown)) {
                                                            if (targetKey.equals(entry.key())
                                                                    && entry.updated == updated
                                                                    && entry.position == position)
                                                                unchanged = true;
                                                        }
                                                        if (!unchanged) throw new IOException();
                                                        delete(
                                                                raw,
                                                                false,
                                                                keys,
                                                                System.currentTimeMillis(),
                                                                current);
                                                    }
                                                }
                                            } catch (Exception failed) {
                                                a.ui.post(
                                                        () -> {
                                                            if (current.valid())
                                                                a.toast("记录已变化或未能保存，请刷新后重试");
                                                        });
                                                return;
                                            }
                                            a.ui.post(
                                                    () -> {
                                                        if (!current.valid()) return;
                                                        a.invalidateWatchHistoryCache();
                                                        if (reload != null) reload.run();
                                                    });
                                        }))
                .show();
    }

    // Called under the same raw preferences monitor as the website projection. Keep
    // every unselected JSON object, including foreign accounts and unknown fields.
    static void delete(
            SharedPreferences raw,
            boolean favorite,
            Collection<String> keys,
            long now,
            Current current)
            throws Exception {
        WorkerPreferences.requireWorker();
        if (!Thread.holdsLock(raw) || keys.isEmpty() || !current.valid()) throw new IOException();
        String field = favorite ? Prefs.FAVORITES : Prefs.WATCH_HISTORY;
        String before = raw.getString(field, "[]");
        String oldMarkers = raw.getString(Prefs.SYNC_TOMBSTONES, null);
        CloudSync.Tombstones markers = CloudSync.Tombstones.read(oldMarkers);
        JSONArray rows = new JSONArray(before), next = new JSONArray();
        Set<String> removed = new HashSet<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            String site = row.optString("site"), id = row.optString("id");
            String key = site + "\n" + id;
            if (!keys.contains(key) || !publicKey(site) || id.isEmpty()) {
                next.put(row);
                continue;
            }
            if (!removed.add(key)) throw new IOException();
            if (favorite) {
                long added = markers.get("add:" + key);
                if (added == Long.MAX_VALUE) throw new IOException();
                markers.putMax("fav:" + key, Math.max(now, added + 1L));
                markers.stamps.remove("add:" + key);
            } else {
                long updated = row.optLong("updated");
                if (updated <= 0) updated = row.optLong("updatedAt", row.optLong("updated_at"));
                if (updated <= 0) updated = row.optLong("timestamp", row.optLong("time"));
                markers.putMax("hist:" + key, Math.max(now, updated));
            }
        }
        if (!removed.containsAll(keys) || !current.valid()) throw new IOException();
        String changed = next.toString(), stamps = markers.json();
        if (changed == null || stamps == null) throw new IOException();
        JSONObject retained = new JSONObject(stamps);
        for (String key : removed) {
            if (!retained.has((favorite ? "fav:" : "hist:") + key)) throw new IOException();
        }
        if (!current.valid()) throw new IOException();
        if (!WorkerPreferences.persist(
                raw.edit().putString(field, changed).putString(Prefs.SYNC_TOMBSTONES, stamps))) {
            // Android may have updated its in-process map even though disk acknowledgement failed.
            SharedPreferences.Editor undo = raw.edit().putString(field, before);
            if (oldMarkers == null) undo.remove(Prefs.SYNC_TOMBSTONES);
            else undo.putString(Prefs.SYNC_TOMBSTONES, oldMarkers);
            undo.apply();
            throw new IOException();
        }
    }
}
