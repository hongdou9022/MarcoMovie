package com.cloud.movie;

import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** One serialized writer per app. All persistent state is scoped by server and immutable user ID. */
final class ViewingLibrary {
    private static final ScheduledExecutorService IO = Executors.newSingleThreadScheduledExecutor();
    private static final Map<String, ScheduledFuture<?>> alarms = new HashMap<>();
    // No wall-clock heartbeat. A sample is local storage; only an explicit boundary may promote it.
    private static final String PROCESS = UUID.randomUUID().toString();

    private String sampleKey(String site, String id) {
        return setting + "sample." + key("history", site, id);
    }

    private static final Map<String, Long> seeks = new ConcurrentHashMap<>();

    static void userSeek(MainActivity a, int position) {
        if (a != null) userSeek(a, a.playingBookmark, position);
    }

    static void userSeek(MainActivity a, WatchHistory.Entry e, int position) {
        try {
            ViewingLibrary s = new ViewingLibrary(a);
            if (e != null) e.resumeFloor = 0;
            Observation trial = observation;
            if (trial != null
                    && e != null
                    && s.owner.equals(trial.owner)
                    && s.generation == trial.generation
                    && trial.site.equals(e.site)
                    && trial.id.equals(e.id))
                synchronized (trial) {
                    trial.jumped = true;
                    trial.clock = 0;
                    trial.observedMs = 0;
                }
            if (e != null && e.site.startsWith(s.prefix))
                seeks.put(
                        s.pending
                                + s.key("progress", e.site, e.id)
                                + "."
                                + LibraryWire.episode(e.json()),
                        System.currentTimeMillis());
        } catch (Exception ignored) {
        }
    }

    private static final Map<String, Long> due = new HashMap<>();
    private final MainActivity a;
    private final CloudTvSession account;
    private final long generation;
    private final String owner, device, prefix, pending, setting;
    private final SharedPreferences raw;
    private final Object writeLock;
    private SQLiteDatabase db;

    private ViewingLibrary(MainActivity a) throws Exception {
        if (a == null || a.privateMode) throw new IOException();
        this.a = a;
        account = CloudTvSession.get(a);
        generation = account.generation();
        owner = account.owner();
        device = account.deviceId();
        if (!owner.matches("[a-f0-9]{64}") || device.isEmpty()) throw new IOException();
        prefix = "ct@" + owner + "@ct_";
        setting = "library." + owner + ".";
        pending = setting + "edit.";
        raw = a.getSharedPreferences(Prefs.FILE, 0);
        writeLock = MobileScopedLibrary.writeLock(raw);
        check();
    }

    private void check() throws Exception {
        account.assertGeneration(generation);
        if (a.privateMode || !owner.equals(account.owner()) || !device.equals(account.deviceId()))
            throw new IOException();
    }

    static boolean identityReady(MainActivity a, String site) {
        try {
            ViewingLibrary lib = new ViewingLibrary(a);
            return site != null
                    && site.startsWith(lib.prefix)
                    && lib.enabled()
                    && lib.raw.getInt(lib.setting + "wire", 1) == 2;
        } catch (Exception ignored) {
            return false;
        }
    }

    static int recoveryMode(MainActivity a) {
        try {
            ViewingLibrary lib = new ViewingLibrary(a);
            return lib.raw.getInt(lib.setting + "stallMode", 0);
        } catch (Exception unavailable) {
            return 3;
        }
    }

    private boolean enabled() {
        return raw.getBoolean(setting + "enabled", true);
    }

    private String key(String kind, String site, String id) {
        return kind + "." + LibraryWire.label(site + "\n" + id);
    }

    private static Map<String, JSONObject> managed(String json, String prefix) throws Exception {
        return managed(new JSONArray(json == null || json.isEmpty() ? "[]" : json), prefix);
    }

