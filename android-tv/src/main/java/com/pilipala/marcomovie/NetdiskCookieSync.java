package com.pilipala.marcomovie;

import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.os.Environment;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Cross-source netdisk credential vault & synchronizer for Android TV.
 *
 * <p>Only after the user confirms sharing, harvests cookies/refresh tokens from spider storage
 * (loose {@code TV/} text files, unified JSON files such as {@code tokenm.json}/{@code
 * pan_config.json}/{@code wex.json}/{@code config.json}, and spider-owned {@code
 * SharedPreferences}), persists them into a global vault ({@code marco_netdisk_vault}), and mirrors
 * them across every added source, spider storage flavor, QuickJS per-site storage, and in-memory
 * {@link Cms.Site#ext} JSON payloads so users can deliberately share one login across sources.
 * Startup and source initialization must not call this synchronizer: two sources may intentionally
 * use different accounts.
 */
final class NetdiskCookieSync {
    static final String VAULT_PREF_NAME = "marco_netdisk_vault";
    private static final String WEX_PREFS = "NewWexFnw_preferences";
    static final String[] EXTRA_WEX_PREFS = {"AiWex_preferences", "AiWex", "WexFnw_preferences"};
    private static final String KEY_CRED_PREFIX = "cred_";
    private static final String KEY_TS_PREFIX = "ts_";
    private static final String KEY_QUARK_ST_VAL = "quark_st_val";
    private static final String KEY_QUARK_ST_COOKIE_SHA = "quark_st_cookie_sha";
    private static final String KEY_QUARK_ST_SOURCE = "quark_st_source";
    private static final String KEY_QUARK_ST_REJ_CSHA = "quark_st_rej_csha";
    private static final String KEY_QUARK_ST_REJ_DIGESTS = "quark_st_rej_digests";

    static final String[] SUPPORTED_DRIVES = {
        "quark", "uc", "uc_tv", "ali", "baidu", "115", "pikpak", "thunder", "189", "139", "123",
        "bili"
    };

    private static final String[] UNIFIED_JSON_NAMES = {
        "tokenm.json",
        "pan_config.json",
        "peizhi.json",
        "cloud-drive.json",
        "Cloud-drive.txt",
        "wexfnwconfig.json",
        "config_center.json",
        "config.json",
        "token.json",
        "aliyun.json",
        "cookie.json",
        "cookies.json",
        "drive.json",
        "wex.json",
        "wex_config.json",
        "local_config.json"
    };

    // File mirroring and purging run only on workers. Never take this lock for a UI save.
    private static final Object SYNC_LOCK = new Object();
    // Serializes short read/modify/apply vault transactions, without filesystem or engine calls.
    private static final Object VAULT_LOCK = new Object();
    private static final String KEY_MIRROR_PREFIX = "mirror_hash_";
    private static final java.util.Set<String> OBSERVED_PLUGIN_PREFS =
            java.util.Collections.newSetFromMap(
                    new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
    private static final java.util.concurrent.ConcurrentHashMap<String, java.util.Set<String>>
            OBSERVED_PLUGIN_PREF_KEYS = new java.util.concurrent.ConcurrentHashMap<>();

    static boolean recordObservedPluginPref(String name) {
        if (name == null || name.isEmpty() || isExcludedAppPrefName(name)) return false;
        return OBSERVED_PLUGIN_PREFS.add(name);
    }

    static boolean recordObservedPluginPrefKey(String prefName, String key) {
        if (prefName == null
                || prefName.isEmpty()
                || key == null
                || key.isEmpty()
                || isExcludedAppPrefName(prefName)) {
            return false;
        }
        OBSERVED_PLUGIN_PREFS.add(prefName);
        java.util.Set<String> keys = OBSERVED_PLUGIN_PREF_KEYS.get(prefName);
        if (keys == null) {
            java.util.Set<String> created =
                    java.util.Collections.newSetFromMap(
                            new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
            java.util.Set<String> prev = OBSERVED_PLUGIN_PREF_KEYS.putIfAbsent(prefName, created);
            keys = prev != null ? prev : created;
        }
        if (keys.size() >= 128) return false;
        return keys.add(key);
    }

    static java.util.Set<String> observedPluginPrefNames() {
        return new java.util.LinkedHashSet<>(OBSERVED_PLUGIN_PREFS);
    }

    static java.util.Set<String> observedPluginPrefKeys(String prefName) {
        if (prefName == null || prefName.isEmpty()) return java.util.Collections.emptySet();
        java.util.Set<String> keys = OBSERVED_PLUGIN_PREF_KEYS.get(prefName);
        return keys == null
                ? java.util.Collections.emptySet()
                : new java.util.LinkedHashSet<>(keys);
    }

    private static final class SyncSummary {
        final int driveCount;
        final boolean accountChanged;

        SyncSummary(int driveCount) {
            this(driveCount, false);
        }

        SyncSummary(int driveCount, boolean accountChanged) {
            this.driveCount = driveCount;
            this.accountChanged = accountChanged;
        }
    }

    private NetdiskCookieSync() {}

    private static boolean isCookieHeaderDrive(String driveKey) {
        if (driveKey == null) return false;
        switch (driveKey.trim().toLowerCase(Locale.ROOT)) {
            case "quark":
            case "uc":
            case "baidu":
            case "bili":
                return true;
            default:
                return false;
        }
    }

    private static boolean hasValidHeaderChars(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c != '\t' && (c < 0x20 || c > 0x7e)) return false;
        }
        return true;
    }

    private static boolean isJwtToken(String value) {
        if (value == null || !value.startsWith("eyJ") || value.length() < 64) return false;
        int firstDot = value.indexOf('.');
        int secondDot = firstDot > 0 ? value.indexOf('.', firstDot + 1) : -1;
        if (firstDot < 10 || secondDot <= firstDot + 10 || secondDot >= value.length() - 10) {
            return false;
        }
        if (value.indexOf('.', secondDot + 1) >= 0) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!((c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '-'
                    || c == '_'
                    || c == '.')) {
                return false;
            }
        }
        return true;
    }

    static boolean isValidCredentialForDrive(String driveKey, String raw) {
        if (raw == null) return false;
        String s = raw.trim();
        if (s.length() < 8) return false;
        if (!hasValidHeaderChars(s)) return false;
        String lower = s.toLowerCase(Locale.ROOT);
        if ("null".equals(lower)
                || "undefined".equals(lower)
                || "{}".equals(s)
                || "[]".equals(s)
                || "none".equals(lower)
                || "<none>".equals(lower)) {
            return false;
        }
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return false;
        }
        if (lower.contains("<html")
                || lower.contains("<!doctype")
                || lower.contains("404 not found")
                || lower.contains("502 bad gateway")
                || lower.contains("nginx/")
                || lower.startsWith("basic <html")) {
            return false;
        }
        if (s.startsWith("./") || s.startsWith("/")) {
            return false;
        }
        if (s.contains("未登录") || s.contains("未绑定") || s.contains("请扫码")) {
            return false;
        }
        if ("uc_tv".equalsIgnoreCase(driveKey)) {
            if (s.startsWith("{") && s.endsWith("}")) {
                return !normalizeUcTvJson(s).isEmpty();
            }
            if (s.length() < 10 || s.length() > 4096) return false;
            if (lower.contains("__pus=") || lower.contains("__puus=")) return false;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (Character.isWhitespace(c) || c == ';') return false;
            }
            return true;
        }
        if ("ali".equalsIgnoreCase(driveKey)) {
            if (s.length() < 16 || s.length() > 1024) return false;
            if (s.startsWith("{") || s.startsWith("[")) return false;
            for (int i = 0; i < s.length(); i++) {
                if (Character.isWhitespace(s.charAt(i))) return false;
            }
            if (s.length() <= 160) return true;
            // Aliyun OpenAPI v2 refresh tokens are 3-segment JWTs (~350-512 chars, eyJ...).
            return isJwtToken(s);
        }
        if (isCookieHeaderDrive(driveKey)) {
            // Plain HTTP Cookie header values (e.g. __puus=..., BDUSS=...) always contain '='.
            // Spider-private encrypted/encoded blobs (such as spUtils.uc_ck) omit '=' and must
            // never be harvested as plain cookies or mirrored across other spiders.
            if (s.startsWith("{") || s.startsWith("[")) return false;
            int eq = s.indexOf('=');
            if (eq <= 0 || eq >= s.length() - 1) return false;
        }
        return s.length() >= 10;
    }

    private static String normalizeUcTvJson(String raw) {
        try {
            JSONObject root = new JSONObject(raw);
            List<JSONObject> dicts = new ArrayList<>();
            dicts.add(root);
            Object tvTok = root.opt("tv_token");
            if (tvTok instanceof JSONObject) {
                dicts.add((JSONObject) tvTok);
            } else if (tvTok instanceof String && ((String) tvTok).trim().startsWith("{")) {
                try {
                    dicts.add(new JSONObject(((String) tvTok).trim()));
                } catch (Throwable ignored) {
                }
            }
            JSONObject dataObj = root.optJSONObject("data");
            if (dataObj != null) dicts.add(dataObj);

            String access =
                    firstUcTvTokenField(
                            dicts,
                            "access_token",
                            "accessToken",
                            "tv_access_token",
                            "tvAccessToken");
            String refresh =
                    firstUcTvTokenField(
                            dicts,
                            "refresh_token",
                            "refreshToken",
                            "tv_refresh_token",
                            "tvRefreshToken",
                            "uc_refresh_token",
                            "uc_token",
                            "token");
            String deviceId =
                    firstUcTvTokenField(
                            dicts,
                            "device_id",
                            "deviceId",
                            "tv_device_id",
                            "tvDeviceId",
                            "Wex_ucpan_device_id");
            long expiresAtMs = 0L;
            for (JSONObject d : dicts) {
                for (String k :
                        new String[] {"expires_at_ms", "expiresAtMs", "expires_at", "expiresAt"}) {
                    long v = d.optLong(k, 0L);
                    if (v > 0L) {
                        expiresAtMs = v;
                        break;
                    }
                }
                if (expiresAtMs > 0L) break;
            }
            if (access.isEmpty() && refresh.isEmpty()) return "";
            JSONObject clean = new JSONObject();
            if (!access.isEmpty()) clean.put("access_token", access);
            if (!refresh.isEmpty()) clean.put("refresh_token", refresh);
            if (!deviceId.isEmpty()) clean.put("device_id", deviceId);
            if (expiresAtMs > 0L) clean.put("expires_at_ms", expiresAtMs);
            return clean.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String firstUcTvTokenField(List<JSONObject> dicts, String... keys) {
        for (JSONObject d : dicts) {
            for (String k : keys) {
                if (!d.has(k) || d.isNull(k)) continue;
                Object val = d.opt(k);
                if (!(val instanceof String)) continue;
                String s = ((String) val).trim();
                if (s.length() < 8 || s.startsWith("{") || s.startsWith("[")) continue;
                if (!hasValidHeaderChars(s)) continue;
                String ls = s.toLowerCase(Locale.ROOT);
                if (ls.startsWith("http://")
                        || ls.startsWith("https://")
                        || ls.startsWith("./")
                        || ls.startsWith("/")
                        || ls.contains("__pus=")
                        || ls.contains("__puus=")
                        || "null".equals(ls)
                        || "undefined".equals(ls)) {
                    continue;
                }
                return s;
            }
        }
        return "";
    }

    private static String extractUcTvField(String cred, String fieldName) {
        if (cred == null) return "";
        String s = cred.trim();
        if (s.startsWith("{") && s.endsWith("}")) {
            try {
                JSONObject obj = new JSONObject(s);
                return obj.optString(fieldName, "").trim();
            } catch (Throwable ignored) {
                return "";
            }
        }
        return "refresh_token".equals(fieldName) ? s : "";
    }

    static String normalizeCredentialValue(String driveKey, String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if ("uc_tv".equalsIgnoreCase(driveKey) && s.startsWith("{") && s.endsWith("}")) {
            String normalized = normalizeUcTvJson(s);
            return normalized.isEmpty() ? "" : normalized;
        }
        if ("ali".equalsIgnoreCase(driveKey) && s.startsWith("{") && s.endsWith("}")) {
            try {
                JSONObject obj = new JSONObject(s);
                for (String k :
                        new String[] {
                            "refresh_token", "ali_token", "aliToken", "token", "refreshToken"
                        }) {
                    String inner = obj.optString(k, "").trim();
                    if (isValidCredentialForDrive("ali", inner)) {
                        return inner;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if ("189".equalsIgnoreCase(driveKey) || "123".equalsIgnoreCase(driveKey)) {
            if (!s.startsWith("{")
                    && !s.startsWith("[")
                    && !s.toLowerCase(Locale.ROOT).startsWith("http://")
                    && !s.toLowerCase(Locale.ROOT).startsWith("https://")
                    && hasValidHeaderChars(s)) {
                int bar = s.indexOf('|');
                if (bar > 0 && bar < s.length() - 1) {
                    String u = s.substring(0, bar).trim();
                    String p = s.substring(bar + 1).trim();
                    if (!u.isEmpty()
                            && !p.isEmpty()
                            && !u.contains("=")
                            && !u.contains(";")
                            && !s.contains("; ")) {
                        try {
                            return new JSONObject()
                                    .put("username", u)
                                    .put("password", p)
                                    .toString();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        }
        return isValidCredentialForDrive(driveKey, s) ? s : "";
    }

    /**
     * Read only the provider selected in the active QR flow. A rewritten file with unchanged login
     * data is not evidence of a new login. Keep fingerprints for the baseline, never log them.
     */
    static Map<String, String> qrLoginRecords(Context ctx, String drive, boolean verifiedPanStore) {
        Map<String, String> records = new LinkedHashMap<>();
        if (ctx == null
                || drive == null
                || !java.util.Arrays.asList(SUPPORTED_DRIVES).contains(drive)) {
            return records;
        }
        // General TV/PG caches may be updated by any source during this QR session.
        // They are eligible only for the separately confirmed cross-source sync.
        // The Pan QR helper stores these providers as user.cookie or user.cookies, while its
        // playback init consumes a flat cookie header via the source's approved file URL.
        if (verifiedPanStore) addQrLogin(records, drive, panQrCookie(drive));
        return records;
    }

    static String panQrCookie(String drive) {
        if (!("quark".equals(drive) || "uc".equals(drive) || "baidu".equals(drive))) return "";
        try {
            File file =
                    new File(
                            new File(Environment.getExternalStorageDirectory(), "DuoDuo"),
                            "." + drive);
            if (!file.isFile() || file.length() > 64 * 1024) return "";
            JSONObject user = new JSONObject(readTextFile(file, 64 * 1024)).getJSONObject("user");
            String cookie = user.optString("cookie", "");
            if ("baidu".equals(drive) && !acceptsPanLogin(drive, cookie)) {
                JSONObject fields = user.optJSONObject("cookies");
                if (fields == null) return "";
                java.util.List<String> names = new ArrayList<>();
                for (Iterator<String> it = fields.keys(); it.hasNext(); ) names.add(it.next());
                java.util.Collections.sort(names);
                StringBuilder header = new StringBuilder();
                for (String key : names) {
                    Object value = fields.opt(key);
                    if (!(value instanceof String)
                            || ((String) value).isEmpty()
                            || !key.matches("[A-Za-z0-9_-]+")
                            || ((String) value).matches("(?s).*[;\\r\\n].*")) continue;
                    if (header.length() > 0) header.append("; ");
                    header.append(key).append('=').append(value);
                }
                cookie = header.toString();
            }
            return acceptsPanLogin(drive, cookie) ? cookie : "";
        } catch (Exception unavailable) {
            return "";
        }
    }

    private static void addQrLogin(Map<String, String> records, String drive, String raw) {
        String value = normalizeCredentialValue(drive, raw);
        if (!value.isEmpty() && !isCredentialPointer(value)) records.put(sha256(value), value);
    }

    static String newQrLogin(java.util.Set<String> before, Map<String, String> current) {
        String changed = "";
        for (Map.Entry<String, String> entry : current.entrySet()) {
            if (before.contains(entry.getKey())) continue;
            if (!changed.isEmpty()) return ""; // Multiple distinct accounts are ambiguous.
            changed = entry.getValue();
        }
        return changed;
    }

    static boolean hasVaultCredential(Context ctx, String driveKey) {
        if (ctx == null || driveKey == null || driveKey.trim().isEmpty()) return false;
        try {
            SharedPreferences sp =
                    ctx.getApplicationContext()
                            .getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE);
            String val =
                    sp.getString(KEY_CRED_PREFIX + driveKey.trim().toLowerCase(Locale.ROOT), "");
            return isValidCredentialForDrive(driveKey, val);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static long nextRevision(SharedPreferences prefs, String drive) {
        return Math.max(System.currentTimeMillis(), prefs.getLong(KEY_TS_PREFIX + drive, 0L) + 1L);
    }

    private static void revokeDriveGrants(
            SharedPreferences prefs, SharedPreferences.Editor edit, String drive) {
        for (Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
            if (!entry.getKey().startsWith("share_") || !(entry.getValue() instanceof String))
                continue;
            try {
                JSONObject grant = new JSONObject((String) entry.getValue());
                if (grant.remove(drive) == null) continue;
                if (grant.length() == 0) edit.remove(entry.getKey());
                else edit.putString(entry.getKey(), grant.toString());
            } catch (Exception invalid) {
                edit.remove(entry.getKey());
            }
        }
    }

    private static boolean isValidQuarkTicketFormat(String raw) {
        if (raw == null) return false;
        String s = raw.trim();
        if (s.length() < 8 || s.length() > 512) return false;
        if (s.indexOf('=') >= 0 || s.indexOf(';') >= 0) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= 0x20 || c > 0x7e) return false;
        }
        return true;
    }

    private static String sha256HexLower(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(dig.length * 2);
            for (byte b : dig) {
                int v = b & 0xff;
                if (v < 16) sb.append('0');
                sb.append(Integer.toHexString(v));
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static void clearQuarkRestoredAccountsReflectively() {
        try {
            Class.forName("com.pilipala.marcomovie.TvFtyQuarkSession")
                    .getDeclaredMethod("clearRestoredAccounts")
                    .invoke(null);
        } catch (Throwable ignored) {
        }
    }

    private static void clearQuarkRejectedTicketReflectively(String cookie, String ticket) {
        if (cookie == null || cookie.trim().isEmpty() || !isValidQuarkTicketFormat(ticket)) {
            return;
        }
        try {
            Class.forName("com.pilipala.marcomovie.TvFtyQuarkSession")
                    .getDeclaredMethod("clearRejectedTicketInMemory", String.class, String.class)
                    .invoke(null, cookie, ticket);
        } catch (Throwable ignored) {
        }
    }

    static String clearDriveFromVault(Context ctx, String drive) {
        SharedPreferences prefs = ctx.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE);
        String outgoing;
        synchronized (VAULT_LOCK) {
            outgoing = prefs.getString(KEY_CRED_PREFIX + drive, "");
            SharedPreferences.Editor edit =
                    prefs.edit()
                            .remove(KEY_CRED_PREFIX + drive)
                            .remove(KEY_MIRROR_PREFIX + drive)
                            .putLong(KEY_TS_PREFIX + drive, nextRevision(prefs, drive));
            if ("quark".equals(drive)) {
                edit.remove(KEY_QUARK_ST_VAL)
                        .remove(KEY_QUARK_ST_COOKIE_SHA)
                        .remove(KEY_QUARK_ST_SOURCE)
                        .remove(KEY_QUARK_ST_REJ_CSHA)
                        .remove(KEY_QUARK_ST_REJ_DIGESTS);
            }
            revokeDriveGrants(prefs, edit, drive);
            edit.apply();
        }
        if ("quark".equals(drive)) {
            clearQuarkRestoredAccountsReflectively();
        }
        return outgoing;
    }

    /**
     * Rotates a session-refreshed cookie (such as Quark/UC {@code __puus} refreshed from an active
     * {@code __pus} login) in place without expanding grants to any previously unapproved site.
     */
    static boolean rotateExistingCredentialInPlace(
            Context ctx, String driveKey, String previousValue, String refreshedValue) {
        if (ctx == null || driveKey == null || previousValue == null || refreshedValue == null) {
            return false;
        }
        String drive = driveKey.trim().toLowerCase(Locale.ROOT);
        if (!("quark".equals(drive) || "uc".equals(drive))) return false;
        String prev = previousValue.trim();
        String next = normalizeCredentialValue(drive, refreshedValue);
        if (prev.isEmpty() || next.isEmpty() || prev.equals(next)) return false;
        Map<String, String> prevCookies = parseSimpleCookieMap(prev);
        Map<String, String> nextCookies = parseSimpleCookieMap(next);
        String prevPus = prevCookies.get("__pus");
        String nextPus = nextCookies.get("__pus");
        String normPrevPus = prevPus == null ? "" : prevPus.trim();
        String normNextPus = nextPus == null ? "" : nextPus.trim();
        if (!normPrevPus.equals(normNextPus)) {
            return false;
        }
        Context app = ctx.getApplicationContext();
        if (app == null) app = ctx;
        String prevSha = sha256(prev);
        String nextSha = sha256(next);
        boolean rotated = false;
        SharedPreferences prefs = app.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE);
        synchronized (VAULT_LOCK) {
            String stored = prefs.getString(KEY_CRED_PREFIX + drive, "").trim();
            if (!prev.equals(stored)) return false;
            SharedPreferences.Editor edit =
                    prefs.edit()
                            .putString(KEY_CRED_PREFIX + drive, next)
                            .putLong(KEY_TS_PREFIX + drive, nextRevision(prefs, drive));
            if ("quark".equals(drive)) {
                String stCsha = prefs.getString(KEY_QUARK_ST_COOKIE_SHA, "");
                String prevHex = sha256HexLower(prev);
                String nextHex = sha256HexLower(next);
                if (!prevHex.isEmpty() && prevHex.equals(stCsha) && !nextHex.isEmpty()) {
                    edit.putString(KEY_QUARK_ST_COOKIE_SHA, nextHex);
                }
            }
            for (Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
                if (!entry.getKey().startsWith("share_") || !(entry.getValue() instanceof String)) {
                    continue;
                }
                try {
                    JSONObject grant = new JSONObject((String) entry.getValue());
                    if (prevSha.equals(grant.optString(drive))) {
                        grant.put(drive, nextSha);
                        edit.putString(entry.getKey(), grant.toString());
                    }
                } catch (Exception ignored) {
                }
            }
            edit.apply();
            rotated = true;
        }
        if (rotated) {
            CREDENTIAL_MUTATION_EPOCH.incrementAndGet();
            lastPanMirrorFingerprint = "";
            if (app.getFilesDir() != null) {
                try {
                    File tvDir = new File(app.getFilesDir(), "TV");
                    String[] targets = writeTargetsForDrive(drive);
                    if (targets != null) {
                        byte[] nextBytes = next.getBytes(StandardCharsets.UTF_8);
                        for (String name : targets) {
                            File f = new File(tvDir, name);
                            if (f.isFile() && prev.equals(readTextFile(f, 64 * 1024).trim())) {
                                try (FileOutputStream fos = new FileOutputStream(f, false)) {
                                    fos.write(nextBytes);
                                }
                            }
                        }
                    }
                    if (new File(tvDir, "cloud-drive.json").isFile()
                            || new File(tvDir, "Cloud-drive.txt").isFile()) {
                        writeCloudDriveConfigFiles(tvDir, readVaultMap(app));
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return rotated;
    }

    private static Map<String, String> parseSimpleCookieMap(String header) {
        Map<String, String> out = new LinkedHashMap<>();
        if (header == null || header.isEmpty()) return out;
        for (String part : header.split(";")) {
            String trimmed = part.trim();
            int eq = trimmed.indexOf('=');
            if (eq <= 0) continue;
            String k = trimmed.substring(0, eq).trim().toLowerCase(Locale.ROOT);
            String v = trimmed.substring(eq + 1).trim();
            if (!k.isEmpty()) out.put(k, v);
        }
        return out;
    }

    static Map<String, String> readVaultMap(Context ctx) {
        Map<String, String> out = new LinkedHashMap<>();
        if (ctx == null) return out;
        try {
            SharedPreferences sp =
                    ctx.getApplicationContext()
                            .getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE);
            Map<String, ?> snapshot = sp.getAll();
            for (String drive : SUPPORTED_DRIVES) {
                Object raw = snapshot.get(KEY_CRED_PREFIX + drive);
                String v = raw instanceof String ? (String) raw : "";
                if (isValidCredentialForDrive(drive, v)) {
                    out.put(drive, v.trim());
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** Exact filename -> drive mapping for standalone spider cookie/token files. */
    private static String[] exactFilesForDrive(String driveKey) {
        switch (driveKey) {
            case "quark":
                return new String[] {
                    "quark.txt",
                    ".quark",
                    "quark_cookie.txt",
                    "quark_cookie",
                    "quarkck.txt",
                    "quark_token.txt",
                    "kk.txt"
                };
            case "uc":
                return new String[] {
                    "uc.txt", ".uc", "uc_cookie.txt", "uc_cookie", "ucck.txt", "ucpan.txt"
                };
            case "uc_tv":
                return new String[] {
                    "uc_token.txt",
                    "uctoken.txt",
                    "uc_tv_token.txt",
                    "uctv.txt",
                    "uc_tv.txt",
                    ".uctoken",
                    ".uctv",
                    ".uc_tv"
                };
            case "ali":
                return new String[] {
                    "ali.txt",
                    ".ali",
                    "aliyun.txt",
                    "aliyundrive.txt",
                    "ali_token.txt",
                    "token.txt",
                    "alipan.txt",
                    "alitoken.txt"
                };
            case "baidu":
                return new String[] {
                    "baidu.txt",
                    ".baidu",
                    "bd_cookie.txt",
                    "baidu_cookie.txt",
                    "baiduck.txt",
                    "baidupan.txt"
                };
            case "115":
                return new String[] {
                    "115.txt", ".115", "115_cookie.txt", "pan115.txt", "cookie115.txt"
                };
            case "pikpak":
                return new String[] {
                    "pikpak.txt",
                    ".pikpak",
                    ".guangya",
                    "pikpak_cookie.txt",
                    "pikpak_token.txt",
                    "guangya.txt",
                    "guangya_cookie.txt"
                };
            case "189":
                return new String[] {
                    "189.txt", ".189", "tianyi.txt", "cloud189.txt", "189_cookie.txt", "ty.txt"
                };
            case "139":
                return new String[] {
                    "139.txt", ".139", "ydyun.txt", "yun139.txt", "139_cookie.txt", "yd.txt"
                };
            case "123":
                return new String[] {
                    "123.txt",
                    ".123",
                    "cloud123.txt",
                    "pan123.txt",
                    "123_cookie.txt",
                    "123_token.txt"
                };
            case "thunder":
                return new String[] {
                    "thunder.txt",
                    ".xunlei",
                    "thunder_cookie.txt",
                    "xunlei.txt",
                    "xl.txt",
                    "xunlei_cookie.txt"
                };
            case "bili":
                return new String[] {
                    "bili.txt", "bili_cookie.txt", "bilibili.txt", ".bilibili", ".bilibili_cookie"
                };
            default:
                return new String[0];
        }
    }

    /** Canonical files written when mirroring a logged-in drive outward to spiders. */
    private static String[] writeTargetsForDrive(String driveKey) {
        switch (driveKey) {
            case "quark":
                return new String[] {"quark.txt", "quark_cookie.txt", ".quark", "kk.txt"};
            case "uc":
                return new String[] {"uc.txt", "uc_cookie.txt", ".uc"};
            case "uc_tv":
                return new String[] {"uc_token.txt", "uctoken.txt", ".uctoken"};
            case "ali":
                return new String[] {
                    "ali.txt", "ali_token.txt", "aliyun.txt", "aliyundrive.txt", "token.txt", ".ali"
                };
            case "baidu":
                return new String[] {"baidu.txt", "bd_cookie.txt", ".baidu"};
            case "115":
                return new String[] {"115.txt", "115_cookie.txt", ".115"};
            case "pikpak":
                return new String[] {"pikpak.txt", "guangya.txt", ".pikpak", ".guangya"};
            case "189":
                return new String[] {"189.txt", "tianyi.txt", "cloud189.txt", ".189"};
            case "139":
                return new String[] {"139.txt", "ydyun.txt", ".139"};
            case "123":
                return new String[] {"123.txt", "pan123.txt", "cloud123.txt", ".123"};
            case "thunder":
                return new String[] {"thunder.txt", "xunlei.txt", ".xunlei"};
            case "bili":
                return new String[] {"bili.txt", "bili_cookie.txt", ".bilibili_cookie"};
            default:
                return new String[0];
        }
    }

    private static String[] canonicalJsonKeysForDrive(String driveKey) {
        switch (driveKey) {
            case "quark":
                return new String[] {"quark_cookie", "quarkCookie", "quark"};
            case "uc":
                return new String[] {"uc_cookie", "ucCookie", "uc"};
            case "uc_tv":
                return new String[] {
                    "uc_token", "ucToken", "uc_tv_token", "ucTvToken", "Wex_ucpan_token"
                };
            case "ali":
                return new String[] {"ali_token", "aliToken", "refresh_token", "token", "ali"};
            case "baidu":
                return new String[] {"baidu_cookie", "baiduCookie", "bd_cookie", "bduss"};
            case "115":
                return new String[] {"115_cookie", "115Cookie", "cookie_115", "pan115_cookie"};
            case "pikpak":
                return new String[] {
                    "pikpak_cookie", "pikpak_token", "pikpak", "guangya_cookie", "guangya"
                };
            case "189":
                return new String[] {"189_cookie", "ty_auth", "tyAuth", "tianyi_cookie"};
            case "139":
                return new String[] {"139_cookie", "yd_auth", "ydAuth", "ydyun_cookie"};
            case "123":
                return new String[] {"123_cookie", "pan123_cookie", "p123Auth"};
            case "thunder":
                return new String[] {"thunder_cookie", "xunlei_cookie"};
            case "bili":
                return new String[] {"bili_cookie", "biliCookie"};
            default:
                return new String[0];
        }
    }

    static String driveForJsonOrPrefKey(String rawKey) {
        if (rawKey == null) return null;
        String k = rawKey.trim().toLowerCase(Locale.ROOT);
        if (k.isEmpty()) return null;
        if (k.contains("quark") || k.contains("kuake") || k.contains("夸克") || k.contains("夸父"))
            return "quark";
        if (k.equals("uc_tv")
                || k.startsWith("uc_tv\n")
                || k.contains("uc_token")
                || k.contains("uctoken")
                || k.contains("uc_tv_token")
                || k.contains("uctv_token")
                || k.contains("uctvtoken")
                || k.contains("uctvpancookie")
                || k.contains("wex_ucpan_token")
                || k.contains("uc_refresh_token")
                || k.contains("uc_access_token")
                || k.contains("uc_tv_cookie")
                || k.contains("uctv_cookie")) return "uc_tv";
        if (k.equals("uc")
                || k.startsWith("uc_")
                || k.startsWith("uc\n")
                || k.contains("uccookie")
                || k.contains("ucpan")
                || k.contains("优汐")
                || k.contains("优视网盘")) return "uc";
        if (k.contains("pikpak") || k.contains("guangya") || k.contains("光鸭") || k.contains("光雅"))
            return "pikpak";
        if (k.contains("阿里")
                || k.contains("阿狸")
                || k.contains("ali_token")
                || k.contains("alitoken")
                || k.contains("alipan")
                || k.contains("aliyun")
                || k.equals("refresh_token")
                || k.equals("ali")
                || k.startsWith("ali\n")) return "ali";
        if (k.contains("百度")
                || k.contains("baidu")
                || k.contains("bd_cookie")
                || k.contains("bduss")) return "baidu";
        if (k.contains("115") || k.contains("pan115")) return "115";
        if (k.contains("天翼")
                || k.contains("189")
                || k.contains("tianyi")
                || k.equals("ty_auth")
                || k.equals("tyauth")) return "189";
        if (k.contains("移动云")
                || k.contains("139")
                || k.contains("ydyun")
                || k.contains("yun139")
                || k.equals("yd_auth")
                || k.equals("ydauth")
                || k.equals("ydcookie")
                || k.equals("yd_cookie")) return "139";
        if (k.contains("123") || k.contains("pan123") || k.contains("p123")) return "123";
        if (k.contains("迅雷") || k.contains("thunder") || k.contains("xunlei")) return "thunder";
        if (k.contains("bili")) return "bili";
        return null;
    }

    static boolean isCredentialLikeKey(String rawKey) {
        if (rawKey == null) return false;
        String k = rawKey.trim().toLowerCase(Locale.ROOT);
        return k.contains("cookie")
                || k.contains("token")
                || k.contains("auth")
                || k.endsWith("ck")
                || k.equals("bduss")
                || k.equals("quark")
                || k.equals("uc")
                || k.equals("uc_tv")
                || k.equals("ali")
                || k.equals("pikpak")
                || k.equals("guangya")
                || k.equals("baidu")
                || k.equals("115")
                || k.equals("189")
                || k.equals("139")
                || k.equals("123")
                || k.equals("thunder")
                || k.equals("bili");
    }

    /** Harvests newest valid credentials per drive from all loose files, JSONs & XML prefs. */
    static Map<String, String> harvestDirectorySet(List<File> searchDirs, List<File> prefXmlFiles) {
        return harvestDirectorySet(searchDirs, prefXmlFiles, new LinkedHashMap<>());
    }

    private static Map<String, String> harvestDirectorySet(
            List<File> searchDirs, List<File> prefXmlFiles, Map<String, Long> bestMtime) {
        Map<String, String> best = new LinkedHashMap<>();

        if (searchDirs != null) {
            for (File dir : searchDirs) {
                if (dir == null || !dir.isDirectory()) continue;
                sanitizeAndHarvestPgFiles(dir, best, bestMtime);
                for (String drive : SUPPORTED_DRIVES) {
                    for (String name : exactFilesForDrive(drive)) {
                        File f = new File(dir, name);
                        if (!f.isFile() || f.length() < 8 || f.length() > 64 * 1024) continue;
                        String raw = readTextFile(f, 64 * 1024);
                        String val = normalizeCredentialValue(drive, raw);
                        if (!val.isEmpty()) {
                            considerCandidate(best, bestMtime, drive, val, f.lastModified());
                        }
                    }
                }
                for (String jsonName : UNIFIED_JSON_NAMES) {
                    File jf = new File(dir, jsonName);
                    if (!jf.isFile() || jf.length() < 12 || jf.length() > 512 * 1024) continue;
                    String text = readTextFile(jf, 512 * 1024);
                    harvestFromJsonText(text, jf.lastModified(), best, bestMtime);
                }
            }
        }
        if (prefXmlFiles != null) {
            for (File xf : prefXmlFiles) {
                if (xf == null || !xf.isFile() || !xf.getName().endsWith(".xml")) continue;
                if (isExcludedAppPrefName(xf.getName())) continue;
                if (xf.length() < 32 || xf.length() > 256 * 1024) continue;
                String xml = readTextFile(xf, 256 * 1024);
                harvestFromXmlPrefs(xml, xf.lastModified(), best, bestMtime);
            }
        }
        if (!best.isEmpty()) {
            // already populated
        }
        return best;
    }

    private static final String[] PG_CACHE_FILES = {
        ".quark_user.pg",
        ".quark_user",
        "quark_user",
        ".uc_user.pg",
        ".uc_user",
        "uc_user",
        ".baidu_user.pg",
        ".baidu_user",
        "baidu_user",
        ".115.pg",
        "115_user",
        ".ali.pg",
        ".aliyun",
        ".aliyun.pg",
        "aliyundrive_oauth",
        ".yd_user.pg",
        ".ty_user.pg",
        ".189_user.pg",
        ".123_user.pg",
        "p123_user",
        ".xunlei_user.pg",
        ".xunlei_user",
        "xunlei_user",
        ".pikpak.pg",
        ".pikpak_user",
        "guangya_user"
    };

    private static String driveForPgCacheFile(String fileName) {
        if (".quark_user.pg".equals(fileName)
                || ".quark_user".equals(fileName)
                || "quark_user".equals(fileName)) return "quark";
        if (".uc_user.pg".equals(fileName)
                || ".uc_user".equals(fileName)
                || "uc_user".equals(fileName)) return "uc";
        if (".baidu_user.pg".equals(fileName)
                || ".baidu_user".equals(fileName)
                || "baidu_user".equals(fileName)) return "baidu";
        if (".115.pg".equals(fileName) || "115_user".equals(fileName)) return "115";
        if (".ali.pg".equals(fileName)
                || ".aliyun.pg".equals(fileName)
                || ".aliyun".equals(fileName)
                || "aliyundrive_oauth".equals(fileName)) return "ali";
        if (".yd_user.pg".equals(fileName)) return "139";
        if (".ty_user.pg".equals(fileName) || ".189_user.pg".equals(fileName)) return "189";
        if (".123_user.pg".equals(fileName) || "p123_user".equals(fileName)) return "123";
        if (".xunlei_user.pg".equals(fileName)
                || ".xunlei_user".equals(fileName)
                || "xunlei_user".equals(fileName)) return "thunder";
        if (".pikpak.pg".equals(fileName)
                || ".pikpak_user".equals(fileName)
                || "guangya_user".equals(fileName)) return "pikpak";
        return null;
    }

    private static String[] pgCacheFilesForDrive(String drive) {
        if ("quark".equals(drive))
            return new String[] {".quark_user.pg", ".quark_user", "quark_user"};
        if ("uc".equals(drive)) return new String[] {".uc_user.pg", ".uc_user", "uc_user"};
        if ("baidu".equals(drive))
            return new String[] {".baidu_user.pg", ".baidu_user", "baidu_user"};
        if ("115".equals(drive)) return new String[] {".115.pg", "115_user"};
        if ("ali".equals(drive)) return new String[] {".ali.pg", "aliyundrive_oauth"};
        if ("139".equals(drive)) return new String[] {".yd_user.pg"};
        if ("189".equals(drive)) return new String[] {".189_user.pg", ".ty_user.pg"};
        if ("123".equals(drive)) return new String[] {".123_user.pg", "p123_user"};
        if ("thunder".equals(drive))
            return new String[] {".xunlei_user.pg", ".xunlei_user", "xunlei_user"};
        if ("pikpak".equals(drive))
            return new String[] {".pikpak.pg", ".pikpak_user", "guangya_user"};
        return new String[0];
    }

    private static String[] allPgCacheFilesForDrive(String drive) {
        if ("quark".equals(drive))
            return new String[] {".quark_user.pg", ".quark_user", "quark_user"};
        if ("uc".equals(drive)) return new String[] {".uc_user.pg", ".uc_user", "uc_user"};
        if ("baidu".equals(drive))
            return new String[] {".baidu_user.pg", ".baidu_user", "baidu_user"};
        if ("115".equals(drive)) return new String[] {".115.pg", "115_user"};
        if ("ali".equals(drive))
            return new String[] {".ali.pg", ".aliyun", ".aliyun.pg", "aliyundrive_oauth"};
        if ("139".equals(drive)) return new String[] {".yd_user.pg"};
        if ("189".equals(drive)) return new String[] {".ty_user.pg", ".189_user.pg"};
        if ("123".equals(drive)) return new String[] {".123_user.pg", "p123_user"};
        if ("thunder".equals(drive))
            return new String[] {".xunlei_user.pg", ".xunlei_user", "xunlei_user"};
        if ("pikpak".equals(drive))
            return new String[] {".pikpak.pg", ".pikpak_user", "guangya_user"};
        return new String[0];
    }

    private static boolean isPoisonedPgContent(String drive, String raw) {
        if (raw == null) return false;
        if (raw.trim().startsWith("{")) {
            try {
                // A profile may have an avatar or endpoint URL alongside its valid cookie.
                Object cookie = new JSONObject(raw).opt("cookie");
                if (!(cookie instanceof String)) return false;
                raw = (String) cookie;
            } catch (Exception incomplete) {
                return false;
            }
        }
        String trimmed = raw.trim();
        if (isCookieHeaderDrive(drive)
                && !trimmed.isEmpty()
                && trimmed.indexOf('=') <= 0
                && !trimmed.startsWith("{")) {
            // Encrypted spider-private blobs leaked into PG cookie fields break OkHttp headers.
            return true;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        return lower.contains("<html")
                || lower.contains("<!doctype")
                || lower.contains("404 not found")
                || lower.contains("nginx/")
                || lower.contains("http://")
                || lower.contains("https://")
                || lower.contains("./lib/");
    }

    static void sanitizeAndHarvestPgFiles(
            File dir, Map<String, String> best, Map<String, Long> bestMtime) {
        if (dir == null || !dir.isDirectory()) return;
        for (String pgName : PG_CACHE_FILES) {
            File f = new File(dir, pgName);
            if (!f.isFile() || f.length() == 0 || f.length() > 512 * 1024) continue;
            String raw = readTextFile(f, 512 * 1024);
            String drive = driveForPgCacheFile(pgName);
            if (isPoisonedPgContent(drive, raw)) {
                try {
                    f.delete();
                } catch (Throwable ignored) {
                }
                continue;
            }
            if (drive != null && best != null && bestMtime != null && raw.trim().startsWith("{")) {
                try {
                    JSONObject obj = new JSONObject(raw.trim());
                    String rawCred = "";
                    if ("139".equals(drive)) {
                        rawCred = obj.optString("auth", "");
                        if (rawCred.isEmpty()) rawCred = obj.optString("cookie", "");
                    } else if ("ali".equals(drive)) {
                        rawCred = obj.optString("refresh_token", "");
                        if (rawCred.isEmpty()) rawCred = obj.optString("token", "");
                        if (rawCred.isEmpty() && obj.optJSONObject("drive") != null) {
                            rawCred = obj.getJSONObject("drive").optString("refresh_token", "");
                        }
                        if (rawCred.isEmpty() && obj.optJSONObject("oauth") != null) {
                            rawCred = obj.getJSONObject("oauth").optString("refresh_token", "");
                        }
                    } else if ("189".equals(drive)
                            || "123".equals(drive)
                            || "thunder".equals(drive)
                            || "pikpak".equals(drive)) {
                        String u = obj.optString("username", "").trim();
                        String p = obj.optString("password", "").trim();
                        if (!u.isEmpty() && !p.isEmpty()) {
                            rawCred =
                                    new JSONObject()
                                            .put("username", u)
                                            .put("password", p)
                                            .toString();
                        } else {
                            rawCred = obj.optString("cookie", "");
                            if (rawCred.isEmpty()) rawCred = obj.optString("auth", "");
                        }
                    } else {
                        rawCred = obj.optString("cookie", "");
                    }
                    String cookie = normalizeCredentialValue(drive, rawCred);
                    if (!cookie.isEmpty()) {
                        considerCandidate(best, bestMtime, drive, cookie, f.lastModified());
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static String extractAliRefreshTokenInline(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.startsWith("{")) {
            try {
                JSONObject obj = new JSONObject(s);
                String rt = obj.optString("refresh_token", "").trim();
                if (!rt.isEmpty()) return rt;
            } catch (Throwable ignored) {
            }
        }
        return s;
    }

    private static String extractCookieParam(String cookie, String name) {
        if (cookie == null || name == null || name.isEmpty()) return "";
        for (String part : cookie.split(";")) {
            String trimmed = part.trim();
            int eq = trimmed.indexOf('=');
            if (eq <= 0) continue;
            if (name.equalsIgnoreCase(trimmed.substring(0, eq).trim())) {
                return trimmed.substring(eq + 1).trim();
            }
        }
        return "";
    }

    private static boolean writePgCredentialFile(File dir, String drive, String cred) {
        String[] pgNames = pgCacheFilesForDrive(drive);
        if (pgNames.length == 0 || dir == null || !isValidCredentialForDrive(drive, cred)) {
            return false;
        }
        boolean anyWritten = false;
        for (String pgName : pgNames) {
            if (writeSinglePgCredentialFile(new File(dir, pgName), drive, cred)) {
                anyWritten = true;
            }
        }
        return anyWritten;
    }

    private static boolean writeSinglePgCredentialFile(File pgFile, String drive, String cred) {
        JSONObject obj = null;
        String bduss = "baidu".equals(drive) ? extractCookieParam(cred, "BDUSS") : "";
        String stoken = "baidu".equals(drive) ? extractCookieParam(cred, "STOKEN") : "";
        JSONObject userPass = null;
        if (("189".equals(drive)
                        || "123".equals(drive)
                        || "thunder".equals(drive)
                        || "pikpak".equals(drive))
                && cred.startsWith("{")) {
            try {
                JSONObject parsed = new JSONObject(cred);
                if (!parsed.optString("username", "").trim().isEmpty()
                        && !parsed.optString("password", "").trim().isEmpty()) {
                    userPass = parsed;
                }
            } catch (Throwable ignored) {
            }
        }
        if (pgFile.isFile() && pgFile.length() > 0 && pgFile.length() < 512 * 1024) {
            String raw = readTextFile(pgFile, 512 * 1024).trim();
            if (!isPoisonedPgContent(drive, raw) && raw.startsWith("{")) {
                try {
                    obj = new JSONObject(raw);
                    if ("139".equals(drive)) {
                        if (cred.equals(obj.optString("auth", "").trim())) {
                            return false;
                        }
                    } else if ("ali".equals(drive)) {
                        if (cred.equals(obj.optString("refresh_token", "").trim())
                                && cred.equals(obj.optString("token", "").trim())) {
                            return false;
                        }
                    } else if (userPass != null) {
                        if (userPass.optString("username", "")
                                        .trim()
                                        .equals(obj.optString("username", "").trim())
                                && userPass.optString("password", "")
                                        .trim()
                                        .equals(obj.optString("password", "").trim())) {
                            return false;
                        }
                    } else {
                        boolean sameCookie = cred.equals(obj.optString("cookie", "").trim());
                        boolean sameBaidu =
                                !"baidu".equals(drive)
                                        || ((bduss.isEmpty()
                                                        || bduss.equals(
                                                                obj.optString("bduss", "").trim()))
                                                && (stoken.isEmpty()
                                                        || stoken.equals(
                                                                obj.optString("stoken", "")
                                                                        .trim())));
                        if (sameCookie && sameBaidu) {
                            return false;
                        }
                    }
                } catch (Throwable ignored) {
                    obj = null;
                }
            }
        }
        if (obj == null) obj = new JSONObject();
        long now = System.currentTimeMillis();
        try {
            if ("139".equals(drive)) {
                obj.put("auth", cred);
                return writeTextIfChanged(pgFile, obj.toString());
            }
            if ("ali".equals(drive)) {
                obj.put("refresh_token", cred);
                obj.put("token", cred);
                JSONObject driveObj = obj.optJSONObject("drive");
                if (driveObj == null) driveObj = new JSONObject();
                driveObj.put("refresh_token", cred);
                obj.put("drive", driveObj);
                JSONObject oauthObj = obj.optJSONObject("oauth");
                if (oauthObj == null) oauthObj = new JSONObject();
                oauthObj.put("refresh_token", cred);
                obj.put("oauth", oauthObj);
                obj.put("last_update_time", now);
                boolean wrote = writeTextIfChanged(pgFile, obj.toString());
                if (pgFile.getParentFile() != null) {
                    writeTextIfChanged(new File(pgFile.getParentFile(), ".aliyun"), cred);
                    writeTextIfChanged(
                            new File(pgFile.getParentFile(), ".aliyun.pg"), obj.toString());
                }
                return wrote;
            }
            if (userPass != null) {
                obj.put("username", userPass.optString("username", "").trim());
                obj.put("password", userPass.optString("password", "").trim());
                obj.put("last_update_time", now);
                return writeTextIfChanged(pgFile, obj.toString());
            }
            obj.put("cookie", cred);
            obj.put("cookie_time", now);
            if ("quark".equals(drive) || "uc".equals(drive)) {
                obj.put("last_refresh_time", now);
                obj.remove("member_type"); // A different login must refresh its own account tier.
                obj.put("last_update_time", now);
            } else if ("baidu".equals(drive)) {
                if (!bduss.isEmpty()) obj.put("bduss", bduss);
                if (!stoken.isEmpty()) obj.put("stoken", stoken);
            }
            return writeTextIfChanged(pgFile, obj.toString());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String panCacheFileNameForDrive(String drive) {
        if (drive == null) return null;
        switch (drive) {
            case "quark":
            case "uc":
            case "baidu":
            case "ali":
            case "115":
            case "139":
            case "pikpak":
                return "." + drive;
            case "189":
                return ".tianyi";
            case "123":
                return ".p123";
            case "thunder":
                return ".xunlei";
            default:
                return null;
        }
    }

    private static List<File> buildPanCacheDirs(Context ctx) {
        List<File> out = new ArrayList<>();
        try {
            File extRoot = Environment.getExternalStorageDirectory();
            if (extRoot != null) {
                File extPan = new File(extRoot, "DuoDuo");
                if ((extPan.isDirectory() && extPan.canWrite()) || extRoot.canWrite()) {
                    addUniqueDir(out, extPan);
                }
            }
        } catch (Throwable ignored) {
        }
        if (ctx != null) {
            if (ctx.getFilesDir() != null) {
                File d = new File(ctx.getFilesDir(), "DuoDuo");
                if (d.isDirectory()) addUniqueDir(out, d);
            }
            File extFiles = ctx.getExternalFilesDir(null);
            if (extFiles != null) {
                File d = new File(extFiles, "DuoDuo");
                if (d.isDirectory()) addUniqueDir(out, d);
            }
        }
        return out;
    }

    /**
     * Mirrors confirmed vaulted credentials into DuoDuo/Pan JSON cache files (such as {@code
     * DuoDuo/.quark}, {@code DuoDuo/.uc}, {@code DuoDuo/.baidu}) so Pan-based spiders
     * (WoGG/OK/etc.) never stay stuck on stale on-disk cookies after explicit user sync.
     */
    static int mirrorVaultToPanDirs(Map<String, String> vault, List<File> panDirs) {
        if (vault == null || vault.isEmpty() || panDirs == null || panDirs.isEmpty()) return 0;
        int written = 0;
        for (File dir : panDirs) {
            if (dir == null || !ensureWritableDirectory(dir)) continue;
            for (Map.Entry<String, String> entry : vault.entrySet()) {
                if (writePanCacheFile(dir, entry.getKey(), entry.getValue())) {
                    written++;
                }
            }
        }
        return written;
    }

    private static boolean writePanCacheFile(File panDir, String drive, String cred) {
        String fileName = panCacheFileNameForDrive(drive);
        if (fileName == null || panDir == null || !isValidCredentialForDrive(drive, cred)) {
            return false;
        }
        File file = new File(panDir, fileName);
        JSONObject root = null;
        if (file.isFile() && file.length() > 0 && file.length() < 64 * 1024) {
            String raw = readTextFile(file, 64 * 1024).trim();
            if (raw.startsWith("{")) {
                try {
                    root = new JSONObject(raw);
                } catch (Throwable ignored) {
                    root = null;
                }
            }
        }
        if (root == null) root = new JSONObject();
        try {
            if ("quark".equals(drive) || "uc".equals(drive)) {
                JSONObject user = root.optJSONObject("user");
                if (user == null) user = new JSONObject();
                if (cred.equals(user.optString("cookie", "").trim())) {
                    return false;
                }
                user.put("cookie", cred);
                root.put("user", user);
                root.remove("vip_type");
                root.remove("member_type");
                return writeTextIfChanged(file, root.toString());
            }
            if ("baidu".equals(drive)) {
                if (!acceptsPanPlaybackLogin("baidu", cred)) return false;
                String bduss = extractCookieParam(cred, "BDUSS");
                String stoken = extractCookieParam(cred, "STOKEN");
                String baiduid = extractCookieParam(cred, "BAIDUID");
                String ptoken = extractCookieParam(cred, "PTOKEN");
                JSONObject user = root.optJSONObject("user");
                if (user == null) user = new JSONObject();
                boolean same =
                        cred.equals(user.optString("cookie", "").trim())
                                && bduss.equals(user.optString("bduss", "").trim())
                                && stoken.equals(user.optString("stoken", "").trim());
                if (same) return false;
                user.put("cookie", cred);
                user.put("bduss", bduss);
                if (!stoken.isEmpty()) user.put("stoken", stoken);
                if (!baiduid.isEmpty()) user.put("baiduid", baiduid);
                if (!ptoken.isEmpty()) user.put("ptoken", ptoken);
                JSONObject cookiesObj = user.optJSONObject("cookies");
                if (cookiesObj != null) {
                    cookiesObj.put("BDUSS", bduss);
                    if (!stoken.isEmpty()) cookiesObj.put("STOKEN", stoken);
                    if (!baiduid.isEmpty()) cookiesObj.put("BAIDUID", baiduid);
                    if (!ptoken.isEmpty()) cookiesObj.put("PTOKEN", ptoken);
                }
                root.put("user", user);
                root.remove("vip_type");
                return writeTextIfChanged(file, root.toString());
            }
            if ("ali".equals(drive)) {
                String rt = extractAliRefreshTokenInline(cred);
                if (rt.isEmpty()) return false;
                JSONObject user = root.optJSONObject("user");
                if (user == null) user = new JSONObject();
                if (rt.equals(user.optString("refresh_token", "").trim())
                        && rt.equals(root.optString("token", "").trim())) {
                    return false;
                }
                user.put("refresh_token", rt);
                user.put("token", rt);
                root.put("user", user);
                root.put("token", rt);
                return writeTextIfChanged(file, root.toString());
            }
            if ("115".equals(drive) || "139".equals(drive)) {
                JSONObject user = root.optJSONObject("user");
                if (user == null) user = new JSONObject();
                if (cred.equals(user.optString("cookie", "").trim())) return false;
                user.put("cookie", cred);
                root.put("user", user);
                return writeTextIfChanged(file, root.toString());
            }
            if ("189".equals(drive)
                    || "123".equals(drive)
                    || "thunder".equals(drive)
                    || "pikpak".equals(drive)) {
                JSONObject target = "189".equals(drive) ? root : root.optJSONObject("user");
                if (target == null) target = new JSONObject();
                if (acceptsPanLogin(drive, cred)) {
                    JSONObject login = new JSONObject(cred);
                    String username = login.optString("username", "").trim();
                    String password = login.optString("password", "").trim();
                    if (username.equals(target.optString("username", "").trim())
                            && password.equals(target.optString("password", "").trim())) {
                        return false;
                    }
                    target.put("username", username);
                    target.put("password", password);
                } else {
                    if (cred.equals(target.optString("cookie", "").trim())) {
                        return false;
                    }
                    target.put("cookie", cred);
                }
                if (!"189".equals(drive)) root.put("user", target);
                return writeTextIfChanged(file, root.toString());
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static int ucTvRichness(String raw) {
        if (raw == null || raw.trim().isEmpty()) return 0;
        String s = raw.trim();
        if (!s.startsWith("{")) return 1;
        boolean hasRt = !extractUcTvField(s, "refresh_token").isEmpty();
        boolean hasDev = !extractUcTvField(s, "device_id").isEmpty();
        boolean hasAt = !extractUcTvField(s, "access_token").isEmpty();
        if (hasAt && hasRt && hasDev) return 4;
        if (hasRt && hasDev) return 3;
        if (hasRt || hasAt) return 2;
        return 0;
    }

    private static String ucTvRefreshTokenValue(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";
        if (s.startsWith("{")) return extractUcTvField(s, "refresh_token");
        return s;
    }

    static boolean isRedundantUcTvDowngrade(String richerExisting, String candidate) {
        if (richerExisting == null || candidate == null) return false;
        int exRank = ucTvRichness(richerExisting);
        int candRank = ucTvRichness(candidate);
        if (exRank <= candRank) return false;
        String exRt = ucTvRefreshTokenValue(richerExisting);
        String candRt = ucTvRefreshTokenValue(candidate);
        return !exRt.isEmpty() && exRt.equals(candRt);
    }

    private static void considerCandidate(
            Map<String, String> best,
            Map<String, Long> bestMtime,
            String drive,
            String val,
            long mtime) {
        if (drive == null || val == null || val.isEmpty()) return;
        String prev = best.get(drive);
        if ("uc_tv".equals(drive)) {
            if (isRedundantUcTvDowngrade(prev, val)) {
                return;
            }
            if (isRedundantUcTvDowngrade(val, prev)) {
                best.put(drive, val);
                Long prevTs = bestMtime.get(drive);
                bestMtime.put(drive, prevTs == null ? mtime : Math.max(prevTs, mtime));
                return;
            }
        }
        Long prevTs = bestMtime.get(drive);
        if (prevTs == null || mtime >= prevTs) {
            best.put(drive, val);
            bestMtime.put(drive, mtime);
        }
    }

    /** Strips single-line // comments outside JSON strings (e.g. ZX peizhi.json). */
    static String stripJsonLineComments(String raw) {
        if (raw == null || raw.indexOf("//") < 0) return raw;
        StringBuilder out = new StringBuilder(raw.length());
        boolean inStr = false;
        boolean esc = false;
        int len = raw.length();
        for (int i = 0; i < len; i++) {
            char c = raw.charAt(i);
            if (inStr) {
                out.append(c);
                if (esc) {
                    esc = false;
                } else if (c == '\\') {
                    esc = true;
                } else if (c == '"') {
                    inStr = false;
                }
            } else {
                if (c == '"') {
                    inStr = true;
                    out.append(c);
                } else if (c == '/' && i + 1 < len && raw.charAt(i + 1) == '/') {
                    while (i < len && raw.charAt(i) != '\n' && raw.charAt(i) != '\r') {
                        i++;
                    }
                    if (i < len) out.append(raw.charAt(i));
                } else {
                    out.append(c);
                }
            }
        }
        return out.toString();
    }

    private static void harvestFromJsonText(
            String text, long mtime, Map<String, String> best, Map<String, Long> bestMtime) {
        if (text == null) return;
        String trimmed = stripJsonLineComments(text).trim();
        if (!trimmed.startsWith("{")) return;
        try {
            JSONObject obj = new JSONObject(trimmed);
            // Reconstruct canonical uc_tv JSON when unified Wex/Pan/ZX JSON carries both
            // uc_refresh_token/ucToken and Wex_ucpan_device_id/ucUt so device_id binding is never
            // lost.
            String pairedRt = obj.optString("uc_refresh_token", "").trim();
            if (pairedRt.isEmpty()) pairedRt = obj.optString("ucToken", "").trim();
            String pairedDev = obj.optString("Wex_ucpan_device_id", "").trim();
            if (pairedDev.isEmpty()) pairedDev = obj.optString("ucUt", "").trim();
            if (!pairedRt.isEmpty()
                    && !pairedDev.isEmpty()
                    && isValidCredentialForDrive("uc_tv", pairedRt)) {
                JSONObject bundle = new JSONObject();
                bundle.put("refresh_token", pairedRt);
                bundle.put("device_id", pairedDev);
                String normBundle = normalizeCredentialValue("uc_tv", bundle.toString());
                if (!normBundle.isEmpty()) {
                    considerCandidate(best, bestMtime, "uc_tv", normBundle, mtime);
                }
            }
            // Reconstruct split username/password pairs (token.json / tokenm.json / peizhi.json)
            String[][] splitAccountFields = {
                {"thunder", "thunder_username", "thunder_password"},
                {"pikpak", "pikpak_username", "pikpak_password"}
            };
            for (String[] pair : splitAccountFields) {
                String u = obj.optString(pair[1], "").trim();
                String p = obj.optString(pair[2], "").trim();
                if (!u.isEmpty() && !p.isEmpty()) {
                    String loginJson =
                            new JSONObject().put("username", u).put("password", p).toString();
                    considerCandidate(best, bestMtime, pair[0], loginJson, mtime);
                }
            }
            String[][] pipeAccountFields = {{"189", "tyAuth"}, {"123", "p123Auth"}};
            for (String[] pair : pipeAccountFields) {
                String pipeVal = obj.optString(pair[1], "").trim();
                int bar = pipeVal.indexOf('|');
                if (bar > 0 && bar < pipeVal.length() - 1) {
                    String u = pipeVal.substring(0, bar).trim();
                    String p = pipeVal.substring(bar + 1).trim();
                    if (!u.isEmpty() && !p.isEmpty()) {
                        String loginJson =
                                new JSONObject().put("username", u).put("password", p).toString();
                        considerCandidate(best, bestMtime, pair[0], loginJson, mtime);
                    }
                }
            }
            harvestJsonObjectRecursive(obj, "", mtime, best, bestMtime, 0);
        } catch (Throwable ignored) {
        }
    }

    private static void harvestJsonObjectRecursive(
            JSONObject obj,
            String parentKey,
            long mtime,
            Map<String, String> best,
            Map<String, Long> bestMtime,
            int depth) {
        if (obj == null || depth > 6) return;
        Iterator<String> it = obj.keys();
        while (it.hasNext()) {
            String k = it.next();
            Object v = obj.opt(k);
            if (v instanceof JSONObject) {
                String hint = detectDriveHint(k, "");
                harvestJsonObjectRecursive(
                        (JSONObject) v,
                        hint == null ? parentKey : hint,
                        mtime,
                        best,
                        bestMtime,
                        depth + 1);
            } else if (v instanceof String) {
                String rawVal = ((String) v).trim();
                String drive = unifiedFieldDrive(parentKey.isEmpty() ? null : parentKey, k, depth);
                if (drive != null) {
                    String normalized = normalizeCredentialValue(drive, rawVal);
                    if (!normalized.isEmpty()) {
                        considerCandidate(best, bestMtime, drive, normalized, mtime);
                    }
                }
            }
        }
    }

    private static void harvestFromXmlPrefs(
            String xml, long mtime, Map<String, String> best, Map<String, Long> bestMtime) {
        if (xml == null || xml.isEmpty()) return;
        int idx = 0;
        while (idx >= 0 && idx < xml.length()) {
            int tagStart = xml.indexOf("<string ", idx);
            if (tagStart < 0) break;
            int nameAttr = xml.indexOf("name=\"", tagStart);
            int tagClose = xml.indexOf('>', tagStart);
            int endTag = tagClose > 0 ? xml.indexOf("</string>", tagClose) : -1;
            if (nameAttr > tagStart && nameAttr < tagClose && endTag > tagClose) {
                int qEnd = xml.indexOf('"', nameAttr + 6);
                if (qEnd > nameAttr + 6 && qEnd < tagClose) {
                    String prefKey = xml.substring(nameAttr + 6, qEnd);
                    String rawVal = xml.substring(tagClose + 1, endTag).trim();
                    rawVal = unescapeBasicXml(rawVal);
                    String drive = driveForJsonOrPrefKey(prefKey);
                    if (drive != null && isCredentialLikeKey(prefKey)) {
                        String norm = normalizeCredentialValue(drive, rawVal);
                        if (!norm.isEmpty()) {
                            considerCandidate(best, bestMtime, drive, norm, mtime);
                        }
                    }
                }
            }
            idx = (endTag > 0 ? endTag + 9 : tagStart + 8);
        }
    }

    private static String unescapeBasicXml(String s) {
        if (s == null || s.indexOf('&') < 0) return s;
        return s.replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&lt;", "<")
                .replace("&gt;", ">");
    }

    static boolean isExcludedAppPrefName(String name) {
        if (name == null) return true;
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".xml")) {
            lower = lower.substring(0, lower.length() - 4);
        }
        return (lower.contains("marcomovie") && !lower.endsWith("_preferences"))
                || lower.contains("marco_netdisk_vault")
                || lower.contains("tv_nav_custom")
                || lower.contains("series_scrape")
                || lower.contains("marco_player_hud")
                || lower.equals("tv_nas_workspace")
                || lower.equals("tv_home_sections_v1")
                || lower.equals("tv_artwork_credentials")
                || lower.equals("tv_cache_policy")
                || lower.equals("tv_netdisk_order_v1")
                || lower.equals("tv_tmdb_artwork")
                || lower.equals("fnos.accounts")
                || lower.equals("marco_remote_v1")
                || lower.equals("marco_onboarding_local")
                || lower.equals("marco_remote_notice")
                || lower.equals("movie_secure_credentials")
                || lower.equals("pan_search_hub")
                || lower.equals("tv_online_subtitle_api")
                || lower.equals("tv_spider_boot_guard")
                || lower.equals("private-lock")
                || lower.equals("live_channel_order")
                || lower.equals("live_state")
                || lower.equals("local_drive_library")
                || lower.equals("startup_boot_guard_v1")
                || lower.equals("updates")
                || lower.equals("sputils")
                || lower.equals("guazi_auth")
                || lower.equals("ff_sp")
                || lower.equals("xbpq")
                || lower.equals("mydrive_usestate")
                || lower.equals("movie")
                || lower.equals("movie-private")
                || lower.equals("emby.accounts")
                || lower.equals("alist_mounts")
                || lower.startsWith("js-source-")
                || lower.startsWith("wvjs-source-")
                || lower.startsWith("webview")
                || lower.startsWith("chromium")
                || lower.startsWith("com.google.");
    }

    static boolean isPoisonedSpUtilsCookieValue(String raw) {
        if (raw == null) return false;
        String val = raw.trim();
        // spUtils stores encrypted/encoded strings without '=' or ';'. A raw HTTP cookie
        // containing '=' (e.g. __puus=...; ...) fails decryption with non-ASCII garbage
        // (such as U+041B) and breaks OkHttp Header validation.
        return !val.isEmpty() && val.indexOf('=') >= 0;
    }

    private static final java.util.concurrent.atomic.AtomicBoolean POISONED_PREFS_REPAIRED =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /**
     * One-time startup self-healing for spider-private encrypted SharedPreferences (such as {@code
     * spUtils.quark_ck} / {@code spUtils.uc_ck}) previously overwritten with plain {@code
     * key=value} cookies by older sync builds, and for non-plain ciphertext/non-Alipan tokens
     * previously harvested into {@code marco_netdisk_vault}.
     */
    static void repairPoisonedSpiderPrefs(Context ctx) {
        if (ctx == null || !POISONED_PREFS_REPAIRED.compareAndSet(false, true)) return;
        repairPoisonedSpiderPrefsNow(ctx);
    }

    static int repairPoisonedSpiderPrefsNow(Context ctx) {
        if (ctx == null) return 0;
        int repaired = 0;
        try {
            Context app = ctx.getApplicationContext();
            if (app == null) app = ctx;
            SharedPreferences spUtils = app.getSharedPreferences("spUtils", Context.MODE_PRIVATE);
            if (spUtils != null) {
                SharedPreferences.Editor ed = null;
                for (String key : new String[] {"quark_ck", "uc_ck"}) {
                    Object raw = spUtils.getAll() != null ? spUtils.getAll().get(key) : null;
                    if (!(raw instanceof String)) continue;
                    if (isPoisonedSpUtilsCookieValue((String) raw)) {
                        if (ed == null) ed = spUtils.edit();
                        ed.remove(key);
                        repaired++;
                    }
                }
                if (ed != null) ed.apply();
            }
            SharedPreferences vault =
                    app.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE);
            if (vault != null) {
                synchronized (VAULT_LOCK) {
                    Map<String, ?> all = vault.getAll();
                    if (all != null) {
                        SharedPreferences.Editor ved = null;
                        for (String drive : SUPPORTED_DRIVES) {
                            Object raw = all.get(KEY_CRED_PREFIX + drive);
                            if (!(raw instanceof String)) continue;
                            String val = (String) raw;
                            if (!val.trim().isEmpty() && !isValidCredentialForDrive(drive, val)) {
                                if (ved == null) ved = vault.edit();
                                ved.remove(KEY_CRED_PREFIX + drive);
                                ved.remove(KEY_MIRROR_PREFIX + drive);
                                revokeDriveGrants(vault, ved, drive);
                                repaired++;
                            }
                        }
                        if (ved != null) ved.apply();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return repaired;
    }

    /**
     * Mirrors vaulted credentials outward into loose files and unified JSONs across the given
     * target directories without clobbering unrelated keys. Package-private for unit tests.
     */
    static int mirrorVaultToDirectories(
            Map<String, String> vault,
            List<File> primaryTvDirs,
            List<File> secondaryDirs,
            List<File> jsonSearchDirs) {
        if (vault == null || vault.isEmpty()) return 0;
        int written = 0;

        List<File> allWriteDirs = new ArrayList<>();
        if (primaryTvDirs != null) allWriteDirs.addAll(primaryTvDirs);
        if (secondaryDirs != null) allWriteDirs.addAll(secondaryDirs);

        for (File dir : allWriteDirs) {
            if (dir == null) continue;
            if (!ensureWritableDirectory(dir)) continue;
            for (Map.Entry<String, String> entry : vault.entrySet()) {
                String drive = entry.getKey();
                String cred = entry.getValue();
                if (!isValidCredentialForDrive(drive, cred)) continue;
                java.util.Set<String> names =
                        new java.util.LinkedHashSet<>(
                                java.util.Arrays.asList(writeTargetsForDrive(drive)));
                for (String alias : exactFilesForDrive(drive)) {
                    if (new File(dir, alias).isFile()) names.add(alias);
                }
                for (String fileName : names) {
                    File out = new File(dir, fileName);
                    if (writeTextIfChanged(out, cred)) {
                        written++;
                    }
                }
                if ("uc_tv".equals(drive)) {
                    String devId = extractUcTvField(cred, "device_id");
                    if (!devId.isEmpty()
                            && writeTextIfChanged(new File(dir, "uc_machine_code.txt"), devId)) {
                        written++;
                    }
                }
            }
            if (writeCloudDriveConfigFiles(dir, vault)) {
                written++;
            }
        }

        // Write/update canonical unified JSON & PG cache files in primary TV directories
        // and any Wex/AiWex runtime storage directories (e.g. files/AiWex for new_go_proxy_wex).
        List<File> unifiedTargetDirs = new ArrayList<>();
        if (primaryTvDirs != null) {
            for (File tvDir : primaryTvDirs) addUniqueDir(unifiedTargetDirs, tvDir);
        }
        if (secondaryDirs != null) {
            for (File secDir : secondaryDirs) {
                if (secDir != null && isWexStorageDir(secDir)) {
                    addUniqueDir(unifiedTargetDirs, secDir);
                }
            }
        }
        for (File tvDir : unifiedTargetDirs) {
            if (tvDir == null || !ensureWritableDirectory(tvDir)) continue;
            sanitizeAndHarvestPgFiles(tvDir, null, null);
            for (String canonicalJson :
                    new String[] {
                        "tokenm.json",
                        "token.json",
                        "peizhi.json",
                        "pan_config.json",
                        "wexfnwconfig.json",
                        "config_center.json"
                    }) {
                if (mergeVaultIntoJsonFile(new File(tvDir, canonicalJson), vault, true)) {
                    written++;
                }
            }
            String aliCred = vault.get("ali");
            if (isValidCredentialForDrive("ali", aliCred)) {
                if (mergeVaultIntoJsonFile(
                        new File(tvDir, "aliyun.json"),
                        java.util.Collections.singletonMap("ali", aliCred),
                        true)) {
                    written++;
                }
            }
            for (Map.Entry<String, String> entry : vault.entrySet()) {
                if (writePgCredentialFile(tvDir, entry.getKey(), entry.getValue())) {
                    written++;
                }
            }
        }

        // Non-destructively merge into existing unified JSON configs anywhere spiders placed them
        if (jsonSearchDirs != null) {
            for (File dir : jsonSearchDirs) {
                if (dir == null || !dir.isDirectory()) continue;
                sanitizeAndHarvestPgFiles(dir, null, null);
                for (String jsonName : UNIFIED_JSON_NAMES) {
                    File existing = new File(dir, jsonName);
                    if (existing.isFile() && existing.canWrite()) {
                        Map<String, String> targetVault = vault;
                        if ("aliyun.json".equalsIgnoreCase(jsonName)) {
                            String aliOnly = vault.get("ali");
                            if (!isValidCredentialForDrive("ali", aliOnly)) continue;
                            targetVault = java.util.Collections.singletonMap("ali", aliOnly);
                        }
                        if (mergeVaultIntoJsonFile(existing, targetVault, false)) {
                            written++;
                        }
                    }
                }
            }
        }
        return written;
    }

    private static boolean mergeVaultIntoJsonFile(
            File file, Map<String, String> vault, boolean createIfMissing) {
        if (file == null || vault == null || vault.isEmpty()) return false;
        if (!file.exists() && !createIfMissing) return false;
        JSONObject obj = null;
        if (file.isFile() && file.length() > 0 && file.length() < 512 * 1024) {
            String raw = stripJsonLineComments(readTextFile(file, 512 * 1024)).trim();
            if (raw.startsWith("{")) {
                try {
                    obj = new JSONObject(raw);
                } catch (Throwable ignored) {
                    return false;
                }
            } else if (!raw.isEmpty()) {
                // Do not overwrite non-JSON files
                return false;
            }
        }
        if (obj == null) {
            if (!createIfMissing) return false;
            obj = new JSONObject();
        }
        boolean modified;
        try {
            modified = enrichCredentialFields(obj, null, vault, 0, true);
            if (createIfMissing) {
                for (Map.Entry<String, String> entry : vault.entrySet()) {
                    if (!isValidCredentialForDrive(entry.getKey(), entry.getValue())) continue;
                    for (String alias : canonicalJsonKeysForDrive(entry.getKey())) {
                        if (!obj.has(alias) || obj.isNull(alias)) {
                            obj.put(alias, entry.getValue());
                            modified = true;
                        }
                    }
                }
            }
            if (vault.containsKey("uc_tv")) {
                String ucTvCred = vault.get("uc_tv");
                if (ucTvCred == null || ucTvCred.isEmpty()) {
                    for (String extraUcKey :
                            new String[] {"Wex_ucpan_device_id", "uc_refresh_token", "ucUt"}) {
                        if (obj.has(extraUcKey) && !obj.optString(extraUcKey, "").isEmpty()) {
                            obj.put(extraUcKey, "");
                            modified = true;
                        }
                    }
                } else if (isValidCredentialForDrive("uc_tv", ucTvCred)) {
                    String devId = extractUcTvField(ucTvCred, "device_id");
                    if (!devId.isEmpty()) {
                        if ((createIfMissing || obj.has("Wex_ucpan_device_id"))
                                && !devId.equals(obj.optString("Wex_ucpan_device_id", ""))) {
                            obj.put("Wex_ucpan_device_id", devId);
                            modified = true;
                        }
                        if ((createIfMissing || obj.has("ucUt"))
                                && !devId.equals(obj.optString("ucUt", ""))) {
                            obj.put("ucUt", devId);
                            modified = true;
                        }
                    }
                    String rt = extractUcTvField(ucTvCred, "refresh_token");
                    if (!rt.isEmpty()
                            && (createIfMissing || obj.has("uc_refresh_token"))
                            && !rt.equals(obj.optString("uc_refresh_token", ""))) {
                        obj.put("uc_refresh_token", rt);
                        modified = true;
                    }
                }
            }
            // Mirror username/password drives into split fields (token.json/tokenm.json) and
            // pipe-delimited auth fields (peizhi.json: tyAuth / p123Auth).
            String[][] splitDriveFields = {
                {"thunder", "thunder_username", "thunder_password"},
                {"pikpak", "pikpak_username", "pikpak_password"}
            };
            for (String[] spec : splitDriveFields) {
                if (!vault.containsKey(spec[0])) continue;
                String rawCred = vault.get(spec[0]);
                if (rawCred == null || rawCred.isEmpty()) {
                    if (obj.has(spec[1]) && !obj.optString(spec[1], "").isEmpty()) {
                        obj.put(spec[1], "");
                        modified = true;
                    }
                    if (obj.has(spec[2]) && !obj.optString(spec[2], "").isEmpty()) {
                        obj.put(spec[2], "");
                        modified = true;
                    }
                } else if (rawCred.trim().startsWith("{")) {
                    try {
                        JSONObject login = new JSONObject(rawCred.trim());
                        String u = login.optString("username", "").trim();
                        String p = login.optString("password", "").trim();
                        if (!u.isEmpty() && !p.isEmpty()) {
                            if ((createIfMissing || obj.has(spec[1]))
                                    && !u.equals(obj.optString(spec[1], ""))) {
                                obj.put(spec[1], u);
                                modified = true;
                            }
                            if ((createIfMissing || obj.has(spec[2]))
                                    && !p.equals(obj.optString(spec[2], ""))) {
                                obj.put(spec[2], p);
                                modified = true;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            String[][] pipeDriveFields = {{"189", "tyAuth"}, {"123", "p123Auth"}};
            for (String[] spec : pipeDriveFields) {
                if (!vault.containsKey(spec[0])) continue;
                String rawCred = vault.get(spec[0]);
                if (rawCred == null || rawCred.isEmpty()) {
                    if (obj.has(spec[1]) && !obj.optString(spec[1], "").isEmpty()) {
                        obj.put(spec[1], "");
                        modified = true;
                    }
                } else if (rawCred.trim().startsWith("{")) {
                    try {
                        JSONObject login = new JSONObject(rawCred.trim());
                        String u = login.optString("username", "").trim();
                        String p = login.optString("password", "").trim();
                        if (!u.isEmpty() && !p.isEmpty()) {
                            String pipe = u + "|" + p;
                            if ((createIfMissing || obj.has(spec[1]))
                                    && !pipe.equals(obj.optString(spec[1], ""))) {
                                obj.put(spec[1], pipe);
                                modified = true;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Exception malformed) {
            return false;
        }
        if (!modified && file.isFile()) return false;
        return writeTextIfChanged(file, obj.toString());
    }

    private static boolean hasCloudDriveAccount(Map<String, String> vault) {
        if (vault == null || vault.isEmpty()) return false;
        for (String dk : SUPPORTED_DRIVES) {
            if (!"bili".equals(dk) && isValidCredentialForDrive(dk, vault.get(dk))) return true;
        }
        return false;
    }

    private static boolean writeCloudDriveConfigFiles(File dir, Map<String, String> vault) {
        if (dir == null || !hasCloudDriveAccount(vault)) return false;
        boolean any = false;
        for (String name : new String[] {"cloud-drive.json", "Cloud-drive.txt"}) {
            File file = new File(dir, name);
            JSONObject obj = null;
            if (file.isFile() && file.length() > 0 && file.length() < 64 * 1024) {
                String raw = readTextFile(file, 64 * 1024).trim();
                if (raw.startsWith("{")) {
                    try {
                        obj = new JSONObject(raw);
                    } catch (Throwable ignored) {
                        obj = null;
                    }
                }
            }
            if (obj == null) obj = new JSONObject();
            boolean changed = false;
            try {
                String[][] pairs = {
                    {"quark", "quarkCookie"},
                    {"uc", "ucCookie"},
                    {"uc_tv", "ucToken"},
                    {"ali", "token"},
                    {"baidu", "baiduCookie"},
                    {"115", "cookie115"},
                    {"189", "tianyiCookie"},
                    {"139", "ydCookie"},
                    {"123", "pan123Cookie"},
                    {"pikpak", "pikpakCookie"},
                    {"thunder", "xunleiCookie"}
                };
                for (String[] pair : pairs) {
                    String val = vault.get(pair[0]);
                    if (isValidCredentialForDrive(pair[0], val)
                            && !val.equals(obj.optString(pair[1], ""))) {
                        obj.put(pair[1], val);
                        changed = true;
                    }
                }
            } catch (Throwable ignored) {
                continue;
            }
            if ((changed || !file.isFile()) && writeTextIfChanged(file, obj.toString())) {
                any = true;
            }
        }
        return any;
    }

    /**
     * Mirrors vaulted netdisk credentials into CatPaw Node runtime's {@code
     * files/catpaw/wexfnwconfig.json} (both nested {@code pan.<drive>.cookie} expected by {@code
     * host.cjs} and flat canonical aliases) so CatPaw bundles receive synced logins automatically.
     */
    static boolean mirrorToCatPawConfig(File filesDir, Map<String, String> vault) {
        if (filesDir == null || vault == null || vault.isEmpty()) return false;
        try {
            File catpawDir = new File(filesDir, "catpaw");
            if (!catpawDir.isDirectory() && !catpawDir.mkdirs()) return false;
            File cfgFile = new File(catpawDir, "wexfnwconfig.json");
            JSONObject root = null;
            if (cfgFile.isFile() && cfgFile.length() > 0 && cfgFile.length() < 512 * 1024) {
                String raw = readTextFile(cfgFile, 512 * 1024).trim();
                if (raw.startsWith("{")) {
                    try {
                        root = new JSONObject(raw);
                    } catch (Throwable ignored) {
                        root = null;
                    }
                }
            }
            if (root == null) root = new JSONObject();
            JSONObject pan = root.optJSONObject("pan");
            if (pan == null) {
                pan = new JSONObject();
                root.put("pan", pan);
            }
            boolean changed = enrichCredentialFields(root, null, vault, 0, true);
            String[][] panEntries = {
                {"quark", "quark", "cookie"},
                {"uc", "uc", "cookie"},
                {"uc_tv", "uc", "token"},
                {"baidu", "baidu", "cookie"},
                {"ali", "ali", "token"},
                {"115", "115", "cookie"},
                {"189", "tianyi", "cookie"},
                {"139", "yd", "cookie"},
                {"123", "pan123", "cookie"},
                {"pikpak", "pikpak", "cookie"},
                {"thunder", "xunlei", "cookie"},
                {"bili", "bili", "cookie"}
            };
            for (String[] entry : panEntries) {
                String cred = vault.get(entry[0]);
                if (!isValidCredentialForDrive(entry[0], cred)) continue;
                JSONObject slot = pan.optJSONObject(entry[1]);
                if (slot == null) {
                    slot = new JSONObject();
                    pan.put(entry[1], slot);
                }
                if (!cred.equals(slot.optString(entry[2], ""))) {
                    slot.put(entry[2], cred);
                    changed = true;
                }
                for (String alias : canonicalJsonKeysForDrive(entry[0])) {
                    if (!cred.equals(root.optString(alias, ""))) {
                        root.put(alias, cred);
                        changed = true;
                    }
                }
            }
            String ucTvCred = vault.get("uc_tv");
            if (isValidCredentialForDrive("uc_tv", ucTvCred)) {
                JSONObject ucSlot = pan.optJSONObject("uc");
                if (ucSlot == null) {
                    ucSlot = new JSONObject();
                    pan.put("uc", ucSlot);
                }
                String rt = extractUcTvField(ucTvCred, "refresh_token");
                String devId = extractUcTvField(ucTvCred, "device_id");
                if (!rt.isEmpty()) {
                    if (!rt.equals(root.optString("uc_refresh_token", ""))) {
                        root.put("uc_refresh_token", rt);
                        changed = true;
                    }
                    if (!rt.equals(ucSlot.optString("refresh_token", ""))) {
                        ucSlot.put("refresh_token", rt);
                        changed = true;
                    }
                }
                if (!devId.isEmpty()) {
                    if (!devId.equals(root.optString("Wex_ucpan_device_id", ""))) {
                        root.put("Wex_ucpan_device_id", devId);
                        changed = true;
                    }
                    if (!devId.equals(ucSlot.optString("device_id", ""))) {
                        ucSlot.put("device_id", devId);
                        changed = true;
                    }
                }
            }
            if (!changed && cfgFile.isFile()) {
                cfgFile.setLastModified(
                        Math.max(System.currentTimeMillis(), cfgFile.lastModified() + 1000L));
                return false;
            }
            boolean wrote = writeTextIfChanged(cfgFile, root.toString());
            if (cfgFile.isFile()) {
                cfgFile.setLastModified(
                        Math.max(System.currentTimeMillis(), cfgFile.lastModified() + 1000L));
            }
            return wrote;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void clearDriveFromCatPawConfig(File filesDir, String driveKey) {
        if (filesDir == null || driveKey == null || driveKey.isEmpty()) return;
        try {
            File cfgFile = new File(new File(filesDir, "catpaw"), "wexfnwconfig.json");
            if (!cfgFile.isFile() || cfgFile.length() <= 2 || cfgFile.length() > 512 * 1024) return;
            String raw = readTextFile(cfgFile, 512 * 1024).trim();
            if (!raw.startsWith("{")) return;
            JSONObject root = new JSONObject(raw);
            boolean changed = false;
            JSONObject pan = root.optJSONObject("pan");
            String[][] panEntries = {
                {"quark", "quark", "cookie"},
                {"uc", "uc", "cookie"},
                {"uc_tv", "uc", "token"},
                {"baidu", "baidu", "cookie"},
                {"ali", "ali", "token"},
                {"115", "115", "cookie"},
                {"189", "tianyi", "cookie"},
                {"139", "yd", "cookie"},
                {"123", "pan123", "cookie"},
                {"pikpak", "pikpak", "cookie"},
                {"thunder", "xunlei", "cookie"},
                {"bili", "bili", "cookie"}
            };
            for (String[] entry : panEntries) {
                if (!entry[0].equals(driveKey)) continue;
                if (pan != null) {
                    JSONObject slot = pan.optJSONObject(entry[1]);
                    if (slot != null && !slot.optString(entry[2], "").isEmpty()) {
                        slot.put(entry[2], "");
                        changed = true;
                    }
                }
            }
            for (String alias : canonicalJsonKeysForDrive(driveKey)) {
                if (root.has(alias) && !root.optString(alias, "").isEmpty()) {
                    root.put(alias, "");
                    changed = true;
                }
            }
            changed |=
                    enrichCredentialFields(
                            root, null, java.util.Collections.singletonMap(driveKey, ""), 0, true);
            if ("uc_tv".equals(driveKey)) {
                for (String extraUcKey :
                        new String[] {"Wex_ucpan_device_id", "uc_refresh_token", "ucUt"}) {
                    if (root.has(extraUcKey) && !root.optString(extraUcKey, "").isEmpty()) {
                        root.put(extraUcKey, "");
                        changed = true;
                    }
                }
                if (pan != null) {
                    JSONObject ucSlot = pan.optJSONObject("uc");
                    if (ucSlot != null) {
                        for (String slotKey :
                                new String[] {"token", "refresh_token", "device_id"}) {
                            if (ucSlot.has(slotKey) && !ucSlot.optString(slotKey, "").isEmpty()) {
                                ucSlot.put(slotKey, "");
                                changed = true;
                            }
                        }
                    }
                }
            } else if ("thunder".equals(driveKey)) {
                for (String k : new String[] {"thunder_username", "thunder_password"}) {
                    if (root.has(k) && !root.optString(k, "").isEmpty()) {
                        root.put(k, "");
                        changed = true;
                    }
                }
            } else if ("pikpak".equals(driveKey)) {
                for (String k : new String[] {"pikpak_username", "pikpak_password"}) {
                    if (root.has(k) && !root.optString(k, "").isEmpty()) {
                        root.put(k, "");
                        changed = true;
                    }
                }
            } else if ("189".equals(driveKey)
                    && root.has("tyAuth")
                    && !root.optString("tyAuth", "").isEmpty()) {
                root.put("tyAuth", "");
                changed = true;
            } else if ("123".equals(driveKey)
                    && root.has("p123Auth")
                    && !root.optString("p123Auth", "").isEmpty()) {
                root.put("p123Auth", "");
                changed = true;
            }
            if (changed) {
                writeTextIfChanged(cfgFile, root.toString());
                cfgFile.setLastModified(
                        Math.max(System.currentTimeMillis(), cfgFile.lastModified() + 1000L));
            }
        } catch (Throwable ignored) {
        }
    }

    static void clearDriveFromDrpyAndPythonCaches(File filesDir, String driveKey) {
        if (filesDir == null || driveKey == null || driveKey.isEmpty()) return;
        java.util.Set<String> extraKeys = new java.util.LinkedHashSet<>();
        extraKeys.add(driveKey);
        for (String alias : canonicalJsonKeysForDrive(driveKey)) extraKeys.add(alias);
        if ("uc_tv".equals(driveKey)) {
            extraKeys.add("Wex_ucpan_device_id");
            extraKeys.add("uc_refresh_token");
            extraKeys.add("ucUt");
        } else if ("thunder".equals(driveKey)) {
            extraKeys.add("thunder_username");
            extraKeys.add("thunder_password");
        } else if ("pikpak".equals(driveKey)) {
            extraKeys.add("pikpak_username");
            extraKeys.add("pikpak_password");
        } else if ("189".equals(driveKey)) {
            extraKeys.add("tyAuth");
        } else if ("123".equals(driveKey)) {
            extraKeys.add("p123Auth");
        }
        try {
            File pyShared = new File(new File(filesDir, "py-cache"), "shared_cookies.json");
            if (pyShared.isFile() && pyShared.length() > 2 && pyShared.length() <= 256 * 1024) {
                String raw = readTextFile(pyShared, 256 * 1024).trim();
                if (raw.startsWith("{")) {
                    JSONObject pyObj = new JSONObject(raw);
                    boolean dirty = false;
                    Iterator<String> it = pyObj.keys();
                    List<String> existing = new ArrayList<>();
                    while (it.hasNext()) existing.add(it.next());
                    for (String k : existing) {
                        if (extraKeys.contains(k) || driveKey.equals(driveForJsonOrPrefKey(k))) {
                            pyObj.remove(k);
                            dirty = true;
                        }
                    }
                    if (dirty) {
                        if (pyObj.length() == 0) deleteFileQuietly(pyShared);
                        else writeTextIfChanged(pyShared, pyObj.toString());
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            File drpyRoot = new File(new File(filesDir, "catpaw"), "drpy-state");
            File[] stateDirs = drpyRoot.isDirectory() ? drpyRoot.listFiles() : null;
            if (stateDirs == null) return;
            for (File sd : stateDirs) {
                if (sd == null || !sd.isDirectory()) continue;
                File localJson = new File(sd, "local.json");
                if (!localJson.isFile()
                        || localJson.length() <= 2
                        || localJson.length() > 256 * 1024) {
                    continue;
                }
                String raw = readTextFile(localJson, 256 * 1024).trim();
                if (!raw.startsWith("{")) continue;
                try {
                    JSONObject obj = new JSONObject(raw);
                    boolean dirty = false;
                    Iterator<String> it = obj.keys();
                    List<String> keys = new ArrayList<>();
                    while (it.hasNext()) keys.add(it.next());
                    for (String k : keys) {
                        if (extraKeys.contains(k) || driveKey.equals(driveForJsonOrPrefKey(k))) {
                            obj.remove(k);
                            dirty = true;
                        }
                    }
                    if (dirty) writeTextIfChanged(localJson, obj.toString());
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Mirrors vaulted credentials into existing DRPY Node worker {@code
     * files/catpaw/drpy-state/<id>/local.json} stores and native CPython {@code
     * files/py-cache/shared_cookies.json} so JS/DRPY/Python spiders read up-to-date logins.
     */
    static void mirrorToDrpyAndPythonCaches(File filesDir, Map<String, String> vault) {
        if (filesDir == null || vault == null || vault.isEmpty()) return;
        try {
            File pyCacheDir = new File(filesDir, "py-cache");
            if (pyCacheDir.isDirectory() || pyCacheDir.mkdirs()) {
                JSONObject pyObj = new JSONObject();
                for (Map.Entry<String, String> e : vault.entrySet()) {
                    if (!isValidCredentialForDrive(e.getKey(), e.getValue())) continue;
                    pyObj.put(e.getKey(), e.getValue());
                    for (String alias : canonicalJsonKeysForDrive(e.getKey())) {
                        pyObj.put(alias, e.getValue());
                    }
                }
                if (pyObj.length() > 0) {
                    writeTextIfChanged(
                            new File(pyCacheDir, "shared_cookies.json"), pyObj.toString());
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            File drpyRoot = new File(new File(filesDir, "catpaw"), "drpy-state");
            File[] stateDirs = drpyRoot.isDirectory() ? drpyRoot.listFiles() : null;
            if (stateDirs == null) return;
            for (File sd : stateDirs) {
                if (sd == null || !sd.isDirectory()) continue;
                File localJson = new File(sd, "local.json");
                if (!localJson.isFile()
                        || localJson.length() <= 2
                        || localJson.length() > 256 * 1024) {
                    continue;
                }
                String raw = readTextFile(localJson, 256 * 1024).trim();
                if (!raw.startsWith("{")) continue;
                try {
                    JSONObject obj = new JSONObject(raw);
                    boolean dirty = false;
                    Iterator<String> it = obj.keys();
                    List<String> keys = new ArrayList<>();
                    while (it.hasNext()) keys.add(it.next());
                    for (String k : keys) {
                        Object val = obj.opt(k);
                        if (!(val instanceof String)) continue;
                        String drive = driveForJsonOrPrefKey(k);
                        if (drive == null) continue;
                        String cred = vault.get(drive);
                        if (isValidCredentialForDrive(drive, cred)
                                && !cred.equals(((String) val).trim())) {
                            obj.put(k, cred);
                            dirty = true;
                        }
                    }
                    if (dirty) writeTextIfChanged(localJson, obj.toString());
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    static Object enrichExtObject(
            Object rawExt, String siteName, String siteApi, Map<String, String> vault) {
        if (rawExt == null || vault == null || vault.isEmpty()) return rawExt;
        if (rawExt instanceof String) {
            return enrichExtJson((String) rawExt, siteName, siteApi, vault);
        }
        if (rawExt instanceof JSONObject) {
            String enriched = enrichExtJson(rawExt.toString(), siteName, siteApi, vault);
            try {
                return new JSONObject(enriched);
            } catch (Throwable ignored) {
                return rawExt;
            }
        }
        return rawExt;
    }

    static boolean isCloudDriveEmptyTargetApi(String siteApi) {
        if (siteApi == null) return false;
        String low = siteApi.trim().toLowerCase(Locale.ROOT);
        if (low.endsWith("guard")) {
            low = low.substring(0, low.length() - 5);
        }
        return "csp_wogg".equals(low)
                || "csp_mydrive".equals(low)
                || "csp_mypan".equals(low)
                || "csp_mogg".equals(low)
                || "csp_muou".equals(low)
                || "csp_kuilei".equals(low)
                || "csp_shangzhen".equals(low)
                || "csp_mianfei".equals(low)
                || "csp_zhizhen".equals(low)
                || "csp_erxiao".equals(low)
                || "csp_ouge".equals(low)
                || PanSearchSupport.isPushOrPanSearchApi(siteApi);
    }

    static Object rewriteSiteExtForRuntime(
            Object rawExt,
            String siteName,
            String siteApi,
            Map<String, String> vault,
            int localProxyPort) {
        boolean isCloudDriveEmptyTarget = isCloudDriveEmptyTargetApi(siteApi);
        if (rawExt == null) {
            if (isCloudDriveEmptyTarget && localProxyPort > 0 && hasCloudDriveAccount(vault)) {
                rawExt = new JSONObject();
            } else {
                return null;
            }
        }
        if (vault == null || vault.isEmpty()) {
            // Even without cross-source vault approval, relocate explicit 9978 loopback /file/
            // pointers whenever LocalProxy had to bind a fallback port.
            if (localProxyPort <= 0 || localProxyPort == 9978) return rawExt;
            return rewriteLoopbackPortOnly(rawExt, localProxyPort);
        }
        Object enriched = enrichExtObject(rawExt, siteName, siteApi, vault);
        if (localProxyPort <= 0) return enriched;
        if (enriched instanceof String) {
            return rewriteExtStringForRuntime((String) enriched, siteApi, vault, localProxyPort);
        }
        if (enriched instanceof JSONObject) {
            String rewritten =
                    rewriteExtStringForRuntime(enriched.toString(), siteApi, vault, localProxyPort);
            try {
                return new JSONObject(rewritten);
            } catch (Throwable ignored) {
                return enriched;
            }
        }
        return enriched;
    }

    private static Object rewriteLoopbackPortOnly(Object rawExt, int localProxyPort) {
        if (rawExt instanceof String) {
            return rewriteLoopbackPortInString((String) rawExt, localProxyPort);
        }
        if (rawExt instanceof JSONObject) {
            String orig = rawExt.toString();
            String rewritten = rewriteLoopbackPortInString(orig, localProxyPort);
            if (orig.equals(rewritten)) return rawExt;
            try {
                return new JSONObject(rewritten);
            } catch (Throwable ignored) {
                return rawExt;
            }
        }
        return rawExt;
    }

    private static String rewriteLoopbackPortInString(String raw, int localProxyPort) {
        if (raw == null || localProxyPort <= 0 || localProxyPort == 9978) return raw;
        if (!raw.contains(":9978/file/")) return raw;
        return raw.replace(
                        "http://127.0.0.1:9978/file/",
                        "http://127.0.0.1:" + localProxyPort + "/file/")
                .replace(
                        "http://localhost:9978/file/",
                        "http://127.0.0.1:" + localProxyPort + "/file/");
    }

    private static String rewriteExtStringForRuntime(
            String raw, String siteApi, Map<String, String> vault, int localProxyPort) {
        if (raw == null || localProxyPort <= 0) return raw;
        String trimmed = raw.trim();
        boolean isCspSite = siteApi != null && siteApi.toLowerCase(Locale.ROOT).startsWith("csp_");
        boolean isCloudDriveEmptyTarget = isCloudDriveEmptyTargetApi(siteApi);
        boolean hasCloudDrive = hasCloudDriveAccount(vault);
        String cloudDriveUrl = "http://127.0.0.1:" + localProxyPort + "/file/TV/cloud-drive.json";
        if (trimmed.isEmpty()) {
            if (isCloudDriveEmptyTarget && hasCloudDrive) {
                try {
                    return new JSONObject().put("Cloud-drive", cloudDriveUrl).toString();
                } catch (Throwable ignored) {
                }
            }
            return raw;
        }
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            try {
                JSONObject obj = new JSONObject(trimmed);
                boolean changed = false;
                boolean hasCloudDriveField = false;
                Iterator<String> it = obj.keys();
                List<String> keys = new ArrayList<>();
                while (it.hasNext()) keys.add(it.next());
                for (String k : keys) {
                    Object v = obj.opt(k);
                    boolean cloudField = "Cloud-drive".equalsIgnoreCase(k);
                    if (cloudField) {
                        hasCloudDriveField = true;
                        if (hasCloudDrive) {
                            String existing = v instanceof String ? (String) v : "";
                            if (!cloudDriveUrl.equals(existing)) {
                                obj.put(k, cloudDriveUrl);
                                changed = true;
                            }
                        }
                        continue;
                    }
                    if (!(v instanceof String)) continue;
                    String s = (String) v;
                    boolean configPointerKey =
                            "commonConfig".equalsIgnoreCase(k)
                                    || "panConfig".equalsIgnoreCase(k)
                                    || "configUrl".equalsIgnoreCase(k)
                                    || "tokenUrl".equalsIgnoreCase(k);
                    if (!configPointerKey
                            && scriptStorageDrive(k, '\n') == null
                            && !isCredentialLikeKey(k)) continue;
                    String mapped = mapTokenPointerUrl(s, localProxyPort);
                    if (!s.equals(mapped)) {
                        obj.put(k, mapped);
                        changed = true;
                    }
                }
                if (isCspSite && hasCloudDrive && !hasCloudDriveField) {
                    obj.put("Cloud-drive", cloudDriveUrl);
                    changed = true;
                }
                return changed ? obj.toString() : raw;
            } catch (Throwable ignored) {
                return raw;
            }
        }
        if (trimmed.contains("$$$")) {
            String[] parts = trimmed.split("\\$\\$\\$", -1);
            boolean changed = false;
            for (int i = 0; i < parts.length; i++) {
                String mapped = mapTokenPointerUrl(parts[i], localProxyPort);
                if (!mapped.equals(parts[i])) {
                    parts[i] = mapped;
                    changed = true;
                }
            }
            if (!changed) return raw;
            StringBuilder sb = new StringBuilder(trimmed.length() + 16);
            for (int i = 0; i < parts.length; i++) {
                if (i > 0) sb.append("$$$");
                sb.append(parts[i]);
            }
            return sb.toString();
        }
        return mapTokenPointerUrl(trimmed, localProxyPort);
    }

    private static String mapTokenPointerUrl(String rawPointer, int localProxyPort) {
        if (rawPointer == null || localProxyPort <= 0) return rawPointer;
        String s = rawPointer.trim();
        String plusTail = "";
        int plusIdx = s.indexOf('+');
        if (plusIdx > 0) {
            String head = s.substring(0, plusIdx).toLowerCase(Locale.ROOT);
            if (head.endsWith("tokenm.json")
                    || head.endsWith("token.json")
                    || head.endsWith("peizhi.json")
                    || head.endsWith("pan_config.json")
                    || head.startsWith("http://127.0.0.1:9978/file/")
                    || head.startsWith("http://localhost:9978/file/")) {
                plusTail = s.substring(plusIdx);
                s = s.substring(0, plusIdx);
            }
        }
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://127.0.0.1:9978/file/")) {
            return "http://127.0.0.1:"
                    + localProxyPort
                    + "/file/"
                    + s.substring("http://127.0.0.1:9978/file/".length())
                    + plusTail;
        }
        if (lower.startsWith("http://localhost:9978/file/")) {
            return "http://127.0.0.1:"
                    + localProxyPort
                    + "/file/"
                    + s.substring("http://localhost:9978/file/".length())
                    + plusTail;
        }
        if (lower.startsWith("clan://localhost/tv/") || lower.startsWith("clan://tv/")) {
            String rel =
                    lower.startsWith("clan://localhost/tv/")
                            ? s.substring("clan://localhost/tv/".length())
                            : s.substring("clan://tv/".length());
            int rq = rel.indexOf('?');
            if (rq > 0) rel = rel.substring(0, rq);
            if (!rel.isEmpty() && !rel.contains("..")) {
                return "http://127.0.0.1:" + localProxyPort + "/file/TV/" + rel + plusTail;
            }
        }
        if (lower.startsWith("file:///sdcard/tv/")
                || lower.startsWith("file:///storage/emulated/0/tv/")) {
            String rel =
                    lower.startsWith("file:///sdcard/tv/")
                            ? s.substring("file:///sdcard/tv/".length())
                            : s.substring("file:///storage/emulated/0/tv/".length());
            int rq = rel.indexOf('?');
            if (rq > 0) rel = rel.substring(0, rq);
            if (!rel.isEmpty() && !rel.contains("..")) {
                return "http://127.0.0.1:" + localProxyPort + "/file/TV/" + rel + plusTail;
            }
        }
        String lowerNoQuery = lower;
        int qIdx = lower.indexOf('?');
        if (qIdx > 0) lowerNoQuery = lower.substring(0, qIdx);
        if (lowerNoQuery.endsWith("/tokenm.json")
                || lowerNoQuery.equals("tokenm.json")
                || lowerNoQuery.endsWith("/token.json")
                || lowerNoQuery.equals("token.json")
                || lowerNoQuery.endsWith("/peizhi.json")
                || lowerNoQuery.equals("peizhi.json")
                || lowerNoQuery.endsWith("/pan_config.json")
                || lowerNoQuery.equals("pan_config.json")) {
            String targetName =
                    lowerNoQuery.endsWith("pan_config.json")
                            ? "pan_config.json"
                            : lowerNoQuery.endsWith("peizhi.json")
                                    ? "peizhi.json"
                                    : lowerNoQuery.endsWith("token.json")
                                            ? "token.json"
                                            : "tokenm.json";
            return "http://127.0.0.1:" + localProxyPort + "/file/TV/" + targetName + plusTail;
        }
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            String remoteName = lowerNoQuery.substring(lowerNoQuery.lastIndexOf('/') + 1);
            String canonicalRemote = canonicalStandaloneCookieFile(remoteName);
            if (canonicalRemote != null) {
                return "http://127.0.0.1:"
                        + localProxyPort
                        + "/file/TV/"
                        + canonicalRemote
                        + plusTail;
            }
        }
        if (!lower.contains("://")
                && !lower.startsWith("/")
                && !lower.contains("..")
                && !lower.contains("\\")
                && !lower.contains("?")) {
            String name = lower.substring(lower.lastIndexOf('/') + 1);
            if (lower.equals(name)
                    || lower.equals("./" + name)
                    || lower.equals("tv/" + name)
                    || lower.equals("./tv/" + name)
                    || lower.equals("lib/" + name)
                    || lower.equals("./lib/" + name)) {
                for (String drive : SUPPORTED_DRIVES) {
                    for (String alias : writeTargetsForDrive(drive)) {
                        if (alias.equals(name)) {
                            return "http://127.0.0.1:"
                                    + localProxyPort
                                    + "/file/TV/"
                                    + alias
                                    + plusTail;
                        }
                    }
                }
            }
        }
        return rawPointer;
    }

    private static String canonicalStandaloneCookieFile(String lowerFileName) {
        if (lowerFileName == null || lowerFileName.isEmpty()) return null;
        switch (lowerFileName) {
            case "quark.txt":
            case "quark_cookie.txt":
            case "quark_cookie":
            case "kk.txt":
                return "quark.txt";
            case "uc.txt":
            case "uc_cookie.txt":
            case "uc_cookie":
                return "uc.txt";
            case "uc_token.txt":
            case "uctoken.txt":
            case "uc_tv_token.txt":
            case "uctv.txt":
                return "uc_token.txt";
            case "ali.txt":
            case "ali_token.txt":
            case "aliyun.txt":
            case "aliyundrive.txt":
                return "ali.txt";
            case "bd_cookie.txt":
            case "baidu_cookie.txt":
            case "baidu.txt":
                return "baidu.txt";
            case "115_cookie.txt":
            case "115.txt":
                return "115.txt";
            case "189.txt":
            case "tianyi.txt":
            case "cloud189.txt":
            case "tianyi_cookie.txt":
                return "189.txt";
            case "139.txt":
            case "ydyun.txt":
            case "yd_cookie.txt":
                return "139.txt";
            case "123.txt":
            case "pan123.txt":
            case "cloud123.txt":
            case "123_cookie.txt":
                return "123.txt";
            case "pikpak.txt":
            case "guangya.txt":
            case "pikpak_cookie.txt":
                return "pikpak.txt";
            case "thunder.txt":
            case "xunlei.txt":
            case "xunlei_cookie.txt":
                return "thunder.txt";
            case "bili.txt":
            case "bili_cookie.txt":
                return "bili.txt";
            default:
                return null;
        }
    }

    static String enrichExtJson(
            String rawExt, String siteName, String siteApi, Map<String, String> vault) {
        if (rawExt == null || vault == null || vault.isEmpty() || !rawExt.trim().startsWith("{")) {
            return rawExt;
        }
        try {
            JSONObject obj = new JSONObject(rawExt.trim());
            String provider = detectDriveHint(siteApi, "");
            if (provider == null) provider = detectDriveHint(siteName, "");
            return enrichCredentialFields(obj, provider, vault, 0, false) ? obj.toString() : rawExt;
        } catch (Exception invalid) {
            return rawExt;
        }
    }

    private static boolean enrichCredentialFields(
            JSONObject obj, String provider, Map<String, String> vault, int depth, boolean unified)
            throws Exception {
        if (depth > 6) return false;
        boolean changed = false;
        Iterator<String> fields = obj.keys();
        while (fields.hasNext()) {
            String field = fields.next();
            Object current = obj.opt(field);
            if (current instanceof JSONObject) {
                String declared = detectDriveHint(field, "");
                changed |=
                        enrichCredentialFields(
                                (JSONObject) current,
                                declared == null ? provider : declared,
                                vault,
                                depth + 1,
                                unified);
                continue;
            }
            if (!(current instanceof String) && !obj.isNull(field)) continue;
            String drive =
                    unified
                            ? unifiedFieldDrive(provider, field, depth)
                            : driveForStorageField(provider, field);
            if (drive == null) continue;
            String replacement = vault.get(drive);
            String old = obj.optString(field, "").trim();
            if (replacement == null) {
                // Scrub previously leaked spider-encrypted ciphertext blobs from unified JSONs,
                // and scrub old PC web cookies mistakenly mirrored into uc_token fields.
                if (unified
                        && isCookieHeaderDrive(drive)
                        && !old.isEmpty()
                        && !isCredentialPointer(old)
                        && old.indexOf('=') <= 0) {
                    obj.put(field, "");
                    changed = true;
                } else if (unified
                        && "uc_tv".equals(drive)
                        && !old.isEmpty()
                        && !isCredentialPointer(old)
                        && !old.startsWith("{")
                        && (old.toLowerCase(Locale.ROOT).contains("__pus=")
                                || old.toLowerCase(Locale.ROOT).contains("__puus="))) {
                    obj.put(field, "");
                    changed = true;
                }
                continue;
            }
            if (!replacement.isEmpty() && !isValidCredentialForDrive(drive, replacement)) continue;
            if (isCredentialPointer(old) || old.equals(replacement)) continue;
            obj.put(field, replacement);
            changed = true;
        }
        return changed;
    }

    private static String unifiedFieldDrive(String provider, String field, int depth) {
        if (depth == 0
                && provider == null
                && ("token".equals(field) || "refresh_token".equals(field))) {
            return "ali";
        }
        return driveForStorageField(provider, field);
    }

    private static String driveForStorageField(String provider, String field) {
        String key = field.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "");
        switch (key) {
            case "cookie":
            case "cookies":
            case "ck":
                return ("ali".equals(provider) || "uc_tv".equals(provider)) ? null : provider;
            case "token":
            case "refreshtoken":
            case "accesstoken":
                return ("ali".equals(provider) || "uc_tv".equals(provider)) ? provider : null;
            default:
                return isCredentialLikeKey(field) || key.endsWith("ck")
                        ? driveForJsonOrPrefKey(field)
                        : null;
        }
    }

    private static boolean hasStableSubSuffix(String key) {
        if (key == null) return false;
        String trimmed = key.trim();
        int sep = trimmed.lastIndexOf("::");
        if (sep <= 0 || sep + 10 != trimmed.length()) return false;
        for (int i = sep + 2; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) {
                return false;
            }
        }
        return true;
    }

    private static String grantKey(Cms.Config config, Cms.Site site) {
        String origin = config.origin == null ? "" : config.origin;
        if (origin.startsWith("multi-tv:") && hasStableSubSuffix(site.key)) {
            origin = "multi-tv";
        }
        return "share_"
                + sha256(
                        origin
                                + "\n"
                                + site.key
                                + "\n"
                                + site.api
                                + "\n"
                                + site.primaryJar(config)
                                + "\n"
                                + site.ext);
    }

    private static volatile String lastPanMirrorFingerprint = "";

    static boolean isPanAutoGrantSite(Cms.Site site) {
        return PanSearchHub.isManagedSite(site)
                || PanSearchSupport.isPushSite(site)
                || PanSearchSupport.isPanSearchSite(site);
    }

    static boolean hasSitesNeedingSyncConfirmation(Context ctx, Cms.Config config) {
        if (ctx == null || config == null || config.sites == null || config.sites.isEmpty()) {
            return false;
        }
        Map<String, String> vault = readVaultMap(ctx);
        if (vault.isEmpty()) return false;
        try {
            SharedPreferences prefs =
                    ctx.getApplicationContext()
                            .getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE);
            Map<String, ?> snapshot = prefs.getAll();
            Map<String, String> vaultShas = new LinkedHashMap<>();
            for (Map.Entry<String, String> e : vault.entrySet()) {
                vaultShas.put(e.getKey(), sha256(e.getValue()));
            }
            for (Cms.Site site : config.sites) {
                if (site == null || isPanAutoGrantSite(site)) continue;
                Object rawGrant = snapshot.get(grantKey(config, site));
                if (!(rawGrant instanceof String)) return true;
                JSONObject grant = new JSONObject((String) rawGrant);
                for (Map.Entry<String, String> ve : vaultShas.entrySet()) {
                    if (!ve.getValue().equals(grant.optString(ve.getKey(), ""))) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    static Map<String, String> approvedCredentials(Context ctx, Cms.Config config, Cms.Site site) {
        if (ctx != null && isPanAutoGrantSite(site)) {
            return readVaultMap(ctx);
        }
        Map<String, String> approved = new LinkedHashMap<>();
        if (config == null || site == null) return approved;
        try {
            SharedPreferences prefs =
                    ctx.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE);
            String key = grantKey(config, site);
            Map<String, ?> snapshot = prefs.getAll();
            Object approval = snapshot.get(key);
            if (!(approval instanceof String)) return approved;
            JSONObject fingerprints = new JSONObject((String) approval);
            for (String drive : SUPPORTED_DRIVES) {
                Object raw = snapshot.get(KEY_CRED_PREFIX + drive);
                String value = raw instanceof String ? ((String) raw).trim() : "";
                if (isValidCredentialForDrive(drive, value)
                        && sha256(value).equals(fingerprints.optString(drive))) {
                    approved.put(drive, value);
                }
            }
        } catch (Exception ignored) {
        }
        return approved;
    }

    /**
     * Ensures vaulted netdisk cookies are mirrored into runtime files ({@code files/TV/*.txt},
     * {@code cloud-drive.json}, {@code tokenm.json}, {@code DuoDuo/.*}, {@code NewWexFnw}, CatPaw,
     * and DRPY/Python caches) whenever a pan-search or {@code push_agent} spider runs, so newly
     * scanned drives (UC, Baidu, Ali, 115, 189, 139, 123, Thunder, PikPak) work immediately in
     * PanSearch without requiring a separate manual sync click.
     */
    static void ensureVaultMirrorsForPanSearch(Context ctx, Map<String, String> vault) {
        if (ctx == null || vault == null || vault.isEmpty()) return;
        Context app = ctx.getApplicationContext();
        if (app == null) app = ctx;
        StringBuilder sig = new StringBuilder();
        for (String drive : SUPPORTED_DRIVES) {
            String v = vault.get(drive);
            if (v != null && !v.isEmpty()) {
                sig.append(drive).append('=').append(sha256(v)).append(';');
            }
        }
        String fp = sig.toString();
        if (fp.isEmpty() || fp.equals(lastPanMirrorFingerprint)) return;
        synchronized (SYNC_LOCK) {
            if (fp.equals(lastPanMirrorFingerprint)) return;
            try {
                List<File> primaryDirs = buildPrimaryTvDirs(app);
                List<File> secondaryDirs = buildSecondaryWriteDirs(app);
                List<File> harvestDirs = buildHarvestDirs(app);
                mirrorVaultToDirectories(vault, primaryDirs, secondaryDirs, harvestDirs);
                mirrorVaultToPanDirs(vault, buildPanCacheDirs(app));
                mirrorToWexPreferences(app, vault);
                mirrorToExistingSpiderSharedPrefs(app, listSpiderPrefXmlFiles(app), vault);
                if (app.getFilesDir() != null) {
                    mirrorToCatPawConfig(app.getFilesDir(), vault);
                    mirrorToDrpyAndPythonCaches(app.getFilesDir(), vault);
                }
                lastPanMirrorFingerprint = fp;
            } catch (Throwable err) {
                AppLog.w("NetdiskCookieSync", "PanSearch runtime vault mirror failed", err);
            }
        }
    }

    static Object approvedExt(Context ctx, Cms.Config config, Cms.Site site) {
        Map<String, String> approved = approvedCredentials(ctx, config, site);
        if (ctx != null && !approved.isEmpty() && isPanAutoGrantSite(site)) {
            ensureVaultMirrorsForPanSearch(ctx, approved);
        }
        return rewriteSiteExtForRuntime(site.ext, site.name, site.api, approved, ProxyAddress.port);
    }

    static Object panFileExt(Context ctx, Object original, Map<String, String> approved) {
        if (approved.isEmpty() || ProxyAddress.port <= 0 || ctx.getFilesDir() == null)
            return original;
        try {
            String raw = original == null ? "" : original.toString().trim();
            JSONObject copy = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
            File dir = new File(ctx.getFilesDir(), "TV");
            String[][] fields = {
                {"quark", "quark"},
                {"uc", "uc"},
                {"uc_tv", "uc_token"},
                {"baidu", "baidu"},
                {"ali", "ali"},
                {"115", "115"},
                {"189", "tianyi"},
                {"139", "yidong"},
                {"123", "p123"},
                {"thunder", "xunlei"},
                {"pikpak", "pikpak"}
            };
            for (String[] field : fields) {
                String drive = field[0];
                String value = approved.get(drive);
                if (!acceptsPanPlaybackLogin(drive, value)) continue;
                String file = writeTargetsForDrive(drive)[0];
                if (!value.equals(readTextFile(new File(dir, file), 64 * 1024).trim())) continue;
                copy.put(field[1], "http://127.0.0.1:" + ProxyAddress.port + "/file/TV/" + file);
            }
            return copy;
        } catch (Exception invalid) {
            return original;
        }
    }

    static boolean acceptsPanPlaybackLogin(String drive, String value) {
        if (acceptsPanLogin(drive, value)) return true;
        if (value == null || value.isEmpty() || !isValidCredentialForDrive(drive, value)) {
            return false;
        }
        if ("quark".equals(drive) || "uc".equals(drive)) {
            return java.util.regex.Pattern.compile("(?:^|;\\s*)__puus=[^;\\s]+")
                    .matcher(value)
                    .find();
        }
        if ("baidu".equals(drive)) {
            return java.util.regex.Pattern.compile("(?:^|;\\s*)BDUSS=[^;\\s]+")
                    .matcher(value)
                    .find();
        }
        return "ali".equals(drive)
                || "uc_tv".equals(drive)
                || "115".equals(drive)
                || "139".equals(drive)
                || "189".equals(drive)
                || "123".equals(drive)
                || "thunder".equals(drive)
                || "pikpak".equals(drive);
    }

    private static boolean acceptsPanLogin(String drive, String value) {
        if (value == null || value.isEmpty()) return false;
        if ("quark".equals(drive) || "uc".equals(drive)) {
            return java.util.regex.Pattern.compile("(?:^|;\\s*)__pus=[^;\\s]+")
                    .matcher(value)
                    .find();
        }
        if ("baidu".equals(drive)) {
            return java.util.regex.Pattern.compile("(?:^|;\\s*)BDUSS=[^;\\s]+")
                            .matcher(value)
                            .find()
                    && java.util.regex.Pattern.compile("(?:^|;\\s*)STOKEN=[^;\\s]+")
                            .matcher(value)
                            .find();
        }
        try {
            JSONObject login = new JSONObject(value);
            return login.opt("username") instanceof String
                    && !login.getString("username").isEmpty()
                    && login.opt("password") instanceof String
                    && !login.getString("password").isEmpty();
        } catch (Exception invalid) {
            return false;
        }
    }

    static String readScriptCredential(
            Map<String, String> approved, String key, char separator, String local) {
        if (approved.isEmpty() || isCredentialPointer(local.trim())) return local;
        String drive = scriptStorageDrive(key, separator);
        if (drive == null || isValidCredentialForDrive(drive, local)) return local;
        String credential = approved.get(drive);
        return credential == null ? local : credential;
    }

    private static String scriptStorageDrive(String key, char separator) {
        int split = key.lastIndexOf(separator);
        String scope = split > 0 ? key.substring(0, split) : "";
        String field = split > 0 ? key.substring(split + 1) : key;
        return driveForStorageField(detectDriveHint(scope, ""), field);
    }

    private static boolean isCredentialPointer(String value) {
        return value.startsWith("http://")
                || value.startsWith("https://")
                || value.startsWith("file:")
                || value.startsWith("clan:")
                || value.startsWith("/")
                || value.startsWith("./")
                || value.startsWith("../");
    }

    private static String detectDriveHint(String siteName, String siteApi) {
        String api = siteApi == null ? "" : siteApi.trim();
        String combined =
                (siteName == null ? "" : siteName)
                        + " "
                        + (api.startsWith("csp_") ? api.substring(4) : "");
        String lower = combined.toLowerCase(Locale.ROOT);
        if (lower.contains("uc_tv")
                || lower.contains("uctv")
                || lower.contains("uctoken")
                || lower.contains("uc_token")
                || lower.contains("双端加速")) {
            return "uc_tv";
        }
        String[][] aliases = {
            {"quark", "quark", "kuake", "夸克", "夸父"},
            {"uc", "ucpan", "uc4k", "ucdrive", "ucsearch", "优汐", "优视网盘", "神马网盘"},
            {"pikpak", "pikpak", "guangya", "光鸭", "光雅", "派克"},
            {"ali", "alipan", "aliyun", "alydrive", "阿里", "阿狸", "阿盘"},
            {"baidu", "baidu", "百度", "嘟嘟"},
            {"115", "115"},
            {"189", "189", "天翼"},
            {"139", "139", "移动云", "移动网盘", "和彩云"},
            {"123", "123"},
            {"thunder", "thunder", "xunlei", "迅雷"},
            {"bili", "bilibili", "哔哩"}
        };
        String found = null;
        for (String[] names : aliases) {
            boolean matches =
                    java.util.regex.Pattern.compile("(?<![a-z0-9])" + names[0] + "(?![a-z0-9])")
                            .matcher(lower)
                            .find();
            for (int i = 1; !matches && i < names.length; i++) matches = lower.contains(names[i]);
            if (!matches) continue;
            if (found != null) return null;
            found = names[0];
        }
        return found;
    }

    private static void addUniqueDir(List<File> list, File dir) {
        if (dir == null) return;
        for (File existing : list) {
            if (existing.equals(dir)) return;
        }
        list.add(dir);
    }

    private static List<File> buildPrimaryTvDirs(Context ctx) {
        List<File> out = new ArrayList<>();
        if (ctx.getFilesDir() != null) addUniqueDir(out, new File(ctx.getFilesDir(), "TV"));
        File extFiles = ctx.getExternalFilesDir(null);
        if (extFiles != null) addUniqueDir(out, new File(extFiles, "TV"));
        if (ctx.getCacheDir() != null) addUniqueDir(out, new File(ctx.getCacheDir(), "TV"));
        try {
            File extTv = new File(Environment.getExternalStorageDirectory(), "TV");
            if (extTv.isDirectory() && extTv.canWrite()) {
                addUniqueDir(out, extTv);
            } else {
                File extRoot = Environment.getExternalStorageDirectory();
                if (extRoot != null && extRoot.canWrite()) {
                    addUniqueDir(out, extTv);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    static boolean isWexStorageDir(File dir) {
        if (dir == null) return false;
        String name = dir.getName();
        return "AiWex".equalsIgnoreCase(name)
                || "wex".equalsIgnoreCase(name)
                || "wexfnw".equalsIgnoreCase(name);
    }

    private static List<File> buildSecondaryWriteDirs(Context ctx) {
        List<File> out = new ArrayList<>();
        if (ctx.getFilesDir() != null) {
            addUniqueDir(out, ctx.getFilesDir());
            for (String sub : new String[] {"tvfan", "fatcat", "AiWex", "TVBox", "TVData/cookie"}) {
                addUniqueDir(out, new File(ctx.getFilesDir(), sub));
            }
            for (String sub :
                    new String[] {
                        "tv", "tv_config", "wex", "Wex", "aiwex", "wexfnw", "pan", "pg"
                    }) {
                File d = new File(ctx.getFilesDir(), sub);
                if (d.isDirectory()) addUniqueDir(out, d);
            }
        }
        File extFiles = ctx.getExternalFilesDir(null);
        if (extFiles != null) {
            addUniqueDir(out, new File(extFiles, "TVBox"));
        }
        if (ctx.getCacheDir() != null) {
            for (String sub : new String[] {"tv", "wex", "AiWex"}) {
                File d = new File(ctx.getCacheDir(), sub);
                if (d.isDirectory()) addUniqueDir(out, d);
            }
        }
        try {
            File extRoot = Environment.getExternalStorageDirectory();
            if (extRoot != null) {
                File extTvBox = new File(extRoot, "TVBox");
                if ((extTvBox.isDirectory() && extTvBox.canWrite()) || extRoot.canWrite()) {
                    addUniqueDir(out, extTvBox);
                }
                File tvDataRoot = new File(extRoot, "TVData");
                File tvDataCookie = new File(tvDataRoot, "cookie");
                if ((tvDataCookie.isDirectory() && tvDataCookie.canWrite())
                        || (tvDataRoot.isDirectory() && tvDataRoot.canWrite())) {
                    addUniqueDir(out, tvDataCookie);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static List<File> buildHarvestDirs(Context ctx) {
        List<File> dirs = new ArrayList<>();
        File[] roots = {
            ctx.getFilesDir(),
            ctx.getCacheDir(),
            ctx.getExternalFilesDir(null),
            ctx.getExternalCacheDir(),
            new File(Environment.getExternalStorageDirectory(), "TV"),
            new File(Environment.getExternalStorageDirectory(), "TVBox"),
            new File(Environment.getExternalStorageDirectory(), "TVData/cookie"),
            new File(Environment.getExternalStorageDirectory(), "tvbox/TV"),
            new File(Environment.getExternalStorageDirectory(), "Download/TV")
        };
        String[] subs = {
            "TV", "tv", "TVBox", "tv_config", "tvfan", "fatcat", "AiWex", "aiwex", "Wex", "wex",
            "wexfnw", "pan", "pg", "ok", "cfg", "config", "token", "cookie", "drive", "catvod",
            "box"
        };
        for (File r : roots) {
            if (r == null || !r.isDirectory()) continue;
            addUniqueDir(dirs, r);
            for (String sub : subs) {
                File s = new File(r, sub);
                if (s.isDirectory()) addUniqueDir(dirs, s);
            }
        }
        return dirs;
    }

    private static List<File> listSpiderPrefXmlFiles(Context ctx) {
        List<File> xmls = new ArrayList<>();
        try {
            File dataDir = ctx.getFilesDir() != null ? ctx.getFilesDir().getParentFile() : null;
            if (dataDir == null) return xmls;
            File spDir = new File(dataDir, "shared_prefs");
            File[] files = spDir.isDirectory() ? spDir.listFiles() : null;
            if (files != null) {
                for (File f : files) {
                    if (f != null && f.isFile() && f.getName().endsWith(".xml")) {
                        if (!isExcludedAppPrefName(f.getName())) {
                            xmls.add(f);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return xmls;
    }

    private static void mirrorToScriptSites(
            Context ctx, Cms.Config config, Map<String, String> vault) {
        if (config == null) return;
        for (Cms.Site site : config.sites) {
            if (site == null || site.key == null || site.key.isEmpty() || !JsEngine.eligible(site))
                continue;
            String digest = sha256(site.key);
            updateScriptStorage(
                    ctx.getSharedPreferences("js-source-" + digest, Context.MODE_PRIVATE),
                    '\n',
                    vault,
                    true);
            updateScriptStorage(
                    ctx.getSharedPreferences(
                            "wvjs-source-" + digest.substring(0, 16), Context.MODE_PRIVATE),
                    ':',
                    vault,
                    true);
        }
    }

    private static void updateScriptStorage(
            SharedPreferences prefs,
            char separator,
            Map<String, String> vault,
            boolean addCanonical) {
        SharedPreferences.Editor editor = prefs.edit();
        boolean changed = false;
        for (Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
            if (!(entry.getValue() instanceof String)) continue;
            String key = entry.getKey();
            String old = (String) entry.getValue();
            String drive = scriptStorageDrive(key, separator);
            if (!vault.containsKey(drive)) continue;
            String replacement = vault.get(drive);
            if (replacement.isEmpty()) {
                editor.remove(key);
            } else if (!isCredentialPointer(old.trim()) && !replacement.equals(old)) {
                editor.putString(key, replacement);
            } else continue;
            changed = true;
        }
        if (addCanonical) {
            for (Map.Entry<String, String> entry : vault.entrySet()) {
                String drive = entry.getKey();
                String canonical =
                        drive
                                + separator
                                + (("ali".equals(drive) || "uc_tv".equals(drive))
                                        ? "token"
                                        : "cookie");
                if (!prefs.contains(canonical)) {
                    editor.putString(canonical, entry.getValue());
                    changed = true;
                }
            }
        }
        if (changed) editor.apply();
    }

    private static void mirrorToExistingSpiderSharedPrefs(
            Context ctx, List<File> prefXmlFiles, Map<String, String> vault) {
        if (ctx == null || vault == null || vault.isEmpty()) return;
        java.util.Set<String> prefNames = new java.util.LinkedHashSet<>();
        if (prefXmlFiles != null) {
            for (File xf : prefXmlFiles) {
                String fileName = xf.getName();
                if (!fileName.endsWith(".xml") || isExcludedAppPrefName(fileName)) continue;
                prefNames.add(fileName.substring(0, fileName.length() - 4));
            }
        }
        for (String observed : observedPluginPrefNames()) {
            if (observed != null && !observed.isEmpty() && !isExcludedAppPrefName(observed)) {
                prefNames.add(observed);
            }
        }
        for (String prefName : prefNames) {
            try {
                SharedPreferences sp = ctx.getSharedPreferences(prefName, Context.MODE_PRIVATE);
                Map<String, ?> all = sp.getAll();
                java.util.Set<String> observedKeys = observedPluginPrefKeys(prefName);
                if ((all == null || all.isEmpty()) && observedKeys.isEmpty()) continue;
                SharedPreferences.Editor ed = sp.edit();
                boolean dirty = false;
                if (all != null) {
                    for (Map.Entry<String, ?> kv : all.entrySet()) {
                        if (!(kv.getValue() instanceof String)) continue;
                        String key = kv.getKey();
                        String drive = driveForJsonOrPrefKey(key);
                        if (drive != null && isCredentialLikeKey(key)) {
                            String cred = vault.get(drive);
                            String existingVal = ((String) kv.getValue()).trim();
                            if (isValidCredentialForDrive(drive, cred)
                                    && !existingVal.startsWith("http://127.0.0.1")) {
                                if (existingVal.startsWith("{") && existingVal.endsWith("}")) {
                                    try {
                                        JSONObject obj = new JSONObject(existingVal);
                                        if (enrichCredentialFields(
                                                obj,
                                                drive,
                                                java.util.Collections.singletonMap(drive, cred),
                                                0,
                                                true)) {
                                            ed.putString(key, obj.toString());
                                            dirty = true;
                                        }
                                    } catch (Throwable ignored) {
                                    }
                                    continue;
                                }
                                if (isCookieHeaderDrive(drive)
                                        && !existingVal.isEmpty()
                                        && existingVal.indexOf('=') <= 0) {
                                    // Never overwrite an encoded/encrypted spider-private cookie
                                    // blob.
                                    continue;
                                }
                                if (!cred.equals(existingVal)) {
                                    ed.putString(key, cred);
                                    dirty = true;
                                }
                            }
                        }
                    }
                }
                for (String key : observedKeys) {
                    if (all != null && all.containsKey(key)) continue;
                    String drive = driveForJsonOrPrefKey(key);
                    if (drive != null && isCredentialLikeKey(key)) {
                        String cred = vault.get(drive);
                        if (isValidCredentialForDrive(drive, cred)) {
                            ed.putString(key, cred);
                            dirty = true;
                        }
                    }
                }
                if (dirty) ed.apply();
            } catch (Throwable ignored) {
            }
        }
    }

    private static Map<String, Long> confirmedRevisions(Context ctx) {
        Map<String, ?> snapshot =
                ctx.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE).getAll();
        Map<String, Long> revisions = new LinkedHashMap<>();
        for (String drive : SUPPORTED_DRIVES) {
            Object value = snapshot.get(KEY_TS_PREFIX + drive);
            revisions.put(drive, value instanceof Long ? (Long) value : 0L);
        }
        return revisions;
    }

    private static SyncSummary syncAllSources(
            Context ctx, Cms.Config config, Map<String, Long> confirmed) {
        if (ctx == null) return new SyncSummary(0);
        Context app = ctx.getApplicationContext();
        synchronized (SYNC_LOCK) {
            SharedPreferences prefs =
                    app.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE);
            List<File> harvestDirs = buildHarvestDirs(app);
            List<File> spiderXmls = listSpiderPrefXmlFiles(app);
            Map<String, Long> diskTimes = new LinkedHashMap<>();
            Map<String, String> diskBest = harvestDirectorySet(harvestDirs, spiderXmls, diskTimes);
            List<String> siteGrants = new ArrayList<>();
            if (config != null && config.sites != null) {
                for (Cms.Site site : config.sites)
                    if (site != null) siteGrants.add(grantKey(config, site));
            }

            Map<String, String> vault = new LinkedHashMap<>();
            Map<String, Long> revisions = new LinkedHashMap<>();
            boolean changedDuringHarvest = false;
            synchronized (VAULT_LOCK) {
                SharedPreferences.Editor edit = prefs.edit();
                for (String drive : SUPPORTED_DRIVES) {
                    String stored = prefs.getString(KEY_CRED_PREFIX + drive, "");
                    long revision = prefs.getLong(KEY_TS_PREFIX + drive, 0L);
                    boolean unchanged = confirmed.get(drive) == revision;
                    String disk = diskBest.get(drive);
                    if (!unchanged) {
                        // This confirmation predates the replacement account. Its new owner
                        // must confirm sharing before we grant or copy that credential.
                        changedDuringHarvest = true;
                        if (isValidCredentialForDrive(drive, disk)) {
                            edit.putString(KEY_MIRROR_PREFIX + drive, sha256(disk));
                        }
                        continue;
                    }
                    Long diskTime = diskTimes.get(drive);
                    // A delayed worker or an older mirrored file cannot supersede an interactive
                    // save/clear, and a bare mirrored uc_refresh_token must never downgrade a
                    // richer canonical uc_tv JSON bundle for the same refresh_token. However, if
                    // the vault holds a downgraded bare uc_tv refresh_token and disk holds the
                    // same refresh_token paired with its original device_id, upgrade in-place.
                    boolean ucTvRicherSameRt =
                            "uc_tv".equals(drive)
                                    && isValidCredentialForDrive(drive, disk)
                                    && isRedundantUcTvDowngrade(disk, stored);
                    if (isValidCredentialForDrive(drive, disk)
                            && !disk.equals(stored)
                            && !("uc_tv".equals(drive) && isRedundantUcTvDowngrade(stored, disk))
                            && (ucTvRicherSameRt
                                    || (diskTime != null
                                            && diskTime > revision
                                            && !sha256(disk)
                                                    .equals(
                                                            prefs.getString(
                                                                    KEY_MIRROR_PREFIX + drive,
                                                                    ""))))) {
                        stored = disk;
                        revision = nextRevision(prefs, drive);
                        edit.putString(KEY_CRED_PREFIX + drive, disk)
                                .putLong(KEY_TS_PREFIX + drive, revision);
                    }
                    if (isValidCredentialForDrive(drive, stored)) {
                        vault.put(drive, stored.trim());
                        revisions.put(drive, revision);
                    }
                }
                edit.apply();
            }
            if (vault.isEmpty()) return new SyncSummary(0, changedDuringHarvest);
            mirrorVaultToDirectories(
                    vault, buildPrimaryTvDirs(app), buildSecondaryWriteDirs(app), harvestDirs);
            mirrorVaultToPanDirs(vault, buildPanCacheDirs(app));
            mirrorToWexPreferences(app, vault);
            mirrorToExistingSpiderSharedPrefs(app, spiderXmls, vault);
            mirrorToScriptSites(app, config, vault);
            mirrorToCatPawConfig(app.getFilesDir(), vault);
            mirrorToDrpyAndPythonCaches(app.getFilesDir(), vault);

            JSONObject fingerprints = new JSONObject();
            synchronized (VAULT_LOCK) {
                SharedPreferences.Editor grants = prefs.edit();
                for (Map.Entry<String, String> entry : vault.entrySet()) {
                    String drive = entry.getKey();
                    String fingerprint = sha256(entry.getValue());
                    grants.putString(KEY_MIRROR_PREFIX + drive, fingerprint);
                    if (prefs.getLong(KEY_TS_PREFIX + drive, 0L) != revisions.get(drive)) continue;
                    try {
                        fingerprints.put(drive, fingerprint);
                    } catch (Exception invalid) {
                        throw new IllegalStateException("无法保存同步授权", invalid);
                    }
                }
                for (String site : siteGrants) {
                    JSONObject grant;
                    try {
                        grant = new JSONObject(prefs.getString(site, "{}"));
                    } catch (Exception invalid) {
                        grant = new JSONObject();
                    }
                    for (String drive : SUPPORTED_DRIVES) {
                        long expected =
                                revisions.containsKey(drive)
                                        ? revisions.get(drive)
                                        : confirmed.get(drive);
                        if (prefs.getLong(KEY_TS_PREFIX + drive, 0L) != expected) continue;
                        if (!fingerprints.has(drive)) grant.remove(drive);
                        else {
                            try {
                                grant.put(drive, fingerprints.getString(drive));
                            } catch (Exception invalid) {
                                throw new IllegalStateException("无法保存同步授权", invalid);
                            }
                        }
                    }
                    grants.putString(site, grant.toString());
                }
                grants.apply();
            }
            return new SyncSummary(
                    fingerprints.length(),
                    changedDuringHarvest || fingerprints.length() < vault.size());
        }
    }

    static void confirmSyncAllSources(MainActivity a) {
        if (a == null || a.isFinishing()) return;
        Cms.Config confirmedConfig = a.config;
        Cms.Site center = AccountPanel.findConfigCenterSite(a);
        new AppDialog.Builder(a)
                .setTitle("同步网盘登录到全部源？")
                .setMessage("每家网盘会选用一个已保存的登录，并可能覆盖其他片源原有的不同账号。" + "如果你想保留各片源的账号，请取消。")
                .setNegativeButton("取消", null)
                .setPositiveButton(
                        "确认同步", (dialog, which) -> syncAllSourcesAsync(a, confirmedConfig, center))
                .setDefaultFocusButton(DialogInterface.BUTTON_NEGATIVE)
                .show();
    }

    private static void syncAllSourcesAsync(
            MainActivity a, Cms.Config confirmedConfig, Cms.Site center) {
        if (a == null || a.isFinishing() || a.worker == null) return;
        // This is the positive button callback. Snapshot before queueing any work.
        final Map<String, Long> confirmed = confirmedRevisions(a);
        final List<String> remembered = AccountPanel.scopedPanLogins(a, center);
        try {
            a.worker.execute(
                    () -> {
                        try {
                            if (a.isFinishing() || a.config != confirmedConfig) {
                                a.ui.post(() -> a.toast("片源配置已切换，请重新确认同步"));
                                return;
                            }
                            if (ProxyAddress.port <= 0 && confirmedConfig != null) {
                                try {
                                    SourceController.ensureProxy(a, confirmedConfig);
                                } catch (Throwable ignored) {
                                }
                            }
                            remembered.retainAll(AccountPanel.scopedPanLogins(a, center));
                            if (center != null && confirmedConfig != null) {
                                // The user explicitly chose to sync this config. Harvest verified
                                // Pan records (when remembered) and any live FTY Guard credentials
                                // from the active config center engine before mirroring outward.
                                try {
                                    SourceEngine engine = a.engine(center);
                                    if (a.config == confirmedConfig
                                            && AccountPanel.findConfigCenterSite(a) == center) {
                                        if (!remembered.isEmpty()
                                                && AccountPanel.isVerifiedPanEngine(engine)) {
                                            restoreLegacyPanLogins(a, remembered, confirmed);
                                        }
                                        restoreFtyCenterLogins(a, engine, confirmed);
                                    }
                                } catch (Exception unavailable) {
                                    // Other already-saved accounts can still be shared.
                                }
                            }
                            if (a.config != confirmedConfig
                                    || AccountPanel.findConfigCenterSite(a) != center) {
                                a.ui.post(() -> a.toast("片源配置已切换，请重新确认同步"));
                                return;
                            }
                            final SyncSummary summary =
                                    syncAllSources(a, confirmedConfig, confirmed);
                            final Map<String, String> vault = readVaultMap(a);
                            remembered.removeAll(vault.keySet());
                            for (String drive : vault.keySet()) {
                                AccountPanel.promoteGlobalVaultLogin(a, drive);
                            }

                            final int evictedCount =
                                    summary.driveCount > 0
                                            ? SourceController.evictIdleVodEnginesForCookieSync(a)
                                            : 0;
                            a.ui.post(
                                    () -> {
                                        if (a.isFinishing()) return;
                                        AccountPanel.notifyLiveRefreshIfShowing();
                                        if (summary.accountChanged) {
                                            a.toast("同步期间网盘登录已变化，请再次确认同步");
                                        } else if (summary.driveCount <= 0) {
                                            a.toast(
                                                    remembered.isEmpty()
                                                            ? "没有可同步的网盘凭据，请在账号页扫码或填写凭据"
                                                            : "当前源显示已登录，但尚无可同步的凭据，请重新扫码或填写凭据");
                                        } else {
                                            a.toast(
                                                    "已同步 "
                                                            + summary.driveCount
                                                            + " 个网盘登录，适配的线路将读取新凭据"
                                                            + (remembered.isEmpty()
                                                                    ? ""
                                                                    : "；部分账号未取得可同步凭据")
                                                            + (evictedCount > 0
                                                                    ? "（已刷新 "
                                                                            + evictedCount
                                                                            + " 个缓存引擎）"
                                                                    : ""));
                                        }
                                    });
                        } catch (Throwable err) {
                            AppLog.w("NetdiskCookieSync", "Cross-source cookie sync failed", err);
                            a.ui.post(
                                    () -> {
                                        if (!a.isFinishing()) {
                                            a.toast("同步失败：" + a.message(err));
                                        }
                                    });
                        }
                    });
        } catch (Throwable ignored) {
        }
    }

    private static void restoreLegacyPanLogins(
            MainActivity a, List<String> scopedDrives, Map<String, Long> confirmed) {
        SharedPreferences prefs = a.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE);
        for (String drive : scopedDrives) {
            long revision;
            synchronized (VAULT_LOCK) {
                if (isValidCredentialForDrive(drive, prefs.getString(KEY_CRED_PREFIX + drive, "")))
                    continue;
                revision = prefs.getLong(KEY_TS_PREFIX + drive, 0L);
                if (confirmed.get(drive) != revision) continue;
            }
            String login;
            synchronized (SYNC_LOCK) {
                // A purge clears the vault before removing its matching on-disk account.
                // Do not inspect the plugin record between those two steps.
                login = panQrCookie(drive);
            }
            if (!login.isEmpty()) {
                long restored = storeLogin(a, prefs, drive, login, revision);
                // Admit only the exact write made by this confirmation, never a later save.
                if (restored >= 0L) confirmed.put(drive, restored);
            }
        }
    }

    static boolean isVerifiedQuarkHarvestPairing(String webSource, String ticketSource) {
        if (webSource == null || ticketSource == null) return false;
        String ws = webSource.trim();
        String ts = ticketSource.trim();
        if (ws.isEmpty() || ts.isEmpty() || !ws.equals(ts)) return false;
        return "live_singleton".equals(ws)
                || "ticket_exchange".equals(ws)
                || (ws.startsWith("file:") && ws.length() > "file:".length())
                || (ws.startsWith("pref:") && ws.length() > "pref:".length());
    }

    static boolean shouldUpdateExistingQuarkTicket(
            String existingTicket,
            String existingSha,
            String expectedSha,
            String existingSource,
            String incomingTicket,
            String incomingSource) {
        if (!isValidQuarkTicketFormat(incomingTicket)) return false;
        String curTk = existingTicket == null ? "" : existingTicket.trim();
        String curSha = existingSha == null ? "" : existingSha.trim();
        String expSha = expectedSha == null ? "" : expectedSha.trim();
        String curSrc = existingSource == null ? "" : existingSource.trim();
        String incTk = incomingTicket.trim();
        String incSrc = incomingSource == null ? "" : incomingSource.trim();
        if (curTk.isEmpty() || expSha.isEmpty() || !expSha.equals(curSha)) {
            return true;
        }
        if (incTk.equals(curTk)) {
            return curSrc.isEmpty() && !incSrc.isEmpty();
        }
        // Protect a direct QR-verified ticket from being overwritten by passive file/pref copies.
        if ("direct_qr".equals(curSrc)
                && (incSrc.startsWith("file:") || incSrc.startsWith("pref:"))) {
            return false;
        }
        return true;
    }

    private static void invokePersistHarvestedQuarkTicket(
            Class<?> harvesterCls,
            Context appCtx,
            String webCookie,
            String mobileTicket,
            String source) {
        if (harvesterCls == null || appCtx == null) return;
        try {
            harvesterCls
                    .getDeclaredMethod(
                            "persistHarvestedQuarkTicket",
                            Context.class,
                            String.class,
                            String.class,
                            String.class)
                    .invoke(null, appCtx, webCookie, mobileTicket, source);
            return;
        } catch (NoSuchMethodException fallbackToLegacy3Arg) {
        } catch (Throwable ignored) {
            return;
        }
        try {
            harvesterCls
                    .getDeclaredMethod(
                            "persistHarvestedQuarkTicket",
                            Context.class,
                            String.class,
                            String.class)
                    .invoke(null, appCtx, webCookie, mobileTicket);
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings("unchecked")
    private static void restoreFtyCenterLogins(
            MainActivity a, SourceEngine centerEngine, Map<String, Long> confirmed) {
        if (a == null || centerEngine == null || confirmed == null) return;
        Map<String, String> harvested = null;
        String quarkMobileTicket = "";
        String quarkTicketSource = "";
        Class<?> harvesterCls = null;
        try {
            harvesterCls = Class.forName("com.pilipala.marcomovie.TvFtyCredentialHarvester");
            Object detailed =
                    harvesterCls
                            .getDeclaredMethod("harvestDetailed", Context.class, SourceEngine.class)
                            .invoke(null, a.getApplicationContext(), centerEngine);
            if (detailed != null) {
                Object credsObj = detailed.getClass().getDeclaredField("credentials").get(detailed);
                if (credsObj instanceof Map) {
                    harvested = (Map<String, String>) credsObj;
                }
                Object ticketObj =
                        detailed.getClass().getDeclaredField("quarkMobileTicket").get(detailed);
                if (ticketObj instanceof String) {
                    quarkMobileTicket = ((String) ticketObj).trim();
                }
                // Defense-in-depth: independently verify same-record/exchange provenance whenever
                // the HarvestResult exposes source fields so unknown or cross-storage tickets are
                // never persisted or allowed to overwrite an existing trusted ticket.
                boolean hasProvenanceFields = false;
                String harvestedWebSrc = "";
                String harvestedTkSrc = "";
                try {
                    java.lang.reflect.Field wsField =
                            detailed.getClass().getDeclaredField("quarkWebSource");
                    java.lang.reflect.Field tsField =
                            detailed.getClass().getDeclaredField("quarkTicketSource");
                    hasProvenanceFields = true;
                    Object wsObj = wsField.get(detailed);
                    Object tsObj = tsField.get(detailed);
                    if (wsObj instanceof String) harvestedWebSrc = ((String) wsObj).trim();
                    if (tsObj instanceof String) harvestedTkSrc = ((String) tsObj).trim();
                } catch (NoSuchFieldException ignored) {
                }
                if (hasProvenanceFields) {
                    if (isVerifiedQuarkHarvestPairing(harvestedWebSrc, harvestedTkSrc)) {
                        quarkTicketSource = harvestedTkSrc;
                    } else {
                        quarkMobileTicket = "";
                        quarkTicketSource = "";
                    }
                } else if (isValidQuarkTicketFormat(quarkMobileTicket)) {
                    quarkTicketSource = "verified_sync";
                }
            }
        } catch (Throwable unavailable) {
            return;
        }
        SharedPreferences prefs = a.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE);
        if (harvested != null && !harvested.isEmpty()) {
            for (Map.Entry<String, String> entry : harvested.entrySet()) {
                String drive = entry.getKey();
                String value = normalizeCredentialValue(drive, entry.getValue());
                if (drive == null || value.isEmpty() || !confirmed.containsKey(drive)) continue;
                long revision;
                boolean upgradeIncompleteUc = false;
                boolean updateQuarkPairedTicket = false;
                synchronized (VAULT_LOCK) {
                    String existing = prefs.getString(KEY_CRED_PREFIX + drive, "");
                    revision = prefs.getLong(KEY_TS_PREFIX + drive, 0L);
                    if (confirmed.get(drive) != revision) continue;
                    if (isValidCredentialForDrive(drive, existing)) {
                        if ("uc".equals(drive)
                                && !existing.toLowerCase(Locale.ROOT).contains("__puus=")
                                && value.toLowerCase(Locale.ROOT).contains("__puus=")) {
                            upgradeIncompleteUc = true;
                        } else if ("quark".equals(drive)
                                && existing.trim().equals(value)
                                && isValidQuarkTicketFormat(quarkMobileTicket)
                                && !quarkTicketSource.isEmpty()) {
                            String curSha = prefs.getString(KEY_QUARK_ST_COOKIE_SHA, "");
                            String curTicket = prefs.getString(KEY_QUARK_ST_VAL, "").trim();
                            String curSource = prefs.getString(KEY_QUARK_ST_SOURCE, "").trim();
                            String expectedSha = sha256HexLower(value);
                            if (shouldUpdateExistingQuarkTicket(
                                    curTicket,
                                    curSha,
                                    expectedSha,
                                    curSource,
                                    quarkMobileTicket,
                                    quarkTicketSource)) {
                                updateQuarkPairedTicket = true;
                            } else {
                                continue;
                            }
                        } else {
                            continue;
                        }
                    }
                }
                if (updateQuarkPairedTicket) {
                    if (harvesterCls != null) {
                        synchronized (VAULT_LOCK) {
                            if (prefs.getLong(KEY_TS_PREFIX + "quark", 0L) == revision
                                    && value.equals(
                                            prefs.getString(KEY_CRED_PREFIX + "quark", "")
                                                    .trim())) {
                                invokePersistHarvestedQuarkTicket(
                                        harvesterCls,
                                        a.getApplicationContext(),
                                        value,
                                        quarkMobileTicket.trim(),
                                        quarkTicketSource);
                            }
                        }
                    }
                    continue;
                }
                long restored =
                        upgradeIncompleteUc
                                ? upgradeLoginAtRevision(a, prefs, drive, value, revision)
                                : storeLogin(a, prefs, drive, value, revision);
                if (restored >= 0L) {
                    confirmed.put(drive, restored);
                    if ("quark".equals(drive)
                            && isValidQuarkTicketFormat(quarkMobileTicket)
                            && !quarkTicketSource.isEmpty()
                            && harvesterCls != null) {
                        synchronized (VAULT_LOCK) {
                            if (prefs.getLong(KEY_TS_PREFIX + "quark", 0L) == restored
                                    && value.equals(
                                            prefs.getString(KEY_CRED_PREFIX + "quark", "")
                                                    .trim())) {
                                invokePersistHarvestedQuarkTicket(
                                        harvesterCls,
                                        a.getApplicationContext(),
                                        value,
                                        quarkMobileTicket.trim(),
                                        quarkTicketSource);
                            }
                        }
                    }
                }
            }
        }
        // Also upgrade an already-vaulted __pus-only UC cookie (e.g., from an earlier sync) to
        // include __puus so CatPaw/Wex/PG/Pan UC spiders work without requiring a re-scan.
        if (harvesterCls != null && confirmed.containsKey("uc")) {
            String existingUc;
            long ucRev;
            synchronized (VAULT_LOCK) {
                existingUc = prefs.getString(KEY_CRED_PREFIX + "uc", "").trim();
                ucRev = prefs.getLong(KEY_TS_PREFIX + "uc", 0L);
            }
            if (confirmed.get("uc") == ucRev
                    && !existingUc.isEmpty()
                    && existingUc.toLowerCase(Locale.ROOT).contains("__pus=")
                    && !existingUc.toLowerCase(Locale.ROOT).contains("__puus=")) {
                try {
                    Object warmedObj =
                            harvesterCls
                                    .getDeclaredMethod("warmUcCookieIfMissingPuus", String.class)
                                    .invoke(null, existingUc);
                    String warmed =
                            warmedObj instanceof String
                                    ? normalizeCredentialValue("uc", (String) warmedObj)
                                    : "";
                    if (!warmed.isEmpty() && warmed.toLowerCase(Locale.ROOT).contains("__puus=")) {
                        long upgraded = upgradeLoginAtRevision(a, prefs, "uc", warmed, ucRev);
                        if (upgraded >= 0L) confirmed.put("uc", upgraded);
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static long upgradeLoginAtRevision(
            MainActivity a,
            SharedPreferences prefs,
            String drive,
            String value,
            long expectedRevision) {
        long revision;
        synchronized (VAULT_LOCK) {
            if (prefs.getLong(KEY_TS_PREFIX + drive, 0L) != expectedRevision) return -1L;
            SharedPreferences.Editor edit = prefs.edit();
            revision = nextRevision(prefs, drive);
            edit.putString(KEY_CRED_PREFIX + drive, value)
                    .putLong(KEY_TS_PREFIX + drive, revision)
                    .apply();
        }
        a.ui.post(() -> AccountPanel.markDriveLoggedIn(a, drive, hasVaultCredential(a, drive)));
        return revision;
    }

    private static long storeLogin(
            MainActivity a, SharedPreferences prefs, String drive, String value, Long ifEmptyAt) {
        return storeLogin(a, prefs, drive, value, ifEmptyAt, "");
    }

    private static long storeLogin(
            MainActivity a,
            SharedPreferences prefs,
            String drive,
            String value,
            Long ifEmptyAt,
            String pairedQuarkTicket) {
        long revision;
        boolean clearQuarkMem = false;
        synchronized (VAULT_LOCK) {
            String stored = prefs.getString(KEY_CRED_PREFIX + drive, "");
            if (ifEmptyAt != null
                    && (isValidCredentialForDrive(drive, stored)
                            || prefs.getLong(KEY_TS_PREFIX + drive, 0L) != ifEmptyAt)) return -1L;
            SharedPreferences.Editor edit = prefs.edit();
            if (!value.equals(stored)) {
                revokeDriveGrants(prefs, edit, drive);
                if ("quark".equals(drive)) {
                    edit.remove(KEY_QUARK_ST_VAL)
                            .remove(KEY_QUARK_ST_COOKIE_SHA)
                            .remove(KEY_QUARK_ST_SOURCE)
                            .remove(KEY_QUARK_ST_REJ_CSHA)
                            .remove(KEY_QUARK_ST_REJ_DIGESTS);
                    clearQuarkMem = true;
                }
            }
            if ("quark".equals(drive) && isValidQuarkTicketFormat(pairedQuarkTicket)) {
                String sha = sha256HexLower(value);
                if (!sha.isEmpty()) {
                    String cleanTk = pairedQuarkTicket.trim();
                    edit.putString(KEY_QUARK_ST_COOKIE_SHA, sha)
                            .putString(KEY_QUARK_ST_VAL, cleanTk)
                            .putString(KEY_QUARK_ST_SOURCE, "direct_qr");
                    // Remove any prior persisted rejection marker for this freshly saved ticket.
                    String rejCsha = prefs.getString(KEY_QUARK_ST_REJ_CSHA, "").trim();
                    if (sha.equals(rejCsha)) {
                        String tkSha = sha256HexLower(cleanTk);
                        String rawRej = prefs.getString(KEY_QUARK_ST_REJ_DIGESTS, "").trim();
                        if (!rawRej.isEmpty() && !tkSha.isEmpty()) {
                            StringBuilder kept = new StringBuilder();
                            long nowMs = System.currentTimeMillis();
                            for (String item : rawRej.split(",")) {
                                String t = item.trim();
                                int at = t.indexOf('@');
                                if (at <= 0 || at >= t.length() - 1) continue;
                                String d = t.substring(0, at).trim();
                                if (tkSha.equals(d)) continue;
                                try {
                                    if (Long.parseLong(t.substring(at + 1).trim()) > nowMs) {
                                        if (kept.length() > 0) kept.append(',');
                                        kept.append(t);
                                    }
                                } catch (NumberFormatException ignored) {
                                }
                            }
                            if (kept.length() == 0) {
                                edit.remove(KEY_QUARK_ST_REJ_CSHA).remove(KEY_QUARK_ST_REJ_DIGESTS);
                            } else {
                                edit.putString(KEY_QUARK_ST_REJ_DIGESTS, kept.toString());
                            }
                        }
                    }
                }
            }
            revision = nextRevision(prefs, drive);
            edit.putString(KEY_CRED_PREFIX + drive, value)
                    .putLong(KEY_TS_PREFIX + drive, revision)
                    .apply();
        }
        if (clearQuarkMem) {
            clearQuarkRestoredAccountsReflectively();
        } else if ("quark".equals(drive) && isValidQuarkTicketFormat(pairedQuarkTicket)) {
            clearQuarkRejectedTicketReflectively(value, pairedQuarkTicket);
        }
        a.ui.post(() -> AccountPanel.markDriveLoggedIn(a, drive, hasVaultCredential(a, drive)));
        return revision;
    }

    private static final java.util.concurrent.atomic.AtomicLong CREDENTIAL_MUTATION_EPOCH =
            new java.util.concurrent.atomic.AtomicLong(0L);

    static long credentialMutationEpoch() {
        return CREDENTIAL_MUTATION_EPOCH.get();
    }

    static boolean saveDirectDriveCredential(MainActivity a, String driveKey, String rawCred) {
        return saveDirectDriveCredential(a, driveKey, rawCred, "");
    }

    static boolean saveDirectDriveCredential(
            MainActivity a, String driveKey, String rawCred, String pairedQuarkTicket) {
        if (a == null || driveKey == null) return false;
        String drive = driveKey.trim().toLowerCase(Locale.ROOT);
        if (!java.util.Arrays.asList(SUPPORTED_DRIVES).contains(drive)) return false;
        String login = normalizeCredentialValue(drive, rawCred);
        if (login.isEmpty()) return false;
        boolean saved =
                storeLogin(
                                a,
                                a.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE),
                                drive,
                                login,
                                null,
                                "quark".equals(drive) ? pairedQuarkTicket : "")
                        >= 0L;
        if (saved) {
            CREDENTIAL_MUTATION_EPOCH.incrementAndGet();
            lastPanMirrorFingerprint = "";
        }
        return saved;
    }

    /**
     * Rotates an existing drive credential in-place (such as Aliyun Drive refresh-token rotation)
     * while preserving all previously granted sites' authorization fingerprints and refreshing
     * runtime mirrors.
     */
    static boolean rotateDirectDriveCredential(MainActivity a, String driveKey, String rawCred) {
        if (a == null || driveKey == null) return false;
        String drive = driveKey.trim().toLowerCase(Locale.ROOT);
        if (!java.util.Arrays.asList(SUPPORTED_DRIVES).contains(drive)) return false;
        String login = normalizeCredentialValue(drive, rawCred);
        if (login.isEmpty()) return false;
        SharedPreferences prefs = a.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE);
        boolean changed = false;
        synchronized (VAULT_LOCK) {
            String stored = prefs.getString(KEY_CRED_PREFIX + drive, "");
            if (login.equals(stored)) return true;
            String oldSha = stored.isEmpty() ? "" : sha256(stored);
            String newSha = sha256(login);
            SharedPreferences.Editor edit = prefs.edit();
            long revision = nextRevision(prefs, drive);
            edit.putString(KEY_CRED_PREFIX + drive, login)
                    .putLong(KEY_TS_PREFIX + drive, revision)
                    .putString(KEY_MIRROR_PREFIX + drive, newSha);
            Map<String, ?> all = prefs.getAll();
            for (Map.Entry<String, ?> e : all.entrySet()) {
                String k = e.getKey();
                if (k == null || !k.startsWith("share_") || !(e.getValue() instanceof String)) {
                    continue;
                }
                try {
                    JSONObject grant = new JSONObject((String) e.getValue());
                    if (grant.has(drive)
                            && (oldSha.isEmpty() || oldSha.equals(grant.optString(drive)))) {
                        grant.put(drive, newSha);
                        edit.putString(k, grant.toString());
                    }
                } catch (Throwable ignored) {
                }
            }
            edit.apply();
            changed = true;
        }
        if (changed) {
            CREDENTIAL_MUTATION_EPOCH.incrementAndGet();
            lastPanMirrorFingerprint = "";
            mirrorVaultToRuntimeCachesAsync(a);
        }
        return changed;
    }

    /**
     * Asynchronously mirrors the latest vaulted credentials into runtime files ({@code files/TV/},
     * {@code DuoDuo/}, {@code cloud-drive.json}, CatPaw/DRPY/Python caches) and evicts idle VOD
     * engines so interactive QR logins take effect immediately in PanSearch and push playback.
     */
    static void mirrorVaultToRuntimeCachesAsync(final MainActivity a) {
        if (a == null || a.isFinishing() || a.worker == null) return;
        a.worker.execute(
                () -> {
                    try {
                        Map<String, String> vault = readVaultMap(a);
                        if (vault.isEmpty()) return;
                        lastPanMirrorFingerprint = "";
                        ensureVaultMirrorsForPanSearch(a, vault);
                        SourceController.evictIdleVodEnginesForCookieSync(a);
                    } catch (Throwable err) {
                        AppLog.w("NetdiskCookieSync", "Async runtime cache mirror failed", err);
                    }
                });
    }

    static void purgeDriveCredentialsEverywhere(
            final MainActivity a, final String driveKey, final Runnable onDone) {
        if (a == null || a.isFinishing() || driveKey == null || driveKey.trim().isEmpty()) return;
        final String dk = driveKey.trim().toLowerCase(Locale.ROOT);
        if (a.worker == null) return;
        a.worker.execute(
                () -> {
                    try {
                        Context app = a.getApplicationContext();
                        synchronized (SYNC_LOCK) {
                            String outgoing = clearDriveFromVault(app, dk);
                            clearMatchingPanCache(app, dk, outgoing);
                            List<File> allDirs = new ArrayList<>();
                            for (File d : buildPrimaryTvDirs(app)) addUniqueDir(allDirs, d);
                            for (File d : buildSecondaryWriteDirs(app)) addUniqueDir(allDirs, d);
                            for (File d : buildHarvestDirs(app)) addUniqueDir(allDirs, d);
                            if (app.getFilesDir() != null) {
                                addUniqueDir(allDirs, new File(app.getFilesDir(), "PG"));
                            }
                            File extFilesDir = app.getExternalFilesDir(null);
                            if (extFilesDir != null) {
                                addUniqueDir(allDirs, new File(extFilesDir, "PG"));
                                addUniqueDir(allDirs, new File(extFilesDir, "AiWex"));
                            }
                            try {
                                File extRoot = Environment.getExternalStorageDirectory();
                                if (extRoot != null) {
                                    for (String sub :
                                            new String[] {"PG", "AiWex", "tvfan", "fatcat"}) {
                                        File sd = new File(extRoot, sub);
                                        if (sd.isDirectory()) addUniqueDir(allDirs, sd);
                                    }
                                }
                            } catch (Throwable ignored) {
                            }

                            String[] exact = exactFilesForDrive(dk);
                            String[] targets = writeTargetsForDrive(dk);
                            String[] pgNames = allPgCacheFilesForDrive(dk);
                            Map<String, String> removing =
                                    java.util.Collections.singletonMap(dk, "");

                            for (File dir : allDirs) {
                                if (dir == null || !dir.isDirectory()) continue;
                                for (String n : exact) {
                                    deleteFileQuietly(new File(dir, n));
                                }
                                for (String n : targets) {
                                    deleteFileQuietly(new File(dir, n));
                                }
                                for (String pgName : pgNames) {
                                    deleteFileQuietly(new File(dir, pgName));
                                }
                                for (String jName : UNIFIED_JSON_NAMES) {
                                    mergeVaultIntoJsonFile(new File(dir, jName), removing, false);
                                }
                                if ("uc_tv".equals(dk)) {
                                    deleteFileQuietly(new File(dir, "uc_machine_code.txt"));
                                }
                            }

                            if ("baidu".equals(dk) && app.getFilesDir() != null) {
                                deleteFileQuietly(new File(app.getFilesDir(), "mybd_cookie"));
                            }
                            clearDriveFromCatPawConfig(app.getFilesDir(), dk);
                            clearDriveFromDrpyAndPythonCaches(app.getFilesDir(), dk);
                            clearDriveKeysFromSpiderPrefs(app, dk);
                            clearDriveKeysFromScriptPrefs(app, a.config, dk);
                            CREDENTIAL_MUTATION_EPOCH.incrementAndGet();
                        }
                        SourceController.evictIdleVodEnginesForCookieSync(a);
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing()) return;
                                    boolean replaced = hasVaultCredential(a, dk);
                                    AccountPanel.markDriveLoggedIn(a, dk, replaced);
                                    a.toast(replaced ? "已清除旧登录，已保留新保存的账号" : "已清除该网盘登录凭据");
                                    if (onDone != null) onDone.run();
                                });
                    } catch (Throwable err) {
                        AppLog.w("NetdiskCookieSync", "Purge drive credential failed: " + dk, err);
                    }
                });
    }

    private static void clearMatchingPanCache(Context ctx, String drive, String outgoing) {
        String fileName = panCacheFileNameForDrive(drive);
        if (fileName == null) return;
        List<File> panDirs = buildPanCacheDirs(ctx);
        if (panDirs.isEmpty()) {
            try {
                File extRoot = Environment.getExternalStorageDirectory();
                if (extRoot != null) panDirs.add(new File(extRoot, "DuoDuo"));
            } catch (Throwable ignored) {
            }
        }
        if (outgoing == null || outgoing.isEmpty()) {
            for (File dir : panDirs) {
                deleteFileQuietly(new File(dir, fileName));
            }
            return;
        }
        for (File dir : panDirs) {
            clearSinglePanCacheFile(new File(dir, fileName), drive, outgoing);
        }
    }

    private static void clearSinglePanCacheFile(File file, String drive, String outgoing) {
        if (file == null || !file.isFile()) return;
        try {
            JSONObject record = new JSONObject(readTextFile(file, 64 * 1024));
            JSONObject user = "189".equals(drive) ? record : record.getJSONObject("user");
            if (outgoing.equals(user.optString("cookie"))
                    || outgoing.equals(user.optString("token"))) deleteFileQuietly(file);
            else if (outgoing.startsWith("{")) {
                JSONObject login = new JSONObject(outgoing);
                if (!user.optString("username").isEmpty()
                        && user.optString("username").equals(login.optString("username"))
                        && !user.optString("password").isEmpty()
                        && user.optString("password").equals(login.optString("password"))) {
                    deleteFileQuietly(file);
                }
            } else if ("baidu".equals(drive)) {
                String bduss = user.optString("bduss", "").trim();
                if (bduss.isEmpty() && user.optJSONObject("cookies") != null) {
                    bduss = user.getJSONObject("cookies").optString("BDUSS", "").trim();
                }
                if (!bduss.isEmpty()) {
                    for (String part : outgoing.split(";")) {
                        if (part.trim().equals("BDUSS=" + bduss)) {
                            deleteFileQuietly(file);
                            break;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            // Other plugin versions may own a different account record at this path.
        }
    }

    private static void deleteFileQuietly(File f) {
        if (f == null || !f.isFile()) return;
        try {
            f.delete();
        } catch (Throwable ignored) {
        }
    }

    private static final String[][] WEX_PREF_KEYS = {
        {"quark", "Wex_quark_cookie"},
        {"uc", "Wex_uc_cookie"},
        {"uc_tv", "Wex_ucpan_token"},
        {"ali", "Wex_ali_token"},
        {"baidu", "Wex_baidu_cookie"},
        {"115", "Wex_115_cookie"},
        {"189", "Wex_tianyi_cookie"},
        {"139", "Wex_ydyun_cookie"},
        {"123", "Wex_pan123_cookie"},
        {"thunder", "Wex_xunlei_cookie"},
        {"pikpak", "Wex_pikpak_cookie"},
        {"bili", "Wex_bili_cookie"}
    };

    private static void mirrorToSingleWexPrefStore(
            Context ctx,
            String prefName,
            Map<String, String> vault,
            boolean includeCanonicalAliases) {
        try {
            SharedPreferences prefs = ctx.getSharedPreferences(prefName, Context.MODE_PRIVATE);
            if (prefs == null) return;
            SharedPreferences.Editor ed = prefs.edit();
            boolean dirty = false;
            for (String[] pair : WEX_PREF_KEYS) {
                String cred = vault.get(pair[0]);
                if (!isValidCredentialForDrive(pair[0], cred)) continue;
                String current = prefs.getString(pair[1], "");
                if (!cred.equals(current)) {
                    ed.putString(pair[1], cred);
                    dirty = true;
                }
                if (includeCanonicalAliases) {
                    for (String alias : canonicalJsonKeysForDrive(pair[0])) {
                        if (!cred.equals(prefs.getString(alias, ""))) {
                            ed.putString(alias, cred);
                            dirty = true;
                        }
                    }
                }
            }
            String ucTvCred = vault.get("uc_tv");
            if (isValidCredentialForDrive("uc_tv", ucTvCred)) {
                String devId = extractUcTvField(ucTvCred, "device_id");
                if (!devId.isEmpty() && !devId.equals(prefs.getString("Wex_ucpan_device_id", ""))) {
                    ed.putString("Wex_ucpan_device_id", devId);
                    dirty = true;
                }
            }
            if (dirty) ed.apply();
        } catch (Throwable ignored) {
        }
    }

    private static void mirrorToWexPreferences(Context ctx, Map<String, String> vault) {
        if (ctx == null || vault == null || vault.isEmpty()) return;
        mirrorToSingleWexPrefStore(ctx, WEX_PREFS, vault, false);
        File filesDir = ctx.getFilesDir();
        boolean hasAiWexDir = filesDir != null && new File(filesDir, "AiWex").isDirectory();
        File spDir =
                filesDir != null && filesDir.getParentFile() != null
                        ? new File(filesDir.getParentFile(), "shared_prefs")
                        : null;
        for (String extraPref : EXTRA_WEX_PREFS) {
            boolean exists = spDir != null && new File(spDir, extraPref + ".xml").isFile();
            if (exists || (hasAiWexDir && extraPref.startsWith("AiWex"))) {
                mirrorToSingleWexPrefStore(ctx, extraPref, vault, true);
            }
        }
        for (String observed : observedPluginPrefNames()) {
            String low = observed == null ? "" : observed.toLowerCase(Locale.ROOT);
            if (low.contains("wex") && !WEX_PREFS.equals(observed)) {
                mirrorToSingleWexPrefStore(ctx, observed, vault, true);
            }
        }
    }

    private static void clearDriveFromSingleWexPrefStore(
            Context ctx,
            String prefName,
            String driveKey,
            String prefKey,
            boolean includeCanonical) {
        try {
            SharedPreferences prefs = ctx.getSharedPreferences(prefName, Context.MODE_PRIVATE);
            if (prefs == null) return;
            SharedPreferences.Editor ed = prefs.edit();
            boolean dirty = false;
            if (prefs.contains(prefKey)) {
                ed.remove(prefKey);
                dirty = true;
            }
            if (includeCanonical) {
                for (String alias : canonicalJsonKeysForDrive(driveKey)) {
                    if (prefs.contains(alias)) {
                        ed.remove(alias);
                        dirty = true;
                    }
                }
            }
            if ("uc_tv".equals(driveKey)) {
                for (String extra :
                        new String[] {
                            "Wex_ucpan_device_id", "Wex_uc_tv_cookie", "Wex_uc_tv_token"
                        }) {
                    if (prefs.contains(extra)) {
                        ed.remove(extra);
                        dirty = true;
                    }
                }
            }
            if (dirty) ed.apply();
        } catch (Throwable ignored) {
        }
    }

    private static void clearDriveFromWexPreferences(Context ctx, String driveKey) {
        if (ctx == null || driveKey == null) return;
        String prefKey = null;
        for (String[] pair : WEX_PREF_KEYS) {
            if (pair[0].equals(driveKey)) {
                prefKey = pair[1];
                break;
            }
        }
        if (prefKey == null) return;
        clearDriveFromSingleWexPrefStore(ctx, WEX_PREFS, driveKey, prefKey, false);
        for (String extraPref : EXTRA_WEX_PREFS) {
            clearDriveFromSingleWexPrefStore(ctx, extraPref, driveKey, prefKey, true);
        }
        for (String observed : observedPluginPrefNames()) {
            String low = observed == null ? "" : observed.toLowerCase(Locale.ROOT);
            if (low.contains("wex") && !WEX_PREFS.equals(observed)) {
                clearDriveFromSingleWexPrefStore(ctx, observed, driveKey, prefKey, true);
            }
        }
    }

    private static void clearDriveKeysFromSpiderPrefs(Context ctx, String driveKey) {
        clearDriveFromWexPreferences(ctx, driveKey);
        for (File xf : listSpiderPrefXmlFiles(ctx)) {
            String name = xf.getName();
            if (!name.endsWith(".xml") || isExcludedAppPrefName(name)) continue;
            String prefName = name.substring(0, name.length() - 4);
            try {
                SharedPreferences sp = ctx.getSharedPreferences(prefName, Context.MODE_PRIVATE);
                Map<String, ?> all = sp.getAll();
                if (all == null || all.isEmpty()) continue;
                SharedPreferences.Editor ed = sp.edit();
                boolean dirty = false;
                for (Map.Entry<String, ?> kv : all.entrySet()) {
                    if (!(kv.getValue() instanceof String)) continue;
                    String k = kv.getKey();
                    if (driveKey.equals(driveForJsonOrPrefKey(k)) && isCredentialLikeKey(k)) {
                        ed.remove(k);
                        dirty = true;
                    }
                }
                if (dirty) ed.apply();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void clearDriveKeysFromScriptPrefs(
            Context ctx, Cms.Config config, String drive) {
        if (config == null) return;
        Map<String, String> removal = java.util.Collections.singletonMap(drive, "");
        for (Cms.Site site : config.sites) {
            if (site == null || site.key == null || site.key.isEmpty() || !JsEngine.eligible(site))
                continue;
            String digest = sha256(site.key);
            updateScriptStorage(
                    ctx.getSharedPreferences("js-source-" + digest, Context.MODE_PRIVATE),
                    '\n',
                    removal,
                    false);
            updateScriptStorage(
                    ctx.getSharedPreferences(
                            "wvjs-source-" + digest.substring(0, 16), Context.MODE_PRIVATE),
                    ':',
                    removal,
                    false);
        }
    }

    private static boolean ensureWritableDirectory(File dir) {
        try {
            if (!dir.exists() && !dir.mkdirs()) return false;
            return dir.isDirectory() && dir.canWrite();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean writeTextIfChanged(File file, String content) {
        if (file == null || content == null) return false;
        try {
            if (file.isFile() && file.length() > 0 && file.length() < 512 * 1024) {
                String existing = readTextFile(file, 512 * 1024);
                if (content.equals(existing) || content.trim().equals(existing.trim())) {
                    return false;
                }
            }
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            try (FileOutputStream out = new FileOutputStream(file, false)) {
                out.write(content.getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String readTextFile(File file, int maxBytes) {
        try (FileInputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int remaining = maxBytes;
            while (remaining > 0) {
                int n = in.read(buf, 0, Math.min(buf.length, remaining));
                if (n < 0) break;
                baos.write(buf, 0, n);
                remaining -= n;
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String sha256(String value) {
        try {
            byte[] bytes =
                    MessageDigest.getInstance("SHA-256")
                            .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder s = new StringBuilder();
            for (byte b : bytes) s.append(String.format(Locale.ROOT, "%02x", b & 255));
            return s.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
