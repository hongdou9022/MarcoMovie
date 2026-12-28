package com.cloud.movie.tv;

import android.content.SharedPreferences;
import com.cloud.movie.tv.MarcoRemoteServer.PairedClient;
import java.util.List;

/** Local presentation only. No name or note participates in remote authorization. */
final class TvPairNotes {
    private static final String PREFIX = "pair_note.";
    private static final Object writeLock = new Object();
    static final int LIMIT = 24;

    private final MainActivity activity;
    private final SharedPreferences prefs;
    private final MarcoRemoteServer.CredentialStore store;
    private final CloudTvTvStation station;
    private final long generation;
    private final String scope;

    TvPairNotes(MainActivity a, SharedPreferences prefs, MarcoRemoteServer.CredentialStore store) {
        activity = a;
        this.prefs = prefs;
        this.store = store;
        station = CloudTvTvStation.of(a);
        generation = station.generation();
        String owner;
        try {
            owner = station.accountScope();
        } catch (Exception signedOut) {
            owner = "";
        }
        scope = owner;
    }

    boolean current() {
        return generation == station.generation() && !activity.privateMode;
    }

    boolean canEdit() {
        return current() && !scope.isEmpty();
    }

    boolean owns(String accountScope) {
        return canEdit() && scope.equals(accountScope);
    }

    PairedClient find(String id) {
        for (PairedClient c : store.loadPairedClients()) {
            if (c.clientId.equals(id)) return c;
        }
        return null;
    }

    boolean paired(PairedClient client) {
        PairedClient now = find(client.clientId);
        return now != null && client.localPairId.equals(now.localPairId);
    }

    // Keep one line and prevent pasted formatting controls from reordering the identifier.
    static String clean(String value, int max) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < value.length() && out.length() < max; ) {
            int cp = value.codePointAt(i);
            i += Character.charCount(cp);
            int type = Character.getType(cp);
            if (type == Character.FORMAT || type == Character.SURROGATE) continue;
            if (Character.isISOControl(cp) || Character.isSpaceChar(cp)) cp = ' ';
            if (out.length() + Character.charCount(cp) > max) break;
            out.appendCodePoint(cp);
        }
        return out.toString().trim();
    }

    static String tail(String id) {
        return id.substring(id.length() - 6);
    }

    String identifier(PairedClient client) {
        String suffix = tail(client.clientId);
        for (PairedClient other : store.loadPairedClients()) {
            if (!other.clientId.equals(client.clientId) && other.clientId.endsWith(suffix)) {
                return suffix + " · " + MarcoRemoteCodec.sha256Hex(client.clientId).substring(0, 6);
            }
        }
        return suffix;
    }

    String label(PairedClient c) {
        String note = read(c);
        String name = clean(c.clientName, 64);
        if (name.isEmpty()) name = "手机";
        return identifier(c) + " · " + (note.isEmpty() ? name : note + "（" + name + "）");
    }

    private String key(PairedClient client) {
        return PREFIX + client.localPairId + "." + scope;
    }

    String read(PairedClient client) {
        return canEdit() ? clean(prefs.getString(key(client), ""), LIMIT) : "";
    }

    // Serialize only note writes. Revocation and UI reads never wait for a disk commit.
    boolean save(PairedClient client, String input) {
        WorkerPreferences.requireWorker();
        synchronized (writeLock) {
            if (!canEdit() || !paired(client)) return false;
            String key = key(client);
            String old = prefs.getString(key, null);
            String note = clean(input, LIMIT);
            SharedPreferences.Editor edit = prefs.edit();
            if (note.isEmpty()) edit.remove(key);
            else edit.putString(key, note);
            boolean saved;
            try {
                saved = WorkerPreferences.persist(edit);
            } catch (RuntimeException failed) {
                saved = false;
            }
            if (saved && current() && paired(client)) return true;

            // A failed commit can still publish its in-memory value. Never restore a
            // retired grant, even when a revoke arrived in the middle of the write.
            SharedPreferences.Editor rollback = prefs.edit();
            if (old == null || !paired(client)) rollback.remove(key);
            else rollback.putString(key, old);
            rollback.apply();
            return false;
        }
    }

    /** Prune all owners of a retired grant in the same edit as the pairing change. */
    static void removeObsolete(
            SharedPreferences prefs, SharedPreferences.Editor edit, List<PairedClient> clients) {
        for (String key : prefs.getAll().keySet()) {
            if (!key.startsWith(PREFIX)) continue;
            boolean keep = false;
            for (PairedClient c : clients) {
                if (key.startsWith(PREFIX + c.localPairId + ".")) {
                    keep = true;
                    break;
                }
            }
            if (!keep) edit.remove(key);
        }
    }
}