    private static Map<String, JSONObject> managed(JSONArray list, String prefix) {
        Map<String, JSONObject> rows = new LinkedHashMap<>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject row = list.optJSONObject(i);
            if (row != null && row.optString("site").startsWith(prefix))
                rows.put(cardKey(row), row);
        }
        return rows;
    }

    private static String cardKey(JSONObject row) {
        String key = row.optString("site") + "\n" + row.optString("id");
        if (!row.optString("cloudMapping").isEmpty() && !row.optString("cloudMedia").isEmpty())
            key += "\n" + row.optString("cloudMedia");
        return key;
    }

    // Save the intent in the same preferences edit as the legacy UI projection.
    static void record(
            MainActivity a,
            String owner,
            SharedPreferences.Editor edit,
            String field,
            JSONArray before,
            JSONArray after) {
        if (owner.isEmpty() || a.privateMode || after == null) return;
        try {
            ViewingLibrary s = new ViewingLibrary(a);
            if (!owner.equals(s.owner)) return;
            boolean favorites = Prefs.FAVORITES.equals(field);
            String kind = favorites ? "favorite" : "history";
            Map<String, JSONObject> prior = managed(before, s.prefix),
                    next = managed(after, s.prefix);
            long delay = Long.MAX_VALUE;
            for (Map.Entry<String, JSONObject> item : next.entrySet()) {
                JSONObject row = item.getValue(), old = prior.get(item.getKey());
                if (old != null && favorites) continue;
                // Most cards survive a checkpoint unchanged. Skip canonicalization for
                // identical inputs, including the potentially expensive local-episode hash.
                boolean unchanged =
                        old != null
                                && row.optLong("updated") == old.optLong("updated")
                                && row.optLong("position") == old.optLong("position");
                if (unchanged
                        && row.optInt("index") == old.optInt("index")
                        && row.optString("episode").equals(old.optString("episode"))
                        && row.optString("id").equals(old.optString("id"))) continue;
                String ep = favorites ? "" : LibraryWire.episode(row);
                boolean first = old == null || !ep.equals(LibraryWire.episode(old));
                if (unchanged && !first) continue;
                if (!favorites && s.quarantine(row)) continue;
                if (!favorites) {
                    String openingKey =
                            s.setting
                                    + s.key(
                                            "openingEpisode",
                                            row.getString("site"),
                                            row.getString("id"));
                    String episode = ep;
                    if (row.optLong("position") == 0) {
                        // A preview isn't a viewing event. Carry its transition across the first
                        // real frame/save.
                        if (first) edit.putString(openingKey, episode);
                        continue;
                    }
                    if (episode.equals(s.raw.getString(openingKey, null))) {
                        first = true;
                        edit.remove(openingKey);
                    }
                }
                if (!favorites) {
                    String site = row.getString("site"), id = row.getString("id");
                    String k = s.sampleKey(site, id);
                    JSONObject saved = new JSONObject(s.raw.getString(k, "{}"));
                    JSONObject priorSample = saved.optJSONObject("row");
                    boolean same =
                            priorSample != null
                                    && ep.equals(saved.optString("ep"))
                                    && row.optString("cloudMedia")
                                            .equals(priorSample.optString("cloudMedia"))
                                    && row.optString("cloudEdition", "main")
                                            .equals(
                                                    saved.optString(
                                                            "editionHint",
                                                            priorSample.optString(
                                                                    "cloudEdition", "main")));
                    long observed = same ? saved.optLong("observed", s.cursor()) : s.cursor();
                    if (!same
                            && priorSample != null
                            && s.reservedProgress(site, id, saved.optString("ep")))
                        s.retainSample(edit, saved);
                    boolean completed = LibraryWire.complete(row);
                    boolean becameComplete =
                            completed && (old == null || !LibraryWire.complete(old));
                    boolean seek =
                            seeks.containsKey(s.pending + s.key("progress", site, id) + "." + ep);
                    if (!first && !becameComplete && !seek && !WatchHistory.atPlaybackBoundary()) {
                        if (old != null && old.optLong("position") == row.optLong("position"))
                            continue;
                        JSONObject sample =
                                new JSONObject()
                                        .put("ep", ep)
                                        .put("row", sampleRow(row))
                                        .put("process", PROCESS)
                                        .put("gen", s.generation)
                                        .put("observed", observed);
                        if (s.raw.getInt(s.setting + "wire", 1) == 2) {
                            if (same
                                    && saved.has("capturedSource")
                                    && saved.optLong("captureCursor", -1) == s.cursor()) {
                                sample.put("capturedSource", saved.getString("capturedSource"))
                                        .put(
                                                "capturedSourceRevision",
                                                saved.optLong("capturedSourceRevision"));
                                for (String fieldName :
                                        new String[] {"capturedMedia", "capturedEpisode", "mapped"})
                                    if (saved.has(fieldName))
                                        sample.put(fieldName, saved.get(fieldName));
                                JSONObject prevRow = saved.optJSONObject("row");
                                if (prevRow != null && prevRow.has("cloudEdition"))
                                    sample.getJSONObject("row")
                                            .put("cloudEdition", prevRow.getString("cloudEdition"));
                            } else {
                                JSONObject sampleData = sample.getJSONObject("row");
                                s.recordEdition(sampleData);
                                s.stampSource(sample, sampleData);
                            }
                            sample.put("captureCursor", s.cursor())
                                    .put("editionHint", row.optString("cloudEdition", "main"));
                        }
                        if (s.reservedProgress(site, id, ep)) {
                            s.retainSample(edit, sample);
                            edit.remove(k);
                        } else edit.putString(k, sample.toString());
                        continue; // not in the outbox: refresh, favorite and retries cannot
                        // transmit this sample
                    }
                    // Only the two events from this same first frame can share a v2 opening.
                    String opening =
                            first && s.raw.getInt(s.setting + "wire", 1) == 2
                                    ? LibraryWire.uuid()
                                    : null;
                    // Revisiting an unresolved episode must not move the peer's history anchor.
                    if ((first
                                    || s.raw.getBoolean(
                                            s.setting + "redirect." + s.key(kind, site, id), false)
                                    || !s.raw.getBoolean(
                                            s.setting + "seen." + s.key(kind, site, id), false))
                            && !s.reservedProgress(site, id, ep))
                        s.stage(edit, kind, row, false, s.cursor(), opening);
                    s.stage(edit, "progress", row, false, observed, opening);
                    edit.remove(k);
                } else s.stage(edit, kind, row, false);
                delay = 250;
            }
            for (Map.Entry<String, JSONObject> old : prior.entrySet())
                if (!next.containsKey(old.getKey())) {
                    if (!favorites && next.size() >= WatchHistory.LIMIT) {
                        JSONObject retired = old.getValue();
                        edit.remove(
                                s.sampleKey(retired.getString("site"), retired.getString("id")));
                        continue;
                    }
                    s.stage(edit, kind, old.getValue(), true);
                    delay = 250;
                }
            if (delay < Long.MAX_VALUE && s.enabled()) s.schedule(delay);
        } catch (Exception ignored) {
            /* No valid native session or malformed legacy data. */
        }
    }

    // Capture the source watermark when the intent is made, not when an offline queue later drains.
    private boolean ownsSample(JSONObject target, boolean single) throws JSONException {
        if (target.optString("cloudMedia").isEmpty()) return true;
        JSONObject sample =
                new JSONObject(
                        raw.getString(
                                sampleKey(target.optString("site"), target.optString("id")), "{}"));
        if (!target.optString("cloudMedia").equals(sample.optString("capturedMedia"))) return false;
        return !single
                || (target.optString("cloudEdition")
                                .equals(sample.getJSONObject("row").optString("cloudEdition"))
                        && target.optString("cloudEpisode")
                                .equals(sample.optString("capturedEpisode")));
    }

    private void stampSource(JSONObject event, JSONObject row) throws Exception {
        if (raw.getInt(setting + "wire", 1) != 2) return;
        String line = LibraryWire.line(row.optString("site"), owner),
                id = row.optString("id"),
                ed = row.optString("cloudEdition", "main");
        if (!LibraryWire.safe(line, 128)) return;
        File f = new File(a.getNoBackupFilesDir(), "library-" + owner + ".db");
        if (!f.isFile()) return;
        try (SQLiteDatabase d =
                        SQLiteDatabase.openDatabase(
                                f.getPath(), null, SQLiteDatabase.OPEN_READONLY);
                Cursor c =
                        d.rawQuery(
                                "SELECT value,rev FROM entity WHERE kind='source' AND ref=?",
                                new String[] {line + "\n" + id + "\n" + ed})) {
            String found = "";
            long rev = 0;
            boolean hasAny = false;
            while (c.moveToNext()) {
                hasAny = true;
                JSONObject v = new JSONObject(c.getString(0));
                String target =
                        MobileEpisodeScope.target(
                                v,
                                MobileEpisodeScope.coordinate(row),
                                MobileEpisodeScope.nice(
                                        row.optString("episode"), LibraryWire.episode(row)));
                if (target.isEmpty()) continue;
                if (!found.isEmpty()) {
                    event.put("conflict", "来源范围不唯一，待核对");
                    return;
                }
                found = v.getString("sourceId");
                rev = c.getLong(1);
                event.put("capturedMedia", v.getString("mediaId")).put("capturedEpisode", target);
                if (!plainActive(v) && !row.optString("cloudMedia").isEmpty())
                    event.put("mapped", true);
            }
            if (found.isEmpty() && hasAny) {
                event.put("conflict", "当前分集无已核实的来源范围");
                return;
            }
            event.put("capturedSource", found).put("capturedSourceRevision", rev);
            check();
        }
    }

    private static JSONObject sampleRow(JSONObject row) throws JSONException {
        JSONObject minimal = new JSONObject();
        for (String field :
                new String[] {
                    "site",
                    "id",
                    "title",
                    "position",
                    "duration",
                    "episode",
                    "index",
                    "updated",
                    "mediaYear",
                    "doubanId",
                    "cloudEdition",
                    "cloudMedia",
                    "tmdbSeriesId",
                    "tmdbMovieId",
                    "director",
                    "actor",
                    "region",
                    "trialMedia",
                    "trialSource",
                    "trialSourceRev",
                    "trialCursor",
                    "trialEvidence",
                    "trialNatural",
                    "tmdbKey",
                    "originProfile"
                }) if (row.has(field)) minimal.put(field, row.get(field));
        // This local field only travels with the original sample, never the history projection.
        String anchor = WatchHistory.writingAnchor();
        if (anchor != null && !anchor.isEmpty()) minimal.put("_resumeAnchor", anchor);
        return minimal;
    }

    private boolean reservedProgress(String site, String id, String ep) throws JSONException {
        String value = raw.getString(pending + key("progress", site, id) + "." + ep, null);
        if (value == null) return false;
        JSONObject event = new JSONObject(value);
        return event.has("conflict")
                || event.has("explicit")
                || event.optBoolean("awaitingPosition");
    }

    // A later sample is evidence, not a playback decision. Keep one per exact target
    // outside both the upload queue and the active sample used by resume().
    private void retainSample(SharedPreferences.Editor editor, JSONObject sample)
            throws JSONException {
        JSONObject row = sample.getJSONObject("row");
        String identity =
                row.getString("id")
                        + "\n"
                        + sample.getString("ep")
                        + "\n"
                        + row.optString("cloudEdition", "main")
                        + "\n"
                        + row.optString("cloudMedia")
                        + "\n"
                        + sample.optString("capturedMedia")
                        + "\n"
                        + sample.optString("capturedEpisode")
                        + "\n"
                        + sample.optString("capturedSource");
        editor.putString(
                setting + key("retained", row.getString("site"), identity), sample.toString());
    }

    private boolean stage(
            SharedPreferences.Editor edit, String kind, JSONObject row, boolean remove)
            throws Exception {
        return stage(edit, kind, row, remove, cursor());
    }

    private boolean stage(
            SharedPreferences.Editor edit,
            String kind,
            JSONObject row,
            boolean remove,
            long observed)
            throws Exception {
        return stage(edit, kind, row, remove, observed, null);
    }

    private boolean stage(
            SharedPreferences.Editor edit,
            String kind,
            JSONObject row,
            boolean remove,
            long observed,
            String opening)
            throws Exception {
        String site = row.getString("site"), id = row.getString("id");
        if (!LibraryWire.safe(LibraryWire.line(site, owner), 128) || !LibraryWire.safe(id, 256))
            return false;
        String k = key(kind, site, id);
        if (remove && kind.equals("history") && ownsSample(row, false))
            edit.remove(setting + key("openingEpisode", site, id)).remove(sampleKey(site, id));
        if (remove && kind.equals("favorite")) {
            String pin = pending + key("pin", site, id);
            String value = raw.getString(pin, null);
            if (value != null && !new JSONObject(value).has("conflict")) edit.remove(pin);
            edit.remove(setting + key("rank", site, id));
        }
        if (kind.equals("progress")) k += "." + LibraryWire.episode(row);
        JSONObject minimal = sampleRow(row);
        recordEdition(minimal);
        if (!minimal.has("originProfile")) {
            JSONObject facts = MobileOriginCredits.get(a, site, id);
            if (facts.length() > 0) minimal.put("originProfile", facts);
        }
        JSONObject change =
                new JSONObject()
                        .put("type", kind)
                        .put("row", minimal)
                        .put("remove", remove)
                        .put("boundaryVersion", 1)
                        .put("stamp", LibraryWire.uuid())
                        .put("at", System.currentTimeMillis())
                        .put("observed", observed)
                        .put("local", !enabled());
        if (remove && kind.equals("history") && !row.optString("cloudMedia").isEmpty()) {
            minimal.put("cloudEdition", row.optString("cloudEdition", "main"));
            minimal.put("cloudEpisode", row.optString("cloudEpisode"));
            k = kind + "." + LibraryWire.label(cardKey(row));
        } else if (kind.equals("progress") || kind.equals("history")) stampSource(change, minimal);
        if (kind.equals("history") && !remove && change.has("capturedMedia")) {
            edit.putBoolean(
                    setting + "seen." + k,
                    true); // retire the initial upstream-only card after acknowledgement
            if (change.optBoolean("mapped"))
                k = key(kind, site, id + "\n" + change.getString("capturedMedia"));
        }
        String anchor = minimal.optString("_resumeAnchor", row.optString("_resumeAnchor"));
        minimal.remove("_resumeAnchor");
        if (!remove && !anchor.isEmpty()) {
            String[] parts = anchor.split(":", -1);
            if (kind.equals("progress") && !parts[0].isEmpty())
                change.put("resumeAnchor", parts[0]);
            if (parts.length == 3)
                change.put("resumeRevision", parts[1]).put("resumePosition", parts[2]);
        }
        Long seekAt = seeks.get(pending + k);
        String queued = raw.getString(pending + k, null);
        if (queued != null) {
            JSONObject prior = new JSONObject(queued);
            if (kind.equals("history")
                    && !remove
                    && (prior.has("conflict") || prior.optBoolean("remove"))) return false;
            if (kind.equals("progress")
                    && (prior.has("conflict")
                            || prior.has("explicit")
                            || prior.optBoolean("awaitingPosition"))) {
                // A new playback boundary is not consent to replace the disputed version.
                // Keep its current position separately, including a changed season/source.
                JSONObject sample =
                        new JSONObject()
                                .put("ep", LibraryWire.episode(minimal))
                                .put("row", minimal)
                                .put("process", PROCESS)
                                .put("gen", generation)
                                .put("observed", observed)
                                .put("captureCursor", cursor())
                                .put("editionHint", row.optString("cloudEdition", "main"));
                for (String field :
                        new String[] {
                            "capturedSource",
                            "capturedSourceRevision",
                            "capturedMedia",
                            "capturedEpisode",
                            "mapped",
                            "conflict"
                        }) if (change.has(field)) sample.put(field, change.get(field));
                retainSample(edit, sample);
                seeks.remove(pending + k);
                return false;
            }
            if (prior.has("conflict")) change.put("conflict", prior.getString("conflict"));
            if (prior.optBoolean("local")) change.put("local", true);
            if (prior.has("explicit")) change.put("explicit", prior.getString("explicit"));
            change.put("observed", prior.optLong("observed"));
            if (prior.optBoolean("seek")) change.put("seek", true);
            if (!prior.optString("resumeAnchor").equals(change.optString("resumeAnchor")))
                change.remove("resumeAnchor");
        } else if (opening != null) change.put("opening", opening);
        if (seekAt != null) {
            seeks.remove(pending + k);
            if (System.currentTimeMillis() - seekAt < 30000) change.put("seek", true);
        }
        edit.putString(pending + k, change.toString());
        return true;
    }

    private void schedule(long millis) {
        schedule(millis, false);
    }

    // The earliest alarm may be a write. Keep the latest read demand independently
    // so neither a faster boundary nor an intervening manual sync can erase it.
    private static final Map<String, Long> readAfter = new HashMap<>();

    private void schedule(long millis, boolean autoRead) {
        if (!enabled()) return;
        synchronized (alarms) {
            long now = System.currentTimeMillis();
            long when =
                    Math.max(
                            now + millis,
                            Math.max(
                                    raw.getLong(setting + "retry", 0),
                                    raw.getLong(setting + "capabilityRetry", 0)));
            String tag = setting + generation;
            if (autoRead) readAfter.put(tag, raw.getLong(setting + "last", 0));
            if (alarms.containsKey(tag)) {
                if (due.get(tag) <= when) return;
                alarms.get(tag).cancel(false);
            }
            due.put(tag, when);
            alarms.put(
                    tag,
                    IO.schedule(
                            () -> {
                                Long baseline;
                                synchronized (alarms) {
                                    if (!Long.valueOf(when).equals(due.get(tag))) return;
                                    alarms.remove(tag);
                                    due.remove(tag);
                                    baseline = readAfter.remove(tag);
                                }
                                boolean needRead =
                                        baseline != null
                                                && (baseline == raw.getLong(setting + "last", 0)
                                                        || raw.getLong(setting + "hint", 0)
                                                                > cursor());
                                if (baseline != null && !needRead && !hasWork()) return;
                                run(needRead);
                            },
                            Math.max(0, when - now),
                            TimeUnit.MILLISECONDS));
        }
    }

    // Coalesce existing /me hints without another periodic networking task.
    static void onRevision(MainActivity a, String owner, long revision) {
        try {
            ViewingLibrary s = new ViewingLibrary(a);
            if (revision < 0 || !s.enabled() || !s.owner.equals(owner) || revision <= s.cursor())
                return;
            // A process restart loses its alarm but retains the watermark.
            if (revision > s.raw.getLong(s.setting + "hint", 0))
                s.raw.edit().putLong(s.setting + "hint", revision).apply();
            s.schedule(450, true);
        } catch (Exception ignored) {
        }
    }

    private boolean needsResumeRead() {
        return enabled()
                && WatchResumeGate.shouldRefresh(
                        System.currentTimeMillis(),
                        raw.getLong(setting + "last", 0),
                        raw.getLong(setting + "retry", 0),
                        raw.getLong(setting + "capabilityRetry", 0),
                        raw.getLong(setting + "hint", 0) > cursor());
    }

    // An on-screen history card can predate another device's playback. Reuse the single
    // account writer and its cursor. Never wait for this at player launch or on an offline retry.
    static WatchResumeGate beforeResume(MainActivity a, WatchHistory.Entry entry) {
        if (entry == null
                || entry.site == null
                || !entry.site.startsWith("ct@")
                || a.privateMode
                || !a.prefs.getBoolean("cloudtv.resume", true)) return null;
        try {
            ViewingLibrary s = new ViewingLibrary(a);
            if (!entry.site.startsWith(s.prefix) || !s.needsResumeRead()) return null;
            WatchResumeGate gate = new WatchResumeGate();
            a.ui.postDelayed(gate, WatchResumeGate.LIMIT_MS);
            IO.execute(
                    () -> {
                        try {
                            s.check();
                            if (s.needsResumeRead() && !s.hasWork()) s.run();
                        } catch (Exception stale) {
                            // Login changed. The page still verifies the current generation and
                            // source.
                        } finally {
                            a.ui.post(
                                    () -> {
                                        a.ui.removeCallbacks(gate);
                                        gate.run();
                                    });
                        }
                    });
            return gate;
        } catch (Exception unavailable) {
            return null;
        }
    }

    static void foreground(MainActivity a) {
        try {
            ViewingLibrary s = new ViewingLibrary(a);
            IO.execute(
                    () -> {
                        try {
                            s.check();
                            if (s.enabled()) {
                                // A quick return to history must still get one read. Coalesce
                                // renders
                                // inside the same four-second freshness window as beforeResume.
                                long age =
                                        System.currentTimeMillis()
                                                - s.raw.getLong(s.setting + "last", 0);
                                boolean hinted =
                                        s.raw.getLong(s.setting + "hint", 0)
                                                > s.raw.getLong(s.setting + "cursor", 0);
                                long delay =
                                        hinted || age < 0 || age >= 4000 || s.hasWork()
                                                ? 600
                                                : Math.max(600, 4000 - age);
                                s.schedule(delay, true);
                            }
                            s.warmResumeBindings();
                        } catch (Exception stale) {
                            /* The next account has its own foreground event. */
                        }
                    });
        } catch (Exception ignored) {
        }
    }

    private boolean hasWork() {
        if (raw.contains(setting + "flight")) return true;
        for (Map.Entry<String, ?> entry : raw.getAll().entrySet())
            if (entry.getKey().startsWith(pending)) {
                try {
                    JSONObject v = new JSONObject((String) entry.getValue());
                    if (!v.optBoolean("local") && !v.has("conflict")) return true;
                } catch (Exception ignored) {
                }
            }
        return false;
    }

    static void flush(MainActivity a) {
        try {
            ViewingLibrary s = new ViewingLibrary(a);
            // The last position was queued on this writer. Never scan the entire preference
            // file from the pause/exit callback, or inspect an outbox predating that write.
            WatchHistory.STORAGE_EXECUTOR.execute(
                    () -> {
                        try {
                            s.check();
                            if (s.enabled() && s.hasWork()) s.schedule(500);
                        } catch (Exception stale) {
                            /* Keep that owner's pending events on disk. */
                        }
                    });
        } catch (Exception ignored) {
        }
    }

    static boolean pinned(MainActivity a, String site, String id) {
        try {
            ViewingLibrary s = new ViewingLibrary(a);
            return s.raw.getInt(s.setting + s.key("rank", site, id), 0) > 0;
        } catch (Exception ex) {
            return false;
        }
    }

    static void pin(MainActivity a, String site, String id, Runnable updated) {
        try {
            ViewingLibrary s = new ViewingLibrary(a);
            if (!site.startsWith(s.prefix)) {
                a.toast("仅支持网站收藏");
                return;
            }
            s.localEdit(
                    () -> {
                        JSONObject row =
                                managed(s.raw.getString(Prefs.FAVORITES, "[]"), s.prefix)
                                        .get(site + "\n" + id);
                        if (row == null) throw new IdentityHold("收藏已变化，请重新选择");
                        SharedPreferences.Editor e = s.raw.edit();
                        s.stage(e, "pin", row, false);
                        e.apply();
                    },
                    () -> {
                        if (s.enabled()) s.runAndNotify(updated);
                        else a.toast("同步已关闭，变更仅保留本机");
                    },
                    null);
        } catch (Exception ex) {
            a.toast("请先登录网站");
        }
    }

    private void submitCurrentSample() throws Exception {
        synchronized (writeLock) {
            check();
            JSONObject last = null;
            String lastKey = null;
            for (Map.Entry<String, ?> e : raw.getAll().entrySet())
                if (e.getKey().startsWith(setting + "sample.")) {
                    JSONObject v = new JSONObject((String) e.getValue());
                    if (!PROCESS.equals(v.optString("process"))
                            || generation != v.optLong("gen", -1)) continue;
                    if (last == null
                            || v.getJSONObject("row").optLong("updated")
                                    > last.getJSONObject("row").optLong("updated")) {
                        last = v;
                        lastKey = e.getKey();
                    }
                }
            if (last != null) {
                JSONObject row = last.getJSONObject("row");
                if (reservedProgress(
                        row.getString("site"), row.getString("id"), last.getString("ep"))) return;
                SharedPreferences.Editor edit = raw.edit();
                if (stage(edit, "progress", row, false, last.getLong("observed")))
                    edit.remove(lastKey).apply();
            }
        }
    }

    private void manualProgressSync(Runnable updated) throws Exception {
        check();
        if (a.privateMode) return;
        boolean live =
                a.player != null && a.playingBookmark != null
                        || a.inlinePlayer != null
                        || MobileFloatingMiniPlayer.isActive(a);
        if (!live) {
            localEdit(this::submitCurrentSample, () -> syncNow(updated), null);
            return;
        }
        // Sample the active engine on the UI thread, then let its exact history write reach storage
        // before asking the network writer to drain; do not promote a different, older title.
        if (a.inlinePlayer != null) a.inlinePlayer.flushHistoryProgress();
        MobileFloatingMiniPlayer.flushHistory(a);
        a.savePlaybackHistory(true);
        WatchHistory.STORAGE_EXECUTOR.execute(
                () ->
                        a.runOnUiThread(
                                () -> {
                                    try {
                                        check();
                                        if (!a.privateMode && enabled()) syncNow(updated);
                                    } catch (Exception stale) {
                                        /* owner changed */
                                    }
                                }));
    }

    private void syncNow(Runnable updated) {
        SharedPreferences.Editor edit =
                raw.edit().remove(setting + "checked").remove(setting + "capabilityRetry");
        // Old builds stored disabled capability and HTTP 429 in the same field.
        if ("网站未开启，已保留本机记录".equals(raw.getString(setting + "status", "")))
            edit.remove(setting + "retry");
        edit.apply();
        runAndNotify(updated);
    }

    private void runAndNotify(Runnable updated) {
        Object screen = a.current;
        if (raw.getLong(setting + "retry", 0) > System.currentTimeMillis()) {
            schedule(0);
            a.toast("网站已限流，将按要求稍后重试");
            return;
        }
        IO.execute(
                () -> {
                    run();
                    a.runOnUiThread(
                            () -> {
                                if (a.isDestroyed() || a.isFinishing() || a.current != screen)
                                    return;
                                try {
                                    check();
                                } catch (Exception changed) {
                                    return;
                                }
                                if (!enabled()) return;
                                if (updated != null) updated.run();
                                a.toast(raw.getString(setting + "status", "同步暂未完成"));
                            });
                });
    }

    static String accountStatus(MainActivity a) {
        try {
            ViewingLibrary lib = new ViewingLibrary(a);
            return lib.enabled() ? lib.raw.getString(lib.setting + "status", "尚未同步") : "已暂停";
        } catch (Exception noSession) {
            return "未连接";
        }
    }

    static String[] accountItems(MainActivity a) throws Exception {
        ViewingLibrary s = new ViewingLibrary(a);
        String[] items = {
            s.enabled() ? "关闭观影同步" : "开启观影同步",
            "立即同步",
            "合并本机离线记录",
            "逐项核对其他冲突",
            "处理单集续播冲突",
            "管理网站观看记录"
        };
        if (s.raw.getInt(s.setting + "wire", 1) == 2) {
            items = java.util.Arrays.copyOf(items, items.length + 3);
            items[6] = "来源绑定与纠错";
            items[7] = "卡顿自动换线";
            items[8] = "上次换源的进度检查点";
        }
        return items;
    }

    static void accountAction(MainActivity a, int i, Runnable updated) {
        final ViewingLibrary s;
        try {
            s = new ViewingLibrary(a);
        } catch (Exception changed) {
            a.toast("请先登录大会员账号");
            return;
        }
        try {
            s.check();
            if (i == 0) {
                boolean start = !s.enabled();
                s.raw.edit().putBoolean(s.setting + "enabled", start).apply();
                if (start) {
                    s.raw.edit()
                            .remove(s.setting + "checked")
                            .remove(s.setting + "capabilityRetry")
                            .apply();
                    s.syncNow(updated);
                    a.toast("先同步云端。本机新增记录需另选合并");
                    return;
                } else {
                    a.toast("已暂停，不清除云端记录");
                    if (updated != null) updated.run();
                }
            } else if (!s.enabled()) a.toast("请先开启观影同步");
            else if (i == 1) {
                s.manualProgressSync(updated);
                return;
            } else if (i == 4) s.progressChoices(updated);
            else if (i == 3) s.otherChoices(updated);
            else if (i == 5) s.manageHistory(updated);
            else if (i == 6) s.manageSources("", updated);
            else if (i == 8) s.undoMenu(updated);
            else if (i == 7)
                new MobileWebsiteDialog(a)
                        .setTitle(
                                "卡顿自动换线 · "
                                        + new String[] {"标准", "快速", "保守", "关闭"}
                                                [Math.max(0, Math.min(3, recoveryMode(a)))])
                        .setItems(
                                new String[] {"标准 · 8 秒", "快速 · 5 秒", "保守 · 15 秒", "关闭卡顿自动切换"},
                                (rr, mode) -> {
                                    try {
                                        s.check();
                                        s.raw.edit().putInt(s.setting + "stallMode", mode).apply();
                                        a.toast("已更新本机偏好");
                                    } catch (Exception ignored) {
                                    }
                                })
                        .show();
            else if (i == 2) s.confirmOfflineMerge(updated);
        } catch (Exception ex) {
            a.toast("登录状态已变化");
        }
    }

    // Only the latest request may display a menu. Reading an offline journal must
    // neither block navigation nor trigger a sync just because the menu opened.
    private static long historyMenuRequest;

    static void addHistoryActions(
            MainActivity a,
            Runnable updated,
            List<String> labels,
            List<Runnable> actions,
            Runnable ready) {
        long request = ++historyMenuRequest;
        final ViewingLibrary library;
        try {
            library = new ViewingLibrary(a);
        } catch (Exception noSession) {
            ready.run();
            return;
        }
        Object screen = a.current;
        if (!library.enabled()) {
            library.historyAction(labels, actions, "恢复已暂停的网站记录", 0, updated);
            ready.run();
            return;
        }
        WatchHistory.STORAGE_EXECUTOR.execute(
                () -> {
                    int count = 0, others = 0;
                    try {
                        library.check();
                        for (Map.Entry<String, ?> entry : library.raw.getAll().entrySet()) {
                            String name = entry.getKey();
                            if (!name.startsWith(library.pending)
                                    || !(entry.getValue() instanceof String)) continue;
                            try {
                                if (!new JSONObject((String) entry.getValue()).has("conflict"))
                                    continue;
                                count++;
                                if (!name.startsWith(library.pending + "progress.")) others++;
                            } catch (JSONException malformed) {
                                /* never treat a corrupt record as a conflict */
                            }
                        }
                    } catch (Exception stale) {
                        return;
                    }
                    final int conflicts = count, nonEpisode = others;
                    a.ui.post(
                            () -> {
                                if (request != historyMenuRequest
                                        || !a.foreground
                                        || !library.currentScreen(screen)
                                        || !library.enabled()) return;
                                String status =
                                        library.raw.getString(library.setting + "status", "尚未同步");
                                if (conflicts > 0) status = conflicts + " 项冲突待处理";
                                else if (status.endsWith("项冲突待处理")) status = "等待同步";
                                library.historyAction(
                                        labels, actions, "立即同步 · " + status, 1, updated);
                                library.historyAction(labels, actions, "合并本机离线记录", 2, updated);
                                library.historyAction(labels, actions, "处理单集续播冲突与本机暂存", 4, updated);
                                if (nonEpisode > 0)
                                    library.historyAction(
                                            labels,
                                            actions,
                                            "其他冲突 · 逐项核对（" + nonEpisode + " 项）",
                                            3,
                                            updated);
                                library.historyAction(labels, actions, "管理网站观看记录", 5, updated);
                                if (library.raw.getInt(library.setting + "wire", 1) == 2) {
                                    library.historyAction(labels, actions, "来源绑定与纠错", 6, updated);
                                    library.historyAction(labels, actions, "卡顿自动换线", 7, updated);
                                    library.historyAction(
                                            labels, actions, "上次换源的进度检查点", 8, updated);
                                }
                                ready.run();
                            });
                });
    }

    private void historyAction(
            List<String> labels,
            List<Runnable> actions,
            String label,
            int action,
            Runnable updated) {
        Object screen = a.current;
        labels.add(label);
        actions.add(
                () -> {
                    if (!currentScreen(screen) || !a.foreground || enabled() != (action != 0))
                        return;
                    if (action == 3) otherChoices(updated);
                    else accountAction(a, action, updated);
                });
    }

    static void show(MainActivity a, Runnable updated) {
        MobileHistorySettings.show(a, updated);
    }

    static List<WatchHistory.Entry> continuing(MainActivity a, List<WatchHistory.Entry> entries) {
        if (entries == null || entries.isEmpty() || a.privateMode) return entries;
        try {
            ViewingLibrary s = new ViewingLibrary(a);
            List<WatchHistory.Entry> visible = new ArrayList<>(entries.size());
            for (WatchHistory.Entry entry : entries) {
                if (entry != null
                        && !s.raw.getBoolean(
                                s.setting + ("hidden." + LibraryWire.label(entry.key())), false))
                    visible.add(entry);
            }
            return visible;
        } catch (Exception unavailable) {
            return entries;
        }
    }

    @FunctionalInterface
    private interface LocalEdit {
        void write() throws Exception;
    }

    // Keep validation, the read/modify/write and any wait for the projection lock off the UI.
    // The storage queue also orders these edits after previously submitted playback samples.
    private void localEdit(LocalEdit edit, Runnable saved, Runnable failed) {
        Object screen = a.current;
        WatchHistory.STORAGE_EXECUTOR.execute(
                () -> {
                    String problem = null;
                    try {
                        synchronized (writeLock) {
                            check();
                            edit.write();
                        }
                    } catch (IdentityHold rejected) {
                        problem = rejected.getMessage();
                    } catch (Exception stale) {
                        problem = "账号或记录已变化，请重新核对";
                    }
                    final String error = problem;
                    a.runOnUiThread(
                            () -> {
                                if (a.isFinishing() || a.isDestroyed() || a.current != screen)
                                    return;
                                try {
                                    check();
                                } catch (Exception stale) {
                                    return;
                                }
                                if (error == null) saved.run();
                                else {
                                    if (failed != null) failed.run();
                                    a.toast(error);
                                }
                            });
                });
    }

    private boolean currentScreen(Object screen) {
        try {
            check();
            return !a.isDestroyed() && !a.isFinishing() && a.current == screen;
        } catch (Exception changed) {
            return false;
        }
    }

    private void manageSources(String after, Runnable updated) {
        Object screen = a.current;
        IO.execute(
                () -> {
                    try {
                        check();
                        long shown = cursor();
                        File file = new File(a.getNoBackupFilesDir(), "library-" + owner + ".db");
                        List<JSONObject> list = new ArrayList<>();
                        List<String> names = new ArrayList<>();
                        String sql =
                                "SELECT s.k,s.value,s.rev,m.value,m.rev FROM entity s "
                                        + "JOIN entity m ON m.kind='media' AND m.media=s.media "
                                        + "WHERE s.kind='source' AND s.k>? ORDER BY s.k LIMIT 51";
                        if (file.isFile())
                            try (SQLiteDatabase d =
                                            SQLiteDatabase.openDatabase(
                                                    file.getPath(),
                                                    null,
                                                    SQLiteDatabase.OPEN_READONLY);
                                    Cursor c = d.rawQuery(sql, new String[] {after})) {
                                while (c.moveToNext()) {
                                    JSONObject v =
                                            new JSONObject(c.getString(1))
                                                    .put("_key", c.getString(0))
                                                    .put("_rev", c.getLong(2));
                                    list.add(v);
                                    if (list.size() > 50) break;
                                    JSONObject media =
                                            new JSONObject(c.getString(3))
                                                    .put("_rev", c.getLong(4));
                                    names.add(
                                            media.optString("title")
                                                    + " · "
                                                    + v.optString("editionId", "main")
                                                    + " · "
                                                    + v.optString("lineId")
                                                    + " / "
                                                    + v.optString("vodId")
                                                    + " · "
                                                    + MobileSourceRules.scopeLabel(v)
                                                    + ("disputed".equals(v.optString("status"))
                                                            ? "（待核实）"
                                                            : ""));
                                }
                            }
                        a.runOnUiThread(
                                () -> {
                                    if (!sourceScreen(screen, shown)) return;
                                    if (list.isEmpty()) {
                                        a.toast("当前账号暂无已绑定来源");
                                        return;
                                    }
                                    if (list.size() > 50) names.add("下一页");
                                    new MobileWebsiteDialog(a)
                                            .setTitle("来源绑定 · 当前账号")
                                            .setItems(
                                                    names.toArray(new String[0]),
                                                    (p, i) -> {
                                                        if (!sourceScreen(screen, shown)) return;
                                                        if (i == 50) {
                                                            manageSources(
                                                                    list.get(49).optString("_key"),
                                                                    updated);
                                                            return;
                                                        }
                                                        sourceActions(
                                                                list.get(i),
                                                                names.get(i),
                                                                screen,
                                                                shown,
                                                                updated);
                                                    })
                                            .show();
                                });
                    } catch (Exception failure) {
                        a.runOnUiThread(
                                () -> {
                                    if (currentScreen(screen)) a.toast("无法读取当前账号来源");
                                });
                    }
                });
    }

    private boolean sourceScreen(Object screen, long shown) {
        if (!currentScreen(screen)) return false;
        if (enabled() && raw.getInt(setting + "wire", 1) == 2 && cursor() == shown) return true;
        a.toast("来源或同步状态已变化，请重新核对");
        return false;
    }

    private void sourceActions(
            JSONObject v, String title, Object screen, long shown, Runnable updated) {
        String[] ops = {"标记为错误关联", "确认属于此版本", "彻底解除绑定", "在本机使用此版本", "编辑分集映射", "拆分来源范围"};
        new MobileWebsiteDialog(a)
                .setTitle(title)
                .setItems(
                        ops,
                        (dlg, j) -> {
                            if (!sourceScreen(screen, shown)) return;
                            if (j >= 4) {
                                editSource(v, shown, j == 5, updated);
                                return;
                            }
                            if (j == 3) {
                                String id = v.optString("sourceId");
                                if (id.isEmpty()
                                        || "disputed".equals(v.optString("status"))
                                        || raw.getBoolean(setting + "excluded." + id, false)
                                        || raw.contains(pending + "sourceChoice." + id)) {
                                    a.toast("请先核实此来源");
                                    return;
                                }
                                raw.edit()
                                        .putString(
                                                editionOption(
                                                        v.optString("lineId"),
                                                        v.optString("vodId")),
                                                v.optString("editionId", "main"))
                                        .apply();
                                a.toast("本机将使用所选版本，只沿用该版本进度");
                                return;
                            }
                            String note =
                                    j == 2
                                            ? "仅解除所选来源范围。已保存的收藏、历史和进度保留，其他设备将不再知道应排除此来源。"
                                            : j == 0
                                                    ? "各端收到争议标记后停止沿用该来源的进度。已提交的观看记录不会回滚。"
                                                    : "确认该来源、版本和分集范围无误？不会合并或回退原有进度。";
                            new MobileWebsiteDialog(a)
                                    .setTitle(title)
                                    .setMessage(note)
                                    .setNegativeButton("取消", null)
                                    .setPositiveButton(
                                            "确定",
                                            (x, w) -> {
                                                if (!sourceScreen(screen, shown)) return;
                                                localEdit(
                                                        () -> saveSourceReview(v, j, shown),
                                                        () -> runAndNotify(updated),
                                                        null);
                                            })
                                    .show();
                        })
                .show();
    }

    private void saveSourceReview(JSONObject v, int action, long shown) throws Exception {
        check();
        String id = v.getString("sourceId"), name = pending + "sourceChoice." + id;
        if (!enabled()
                || raw.getInt(setting + "wire", 1) != 2
                || cursor() != shown
                || raw.contains(name)) throw new IdentityHold("来源已变化或已有待办，请重新核对");
        String exclusion =
                LibraryWire.label(
                        v.optString("lineId")
                                + "\n"
                                + v.optString("vodId")
                                + "\n"
                                + v.optString("editionId", "main")
                                + "\n"
                                + v.getString("mediaId"));
        JSONObject row =
                new JSONObject()
                        .put("sourceId", id)
                        .put("mediaId", v.getString("mediaId"))
                        .put("sourceRevision", v.getLong("_rev"))
                        .put("exclusionKey", exclusion);
        JSONObject item =
                new JSONObject()
                        .put("type", "manage")
                        .put(
                                "action",
                                action == 2
                                        ? "unlinkSource"
                                        : action == 0 ? "disputeSource" : "confirmSource")
                        .put("observed", shown)
                        .put("stamp", LibraryWire.uuid())
                        .put("row", row);
        SharedPreferences.Editor edits = raw.edit().putString(name, item.toString());
        if (action != 1)
            edits.putBoolean(setting + "excluded." + id, true)
                    .putBoolean(setting + "noAuto." + exclusion, true);
        if (!WorkerPreferences.persist(edits)) throw new IdentityHold("未能保存此选择");
    }

    private JSONObject sourceForEdit(SQLiteDatabase store, String id, long revision)
            throws Exception {
        if (raw.getBoolean(setting + "excluded." + id, false)) throw new IdentityHold("请先核实此来源");
        try (Cursor c =
                store.rawQuery(
                        "SELECT value FROM entity WHERE kind='source' AND k=? AND rev=?",
                        new String[] {id, Long.toString(revision)})) {
            if (!c.moveToFirst()) throw new IdentityHold("来源已变更，请重新选择");
            JSONObject source = new JSONObject(c.getString(0)).put("_rev", revision);
            if (!"active".equals(source.optString("status", "active")))
                throw new IdentityHold("请先核实此来源");
            return source;
        }
    }

    private void editSource(JSONObject selected, long shown, boolean split, Runnable updated) {
        Object screen = a.current;
        IO.execute(
                () -> {
                    try {
                        check();
                        String sid = selected.getString("sourceId");
                        if (raw.contains(pending + "sourceChoice." + sid))
                            throw new IdentityHold("该来源已有待办，请先同步或处理冲突");
                        if (!enabled() || raw.getInt(setting + "wire", 1) != 2 || cursor() != shown)
                            throw new IdentityHold("观影资料已更新，请重新选择");
                        File file = new File(a.getNoBackupFilesDir(), "library-" + owner + ".db");
                        List<JSONObject> choices = new ArrayList<>();
                        JSONObject source, origin = null;
                        try (SQLiteDatabase store =
                                SQLiteDatabase.openDatabase(
                                        file.getPath(), null, SQLiteDatabase.OPEN_READONLY)) {
                            source = sourceForEdit(store, sid, selected.getLong("_rev"));
                            String mediaId = source.getString("mediaId");
                            String query =
                                    "SELECT value,rev FROM entity WHERE kind='media' "
                                            + (split ? "ORDER BY rev DESC,k" : "AND k=?");
                            try (Cursor c =
                                    store.rawQuery(query, split ? null : new String[] {mediaId})) {
                                while (c.moveToNext()) {
                                    JSONObject media =
                                            new JSONObject(c.getString(0))
                                                    .put("_rev", c.getLong(1));
                                    if (!MobileSourceRules.eligible(
                                            media, source.optString("editionId", "main"))) continue;
                                    if (mediaId.equals(media.optString("mediaId"))) origin = media;
                                    else choices.add(media);
                                }
                            }
                        }
                        if (origin == null) throw new IdentityHold("影片或当前版本已失效，请重新同步");
                        JSONObject original = origin;
                        a.runOnUiThread(
                                () -> {
                                    if (!sourceScreen(screen, shown)) return;
                                    MobileSourceEditor editor =
                                            new MobileSourceEditor(
                                                    a,
                                                    source,
                                                    original,
                                                    choices,
                                                    (operation, saved, failed) -> {
                                                        if (!sourceScreen(screen, shown)) {
                                                            failed.run();
                                                            return;
                                                        }
                                                        queueSourceEdit(
                                                                operation, shown, updated, saved,
                                                                failed);
                                                    });
                                    if (split) editor.split();
                                    else editor.map();
                                });
                    } catch (IdentityHold held) {
                        a.runOnUiThread(
                                () -> {
                                    if (currentScreen(screen)) a.toast(held.getMessage());
                                });
                    } catch (Exception stale) {
                        a.runOnUiThread(
                                () -> {
                                    if (currentScreen(screen)) a.toast("请重新同步后选择来源");
                                });
                    }
                });
    }

    private void queueSourceEdit(
            JSONObject operation, long shown, Runnable updated, Runnable saved, Runnable failed) {
        localEdit(
                () -> {
                    String sid = operation.getString("sourceId"),
                            name = pending + "sourceChoice." + sid;
                    if (!enabled()
                            || raw.getInt(setting + "wire", 1) != 2
                            || raw.getBoolean(setting + "excluded." + sid, false)
                            || raw.contains(name)
                            || cursor() != shown) throw new IdentityHold("来源或同步状态已变化，请重新核对");
                    JSONObject event =
                            new JSONObject()
                                    .put("type", "manage")
                                    .put("action", "editSource")
                                    .put("observed", shown)
                                    .put("stamp", LibraryWire.uuid())
                                    .put("row", operation);
                    if (!WorkerPreferences.persist(raw.edit().putString(name, event.toString())))
                        throw new IdentityHold("未能保存本次编辑");
                },
                () -> {
                    saved.run();
                    runAndNotify(updated);
                },
                failed);
    }

    private void manageHistory(Runnable updated) throws Exception {
        List<JSONObject> rows =
                new ArrayList<>(managed(raw.getString(Prefs.WATCH_HISTORY, "[]"), prefix).values());
        List<String> names = new ArrayList<>();
        names.add("清空网站历史，保留分集进度");
        names.add("清空网站历史及全部分集进度");
        for (JSONObject row : rows)
            names.add(row.optString("title") + " · " + row.optString("episode"));
        long revision = cursor();
        new MobileWebsiteDialog(a)
                .setTitle("当前账号 · 网站观影记录")
                .setItems(
                        names.toArray(new String[0]),
                        (d, i) -> {
                            if (i < 2)
                                confirmHistory(
                                        names.get(i),
                                        i == 0 ? "clear" : "clearAll",
                                        null,
                                        revision,
                                        updated);
                            else {
                                String[] choices = {
                                    "从首页继续观看隐藏",
                                    "清除这一集进度",
                                    "删除该片历史，保留进度",
                                    "删除该片历史和全部分集进度",
                                    "查找其他片源并续播"
                                };
                                String[] operations = {
                                    "hide", "episodeClear", "remove", "removeAll"
                                };
                                new MobileWebsiteDialog(a)
                                        .setTitle(names.get(i))
                                        .setItems(
                                                choices,
                                                (x, j) -> {
                                                    if (j < operations.length) {
                                                        confirmHistory(
                                                                choices[j],
                                                                operations[j],
                                                                rows.get(i - 2),
                                                                revision,
                                                                updated);
                                                        return;
                                                    }
                                                    try {
                                                        check();
                                                        JSONObject selected = rows.get(i - 2);
                                                        for (WatchHistory.Entry entry :
                                                                a.watchHistory()) {
                                                            if (cardKey(selected)
                                                                    .equals(entry.key())) {
                                                                CatalogScreen
                                                                        .resumeHistoryFromAlternativeSources(
                                                                                a,
                                                                                entry,
                                                                                entry.site,
                                                                                "手动切换片源",
                                                                                false);
                                                                return;
                                                            }
                                                        }
                                                    } catch (Exception changed) {
                                                        /* stale selection */
                                                    }
                                                    a.toast("记录已改变，请重新选择");
                                                })
                                        .show();
                            }
                        })
                .show();
    }

    private void confirmHistory(
            String title, String action, JSONObject row, long revision, Runnable updated) {
        new MobileWebsiteDialog(a)
                .setTitle(title)
                .setMessage("会同步至当前账号的其他设备，收藏不受影响。")
                .setNegativeButton("取消", null)
                .setPositiveButton(
                        "确定",
                        (d, i) -> {
                            localEdit(
                                    () -> {
                                        if (!enabled()
                                                || cursor() != revision
                                                || !raw.contains(setting + "cursor")
                                                || hasWork())
                                            throw new IdentityHold("请先完成同步，重新核对观看记录");
                                        JSONObject event =
                                                new JSONObject()
                                                        .put("type", "manage")
                                                        .put("action", action)
                                                        .put("observed", revision)
                                                        .put("stamp", LibraryWire.uuid())
                                                        .put(
                                                                "row",
                                                                row == null
                                                                        ? new JSONObject()
                                                                        : row);
                                        raw.edit()
                                                .putString(
                                                        pending + "manage." + LibraryWire.uuid(),
                                                        event.toString())
                                                .apply();
                                    },
                                    () -> runAndNotify(updated),
                                    null);
                        })
                .show();
    }

    static boolean missing(MainActivity a, String site) {
        if (a.privateMode || a.config == null || a.config.sites == null || site == null)
            return false;
        try {
            ViewingLibrary s = new ViewingLibrary(a);
            if (!site.startsWith(s.prefix)) return false;
            for (Cms.Site current : a.config.sites)
                if (current != null
                        && CloudTvManagedSites.matchesStored(current, site)
                        && a.available(current)) return false;
            return true;
        } catch (Exception unavailable) {
            return false;
        }
    }

    static boolean recoverFavorite(MainActivity a, Favorites.Entry favorite) {
        if (!missing(a, favorite.site)) return false;
        if (MobileFavoriteScope.recover(a, favorite, () -> recoverMissingFavorite(a, favorite)))
            return true;
        return recoverMissingFavorite(a, favorite);
    }

    private static boolean recoverMissingFavorite(MainActivity a, Favorites.Entry favorite) {
        for (WatchHistory.Entry row : a.watchHistory()) {
            if (favorite.site.equals(row.site) && favorite.id.equals(row.id)) {
                CatalogScreen.resumeHistoryFromAlternativeSources(
                        a, row, row.site, "收藏原片源已下架", false);
                return true;
            }
        }
        WatchHistory.Entry lookup = new WatchHistory.Entry();
        lookup.site = favorite.site;
        lookup.id = favorite.id;
        lookup.title = favorite.title;
        lookup.poster = favorite.poster;
        lookup.mediaYear = favorite.mediaYear;
        lookup.doubanId = favorite.doubanId;
        lookup.line = lookup.episode = "";
        CatalogScreen.resumeHistoryFromAlternativeSources(a, lookup, lookup.site, "仅恢复收藏来源", false);
        return true;
    }

    // A title match alone never authorizes moving progress. Ask before adding a second binding.
    static boolean canConfirm(
            MainActivity a,
            WatchHistory.Entry old,
            Cms.Site site,
            Cms.Video video,
            HistoryResumeMatcher.EpisodeMatch match) {
        if (!CloudTvManagedSites.managed(a, site)
                || old.site == null
                || !old.site.startsWith("ct@")
                || old.cloudEpisode.startsWith("local-")
                || video.id == null
                || !LibraryWire.safe(video.id, 256)
                || old.title == null
                || !old.title.trim().equals(video.title)) return false;
        if (match == null) {
            if (!"".equals(old.episode) || video.lines == null || video.lines.isEmpty())
                return false;
        } else if (!PlaybackLineSelection.sameEpisode(old.episode, match.episode.name)
                || PlaybackLineSelection.matching(match.line, match.episode) != match.episode)
            return false;
        return compatibleCloudMetadata(old, video);
    }

    static boolean compatibleCloudMetadata(WatchHistory.Entry old, Cms.Video video) {
        if (!PlaybackLineSelection.compatibleLabels(old.title, video.title)
                || (!PlaybackLineSelection.regularLabel(video.tag)
                        && !video.tag.equalsIgnoreCase(old.line))) return false;
        String typed = old.tmdbKey == null ? "" : old.tmdbKey.toLowerCase(Locale.ROOT);
        String series = video.tmdbSeriesId == null ? "" : video.tmdbSeriesId;
        String movie = video.tmdbMovieId == null ? "" : video.tmdbMovieId;
        if (typed.matches("tv:[1-9][0-9]{0,9}")
                && (!movie.isEmpty() || !series.isEmpty() && !typed.equals("tv:" + series)))
            return false;
        if (typed.matches("movie:[1-9][0-9]{0,9}")
                && (!series.isEmpty() || !movie.isEmpty() && !typed.equals("movie:" + movie)))
            return false;
        if (old.mediaYear != null
                && old.mediaYear.matches("(19|20)[0-9]{2}")
                && video.year != null
                && video.year.matches("(19|20)[0-9]{2}")
                && !old.mediaYear.equals(video.year)) return false;
        return old.doubanId == null
                || old.doubanId.isEmpty()
                || video.doubanId == null
                || video.doubanId.isEmpty()
                || old.doubanId.equals(video.doubanId);
    }

    static void bindConfirmed(
            MainActivity a, WatchHistory.Entry old, Cms.Site site, Cms.Video video, Runnable done) {
        try {
            ViewingLibrary s = new ViewingLibrary(a);
            if (!s.enabled()
                    || !old.site.startsWith(s.prefix)
                    || !site.key.startsWith(s.prefix)
                    || !CloudTvManagedSites.managed(a, site)) throw new IOException();
            JSONObject row =
                    new JSONObject()
                            .put("site", old.site)
                            .put("id", old.id)
                            .put("newSite", site.key)
                            .put("newId", video.id);
            JSONObject event =
                    new JSONObject()
                            .put("type", "manage")
                            .put("action", "bind")
                            .put("row", row)
                            .put("observed", s.cursor())
                            .put("stamp", LibraryWire.uuid());
            s.raw.edit()
                    .putString(s.pending + "manage." + LibraryWire.uuid(), event.toString())
                    .apply();
            s.runAndNotify(done);
        } catch (Exception changed) {
            a.toast("请检查账号和观影同步状态，原记录已保留");
            done.run();
        }
    }

    private String editionOption(String line, String vod) {
        return setting + "selectedEdition." + LibraryWire.label(line + "\n" + vod);
    }

    private String playbackEdition(SQLiteDatabase local, String line, String vod, String hint)
            throws Exception {
        String prefix = line + "\n" + vod + "\n";
        java.util.Set<String> eligible = new java.util.LinkedHashSet<>();
        boolean any = false;
        try (Cursor c =
                local.rawQuery(
                        "SELECT value FROM entity WHERE kind='source' AND ref>=? AND ref<?",
                        new String[] {prefix, prefix + "\uffff"})) {
            while (c.moveToNext()) {
                any = true;
                JSONObject e = new JSONObject(c.getString(0));
                if (!"disputed".equals(e.optString("status"))
                        && !raw.getBoolean(setting + "excluded." + e.optString("sourceId"), false))
                    eligible.add(e.optString("editionId", "main"));
            }
        }
        if (!any) return "main".equals(hint) ? "main" : "";
        if (hint != null && !"main".equals(hint)) return eligible.contains(hint) ? hint : "";
        String pinned = raw.getString(editionOption(line, vod), "");
        if (eligible.contains(pinned)) return pinned;
        return eligible.size() == 1 ? eligible.iterator().next() : "";
    }

    static void chooseOtherEdition(
            MainActivity a,
            WatchHistory.Entry old,
            Cms.Site site,
            Cms.Video video,
            MobileWebsiteDialog picker,
            Runnable play,
            Runnable cancel) {
        try {
            ViewingLibrary s = new ViewingLibrary(a);
            if (!identityReady(a, site.key) || !old.site.startsWith(s.prefix)) {
                cancel.run();
                return;
            }
            final String[] ids = {
                "other-director",
                "other-theatrical",
                "other-extended",
                "other-parts",
                "other-compilation",
                "other-cut"
            };
            final String[] kinds = {
                "director", "theatrical", "extended", "part", "collection", "other"
            };
            final String[] labels = {"导演剪辑版", "剧场版", "加长版", "分段版", "合集版", "其他剪辑版"};
            picker.setTitle("按其他版本播放 · 收藏共用，进度分开")
                    .setItems(
                            labels,
                            (dialog, i) -> {
                                Object screen = a.current;
                                WatchHistory.STORAGE_EXECUTOR.execute(
                                        () -> {
                                            try {
                                                s.check();
                                                String from = LibraryWire.line(old.site, s.owner),
                                                        to = LibraryWire.line(site.key, s.owner),
                                                        base =
                                                                from
                                                                        + "\n"
                                                                        + old.id
                                                                        + "\n"
                                                                        + old.cloudEdition;
                                                if (!LibraryWire.safe(from, 128)
                                                        || !LibraryWire.safe(to, 128))
                                                    throw new IOException();
                                                File path =
                                                        new File(
                                                                a.getNoBackupFilesDir(),
                                                                "library-" + s.owner + ".db");
                                                JSONObject src;
                                                long srcRev;
                                                try (SQLiteDatabase store =
                                                                SQLiteDatabase.openDatabase(
                                                                        path.getPath(),
                                                                        null,
                                                                        SQLiteDatabase
                                                                                .OPEN_READONLY);
                                                        Cursor c =
                                                                store.rawQuery(
                                                                        "SELECT value,rev FROM entity WHERE kind='source' AND ref=?",
                                                                        new String[] {base})) {
                                                    if (!c.moveToFirst()) throw new IOException();
                                                    src = new JSONObject(c.getString(0));
                                                    srcRev = c.getLong(1);
                                                    if (!plainActive(src) || c.moveToNext())
                                                        throw new IOException();
                                                }
                                                String mark = LibraryWire.uuid(),
                                                        phase = s.pending + "edition." + mark;
                                                JSONObject row =
                                                        new JSONObject()
                                                                .put("site", old.site)
                                                                .put("id", old.id)
                                                                .put(
                                                                        "fromSource",
                                                                        src.getString("sourceId"))
                                                                .put("fromRev", srcRev)
                                                                .put(
                                                                        "media",
                                                                        src.getString("mediaId"))
                                                                .put("to", to)
                                                                .put("vod", video.id)
                                                                .put("ed", ids[i])
                                                                .put("edKind", kinds[i])
                                                                .put("edLabel", labels[i])
                                                                .put("ackKey", mark);
                                                JSONObject item =
                                                        new JSONObject()
                                                                .put("type", "manage")
                                                                .put("action", "otherEdition")
                                                                .put("observed", s.cursor())
                                                                .put("stamp", mark)
                                                                .put("row", row);
                                                s.check();
                                                if (!WorkerPreferences.persist(
                                                        s.raw.edit()
                                                                .putString(phase, item.toString())))
                                                    throw new IOException();
                                                a.runOnUiThread(
                                                        () -> {
                                                            if (a.current != screen
                                                                    || a.isDestroyed()
                                                                    || a.isFinishing()) return;
                                                            try {
                                                                s.check();
                                                            } catch (Exception stale) {
                                                                return;
                                                            }
                                                            s.runAndNotify(
                                                                    () -> {
                                                                        try {
                                                                            s.check();
                                                                            if (s.raw.getBoolean(
                                                                                    s.setting
                                                                                            + "editionAck."
                                                                                            + mark,
                                                                                    false)) {
                                                                                s.raw.edit()
                                                                                        .remove(
                                                                                                s.setting
                                                                                                        + "editionAck."
                                                                                                        + mark)
                                                                                        .apply();
                                                                                play.run();
                                                                            } else {
                                                                                a.toast(
                                                                                        "其他版本尚未确认，原进度未变");
                                                                                cancel.run();
                                                                            }
                                                                        } catch (Exception stale) {
                                                                            cancel.run();
                                                                        }
                                                                    });
                                                        });
                                            } catch (Exception failure) {
                                                a.runOnUiThread(
                                                        () -> {
                                                            if (a.current != screen
                                                                    || a.isDestroyed()
                                                                    || a.isFinishing()) return;
                                                            try {
                                                                s.check();
                                                            } catch (Exception stale) {
                                                                return;
                                                            }
                                                            a.toast("无法核对原绑定，不能共用收藏");
                                                            cancel.run();
                                                        });
                                            }
                                        });
                            })
                    .setNegativeButton("取消", (x, w) -> cancel.run())
                    .setOnCancelListener(x -> cancel.run())
                    .show();
        } catch (Exception stale) {
            cancel.run();
        }
    }

    private JSONObject sourceEditBatch(
            String name, JSONObject edit, JSONObject operation, long observed) throws Exception {
        if (wireVersion != 2 || observed > cursor()) throw new IdentityHold("来源协议或快照已变化，请重新核对");
        String sid = operation.getString("sourceId");
        JSONObject source = sourceForEdit(db, sid, operation.getLong("baseRevision"));
        List<JSONObject> media = new ArrayList<>();
        JSONArray parts = operation.optJSONArray("parts");
        if (parts == null) media.add(find("media", operation.getString("mediaId")));
        else
            for (int i = 0; i < parts.length(); i++)
                media.add(find("media", parts.getJSONObject(i).getString("mediaId")));
        if (!name.equals(pending + "sourceChoice." + sid)
                || !MobileSourceRules.current(operation, source, media, observed))
            throw new IdentityHold("来源或目标影片已变更，请重新编辑");
        JSONObject change = new JSONObject(operation.toString()).put("observedRevision", observed);
        return new JSONObject()
                .put("request", envelope(cursor(), seq + 1, new JSONArray().put(change)))
                .put("name", name)
                .put("item", edit)
                .put("follow", false)
                .put("device", device);
    }

    private JSONObject manageBatch(String name, JSONObject edit) throws Exception {
        JSONObject row = edit.getJSONObject("row");
        String action = edit.getString("action");
        long base = edit.getLong("observed");
        if (action.equals("editSource")) return sourceEditBatch(name, edit, row, base);
        boolean sourceChoice =
                action.equals("unlinkSource")
                        || action.equals("disputeSource")
                        || action.equals("confirmSource");
        if (!sourceChoice && !action.equals("restoreTrial") && cursor() != base) {
            consume(name, edit, "观看记录已更新");
            return null;
        }
        if (action.equals("otherEdition")) {
            if (wireVersion != 2) throw new IdentityHold("等待新版协议");
            String mediaId = row.getString("media"),
                    to = row.getString("to"),
                    vod = row.getString("vod"),
                    ed = row.getString("ed");
            try (Cursor c =
                    db.rawQuery(
                            "SELECT rev,value FROM entity WHERE kind='source' AND k=? AND media=?",
                            new String[] {row.getString("fromSource"), mediaId})) {
                if (!c.moveToFirst()
                        || c.getLong(0) != row.getLong("fromRev")
                        || !plainActive(new JSONObject(c.getString(1)))) {
                    consume(name, edit, "原绑定已变化，暂停关联");
                    return null;
                }
            }
            JSONObject m = find("media", mediaId);
            if (m == null) {
                consume(name, edit, "原影片已变化");
                return null;
            }
            JSONObject prof = m.optJSONObject("profile");
            JSONArray editions = prof == null ? null : prof.optJSONArray("editions");
            editions = editions == null ? new JSONArray() : new JSONArray(editions.toString());
            boolean exists = false;
            for (int i = 0; i < editions.length(); i++)
                if (ed.equals(editions.getJSONObject(i).optString("editionId"))) exists = true;
            JSONObject actionOp;
            boolean again = false;
            if (!exists) {
                try (Cursor count =
                        db.rawQuery(
                                "SELECT count(*) FROM entity WHERE kind='source' AND media=?",
                                new String[] {mediaId})) {
                    if (!count.moveToFirst() || count.getInt(0) >= 5) {
                        consume(name, edit, "已达五个来源上限，未创建新版本");
                        return null;
                    }
                }
                if (editions.length() >= 8) {
                    consume(name, edit, "该影片版本名额已满，不替换已有版本");
                    return null;
                }
                editions.put(
                        new JSONObject()
                                .put("editionId", ed)
                                .put("kind", row.getString("edKind"))
                                .put("label", row.getString("edLabel")));
                actionOp =
                        LibraryWire.op("media.upsert", mediaId, m.getLong("_rev"))
                                .put("title", m.getString("title"))
                                .put(
                                        "year",
                                        m.opt("year") == null ? JSONObject.NULL : m.opt("year"))
                                .put(
                                        "season",
                                        m.opt("season") == null ? JSONObject.NULL : m.opt("season"))
                                .put("mediaType", m.getString("mediaType"))
                                .put("externalIds", new JSONObject())
                                .put("profile", new JSONObject().put("editions", editions));
                again = true;
            } else {
                String ref = to + "\n" + vod + "\n" + ed;
                JSONObject attached = find("source", ref);
                if (attached != null) {
                    if (!mediaId.equals(attached.optString("mediaId")) || !plainActive(attached)) {
                        consume(name, edit, "该版本来源已有冲突");
                        return null;
                    }
                    if (!WorkerPreferences.persist(
                            raw.edit()
                                    .putString(editionOption(to, vod), ed)
                                    .putBoolean(
                                            setting + "editionAck." + row.getString("ackKey"),
                                            true))) throw new IOException();
                    consume(name, edit, null);
                    return null;
                }
                actionOp =
                        LibraryWire.op("source.bind", mediaId, 0)
                                .put("lineId", to)
                                .put("vodId", vod)
                                .put("editionId", ed)
                                .put("matchType", "confirmed")
                                .put("observedRevision", base);
                JSONArray shaped = new JSONArray().put(actionOp);
                shapeV2(shaped, null, row, base);
            }
            return new JSONObject()
                    .put("request", envelope(cursor(), seq + 1, new JSONArray().put(actionOp)))
                    .put("name", name)
                    .put("item", edit)
                    .put("follow", again)
                    .put("device", device);
        }
        if (action.equals("restoreTrial")) {
            if (wireVersion != 2 || base > cursor()) throw new IdentityHold("无法核对当前库版本");
            String media = row.getString("media"),
                    ed = row.getString("edition"),
                    ep = row.getString("episode");
            JSONObject previous = find("progress", media + "\n" + ed + "\n" + ep),
                    dest = find("source", row.getString("to"));
            if (previous == null
                    || dest == null
                    || previous.optBoolean("completed")
                    || previous.getLong("_rev") != row.getLong("afterRev")
                    || !row.optString("session").equals(previous.optString("playSessionId"))
                    || !row.getString("toSource").equals(dest.optString("sourceId"))
                    || dest.getLong("_rev") != row.getLong("toRev")
                    || !plainActive(dest)) {
                consume(name, edit, "来源、完播或其他设备进度已变化，未恢复旧值");
                return null;
            }
            try (Cursor orig =
                    db.rawQuery(
                            "SELECT rev,value FROM entity WHERE kind='source' AND k=?",
                            new String[] {row.getString("origin")})) {
                if (!orig.moveToFirst()
                        || orig.getLong(0) != row.getLong("originRev")
                        || !plainActive(new JSONObject(orig.getString(1)))) {
                    consume(name, edit, "原来源已经变化，未覆盖进度");
                    return null;
                }
            }
            JSONObject req =
                    LibraryWire.play(
                            media,
                            ed,
                            ep,
                            new JSONObject()
                                    .put("position", row.getLong("before"))
                                    .put("duration", row.getLong("duration")),
                            previous,
                            previous.getLong("_rev"),
                            previous.getString("playSessionId"),
                            "seek");
            if (!"progress.update".equals(req.optString("type"))) {
                consume(name, edit, "此检查点不是可恢复的进行中进度");
                return null;
            }
            req.put("sourceId", row.getString("origin"))
                    .put("sourceRevision", row.getLong("originRev"))
                    .put("observedRevision", base);
            return new JSONObject()
                    .put("request", envelope(cursor(), seq + 1, new JSONArray().put(req)))
                    .put("name", name)
                    .put("item", edit)
                    .put("follow", false)
                    .put("device", device);
        }
        if (sourceChoice) {
            if (wireVersion != 2) {
                consume(name, edit, "等待当前账号启用新版来源协议");
                return null;
            }
            String sid = row.getString("sourceId"), media = row.getString("mediaId");
            long rev = row.getLong("sourceRevision");
            if (base > cursor()) {
                consume(name, edit, "快照水位已变化");
                return null;
            }
            JSONObject change =
                    LibraryWire.op(
                                    action.equals("unlinkSource")
                                            ? "source.unbind"
                                            : "source.review",
                                    media,
                                    rev)
                            .put("sourceId", sid)
                            .put("observedRevision", base);
            if (!action.equals("unlinkSource"))
                change.put("action", action.equals("confirmSource") ? "confirm" : "dispute")
                        .put(
                                "reasonCode",
                                action.equals("confirmSource")
                                        ? "manual_confirm"
                                        : "wrong_binding");
            return new JSONObject()
                    .put("request", envelope(cursor(), seq + 1, new JSONArray().put(change)))
                    .put("name", name)
                    .put("item", edit)
                    .put("follow", false)
                    .put("device", device);
        }
        JSONObject op;
        if (action.equals("bind")) {
            String from = LibraryWire.line(row.getString("site"), owner),
                    to = LibraryWire.line(row.getString("newSite"), owner);
            String vod = row.getString("newId");
            JSONObject prior = find("source", from + "\n" + row.getString("id") + "\nmain");
            if (prior == null
                    || !LibraryWire.safe(to, 128)
                    || !LibraryWire.safe(vod, 256)
                    || find("source", to + "\n" + vod + "\nmain") != null) {
                consume(name, edit, "来源绑定已变化");
                return null;
            }
            op =
                    LibraryWire.op("source.bind", prior.getString("mediaId"), 0)
                            .put("lineId", to)
                            .put("vodId", vod)
                            .put("editionId", "main")
                            .put("matchType", "confirmed")
                            .put("observedRevision", base);
        } else if (action.equals("clear") || action.equals("clearAll")) {
            op =
                    new JSONObject()
                            .put("type", "history.clear")
                            .put("baseRevision", base)
                            .put("clearProgress", action.equals("clearAll"));
        } else {
            String line = LibraryWire.line(row.getString("site"), owner), vod = row.getString("id");
            String ed = wireVersion == 2 ? row.optString("cloudEdition", "") : "main", id;
            if (ed.isEmpty()) {
                consume(name, edit, "缺少已确认的版本，请同步后重选，未更改记录");
                return null;
            }
            if (wireVersion == 2 && !row.optString("cloudMedia").isEmpty()) {
                id = row.getString("cloudMedia");
                if (!selectedOwner(line, vod, id, ed, row.optString("cloudEpisode"))) {
                    consume(name, edit, "所选来源已变更，未更改历史");
                    return null;
                }
            } else {
                JSONObject source =
                        wireVersion == 2
                                ? scoped(line, vod, ed, row)
                                : find("source", line + "\n" + vod + "\nmain");
                if (source == null
                        || wireVersion == 2
                                && !"active".equals(source.optString("status", "active"))) {
                    consume(name, edit, "本机记录尚未关联到该版本，未更改记录");
                    return null;
                }
                id = source.getString("mediaId");
            }
            JSONObject history = find("history", id);
            if (history == null
                    || wireVersion == 2
                            && !MobileHistorySelection.sameTarget(
                                    row, history, id, ed, action.equals("episodeClear"))) {
                consume(name, edit, "历史、版本或分集已变化，请重新选择，未更改记录");
                return null;
            }
            if (action.equals("episodeClear")) {
                String episode =
                        wireVersion == 2
                                ? row.getString("cloudEpisode")
                                : history.getString("episodeId");
                JSONObject progress = find("progress", id + "\n" + ed + "\n" + episode);
                if (progress == null) {
                    consume(name, edit, null);
                    return null;
                }
                if (wireVersion == 2
                        && (!id.equals(progress.optString("mediaId"))
                                || !ed.equals(progress.optString("editionId"))
                                || !episode.equals(progress.optString("episodeId")))) {
                    consume(name, edit, "分集进度归属已变化，未更改记录");
                    return null;
                }
                op =
                        LibraryWire.op("progress.clear", id, progress.getLong("_rev"))
                                .put("scope", "episode")
                                .put("editionId", ed)
                                .put("episodeId", episode);
            } else if (action.equals("hide"))
                op = LibraryWire.op("history.hide", id, history.getLong("_rev"));
            else
                op =
                        LibraryWire.op("history.remove", id, history.getLong("_rev"))
                                .put("clearProgress", action.equals("removeAll"));
        }
        JSONArray business = new JSONArray().put(op);
        if (wireVersion == 2) shapeV2(business, null, row, base);
        return new JSONObject()
                .put("request", envelope(base, seq + 1, business))
                .put("name", name)
                .put("item", edit)
                .put("follow", false)
                .put("device", device);
    }

    private static String conflictReason(JSONObject edit) {
        String reason = edit.optString("conflict");
        if ("conflict".equals(reason)) return "另一设备已更新";
        if ("identity_conflict".equals(reason)) return "来源归属需核对";
        return reason.isEmpty() || reason.matches("[a-z_]+") ? "记录有变化，请核对" : reason;
    }

    private static String progressChoiceLabel(JSONObject edit) throws JSONException {
        JSONObject row = edit.getJSONObject("row");
        String episode =
                edit.optString(
                        "capturedEpisode", row.optString("cloudEpisode", LibraryWire.episode(row)));
        long duration = row.optLong("duration");
        return row.optString("title", "未命名记录")
                + " · "
                + row.optString("episode")
                + " · 剪辑版 "
                + row.optString("cloudEdition", "main")
                + " · 规范集 "
                + episode
                + "\n本机 "
                + Math.max(0, row.optLong("position")) / 1000
                + " 秒"
                + (duration > 0 ? " / " + duration / 1000 + " 秒" : "")
                + (edit.has("conflict") ? " · " + conflictReason(edit) : "");
    }

    private static String otherChoiceLabel(JSONObject edit) {
        String action;
        switch (edit.optString("type")) {
            case "favorite":
                action = edit.optBoolean("remove") ? "取消收藏" : "添加收藏";
                break;
            case "pin":
                action = "调整收藏置顶";
                break;
            case "history":
                action = edit.optBoolean("remove") ? "移除历史" : "更新历史";
                break;
            default:
                switch (edit.optString("action")) {
                    case "clear":
                        action = "清空历史";
                        break;
                    case "clearAll":
                        action = "清空历史及全部进度";
                        break;
                    case "episodeClear":
                        action = "清除单集进度";
                        break;
                    case "hide":
                        action = "隐藏观看记录";
                        break;
                    case "remove":
                        action = "删除历史";
                        break;
                    case "removeAll":
                        action = "删除历史及进度";
                        break;
                    case "restoreTrial":
                        action = "恢复换源前进度";
                        break;
                    case "unlinkSource":
                        action = "解除来源绑定";
                        break;
                    case "disputeSource":
                        action = "标记来源争议";
                        break;
                    case "confirmSource":
                        action = "确认来源";
                        break;
                    default:
                        action = "调整来源绑定";
                }
        }
        JSONObject row = edit.optJSONObject("row");
        if (row != null) {
            String episode =
                    edit.optString(
                            "capturedEpisode",
                            row.optString("cloudEpisode", row.optString("episode")));
            if (!row.optString("title").isEmpty()) action += " · " + row.optString("title");
            if (!episode.isEmpty()) action += " · " + episode;
            if (row.has("cloudEdition")) action += " · 剪辑版 " + row.optString("cloudEdition");
        }
        return action + " · " + conflictReason(edit);
    }

    private void otherChoices(Runnable updated) {
        Object screen = a.current;
        WatchHistory.STORAGE_EXECUTOR.execute(
                () -> {
                    try {
                        check();
                        long shown = cursor();
                        Map<String, String> versions = new TreeMap<>();
                        List<String> names = new ArrayList<>();
                        for (Map.Entry<String, ?> entry : raw.getAll().entrySet()) {
                            String name = entry.getKey();
                            if (!name.startsWith(pending) || name.startsWith(pending + "progress."))
                                continue;
                            if (!(entry.getValue() instanceof String)) continue;
                            String version = (String) entry.getValue();
                            if (new JSONObject(version).has("conflict"))
                                versions.put(name, version);
                        }
                        List<String> keys = new ArrayList<>(versions.keySet());
                        for (String key : keys)
                            names.add(otherChoiceLabel(new JSONObject(versions.get(key))));
                        a.ui.post(
                                () -> {
                                    if (!currentScreen(screen) || !enabled()) return;
                                    if (cursor() != shown) {
                                        a.toast("记录已更新，请重新选择");
                                        return;
                                    }
                                    if (keys.isEmpty()) {
                                        a.toast("暂无待处理的其他冲突");
                                        return;
                                    }
                                    new MobileWebsiteDialog(a)
                                            .setTitle("逐项核对其他冲突")
                                            .setItems(
                                                    names.toArray(new String[0]),
                                                    (d, i) -> {
                                                        if (!currentScreen(screen) || !enabled())
                                                            return;
                                                        String key = keys.get(i);
                                                        new MobileWebsiteDialog(a)
                                                                .setTitle("采用云端版本？")
                                                                .setMessage(
                                                                        names.get(i)
                                                                                + "\n\n仅放弃这项本机操作。其他冲突仍待处理。")
                                                                .setNegativeButton("暂不处理", null)
                                                                .setPositiveButton(
                                                                        "采用云端版本",
                                                                        (dialog, which) -> {
                                                                            if (currentScreen(
                                                                                            screen)
                                                                                    && enabled())
                                                                                resolve(
                                                                                        false,
                                                                                        shown,
                                                                                        Collections
                                                                                                .singletonMap(
                                                                                                        key,
                                                                                                        versions
                                                                                                                .get(
                                                                                                                        key)),
                                                                                        updated);
                                                                        })
                                                                .show();
                                                    })
                                            .show();
                                });
                    } catch (Exception changed) {
                        a.ui.post(
                                () -> {
                                    if (currentScreen(screen)) a.toast("无法读取冲突记录，请重试");
                                });
                    }
                });
    }

    private void progressChoices(Runnable updated) {
        Object screen = a.current;
        WatchHistory.STORAGE_EXECUTOR.execute(
                () -> {
                    try {
                        check();
                        long shown = cursor();
                        Map<String, ?> snapshot = raw.getAll();
                        List<ProgressChoice> choices = new ArrayList<>();
                        List<String> names = new ArrayList<>();
                        for (Map.Entry<String, ?> entry : snapshot.entrySet()) {
                            if (!entry.getKey().startsWith(pending + "progress.")) continue;
                            String version = (String) entry.getValue();
                            JSONObject value = new JSONObject(version);
                            if (!value.has("conflict")) continue;
                            JSONObject row = value.getJSONObject("row");
                            names.add(progressChoiceLabel(value));
                            String sample = sampleKey(row.getString("site"), row.getString("id"));
                            choices.add(
                                    new ProgressChoice(
                                            entry.getKey(),
                                            version,
                                            sample,
                                            (String) snapshot.get(sample)));
                        }
                        for (Map.Entry<String, ?> entry : snapshot.entrySet()) {
                            if (!entry.getKey().startsWith(setting + "retained.")) continue;
                            String version = (String) entry.getValue();
                            names.add("本机暂存 · " + progressChoiceLabel(new JSONObject(version)));
                            choices.add(new ProgressChoice(entry.getKey(), version, null, null));
                        }
                        a.ui.post(
                                () -> {
                                    if (!currentScreen(screen) || !enabled()) return;
                                    if (cursor() != shown) {
                                        a.toast("记录已更新，请重新选择");
                                        return;
                                    }
                                    showProgressChoices(choices, names, shown, updated);
                                });
                    } catch (Exception changed) {
                        a.ui.post(
                                () -> {
                                    if (currentScreen(screen)) a.toast("无法读取冲突记录，请重试");
                                });
                    }
                });
    }

    // A progress key is per episode. A private playback sample is shared by all
    // episodes of a title. Never discard a sample of a different episode or version.
    private static final class ProgressChoice {
        final String key, version, sampleKey, sample;

        ProgressChoice(String key, String version, String sampleKey, String sample) {
            this.key = key;
            this.version = version;
            this.sampleKey = sampleKey;
            this.sample = sample;
        }
    }

    private boolean sameProgressSample(JSONObject edit, String sample) throws JSONException {
        if (sample == null) return false;
        JSONObject stored = new JSONObject(sample), row = edit.getJSONObject("row");
        JSONObject current = stored.optJSONObject("row");
        return current != null
                && LibraryWire.episode(row).equals(stored.optString("ep"))
                && row.optString("cloudEdition", "main")
                        .equals(current.optString("cloudEdition", "main"))
                && row.optLong("position") == current.optLong("position")
                && row.optLong("duration") == current.optLong("duration")
                && row.optLong("updated") == current.optLong("updated")
                && row.optString("cloudMedia").equals(current.optString("cloudMedia"))
                && edit.optString("capturedMedia").equals(stored.optString("capturedMedia"))
                && edit.optString("capturedEpisode").equals(stored.optString("capturedEpisode"))
                && edit.optString("capturedSource").equals(stored.optString("capturedSource"))
                && edit.optLong("capturedSourceRevision", -1)
                        == stored.optLong("capturedSourceRevision", -1);
    }

    private void showProgressChoices(
            List<ProgressChoice> choices, List<String> names, long shown, Runnable updated) {
        if (choices.isEmpty()) {
            a.toast("没有单集冲突或本机暂存");
            return;
        }
        Object screen = a.current;
        new MobileWebsiteDialog(a)
                .setTitle("单集冲突与本机暂存")
                .setItems(
                        names.toArray(new String[0]),
                        (d, i) -> {
                            if (!currentScreen(screen) || !enabled()) return;
                            ProgressChoice choice = choices.get(i);
                            String k = choice.key, before = choice.version;
                            if (choice.sampleKey == null) {
                                new MobileWebsiteDialog(a)
                                        .setTitle("冲突期间的本机位置")
                                        .setMessage(
                                                names.get(i) + "\n\n仅供核对，不会自动续播或上传。移除暂存不影响待处理冲突。")
                                        .setNegativeButton("保留", null)
                                        .setPositiveButton(
                                                "移除此暂存",
                                                (dialog, which) -> {
                                                    if (!currentScreen(screen) || !enabled())
                                                        return;
                                                    localEdit(
                                                            () -> {
                                                                if (!enabled()
                                                                        || !before.equals(
                                                                                raw.getString(
                                                                                        k, null)))
                                                                    throw new IOException();
                                                                if (!WorkerPreferences.persist(
                                                                        raw.edit().remove(k)))
                                                                    throw new IdentityHold(
                                                                            "移除暂存失败");
                                                            },
                                                            () -> a.toast("已移除本机暂存"),
                                                            null);
                                                })
                                        .show();
                                return;
                            }
                            new MobileWebsiteDialog(a)
                                    .setTitle(names.get(i))
                                    .setItems(
                                            new String[] {"采用云端进度", "接管并使用本机位置", "确认从零重播"},
                                            (dialog, which) -> {
                                                if (!currentScreen(screen) || !enabled()) return;
                                                localEdit(
                                                        () -> {
                                                            if (!enabled()
                                                                    || cursor() != shown
                                                                    || !before.equals(
                                                                            raw.getString(k, null))
                                                                    || !Objects.equals(
                                                                            choice.sample,
                                                                            raw.getString(
                                                                                    choice.sampleKey,
                                                                                    null)))
                                                                throw new IOException();
                                                            JSONObject item =
                                                                    new JSONObject(before);
                                                            SharedPreferences.Editor e = raw.edit();
                                                            if (choice.sample != null) {
                                                                JSONObject
                                                                        sample =
                                                                                new JSONObject(
                                                                                        choice.sample),
                                                                        row =
                                                                                item.getJSONObject(
                                                                                        "row");
                                                                if (LibraryWire.episode(row)
                                                                        .equals(
                                                                                sample.optString(
                                                                                        "ep"))) {
                                                                    if (!sameProgressSample(
                                                                            item, choice.sample))
                                                                        retainSample(e, sample);
                                                                    e.remove(choice.sampleKey);
                                                                }
                                                            }
                                                            if (which == 0) {
                                                                e.remove(k)
                                                                        .remove(
                                                                                setting + "play."
                                                                                        + k);
                                                            } else {
                                                                item.remove("conflict");
                                                                item.put(
                                                                                "explicit",
                                                                                which == 2
                                                                                        ? "restart"
                                                                                        : "takeover")
                                                                        .put("observed", shown)
                                                                        .put("seek", true)
                                                                        .put(
                                                                                "stamp",
                                                                                LibraryWire.uuid());
                                                                if (which == 2)
                                                                    item.getJSONObject("row")
                                                                            .put("position", 0);
                                                                e.putString(k, item.toString());
                                                            }
                                                            if (!WorkerPreferences.persist(
                                                                    e.remove(setting + "checked")))
                                                                throw new IdentityHold(
                                                                        "未能保存选择，请重新核对");
                                                        },
                                                        () -> runAndNotify(updated),
                                                        null);
                                            })
                                    .show();
                        })
                .show();
    }

    private void resolve(boolean merge, long shown, Map<String, String> targets, Runnable updated) {
        localEdit(
                () -> {
                    if (!enabled() || cursor() != shown || (!merge && targets.size() != 1))
                        throw new IOException();
                    SharedPreferences.Editor ed = raw.edit();
                    for (Map.Entry<String, String> target : targets.entrySet()) {
                        String name = target.getKey();
                        if (!name.startsWith(pending)
                                || !target.getValue().equals(raw.getString(name, null)))
                            throw new IOException();
                        JSONObject item = new JSONObject(target.getValue());
                        if (merge) {
                            ed.putString(name, item.put("local", false).toString());
                        } else {
                            if (!item.has("conflict") || name.startsWith(pending + "progress."))
                                throw new IOException();
                            // The queued history key already includes the mapped season, if any.
                            String ref = name.substring(pending.length());
                            if (ref.startsWith("favorite.") || ref.startsWith("history."))
                                ed.putBoolean(setting + "seen." + ref, true);
                            ed.remove(name);
                        }
                    }
                    if (!WorkerPreferences.persist(ed)) throw new IdentityHold("未能保存选择，请重新核对");
                },
                () -> runAndNotify(updated),
                null);
    }

    // Only offline changes present at confirmation time are eligible. Keep their conflict flags.
    private void confirmOfflineMerge(Runnable updated) {
        Object screen = a.current;
        WatchHistory.STORAGE_EXECUTOR.execute(
                () -> {
                    try {
                        check();
                        long shown = cursor();
                        Map<String, String> targets = new HashMap<>();
                        for (Map.Entry<String, ?> entry : raw.getAll().entrySet()) {
                            if (!entry.getKey().startsWith(pending)) continue;
                            String version = (String) entry.getValue();
                            if (new JSONObject(version).optBoolean("local"))
                                targets.put(entry.getKey(), version);
                        }
                        a.ui.post(
                                () -> {
                                    if (!currentScreen(screen) || !enabled()) return;
                                    if (cursor() != shown) {
                                        a.toast("记录已更新，请重新选择");
                                        return;
                                    }
                                    if (targets.isEmpty()) {
                                        a.toast("暂无需要合并的离线记录");
                                        return;
                                    }
                                    new MobileWebsiteDialog(a)
                                            .setTitle("合并本机离线记录")
                                            .setMessage(
                                                    "合并关闭同步期间的 "
                                                            + targets.size()
                                                            + " 项本机改动？冲突记录将保留待处理。")
                                            .setNegativeButton("取消", null)
                                            .setPositiveButton(
                                                    "确定",
                                                    (d, w) -> {
                                                        if (currentScreen(screen) && enabled())
                                                            resolve(true, shown, targets, updated);
                                                    })
                                            .show();
                                });
                    } catch (Exception stale) {
                        a.ui.post(
                                () -> {
                                    if (currentScreen(screen)) a.toast("无法读取待处理记录，请重试");
                                });
                    }
                });
    }

    private static final class Rejected extends IOException {
        final int status;
        final JSONObject body;

        Rejected(int status, String text) {
            super("library error " + status);
            this.status = status;
            JSONObject parsed;
            try {
                parsed = new JSONObject(text);
            } catch (Exception e) {
                parsed = new JSONObject();
            }
            body = parsed;
        }
    }

    private JSONObject request(String path, JSONObject body) throws Exception {
        check();
        if (!enabled()) throw new IOException();
        boolean v2 = wireVersion == 2 && path.startsWith("me/library/");
        CloudTvSession.Reply reply =
                account.call(
                        generation,
                        body == null ? "GET" : "POST",
                        "/api/v2/" + path,
                        body,
                        v2 ? "X-Library-Schema" : null,
                        v2 ? "2" : null);
        int status = reply.status;
        String text = reply.body;
        check();
        if (status == 429) raw.edit().putLong(setting + "retry", reply.revision).apply();
        if (status != 200) throw new Rejected(status, text);
        return new JSONObject(text);
    }

    private void open() throws IOException {
        File file = new File(a.getNoBackupFilesDir(), "library-" + owner + ".db");
        if (!file.isFile()
                && !WorkerPreferences.persist(
                        raw.edit().remove(setting + "cursor").remove(setting + "checked")))
            throw new IOException();
        db = SQLiteDatabase.openOrCreateDatabase(file, null);
        db.execSQL(
                "CREATE TABLE IF NOT EXISTS entity(kind TEXT,k TEXT,media TEXT,ref TEXT,rev INTEGER,value TEXT,PRIMARY KEY(kind,k))");
        db.execSQL("CREATE INDEX IF NOT EXISTS lookup ON entity(kind,ref)");
        db.execSQL("CREATE INDEX IF NOT EXISTS media_key ON entity(kind,media)");
    }

    // Resolve a cloud episode against actual playable entries. Never use an array
    // position as an episode identity across lines.
    static HistoryResumeMatcher.EpisodeMatch cloudMatch(Cms.Video video, WatchHistory.Entry entry) {
        if (video == null || video.lines == null || entry == null || entry.cloudEpisode.isEmpty())
            return null;
        if (!compatibleCloudMetadata(entry, video)) return null;
        String wanted = entry.cloudEpisode;
        boolean local = wanted.startsWith("local-");
        String key =
                PlaybackLineSelection.episodeKey(
                        wanted.matches("ep-[0-9]{1,5}") ? wanted.substring(3) : wanted);
        // Whole-work bindings have no cloudMapping. They still receive the same
        // protocol-2 season, date, range and special keys as an explicit mapping.
        boolean simple = !key.isEmpty() && !key.startsWith("s");
        if (!local && !simple) {
            key = MobileEpisodeScope.nice(wanted, "");
            if (key.isEmpty()) {
                if (!EXTENDED_EPISODE.matcher(wanted).matches()) return null;
                key = wanted;
            }
        }
        int season =
                key.startsWith("s") && key.contains("-e")
                        ? Integer.parseInt(key.substring(1, key.indexOf("-e")))
                        : 0;
        int oldSeason = cloudSeason(entry.title, entry.line, season);
        if (oldSeason < 0) return null;
        HistoryResumeMatcher.EpisodeMatch best = null;
        for (Cms.Line line : video.lines) {
            if (line == null || line.episodes == null) continue;
            if (!PlaybackLineSelection.compatibleLine(entry.line, line)
                    || cloudSeason(video.title, PlaybackLineSelection.seasonLabel(line), season)
                            != oldSeason) continue;
            Cms.Episode found = null;
            boolean ambiguous = false;
            for (int i = 0; i < line.episodes.size(); i++) {
                Cms.Episode episode = line.episodes.get(i);
                if (episode == null
                        || episode.name == null
                        || (episode.url == null
                                || episode.url.trim().isEmpty()
                                || "待补链".equals(episode.url))) continue;
                boolean matches =
                        local
                                ? wanted.equals(LibraryWire.localEpisode(video.id, episode.name, i))
                                : key.equals(
                                        simple
                                                ? PlaybackLineSelection.episodeKey(episode.name)
                                                : MobileEpisodeScope.nice(episode.name, ""));
                if (!matches) continue;
                if (found != null) {
                    ambiguous = true;
                    break;
                }
                found = episode;
            }
            if (ambiguous || found == null) continue;
            int score = line.name != null && line.name.equalsIgnoreCase(entry.line) ? 120 : 100;
            if (best == null || score > best.score)
                best = new HistoryResumeMatcher.EpisodeMatch(line, found, score);
        }
        return best;
    }

    private static final java.util.regex.Pattern EXTENDED_EPISODE =
            java.util.regex.Pattern.compile(
                    "d[0-9]{8}(?:-(?:a|b|full|extra|pure))?|r[0-9]{3,5}-[0-9]{3,5}|e[0-9]{3,4}-[0-9]{1,2}"
                            + "|(?:sp|ova|oad|trailer|interview|recap)-[0-9]{3}");

    // 0 means unspecified. A conflicting title, explicit line or episode is never usable.
    private static int cloudSeason(String title, String line, int episodeSeason) {
        int result = episodeSeason;
        int titleSeason = HistoryResumeMatcher.extractSeasonNumber(title);
        int lineSeason = HistoryResumeMatcher.extractExplicitLineSeasonNumber(line);
        if (titleSeason > 0) {
            if (result > 0 && result != titleSeason) return -1;
            result = titleSeason;
        }
        if (lineSeason <= 0) return result;
        return result > 0 && result != lineSeason ? -1 : lineSeason;
    }

    static void bindEpisode(Cms.Site site, Cms.Video video, WatchHistory.Entry entry) {
        if (entry == null || entry.cloudEpisode.isEmpty() || site == null || video == null) return;
        if (!Objects.equals(site.key, entry.site)
                || !Objects.equals(video.id, entry.id)
                || !CloudTvManagedSites.tagged(site)) return;
        HistoryResumeMatcher.EpisodeMatch match =
                entry.cloudMapping.isEmpty()
                        ? cloudMatch(video, entry)
                        : mappedCloudMatch(video, entry);
        if (match == null) return;
        entry.index = match.line.episodes.indexOf(match.episode);
        entry.episode = match.episode.name;
        entry.line = match.line.name;
    }

    static HistoryResumeMatcher.EpisodeMatch mappedCloudMatch(
            Cms.Video video, WatchHistory.Entry entry) {
        try {
            JSONObject context = new JSONObject(entry.cloudMapping);
            if (video == null
                    || !video.id.equals(context.getString("vodId"))
                    || !entry.cloudEdition.equals(context.optString("editionId", "main"))
                    || "disputed".equals(context.optString("status"))
                    || entry.cloudEpisode.isEmpty()) return null;
            // A verified numbering rule cannot override a changed work or a conflicting season.
            if (!compatibleCloudMetadata(entry, video)) return null;
            int season = Math.max(0, HistoryResumeMatcher.extractSeasonNumber(entry.cloudEpisode));
            int savedSeason = cloudSeason(entry.title, entry.line, season);
            if (savedSeason < 0) return null;
            HistoryResumeMatcher.EpisodeMatch best = null;
            for (Cms.Line line : video.lines) {
                if (line == null
                        || !PlaybackLineSelection.compatibleLine(entry.line, line)
                        || cloudSeason(video.title, PlaybackLineSelection.seasonLabel(line), season)
                                != savedSeason) continue;
                Cms.Episode hit = null;
                boolean duplicate = false;
                for (int i = 0; i < line.episodes.size(); i++) {
                    Cms.Episode ep = line.episodes.get(i);
                    if (ep == null
                            || ep.url == null
                            || ep.url.trim().isEmpty()
                            || "待补链".equals(ep.url)
                            || ep.name == null) continue;
                    JSONObject row =
                            new JSONObject()
                                    .put("id", video.id)
                                    .put("index", i)
                                    .put("episode", ep.name);
                    String candidate =
                            MobileEpisodeScope.target(
                                    context,
                                    MobileEpisodeScope.coordinate(row),
                                    MobileEpisodeScope.nice(ep.name, LibraryWire.episode(row)));
                    if (!entry.cloudEpisode.equals(candidate)
                            && (candidate.isEmpty()
                                    || !MobileEpisodeScope.allowLegacy(context, ep.name)
                                    || !entry.cloudEpisode.equals(LibraryWire.episode(row))))
                        continue;
                    if (hit != null) {
                        duplicate = true;
                        break;
                    }
                    hit = ep;
                }
                if (!duplicate && hit != null) {
                    int score =
                            line.name != null && line.name.equalsIgnoreCase(entry.line) ? 120 : 100;
                    if (best == null || score > best.score)
                        best = new HistoryResumeMatcher.EpisodeMatch(line, hit, score);
                }
            }
            return best;
        } catch (Exception invalidMapping) {
            return null;
        }
    }

    /** A local sample is not permission to play back a historical binding after dispute, remap or another device's seek. */
    private void recordEdition(JSONObject row) throws Exception {
        if (raw.getInt(setting + "wire", 1) != 2) return;
        String site = row.optString("site"),
                id = row.optString("id"),
                line = LibraryWire.line(site, owner);
        if (!LibraryWire.safe(line, 128)) return;
        File p = new File(a.getNoBackupFilesDir(), "library-" + owner + ".db");
        if (!p.isFile()) return;
        try (SQLiteDatabase d =
                SQLiteDatabase.openDatabase(p.getPath(), null, SQLiteDatabase.OPEN_READONLY)) {
            String hint = row.optString("cloudEdition", "main");
            String chosen = playbackEdition(d, line, id, hint);
            // Keep a named cut for review even after its binding disappears.
            if (!chosen.isEmpty()) row.put("cloudEdition", chosen);
            else if ("main".equals(hint)) row.put("cloudEdition", "unconfirmed-edition");
        }
    }

    private boolean acceptLocalResume(
            JSONObject event, String line, String vod, String label, String ep, String name)
            throws Exception {
        if (raw.getInt(setting + "wire", 1) != 2)
            return "main".equals(event.getJSONObject("row").optString("cloudEdition", "main"));
        if (event.has("conflict") || !event.has("capturedSource") || event.optBoolean("remove"))
            return false;
        JSONObject saved = event.optJSONObject("row");
        String ed = saved == null ? "main" : saved.optString("cloudEdition", "main");
        String sid = event.optString("capturedSource");
        if (!sid.isEmpty() && raw.getBoolean(setting + "excluded." + sid, false)) return false;
        File path = new File(a.getNoBackupFilesDir(), "library-" + owner + ".db");
        if (!path.isFile()) return false;
        String ref = line + "\n" + vod + "\n" + ed;
        try (SQLiteDatabase store =
                SQLiteDatabase.openDatabase(path.getPath(), null, SQLiteDatabase.OPEN_READONLY)) {
            if (!ed.equals(playbackEdition(store, line, vod, "main"))) return false;
            if (sid.isEmpty()) {
                if (event.optLong("observed", -1) != cursor()) return false;
                try (Cursor c =
                        store.rawQuery(
                                "SELECT 1 FROM entity WHERE kind='source' AND ref=? LIMIT 1",
                                new String[] {ref})) {
                    return !c.moveToFirst();
                }
            }
            try (Cursor c =
                    store.rawQuery(
                            "SELECT value,rev FROM entity WHERE kind='source' AND k=? AND ref=?",
                            new String[] {sid, ref})) {
                if (!c.moveToFirst()
                        || c.getLong(1) != event.optLong("capturedSourceRevision", -2)
                        || "disputed".equals(new JSONObject(c.getString(0)).optString("status")))
                    return false;
            }
            String[] route = localTarget(this, store, ref, label, ep);
            if (route == null) return false;
            try (Cursor c =
                    store.rawQuery(
                            "SELECT rev FROM entity WHERE kind='progress' AND ref IN (?,?)",
                            new String[] {
                                route[0] + "\n" + ed + "\n" + route[2],
                                route[0]
                                        + "\n"
                                        + ed
                                        + "\n"
                                        + ("identity".equals(route[3]) ? ep : route[2])
                            })) {
                if (c.moveToFirst()) {
                    long rev = c.getLong(0);
                    if ((rev > event.optLong("observed")
                                    && rev != raw.getLong(setting + "own." + name, -1))
                            || c.moveToNext()) return false;
                }
            }
            return true;
        }
    }

    static int resume(MainActivity a, String site, String id, String name, int index) {
        return resume(a, site, id, name, index, null);
    }

    // A nonzero request can also arrive directly from a history card. Check the exact
    // position against the local cloud mirror before any timer or player callback runs.
    static String mobileResumeAnchor(
            MainActivity a, String site, String id, String name, int index, int position) {
        if (position <= 0 || !a.prefs.getBoolean("cloudtv.resume", true)) return null;
        String[] origin = new String[2];
        int saved = resume(a, site, id, name, index, origin);
        if (origin[1] == null) return null;
        // The second part is local evidence of a player start, never authority to reclaim progress.
        String anchor = position == saved && origin[0] != null ? origin[0] : "";
        return anchor + ":" + origin[1] + ":" + position;
    }

    private String anchorKey(String name) {
        return PROCESS + "." + generation + "." + name;
    }

    private static int resume(
            MainActivity a, String site, String id, String name, int index, String[] origin) {
        try {
            ViewingLibrary s = new ViewingLibrary(a);
            String line = LibraryWire.line(site, s.owner);
            if (line.isEmpty() || !LibraryWire.safe(id, 256)) return -1;
            String episode =
                    LibraryWire.episode(
                            new JSONObject()
                                    .put("id", id)
                                    .put("episode", name)
                                    .put("index", index));
            String ref = s.key("progress", site, id) + "." + episode;
            if (origin != null) {
                if (!s.enabled() || s.raw.contains(s.pending + ref)) return -1;
                origin[1] = Long.toString(s.cursor());
                if (!s.raw.contains(s.setting + "play." + s.pending + ref)) return -1;
            }
            String item = s.raw.getString(s.pending + ref, null);
            JSONObject edit = item == null ? null : new JSONObject(item);
            // A disputed event is evidence for the review dialog, not a resume decision.
            if (edit != null && (edit.has("conflict") || edit.optBoolean("remove"))) return -1;
            JSONObject sample = new JSONObject(s.raw.getString(s.sampleKey(site, id), "{}"));
            if (episode.equals(sample.optString("ep"))
                    && sample.has("row")
                    && s.acceptLocalResume(sample, line, id, name, episode, s.pending + ref)) {
                JSONObject row = sample.getJSONObject("row");
                s.check();
                return LibraryWire.complete(row) ? 0 : row.optInt("position");
            }
            if (edit != null
                    && s.acceptLocalResume(edit, line, id, name, episode, s.pending + ref)) {
                JSONObject row = edit.getJSONObject("row");
                s.check();
                return LibraryWire.complete(row) ? 0 : row.optInt("position");
            }
            File path = new File(a.getNoBackupFilesDir(), "library-" + s.owner + ".db");
            if (!path.isFile()) return -1;
            String source = line + "\n" + id + "\nmain";
            if (s.raw.getInt(s.setting + "wire", 1) == 2) {
                try (SQLiteDatabase store =
                        SQLiteDatabase.openDatabase(
                                path.getPath(), null, SQLiteDatabase.OPEN_READONLY)) {
                    String ed = s.playbackEdition(store, line, id, "main");
                    if (ed.isEmpty()) return -1;
                    source = line + "\n" + id + "\n" + ed;
                    String[] target = localTarget(s, store, source, name, episode);
                    if (target == null) return -1;
                    String prefix = target[0] + "\n" + target[1] + "\n", canonical = target[2];
                    boolean legacyAllowed =
                            "identity".equals(target[3]) && !canonical.equals(episode);
                    String[] refs = {
                        prefix + canonical, legacyAllowed ? prefix + episode : prefix + canonical
                    };
                    try (Cursor c =
                            store.rawQuery(
                                    "SELECT value,rev FROM entity WHERE kind='progress' AND ref IN (?,?)",
                                    refs)) {
                        if (!c.moveToFirst()) return -1;
                        JSONObject v = new JSONObject(c.getString(0));
                        long revision = c.getLong(1);
                        if (c.moveToNext()) return -1;
                        s.check();
                        if (origin != null)
                            origin[0] =
                                    LibraryWire.resumeAnchor(
                                            s.anchorKey(s.pending + ref), revision, v);
                        return v.optBoolean("completed") ? 0 : v.optInt("positionMs");
                    }
                }
            }
            String sql =
                    "SELECT p.value,p.rev FROM entity s JOIN entity p ON p.kind='progress' "
                            + "AND p.ref=(s.media||char(10)||'main'||char(10)||?) "
                            + "WHERE s.kind='source' AND s.ref=? LIMIT 1";
            try (SQLiteDatabase store =
                            SQLiteDatabase.openDatabase(
                                    path.getPath(), null, SQLiteDatabase.OPEN_READONLY);
                    Cursor c = store.rawQuery(sql, new String[] {episode, source})) {
                if (!c.moveToFirst()) return -1;
                JSONObject progress = new JSONObject(c.getString(0));
                s.check();
                if (origin != null)
                    origin[0] =
                            LibraryWire.resumeAnchor(
                                    s.anchorKey(s.pending + ref), c.getLong(1), progress);
                return progress.optBoolean("completed") ? 0 : progress.optInt("positionMs");
            }
        } catch (Exception ignored) {
            return -1;
        }
    }

    private JSONObject find(String kind, String ref) throws Exception {
        try (Cursor c =
                db.rawQuery(
                        "SELECT value,rev FROM entity WHERE kind=? AND ref=? LIMIT 1",
                        new String[] {kind, ref})) {
            return c.moveToFirst()
                    ? new JSONObject(c.getString(0)).put("_rev", c.getLong(1))
                    : null;
        }
    }

    private static String identity(String kind, JSONObject v, String k) throws Exception {
        if (kind.equals("source"))
            return v.getString("lineId")
                    + "\n"
                    + v.getString("vodId")
                    + "\n"
                    + v.getString("editionId");
        if (kind.equals("progress"))
            return v.getString("mediaId")
                    + "\n"
                    + v.getString("editionId")
                    + "\n"
                    + v.getString("episodeId");
        return k;
    }

    private long cursor() {
        return raw.getLong(setting + "cursor", 0);
    }

    private void pages(boolean snapshot, JSONObject first) throws Exception {
        long start = cursor(), high = -1;
        // A replayed write may have advanced the local cursor before its receipt was saved.
        // Continuation tokens are bound to the cursor of the original persisted request.
        if (first != null) {
            String flight = raw.getString(setting + "flight", null);
            if (flight == null) throw new IOException();
            start = new JSONObject(flight).getJSONObject("request").getLong("cursor");
            long applied = first.getJSONObject("receipt").getLong("appliedRevision");
            if (applied < start || applied > first.getLong("revision")) throw new IOException();
        }
        db.execSQL("DROP TABLE IF EXISTS temp.pages");
        db.execSQL(
                "CREATE TEMP TABLE pages(kind TEXT,k TEXT,media TEXT,ref TEXT,rev INTEGER,value TEXT,PRIMARY KEY(kind,k))");
        String token = "";
        Set<String> tokens = new HashSet<>();
        Set<String> kinds =
                new HashSet<>(
                        Arrays.asList(
                                "media", "source", "alias", "favorite", "history", "progress"));
        for (; ; ) {
            JSONObject page = first;
            first = null;
            if (page == null) {
                if (snapshot)
                    page =
                            request(
                                    "me/library/snapshot?limit=100"
                                            + (token.isEmpty() ? "" : "&page=" + token),
                                    null);
                else {
                    JSONObject pull = envelope(start, 0, new JSONArray()).put("limit", 100);
                    if (!token.isEmpty()) pull.put("page", token);
                    page = request("me/library/sync", pull);
                }
            }
            if (page.getInt("schemaVersion") != wireVersion) throw new IOException();
            long upper = page.getLong("revision");
            if (high < 0) high = upper;
            if (upper != high || high < 0 || (!snapshot && high < Math.max(start, cursor())))
                throw new IOException();
            JSONArray changes = page.getJSONArray("changes");
            if (changes.length() > 100) throw new IOException();
            db.beginTransaction();
            try (android.database.sqlite.SQLiteStatement insert =
                    db.compileStatement(
                            // The same entity may reappear across pages. A newer rewind or
                            // tombstone wins.
                            "INSERT OR REPLACE INTO pages SELECT ?1,?2,?3,?4,?5,?6 WHERE NOT EXISTS "
                                    + "(SELECT 1 FROM pages WHERE kind=?1 AND k=?2 AND rev>=?5)")) {
                for (int i = 0; i < changes.length(); i++) {
                    JSONObject x = changes.getJSONObject(i), v = x.optJSONObject("value");
                    String kind = x.getString("kind"), k = x.getString("key");
                    long rev = x.getLong("revision");
                    if (!kinds.contains(kind)
                            || k.isEmpty()
                            || k.length() > 256
                            || rev < 0
                            || rev > high
                            || (!snapshot && rev <= start)
                            || (v == null) != x.getBoolean("deleted")
                            || (snapshot && v == null)) throw new IOException();
                    insert.clearBindings();
                    insert.bindString(1, kind);
                    insert.bindString(2, k);
                    if (v == null) {
                        insert.bindNull(3);
                        insert.bindNull(4);
                        insert.bindNull(6);
                    } else {
                        insert.bindString(3, v.optString("mediaId", k));
                        insert.bindString(4, identity(kind, v, k));
                        insert.bindString(6, v.toString());
                    }
                    insert.bindLong(5, rev);
                    insert.executeInsert();
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
            if (!page.getBoolean("hasMore")) {
                if (page.getLong("nextCursor") != high) throw new IOException();
                check();
                db.beginTransaction();
                try {
                    if (snapshot) db.execSQL("DELETE FROM entity");
                    else
                        try (Cursor deleted =
                                db.rawQuery("SELECT kind,k FROM pages WHERE value IS NULL", null)) {
                            while (deleted.moveToNext())
                                db.delete(
                                        "entity",
                                        "kind=? AND k=?",
                                        new String[] {deleted.getString(0), deleted.getString(1)});
                        }
                    db.execSQL(
                            "INSERT OR REPLACE INTO entity SELECT * FROM pages WHERE value IS NOT NULL");
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
                // A crash before this commit replays the same idempotent entity changes.
                if (!WorkerPreferences.persist(raw.edit().putLong(setting + "cursor", high)))
                    throw new IOException();
                readBack = true;
                break;
            }
            token = page.getString("nextPage");
            if (!token.matches("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+") || !tokens.add(token))
                throw new IOException();
        }
    }

    private void refresh(boolean full) throws Exception {
        if (full) pages(true, null);
        pages(false, null);
    }

    private void consume(String name, JSONObject item, String conflict) throws Exception {
        synchronized (writeLock) {
            String current = raw.getString(name, null);
            if (current == null
                    || !new JSONObject(current).getString("stamp").equals(item.getString("stamp")))
                return;
            SharedPreferences.Editor e = raw.edit();
            if (conflict == null) e.remove(name);
            else e.putString(name, item.put("conflict", conflict).toString());
            if (!WorkerPreferences.persist(e)) throw new IOException();
        }
    }

    private static volatile ManagedResumeBindings resumeBindings;

    // Runs on the same serialized IO executor as project(), including offline starts.
    // The detail screen may use its own history immediately. Never open SQLite from it.
    private void warmResumeBindings() {
        try {
            check();
            ManagedResumeBindings known = resumeBindings;
            if (!enabled() || (known != null && known.current(owner, generation))) return;
            File file = new File(a.getNoBackupFilesDir(), "library-" + owner + ".db");
            if (!file.isFile()) return;
            ManagedResumeBindings index = new ManagedResumeBindings(owner, generation);
            try (SQLiteDatabase store =
                            SQLiteDatabase.openDatabase(
                                    file.getPath(), null, SQLiteDatabase.OPEN_READONLY);
                    Cursor rows =
                            store.rawQuery(
                                    "SELECT ref,media,value FROM entity WHERE kind='source' AND value IS NOT NULL",
                                    null)) {
                int read = 0;
                while (rows.moveToNext()) {
                    if ((++read & 127) == 0) check();
                    JSONObject item = new JSONObject(rows.getString(2));
                    if (!"main".equals(item.optString("editionId", "main"))) continue;
                    index.add(
                            rows.getString(0),
                            rows.getString(1),
                            item.optString("sourceId"),
                            plainActive(item));
                }
            }
            check();
            if (enabled()) resumeBindings = index;
        } catch (Exception unavailable) {
            // No partial index. Regular synchronization can publish a fresh one later.
        }
    }

    // A title or an external ID can rank eligible works, but cannot establish an account binding.
    static List<WatchHistory.Entry> resumeHistory(
            MainActivity a, Cms.Site site, Cms.Video video, List<WatchHistory.Entry> all) {
        if (site == null
                || video == null
                || site.key == null
                || !site.key.startsWith("ct@")
                || all == null
                || all.isEmpty()) return all;
        try {
            ViewingLibrary lib = new ViewingLibrary(a);
            if (!site.key.startsWith(lib.prefix)
                    || video.id == null
                    || !LibraryWire.safe(video.id, 256)) return Collections.emptyList();
            boolean allowed = lib.enabled() && CloudTvManagedSites.managed(a, site);
            String target = LibraryWire.line(site.key, lib.owner) + "\n" + video.id + "\nmain";
            ManagedResumeBindings known = resumeBindings;
            if (known != null && !known.current(lib.owner, lib.generation)) known = null;
            List<WatchHistory.Entry> safe = new ArrayList<>();
            ManagedResumeBindings.Blocked blocked =
                    id -> lib.raw.getBoolean(lib.setting + "excluded." + id, false);
            for (WatchHistory.Entry e : all) {
                if (e == null || e.site == null || !e.site.startsWith(lib.prefix)) continue;
                if (site.key.equals(e.site) && video.id.equals(e.id)) {
                    if (compatibleCloudMetadata(e, video)) safe.add(e);
                    continue;
                }
                if (!allowed || known == null || e.id == null || e.id.isEmpty()) continue;
                String ref = e.site.substring(lib.prefix.length()) + "\n" + e.id + "\nmain";
                if (known.canBorrow(
                                target,
                                ref,
                                e.cloudMedia,
                                e.cloudEdition,
                                e.cloudEpisode,
                                e.cloudMapping,
                                blocked)
                        && LibraryWire.safe(e.id, 256)
                        && compatibleCloudMetadata(e, video)) safe.add(e);
            }
            lib.check();
            return safe;
        } catch (Exception unavailable) {
            return Collections.emptyList();
        }
    }

    // Automatic failover requires two account-scoped source bindings to the same edition.
    static boolean sameMedia(
            MainActivity a, String oldSite, String oldVod, String newSite, String newVod) {
        try {
            ViewingLibrary s = new ViewingLibrary(a);
            if (!oldSite.startsWith(s.prefix) || !newSite.startsWith(s.prefix)) return false;
            File f = new File(a.getNoBackupFilesDir(), "library-" + s.owner + ".db");
            if (!f.isFile()) return false;
            String left = LibraryWire.line(oldSite, s.owner) + "\n" + oldVod + "\nmain";
            String right = LibraryWire.line(newSite, s.owner) + "\n" + newVod + "\nmain";
            try (SQLiteDatabase db =
                            SQLiteDatabase.openDatabase(
                                    f.getPath(), null, SQLiteDatabase.OPEN_READONLY);
                    Cursor rows =
                            db.rawQuery(
                                    "SELECT a.value,b.value FROM entity a JOIN entity b ON a.media=b.media WHERE a.kind='source' AND b.kind='source' AND a.ref=? AND b.ref=?",
                                    new String[] {left, right})) {
                if (!rows.moveToFirst()) return false;
                JSONObject va = new JSONObject(rows.getString(0)),
                        vb = new JSONObject(rows.getString(1));
                boolean safe =
                        plainActive(va)
                                && plainActive(vb)
                                && !s.raw.getBoolean(
                                        s.setting + "excluded." + va.optString("sourceId"), false)
                                && !s.raw.getBoolean(
                                        s.setting + "excluded." + vb.optString("sourceId"), false);
                s.check();
                return safe && !rows.moveToNext();
            }
        } catch (Exception unavailable) {
            return false;
        }
    }

    /** A row scoped across seasons may only lend a position to an exact, unique episode in its edition. */
    private static String[] localTarget(
            ViewingLibrary lib, SQLiteDatabase store, String ref, String label, String legacy)
            throws Exception {
        JSONObject row = new JSONObject().put("episode", label);
        String[] found = null;
        try (Cursor c =
                store.rawQuery(
                        "SELECT value FROM entity WHERE kind='source' AND ref=?",
                        new String[] {ref})) {
            while (c.moveToNext()) {
                JSONObject value = new JSONObject(c.getString(0));
                if (lib.raw.getBoolean(
                                lib.setting + "excluded." + value.optString("sourceId"), false)
                        || "disputed".equals(value.optString("status"))) continue;
                String episode =
                        MobileEpisodeScope.target(
                                value,
                                MobileEpisodeScope.coordinate(row),
                                MobileEpisodeScope.nice(label, legacy));
                if (episode.isEmpty()) continue;
                if (found != null) return null;
                found =
                        new String[] {
                            value.getString("mediaId"),
                            value.optString("editionId", "main"),
                            episode,
                            MobileEpisodeScope.allowLegacy(value, label) ? "identity" : "mapped"
                        };
            }
        }
        return found;
    }

    private static boolean plainActive(JSONObject v) {
        JSONObject scope = v.optJSONObject("scope"), mapping = v.optJSONObject("mapping");
        return !"disputed".equals(v.optString("status"))
                && (scope == null || "whole".equals(scope.optString("kind")))
                && (mapping == null
                        || ("identity".equals(mapping.optString("mode"))
                                && (mapping.optJSONArray("exceptions") == null
                                        || mapping.optJSONArray("exceptions").length() == 0)));
    }

    private String knownSeries(JSONObject row) throws Exception {
        String title = row.optString("title").trim(),
                year = row.optString("mediaYear"),
                douban = row.optString("doubanId");
        int season = HistoryResumeMatcher.extractSeasonNumber(title);
        if (!year.matches("(19|20)[0-9]{2}")
                || !douban.matches("[0-9]{5,12}")
                || season <= 0
                || season > 999) return "";
        row.put("confirmedSeason", season);
        try (Cursor c = db.rawQuery("SELECT media,value FROM entity WHERE kind='media'", null)) {
            while (c.moveToNext()) {
                JSONObject v = new JSONObject(c.getString(1)), ids = v.optJSONObject("externalIds");
                if (ids != null
                        && douban.equals(ids.optString("douban"))
                        && season == v.optInt("season")
                        && year.equals(v.optString("year"))
                        && title.equals(v.optString("title"))
                        && "series".equals(v.optString("mediaType"))) return c.getString(0);
            }
        }
        return "";
    }

    private int wireVersion = 1;

    private boolean hasPriorWork() {
        for (String k : raw.getAll().keySet()) if (k.startsWith(pending)) return true;
        return raw.contains(setting + "flight");
    }

    private JSONObject envelope(long cursor, long next, JSONArray ops) throws Exception {
        return LibraryWire.batch(cursor, next, ops).put("schemaVersion", wireVersion);
    }

    /** Called only when the user actually opens the source to watch. Search/list rows never mutate cloud state. */
    static void reviewOrigin(MainActivity a, String site, String vod, JSONObject verified) {
        try {
            ViewingLibrary lib = new ViewingLibrary(a);
            if (!site.startsWith(lib.prefix) || lib.raw.getInt(lib.setting + "wire", 1) != 2)
                return;
            String tmdb = verified.optString("tmdbKey"), douban = verified.optString("douban");
            if (tmdb.isEmpty() && douban.isEmpty()) return;
            WatchHistory.STORAGE_EXECUTOR.execute(
                    () -> lib.reviewOriginOnStorage(site, vod, tmdb, douban));
        } catch (Exception stale) {
            /* No active owner. */
        }
    }

    private void reviewOriginOnStorage(String site, String vod, String tmdb, String douban) {
        try {
            check();
            if (!enabled() || raw.getInt(setting + "wire", 1) != 2) return;
            File f = new File(a.getNoBackupFilesDir(), "library-" + owner + ".db");
            if (!f.isFile()) return;
            boolean changed = false;
            String ref = LibraryWire.line(site, owner) + "\n" + vod + "\nmain";
            try (SQLiteDatabase db =
                            SQLiteDatabase.openDatabase(
                                    f.getPath(), null, SQLiteDatabase.OPEN_READONLY);
                    Cursor rows =
                            db.rawQuery(
                                    "SELECT s.value,s.rev,m.value FROM entity s JOIN entity m ON m.kind='media' AND m.k=s.media WHERE s.kind='source' AND s.ref=?",
                                    new String[] {ref})) {
                while (rows.moveToNext()) {
                    JSONObject src = new JSONObject(rows.getString(0)),
                            media = new JSONObject(rows.getString(2)),
                            ids = media.optJSONObject("externalIds");
                    if (ids == null) continue;
                    String prev = ids.optString("douban"),
                            mt = ids.optString("tmdb"),
                            type = media.optString("mediaType"),
                            sid = src.getString("sourceId"),
                            ownerMedia = src.getString("mediaId");
                    boolean incompatible =
                            !prev.isEmpty() && !douban.isEmpty() && !prev.equals(douban);
                    if (!mt.isEmpty()
                            && !tmdb.isEmpty()
                            && (type.equals("movie") || type.equals("series")))
                        incompatible |=
                                !((type.equals("movie") ? "movie:" : "tv:") + mt).equals(tmdb);
                    if (!incompatible
                            || "disputed".equals(src.optString("status"))
                            || raw.getBoolean(setting + "excluded." + sid, false)) continue;
                    synchronized (writeLock) {
                        check();
                        if (raw.getBoolean(setting + "excluded." + sid, false)) continue;
                        String name = pending + "sourceChoice." + sid,
                                k = LibraryWire.label(ref + "\n" + ownerMedia);
                        JSONObject row =
                                new JSONObject()
                                        .put("sourceId", sid)
                                        .put("mediaId", ownerMedia)
                                        .put("sourceRevision", rows.getLong(1))
                                        .put("exclusionKey", k);
                        SharedPreferences.Editor edit =
                                raw.edit()
                                        .putBoolean(setting + "excluded." + sid, true)
                                        .putBoolean(setting + "noAuto." + k, true);
                        // Don't replace a user's pending action; the frozen source must be reviewed
                        // explicitly.
                        if (!raw.contains(name))
                            edit.putString(
                                    name,
                                    new JSONObject()
                                            .put("type", "manage")
                                            .put("action", "disputeSource")
                                            .put("observed", cursor())
                                            .put("stamp", LibraryWire.uuid())
                                            .put("row", row)
                                            .toString());
                        changed |= WorkerPreferences.persist(edit);
                    }
                }
            }
            if (changed) {
                schedule(100);
                a.runOnUiThread(
                        () -> {
                            if (a.isDestroyed() || a.isFinishing()) return;
                            try {
                                check();
                            } catch (Exception stale) {
                                return;
                            }
                            a.toast("片源的影片编号已变化，已停止沿用原进度，请核对来源");
                        });
            }
        } catch (Exception unavailable) {
            /* Unavailable origin evidence must not block independent local playback. */
        }
    }

    private static final class IdentityHold extends Exception {
        IdentityHold(String s) {
            super(s);
        }
    }

    // The UI holds an already canonical episode. Validate its owner without applying an offset
    // twice.
    private boolean selectedOwner(
            String line, String vod, String media, String edition, String episode)
            throws Exception {
        if (find("media", media) == null) return false;
        if ("library-only".equals(line)) return media.equals(vod);
        try (Cursor c =
                db.rawQuery(
                        "SELECT value FROM entity WHERE kind='source' AND media=? AND ref=?",
                        new String[] {media, line + "\n" + vod + "\n" + edition})) {
            while (c.moveToNext()) {
                JSONObject src = new JSONObject(c.getString(0));
                if (MobileEpisodeScope.covers(src, episode)
                        && !raw.getBoolean(
                                setting + "excluded." + src.optString("sourceId"), false))
                    return true;
            }
        }
        return false;
    }

    private JSONObject scoped(String line, String vod, String edition, JSONObject row)
            throws Exception {
        List<JSONObject> matches = new ArrayList<>();
        try (Cursor c =
                db.rawQuery(
                        "SELECT value,rev FROM entity WHERE kind='source' AND ref=?",
                        new String[] {line + "\n" + vod + "\n" + edition})) {
            while (c.moveToNext())
                matches.add(new JSONObject(c.getString(0)).put("_rev", c.getLong(1)));
        }
        return scopedSource(matches, row);
    }

    private JSONObject scopedSource(List<JSONObject> matches, JSONObject row) throws Exception {
        if (matches == null || matches.isEmpty()) return null;
        JSONObject one = null;
        String coordinate = MobileEpisodeScope.coordinate(row);
        for (JSONObject b : matches) {
            String target;
            if (row.optBoolean("_favorite")) {
                JSONObject range = b.optJSONObject("scope");
                if ("disputed".equals(b.optString("status"))
                        || (range != null && !"whole".equals(range.optString("kind")))) continue;
                target = ""; // a whole-source favorite never depends on an episode
            } else {
                target =
                        MobileEpisodeScope.target(
                                b,
                                coordinate,
                                MobileEpisodeScope.nice(
                                        row.optString("episode"), LibraryWire.episode(row)));
                if (target.isEmpty()) continue;
            }
            if (raw.getBoolean(setting + "excluded." + b.optString("sourceId"), false)) continue;
            if (one != null) throw new IdentityHold("来源范围不唯一，请核对分集");
            one = b.put("_target", target);
        }
        if (one == null) throw new IdentityHold("本集不在已核实范围内，保留原进度");
        return one;
    }

    // One bounded, account-scoped checkpoint. Never take a maximum position or guess a missing
    // prior value.
    private void readCheckpoint(
            Observation o, SQLiteDatabase local, String ref, WatchHistory.Entry old)
            throws Exception {
        String legacy = LibraryWire.episode(old.json());
        String[] target = localTarget(this, local, ref, old.episode, legacy);
        if (target == null || !target[0].equals(o.media)) return;
        String before = target[0] + "\n" + target[1] + "\n" + target[2];
        try (Cursor c =
                local.rawQuery(
                        "SELECT value,rev FROM entity WHERE kind='progress' AND ref=?",
                        new String[] {before})) {
            if (!c.moveToFirst()) return;
            JSONObject rec = new JSONObject(c.getString(0));
            long pos = rec.optLong("positionMs", -1), duration = rec.optLong("durationMs", -1);
            if (pos < 0 || duration <= 0 || rec.optBoolean("completed") || c.getLong(1) <= 0)
                return;
            JSONObject point =
                    new JSONObject()
                            .put("media", o.media)
                            .put("edition", target[1])
                            .put("episode", target[2])
                            .put("origin", o.originSource)
                            .put("originRev", o.sourceRev)
                            .put(
                                    "to",
                                    LibraryWire.line(o.site, owner)
                                            + "\n"
                                            + o.id
                                            + "\n"
                                            + target[1])
                            .put("title", old.title)
                            .put("before", pos)
                            .put("duration", duration)
                            .put("beforeRev", c.getLong(1))
                            .put("created", System.currentTimeMillis())
                            .put("stamp", LibraryWire.uuid());
            if (!c.moveToNext()) o.checkpoint = point.toString();
        }
    }

    private void noteOwnCheckpoint(SharedPreferences.Editor edit, JSONObject op, long revision)
            throws Exception {
        if (!op.optString("type").startsWith("progress.")) return;
        String text = raw.getString(setting + "lastTrial", "");
        if (text.isEmpty()) return;
        JSONObject point = new JSONObject(text);
        if (point.has("afterRev")
                || !point.getString("media").equals(op.optString("mediaId"))
                || !point.getString("episode").equals(op.optString("episodeId"))
                || !point.getString("edition").equals(op.optString("editionId"))) return;
        JSONObject dest = find("source", point.getString("to")),
                latest =
                        find(
                                "progress",
                                point.getString("media")
                                        + "\n"
                                        + point.getString("edition")
                                        + "\n"
                                        + point.getString("episode"));
        if (dest == null
                || latest == null
                || latest.getLong("_rev") != revision
                || !dest.optString("sourceId").equals(latest.optString("sourceId"))
                || !op.optString("playSessionId").equals(latest.optString("playSessionId"))) return;
        point.put("afterRev", revision)
                .put("session", op.getString("playSessionId"))
                .put("after", latest.getLong("positionMs"))
                .put("toSource", dest.getString("sourceId"))
                .put("toRev", dest.getLong("_rev"));
        edit.putString(setting + "lastTrial", point.toString());
    }

    private void undoMenu(Runnable updated) throws Exception {
        String text = raw.getString(setting + "lastTrial", "");
        if (text.isEmpty()) {
            a.toast("没有可证实的换源前进度");
            return;
        }
        JSONObject p = new JSONObject(text);
        if (System.currentTimeMillis() - p.optLong("created") > 7L * 86400000) {
            raw.edit().remove(setting + "lastTrial").apply();
            a.toast("本机短期检查点已到期，原进度不会自动变更");
            return;
        }
        String[] options =
                p.has("afterRev")
                        ? new String[] {"保留现值", "核对并恢复原进度"}
                        : new String[] {"保留观察", "放弃本次自动关联"};
        new MobileWebsiteDialog(a)
                .setTitle("换源检查点 · " + p.optString("title"))
                .setItems(
                        options,
                        (d, i) -> {
                            if (i == 0) return;
                            try {
                                check();
                                String current = raw.getString(setting + "lastTrial", "");
                                if (!text.equals(current)) {
                                    a.toast("检查点已变化，请重新打开");
                                    return;
                                }
                                if (!p.has("afterRev")) {
                                    Observation o = observation;
                                    if (o != null
                                            && o.owner.equals(owner)
                                            && o.media.equals(p.optString("media")))
                                        synchronized (o) {
                                            o.abandoned = true;
                                            o.ready = false;
                                        }
                                    raw.edit()
                                            .putBoolean(
                                                    setting
                                                            + "noAuto."
                                                            + LibraryWire.label(
                                                                    p.getString("to")
                                                                            + "\n"
                                                                            + p.getString("media")),
                                                    true)
                                            .remove(setting + "lastTrial")
                                            .apply();
                                    a.toast("已放弃自动关联；已保存的资料未回退");
                                    return;
                                }
                                new MobileWebsiteDialog(a)
                                        .setTitle("恢复换源前进度？")
                                        .setMessage(
                                                "仅在云端仍是本次换源写入且来源未变化时恢复。换源前 "
                                                        + p.getLong("before") / 1000
                                                        + " 秒；换源后 "
                                                        + p.getLong("after") / 1000
                                                        + " 秒。其他设备已有新值时不会覆盖。")
                                        .setNegativeButton("取消", null)
                                        .setPositiveButton(
                                                "核对并恢复",
                                                (x, w) ->
                                                        localEdit(
                                                                () -> {
                                                                    String key =
                                                                            pending
                                                                                    + "restore."
                                                                                    + p.getString(
                                                                                            "stamp");
                                                                    if (!enabled()
                                                                            || !text.equals(
                                                                                    raw.getString(
                                                                                            setting
                                                                                                    + "lastTrial",
                                                                                            ""))
                                                                            || raw.contains(key))
                                                                        throw new IdentityHold(
                                                                                "检查点已变化或正在恢复，请重新核对");
                                                                    JSONObject item =
                                                                            new JSONObject()
                                                                                    .put(
                                                                                            "type",
                                                                                            "manage")
                                                                                    .put(
                                                                                            "action",
                                                                                            "restoreTrial")
                                                                                    .put("row", p)
                                                                                    .put(
                                                                                            "observed",
                                                                                            cursor())
                                                                                    .put(
                                                                                            "stamp",
                                                                                            LibraryWire
                                                                                                    .uuid());
                                                                    if (!WorkerPreferences.persist(
                                                                            raw.edit()
                                                                                    .putString(
                                                                                            key,
                                                                                            item
                                                                                                    .toString())))
                                                                        throw new IdentityHold(
                                                                                "未能保存恢复请求");
                                                                },
                                                                () -> runAndNotify(updated),
                                                                null))
                                        .show();
                            } catch (Exception stale) {
                                a.toast("无法核对原值");
                            }
                        })
                .show();
    }

    static final class Observation {
        private String checkpoint;
        final String owner, site, id, episode, origin, media, originSource;
        final long generation, revision, sourceRev;
        final int duration;
        String basis;
        int previous = -1;
        long clock, observedMs;
        boolean ready, jumped, abandoned, natural;

        Observation(
                ViewingLibrary lib,
                String s,
                String v,
                String label,
                WatchHistory.Entry old,
                JSONObject source,
                long rev)
                throws Exception {
            owner = lib.owner;
            site = s;
            id = v;
            episode = label;
            origin = old.site;
            media = source.getString("mediaId");
            originSource = source.getString("sourceId");
            generation = lib.generation;
            revision = lib.cursor();
            sourceRev = rev;
            duration = old.duration;
        }
    }

    private static volatile Observation observation;

    private static int overlapCredits(JSONArray expected, String actual) {
        if (expected == null || actual == null) return 0;
        java.util.Set<String> known = new java.util.HashSet<>();
        for (int i = 0; i < expected.length(); i++)
            known.add(expected.optString(i).trim().toLowerCase(java.util.Locale.ROOT));
        java.util.Set<String> matches = new java.util.HashSet<>();
        for (String n : actual.split("[,，、/;；|]+")) {
            String v = n.trim().toLowerCase(java.util.Locale.ROOT);
            if (!v.isEmpty() && known.contains(v)) matches.add(v);
        }
        return matches.size();
    }

    // Called by the detail worker. A cancelled candidate must never publish its checkpoint.
    static Observation prepareObservation(
            MainActivity a,
            WatchHistory.Entry old,
            Cms.Site site,
            Cms.Video video,
            HistoryResumeMatcher.EpisodeMatch m) {
        try {
            if (!identityReady(a, site.key)
                    || !canConfirm(a, old, site, video, m)
                    || m == null
                    || old.duration <= 0
                    || old.mediaYear == null
                    || !old.mediaYear.matches("(19|20)[0-9]{2}")
                    || !old.mediaYear.equals(video.year)) return null;
            int season = HistoryResumeMatcher.extractSeasonNumber(old.title);
            if (season != HistoryResumeMatcher.extractSeasonNumber(video.title)) return null;
            String evidence = (video.title + " " + video.tag).toLowerCase(java.util.Locale.ROOT);
            if (evidence.matches(".*(加长|剪辑|导演版|重剪|访谈|预告|花絮|trailer|interview).*")) return null;
            ViewingLibrary lib = new ViewingLibrary(a);
            if (!old.site.startsWith(lib.prefix)
                    || old.site.equals(site.key) && old.id.equals(video.id)
                    || !old.cloudEdition.equals("main")) return null;
            File f = new File(a.getNoBackupFilesDir(), "library-" + lib.owner + ".db");
            if (!f.isFile()) return null;
            try (SQLiteDatabase store =
                    SQLiteDatabase.openDatabase(f.getPath(), null, SQLiteDatabase.OPEN_READONLY)) {
                String src = LibraryWire.line(old.site, lib.owner) + "\n" + old.id + "\nmain",
                        dest = LibraryWire.line(site.key, lib.owner) + "\n" + video.id + "\nmain";
                try (Cursor existing =
                        store.rawQuery(
                                "SELECT 1 FROM entity WHERE kind='source' AND ref=? LIMIT 1",
                                new String[] {dest})) {
                    if (existing.moveToFirst()) return null;
                }
                try (Cursor q =
                        store.rawQuery(
                                "SELECT value,rev FROM entity WHERE kind='source' AND ref=?",
                                new String[] {src})) {
                    if (!q.moveToFirst()) return null;
                    JSONObject v = new JSONObject(q.getString(0));
                    long rev = q.getLong(1);
                    if (!plainActive(v)
                            || q.moveToNext()
                            || lib.raw.getBoolean(
                                    lib.setting + "excluded." + v.optString("sourceId"), false)
                            || lib.raw.getBoolean(
                                    lib.setting
                                            + "noAuto."
                                            + LibraryWire.label(
                                                    dest + "\n" + v.optString("mediaId")),
                                    false)) return null;
                    String basis = "";
                    try (Cursor media =
                            store.rawQuery(
                                    "SELECT value FROM entity WHERE kind='media' AND k=?",
                                    new String[] {v.getString("mediaId")})) {
                        if (!media.moveToFirst()) return null;
                        JSONObject original = new JSONObject(media.getString(0)),
                                ids = original.optJSONObject("externalIds"),
                                profile = original.optJSONObject("profile");
                        if (ids == null || profile == null) return null;
                        boolean film = "movie".equals(original.optString("mediaType"));
                        if (!film && season <= 0) return null;
                        String key = film ? video.tmdbMovieId : video.tmdbSeriesId,
                                dbid = video.doubanId != null ? video.doubanId : "";
                        JSONObject provenance = profile.optJSONObject("idProvenance");
                        if (key != null
                                        && !key.isEmpty()
                                        && ids.has("tmdb")
                                        && !ids.optString("tmdb").equals(key)
                                || !dbid.isEmpty()
                                        && ids.has("douban")
                                        && !ids.optString("douban").equals(dbid)) return null;
                        if (provenance != null
                                && ((provenance.has("tmdb")
                                                && key != null
                                                && !key.isEmpty()
                                                && key.equals(ids.optString("tmdb")))
                                        || (provenance.has("douban")
                                                && !dbid.isEmpty()
                                                && dbid.equals(ids.optString("douban")))))
                            basis = "typed_external_id";
                        if (basis.isEmpty()) {
                            if (film && (video.genre == null || !video.genre.contains("电影")))
                                return null;
                            if (overlapCredits(profile.optJSONArray("directors"), video.director)
                                            < 1
                                    || overlapCredits(profile.optJSONArray("cast"), video.actor)
                                            < 2) return null;
                            basis = "verified_credits";
                        }
                    }
                    try (Cursor count =
                            store.rawQuery(
                                    "SELECT count(*) FROM entity WHERE kind='source' AND media=?",
                                    new String[] {v.getString("mediaId")})) {
                        if (!count.moveToFirst() || count.getInt(0) >= 5) {
                            a.runOnUiThread(
                                    () -> {
                                        if (!a.isFinishing() && !a.isDestroyed())
                                            a.toast("来源已满，暂不自动绑定");
                                    });
                            return null;
                        }
                    }
                    lib.check();
                    Observation candidate =
                            new Observation(
                                    lib,
                                    site.key,
                                    video.id,
                                    PlaybackLineSelection.episodeKey(m.episode.name),
                                    old,
                                    v,
                                    rev);
                    candidate.basis = basis;
                    lib.readCheckpoint(candidate, store, src, old);
                    return candidate;
                }
            }
        } catch (Exception notSafe) {
            return null;
        }
    }

    static boolean beginObservation(MainActivity a, Observation candidate) {
        if (candidate == null) return false;
        try {
            ViewingLibrary lib = new ViewingLibrary(a);
            if (!candidate.owner.equals(lib.owner)
                    || candidate.generation != lib.generation
                    || !lib.enabled()
                    || lib.raw.getInt(lib.setting + "wire", 1) != 2
                    || candidate.revision != lib.cursor()
                    || lib.raw.getBoolean(
                            lib.setting + "excluded." + candidate.originSource, false))
                return false;
            observation = candidate;
            if (candidate.checkpoint != null)
                WatchHistory.STORAGE_EXECUTOR.execute(
                        () -> {
                            try {
                                synchronized (lib.writeLock) {
                                    lib.check();
                                    if (observation != candidate
                                            || candidate.revision != lib.cursor()) return;
                                    if (!WorkerPreferences.persist(
                                            lib.raw
                                                    .edit()
                                                    .putString(
                                                            lib.setting + "lastTrial",
                                                            candidate.checkpoint)))
                                        throw new IOException();
                                }
                            } catch (Exception failure) {
                                synchronized (candidate) {
                                    candidate.abandoned = true;
                                    candidate.ready = false;
                                }
                            }
                        });
            return true;
        } catch (Exception stale) {
            return false;
        }
    }

    static void observeFrame(
            MainActivity a,
            String site,
            String vod,
            String episode,
            MoviePlayer player,
            boolean ended) {
        Observation o = observation;
        if (o == null
                || a.privateMode
                || !o.site.equals(site)
                || !o.id.equals(vod)
                || !o.episode.equals(PlaybackLineSelection.episodeKey(episode))) return;
        try {
            ViewingLibrary lib = new ViewingLibrary(a);
            if (!o.owner.equals(lib.owner)
                    || o.generation != lib.generation
                    || player == null
                    || player.getFirstFrameMs() < 0) return;
            int pos = player.getCurrentPosition(), duration = player.getDuration();
            long now = android.os.SystemClock.elapsedRealtime();
            synchronized (o) {
                if (o.abandoned
                        || o.ready
                        || !MobileTransferClock.comparable(o.duration, duration, false)) return;
                if (o.clock == 0 && pos > 1800) o.jumped = true;
                if (o.clock > 0) {
                    long elapsed = now - o.clock, diff = (long) pos - o.previous;
                    if (diff < -300 || diff > elapsed * 4 + 1250) {
                        o.jumped = true;
                        o.observedMs = 0;
                    } else if (elapsed > 0
                            && elapsed <= 8000
                            && diff > 0
                            && (player.isPlaying() || ended))
                        o.observedMs += Math.min(elapsed, diff * 4);
                }
                o.previous = pos;
                o.clock = now;
                o.natural =
                        ended
                                && !o.jumped
                                && duration < 30000
                                && o.observedMs >= Math.max(500, duration - 1250)
                                && pos >= duration - 1500;
                o.ready = o.observedMs >= 30000 || o.natural;
            }
        } catch (Exception accountChanged) {
        }
    }

    private boolean quarantine(JSONObject row) throws Exception {
        Observation o = observation;
        if (o == null
                || !o.owner.equals(owner)
                || o.generation != generation
                || !o.site.equals(row.optString("site"))
                || !o.id.equals(row.optString("id"))) return false;
        if (!o.episode.equals(PlaybackLineSelection.episodeKey(row.optString("episode"))))
            return false;
        synchronized (o) {
            if (o.abandoned || !o.ready) return true;
            row.put("trialMedia", o.media)
                    .put("trialSource", o.originSource)
                    .put("trialSourceRev", o.sourceRev)
                    .put("trialCursor", o.revision)
                    .put("trialEvidence", o.basis)
                    .put("trialNatural", o.natural);
            return false;
        }
    }

    private void shapeV2(JSONArray ops, JSONObject binding, JSONObject row, long observed)
            throws Exception {
        int ref = -1;
        for (int i = 0; i < ops.length(); i++) {
            JSONObject op = ops.getJSONObject(i);
            String t = op.getString("type");
            if (t.equals("media.upsert")) {
                JSONObject origin = row.optJSONObject("originProfile");
                if (origin == null) origin = new JSONObject();
                JSONObject p = new JSONObject(),
                        ids = op.getJSONObject("externalIds"),
                        proof = new JSONObject();
                String key = origin.optString("tmdbKey"),
                        typed =
                                key.startsWith("movie:")
                                        ? "movie"
                                        : key.startsWith("tv:") ? "series" : "";
                if (key.matches("(movie|tv):[1-9][0-9]{0,9}")) {
                    ids.put("tmdb", key.substring(key.indexOf(':') + 1));
                    proof.put("tmdb", new JSONObject().put("type", typed).put("method", "origin"));
                    op.put("mediaType", typed);
                }
                if (!origin.has("douban")
                        || !origin.optString("douban").equals(ids.optString("douban")))
                    ids.remove("douban");
                for (String fld : new String[] {"directors", "cast", "region"})
                    if (origin.has(fld)) p.put(fld, origin.get(fld));
                if (ids.has("douban"))
                    proof.put(
                            "douban",
                            new JSONObject()
                                    .put(
                                            "type",
                                            op.optString("mediaType").equals("movie")
                                                    ? "movie"
                                                    : "series")
                                    .put("method", "origin"));
                if (proof.length() > 0) p.put("idProvenance", proof);
                String norm =
                        java.text.Normalizer.normalize(
                                        op.optString("title"), java.text.Normalizer.Form.NFKC)
                                .trim()
                                .toLowerCase(java.util.Locale.ROOT);
                if (!norm.isEmpty()
                        && norm.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 256
                        && !norm.matches("(?s).*[\\p{Cntrl}\\\\/?#&=@|].*"))
                    p.put("normalizedTitle", norm);
                if (p.length() > 0) op.put("profile", p);
            }
            if (t.equals("source.bind")) {
                JSONObject m = find("media", op.getString("mediaId"));
                boolean existing = m != null;
                op.put("mediaRevision", existing ? m.getLong("_rev") : 0)
                        .put("scope", new JSONObject().put("kind", "whole"))
                        .put(
                                "mapping",
                                new JSONObject()
                                        .put("formatVersion", 1)
                                        .put("mode", "identity")
                                        .put("segments", new JSONArray())
                                        .put("exceptions", new JSONArray()))
                        .put("ruleVersion", 1);
                if (!existing) op.put("matchType", "verified");
                op.put(
                        "evidence",
                        row.has("trialMedia")
                                ? new JSONArray()
                                        .put(row.optString("trialEvidence", "typed_external_id"))
                                        .put("unique_episode")
                                        .put("same_timeline")
                                        .put(
                                                row.optBoolean("trialNatural")
                                                        ? "natural_completion"
                                                        : "observed_playback")
                                : new JSONArray().put(existing ? "manual" : "verified_catalog"));
                ref = i;
            }
            if (t.equals("history.update")
                    || t.equals("progress.update")
                    || t.equals("progress.restart")
                    || t.equals("progress.complete")) {
                if (binding != null) {
                    if (binding.getLong("_rev") > observed
                            && raw.getLong(
                                            setting
                                                    + "createdSource."
                                                    + binding.getString("sourceId"),
                                            -1)
                                    != binding.getLong("_rev"))
                        throw new IdentityHold("产生此事件后来源已变化，保留待办核对");
                    op.put("sourceId", binding.getString("sourceId"))
                            .put("sourceRevision", binding.getLong("_rev"));
                } else if (ref >= 0) op.put("sourceOpIndex", ref);
            }
        }
    }

    private void negotiate(JSONObject info, String flight) throws Exception {
        JSONObject cap = info.optJSONObject("libraryIdentity");
        boolean offer =
                cap != null && cap.optBoolean("enabled") && cap.optInt("mappingVersion") == 1;
        if (!offer) return;
        boolean promoted = cap.optInt("accountSchema") == 2;
        if (!promoted && hasPriorWork()) return;
        if (wireVersion == 2) return;
        wireVersion = 2;
        try {
            JSONObject st = request("me/library/state", null);
            long high = st.getLong("deviceSeq");
            refresh(true);
            check();
            if (flight != null
                    && new JSONObject(flight).getJSONObject("request").optInt("schemaVersion", 1)
                            == 1) {
                JSONObject f = new JSONObject(flight),
                        op = f.getJSONObject("request"),
                        edit = f.getJSONObject("item");
                String name = f.getString("name");
                // Never invent a v1 receipt from the watermark. Preserve the exact original for
                // explicit reconciliation.
                consume(
                        name,
                        edit,
                        high >= op.optLong("deviceSeq") ? "旧设备序号已前进，请核对已同步操作" : "网站已升级，请核对原待办");
                if (!WorkerPreferences.persist(
                        raw.edit()
                                .putString(setting + "archivedV1Flight", flight)
                                .remove(setting + "flight"))) throw new IOException();
            }
            if (!WorkerPreferences.persist(
                    raw.edit().putInt(setting + "wire", 2).putLong(setting + "seq", high)))
                throw new IOException();
            seq = high;
        } catch (Exception e) {
            wireVersion = raw.getInt(setting + "wire", 1);
            throw e;
        }
    }

    private long seq;
    private boolean readBack;

    private JSONObject prepare(String name, JSONObject edit) throws Exception {
        String kind = edit.getString("type");
        if (kind.equals("manage")) return manageBatch(name, edit);
        JSONObject row = edit.getJSONObject("row");
        String site = row.getString("site"),
                vod = row.getString("id"),
                line = LibraryWire.line(site, owner);
        if (!LibraryWire.safe(line, 128) || !LibraryWire.safe(vod, 256)) throw new IOException();
        boolean remove = edit.getBoolean("remove");
        if (wireVersion == 1
                && ("progress".equals(kind) || "history".equals(kind))
                && !"main".equals(row.optString("cloudEdition", "main")))
            throw new IdentityHold("当前同步协议无法确认该剪辑版，已保留本机记录");
        boolean cloudOnly =
                wireVersion == 2
                        && line.equals("library-only")
                        && vod.matches("[a-f0-9-]{36}")
                        && find("media", vod) != null;
        if (wireVersion == 2 && "library-only".equals(line) && !cloudOnly)
            throw new IdentityHold("该影片已不存在，请刷新");
        if (wireVersion == 2
                && remove
                && kind.equals("history")
                && !row.optString("cloudMedia").isEmpty()) {
            String selected = row.getString("cloudMedia"), ed = row.getString("cloudEdition");
            JSONObject h = find("history", selected);
            if (!selectedOwner(line, vod, selected, ed, row.optString("cloudEpisode"))
                    || !MobileHistorySelection.sameTarget(row, h, selected, ed, true)
                    || h.getLong("_rev") > edit.getLong("observed"))
                throw new IdentityHold("所选观看记录已改变");
            JSONObject op =
                    LibraryWire.op("history.remove", selected, h.getLong("_rev"))
                            .put("clearProgress", false)
                            .put("observedRevision", edit.getLong("observed"));
            return new JSONObject()
                    .put("request", envelope(cursor(), seq + 1, new JSONArray().put(op)))
                    .put("name", name)
                    .put("item", edit)
                    .put("follow", false)
                    .put("device", device);
        }
        String edition =
                wireVersion == 2
                        ? playbackEdition(db, line, vod, row.optString("cloudEdition", "main"))
                        : "main";
        if (edition.isEmpty()) throw new IdentityHold("来源版本未唯一确认，请先在来源管理选择版本");
        if (kind.equals("favorite") || kind.equals("pin")) row.put("_favorite", true);
        JSONObject binding =
                cloudOnly
                        ? null
                        : wireVersion == 2
                                ? scoped(line, vod, edition, row)
                                : find("source", line + "\n" + vod + "\nmain");
        if (wireVersion == 2 && edit.has("capturedSource")) {
            String previous = edit.getString("capturedSource");
            if (!previous.isEmpty()
                    && (binding == null
                            || !previous.equals(binding.optString("sourceId"))
                            || edit.optLong("capturedSourceRevision") != binding.optLong("_rev")))
                throw new IdentityHold("离线期间来源已解绑或修改，保留原操作待核对");
            if (previous.isEmpty()
                    && binding != null
                    && binding.optLong("_rev") > edit.getLong("observed")
                    && raw.getLong(setting + "createdSource." + binding.optString("sourceId"), -1)
                            != binding.optLong("_rev")) throw new IdentityHold("该来源已由另一设备绑定，请核对");
        }
        if (wireVersion == 2
                && binding != null
                && !row.optString("cloudMedia").isEmpty()
                && !binding.optString("mediaId").equals(row.optString("cloudMedia")))
            throw new IdentityHold("所选影片和当前来源的归属不同");
        if (wireVersion == 2
                && binding != null
                && row.has("trialMedia")
                && !binding.optString("mediaId").equals(row.optString("trialMedia")))
            throw new IdentityHold("观察期间目标已发生变化，未重写原进度");
        String match = wireVersion == 1 && binding == null && !remove ? knownSeries(row) : "";
        if (wireVersion == 2 && !remove && binding == null && row.has("trialMedia")) {
            try (Cursor r =
                    db.rawQuery(
                            "SELECT value,rev FROM entity WHERE kind='source' AND k=?",
                            new String[] {row.getString("trialSource")})) {
                if (!r.moveToFirst()
                        || r.getLong(1) != row.getLong("trialSourceRev")
                        || !plainActive(new JSONObject(r.getString(0))))
                    throw new IdentityHold("观察期间原绑定已变化，保留原进度");
            }
            if (raw.getBoolean(
                    setting
                            + "noAuto."
                            + LibraryWire.label(
                                    line
                                            + "\n"
                                            + vod
                                            + "\n"
                                            + edition
                                            + "\n"
                                            + row.getString("trialMedia")),
                    false)) throw new IdentityHold("此关联已被本机排除");
            match = row.getString("trialMedia");
        }
        String media =
                cloudOnly
                        ? vod
                        : binding != null
                                ? binding.getString("mediaId")
                                : match.isEmpty() ? LibraryWire.uuid() : match;
        String legacy = LibraryWire.episode(row),
                episode =
                        wireVersion == 2
                                ? (binding != null
                                        ? binding.getString("_target")
                                        : MobileEpisodeScope.nice(row.optString("episode"), legacy))
                                : legacy;
        if (wireVersion == 2
                && (edit.has("explicit") || edit.optBoolean("awaitingPosition"))
                && (!edition.equals(row.optString("cloudEdition", "main"))
                        || !media.equals(edit.optString("capturedMedia", media))
                        || !episode.equals(edit.optString("capturedEpisode", episode))))
            throw new IdentityHold("分季、版本或集号已变化，请重新核对进度");
        if (!row.optBoolean("_favorite")
                && wireVersion == 2
                && binding != null
                && MobileEpisodeScope.allowLegacy(binding, row.optString("episode"))
                && !legacy.equals(episode)
                && find("progress", media + "\n" + edition + "\n" + legacy) != null) {
            if (find("progress", media + "\n" + edition + "\n" + episode) != null)
                throw new IdentityHold("两个旧集键都有记录，请选择进度");
            episode = legacy;
        }
        JSONArray ops = new JSONArray();
        long observed = edit.getLong("observed");
        if (row.has("trialCursor"))
            observed = Math.min(observed, row.optLong("trialCursor", observed));
        JSONObject old =
                find(
                        kind.equals("pin") ? "favorite" : kind,
                        kind.equals("progress") ? media + "\n" + edition + "\n" + episode : media);
        long rev = old == null ? 0 : old.getLong("_rev");
        boolean follow = false;
        // A remote removal or episode switch can make a late callback look like a first frame.
        if (kind.equals("history")
                && !remove
                && edit.has("resumeRevision")
                && edit.optLong("resumeRevision") < (old == null ? cursor() : rev)) {
            consume(name, edit, null);
            return null;
        }
        if (observed > cursor()) {
            consume(name, edit, "待办版本超前，请核对账号");
            return null;
        }
        if (rev > observed && raw.getLong(setting + "own." + name, -1) != rev) {
            consume(name, edit, "另一设备有更新");
            return null;
        }
        if (remove && old == null) {
            consume(name, edit, null);
            return null;
        }
        if (kind.equals("pin")) {
            if (old == null) {
                consume(name, edit, "请先同步收藏");
                return null;
            }
            int rank = 0;
            if (old.isNull("pinnedRank")) {
                Set<Integer> used = new HashSet<>();
                try (Cursor c =
                        db.rawQuery("SELECT value FROM entity WHERE kind='favorite'", null)) {
                    while (c.moveToNext())
                        used.add(new JSONObject(c.getString(0)).optInt("pinnedRank"));
                }
                for (rank = 1; rank <= 10 && used.contains(rank); rank++) {}
                if (rank > 10) {
                    consume(name, edit, "置顶已满");
                    return null;
                }
            }
            ops.put(
                    LibraryWire.op("favorite.pin", media, rev)
                            .put("pinnedRank", rank == 0 ? JSONObject.NULL : rank));
        } else {
            if (binding == null && match.isEmpty() && !cloudOnly) {
                if (wireVersion == 2) {
                    int identified =
                            HistoryResumeMatcher.extractSeasonNumber(row.optString("title"));
                    if (identified > 0) row.put("confirmedSeason", identified);
                }
                LibraryWire.create(ops, media, line, row);
            } else if (binding == null && !cloudOnly)
                ops.put(
                        LibraryWire.op("source.bind", media, 0)
                                .put("lineId", line)
                                .put("vodId", vod)
                                .put("editionId", "main")
                                .put("matchType", "verified"));
            if (kind.equals("favorite"))
                ops.put(LibraryWire.op(remove ? "favorite.remove" : "favorite.add", media, rev));
            else if (kind.equals("history")) {
                if (remove)
                    ops.put(
                            LibraryWire.op("history.remove", media, rev)
                                    .put("clearProgress", false));
                else {
                    if (old != null
                            && episode.equals(old.optString("episodeId"))
                            && line.equals(old.optString("lineId"))
                            && !old.optBoolean("hidden")) {
                        consume(name, edit, null);
                        return null;
                    }
                    ops.put(
                            LibraryWire.op("history.update", media, rev)
                                    .put("lineId", line)
                                    .put("editionId", edition)
                                    .put("episodeId", episode));
                }
            } else {
                String session = raw.getString(setting + "play." + name, "");
                String intent = "tick";
                if (old == null) session = LibraryWire.uuid();
                else if (edit.has("explicit")) {
                    intent = edit.getString("explicit");
                    if (old.optBoolean("completed") && !"restart".equals(intent)) {
                        consume(name, edit, "已完成的剧集必须明确选择重新播放");
                        return null;
                    }
                    session = LibraryWire.uuid();
                    follow = "takeover".equals(intent);
                } else if (LibraryWire.sameFinishedPlayback(
                        old, row, session, wireVersion == 2 ? binding : null, edit)) {
                    consume(name, edit, null);
                    return null;
                } else if (old.optBoolean("completed") && !LibraryWire.complete(row)) {
                    consume(name, edit, "该集已完成，需确认重播");
                    return null;
                } else if (!session.equals(old.getString("playSessionId"))) {
                    if (!session.isEmpty()
                            && !LibraryWire.resumedByPlayer(anchorKey(name), old, edit)) {
                        consume(name, edit, "其他设备已接管");
                        return null;
                    }
                    session = LibraryWire.uuid();
                    intent = "takeover";
                    follow = true;
                } else if (edit.optBoolean("seek")
                        && row.optLong("position") != old.getLong("positionMs")) intent = "seek";
                else if (row.optLong("position") < old.getLong("positionMs")) {
                    consume(name, edit, "位置回退需确认");
                    return null;
                } else if (row.optLong("position") == old.getLong("positionMs")
                        && LibraryWire.complete(row) == old.optBoolean("completed")) {
                    consume(name, edit, null);
                    return null;
                }
                ops.put(LibraryWire.play(media, edition, episode, row, old, rev, session, intent));
                if (old != null && binding != null && edit.has("resumeRevision"))
                    appendResumeHistory(ops, edit, old, binding, observed);
            }
        }
        for (int i = 0; i < ops.length(); i++) {
            JSONObject op = ops.getJSONObject(i);
            op.put("observedRevision", Math.max(observed, op.getLong("baseRevision")));
        }
        if (wireVersion == 2) shapeV2(ops, binding, row, observed);
        return new JSONObject()
                .put("request", envelope(cursor(), seq + 1, ops))
                .put("name", name)
                .put("item", edit)
                .put("follow", follow)
                .put("device", device);
    }

    // An accepted progress change consumes the start revision. Later saves from that player
    // can no longer move the title, even when another device has since started a different one.
    private void appendResumeHistory(
            JSONArray ops, JSONObject edit, JSONObject progress, JSONObject source, long observed)
            throws Exception {
        JSONObject row = edit.getJSONObject("row");
        long start = edit.optLong("resumeRevision", -1),
                position = edit.optLong("resumePosition", -1);
        if (start > observed
                || progress.getLong("_rev") > start
                || source.getLong("_rev") > start
                || position <= 0
                || position != progress.optLong("positionMs")
                || row.optLong("position") <= position
                || edit.has("explicit")
                || edit.optBoolean("awaitingPosition")
                || edit.optBoolean("seek")
                || edit.optBoolean("local")
                || progress.optBoolean("completed")) return;
        String media = progress.getString("mediaId"),
                site = row.getString("site"),
                id = row.getString("id");
        if (raw.getString(pending + key("history", site, id), null) != null
                || raw.getString(pending + key("history", site, id + "\n" + media), null) != null)
            return;
        JSONObject h = find("history", media);
        if (h == null
                || h.optBoolean("hidden")
                || h.getLong("_rev") > start
                || !source.getString("lineId").equals(h.optString("lineId"))
                || !progress.getString("editionId").equals(h.optString("editionId"))
                || !progress.getString("episodeId").equals(h.optString("episodeId"))
                || wireVersion == 2
                        && !source.getString("sourceId").equals(h.optString("sourceId"))) return;
        // Compare only server history, never the phone clock or progress timestamps.
        try (Cursor c =
                db.rawQuery(
                        "SELECT rev,value FROM entity WHERE kind='history' AND rev>? ORDER BY rev DESC",
                        new String[] {Long.toString(h.getLong("_rev"))})) {
            while (c.moveToNext()) {
                if (c.getLong(0) > start) return;
                JSONObject other = new JSONObject(c.getString(1));
                if (other.optBoolean("hidden")
                        || other.optLong("watchedAt") <= h.optLong("watchedAt")) continue;
                ops.put(
                        LibraryWire.op("history.update", media, h.getLong("_rev"))
                                .put("lineId", h.getString("lineId"))
                                .put("editionId", h.getString("editionId"))
                                .put("episodeId", h.getString("episodeId")));
                return;
            }
        }
    }

    private JSONObject combineOpening(JSONObject front, JSONObject first, JSONArray head)
            throws Exception {
        JSONObject row = first.getJSONObject("row");
        String site = row.getString("site"), id = row.getString("id");
        String historyId =
                first.optBoolean("mapped") ? id + "\n" + first.optString("capturedMedia") : id;
        if (!front.getString("name").equals(pending + key("history", site, historyId)))
            return front;
        // The outbox stores the upstream episode, even for a mapped seasonal target.
        String pk = pending + key("progress", site, id) + "." + LibraryWire.episode(row);
        String original = raw.getString(pk, null);
        if (original == null) return front;
        JSONObject progress;
        try {
            progress = new JSONObject(original);
        } catch (JSONException invalid) {
            return front;
        }
        if (!MobileEpisodeBatch.opening(first, progress, head, LibraryWire.line(site, owner)))
            return front;
        JSONObject history = head.getJSONObject(head.length() - 1);
        String media = history.getString("mediaId"),
                edition = history.getString("editionId"),
                episode = history.getString("episodeId");
        if (history.has("sourceOpIndex")
                && !episode.equals(
                        MobileEpisodeScope.nice(
                                row.optString("episode"), LibraryWire.episode(row)))) return front;
        if (find("progress", media + "\n" + edition + "\n" + episode) != null) return front;
        // The history already resolved and checked this exact target. Never prepare a second
        // media UUID or consume a candidate edit before the combined flight is committed.
        JSONObject tick =
                LibraryWire.play(
                        media,
                        edition,
                        episode,
                        progress.getJSONObject("row"),
                        null,
                        0,
                        LibraryWire.uuid(),
                        "tick");
        if (!"progress.update".equals(tick.optString("type")) || tick.optLong("positionMs") <= 0)
            return front;
        tick.put("observedRevision", progress.getLong("observed"));
        if (history.has("sourceOpIndex"))
            tick.put("sourceOpIndex", history.getInt("sourceOpIndex"));
        else
            tick.put("sourceId", history.getString("sourceId"))
                    .put("sourceRevision", history.getLong("sourceRevision"));
        head.put(tick);
        return front.put(
                "secondaries",
                new JSONArray().put(new JSONObject().put("name", pk).put("original", original)));
    }

    // Only promotes edits that were durably present before this flight. Recovery reuses exactly
    // this payload.
    private JSONObject combineTransition(JSONObject front) throws Exception {
        if (wireVersion != 2 || front.optBoolean("follow")) return front;
        JSONObject first = front.getJSONObject("item");
        if (raw.getString(setting + "separateTransition", "").equals(first.optString("stamp"))
                || first.has("explicit")
                || first.optBoolean("seek")) return front;
        JSONArray head = front.getJSONObject("request").getJSONArray("operations");
        if (first.has("opening") && "history".equals(first.optString("type")))
            return combineOpening(front, first, head);
        if (head.length() != 1
                || !"progress.complete".equals(head.getJSONObject(0).optString("type"))
                || !head.getJSONObject(0).has("sourceId")) return front;
        JSONObject end = head.getJSONObject(0), current = first.getJSONObject("row");
        String site = current.getString("site"), id = current.getString("id");
        String hk = pending + key("history", site, id), historyJson = raw.getString(hk, null);
        if (historyJson == null) return front;
        JSONObject h = new JSONObject(historyJson), hr = h.optJSONObject("row");
        if (hr == null
                || hr.optLong("position") <= 0
                || first.optLong("at") > h.optLong("at")
                || h.optLong("at") - first.optLong("at") > 30000) return front;
        String pk = pending + key("progress", site, id) + "." + LibraryWire.episode(hr),
                progressJson = raw.getString(pk, null);
        if (pk.equals(front.getString("name")) || progressJson == null) return front;
        JSONObject ps = new JSONObject(progressJson);
        for (JSONObject v : new JSONObject[] {h, ps})
            if (v.has("conflict")
                    || v.optBoolean("local")
                    || v.optBoolean("seek")
                    || v.optBoolean("remove")
                    || v.has("explicit")
                    || !v.has("stamp")) return front;
        JSONObject hf, pf;
        try {
            hf = prepare(hk, h);
            pf = prepare(pk, ps);
        } catch (IdentityHold incompatible) {
            return front;
        }
        if (hf == null || pf == null || hf.optBoolean("follow") || pf.optBoolean("follow"))
            return front;
        JSONArray hs = hf.getJSONObject("request").getJSONArray("operations"),
                pp = pf.getJSONObject("request").getJSONArray("operations");
        if (hs.length() != 1
                || pp.length() != 1
                || !MobileEpisodeBatch.transition(end, hs.getJSONObject(0), pp.getJSONObject(0)))
            return front;
        head.put(hs.getJSONObject(0)).put(pp.getJSONObject(0));
        return front.put(
                "secondaries",
                new JSONArray()
                        .put(new JSONObject().put("name", hk).put("original", historyJson))
                        .put(new JSONObject().put("name", pk).put("original", progressJson)));
    }

    private boolean transitionStillPending(JSONObject f) throws Exception {
        JSONArray parts = f.optJSONArray("secondaries");
        if (parts == null) return true;
        for (int i = 0; i < parts.length(); i++) {
            JSONObject part = parts.getJSONObject(i);
            if (!part.getString("original").equals(raw.getString(part.getString("name"), null)))
                return false;
        }
        return true;
    }

    private void send(JSONObject f) throws Exception {
        JSONObject request = f.getJSONObject("request"), receipt, item = f.getJSONObject("item");
        String name = f.getString("name");
        if (!device.equals(f.getString("device"))) {
            JSONArray others = f.optJSONArray("secondaries");
            if (others != null)
                for (int i = 0; i < others.length(); i++) {
                    JSONObject part = others.getJSONObject(i);
                    consume(
                            part.getString("name"),
                            new JSONObject(part.getString("original")),
                            "设备身份已变化");
                }
            consume(name, item, "设备身份已变化");
            if (!WorkerPreferences.persist(raw.edit().remove(setting + "flight")))
                throw new IOException();
            return;
        }
        JSONObject response = null;
        try {
            response = request("me/library/sync", request);
            receipt = response.getJSONObject("receipt");
            verifyReceipt(request, receipt);
        } catch (Rejected failure) {
            String error = failure.body.optString("error");
            if (failure.status != 409 && failure.status != 400) throw failure;
            if ("page_expired".equals(error) || "invalid_page".equals(error)) throw failure;
            receipt = failure.body.optJSONObject("receipt");
            if (receipt != null) verifyReceipt(request, receipt);
            if (error.startsWith("sequence_") || error.equals("batch_reused")) {
                raw.edit().remove(setting + "checked").apply();
                JSONObject latest = request("me/library/state", null);
                seq = latest.getLong("deviceSeq");
                raw.edit().putLong(setting + "seq", seq).apply();
                refresh(cursor() < latest.getLong("minRevision"));
            }
            if (error.equals("snapshot_required") || error.equals("cursor_ahead")) refresh(true);
            else if (error.equals("conflict") || error.equals("identity_conflict")) refresh(false);
            if (receipt == null) {
                if (f.has("secondaries")) {
                    if (!WorkerPreferences.persist(
                            raw.edit()
                                    .putString(
                                            setting + "separateTransition", item.getString("stamp"))
                                    .remove(setting + "flight"))) throw new IOException();
                    schedule(0);
                    return;
                }
                // Only the optional history operation lost its baseline. The refresh must
                // show a changed card before retrying the original, still guarded progress.
                JSONArray sent = request.getJSONArray("operations");
                boolean retryProgress = false;
                if (failure.status == 409
                        && error.equals("conflict")
                        && failure.body.optInt("opIndex", -1) == 1
                        && item.has("resumeRevision")
                        && "progress".equals(item.optString("type"))
                        && sent.length() == 2
                        && "history.update".equals(sent.getJSONObject(1).optString("type"))) {
                    JSONObject h = find("history", sent.getJSONObject(1).getString("mediaId"));
                    retryProgress = h == null || h.getLong("_rev") > item.getLong("resumeRevision");
                }
                if (!retryProgress) consume(name, item, error);
                if (!WorkerPreferences.persist(raw.edit().remove(setting + "flight")))
                    throw new IOException();
                if (retryProgress) schedule(0);
                return;
            }
        }
        // A failed continuation page is not a rejection of the accepted write.
        if (response != null) pages(false, response);
        seq = receipt.getLong("deviceSeq");
        long revision = receipt.getLong("appliedRevision");
        SharedPreferences.Editor e =
                raw.edit().putLong(setting + "seq", seq).remove(setting + "flight");
        e.putLong(setting + "own." + name, revision);
        JSONArray partList = f.optJSONArray("secondaries");
        JSONArray ops = request.getJSONArray("operations");
        for (int i = 0; i < ops.length(); i++) {
            JSONObject op = ops.getJSONObject(i);
            if (wireVersion == 2) noteOwnCheckpoint(e, op, revision);
            if (wireVersion == 2
                    && op.optString("type").equals("source.bind")
                    && op.optLong("baseRevision") == 0) {
                JSONObject source =
                        find(
                                "source",
                                op.getString("lineId")
                                        + "\n"
                                        + op.getString("vodId")
                                        + "\n"
                                        + op.getString("editionId"));
                if (source != null && source.getLong("_rev") == revision) {
                    e.putLong(setting + "createdSource." + source.getString("sourceId"), revision);
                    Observation trial = observation;
                    if (trial != null
                            && trial.owner.equals(owner)
                            && trial.media.equals(source.optString("mediaId"))
                            && trial.id.equals(source.optString("vodId"))
                            && trial.site.equals(prefix + source.optString("lineId")))
                        observation = null;
                }
            }
            if (op.has("playSessionId")) {
                String sessionKey = MobileEpisodeBatch.sessionKey(name, partList, i, ops.length());
                e.putString(setting + "play." + sessionKey, op.getString("playSessionId"));
            }
        }
        if (partList != null) {
            synchronized (writeLock) {
                for (int j = -1; j < partList.length(); j++) {
                    JSONObject part = j < 0 ? null : partList.getJSONObject(j);
                    String n = part == null ? name : part.getString("name");
                    JSONObject previous =
                            part == null ? item : new JSONObject(part.getString("original"));
                    e.putLong(setting + "own." + n, revision);
                    String present = raw.getString(n, null);
                    if (present != null
                            && new JSONObject(present)
                                    .optString("stamp")
                                    .equals(previous.getString("stamp"))) e.remove(n);
                }
                if (!WorkerPreferences.persist(e.remove(setting + "separateTransition")))
                    throw new IOException();
            }
            return;
        }
        if ("manage".equals(item.optString("type"))) {
            String action = item.optString("action");
            JSONObject target = item.optJSONObject("row");
            if ("clear".equals(action) || "clearAll".equals(action)) {
                for (String key : raw.getAll().keySet())
                    if (key.startsWith(setting + "sample.")) e.remove(key);
            } else if (target != null && target.has("site") && target.has("id")) {
                if (ownsSample(target, "episodeClear".equals(action)))
                    e.remove(sampleKey(target.getString("site"), target.getString("id")));
            }
        }
        if ("otherEdition".equals(item.optString("action")) && !f.getBoolean("follow")) {
            JSONObject rr = item.getJSONObject("row");
            e.putString(editionOption(rr.getString("to"), rr.getString("vod")), rr.getString("ed"))
                    .putBoolean(setting + "editionAck." + rr.getString("ackKey"), true);
        }
        if ("restoreTrial".equals(item.optString("action")) && item.has("row")) {
            JSONObject existing = new JSONObject(raw.getString(setting + "lastTrial", "{}"));
            if (existing.optString("stamp").equals(item.getJSONObject("row").optString("stamp")))
                e.remove(setting + "lastTrial");
        }
        if ("confirmSource".equals(item.optString("action")) && item.has("row")) {
            JSONObject changed = item.getJSONObject("row");
            e.remove(setting + "excluded." + changed.getString("sourceId"));
            if (changed.has("exclusionKey"))
                e.remove(setting + "noAuto." + changed.getString("exclusionKey"));
        }
        if (!f.getBoolean("follow")) consume(name, item, null);
        else
            synchronized (writeLock) {
                String current = raw.getString(name, null);
                if (current != null) {
                    JSONObject waiting = new JSONObject(current);
                    if (waiting.getString("stamp").equals(item.getString("stamp"))) {
                        if (waiting.has("explicit")) waiting.put("awaitingPosition", true);
                        waiting.remove("explicit");
                        if (!WorkerPreferences.persist(
                                raw.edit()
                                        .putString(
                                                name,
                                                waiting.put("observed", revision).toString())))
                            throw new IOException();
                    }
                }
            }
        if (!WorkerPreferences.persist(e)) throw new IOException();
    }

    // Validate the flight before publishing its delta or advancing the account cursor.
    private static void verifyReceipt(JSONObject request, JSONObject receipt)
            throws IOException, JSONException {
        if (!request.getString("batchId").equals(receipt.getString("batchId"))
                || request.getLong("deviceSeq") != receipt.getLong("deviceSeq")
                || receipt.getLong("appliedRevision") < 0) throw new IOException();
    }

    private static void sortProjectedCards(
            List<JSONObject> visible, String kind, Map<String, Long> order, long now) {
        if (visible.size() < 2) return;
        // Computing a card reference allocates a UUID and encodes the site's identity.
        // Do it once per row, never in the sort comparator. Stable ties keep local order.
        Map<JSONObject, Long> timestamps = new java.util.IdentityHashMap<>(visible.size());
        for (JSONObject row : visible) {
            Long value = order.get(kind + "." + LibraryWire.label(cardKey(row)));
            timestamps.put(row, value != null ? value : row.optLong("updated", now));
        }
        Collections.sort(visible, (x, y) -> Long.compare(timestamps.get(y), timestamps.get(x)));
    }

    // Only a verified plain binding can establish that the remote episode is unrelated.
    private static JSONObject otherEpisodeHistory(
            JSONObject edit,
            String owner,
            ManagedResumeBindings index,
            ManagedResumeBindings.Blocked blocked,
            Map<String, JSONObject> history) {
        if (!edit.has("conflict")
                || edit.optBoolean("local")
                || edit.optBoolean("remove")
                || edit.has("mapped")
                || !"progress".equals(edit.optString("type"))) return null;
        JSONObject row = edit.optJSONObject("row");
        if (row == null || !"main".equals(row.optString("cloudEdition", "main"))) return null;
        String line = LibraryWire.line(row.optString("site"), owner), id = row.optString("id");
        if (line.isEmpty() || id.isEmpty()) return null;
        String media =
                index.activeMedia(
                        line + "\n" + id + "\nmain", edit.optString("capturedSource"), blocked);
        if (media.isEmpty()
                || !media.equals(edit.optString("capturedMedia", media))
                || !media.equals(row.optString("cloudMedia", media))) return null;
        JSONObject cloud = history.get(media);
        if (cloud == null
                || !line.equals(cloud.optString("lineId"))
                || !media.equals(cloud.optString("mediaId"))
                || !"main".equals(cloud.optString("editionId", "main"))) return null;
        String pending = LibraryWire.episode(row), remote = cloud.optString("episodeId");
        if (!pending.equals(edit.optString("capturedEpisode", pending))
                || pending.equals(remote)
                || !pending.matches("ep-[0-9]+")
                || !remote.matches("ep-[0-9]+")) return null;
        return cloud;
    }

    private static boolean sameHistoryEpisode(JSONObject row, JSONObject cloud) {
        String localMedia = row.optString("cloudMedia");
        return (localMedia.isEmpty() || localMedia.equals(cloud.optString("mediaId")))
                && "main".equals(row.optString("cloudEdition", "main"))
                && row.optString("cloudMapping").isEmpty()
                && LibraryWire.episode(row).equals(cloud.optString("episodeId"));
    }

    private interface ProjectionTarget {
        void accept(JSONObject value) throws Exception;
    }

    // One bind per distinct reference. Bound both the pending callbacks and their
    // JSON results to a window, well below older SQLite's 999-variable limit.
    private final class ProjectionBatch {
        private static final int LIMIT = 100;
        private final boolean sources;
        private final Map<String, List<ProjectionTarget>> targets = new LinkedHashMap<>();
        private final Map<String, JSONObject> scopes = new HashMap<>();
        private int queued;

        ProjectionBatch(boolean sources) {
            this.sources = sources;
        }

        void add(String ref, ProjectionTarget target) throws Exception {
            List<ProjectionTarget> group = targets.get(ref);
            if (group == null) {
                group = new ArrayList<>(1);
                targets.put(ref, group);
            }
            group.add(target);
            if (++queued == LIMIT) flush();
        }

        void source(String ref, JSONObject row, ProjectionTarget target) throws Exception {
            // Local sample keys are normally unique. Do not reuse a different
            // upstream episode's mapping if a legacy store repeats a source.
            if (scopes.containsKey(ref)) flush();
            scopes.put(ref, row);
            add(ref, target);
        }

        void card(JSONObject row, String media, String edition, String episode) throws Exception {
            add(
                    media + "\n" + edition + "\n" + episode,
                    p ->
                            row.put("position", p == null ? 0 : p.optLong("positionMs"))
                                    .put("duration", p == null ? 0 : p.optLong("durationMs")));
        }

        void flush() throws Exception {
            if (targets.isEmpty()) return;
            String[] refs = targets.keySet().toArray(new String[targets.size()]);
            StringBuilder sql =
                    new StringBuilder(
                            sources
                                    ? "SELECT ref,value,rev FROM entity WHERE kind='source' AND ref IN (?"
                                    : "SELECT ref,value,rev FROM entity WHERE kind='progress' AND ref IN (?");
            for (int i = 1; i < refs.length; i++) sql.append(",?");
            Map<String, List<JSONObject>> hits = new HashMap<>();
            try (Cursor c = db.rawQuery(sql.append(")").toString(), refs)) {
                while (c.moveToNext()) {
                    String ref = c.getString(0);
                    List<JSONObject> rows = hits.get(ref);
                    if (rows == null) {
                        rows = new ArrayList<>(1);
                        hits.put(ref, rows);
                    } else if (!sources || wireVersion != 2) {
                        rows.clear(); // collision, let the legacy reader pick before parsing
                        continue;
                    }
                    rows.add(new JSONObject(c.getString(1)).put("_rev", c.getLong(2)));
                }
            }
            for (String ref : refs) {
                List<JSONObject> rows = hits.get(ref);
                JSONObject value;
                if (sources && wireVersion == 2) {
                    try {
                        value = scopedSource(rows, scopes.get(ref));
                    } catch (IdentityHold invalidScope) {
                        continue;
                    } // leave this sample on disk
                } else {
                    // Legacy stores only guarantee uniqueness of (kind,k), not (kind,ref).
                    value =
                            rows == null
                                    ? null
                                    : rows.size() == 1
                                            ? rows.get(0)
                                            : find(sources ? "source" : "progress", ref);
                }
                for (ProjectionTarget target : targets.get(ref)) target.accept(value);
            }
            targets.clear();
            scopes.clear();
            queued = 0;
        }
    }

    // Keep the full mapping only when it can affect coverage or the local card.
    // A plain binding is whole-work, with no exceptions. Its label is shared by
    // the favorite, progress, history and rank preference keys for this projection.
    private static final class CardSource {
        final String line, site, id, sourceId, edition;
        final JSONObject mapped;
        private String label;

        CardSource(String prefix, JSONObject source) throws JSONException {
            line = source.getString("lineId");
            site = prefix + line;
            id = source.getString("vodId");
            sourceId = source.optString("sourceId");
            edition = source.optString("editionId", "main");
            mapped = plainActive(source) ? null : source;
        }

        boolean covers(String episode) {
            return mapped == null ? !episode.isEmpty() : MobileEpisodeScope.covers(mapped, episode);
        }

        String label() {
            if (label == null) label = LibraryWire.label(site + "\n" + id);
            return label;
        }

        String mapping() throws JSONException {
            JSONObject local =
                    new JSONObject()
                            .put("vodId", id)
                            .put("editionId", edition)
                            .put("status", mapped.optString("status", "active"));
            if (mapped.has("scope")) local.put("scope", mapped.get("scope"));
            if (mapped.has("mapping")) local.put("mapping", mapped.get("mapping"));
            return local.toString();
        }
    }

    private static final java.util.regex.Pattern EPISODE_KEY =
            java.util.regex.Pattern.compile("ep-[0-9]+");

    private void project() throws Exception {
        boolean historyChanged = false;
        boolean favoritesChanged;
        Set<String> availableSites = new HashSet<>();
        Cms.Config config = a.config;
        if (config != null && config.sites != null)
            for (Cms.Site site : config.sites)
                if (site != null
                        && site.key != null
                        && site.key.startsWith(prefix)
                        && a.available(site)) {
                    availableSites.add(site.key);
                    // A published alias is already a complete ct_ key. Only lineId needs prefix's
                    // ct_.
                    if (CloudTvManagedSites.tagged(site))
                        for (String alias : site.alternateKeys)
                            availableSites.add("ct@" + owner + "@" + alias);
                }
        check();
        Map<String, JSONObject> titles = new HashMap<>(),
                history = new HashMap<>(),
                favorites = new HashMap<>();
        Map<String, List<CardSource>> sources = new HashMap<>();
        ManagedResumeBindings index = new ManagedResumeBindings(owner, generation);
        Set<String> rangedFavorites = new HashSet<>();
        try (Cursor c =
                db.rawQuery(
                        "SELECT kind,media,value FROM entity WHERE kind IN ('media','source','favorite','history') ORDER BY rev,k",
                        null)) {
            while (c.moveToNext()) {
                String kind = c.getString(0), media = c.getString(1);
                JSONObject v = new JSONObject(c.getString(2));
                if (kind.equals("source")) {
                    if (wireVersion != 2 && !"main".equals(v.getString("editionId"))) continue;
                    if (wireVersion == 2
                            && !v.isNull("scope")
                            && !"whole".equals(v.getJSONObject("scope").optString("kind")))
                        rangedFavorites.add(media);
                    String sourceId = v.isNull("sourceId") ? "" : v.optString("sourceId");
                    if ("main".equals(v.optString("editionId", "main"))) {
                        String ref = v.getString("lineId") + "\n" + v.getString("vodId") + "\nmain";
                        index.add(ref, media, sourceId, plainActive(v));
                    }
                    // A legacy binding without an ID must still block borrowing for its ref.
                    // Never select it or fail unrelated cards when compacting the snapshot.
                    if (sourceId.isEmpty()
                            || (wireVersion == 2 && "disputed".equals(v.optString("status"))))
                        continue;
                    List<CardSource> list = sources.get(media);
                    if (list == null) {
                        list = new ArrayList<>(3);
                        sources.put(media, list);
                    }
                    list.add(new CardSource(prefix, v));
                } else if (kind.equals("media")) {
                    v.remove("profile"); // no edition catalogue is needed to render either list
                    titles.put(media, v);
                } else if (kind.equals("history")) history.put(media, v);
                else favorites.put(media, v);
            }
        }
        synchronized (writeLock) {
            check();
            Set<String> pendingProgress = new HashSet<>(), waitingMedia = new HashSet<>();
            // A single preference snapshot covers pending operations and timer samples.
            Map<String, JSONObject> otherEpisodes = new HashMap<>();
            ManagedResumeBindings.Blocked blockedSource =
                    id -> raw.getBoolean(setting + "excluded." + id, false);
            Map<String, ?> projectionState = raw.getAll();
            for (Map.Entry<String, ?> item : projectionState.entrySet()) {
                String name = item.getKey();
                if (!name.startsWith(pending + "progress.")) continue;
                JSONObject intent = new JSONObject((String) item.getValue());
                if (intent.optBoolean("mapped"))
                    waitingMedia.add(intent.getString("capturedMedia"));
                else {
                    int dot = name.lastIndexOf('.');
                    if (dot < 0) continue;
                    String ref = name.substring(0, dot);
                    JSONObject other =
                            otherEpisodeHistory(intent, owner, index, blockedSource, history);
                    if (other == null) pendingProgress.add(ref);
                    else otherEpisodes.put(ref, other);
                }
            }
            // Preserve a newer ordinary local checkpoint across read-side refresh; never enqueue it
            // here.
            // After a process restart a newer remote progress/deletion wins, not an old timer
            // sample.
            ProjectionBatch sourceBatch = new ProjectionBatch(true);
            ProjectionBatch progressBatch = new ProjectionBatch(false);
            // Retire samples only with the projection that supersedes them.
            SharedPreferences.Editor ed = raw.edit();
            for (Map.Entry<String, ?> entry : projectionState.entrySet())
                if (entry.getKey().startsWith(setting + "sample.")) {
                    JSONObject sample = new JSONObject((String) entry.getValue()),
                            row = sample.getJSONObject("row");
                    String site = row.getString("site"),
                            id = row.getString("id"),
                            ep = sample.getString("ep");
                    String ref = key("progress", site, id);
                    boolean current =
                            PROCESS.equals(sample.optString("process"))
                                    && generation == sample.optLong("gen", -1);
                    String edition = row.optString("cloudEdition", "main"),
                            line = LibraryWire.line(site, owner);
                    sourceBatch.source(
                            line + "\n" + id + "\n" + (wireVersion == 2 ? edition : "main"),
                            row,
                            src -> {
                                if (src != null
                                        && sample.has("capturedSource")
                                        && (!src.optString("sourceId")
                                                        .equals(sample.optString("capturedSource"))
                                                || src.optLong("_rev")
                                                        != sample.optLong(
                                                                "capturedSourceRevision"))) return;
                                String target = src == null ? ep : src.optString("_target", ep);
                                String media = src == null ? null : src.getString("mediaId");
                                JSONObject hist = history.get(media);
                                ProjectionTarget preserve =
                                        progress -> {
                                            long progressRev =
                                                    progress == null
                                                            ? -1
                                                            : progress.optLong("_rev");
                                            long ownAck =
                                                    raw.getLong(
                                                            setting + "own." + pending + ref + "."
                                                                    + ep,
                                                            -2);
                                            // A receipt for our own anchor may postdate the local
                                            // timer sample.
                                            boolean peerAdvanced =
                                                    progressRev > sample.optLong("observed")
                                                            && progressRev != ownAck;
                                            if (!current
                                                    && (hist == null
                                                            || progress == null
                                                            || peerAdvanced
                                                            || !target.equals(
                                                                    hist.optString("episodeId")))) {
                                                ed.remove(entry.getKey());
                                                return;
                                            }
                                            if (media != null && sample.optBoolean("mapped"))
                                                waitingMedia.add(media);
                                            else pendingProgress.add(pending + ref);
                                        };
                                if (current || media == null) preserve.accept(null);
                                else
                                    progressBatch.add(
                                            media + "\n" + edition + "\n" + target, preserve);
                            });
                }
            sourceBatch.flush();
            progressBatch.flush();
            String previousFavorites = raw.getString(Prefs.FAVORITES, "[]");
            String previousHistory = raw.getString(Prefs.WATCH_HISTORY, "[]");
            for (String kind : new String[] {"favorite", "history"}) {
                boolean fav = kind.equals("favorite");
                String field = fav ? Prefs.FAVORITES : Prefs.WATCH_HISTORY;
                JSONArray old = new JSONArray(raw.getString(field, "[]")), out = new JSONArray();
                Map<String, JSONObject> cache = new HashMap<>();
                List<JSONObject> visible = new ArrayList<>();
                Set<String> keep = new HashSet<>();
                // A separate binding can still block the cloud card. Keep one local
                // fallback for that case. A null entry means a local card is visible.
                Map<String, JSONObject> deferredHistory = new HashMap<>();
                for (int i = 0; i < old.length(); i++) {
                    JSONObject row = old.optJSONObject(i);
                    if (row == null) continue;
                    String site = row.optString("site"), id = row.optString("id");
                    if (!site.startsWith(prefix)) {
                        out.put(row);
                        continue;
                    }
                    String ref = kind + "." + LibraryWire.label(cardKey(row));
                    cache.put(ref, row);
                    JSONObject other = null;
                    if (!fav && !otherEpisodes.isEmpty()) {
                        String progress = pending + key("progress", site, id);
                        other = otherEpisodes.get(progress);
                        if (other != null && !sameHistoryEpisode(row, other)) {
                            // A previously projected E5 may advance to E6 despite a dispute on E4.
                            String local = LibraryWire.episode(row);
                            if (!EPISODE_KEY.matcher(local).matches()
                                    || !local.equals(row.optString("cloudEpisode"))
                                    || !other.optString("mediaId")
                                            .equals(row.optString("cloudMedia"))
                                    || !"main".equals(row.optString("cloudEdition", "main"))
                                    || !row.optString("cloudMapping").isEmpty()
                                    || projectionState.containsKey(progress + "." + local))
                                pendingProgress.add(progress);
                        }
                    }
                    boolean pendingRow =
                            raw.contains(pending + ref)
                                    || (!fav
                                            && (waitingMedia.contains(row.optString("cloudMedia"))
                                                    || !pendingProgress.isEmpty()
                                                            && pendingProgress.contains(
                                                                    pending
                                                                            + key(
                                                                                    "progress",
                                                                                    site,
                                                                                    id))));
                    if (pendingRow
                            || !LibraryWire.safe(id, 256)
                            || !raw.contains(setting + "seen." + ref)) {
                        keep.add(ref);
                        visible.add(row);
                        if (!fav && !otherEpisodes.isEmpty()) {
                            String media = row.optString("cloudMedia");
                            if (media.isEmpty()
                                    && "main".equals(row.optString("cloudEdition", "main"))
                                    && row.optString("cloudMapping").isEmpty())
                                media =
                                        index.activeMedia(
                                                LibraryWire.line(site, owner)
                                                        + "\n"
                                                        + id
                                                        + "\nmain",
                                                "",
                                                blockedSource);
                            if (!media.isEmpty()) deferredHistory.put(media, null);
                        }
                    } else if (fav) ed.putInt(setting + key("rank", site, id), 0);
                    else if (other != null
                            && !deferredHistory.containsKey(other.getString("mediaId")))
                        deferredHistory.put(other.getString("mediaId"), row);
                }
                Map<String, JSONObject> items = fav ? favorites : history;
                Map<String, Long> order = new HashMap<>();
                for (String media : items.keySet()) {
                    JSONObject v = items.get(media), title = titles.get(media);
                    List<CardSource> list = sources.get(media);
                    if (title == null) continue;
                    if (wireVersion == 2 && list != null) {
                        List<CardSource> usable = new ArrayList<>(list.size());
                        for (CardSource node : list) {
                            if (raw.getBoolean(setting + "excluded." + node.sourceId, false))
                                continue;
                            if (fav) {
                                if (!rangedFavorites.contains(media)) usable.add(node);
                            } else if (v.optString("editionId", "main").equals(node.edition)
                                    && node.covers(v.optString("episodeId"))) usable.add(node);
                        }
                        list = usable;
                    }
                    if (list == null || list.isEmpty()) {
                        if (wireVersion == 2) {
                            String site = prefix + "library-only",
                                    label = LibraryWire.label(site + "\n" + media);
                            String ref = kind + "." + label;
                            JSONObject row = cache.get(ref);
                            // A pending local choice owns this card, including its cached fields.
                            if (keep.contains(ref) || raw.contains(pending + ref)) continue;
                            if (row == null)
                                row =
                                        new JSONObject()
                                                .put("site", site)
                                                .put("id", media)
                                                .put(
                                                        "poster",
                                                        LibraryPoster.cached(
                                                                raw, owner, site, media));
                            row.put("title", title.getString("title"))
                                    .put("cloudEdition", v.optString("editionId", "main"))
                                    .put("cloudMedia", media);
                            if (!title.isNull("year"))
                                row.put("mediaYear", title.optString("year"));
                            else row.remove("mediaYear");
                            JSONObject ids = title.optJSONObject("externalIds");
                            if (ids != null && ids.has("douban"))
                                row.put("doubanId", ids.getString("douban"));
                            else row.remove("doubanId");
                            if (!fav) {
                                String episode = v.getString("episodeId");
                                row.put("cloudEpisode", episode)
                                        .put("episode", episode)
                                        .put("updated", v.optLong("watchedAt"));
                                progressBatch.card(
                                        row, media, v.optString("editionId", "main"), episode);
                                historyChanged |= projectHidden(ed, setting + "hidden." + label, v);
                            }
                            int rank = fav ? v.optInt("pinnedRank") : 0;
                            if (fav) ed.putInt(setting + "rank." + label, rank);
                            ed.putBoolean(setting + "seen." + ref, true);
                            visible.add(row);
                            order.put(
                                    ref,
                                    rank > 0
                                            ? Long.MAX_VALUE - rank
                                            : fav ? v.optLong("addedAt") : v.optLong("watchedAt"));
                        }
                        continue;
                    }
                    if (wireVersion != 2 && !fav && !"main".equals(v.optString("editionId")))
                        continue;
                    CardSource src = null;
                    JSONObject last = history.get(media);
                    String lastLine = last == null ? "" : last.optString("lineId");
                    boolean pendingMedia = !fav && waitingMedia.contains(media);
                    for (CardSource candidate : list) {
                        String ref =
                                !fav && wireVersion == 2 && candidate.mapped != null
                                        ? key(kind, candidate.site, candidate.id + "\n" + media)
                                        : kind + "." + candidate.label();
                        if (raw.contains(pending + ref)
                                || (!fav
                                        && !pendingProgress.isEmpty()
                                        && pendingProgress.contains(
                                                pending + "progress." + candidate.label())))
                            pendingMedia = true;
                        if (last != null && candidate.sourceId.equals(last.optString("sourceId")))
                            src = candidate;
                        else if (candidate.line.equals(lastLine)) {
                            if (src == null || !lastLine.equals(src.line)) src = candidate;
                        } else if (src == null && cache.containsKey(ref)) src = candidate;
                    }
                    // A pending action on any binding owns the local projection of this media.
                    if (pendingMedia) {
                        JSONObject fallback = deferredHistory.get(media);
                        if (fallback != null) visible.add(fallback);
                        continue;
                    }
                    if (src == null) src = list.get(0);
                    if (!availableSites.contains(src.site)) {
                        for (CardSource candidate : list)
                            if (availableSites.contains(candidate.site)) src = candidate;
                    }
                    String site = src.site, id = src.id;
                    boolean mapped = !fav && wireVersion == 2 && src.mapped != null;
                    String label =
                            mapped
                                    ? LibraryWire.label(site + "\n" + id + "\n" + media)
                                    : src.label();
                    String ref = kind + "." + label;
                    if (raw.contains(pending + ref)) continue;
                    ed.putBoolean(setting + "seen." + ref, true);
                    JSONObject row = cache.get(ref);
                    if (row == null || !media.equals(row.optString("cloudMedia", media)))
                        row = new JSONObject().put("site", site).put("id", id).put("poster", "");
                    if (row.optString("poster").isEmpty())
                        row.put("poster", LibraryPoster.cached(raw, owner, site, id));
                    row.put("title", title.getString("title"));
                    if (!title.isNull("year")) row.put("mediaYear", title.optString("year"));
                    JSONObject ids = title.optJSONObject("externalIds");
                    if (ids != null && ids.has("douban"))
                        row.put("doubanId", ids.getString("douban"));
                    if (fav) {
                        int rank = v.optInt("pinnedRank", 0);
                        ed.putInt(setting + "rank." + label, rank);
                        order.put(ref, rank > 0 ? Long.MAX_VALUE - rank : v.getLong("addedAt"));
                    } else {
                        row.put("cloudEdition", v.optString("editionId", "main"))
                                .put("cloudMedia", media);
                        if (mapped) row.put("cloudMapping", src.mapping());
                        else row.remove("cloudMapping");
                        ed.putBoolean(setting + "redirect." + ref, !lastLine.equals(src.line));
                        historyChanged |= projectHidden(ed, setting + "hidden." + label, v);
                        String ep = v.getString("episodeId");
                        row.put("cloudEpisode", ep);
                        // Without a display episode the only possible old key is a local hash.
                        if ((!row.has("episode") && !ep.startsWith("local-"))
                                || !LibraryWire.episode(row).equals(ep)) {
                            row.put(
                                            "episode",
                                            EPISODE_KEY.matcher(ep).matches()
                                                    ? "第" + ep.substring(3) + "集"
                                                    : ep.startsWith("local-") ? "" : ep)
                                    .put("index", 0)
                                    .put("line", "");
                        }
                        row.put("updated", v.getLong("watchedAt"));
                        progressBatch.card(row, media, v.optString("editionId", "main"), ep);
                        order.put(ref, v.getLong("watchedAt"));
                    }
                    if (!keep.contains(ref)) visible.add(row);
                }
                progressBatch.flush();
                // Do not carry the parsed inputs into the large JSON serialization.
                items.clear();
                if (!fav) {
                    titles.clear();
                    sources.clear();
                }
                sortProjectedCards(visible, kind, order, System.currentTimeMillis());
                for (JSONObject row : visible) out.put(row);
                ed.putString(field, out.toString());
            }
            check();
            if (!WorkerPreferences.persist(ed)) throw new IOException();
            resumeBindings = index;
            historyChanged |= !previousHistory.equals(raw.getString(Prefs.WATCH_HISTORY, "[]"));
            favoritesChanged = !previousFavorites.equals(raw.getString(Prefs.FAVORITES, "[]"));
            if (historyChanged) WatchHistory.bumpRevision();
            if (favoritesChanged) favoritesRevision++;
        }
        notifyLibraryPage(a.current, historyChanged, favoritesChanged);
    }

    // Like the history revision, this invalidates a prewarmed tab without retaining its views.
    static volatile long favoritesRevision;

    private boolean projectHidden(SharedPreferences.Editor editor, String key, JSONObject history) {
        boolean hidden = history.optBoolean("hidden");
        if (raw.getBoolean(key, false) == hidden) return false;
        editor.putBoolean(key, hidden);
        return true;
    }

    private void notifyLibraryPage(Object screen, boolean history, boolean favorites) {
        if (screen == null || (!history && !favorites)) return;
        a.ui.post(
                () -> {
                    if (!currentScreen(screen) || !enabled()) return;
                    // A mixed shelf uses the same callback for both kinds. Redraw at most once.
                    Runnable refresh = history ? a.current.historyChanged : null;
                    if (refresh == null && favorites) refresh = a.current.favoritesChanged;
                    if (refresh != null) {
                        if (a.foreground) refresh.run();
                        else a.libraryResume = () -> notifyLibraryPage(screen, history, favorites);
                    }
                });
    }

    /** Adopt old outbox safely: an ordinary timed tick is not proof of a user action. Never
     * change a flight (or its successor), conflict, explicit intent, completion or offline edit. */
    // The outbox coalesces by logical key. Alphabetical keys put every history before every
    // progress, even when the previous episode was settled first in the same debounce window.
    // Keep all other legacy priorities; move only eligible older, same-title episode boundaries.
    private static void orderPlaybackBoundaries(List<String> names, Map<String, ?> rows) {
        Collections.sort(names);
        Map<String, JSONObject> history = new HashMap<>();
        Map<String, String> anchors = new HashMap<>();
        Map<String, JSONObject> eligible = new HashMap<>();
        for (String name : names) {
            Object value = rows.get(name);
            if (!(value instanceof String)) continue;
            try {
                JSONObject item = new JSONObject((String) value), row = item.optJSONObject("row");
                if (row == null
                        || item.optBoolean("remove")
                        || item.optBoolean("local")
                        || item.has("conflict")
                        || item.optLong("at") <= 0) continue;
                String group = row.getString("site") + "\n" + row.getString("id");
                if ("history".equals(item.optString("type"))) {
                    history.put(group, item);
                    anchors.put(group, name);
                } else if ("progress".equals(item.optString("type"))) eligible.put(name, item);
            } catch (JSONException ignored) {
                /* The writer handles malformed or superseded outbox data. */
            }
        }
        if (history.isEmpty() || eligible.isEmpty()) return;
        Map<String, List<String>> prior = new HashMap<>();
        Set<String> moved = new HashSet<>();
        for (String name : names) {
            JSONObject item = eligible.get(name);
            if (item == null) continue;
            JSONObject row = item.optJSONObject("row");
            String group = row.optString("site") + "\n" + row.optString("id");
            JSONObject anchor = history.get(group);
            if (anchor == null
                    || item.optLong("at") > anchor.optLong("at")
                    || LibraryWire.episode(row)
                            .equals(LibraryWire.episode(anchor.optJSONObject("row")))) continue;
            String anchorName = anchors.get(group);
            List<String> list = prior.get(anchorName);
            if (list == null) {
                list = new ArrayList<>();
                prior.put(anchorName, list);
            }
            list.add(name);
            moved.add(name);
        }
        if (moved.isEmpty()) return;
        List<String> ordered = new ArrayList<>(names.size());
        for (String key : names) {
            List<String> before = prior.get(key);
            if (before != null) {
                Collections.sort(
                        before,
                        (x, y) ->
                                Long.compare(
                                        eligible.get(x).optLong("at"),
                                        eligible.get(y).optLong("at")));
                ordered.addAll(before);
            }
            if (!moved.contains(key)) ordered.add(key);
        }
        names.clear();
        names.addAll(ordered);
    }

    private void retireLegacyTicks() throws Exception {
        synchronized (writeLock) {
            check();
            if (raw.getBoolean(setting + "eventsOnly", false)) return;
            String flight = raw.getString(setting + "flight", "");
            String flightName = flight.isEmpty() ? "" : new JSONObject(flight).getString("name");
            SharedPreferences.Editor ed = raw.edit();
            for (Map.Entry<String, ?> entry : raw.getAll().entrySet()) {
                String k = entry.getKey();
                if (!k.startsWith(pending + "progress.") || k.equals(flightName)) continue;
                JSONObject item = new JSONObject((String) entry.getValue());
                if (item.has("boundaryVersion")
                        || item.has("conflict")
                        || item.has("explicit")
                        || item.optBoolean("seek")
                        || item.optBoolean("local")
                        || item.optBoolean("remove")) continue;
                JSONObject row = item.getJSONObject("row");
                String site = row.getString("site"), id = row.getString("id");
                if (LibraryWire.complete(row) || raw.contains(pending + key("history", site, id)))
                    continue;
                String target = sampleKey(site, id);
                if (!raw.contains(target))
                    ed.putString(
                            target,
                            new JSONObject()
                                    .put("ep", LibraryWire.episode(row))
                                    .put("row", row)
                                    .put("observed", item.optLong("observed"))
                                    .toString());
                ed.remove(k);
            }
            if (!WorkerPreferences.persist(ed.putBoolean(setting + "eventsOnly", true)))
                throw new IOException();
        }
    }

    private void run() {
        run(false);
    }

    private void run(boolean needRead) {
        if (!enabled()) return;
        readBack = false;
        try {
            check();
            // An earlier alarm may already be queued when another request receives 429.
            if (Math.max(
                            raw.getLong(setting + "retry", 0),
                            raw.getLong(setting + "capabilityRetry", 0))
                    > System.currentTimeMillis()) {
                schedule(0, needRead);
                return;
            }
            retireLegacyTicks();
            open();
            wireVersion = raw.getInt(setting + "wire", 1);
            long now = System.currentTimeMillis();
            boolean verify =
                    now - raw.getLong(setting + "checked", 0) > 300000
                            || !device.equals(raw.getString(setting + "device", ""));
            seq = raw.getLong(setting + "seq", 0);
            String flight = raw.getString(setting + "flight", null);
            if (verify) {
                JSONObject info = request("me/capabilities", null);
                negotiate(info, flight);
                flight = raw.getString(setting + "flight", null);
                JSONObject cap = info.optJSONObject("librarySync");
                if (wireVersion != 2
                        && (cap == null
                                || !cap.optBoolean("enabled")
                                || cap.optInt("schemaVersion") != 1)) {
                    raw.edit()
                            .putString(setting + "status", "网站未开启，已保留本机记录")
                            .putLong(setting + "capabilityRetry", now + 300000)
                            .apply();
                    return;
                }
                JSONObject state = request("me/library/state", null);
                seq = state.getLong("deviceSeq");
                readBack = cursor() == state.getLong("revision");
                if (flight == null
                        && (!raw.contains(setting + "cursor")
                                || cursor() < state.getLong("minRevision")
                                || cursor() > state.getLong("revision"))) refresh(true);
                else if (flight == null && cursor() != state.getLong("revision")) refresh(false);
                raw.edit()
                        .putInt(
                                setting + "interval",
                                cap == null ? 90 : cap.optInt("progressIntervalSeconds", 90))
                        .putLong(setting + "checked", now)
                        .putString(setting + "device", device)
                        .putLong(setting + "seq", seq)
                        .apply();
            }
            if (flight != null) send(new JSONObject(flight));
            else if (!verify && (!hasWork() || raw.getLong(setting + "hint", 0) > cursor()))
                refresh(false);
            List<String> names = new ArrayList<>();
            Map<String, ?> pendingSnapshot = raw.getAll();
            for (String k : pendingSnapshot.keySet()) if (k.startsWith(pending)) names.add(k);
            orderPlaybackBoundaries(names, pendingSnapshot);
            int count = 0;
            for (String k : names) {
                if (count >= 12) {
                    schedule(8000);
                    break;
                }
                String data = raw.getString(k, null);
                if (data == null) continue;
                JSONObject item = new JSONObject(data);
                if (item.optBoolean("local") || item.has("conflict")) continue;
                check();
                JSONObject f;
                try {
                    f = prepare(k, item);
                } catch (IdentityHold hold) {
                    consume(k, item, hold.getMessage());
                    continue;
                } catch (JSONException invalid) {
                    consume(k, item, "记录字段不兼容");
                    continue;
                }
                if (f == null) continue;
                if (!enabled()) return;
                f = combineTransition(f);
                synchronized (writeLock) {
                    if (!data.equals(raw.getString(k, null)) || !transitionStillPending(f))
                        continue;
                    if (!WorkerPreferences.persist(
                            raw.edit().putString(setting + "flight", f.toString())))
                        throw new IOException();
                }
                send(f);
                count++;
                if (f.has("secondaries")
                        && item.getString("stamp")
                                .equals(raw.getString(setting + "separateTransition", "")))
                    break; // retry the closed episode first, never silently discard either later
                // event
                if (f.getBoolean("follow")) schedule(500);
            }
            // prepare() may consume an unchanged position without contacting the server.
            if (needRead && !readBack) refresh(false);
            project();
            if (!readBack) return;
            int conflicts = 0;
            for (Map.Entry<String, ?> e : raw.getAll().entrySet())
                if (e.getKey().startsWith(pending)
                        && new JSONObject((String) e.getValue()).has("conflict")) conflicts++;
            raw.edit()
                    .putLong(setting + "last", now)
                    .remove(setting + "retry")
                    .remove(setting + "capabilityRetry")
                    .remove(setting + "failures")
                    .putString(setting + "status", conflicts > 0 ? conflicts + " 项冲突待处理" : "最近同步成功")
                    .apply();
        } catch (Exception err) {
            try {
                check();
                if (!enabled()) return;
                raw.edit().remove(setting + "hint").apply();
                if (err instanceof Rejected
                        && "snapshot_required".equals(((Rejected) err).body.optString("error")))
                    raw.edit().remove(setting + "checked").apply();
                int failures = Math.min(6, raw.getInt(setting + "failures", 0) + 1);
                raw.edit()
                        .putString(setting + "status", "未同步，已保留本地数据")
                        .putInt(setting + "failures", failures)
                        .apply();
                if (failures < 6)
                    schedule((5000L << failures) + new Random().nextInt(1500), needRead);
            } catch (Exception ignored) {
            }
        } finally {
            if (db != null) db.close();
        }
    }
}
