package com.cloud.movie;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import org.json.JSONObject;

/** One login and one device response. No credentials, plug-in grants or rotated tokens on disk. */
final class MobileWebsiteDrives {
    final long revision;
    final String etag;
    private boolean revoked;
    private final Map<String, String> credentials = new HashMap<>();
    private final Map<String, String> runtime = new HashMap<>();
    private final Map<String, String> grants = new HashMap<>();
    private final Map<String, Runnable> revokeAccess = new HashMap<>();

    private MobileWebsiteDrives(long revision, String etag) {
        this.revision = revision;
        this.etag = etag == null ? "" : etag;
    }

    static MobileWebsiteDrives empty() {
        return new MobileWebsiteDrives(-1, "");
    }

    static MobileWebsiteDrives read(String body, String etag) throws IOException {
        try {
            JSONObject data = new JSONObject(body);
            Object revision = data.get("revision");
            if (!Integer.valueOf(1).equals(data.opt("schemaVersion"))
                    || !(revision instanceof Integer || revision instanceof Long)
                    || data.getLong("revision") < 0) throw new IllegalArgumentException();
            MobileWebsiteDrives next = new MobileWebsiteDrives(data.getLong("revision"), etag);
            JSONObject drives = data.getJSONObject("drives");
            for (Iterator<String> it = drives.keys(); it.hasNext(); ) {
                String key = it.next();
                if (!Arrays.asList(
                                        "quark", "uc", "baidu", "ali", "115", "189", "139", "123",
                                        "thunder", "pikpak", "uc_tv")
                                .contains(key)
                        || !(drives.get(key) instanceof String))
                    throw new IllegalArgumentException();
                String value = drives.getString(key).trim();
                if (value.isEmpty()
                        || value.length() > 65536
                        || value.matches("(?s).*\\p{Cntrl}.*"))
                    throw new IllegalArgumentException();
                next.credentials.put(key, value);
            }
            return next;
        } catch (Exception malformed) {
            // Never expose a JSON parsing exception containing part of a secret.
            throw new IOException("网站网盘配置格式无效");
        }
    }

    synchronized boolean sameAs(MobileWebsiteDrives other) {
        return !revoked
                && revision == other.revision
                && etag.equals(other.etag)
                && credentials.equals(other.credentials);
    }

    synchronized boolean active() {
        return !revoked;
    }

    synchronized int count() {
        return credentials.size();
    }

    synchronized boolean has(String drive) {
        return credentials.containsKey(drive);
    }

    synchronized String value(String drive) {
        return credentials.get(drive);
    }

    synchronized String cached(String key, String fallback) {
        return revoked ? null : runtime.containsKey(key) ? runtime.get(key) : fallback;
    }

    synchronized void cache(String key, String value) {
        if (!revoked) runtime.put(key, value);
    }

    // A separate random scope per site AND drive prevents reusing an older loopback grant
    // after changing account, revoking access, or replacing a profile.
    synchronized String grant(String scope, String drive) {
        if (!has(drive) || "uc_tv".equals(drive) || !scope.matches("[0-9a-f]{64}")) return "";
        String id = scope + "/" + drive;
        if (!grants.containsKey(id)) grants.put(id, UUID.randomUUID().toString());
        return grants.get(id);
    }

    synchronized String granted(String scope, String drive) {
        return grants.get(scope + "/" + drive);
    }

    synchronized void onRevoke(String scope, String drive, String ticket, Runnable action) {
        if (!ticket.equals(granted(scope, drive))) action.run();
        else revokeAccess.put(ticket, action);
    }

    synchronized void revoke(String scope, String drive) {
        Runnable action = revokeAccess.remove(grants.remove(scope + "/" + drive));
        if (action != null) action.run();
    }

    synchronized String grantSignature(String scope) {
        StringBuilder result = new StringBuilder();
        for (String key : new java.util.TreeSet<>(grants.keySet()))
            if (key.startsWith(scope + "/")) result.append(grants.get(key));
        return result.toString();
    }

    synchronized void clear() {
        revoked = true;
        credentials.clear();
        grants.clear();
        for (Runnable revoke : revokeAccess.values()) revoke.run();
        revokeAccess.clear();
        runtime.clear();
    }
}
