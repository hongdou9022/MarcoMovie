package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Unified 11-drive netdisk credential vault and cross-subscription / multi-depot ({@code 多仓})
 * synchronizer for Android Mobile.
 *
 * <p>Preserves {@link NetdiskStore} as the authoritative encrypted store for the 4 core personal
 * drives ({@code quark}, {@code uc}, {@code baidu}, {@code ali}) while vaulting the 7 extended
 * drives ({@code 115}, {@code pikpak}, {@code thunder}, {@code 189}, {@code 139}, {@code 123},
 * {@code bili}) in app-private {@link #VAULT_PREF_NAME}. One-click sync fans out credentials
 * across:
 *
 * <ul>
 *   <li>All spider runtime directories ({@code TV/}, {@code catpaw/}, {@code catpaw/<hash>/state/},
 *       {@code tv_config/}, {@code tvfan/}, {@code fatcat/})
 *   <li>Active subscription ({@code MainActivity.config})
 *   <li>All saved subscriptions in {@link ConfigLibrary}
 *   <li>All cached and fetched multi-depot ({@code _marco_depots}) child repositories, including
 *       QuickJS ({@code js-source-*}) and WebView JS fallback ({@code wvjs-source-*}) per-site
 *       stores and {@code catpaw://<hash>} state files.
 * </ul>
 */
final class NetdiskCookieSync {
    static final String VAULT_PREF_NAME = "marco_netdisk_vault";
    static final String SCOPED_ACCOUNT_PATH = "/file/account/";
    private static final String WEX_PREFS = "NewWexFnw_preferences";
    static final String[] EXTRA_WEX_PREFS = {"AiWex_preferences", "AiWex", "WexFnw_preferences"};
    private static final String KEY_CRED_PREFIX = "cred_";
    private static final String KEY_TS_PREFIX = "ts_";

    static final String[] SUPPORTED_DRIVES = {
        "quark", "uc", "ali", "baidu", "115", "guangya", "pikpak", "thunder", "189", "139", "123",
        "bili"
    };

    static final String[] EXTENDED_DRIVES = {
        "115", "guangya", "pikpak", "thunder", "189", "139", "123", "bili"
    };

    private static final String[] UNIFIED_JSON_NAMES = {
        "tokenm.json",
        "pan_config.json",
        "wexfnwconfig.json",
        "config_center.json",
        "cloud-drive.json",
        "Cloud-drive.txt",
        "cloud_drive.json",
        "token.json",
        "cookie.json",
        "cookies.json",
        "drive.json",
        "wex.json",
        "wex_config.json",
        "local_config.json",
        "peizhi.json",
        "config.json",
        "aliyun.json",
        "配置.json",
        "tokensecret.json",
        "pg_token.json"
    };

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
        ".115_user.pg",
        "115_user",
        ".ali.pg",
        ".aliyun",
        ".aliyun.pg",
        ".aliyundrive_oauth.pg",
        "aliyundrive_oauth",
        ".yd_user.pg",
        ".ty_user.pg",
        ".189_user.pg",
        ".123_user.pg",
        ".p123_user.pg",
        "p123_user",
        ".xunlei_user.pg",
        ".xunlei_user",
        "xunlei_user",
        ".guangya_user.pg",
        "guangya_user",
        ".pikpak.pg",
        ".pikpak_user"
    };

    private static final int MAX_UNCACHED_DEPOTS = 30;
    private static final int DEPOT_FETCH_POOL_SIZE = 4;
    private static final long DEPOT_FETCH_TIMEOUT_SECONDS = 8L;

    private static final Object SYNC_LOCK = new Object();
    // Tokens are issued only by an explicit sync and grant access to one app-private file.
    private static final Map<String, String> fileGrants = new LinkedHashMap<>();
    private static final Set<String> OBSERVED_PLUGIN_PREFS =
            Collections.newSetFromMap(
                    new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
    private static final java.util.concurrent.ConcurrentHashMap<String, Set<String>>
            OBSERVED_PLUGIN_PREF_KEYS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.atomic.AtomicBoolean POISONED_PREFS_REPAIRED =
            new java.util.concurrent.atomic.AtomicBoolean(false);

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
        Set<String> keys = OBSERVED_PLUGIN_PREF_KEYS.get(prefName);
        if (keys == null) {
            Set<String> created =
                    Collections.newSetFromMap(
                            new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
            Set<String> prev = OBSERVED_PLUGIN_PREF_KEYS.putIfAbsent(prefName, created);
            keys = prev != null ? prev : created;
        }
        if (keys.size() >= 128) return false;
        return keys.add(key);
    }

    static Set<String> observedPluginPrefNames() {
        return new LinkedHashSet<>(OBSERVED_PLUGIN_PREFS);
    }

    static Set<String> observedPluginPrefKeys(String prefName) {
        if (prefName == null || prefName.isEmpty()) return Collections.emptySet();
        Set<String> keys = OBSERVED_PLUGIN_PREF_KEYS.get(prefName);
        return keys == null ? Collections.emptySet() : new LinkedHashSet<>(keys);
    }

    static final String UNAUTHORIZED_SCOPE = "__unauthorized__";
    static final ThreadLocal<String> ACTIVE_EXTENSION_ACCOUNT_SCOPE = new ThreadLocal<>();

    private static final java.util.regex.Pattern COMMA_SET_COOKIE_SPLIT =
            java.util.regex.Pattern.compile(",(?=\\s*[!#$%&'*+.^_`|~0-9A-Za-z-]+=)");

    private static final Set<String> COOKIE_ATTR_NAMES =
            new java.util.HashSet<>(
                    java.util.Arrays.asList(
                            "path",
                            "domain",
                            "expires",
                            "max-age",
                            "httponly",
                            "secure",
                            "samesite",
                            "priority",
                            "partitioned",
                            "version",
                            "comment"));

    static boolean hasSetCookieAttributes(String rawCookie) {
        if (rawCookie == null || rawCookie.isEmpty()) return false;
        String normalized = rawCookie.replace('\n', ';').replace('\r', ';');
        if (COMMA_SET_COOKIE_SPLIT.matcher(normalized).find()) return true;
        for (String token : normalized.split(";")) {
            String part = token.trim();
            if (part.isEmpty()) continue;
            int eq = part.indexOf('=');
            String name = (eq > 0 ? part.substring(0, eq) : part).trim().toLowerCase(Locale.ROOT);
            if (COOKIE_ATTR_NAMES.contains(name)) return true;
        }
        return false;
    }

    static boolean hasCompleteCleanCookieAuth(String drive, String rawCred) {
        if (drive == null || drive.isEmpty() || rawCred == null) return false;
        String trimmed = rawCred.trim();
        if (trimmed.isEmpty()) return false;
        if (NetdiskStore.DRIVE_UC_TV.equals(drive)) {
            return NetdiskStore.validUcTvToken(trimmed);
        }
        if (!isValidCredentialForDrive(drive, trimmed)) return false;
        boolean cookieDrive =
                "quark".equals(drive)
                        || "uc".equals(drive)
                        || "baidu".equals(drive)
                        || "115".equals(drive)
                        || "bili".equals(drive);
        if (!cookieDrive) return true;
        if (hasSetCookieAttributes(trimmed)) return false;
        String low = trimmed.toLowerCase(Locale.ROOT);
        if (low.contains("=deleted") || low.contains("=null") || low.contains("=undefined")) {
            return false;
        }
        if ("quark".equals(drive) || "uc".equals(drive)) {
            String pus = extractCookieParam(trimmed, "__pus");
            return !pus.isEmpty()
                    && !"deleted".equalsIgnoreCase(pus)
                    && !"null".equalsIgnoreCase(pus);
        }
        if ("baidu".equals(drive)) {
            String bduss = extractCookieParam(trimmed, "BDUSS");
            return !bduss.isEmpty()
                    && !"deleted".equalsIgnoreCase(bduss)
                    && !"null".equalsIgnoreCase(bduss);
        }
        if ("bili".equals(drive)) {
            String sess = extractCookieParam(trimmed, "SESSDATA");
            return !sess.isEmpty()
                    && !"deleted".equalsIgnoreCase(sess)
                    && !"null".equalsIgnoreCase(sess);
        }
        return true;
    }

    private static String primaryAuthCookieKey(String drive) {
        if ("quark".equals(drive) || "uc".equals(drive)) return "__pus";
        if ("baidu".equals(drive)) return "BDUSS";
        if ("bili".equals(drive)) return "SESSDATA";
        if ("115".equals(drive)) return "UID";
        return "";
    }

    private static String findCookiePairCaseInsensitive(Map<String, String> pairs, String target) {
        if (pairs == null || target == null || target.isEmpty()) return "";
        for (Map.Entry<String, String> e : pairs.entrySet()) {
            if (target.equalsIgnoreCase(e.getKey())) {
                return e.getValue() == null ? "" : e.getValue().trim();
            }
        }
        return "";
    }

    private static void putCookiePairPreservingCase(
            Map<String, String> pairs, String name, String val) {
        String existingKey = null;
        for (String k : pairs.keySet()) {
            if (k.equalsIgnoreCase(name)) {
                existingKey = k;
                break;
            }
        }
        pairs.put(existingKey != null ? existingKey : name, val);
    }

    private static String serializeCookiePairs(Map<String, String> pairs) {
        if (pairs == null || pairs.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : pairs.entrySet()) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    static String mergeCookiePreservingPrimaryAuth(
            String drive, String baseSyncedCookie, String incomingPartialCookie) {
        String base = baseSyncedCookie == null ? "" : baseSyncedCookie.trim();
        String incoming = incomingPartialCookie == null ? "" : incomingPartialCookie.trim();
        if (drive == null || drive.isEmpty()) return incoming.isEmpty() ? base : incoming;

        boolean cookieDrive =
                "quark".equals(drive)
                        || "uc".equals(drive)
                        || "baidu".equals(drive)
                        || "115".equals(drive)
                        || "bili".equals(drive);

        if (!cookieDrive) {
            if (!incoming.isEmpty() && isValidCredentialForDrive(drive, incoming)) {
                return incoming;
            }
            return (!base.isEmpty() && isValidCredentialForDrive(drive, base)) ? base : incoming;
        }

        boolean baseValid = !base.isEmpty() && isValidCredentialForDrive(drive, base);
        if (incoming.isEmpty()
                || "null".equalsIgnoreCase(incoming)
                || "undefined".equalsIgnoreCase(incoming)
                || incoming.startsWith("{")
                || incoming.contains("://")) {
            return baseValid ? base : incoming;
        }

        Map<String, String> incomingPairs = parseHeaderCookiePairs(incoming);
        String cleanedIncoming = serializeCookiePairs(incomingPairs);

        if (!baseValid) {
            if (!cleanedIncoming.isEmpty() && isValidCredentialForDrive(drive, cleanedIncoming)) {
                return cleanedIncoming;
            }
            return incoming;
        }

        if (incomingPairs.isEmpty()) {
            return base;
        }

        Map<String, String> basePairs = parseHeaderCookiePairs(base);
        String cleanBase = serializeCookiePairs(basePairs);
        String safeBase =
                (!cleanBase.isEmpty() && isValidCredentialForDrive(drive, cleanBase))
                        ? cleanBase
                        : base;

        String primaryKey = primaryAuthCookieKey(drive);
        String basePrimary = findCookiePairCaseInsensitive(basePairs, primaryKey);
        String inPrimary = findCookiePairCaseInsensitive(incomingPairs, primaryKey);

        // Brand-new account login (different non-empty primary token): never create a split-brain
        // Account A + Account B hybrid cookie!
        if (!primaryKey.isEmpty()
                && !inPrimary.isEmpty()
                && !basePrimary.isEmpty()
                && !inPrimary.equals(basePrimary)) {
            return isValidCredentialForDrive(drive, cleanedIncoming) ? cleanedIncoming : safeBase;
        }

        Map<String, String> mergedPairs = new LinkedHashMap<>(basePairs);
        for (Map.Entry<String, String> e : incomingPairs.entrySet()) {
            String k = e.getKey();
            String v = e.getValue();
            if (k == null || k.isEmpty() || v == null || v.isEmpty()) continue;
            putCookiePairPreservingCase(mergedPairs, k, v);
        }
        String candidate = serializeCookiePairs(mergedPairs);
        return isValidCredentialForDrive(drive, candidate) ? candidate : safeBase;
    }

    private static Map<String, String> parseHeaderCookiePairs(String rawCookie) {
        Map<String, String> out = new LinkedHashMap<>();
        if (rawCookie == null || rawCookie.isEmpty()) return out;
        String[] lines = rawCookie.split("[\\r\\n]+");
        for (String line : lines) {
            if (line == null || line.trim().isEmpty()) continue;
            String[] segments = COMMA_SET_COOKIE_SPLIT.split(line);
            for (String segment : segments) {
                if (segment == null || segment.trim().isEmpty()) continue;
                String[] parts = segment.split(";");
                boolean revokedSegment = false;
                for (String rawPart : parts) {
                    String part = rawPart.trim();
                    int eq = part.indexOf('=');
                    if (eq <= 0) continue;
                    String attrName = part.substring(0, eq).trim().toLowerCase(Locale.ROOT);
                    String attrVal = part.substring(eq + 1).trim();
                    if ("max-age".equals(attrName)) {
                        try {
                            if (Long.parseLong(attrVal) <= 0L) {
                                revokedSegment = true;
                                break;
                            }
                        } catch (NumberFormatException ignored) {
                        }
                    } else if ("expires".equals(attrName) && attrVal.contains("1970")) {
                        revokedSegment = true;
                        break;
                    }
                }
                if (revokedSegment) continue;
                for (String rawPart : parts) {
                    String part = rawPart.trim();
                    if (part.isEmpty()) continue;
                    int eq = part.indexOf('=');
                    if (eq <= 0) continue;
                    String name = part.substring(0, eq).trim();
                    String val = part.substring(eq + 1).trim();
                    if (name.isEmpty()
                            || COOKIE_ATTR_NAMES.contains(name.toLowerCase(Locale.ROOT))) {
                        continue;
                    }
                    if (name.indexOf(' ') >= 0 || name.indexOf('\t') >= 0) continue;
                    if (val.isEmpty()
                            || "deleted".equalsIgnoreCase(val)
                            || "null".equalsIgnoreCase(val)
                            || "undefined".equalsIgnoreCase(val)) {
                        continue;
                    }
                    putCookiePairPreservingCase(out, name, val);
                }
            }
        }
        return out;
    }

    static String healObservedPrefCredential(
            Context ctx, String prefName, String key, String currentVal) {
        if (ctx == null || key == null || key.isEmpty()) {
            return currentVal;
        }
        MainActivity active = MainActivity.activeActivity;
        if (PrivacySpace.active || (active != null && active.privateMode)) return currentVal;
        String drive = driveForJsonOrPrefKey(key);
        if (drive == null || !isCredentialLikeKey(key)) return currentVal;
        if (currentVal != null && !currentVal.trim().isEmpty()) {
            if (hasCompleteCleanCookieAuth(drive, currentVal.trim())) {
                return currentVal;
            }
        }
        String synced = resolveSyncedCredentialForObservedPref(ctx, prefName, key);
        if (synced.isEmpty()) return currentVal;
        return mergeCookiePreservingPrimaryAuth(drive, synced, currentVal);
    }

    static String sanitizeObservedPrefWrite(
            Context ctx, String prefName, String key, String newValue) {
        if (ctx == null || key == null || key.isEmpty()) return newValue;
        MainActivity active = MainActivity.activeActivity;
        if (PrivacySpace.active || (active != null && active.privateMode)) return newValue;
        String drive = driveForJsonOrPrefKey(key);
        if (drive == null || !isCredentialLikeKey(key)) return newValue;
        String synced = resolveSyncedCredentialForObservedPref(ctx, prefName, key);
        if (synced.isEmpty()) return newValue;
        String merged = mergeCookiePreservingPrimaryAuth(drive, synced, newValue);
        // When the user explicitly scans/logs into a brand-new account inside an interactive
        // Config Center dialog, promote the new primary credential into NetdiskStore/vault so
        // subsequent syncAllSources propagates the new account instead of reverting to the old one.
        if (merged != null
                && !merged.equals(synced)
                && hasCompleteCleanCookieAuth(drive, merged)
                && active != null
                && PluginDialogStyler.isInteractivePluginUiAllowed(active)) {
            String pKey = primaryAuthCookieKey(drive);
            String oldPrimary = pKey.isEmpty() ? synced : extractCookieParam(synced, pKey);
            String newPrimary = pKey.isEmpty() ? merged : extractCookieParam(merged, pKey);
            if (!newPrimary.isEmpty() && !newPrimary.equals(oldPrimary)) {
                try {
                    Context app = ctx.getApplicationContext();
                    if (app == null) app = ctx;
                    if (isCoreDrive(drive)) {
                        NetdiskStore.setCredential(app, drive, merged, "");
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return merged;
    }

    static String driveForJsStorageCompositeKey(String compositeKey) {
        if (compositeKey == null || compositeKey.isEmpty()) return null;
        int sep = compositeKey.indexOf('\n');
        if (sep < 0) sep = compositeKey.indexOf(':');
        if (sep < 0) {
            return isCredentialLikeKey(compositeKey) ? driveForJsonOrPrefKey(compositeKey) : null;
        }
        String ns = compositeKey.substring(0, sep).trim();
        String field = compositeKey.substring(sep + 1).trim();
        String fieldDrive = driveForJsonOrPrefKey(field);
        if (fieldDrive != null && isCredentialLikeKey(field)) {
            return fieldDrive;
        }
        if (isCredentialLikeKey(field)
                || "cookie".equalsIgnoreCase(field)
                || "token".equalsIgnoreCase(field)
                || "auth".equalsIgnoreCase(field)
                || "refresh_token".equalsIgnoreCase(field)) {
            return driveForJsonOrPrefKey(ns);
        }
        return null;
    }

    static String healScopedJsStorageCredential(
            Context ctx, String accountScope, String compositeKey, String currentVal) {
        if (ctx == null
                || accountScope == null
                || accountScope.isEmpty()
                || UNAUTHORIZED_SCOPE.equals(accountScope)) return currentVal;
        MainActivity active = MainActivity.activeActivity;
        if (PrivacySpace.active || (active != null && active.privateMode)) return currentVal;
        String drive = driveForJsStorageCompositeKey(compositeKey);
        if (drive == null) return currentVal;
        if (currentVal != null && !currentVal.trim().isEmpty()) {
            if (hasCompleteCleanCookieAuth(drive, currentVal.trim())) {
                return currentVal;
            }
        }
        String synced = authorizedSiteAccounts(ctx, accountScope).get(drive);
        if (synced == null || synced.isEmpty()) return currentVal;
        return mergeCookiePreservingPrimaryAuth(drive, synced, currentVal);
    }

    static String sanitizeScopedJsStorageWrite(
            Context ctx, String accountScope, String compositeKey, String newValue) {
        if (ctx == null
                || accountScope == null
                || accountScope.isEmpty()
                || UNAUTHORIZED_SCOPE.equals(accountScope)) return newValue;
        MainActivity active = MainActivity.activeActivity;
        if (PrivacySpace.active || (active != null && active.privateMode)) return newValue;
        String drive = driveForJsStorageCompositeKey(compositeKey);
        if (drive == null) return newValue;
        String synced = authorizedSiteAccounts(ctx, accountScope).get(drive);
        if (synced == null || synced.isEmpty()) return newValue;
        return mergeCookiePreservingPrimaryAuth(drive, synced, newValue);
    }

    /**
     * Resolves an already-synced credential on first read when a third-party Config Center spider
     * reads a previously unseen SharedPreferences key. Never leaks in private mode, before explicit
     * user sync, or after explicit drive logout.
     */
    static String resolveSyncedCredentialForObservedPref(Context ctx, String prefName, String key) {
        if (ctx == null
                || prefName == null
                || prefName.isEmpty()
                || key == null
                || key.isEmpty()
                || isExcludedAppPrefName(prefName)) {
            return "";
        }
        MainActivity active = MainActivity.activeActivity;
        if (PrivacySpace.active || (active != null && active.privateMode)) return "";
        if ("refresh_token".equalsIgnoreCase(key.trim()) && !isAliOrCloudPrefName(prefName)) {
            return "";
        }
        String drive = driveForJsonOrPrefKey(key);
        if (drive == null || !isCredentialLikeKey(key)) return "";
        Context app = ctx.getApplicationContext();
        if (app == null) app = ctx;
        if (!hasPreviouslySyncedAccounts(app)) return "";
        try {
            String explicitScope = ACTIVE_EXTENSION_ACCOUNT_SCOPE.get();
            if (UNAUTHORIZED_SCOPE.equals(explicitScope)) {
                return "";
            }
            if (explicitScope != null && !explicitScope.isEmpty()) {
                Map<String, String> allowed = authorizedSiteAccounts(app, explicitScope);
                if (!allowed.containsKey(drive)
                        && !(NetdiskStore.DRIVE_UC_TV.equals(drive)
                                && allowed.containsKey(NetdiskStore.DRIVE_UC))) {
                    return "";
                }
            } else {
                // Enforce per-site authorization when invoked inside a known spider site context.
                String activeSiteKey = MainActivity.ACTIVE_EXTENSION_SITE_KEY.get();
                if (activeSiteKey != null
                        && !activeSiteKey.isEmpty()
                        && active != null
                        && active.config != null
                        && active.config.sites != null) {
                    Cms.Site activeSite = null;
                    for (Cms.Site s : active.config.sites) {
                        if (s != null && activeSiteKey.equals(s.key)) {
                            activeSite = s;
                            break;
                        }
                    }
                    if (activeSite != null && !usesWexPreferences(activeSite)) {
                        String scope = siteScope(active.config, activeSite);
                        Map<String, String> allowed = authorizedSiteAccounts(app, scope);
                        if (!allowed.containsKey(drive)
                                && !(NetdiskStore.DRIVE_UC_TV.equals(drive)
                                        && allowed.containsKey(NetdiskStore.DRIVE_UC))) {
                            return "";
                        }
                    }
                }
            }
            SharedPreferences vaultSp =
                    app.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE);
            Set<String> sharedAccounts =
                    vaultSp.getStringSet("shared_accounts", Collections.<String>emptySet());
            if (sharedAccounts == null || sharedAccounts.isEmpty()) return "";
            String cred =
                    NetdiskStore.DRIVE_UC_TV.equals(drive)
                            ? NetdiskStore.getUcTvRefreshToken(app)
                            : getDriveCredential(app, drive);
            if (cred == null || cred.trim().isEmpty()) return "";
            String trimmed = cred.trim();
            if (!sharedAccounts.contains(sha256(drive + ":" + trimmed))) return "";
            if (NetdiskStore.DRIVE_UC_TV.equals(drive)) {
                return NetdiskStore.validUcTvToken(trimmed) ? trimmed : "";
            }
            return isValidCredentialForDrive(drive, trimmed) ? trimmed : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean isAliOrCloudPrefName(String prefName) {
        if (prefName == null) return false;
        String lower = prefName.trim().toLowerCase(Locale.ROOT);
        return lower.contains("ali")
                || lower.contains("wex")
                || lower.contains("pan")
                || lower.contains("cloud")
                || lower.contains("token")
                || lower.contains("cookie")
                || lower.contains("tvbox");
    }

    interface SyncCallback {
        void onComplete(FullSyncReport report);
    }

    static final class FullSyncReport {
        final int driveCount;
        final int subscriptionCount;
        final int depotCount;
        final int siteCount;
        final int filesWritten;
        final int evictedEngines;
        final boolean vaultUpdated;

        FullSyncReport(
                int driveCount,
                int subscriptionCount,
                int depotCount,
                int siteCount,
                int filesWritten,
                int evictedEngines,
                boolean vaultUpdated) {
            this.driveCount = driveCount;
            this.subscriptionCount = subscriptionCount;
            this.depotCount = depotCount;
            this.siteCount = siteCount;
            this.filesWritten = filesWritten;
            this.evictedEngines = evictedEngines;
            this.vaultUpdated = vaultUpdated;
        }
    }

    private NetdiskCookieSync() {}

    // Earlier releases mirrored a single ambiguous account into both providers.
    private static String vaultKey(String key) {
        return "pikpak".equals(key) ? "cred_pikpak_independent" : KEY_CRED_PREFIX + key;
    }

    static void discardAmbiguousAccounts(Map<String, String> found, String oldDigest) {
        String pikpak = found.get("pikpak"), guangya = found.get("guangya");
        boolean duplicate = pikpak != null && pikpak.equals(guangya);
        if (duplicate || (pikpak != null && sha256(pikpak).equals(oldDigest)))
            found.remove("pikpak");
        if (duplicate || (guangya != null && sha256(guangya).equals(oldDigest)))
            found.remove("guangya");
    }

    private static String legacyDriveDigest(SharedPreferences vault) {
        String oldKey = KEY_CRED_PREFIX + "pikpak";
        String digestKey = "legacy_pikpak_guangya_digest";
        String old = vault.getString(oldKey, "");
        if (old.isEmpty()) return vault.getString(digestKey, "");
        String digest = sha256(old);
        vault.edit().remove(oldKey).putString(digestKey, digest).apply();
        return digest;
    }

    static String readPluginAccount(Context ctx, String drive) {
        Context app = ctx.getApplicationContext();
        synchronized (SYNC_LOCK) {
            Map<String, String> accounts =
                    harvestDirectorySet(buildHarvestDirs(app), listSpiderPrefXmlFiles(app));
            discardAmbiguousAccounts(
                    accounts,
                    legacyDriveDigest(
                            app.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE)));
            String value = accounts.get(drive);
            return value != null && isValidCredentialForDrive(drive, value) ? value : "";
        }
    }

    static String displayNameForDrive(String driveKey) {
        if (driveKey == null) return "";
        String k = driveKey.trim().toLowerCase(Locale.ROOT);
        switch (k) {
            case "quark":
                return "夸克网盘";
            case "uc":
                return "UC 网盘";
            case "uc_tv":
                return "UC TV 多端加速";
            case "baidu":
                return "百度网盘";
            case "ali":
                return "阿里云盘";
            case "115":
                return "115 网盘";
            case "pikpak":
                return "PikPak";
            case "guangya":
                return "光鸭盘";
            case "thunder":
                return "迅雷云盘";
            case "189":
                return "天翼云盘";
            case "139":
                return "移动云盘";
            case "123":
                return "123 云盘";
            case "bili":
                return "哔哩哔哩";
            default:
                return driveKey;
        }
    }

    static String credentialFieldHintForDrive(String driveKey) {
        if ("ali".equalsIgnoreCase(driveKey)) {
            return "阿里云盘 Refresh Token（通常为 32 位以上字母数字）";
        }
        if ("123".equalsIgnoreCase(driveKey) || "189".equalsIgnoreCase(driveKey)) {
            return "输入该网盘 Cookie、Token 或 JSON 授权配置";
        }
        return "粘贴该网盘完整 Cookie 或授权 Token";
    }

    static boolean isCoreDrive(String driveKey) {
        return !NetdiskStore.normalizeDriveKey(driveKey).isEmpty();
    }

    static boolean isValidCredentialForDrive(String driveKey, String raw) {
        if (raw == null) return false;
        String s = raw.trim();
        if (s.length() < 8) return false;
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
        String core = NetdiskStore.normalizeDriveKey(driveKey);
        if (!core.isEmpty()) {
            return NetdiskStore.isCredentialUsable(core, s);
        }
        if (NetdiskStore.DRIVE_UC_TV.equalsIgnoreCase(driveKey)) {
            return NetdiskStore.parseUcTvCredential(s, "") != null;
        }
        return s.length() >= 10;
    }

    static String normalizeCredentialValue(String driveKey, String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if ("ali".equalsIgnoreCase(driveKey)) {
            if (s.startsWith("{") && s.endsWith("}")) {
                try {
                    JSONObject obj = new JSONObject(s);
                    for (String k :
                            new String[] {
                                "refresh_token", "ali_token", "aliToken", "token", "refreshToken"
                            }) {
                        String inner = obj.optString(k, "").trim();
                        if (isValidCredentialForDrive("ali", inner)) {
                            return NetdiskStore.extractAliRefreshToken(inner);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            String token = NetdiskStore.extractAliRefreshToken(s);
            return isValidCredentialForDrive("ali", token) ? token : "";
        }
        return isValidCredentialForDrive(driveKey, s) ? s : "";
    }

    private static String toExternalCredential(String driveKey, String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if ("ali".equalsIgnoreCase(driveKey)) {
            return NetdiskStore.extractAliRefreshToken(trimmed);
        }
        return trimmed;
    }

    static boolean hasExtendedVaultCredential(Context ctx, String driveKey) {
        if (ctx == null || driveKey == null || driveKey.trim().isEmpty()) return false;
        String dk = driveKey.trim().toLowerCase(Locale.ROOT);
        if (isCoreDrive(dk)) {
            return !NetdiskStore.getCredential(ctx.getApplicationContext(), dk).isEmpty();
        }
        try {
            SharedPreferences sp =
                    ctx.getApplicationContext()
                            .getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE);
            String val = sp.getString(vaultKey(dk), "");
            return isValidCredentialForDrive(dk, val);
        } catch (Throwable ignored) {
            return false;
        }
    }

    static String getDriveCredential(Context ctx, String driveKey) {
        if (ctx == null || driveKey == null || driveKey.trim().isEmpty()) return "";
        Context app = ctx.getApplicationContext();
        String dk = driveKey.trim().toLowerCase(Locale.ROOT);
        if (isCoreDrive(dk)) {
            String coreVal = NetdiskStore.getCredential(app, dk);
            return toExternalCredential(dk, coreVal);
        }
        try {
            SharedPreferences sp = app.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE);
            String val = sp.getString(vaultKey(dk), "");
            return isValidCredentialForDrive(dk, val) ? val.trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    static Map<String, String> readUnifiedVaultMap(Context ctx) {
        Map<String, String> out = new LinkedHashMap<>();
        if (ctx == null) return out;
        Context app = ctx.getApplicationContext();
        NetdiskStore.KeyValueStore store = NetdiskStore.storeFor(app);
        SharedPreferences vaultSp = app.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE);
        for (String drive : SUPPORTED_DRIVES) {
            if (isCoreDrive(drive)) {
                String cred = NetdiskStore.getCredential(store, drive);
                String ext = toExternalCredential(drive, cred);
                if (isValidCredentialForDrive(drive, ext)) {
                    out.put(drive, ext);
                }
            } else {
                String val = vaultSp.getString(vaultKey(drive), "");
                if (isValidCredentialForDrive(drive, val)) {
                    out.put(drive, val.trim());
                }
            }
        }
        return out;
    }

    static int countConfiguredDrives(Context ctx) {
        return readUnifiedVaultMap(ctx).size();
    }

    static boolean saveDirectExtendedCredential(MainActivity a, String driveKey, String rawCred) {
        return saveDirectExtendedCredential(a, driveKey, rawCred, null);
    }

    static boolean saveDirectExtendedCredential(
            MainActivity a, String driveKey, String rawCred, SyncCallback callback) {
        if (a == null || driveKey == null || driveKey.trim().isEmpty()) return false;
        String dk = driveKey.trim().toLowerCase(Locale.ROOT);
        String val = normalizeCredentialValue(dk, rawCred);
        if (val.isEmpty() || !isValidCredentialForDrive(dk, val)) return false;
        Context app = a.getApplicationContext();
        if (isCoreDrive(dk)) {
            NetdiskStore.setCredential(app, dk, val, "");
        } else {
            NetdiskStore.clearExplicitlyLoggedOut(app, dk);
            app.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(vaultKey(dk), val)
                    .putLong(KEY_TS_PREFIX + dk, System.currentTimeMillis())
                    .apply();
        }
        syncAllSourcesAsync(a, true, callback);
        return true;
    }

    static void clearDriveFromVault(Context ctx, String driveKey) {
        if (ctx == null || driveKey == null || driveKey.trim().isEmpty()) return;
        try {
            Context app = ctx.getApplicationContext();
            String key = driveKey.trim().toLowerCase(Locale.ROOT);
            SharedPreferences sp = app.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE);
            SharedPreferences.Editor ed = sp.edit();
            ed.remove(vaultKey(key));
            ed.remove(KEY_TS_PREFIX + key);
            if ("pikpak".equals(key)) {
                ed.remove(KEY_CRED_PREFIX + "pikpak");
            }
            ed.apply();
            // Rebuild shared_accounts from remaining configured credentials so LocalProxy /
            // authorizedSiteAccounts immediately stops exposing the logged-out drive.
            Map<String, String> remaining = readUnifiedVaultMap(app);
            remaining.remove(key);
            String ucTv = NetdiskStore.getUcTvRefreshToken(app);
            if (!"uc".equals(key) && !ucTv.isEmpty()) {
                remaining.put(NetdiskStore.DRIVE_UC_TV, ucTv);
            }
            Set<String> remainingAccounts = new LinkedHashSet<>();
            for (Map.Entry<String, String> entry : remaining.entrySet()) {
                remainingAccounts.add(sha256(entry.getKey() + ":" + entry.getValue()));
            }
            SharedPreferences.Editor syncEd = sp.edit();
            if (remainingAccounts.isEmpty()) {
                syncEd.remove("shared_accounts");
                syncEd.remove("shared_sites");
                syncEd.remove("shared_depot_scopes");
            } else {
                syncEd.putStringSet("shared_accounts", remainingAccounts);
            }
            syncEd.apply();
        } catch (Throwable ignored) {
        }
    }

    static void revokeFileGrantsForDrive(String driveKey) {
        if (driveKey == null || driveKey.trim().isEmpty()) return;
        String dk = driveKey.trim().toLowerCase(Locale.ROOT);
        Set<String> fileNames = new java.util.HashSet<>();
        for (String n : exactFilesForDrive(dk)) fileNames.add(n);
        for (String n : writeTargetsForDrive(dk)) fileNames.add(n);
        if ("uc".equals(dk)) {
            for (String n : ucTvWriteTargets()) fileNames.add(n);
        }
        for (String pg : allPgCacheFilesForDrive(dk)) fileNames.add(pg);
        for (String unifiedName : UNIFIED_JSON_NAMES) fileNames.add(unifiedName);
        synchronized (fileGrants) {
            Iterator<Map.Entry<String, String>> it = fileGrants.entrySet().iterator();
            while (it.hasNext()) {
                String path = it.next().getKey();
                if (path == null) continue;
                boolean match =
                        path.endsWith("/" + dk)
                                || ("uc".equals(dk)
                                        && path.endsWith("/" + NetdiskStore.DRIVE_UC_TV))
                                || path.endsWith("/cloud-drive.json");
                if (!match) {
                    for (String name : fileNames) {
                        if (path.endsWith("/" + name)) {
                            match = true;
                            break;
                        }
                    }
                }
                if (match) it.remove();
            }
        }
    }

    static String[] exactFilesForDrive(String driveKey) {
        switch (driveKey) {
            case "quark":
                return new String[] {
                    "quark.txt",
                    ".quark",
                    "quark_cookie.txt",
                    "quark_cookie",
                    "quarkck.txt",
                    "quark_token.txt",
                    "kk.txt",
                    "qkcookie.txt"
                };
            case "uc":
                return new String[] {
                    "uc.txt",
                    ".uc",
                    "uc_cookie.txt",
                    "uc_cookie",
                    "ucck.txt",
                    "ucpan.txt",
                    "uccookie.txt"
                };
            case "uc_tv":
                return new String[] {
                    "uc_token.txt",
                    "uctoken.txt",
                    ".uctoken",
                    "uctv.txt",
                    "uc_tv_token.txt",
                    "tuctoken.txt"
                };
            case "ali":
                return new String[] {
                    "ali.txt",
                    ".ali",
                    ".aliyun",
                    "aliyun.txt",
                    "aliyundrive.txt",
                    "ali_token.txt",
                    "token.txt",
                    "alipan.txt",
                    "alitoken.txt",
                    "altoken.txt"
                };
            case "baidu":
                return new String[] {
                    "baidu.txt",
                    ".baidu",
                    "bd_cookie.txt",
                    "baidu_cookie.txt",
                    "baiduck.txt",
                    "baidupan.txt",
                    "dutoken.txt"
                };
            case "115":
                return new String[] {
                    "115.txt", ".115", "115_cookie.txt", "pan115.txt", "cookie115.txt"
                };
            case "pikpak":
                return new String[] {
                    "pikpak.txt", ".pikpak", "pikpak_cookie.txt", "pikpak_token.txt"
                };
            case "guangya":
                return new String[] {"guangya.txt", ".guangya", "guangya_cookie.txt"};
            case "189":
                return new String[] {
                    "189.txt",
                    ".189",
                    ".tianyi",
                    "tianyi.txt",
                    "cloud189.txt",
                    "189_cookie.txt",
                    "ty.txt",
                    "tyitoken.txt"
                };
            case "139":
                return new String[] {
                    "139.txt", ".139", "ydyun.txt", "yun139.txt", "139_cookie.txt", "yd.txt"
                };
            case "123":
                return new String[] {
                    "123.txt",
                    ".123",
                    ".p123",
                    "pan123.txt",
                    "cloud123.txt",
                    "123_cookie.txt",
                    "123_token.txt",
                    "p123token.txt"
                };
            case "thunder":
                return new String[] {
                    "thunder.txt",
                    "thunder_cookie.txt",
                    "xunlei.txt",
                    ".xunlei",
                    "xl.txt",
                    "xunlei_cookie.txt"
                };
            case "bili":
                return new String[] {
                    "bili.txt", "bili_cookie.txt", "bilibili.txt", ".bilibili_cookie", ".bilibili"
                };
            default:
                return new String[0];
        }
    }

    private static String[] writeTargetsForDrive(String driveKey) {
        switch (driveKey) {
            case "quark":
                return new String[] {
                    "quark.txt", "quark_cookie.txt", ".quark", "kk.txt", "qkcookie.txt"
                };
            case "uc":
                return new String[] {"uc.txt", "uc_cookie.txt", ".uc", "uccookie.txt"};
            case "ali":
                return new String[] {
                    "ali.txt",
                    "ali_token.txt",
                    "aliyun.txt",
                    "aliyundrive.txt",
                    "Altoken.txt",
                    "token.txt",
                    ".ali",
                    ".aliyun"
                };
            case "baidu":
                return new String[] {
                    "baidu.txt", "baidu_cookie.txt", "bd_cookie.txt", "dutoken.txt", ".baidu"
                };
            case "115":
                return new String[] {"115.txt", "115_cookie.txt", ".115"};
            case "pikpak":
                return new String[] {"pikpak.txt", ".pikpak"};
            case "guangya":
                return new String[] {"guangya.txt", ".guangya"};
            case "189":
                return new String[] {
                    "189.txt", "tianyi.txt", "cloud189.txt", "tyitoken.txt", ".189"
                };
            case "139":
                return new String[] {"139.txt", "ydyun.txt", ".139"};
            case "123":
                return new String[] {
                    "123.txt", "pan123.txt", "cloud123.txt", "p123token.txt", ".123"
                };
            case "thunder":
                return new String[] {"thunder.txt", "xunlei.txt", ".xunlei"};
            case "bili":
                return new String[] {"bili.txt", "bili_cookie.txt"};
            default:
                return new String[0];
        }
    }

    static String[] ucTvWriteTargets() {
        return new String[] {
            "uc_token.txt", "uctoken.txt", ".uctoken", "uctv.txt", "uc_tv_token.txt", "tuctoken.txt"
        };
    }

    static String[] ucTvJsonKeys() {
        return new String[] {
            "uc_token",
            "uc_tv_token",
            "uctv_token",
            "uc_ut",
            "ucUt",
            "ucToken",
            "ucTvToken",
            "tuctoken",
            "uc_refresh_token"
        };
    }

    private static String[] canonicalJsonKeysForDrive(String driveKey) {
        switch (driveKey) {
            case "quark":
                return new String[] {"quark_cookie", "quarkCookie", "qkcookie", "quark"};
            case "uc":
                return new String[] {"uc_cookie", "ucCookie", "uccookie", "uc"};
            case "uc_tv":
                return ucTvJsonKeys();
            case "ali":
                return new String[] {
                    "ali_token", "aliToken", "Altoken", "refresh_token", "token", "ali"
                };
            case "baidu":
                return new String[] {
                    "baidu_cookie", "baiduCookie", "bd_cookie", "dutoken", "bduss"
                };
            case "115":
                return new String[] {"115_cookie", "cookie_115", "pan115_cookie", "cookie115"};
            case "pikpak":
                return new String[] {"pikpak_cookie", "pikpak_token", "pikpakCookie", "pikpak"};
            case "guangya":
                return new String[] {"guangya_cookie", "guangya"};
            case "189":
                return new String[] {
                    "189_cookie", "ty_auth", "tyAuth", "tyitoken", "tianyi_cookie", "tianyiCookie"
                };
            case "139":
                return new String[] {"139_cookie", "yd_auth", "ydyun_cookie", "ydCookie"};
            case "123":
                return new String[] {
                    "123_cookie", "pan123_cookie", "pan123Cookie", "p123token", "p123Auth"
                };
            case "thunder":
                return new String[] {"thunder_cookie", "xunlei_cookie", "xunleiCookie"};
            case "bili":
                return new String[] {"bili_cookie", "biliCookie"};
            default:
                return new String[0];
        }
    }

    private static String driveForJsonOrPrefKey(String rawKey) {
        if (rawKey == null) return null;
        String k = rawKey.trim().toLowerCase(Locale.ROOT);
        if (k.isEmpty()) return null;
        String canonical = NetdiskStore.normalizeDriveKey(k);
        if (!canonical.isEmpty()) return canonical;
        if (k.contains("quark") || k.contains("kuake") || k.equals("qkcookie")) return "quark";
        if (k.equals("uc_tv")
                || k.equals("uctv")
                || k.equals("uc_tv_token")
                || k.equals("uctv_token")
                || k.equals("uctoken")
                || k.equals("uc_token")
                || k.equals("tuctoken")
                || k.equals("uctvtoken")
                || k.equals("uctvpancookie")
                || k.equals("wex_ucpan_token")
                || k.equals("uc_refresh_token")
                || k.equals("uc_access_token")
                || k.equals("wex_uc_tv_token")
                || k.equals("wex_uctv_cookie")
                || k.equals("uc_ut")
                || k.equals("ucut")) return "uc_tv";
        if (k.equals("uc")
                || k.startsWith("uc_")
                || k.startsWith("uc\n")
                || k.startsWith("uc:")
                || k.contains("uccookie")
                || k.contains("ucpan")) return "uc";
        if (k.contains("pikpak")) return "pikpak";
        if (k.contains("guangya")) return "guangya";
        if (k.contains("ali_token")
                || k.contains("alitoken")
                || k.equals("altoken")
                || k.contains("alipan")
                || k.contains("aliyun")
                || k.equals("ali")
                || k.startsWith("ali\n")
                || k.startsWith("ali:")) return "ali";
        if (k.contains("baidu")
                || k.contains("bd_cookie")
                || k.contains("bduss")
                || k.equals("dutoken")) return "baidu";
        if (k.equals("115")
                || k.contains("pan115")
                || k.contains("115pan")
                || k.contains("115_cookie")
                || k.contains("115cookie")
                || k.contains("115_token")
                || k.contains("115token")
                || k.startsWith("115_")
                || k.endsWith("_115")) return "115";
        if (k.equals("189")
                || k.contains("cloud189")
                || k.contains("189cloud")
                || k.contains("pan189")
                || k.contains("189pan")
                || k.contains("189_cookie")
                || k.contains("189cookie")
                || k.contains("189_token")
                || k.contains("189token")
                || k.startsWith("189_")
                || k.endsWith("_189")
                || k.contains("tianyi")
                || k.equals("ty_auth")
                || k.equals("tyauth")
                || k.equals("tyitoken")) return "189";
        if (k.equals("139")
                || k.contains("cloud139")
                || k.contains("139cloud")
                || k.contains("pan139")
                || k.contains("139pan")
                || k.contains("139_cookie")
                || k.contains("139cookie")
                || k.contains("139_token")
                || k.contains("139token")
                || k.startsWith("139_")
                || k.endsWith("_139")
                || k.contains("ydyun")
                || k.contains("yun139")
                || k.equals("yd_auth")
                || k.equals("ydcookie")) return "139";
        if (k.equals("123")
                || k.contains("cloud123")
                || k.contains("123cloud")
                || k.contains("pan123")
                || k.contains("123pan")
                || k.contains("123_cookie")
                || k.contains("123cookie")
                || k.contains("123_token")
                || k.contains("123token")
                || k.startsWith("123_")
                || k.endsWith("_123")
                || k.equals("p123token")
                || k.equals("p123auth")) return "123";
        if (k.contains("thunder") || k.contains("xunlei")) return "thunder";
        if (k.contains("bili")) return "bili";
        return null;
    }

    static boolean isCredentialLikeKey(String rawKey) {
        if (rawKey == null) return false;
        String k = rawKey.trim().toLowerCase(Locale.ROOT);
        if (k.isEmpty()) return false;
        if (k.endsWith("_time")
                || k.equals("cookie_time")
                || k.endsWith("_ts")
                || k.endsWith("_expire")
                || k.endsWith("_expires")
                || k.endsWith("expire_time")
                || k.endsWith("_switch")
                || k.endsWith("_enable")
                || k.endsWith("_enabled")
                || k.endsWith("_status")
                || k.endsWith("_state")
                || k.endsWith("_mode")
                || k.endsWith("_type")
                || k.endsWith("_count")
                || k.endsWith("_url")
                || k.endsWith("_nick")
                || k.endsWith("_name")
                || k.endsWith("_uid")
                || k.endsWith("_id")
                || k.endsWith("device_id")) {
            return false;
        }
        boolean ckKey =
                k.equals("ck")
                        || k.endsWith("_ck")
                        || k.equals("quarkck")
                        || k.equals("ucck")
                        || k.equals("baiduck")
                        || k.equals("alick")
                        || k.equals("bilick");
        return k.contains("cookie")
                || k.contains("token")
                || k.contains("auth")
                || ckKey
                || k.equals("bduss")
                || k.equals("uc_ut")
                || k.equals("ucut")
                || k.equals("quark")
                || k.equals("uc")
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
        if (".115.pg".equals(fileName)
                || ".115_user.pg".equals(fileName)
                || "115_user".equals(fileName)) return "115";
        if (".ali.pg".equals(fileName)
                || ".aliyun.pg".equals(fileName)
                || ".aliyun".equals(fileName)
                || ".aliyundrive_oauth.pg".equals(fileName)
                || "aliyundrive_oauth".equals(fileName)) return "ali";
        if (".yd_user.pg".equals(fileName)) return "139";
        if (".ty_user.pg".equals(fileName) || ".189_user.pg".equals(fileName)) return "189";
        if (".123_user.pg".equals(fileName)
                || ".p123_user.pg".equals(fileName)
                || "p123_user".equals(fileName)) return "123";
        if (".xunlei_user.pg".equals(fileName)
                || ".xunlei_user".equals(fileName)
                || "xunlei_user".equals(fileName)) return "thunder";
        if (".guangya_user.pg".equals(fileName) || "guangya_user".equals(fileName))
            return "guangya";
        if (".pikpak.pg".equals(fileName) || ".pikpak_user".equals(fileName)) return "pikpak";
        return null;
    }

    private static String[] pgCacheFilesForDrive(String drive) {
        if ("quark".equals(drive)) return new String[] {".quark_user.pg", ".quark_user"};
        if ("uc".equals(drive)) return new String[] {".uc_user.pg", ".uc_user"};
        if ("baidu".equals(drive)) return new String[] {".baidu_user.pg", ".baidu_user"};
        if ("115".equals(drive)) return new String[] {".115.pg", ".115_user.pg"};
        if ("ali".equals(drive))
            return new String[] {".ali.pg", ".aliyun", ".aliyun.pg", ".aliyundrive_oauth.pg"};
        if ("139".equals(drive)) return new String[] {".yd_user.pg"};
        if ("189".equals(drive)) return new String[] {".189_user.pg", ".ty_user.pg"};
        if ("123".equals(drive)) return new String[] {".123_user.pg", ".p123_user.pg"};
        if ("thunder".equals(drive)) return new String[] {".xunlei_user.pg", ".xunlei_user"};
        if ("guangya".equals(drive)) return new String[] {".guangya_user.pg"};
        if ("pikpak".equals(drive)) return new String[] {".pikpak.pg", ".pikpak_user"};
        return new String[0];
    }

    private static String[] allPgCacheFilesForDrive(String drive) {
        if ("quark".equals(drive))
            return new String[] {".quark_user.pg", ".quark_user", "quark_user"};
        if ("uc".equals(drive)) return new String[] {".uc_user.pg", ".uc_user", "uc_user"};
        if ("baidu".equals(drive))
            return new String[] {".baidu_user.pg", ".baidu_user", "baidu_user"};
        if ("115".equals(drive)) return new String[] {".115.pg", ".115_user.pg", "115_user"};
        if ("ali".equals(drive))
            return new String[] {
                ".ali.pg", ".aliyun", ".aliyun.pg", ".aliyundrive_oauth.pg", "aliyundrive_oauth"
            };
        if ("139".equals(drive)) return new String[] {".yd_user.pg"};
        if ("189".equals(drive)) return new String[] {".ty_user.pg", ".189_user.pg"};
        if ("123".equals(drive)) return new String[] {".123_user.pg", ".p123_user.pg", "p123_user"};
        if ("thunder".equals(drive))
            return new String[] {".xunlei_user.pg", ".xunlei_user", "xunlei_user"};
        if ("guangya".equals(drive)) return new String[] {".guangya_user.pg", "guangya_user"};
        if ("pikpak".equals(drive)) return new String[] {".pikpak.pg", ".pikpak_user"};
        return new String[0];
    }

    static boolean isPoisonedPgContent(String drive, String raw) {
        if (raw == null) return false;
        String trimmed = raw.trim();
        if (isCookieHeaderDrive(drive)
                && !trimmed.isEmpty()
                && trimmed.indexOf('=') <= 0
                && !trimmed.startsWith("{")) {
            return true;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.contains("<html")
                || lower.contains("<!doctype")
                || lower.contains("404 not found")
                || lower.contains("nginx/")) {
            return true;
        }
        // Only check the credential value itself for URL/pointer strings — never reject valid
        // PG user JSON documents that legitimately contain avatar/profile URLs!
        if (trimmed.startsWith("{")) {
            try {
                JSONObject obj = new JSONObject(trimmed);
                for (String field : new String[] {"cookie", "refresh_token", "token", "auth"}) {
                    String val = obj.optString(field, "").trim().toLowerCase(Locale.ROOT);
                    if (val.startsWith("http://")
                            || val.startsWith("https://")
                            || val.contains("./lib/")) {
                        return true;
                    }
                }
                for (String nestedKey : new String[] {"drive", "oauth"}) {
                    JSONObject nested = obj.optJSONObject(nestedKey);
                    if (nested != null) {
                        String val =
                                nested.optString("refresh_token", "")
                                        .trim()
                                        .toLowerCase(Locale.ROOT);
                        if (val.startsWith("http://")
                                || val.startsWith("https://")
                                || val.contains("./lib/")) {
                            return true;
                        }
                    }
                }
                return false;
            } catch (Throwable ignored) {
            }
        }
        return lower.contains("http://") || lower.contains("https://") || lower.contains("./lib/");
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
                deleteFileQuietly(f);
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

    static Map<String, String> harvestDirectorySet(List<File> searchDirs, List<File> prefXmlFiles) {
        return harvestDirectorySet(searchDirs, prefXmlFiles, null);
    }

    static Map<String, String> harvestDirectorySet(
            List<File> searchDirs, List<File> prefXmlFiles, Map<String, Long> outMtimes) {
        Map<String, String> best = new LinkedHashMap<>();
        Map<String, Long> bestMtime = new LinkedHashMap<>();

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
        if (outMtimes != null) {
            outMtimes.clear();
            outMtimes.putAll(bestMtime);
        }
        return best;
    }

    private static void considerCandidate(
            Map<String, String> best,
            Map<String, Long> bestMtime,
            String drive,
            String val,
            long mtime) {
        if (drive == null || val == null || val.isEmpty()) return;
        Long prevTs = bestMtime.get(drive);
        if (prevTs == null || mtime >= prevTs) {
            best.put(drive, val);
            bestMtime.put(drive, mtime);
        }
    }

    private static void harvestFromJsonText(
            String text, long mtime, Map<String, String> best, Map<String, Long> bestMtime) {
        if (text == null) return;
        String trimmed = text.trim();
        if (!trimmed.startsWith("{")) return;
        try {
            JSONObject obj = new JSONObject(trimmed);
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
        if (obj == null || depth > 2) return;
        Iterator<String> it = obj.keys();
        while (it.hasNext()) {
            String k = it.next();
            Object v = obj.opt(k);
            if (v instanceof JSONObject) {
                harvestJsonObjectRecursive((JSONObject) v, k, mtime, best, bestMtime, depth + 1);
            } else if (v instanceof String) {
                String rawVal = ((String) v).trim();
                String drive = driveForJsonOrPrefKey(k);
                if (drive == null && !parentKey.isEmpty() && isCredentialLikeKey(k)) {
                    drive = driveForJsonOrPrefKey(parentKey);
                }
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
        return lower.equals("movie")
                || lower.equals("movie_mobile")
                || lower.equals("movie-private")
                || lower.equals("movie_secrets")
                || (lower.contains("marcomovie") && !lower.endsWith("_preferences"))
                || lower.contains("marco_netdisk_vault")
                || lower.contains("marco_player_hud")
                || lower.contains("tv_nav_custom")
                || lower.contains("series_scrape")
                || lower.equals("sputils")
                || lower.equals("guazi_auth")
                || lower.equals("ff_sp")
                || lower.equals("xbpq")
                || lower.equals("mydrive_usestate")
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
        return !val.isEmpty() && val.indexOf('=') >= 0;
    }

    /**
     * One-time startup self-healing for spider-private encrypted SharedPreferences (such as {@code
     * spUtils.quark_ck} / {@code spUtils.uc_ck}) that must never hold plain {@code key=value}
     * cookies.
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
                Map<String, ?> all = spUtils.getAll();
                for (String key : new String[] {"quark_ck", "uc_ck"}) {
                    Object raw = all != null ? all.get(key) : null;
                    if (!(raw instanceof String)) continue;
                    if (isPoisonedSpUtilsCookieValue((String) raw)) {
                        if (ed == null) ed = spUtils.edit();
                        ed.remove(key);
                        repaired++;
                    }
                }
                if (ed != null) ed.apply();
            }
        } catch (Throwable ignored) {
        }
        return repaired;
    }

    static boolean isWexStorageDir(File dir) {
        if (dir == null) return false;
        String name = dir.getName();
        return "AiWex".equalsIgnoreCase(name)
                || "wex".equalsIgnoreCase(name)
                || "wexfnw".equalsIgnoreCase(name);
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
                String quark = vault.get("quark");
                if (isValidCredentialForDrive("quark", quark)
                        && !quark.equals(obj.optString("quarkCookie", ""))) {
                    obj.put("quarkCookie", quark);
                    changed = true;
                }
                String uc = vault.get("uc");
                if (isValidCredentialForDrive("uc", uc)
                        && !uc.equals(obj.optString("ucCookie", ""))) {
                    obj.put("ucCookie", uc);
                    changed = true;
                }
                String ucTv = vault.get(NetdiskStore.DRIVE_UC_TV);
                if (NetdiskStore.validUcTvToken(ucTv)) {
                    if (!ucTv.equals(obj.optString("ucToken", ""))) {
                        obj.put("ucToken", ucTv);
                        changed = true;
                    }
                    if (!ucTv.equals(obj.optString("ucTvToken", ""))) {
                        obj.put("ucTvToken", ucTv);
                        changed = true;
                    }
                }
                String ali = vault.get("ali");
                if (isValidCredentialForDrive("ali", ali)
                        && !ali.equals(obj.optString("token", ""))) {
                    obj.put("token", ali);
                    changed = true;
                }
                String baidu = vault.get("baidu");
                if (isValidCredentialForDrive("baidu", baidu)
                        && !baidu.equals(obj.optString("baiduCookie", ""))) {
                    obj.put("baiduCookie", baidu);
                    changed = true;
                }
                String[][] extCloudFields = {
                    {"115", "cookie115"},
                    {"189", "tianyiCookie"},
                    {"139", "ydCookie"},
                    {"123", "pan123Cookie"},
                    {"pikpak", "pikpakCookie"},
                    {"thunder", "xunleiCookie"}
                };
                for (String[] pair : extCloudFields) {
                    String ev = vault.get(pair[0]);
                    if (isValidCredentialForDrive(pair[0], ev)
                            && !ev.equals(obj.optString(pair[1], ""))) {
                        obj.put(pair[1], ev);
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

    private static String panCacheFileNameForDrive(String drive) {
        if (drive == null) return null;
        switch (drive) {
            case "quark":
            case "uc":
            case "baidu":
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
                addUniqueDir(out, new File(ctx.getFilesDir(), "DuoDuo"));
            }
            File extFiles = ctx.getExternalFilesDir(null);
            if (extFiles != null) {
                addUniqueDir(out, new File(extFiles, "DuoDuo"));
            }
        }
        return out;
    }

    /**
     * Mirrors confirmed vaulted credentials into DuoDuo/Pan JSON cache files ({@code DuoDuo/.quark},
     * {@code DuoDuo/.uc}, {@code DuoDuo/.baidu}, etc.) so Pan-based spiders and Config Centers
     * pick up synced accounts immediately. Pure-JVM testable.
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

    private static int mirrorUcMachineCodeAndScriptCaches(
            Context ctx,
            Map<String, String> unified,
            List<File> primaryTvDirs,
            List<File> secondaryDirs) {
        if (ctx == null || unified == null || unified.isEmpty()) return 0;
        int written = 0;
        // 1. Write uc_machine_code.txt for spiders (hjm/my) that read UC TV deviceId from file.
        try {
            NetdiskStore.UcTvCredential ucTvObj = NetdiskStore.getUcTvCredential(ctx);
            String devId =
                    ucTvObj != null && ucTvObj.deviceId != null ? ucTvObj.deviceId.trim() : "";
            if (!devId.isEmpty()) {
                List<File> dirs = new ArrayList<>();
                if (primaryTvDirs != null) dirs.addAll(primaryTvDirs);
                if (secondaryDirs != null) dirs.addAll(secondaryDirs);
                for (File d : dirs) {
                    if (d != null && ensureWritableDirectory(d)) {
                        if (writeTextIfChanged(new File(d, "uc_machine_code.txt"), devId)) {
                            written++;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        // 2. Mirror credentials into existing DRPY script caches (also purged on logout).
        try {
            File filesDir = ctx.getFilesDir();
            if (filesDir != null) {
                File drpyStateRoot = new File(filesDir, "catpaw/drpy-state");
                if (drpyStateRoot.isDirectory()) {
                    File[] children = drpyStateRoot.listFiles();
                    if (children != null) {
                        for (File child : children) {
                            if (child != null && child.isDirectory()) {
                                if (mergeVaultIntoJsonFile(
                                        new File(child, "local.json"), unified, "", false)) {
                                    written++;
                                }
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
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
                if (cred.equals(user.optString("cookie", "").trim())) return false;
                user.put("cookie", cred);
                root.put("user", user);
                root.remove("vip_type");
                root.remove("member_type");
                return writeTextIfChanged(file, root.toString());
            }
            if ("baidu".equals(drive)) {
                String bduss = extractCookieParam(cred, "BDUSS");
                String stoken = extractCookieParam(cred, "STOKEN");
                String baiduid = extractCookieParam(cred, "BAIDUID");
                String ptoken = extractCookieParam(cred, "PTOKEN");
                if (bduss.isEmpty()) return false;
                JSONObject user = root.optJSONObject("user");
                if (user == null) user = new JSONObject();
                boolean same =
                        cred.equals(user.optString("cookie", "").trim())
                                && bduss.equals(user.optString("bduss", "").trim())
                                && stoken.equals(user.optString("stoken", "").trim());
                if (same) return false;
                user.put("cookie", cred);
                user.put("bduss", bduss);
                user.put("stoken", stoken);
                if (!baiduid.isEmpty()) user.put("baiduid", baiduid);
                if (!ptoken.isEmpty()) user.put("ptoken", ptoken);
                JSONObject cookiesObj = user.optJSONObject("cookies");
                if (cookiesObj != null) {
                    cookiesObj.put("BDUSS", bduss);
                    cookiesObj.put("STOKEN", stoken);
                    if (!baiduid.isEmpty()) cookiesObj.put("BAIDUID", baiduid);
                    if (!ptoken.isEmpty()) cookiesObj.put("PTOKEN", ptoken);
                }
                root.put("user", user);
                root.remove("vip_type");
                return writeTextIfChanged(file, root.toString());
            }
            if ("189".equals(drive) || "123".equals(drive) || "thunder".equals(drive)) {
                if (!cred.startsWith("{")) return false;
                JSONObject login = new JSONObject(cred);
                String username = login.optString("username", "").trim();
                String password = login.optString("password", "").trim();
                if (username.isEmpty() || password.isEmpty()) return false;
                JSONObject target = "189".equals(drive) ? root : root.optJSONObject("user");
                if (target == null) target = new JSONObject();
                if (username.equals(target.optString("username", "").trim())
                        && password.equals(target.optString("password", "").trim())) {
                    return false;
                }
                target.put("username", username);
                target.put("password", password);
                if (!"189".equals(drive)) root.put("user", target);
                return writeTextIfChanged(file, root.toString());
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void clearMatchingPanCache(Context ctx, String drive) {
        String fileName = panCacheFileNameForDrive(drive);
        if (fileName == null) return;
        for (File dir : buildPanCacheDirs(ctx)) {
            if (dir != null && dir.isDirectory()) {
                deleteFileQuietly(new File(dir, fileName));
            }
        }
    }

    static int mirrorVaultToDirectories(
            Map<String, String> vault,
            List<File> primaryTvDirs,
            List<File> secondaryDirs,
            List<File> jsonSearchDirs,
            List<File> catpawStateDirs,
            String orderCsv) {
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
                if (NetdiskStore.DRIVE_UC_TV.equals(drive)) {
                    if (!NetdiskStore.validUcTvToken(cred)) continue;
                    for (String fileName : ucTvWriteTargets()) {
                        File out = new File(dir, fileName);
                        if (writeTextIfChanged(out, cred)) {
                            written++;
                        }
                    }
                    continue;
                }
                if (!isValidCredentialForDrive(drive, cred)) continue;
                for (String fileName : writeTargetsForDrive(drive)) {
                    File out = new File(dir, fileName);
                    if (writeTextIfChanged(out, cred)) {
                        written++;
                    }
                }
                if ("bili".equals(drive)) {
                    try {
                        JSONObject biliJson = new JSONObject();
                        biliJson.put("cookie", cred);
                        biliJson.put("cookie_time", System.currentTimeMillis());
                        if (writeTextIfChanged(
                                new File(dir, ".bilibili_cookie"), biliJson.toString())) {
                            written++;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (orderCsv != null && !orderCsv.trim().isEmpty()) {
                if (writeTextIfChanged(new File(dir, "pan_order.txt"), orderCsv.trim())) {
                    written++;
                }
            }
            if (writeCloudDriveConfigFiles(dir, vault)) {
                written++;
            }
        }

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
                        "tokenm.json", "pan_config.json", "wexfnwconfig.json", "config_center.json"
                    }) {
                if (mergeVaultIntoJsonFile(new File(tvDir, canonicalJson), vault, orderCsv, true)) {
                    written++;
                }
            }
            for (Map.Entry<String, String> entry : vault.entrySet()) {
                if (writePgCredentialFile(tvDir, entry.getKey(), entry.getValue())) {
                    written++;
                }
            }
        }

        if (catpawStateDirs != null) {
            for (File cpDir : catpawStateDirs) {
                if (cpDir == null || !ensureWritableDirectory(cpDir)) continue;
                if (mergeVaultIntoJsonFile(
                        new File(cpDir, "wexfnwconfig.json"), vault, orderCsv, true)) {
                    written++;
                }
            }
        }

        if (jsonSearchDirs != null) {
            for (File dir : jsonSearchDirs) {
                if (dir == null || !dir.isDirectory()) continue;
                sanitizeAndHarvestPgFiles(dir, null, null);
                for (String jsonName : UNIFIED_JSON_NAMES) {
                    File existing = new File(dir, jsonName);
                    if (existing.isFile() && existing.canWrite()) {
                        if (mergeVaultIntoJsonFile(existing, vault, orderCsv, false)) {
                            written++;
                        }
                    }
                }
            }
        }
        return written;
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
                        if (cred.equals(obj.optString("auth", "").trim())) return false;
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
                        if (sameCookie && sameBaidu) return false;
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
                return writeTextIfChanged(pgFile, obj.toString());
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
                obj.remove("member_type");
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

    private static boolean mergeVaultIntoJsonFile(
            File file, Map<String, String> vault, String orderCsv, boolean createIfMissing) {
        if (file == null || vault == null || vault.isEmpty()) return false;
        if (!file.exists() && !createIfMissing) return false;
        JSONObject obj = null;
        if (file.isFile() && file.length() > 0 && file.length() < 512 * 1024) {
            try {
                String raw = Cms.withoutComments(readTextFile(file, 512 * 1024)).trim();
                if (raw.startsWith("{")) {
                    obj = new JSONObject(raw);
                } else if (!raw.isEmpty()) {
                    return false;
                }
            } catch (Throwable ignored) {
                return false;
            }
        }
        if (obj == null) {
            if (!createIfMissing) return false;
            obj = new JSONObject();
        }
        boolean modified = false;
        boolean isWexConfigFile = file.getName().toLowerCase(Locale.ROOT).contains("wexfnwconfig");
        for (Map.Entry<String, String> entry : vault.entrySet()) {
            String drive = entry.getKey();
            String cred = entry.getValue();
            if (NetdiskStore.DRIVE_UC_TV.equals(drive)) {
                if (!NetdiskStore.validUcTvToken(cred)) continue;
            } else if (!isValidCredentialForDrive(drive, cred)) {
                continue;
            }
            String[] keys = canonicalJsonKeysForDrive(drive);
            if (keys.length == 0) continue;

            boolean updatedExistingKey = false;
            for (String k : keys) {
                if (obj.has(k) || createIfMissing) {
                    String cur = obj.optString(k, "").trim();
                    if (cur.startsWith("http://127.0.0.1") || cur.startsWith("https://127.0.0.1")) {
                        updatedExistingKey = true;
                        continue;
                    }
                    if (!cred.equals(cur)) {
                        try {
                            obj.put(k, cred);
                            modified = true;
                        } catch (Throwable ignored) {
                        }
                    }
                    updatedExistingKey = true;
                }
            }
            // Write PG split username/password fields when vault stores JSON or pipe credentials
            String splitUser = "";
            String splitPass = "";
            if (cred.startsWith("{")) {
                try {
                    JSONObject up = new JSONObject(cred);
                    splitUser = up.optString("username", up.optString("userName", "")).trim();
                    splitPass = up.optString("password", up.optString("passWord", "")).trim();
                } catch (Throwable ignored) {
                }
            } else if (("189".equals(drive)
                            || "123".equals(drive)
                            || "thunder".equals(drive)
                            || "pikpak".equals(drive))
                    && cred.contains("|")
                    && !cred.contains(";")) {
                String[] parts = cred.split("\\|", 2);
                if (parts.length == 2 && !parts[0].trim().isEmpty() && !parts[1].trim().isEmpty()) {
                    splitUser = parts[0].trim();
                    splitPass = parts[1].trim();
                }
            }
            if (!splitUser.isEmpty() && !splitPass.isEmpty()) {
                try {
                    if ("123".equals(drive)) {
                        if (!splitUser.equals(obj.optString("pan123_username", ""))) {
                            obj.put("pan123_username", splitUser);
                            modified = true;
                        }
                        if (!splitPass.equals(obj.optString("pan123_password", ""))) {
                            obj.put("pan123_password", splitPass);
                            modified = true;
                        }
                        String pipe = splitUser + "|" + splitPass;
                        if (!pipe.equals(obj.optString("p123Auth", ""))) {
                            obj.put("p123Auth", pipe);
                            modified = true;
                        }
                    } else if ("thunder".equals(drive)) {
                        if (!splitUser.equals(obj.optString("thunder_username", ""))) {
                            obj.put("thunder_username", splitUser);
                            modified = true;
                        }
                        if (!splitPass.equals(obj.optString("thunder_password", ""))) {
                            obj.put("thunder_password", splitPass);
                            modified = true;
                        }
                    } else if ("pikpak".equals(drive)) {
                        if (!splitUser.equals(obj.optString("pikpak_username", ""))) {
                            obj.put("pikpak_username", splitUser);
                            modified = true;
                        }
                        if (!splitPass.equals(obj.optString("pikpak_password", ""))) {
                            obj.put("pikpak_password", splitPass);
                            modified = true;
                        }
                    } else if ("189".equals(drive)) {
                        String pipe = splitUser + "|" + splitPass;
                        if (!pipe.equals(obj.optString("tyAuth", ""))) {
                            obj.put("tyAuth", pipe);
                            modified = true;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (isWexConfigFile) {
                try {
                    if ("115".equals(drive)
                            && !cred.equals(obj.optString("Wex_pan115_cookie", ""))) {
                        obj.put("Wex_pan115_cookie", cred);
                        modified = true;
                    }
                    JSONObject panObj = obj.optJSONObject("pan");
                    if (panObj == null) {
                        panObj = new JSONObject();
                        obj.put("pan", panObj);
                    }
                    JSONObject dObj = panObj.optJSONObject(drive);
                    if (dObj == null) {
                        dObj = new JSONObject();
                        panObj.put(drive, dObj);
                    }
                    String nestedField =
                            ("ali".equals(drive) || NetdiskStore.DRIVE_UC_TV.equals(drive))
                                    ? "token"
                                    : "cookie";
                    if (!cred.equals(dObj.optString(nestedField, ""))) {
                        dObj.put(nestedField, cred);
                        modified = true;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (createIfMissing && !updatedExistingKey) {
                try {
                    obj.put(keys[0], cred);
                    modified = true;
                } catch (Throwable ignored) {
                }
            } else if (createIfMissing && !cred.equals(obj.optString(keys[0], "").trim())) {
                String curPrimary = obj.optString(keys[0], "").trim();
                if (!curPrimary.startsWith("http://127.0.0.1")) {
                    try {
                        obj.put(keys[0], cred);
                        modified = true;
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        if (createIfMissing && orderCsv != null && !orderCsv.trim().isEmpty()) {
            String trimmedOrder = orderCsv.trim();
            if (!trimmedOrder.equals(obj.optString("pan_order", ""))) {
                try {
                    obj.put("pan_order", trimmedOrder);
                    modified = true;
                } catch (Throwable ignored) {
                }
            }
        }
        if (!modified && file.isFile()) return false;
        return writeTextIfChanged(file, obj.toString());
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

    static Object rewriteSiteExtForRuntime(
            Object rawExt,
            String siteName,
            String siteApi,
            Map<String, String> vault,
            int localProxyPort,
            String scope) {
        if (vault == null
                || vault.isEmpty()
                || scope == null
                || scope.isEmpty()
                || UNAUTHORIZED_SCOPE.equals(scope)) {
            return rawExt;
        }
        if ((rawExt == null || (rawExt instanceof String && rawExt.toString().trim().isEmpty()))
                && isGuardCloudDriveSite(siteApi)
                && localProxyPort > 0
                && hasCloudDriveAccount(vault)) rawExt = new JSONObject();
        if (rawExt == null) return null;
        Object enriched = enrichExtObject(rawExt, siteName, siteApi, vault);
        if (localProxyPort <= 0) return enriched;
        if (enriched instanceof String) {
            return rewriteExtStringForRuntime(
                    (String) enriched, siteName, siteApi, localProxyPort, scope, vault);
        }
        if (enriched instanceof JSONObject) {
            String rewritten =
                    rewriteExtStringForRuntime(
                            enriched.toString(), siteName, siteApi, localProxyPort, scope, vault);
            try {
                return new JSONObject(rewritten);
            } catch (Throwable ignored) {
                return enriched;
            }
        }
        return enriched;
    }

    // Pan spider reads the Baidu field as a loopback file URL during spider.init().
    static boolean isPanFileAdapter(String digest, Class<?> type) {
        for (; type != null; type = type.getSuperclass()) {
            if ("com.github.catvod.spider.Pan".equals(type.getName())) return true;
        }
        return false;
    }

    static Object panBaiduExt(Object ext, String scope, Map<String, String> authorized, int port) {
        if (scope.isEmpty()
                || port <= 0
                || !isValidCredentialForDrive("baidu", authorized.get("baidu"))) return ext;
        try {
            String raw = ext == null ? "" : ext.toString().trim();
            JSONObject json = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
            json.put("baidu", grantUrl(SCOPED_ACCOUNT_PATH + scope + "/baidu", port));
            return json;
        } catch (org.json.JSONException unsupported) {
            return ext;
        }
    }

    /**
     * Builds a scoped JSON ext pointing {@code com.github.catvod.spider.Pan} static drive clients
     * at the authorized per-site loopback credential endpoints so Pan-based spiders and Guard
     * wrappers refresh their in-memory singletons after cookie sync.
     */
    static JSONObject panAuthorizedExt(String scope, Map<String, String> authorized, int port) {
        if (scope == null
                || scope.isEmpty()
                || port <= 0
                || authorized == null
                || authorized.isEmpty()) {
            return null;
        }
        String[][] fields = {
            {"quark", "quark"},
            {"uc", "uc"},
            {"ali", "ali"},
            {"baidu", "baidu"},
            {"115", "115"},
            {"123", "123"},
            {"189", "tianyi"},
            {"139", "yd"},
            {"thunder", "xunlei"},
            {"pikpak", "pikpak"}
        };
        JSONObject out = new JSONObject();
        for (String[] pair : fields) {
            String drive = pair[0];
            String val = authorized.get(drive);
            if (!isValidCredentialForDrive(drive, val)) continue;
            try {
                out.put(pair[1], grantUrl(SCOPED_ACCOUNT_PATH + scope + "/" + drive, port));
            } catch (org.json.JSONException ignored) {
            }
        }
        return out.length() > 0 ? out : null;
    }

    static boolean extNeedsLocalFileProxy(Object rawExt) {
        if (rawExt == null) return false;
        String lower = String.valueOf(rawExt).toLowerCase(Locale.ROOT);
        return lower.contains("/file/")
                || lower.contains("file:")
                || lower.contains("clan://")
                || lower.contains("cloud-drive")
                || lower.contains(".txt")
                || lower.contains(".pg")
                || lower.contains("tokenm.json")
                || lower.contains("pan_config.json")
                || lower.contains("tokensecret.json")
                || lower.contains("wexfnwconfig.json")
                || lower.contains("pg_token.json");
    }

    private static boolean isWoggGuard(String siteApi) {
        return "csp_WoGGGuard".equalsIgnoreCase(siteApi);
    }

    static boolean isCloudDriveCapableSite(String siteName, String siteApi) {
        if (isGuardCloudDriveSite(siteApi)) return true;
        String api = siteApi == null ? "" : siteApi.trim().toLowerCase(Locale.ROOT);
        if (api.isEmpty()) return false;
        if (api.startsWith("csp_")) {
            return api.contains("wogg")
                    || api.contains("wobg")
                    || api.contains("mogg")
                    || api.contains("muou")
                    || api.contains("wanou")
                    || api.contains("huban")
                    || api.contains("ouge")
                    || api.contains("labi")
                    || api.contains("duoduo")
                    || api.contains("zhizhen")
                    || api.contains("mihdr")
                    || api.contains("erxiao")
                    || api.contains("shandian")
                    || api.contains("lightning")
                    || api.contains("woniu")
                    || api.contains("kuaiying")
                    || api.contains("jutou")
                    || api.contains("guanying")
                    || api.contains("xiaopan")
                    || api.contains("yunpan")
                    || api.contains("yunchao")
                    || api.contains("pansou")
                    || api.contains("pansearch")
                    || api.contains("tgyunpan")
                    || api.contains("xiaozhitiao")
                    || api.contains("paper")
                    || api.contains("yiso")
                    || api.contains("upyun")
                    || api.contains("panta")
                    || api.contains("quark")
                    || api.equals("csp_ali")
                    || api.startsWith("csp_ali_")
                    || api.contains("alipan")
                    || api.contains("aliyun")
                    || api.contains("_ali")
                    || api.contains("baidu")
                    || api.equals("csp_uc")
                    || api.startsWith("csp_uc_")
                    || api.contains("ucpan")
                    || api.contains("ucdrive")
                    || api.contains("_uc")
                    || api.contains("115")
                    || api.contains("123")
                    || api.contains("189")
                    || api.contains("tianyi")
                    || api.contains("yidong")
                    || api.contains("pikpak")
                    || api.contains("xunlei")
                    || api.contains("thunder")
                    || api.equals("csp_pan")
                    || api.startsWith("csp_pan")
                    || api.startsWith("csp_push");
        }
        String name = siteName == null ? "" : siteName.trim().toLowerCase(Locale.ROOT);
        String merged = name + " " + api;
        return merged.contains("玩偶")
                || merged.contains("wogg")
                || merged.contains("木偶")
                || merged.contains("muou")
                || merged.contains("蜡笔")
                || merged.contains("欧歌")
                || merged.contains("多多")
                || merged.contains("虎斑")
                || merged.contains("至臻")
                || merged.contains("二小")
                || merged.contains("闪电")
                || merged.contains("云盘")
                || merged.contains("网盘")
                || merged.contains("盘搜")
                || merged.contains("夸克")
                || merged.contains("阿里")
                || merged.contains("百度")
                || merged.contains("天翼")
                || merged.contains("移动云")
                || name.contains("115")
                || merged.contains("115pan")
                || merged.contains("pan115")
                || api.matches(".*(?:^|[/._-])115(?:[_.-]|\\.(?:js|py)\\b).*")
                || merged.contains("123盘")
                || merged.contains("纸条")
                || merged.contains("易搜")
                || merged.contains("盘他");
    }

    static String rewriteRuntimeLoopbackAccountUrl(
            Context ctx, String rawUrl, int localProxyPort, String scope) {
        if (ctx == null
                || rawUrl == null
                || localProxyPort <= 0
                || scope == null
                || scope.isEmpty()
                || UNAUTHORIZED_SCOPE.equals(scope)) {
            return rawUrl;
        }
        MainActivity active = MainActivity.activeActivity;
        if (PrivacySpace.active || (active != null && active.privateMode)) return rawUrl;
        String trimmed = rawUrl.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.contains("grant=")) return rawUrl;
        boolean loopbackFile =
                lower.startsWith("http://127.0.0.1:9978/file/")
                        || lower.startsWith("http://localhost:9978/file/")
                        || lower.startsWith("http://127.0.0.1:" + localProxyPort + "/file/")
                        || lower.startsWith("http://localhost:" + localProxyPort + "/file/")
                        || lower.startsWith("clan://");
        if (!loopbackFile) return rawUrl;
        Map<String, String> vault = authorizedSiteAccounts(ctx, scope);
        if (vault.isEmpty()) return rawUrl;
        String mapped = mapTokenPointerUrl(trimmed, localProxyPort, scope, vault);
        if (mapped != null && mapped.contains("?grant=") && mapped.endsWith("+")) {
            return mapped.substring(0, mapped.length() - 1);
        }
        return mapped;
    }

    static boolean isGuardCloudDriveSite(String siteApi) {
        if (siteApi == null) return false;
        if (isWoggGuard(siteApi)) return true;
        String lower = siteApi.trim().toLowerCase(Locale.ROOT);
        if (!lower.startsWith("csp_") || !lower.endsWith("guard")) return false;
        return lower.equals("csp_uussguard")
                || lower.equals("csp_pushguard")
                || lower.contains("wogg")
                || lower.contains("mydrive")
                || lower.contains("config")
                || lower.contains("muou")
                || lower.contains("mogg")
                || lower.contains("wanou")
                || lower.contains("yunchao")
                || lower.contains("yunpan")
                || lower.contains("pan")
                || lower.contains("quark")
                || lower.contains("uc")
                || lower.contains("ali")
                || lower.contains("baidu")
                || lower.contains("115")
                || lower.contains("123")
                || lower.contains("tiany")
                || lower.contains("huban")
                || lower.contains("ouge")
                || lower.contains("labi")
                || lower.contains("zhizhen")
                || lower.contains("duoduo")
                || lower.contains("mihdr")
                || lower.contains("erxiao")
                || lower.contains("lightning")
                || lower.contains("shandian")
                || lower.contains("juju")
                || lower.contains("qij")
                || lower.contains("zps");
    }

    private static boolean hasCloudDriveAccount(Map<String, String> vault) {
        return vault.containsKey("quark")
                || vault.containsKey("uc")
                || vault.containsKey("uc_tv")
                || vault.containsKey("ali")
                || vault.containsKey("baidu")
                || vault.containsKey("115")
                || vault.containsKey("123")
                || vault.containsKey("189")
                || vault.containsKey("pan115")
                || vault.containsKey("pan123")
                || vault.containsKey("tianyi");
    }

    private static boolean rewriteJsonPointersRecursive(
            JSONObject obj,
            String siteName,
            String siteApi,
            int localProxyPort,
            String scope,
            Map<String, String> vault,
            int depth)
            throws org.json.JSONException {
        if (obj == null || depth > 4) return false;
        boolean changed = false;
        Iterator<String> it = obj.keys();
        List<String> keys = new ArrayList<>();
        while (it.hasNext()) keys.add(it.next());
        boolean hasAccountField = false;
        for (String k : keys) {
            Object v = obj.opt(k);
            boolean accountField =
                    "Cloud-drive".equalsIgnoreCase(k) || "cloud_drive".equalsIgnoreCase(k);
            hasAccountField |= accountField;
            if (v instanceof JSONObject) {
                if (rewriteJsonPointersRecursive(
                        (JSONObject) v,
                        siteName,
                        siteApi,
                        localProxyPort,
                        scope,
                        vault,
                        depth + 1)) {
                    changed = true;
                }
                continue;
            }
            if (!(v instanceof String)
                    && !(accountField && depth == 0 && isGuardCloudDriveSite(siteApi))) {
                continue;
            }
            String s = v instanceof String ? (String) v : "";
            String mapped;
            if (accountField && !scope.isEmpty() && hasCloudDriveAccount(vault)) {
                mapped =
                        grantUrl(SCOPED_ACCOUNT_PATH + scope + "/cloud-drive.json", localProxyPort);
            } else {
                mapped = mapTokenPointerUrl(s, localProxyPort, scope, vault);
            }
            if (!s.equals(mapped)) {
                obj.put(k, mapped);
                changed = true;
            }
        }
        // Some FTY Guard Pan subscription variants omit the optional login configuration.
        // Supply it at runtime after consent so the spider can use the existing account.
        if (depth == 0
                && isGuardCloudDriveSite(siteApi)
                && !scope.isEmpty()
                && hasCloudDriveAccount(vault)
                && !hasAccountField) {
            obj.put(
                    "Cloud-drive",
                    grantUrl(SCOPED_ACCOUNT_PATH + scope + "/cloud-drive.json", localProxyPort));
            changed = true;
        }
        return changed;
    }

    private static String rewriteExtStringForRuntime(
            String raw,
            String siteName,
            String siteApi,
            int localProxyPort,
            String scope,
            Map<String, String> vault) {
        if (raw == null || localProxyPort <= 0) return raw;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return raw;
        if (trimmed.contains("$$$")) {
            String[] segments = trimmed.split("\\$\\$\\$", -1);
            boolean segChanged = false;
            for (int i = 0; i < segments.length; i++) {
                String seg = segments[i];
                String mapped =
                        rewriteExtStringForRuntime(
                                seg, siteName, siteApi, localProxyPort, scope, vault);
                if (!seg.equals(mapped)) {
                    segments[i] = mapped;
                    segChanged = true;
                }
            }
            if (segChanged) {
                StringBuilder joined = new StringBuilder();
                for (int i = 0; i < segments.length; i++) {
                    if (i > 0) joined.append("$$$");
                    joined.append(segments[i]);
                }
                return joined.toString();
            }
            return raw;
        }
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            try {
                JSONObject obj = new JSONObject(trimmed);
                boolean changed =
                        rewriteJsonPointersRecursive(
                                obj, siteName, siteApi, localProxyPort, scope, vault, 0);
                return changed ? obj.toString() : raw;
            } catch (Throwable ignored) {
                return raw;
            }
        }
        return mapTokenPointerUrl(trimmed, localProxyPort, scope, vault);
    }

    private static String mapTokenPointerUrl(
            String rawPointer, int localProxyPort, String scope, Map<String, String> vault) {
        if (rawPointer == null || localProxyPort <= 0) return rawPointer;
        String s = rawPointer.trim();
        if (s.isEmpty()) return rawPointer;
        boolean plusSuffix = false;
        if (s.endsWith("+") && s.length() > 1) {
            plusSuffix = true;
            s = s.substring(0, s.length() - 1).trim();
        }
        String lower = s.toLowerCase(Locale.ROOT);
        int qIdx = lower.indexOf('?');
        String cleanLower = qIdx >= 0 ? lower.substring(0, qIdx) : lower;
        String prefix9978 = "http://127.0.0.1:9978/file/";
        String localhost9978 = "http://localhost:9978/file/";
        String prefixLocal = "http://127.0.0.1:" + localProxyPort + "/file/";
        String localhostLocal = "http://localhost:" + localProxyPort + "/file/";
        String name;
        if (cleanLower.startsWith(prefix9978)) {
            name = cleanLower.substring(prefix9978.length());
        } else if (cleanLower.startsWith(localhost9978)) {
            name = cleanLower.substring(localhost9978.length());
        } else if (cleanLower.startsWith(prefixLocal)) {
            name = cleanLower.substring(prefixLocal.length());
        } else if (cleanLower.startsWith(localhostLocal)) {
            name = cleanLower.substring(localhostLocal.length());
        } else {
            name = cleanLower;
        }
        if (name.startsWith("clan://localhost/"))
            name = name.substring("clan://localhost/".length());
        else if (name.startsWith("clan://")) name = name.substring("clan://".length());
        if (name.startsWith("file:///sdcard/")) name = name.substring("file:///sdcard/".length());
        else if (name.startsWith("file:///storage/emulated/0/"))
            name = name.substring("file:///storage/emulated/0/".length());
        else if (name.startsWith("file:///")) name = name.substring("file:///".length());
        else if (name.startsWith("file://")) name = name.substring("file://".length());
        while (name.startsWith("./")) name = name.substring(2);
        while (name.startsWith("/")) name = name.substring(1);
        if (name.startsWith("tv/")) name = name.substring(3);
        else if (name.startsWith("tvbox/")) name = name.substring(6);
        else if (name.startsWith("tvdata/cookie/"))
            name = name.substring("tvdata/cookie/".length());

        if ("tvfan/cloud-drive.txt".equals(name) || "cloud-drive.txt".equals(name)) {
            if (scope.isEmpty() || !hasCloudDriveAccount(vault)) return rawPointer;
            return grantUrl(SCOPED_ACCOUNT_PATH + scope + "/cloud-drive.json", localProxyPort);
        }

        if (!isAccountFileName(name)) {
            // Also redirect remote/relative unified token config pointers (e.g.
            // remote /lib/tokenm.json or ./lib/pan_config.json) to the synced local file
            // when this site is explicitly authorized.
            int slash = cleanLower.lastIndexOf('/');
            String tail = slash >= 0 ? cleanLower.substring(slash + 1) : cleanLower;
            if (!scope.isEmpty() && java.util.Arrays.asList(UNIFIED_JSON_NAMES).contains(tail)) {
                return grantUrl("/file/TV/" + tail, localProxyPort) + (plusSuffix ? "+" : "");
            }
            return rawPointer;
        }
        if (java.util.Arrays.asList(exactFilesForDrive(NetdiskStore.DRIVE_UC_TV)).contains(name)) {
            if (!scope.isEmpty() && vault.containsKey(NetdiskStore.DRIVE_UC_TV)) {
                return grantUrl(
                        SCOPED_ACCOUNT_PATH + scope + "/" + NetdiskStore.DRIVE_UC_TV,
                        localProxyPort);
            }
            return rawPointer;
        }
        for (String drive : SUPPORTED_DRIVES) {
            if (java.util.Arrays.asList(exactFilesForDrive(drive)).contains(name)) {
                if (scope.isEmpty() || !vault.containsKey(drive)) return rawPointer;
                return grantUrl(SCOPED_ACCOUNT_PATH + scope + "/" + drive, localProxyPort);
            }
        }
        String pgDrive = driveForPgCacheFile(name);
        if (pgDrive != null && !vault.containsKey(pgDrive)) {
            return rawPointer;
        }
        if (scope.isEmpty()) return rawPointer;
        return grantUrl("/file/TV/" + name, localProxyPort) + (plusSuffix ? "+" : "");
    }

    private static String grantUrl(String path, int localProxyPort) {
        synchronized (fileGrants) {
            String key = fileGrants.get(path);
            if (key == null) {
                key = java.util.UUID.randomUUID().toString();
                fileGrants.put(path, key);
            }
            return "http://127.0.0.1:" + localProxyPort + path + "?grant=" + key;
        }
    }

    static boolean isAccountFileName(String name) {
        if (name == null || name.isEmpty()) return false;
        String lower = name.trim().toLowerCase(Locale.ROOT);
        for (String u : UNIFIED_JSON_NAMES) {
            if (u.equalsIgnoreCase(lower)) return true;
        }
        for (String u : exactFilesForDrive(NetdiskStore.DRIVE_UC_TV)) {
            if (u.equalsIgnoreCase(lower)) return true;
        }
        for (String u : ucTvWriteTargets()) {
            if (u.equalsIgnoreCase(lower)) return true;
        }
        for (String drive : SUPPORTED_DRIVES) {
            if (java.util.Arrays.asList(exactFilesForDrive(drive)).contains(lower)) return true;
            for (String pg : allPgCacheFilesForDrive(drive)) {
                if (pg.equalsIgnoreCase(lower)) return true;
            }
        }
        return false;
    }

    static boolean hasFileGrant(String path, String key) {
        synchronized (fileGrants) {
            return key != null && !key.isEmpty() && key.equals(fileGrants.get(path));
        }
    }

    static String enrichExtJson(
            String rawExt, String siteName, String siteApi, Map<String, String> vault) {
        if (rawExt == null || vault == null || vault.isEmpty()) return rawExt;
        String trimmed = rawExt.trim();
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return rawExt;
        try {
            JSONObject obj = new JSONObject(trimmed);
            String driveHint = detectDriveHint(siteName, siteApi);
            boolean changed = fillCredentialFields(obj, driveHint, vault, 0);
            boolean nonGuardCloudSite =
                    !isGuardCloudDriveSite(siteApi) && isCloudDriveCapableSite(siteName, siteApi);
            if (nonGuardCloudSite) {
                String[][] siblingKeys = {
                    {"quark", "quark_cookie"},
                    {"uc", "uc_cookie"},
                    {NetdiskStore.DRIVE_UC_TV, "uc_token"},
                    {"ali", "ali_token"},
                    {"baidu", "baidu_cookie"},
                    {"115", "115_cookie"},
                    {"189", "189_cookie"},
                    {"189", "tianyi_cookie"},
                    {"139", "139_cookie"},
                    {"123", "123_cookie"},
                    {"123", "pan123_cookie"},
                    {"thunder", "xunlei_cookie"},
                    {"pikpak", "pikpak_cookie"}
                };
                for (String[] pair : siblingKeys) {
                    String dk = pair[0];
                    String jk = pair[1];
                    String cred = vault.get(dk);
                    boolean credOk =
                            NetdiskStore.DRIVE_UC_TV.equals(dk)
                                    ? NetdiskStore.validUcTvToken(cred)
                                    : isValidCredentialForDrive(dk, cred);
                    if (!credOk) continue;
                    Object cur = obj.opt(jk);
                    if (cur == null || cur == JSONObject.NULL) {
                        obj.put(jk, cred);
                        changed = true;
                    } else if (cur instanceof String) {
                        String curStr = ((String) cur).trim();
                        boolean curOk =
                                !curStr.isEmpty()
                                        && (NetdiskStore.DRIVE_UC_TV.equals(dk)
                                                ? NetdiskStore.validUcTvToken(curStr)
                                                : isValidCredentialForDrive(dk, curStr));
                        if (!curOk && !curStr.contains("://")) {
                            obj.put(jk, cred);
                            changed = true;
                        }
                    }
                }
            }
            String mergedLabel =
                    ((siteName == null ? "" : siteName) + " " + (siteApi == null ? "" : siteApi))
                            .toLowerCase(Locale.ROOT);
            boolean woggOrQuarkPrimary =
                    nonGuardCloudSite
                            && ("quark".equals(driveHint)
                                    || mergedLabel.contains("wogg")
                                    || mergedLabel.contains("wobg")
                                    || mergedLabel.contains("mogg")
                                    || mergedLabel.contains("wanou")
                                    || mergedLabel.contains("玩偶"));
            if (woggOrQuarkPrimary && isValidCredentialForDrive("quark", vault.get("quark"))) {
                Object cookieSlot = obj.opt("cookie");
                if (cookieSlot == null || cookieSlot == JSONObject.NULL) {
                    obj.put("cookie", vault.get("quark"));
                    changed = true;
                } else if (cookieSlot instanceof String) {
                    String old = ((String) cookieSlot).trim();
                    if ((old.isEmpty()
                                    || "null".equalsIgnoreCase(old)
                                    || isValidCredentialForDrive("quark", old))
                            && !old.contains("://")
                            && !vault.get("quark").equals(old)) {
                        obj.put("cookie", vault.get("quark"));
                        changed = true;
                    }
                }
            }
            return changed ? obj.toString() : rawExt;
        } catch (Throwable ignored) {
            return rawExt;
        }
    }

    private static boolean fillCredentialFields(
            JSONObject obj, String hint, Map<String, String> vault, int depth)
            throws org.json.JSONException {
        if (depth > 4) return false;
        boolean changed = false;
        for (Iterator<String> it = obj.keys(); it.hasNext(); ) {
            String key = it.next();
            Object value = obj.opt(key);
            String drive = driveForJsonOrPrefKey(key);
            if (value instanceof JSONObject) {
                // Generic cookie/token slots inherit only an explicitly named provider section.
                changed |= fillCredentialFields((JSONObject) value, drive, vault, depth + 1);
                continue;
            }
            if (!(value instanceof String)) continue;
            boolean generic = "cookie".equalsIgnoreCase(key) || "token".equalsIgnoreCase(key);
            if (generic) drive = hint;
            if (drive == null
                    || (!generic
                            && !isCredentialLikeKey(key)
                            && NetdiskStore.normalizeDriveKey(key).isEmpty())) continue;
            String old = ((String) value).trim();
            String next = vault.get(drive);
            if (!isValidCredentialForDrive(drive, next) || next.equals(old)) continue;
            if (!old.isEmpty()
                    && !"null".equalsIgnoreCase(old)
                    && (!isValidCredentialForDrive(drive, old) || old.contains("://"))) continue;
            obj.put(key, next);
            changed = true;
        }
        return changed;
    }

    private static String detectDriveHint(String siteName, String siteApi) {
        String combined =
                ((siteName == null ? "" : siteName) + " " + (siteApi == null ? "" : siteApi))
                        .toLowerCase(Locale.ROOT);
        String core = NetdiskStore.detectDriveKeyFromLineName(siteName);
        String api = NetdiskStore.detectDriveKeyFromLineName(siteApi);
        if (!core.isEmpty() && !api.isEmpty() && !api.equals(core)) return null;
        if (!core.isEmpty() || !api.isEmpty()) return core.isEmpty() ? api : core;
        if (combined.contains("guangya") || combined.contains("光鸭") || combined.contains("光雅"))
            return "guangya";
        if (combined.contains("pikpak") || combined.contains("派克")) return "pikpak";
        if (combined.contains("115")) return "115";
        if (combined.contains("189") || combined.contains("天翼")) return "189";
        if (combined.contains("139") || combined.contains("移动云")) return "139";
        if (combined.contains("123")) return "123";
        if (combined.contains("thunder") || combined.contains("迅雷")) return "thunder";
        if (combined.contains("bili") || combined.contains("哔哩")) return "bili";
        return null;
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
        if (ctx.getFilesDir() != null) {
            addUniqueDir(out, new File(ctx.getFilesDir(), "TV"));
            addUniqueDir(out, new File(ctx.getFilesDir(), "TVBox"));
        }
        File extFiles = ctx.getExternalFilesDir(null);
        if (extFiles != null) {
            addUniqueDir(out, new File(extFiles, "TV"));
            addUniqueDir(out, new File(extFiles, "TVBox"));
        }
        if (ctx.getCacheDir() != null) {
            addUniqueDir(out, new File(ctx.getCacheDir(), "TV"));
            addUniqueDir(out, new File(ctx.getCacheDir(), "TVBox"));
        }
        try {
            File extRoot = Environment.getExternalStorageDirectory();
            if (extRoot != null) {
                for (String name : new String[] {"TV", "TVBox"}) {
                    File extDir = new File(extRoot, name);
                    if ((extDir.isDirectory() && extDir.canWrite()) || extRoot.canWrite()) {
                        addUniqueDir(out, extDir);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static List<File> buildSecondaryWriteDirs(Context ctx) {
        List<File> out = new ArrayList<>();
        if (ctx.getFilesDir() != null) {
            addUniqueDir(out, ctx.getFilesDir());
            // Always pre-seed tvfan/fatcat/AiWex and Dongli TVData/cookie so spiders read synced
            // credentials on first launch without requiring an initial failure pass.
            for (String sub : new String[] {"tvfan", "fatcat", "AiWex", "TVData/cookie"}) {
                addUniqueDir(out, new File(ctx.getFilesDir(), sub));
            }
            for (String sub :
                    new String[] {
                        "tv", "tvbox", "tv_config", "wex", "Wex", "aiwex", "wexfnw", "pan", "pg"
                    }) {
                File d = new File(ctx.getFilesDir(), sub);
                if (d.isDirectory()) addUniqueDir(out, d);
            }
        }
        File extFiles = ctx.getExternalFilesDir(null);
        if (extFiles != null) {
            addUniqueDir(out, new File(extFiles, "TVData/cookie"));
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

    private static List<File> buildCatpawStateDirs(Context ctx, List<Cms.Config> configs) {
        List<File> out = new ArrayList<>();
        if (ctx.getFilesDir() == null) return out;
        File catpawRoot = new File(ctx.getFilesDir(), "catpaw");
        addUniqueDir(out, catpawRoot);
        addUniqueDir(out, new File(catpawRoot, "state"));
        File[] children = catpawRoot.isDirectory() ? catpawRoot.listFiles() : null;
        if (children != null) {
            for (File c : children) {
                if (c != null && c.isDirectory()) {
                    String name = c.getName();
                    if (name.length() >= 16
                            && !"state".equals(name)
                            && !"drpy-state".equals(name)) {
                        addUniqueDir(out, new File(c, "state"));
                    }
                }
            }
        }
        if (configs != null) {
            for (Cms.Config cfg : configs) {
                if (cfg == null || cfg.sites == null) continue;
                for (Cms.Site s : cfg.sites) {
                    if (s == null || s.api == null || !s.api.startsWith("catpaw://")) continue;
                    String rest = s.api.substring("catpaw://".length()).trim();
                    int cut = rest.indexOf('/');
                    if (cut >= 0) rest = rest.substring(0, cut);
                    int q = rest.indexOf('?');
                    if (q >= 0) rest = rest.substring(0, q);
                    if (rest.matches("[a-zA-Z0-9_-]{8,128}")) {
                        addUniqueDir(out, new File(new File(catpawRoot, rest), "state"));
                    }
                }
            }
        }
        return out;
    }

    private static List<File> buildHarvestDirs(Context ctx) {
        List<File> dirs = new ArrayList<>();
        List<File> roots = new ArrayList<>();
        roots.add(ctx.getFilesDir());
        roots.add(ctx.getCacheDir());
        roots.add(ctx.getExternalFilesDir(null));
        roots.add(ctx.getExternalCacheDir());
        try {
            File extRoot = Environment.getExternalStorageDirectory();
            if (extRoot != null) {
                roots.add(new File(extRoot, "TV"));
                roots.add(new File(extRoot, "TVBox"));
                roots.add(new File(extRoot, "TVData/cookie"));
                roots.add(new File(extRoot, "tvbox/TV"));
                roots.add(new File(extRoot, "Download/TV"));
            }
        } catch (Throwable ignored) {
        }
        String[] subs = {
            "TV",
            "TVBox",
            "tv",
            "tvbox",
            "tv_config",
            "tvfan",
            "fatcat",
            "AiWex",
            "aiwex",
            "Wex",
            "wex",
            "wexfnw",
            "pan",
            "pg",
            "ok",
            "cfg",
            "config",
            "token",
            "cookie",
            "drive",
            "catvod",
            "box",
            "catpaw",
            "catpaw/state"
        };
        for (File r : roots) {
            if (r == null || !r.isDirectory()) continue;
            addUniqueDir(dirs, r);
            for (String sub : subs) {
                File s = new File(r, sub);
                if (s.isDirectory()) addUniqueDir(dirs, s);
            }
        }
        if (ctx.getFilesDir() != null) {
            File cpRoot = new File(ctx.getFilesDir(), "catpaw");
            File[] children = cpRoot.isDirectory() ? cpRoot.listFiles() : null;
            if (children != null) {
                for (File c : children) {
                    if (c != null && c.isDirectory()) {
                        File st = new File(c, "state");
                        if (st.isDirectory()) addUniqueDir(dirs, st);
                    }
                }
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

    static boolean matchesExtendedJsAccount(Cms.Site site, String drive) {
        if (site == null || drive == null) return false;
        if (AccountPanel.isLikelyConfigCenterSite(site)) return true;
        if ("bili".equals(drive) && BiliPlayback.matches(site, null, null)) return true;
        return drive.equals(detectDriveHint(site.name, site.api))
                || drive.equals(detectDriveHint(site.key, ""));
    }

    private static void writeJsSiteStorageForKey(
            Context ctx, Cms.Site site, String siteKey, Map<String, String> vault) {
        if (ctx == null || siteKey == null || siteKey.isEmpty() || vault == null || vault.isEmpty())
            return;
        try {
            SharedPreferences qjsSp =
                    ctx.getSharedPreferences("js-source-" + sha256(siteKey), Context.MODE_PRIVATE);
            SharedPreferences.Editor qjsEd = qjsSp.edit();
            boolean qjsChanged = false;

            SharedPreferences wvSp =
                    ctx.getSharedPreferences("wvjs-source-" + sha16(siteKey), Context.MODE_PRIVATE);
            SharedPreferences.Editor wvEd = wvSp.edit();
            boolean wvChanged = false;

            for (Map.Entry<String, String> entry : vault.entrySet()) {
                String drive = entry.getKey();
                String cred = entry.getValue();
                if (!isValidCredentialForDrive(drive, cred)) continue;
                String primaryField = "ali".equals(drive) ? "token" : "cookie";

                String q1 = drive + "\n" + primaryField;
                String q2 = drive + "_cookie\n" + primaryField;
                String w1 = drive + ":" + primaryField;
                String w2 = drive + "_cookie:" + primaryField;
                // New extended sessions belong to the selected provider. A multi-drive
                // script can also declare its own slots separately in either engine.
                boolean knownSite = isCoreDrive(drive) || matchesExtendedJsAccount(site, drive);
                if ((knownSite || qjsSp.contains(q1) || qjsSp.contains(q2))
                        && !cred.equals(qjsSp.getString(q1, ""))) {
                    qjsEd.putString(q1, cred);
                    qjsChanged = true;
                }
                if (qjsSp.contains(q2) && !cred.equals(qjsSp.getString(q2, ""))) {
                    qjsEd.putString(q2, cred);
                    qjsChanged = true;
                }

                if ((knownSite || wvSp.contains(w1) || wvSp.contains(w2))
                        && !cred.equals(wvSp.getString(w1, ""))) {
                    wvEd.putString(w1, cred);
                    wvChanged = true;
                }
                if (wvSp.contains(w2) && !cred.equals(wvSp.getString(w2, ""))) {
                    wvEd.putString(w2, cred);
                    wvChanged = true;
                }
            }
            if (qjsChanged) qjsEd.apply();
            if (wvChanged) wvEd.apply();
        } catch (Throwable ignored) {
        }
    }

    private static void mirrorToJsSites(
            Context ctx, Cms.Config config, int depotIdx, Map<String, String> vault) {
        if (ctx == null
                || config == null
                || config.sites == null
                || vault == null
                || vault.isEmpty()) return;
        for (Cms.Site s : config.sites) {
            if (s == null || s.key == null || s.key.isEmpty()) continue;
            if (!JsEngine.eligible(s)) continue;
            writeJsSiteStorageForKey(ctx, s, s.key, vault);
            if (s.originalKey != null && !s.originalKey.isEmpty() && !s.originalKey.equals(s.key)) {
                writeJsSiteStorageForKey(ctx, s, s.originalKey, vault);
            }
            if (depotIdx >= 0) {
                writeJsSiteStorageForKey(ctx, s, "d" + depotIdx + ":" + s.key, vault);
                writeJsSiteStorageForKey(ctx, s, "d" + (depotIdx + 1) + ":" + s.key, vault);
            }
        }
    }

    private static void mirrorToExistingSpiderSharedPrefs(
            Context ctx, List<File> prefXmlFiles, Map<String, String> vault) {
        if (ctx == null || vault == null || vault.isEmpty()) return;
        Set<String> prefNames = new LinkedHashSet<>();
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
                Set<String> observedKeys = observedPluginPrefKeys(prefName);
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
                                        if (fillCredentialFields(
                                                obj,
                                                drive,
                                                Collections.singletonMap(drive, cred),
                                                0)) {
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
                                    // Never overwrite an encoded/encrypted spider-private blob.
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

    /**
     * Collects all subscription configs (active + {@link ConfigLibrary}) and all multi-depot
     * ({@code _marco_depots}) child configs, optionally fetching uncached HTTP(S) child depots.
     */
    private static Set<String> collectAllSubscriptionsAndDepots(
            final MainActivity a,
            final Cms.Config activeConfig,
            final Cms.Config extraConfig,
            final boolean fetchUncachedDepots,
            List<Cms.Config> outSubscriptions,
            Map<String, Cms.Config> outDepots,
            List<String> activeDepotOrderUrls) {
        if (activeConfig != null) {
            outSubscriptions.add(activeConfig);
        }
        if (extraConfig != null && extraConfig != activeConfig) {
            outSubscriptions.add(extraConfig);
        }

        // 1. Enumerate saved subscriptions in ConfigLibrary
        Set<String> seenOrigins = new LinkedHashSet<>();
        if (activeConfig != null && activeConfig.origin != null && !activeConfig.origin.isEmpty()) {
            seenOrigins.add(activeConfig.origin);
        }
        if (extraConfig != null && extraConfig.origin != null && !extraConfig.origin.isEmpty()) {
            seenOrigins.add(extraConfig.origin);
        }
        if (a != null && a.configStore != null && a.configStore.directory != null) {
            try {
                ConfigLibrary lib = new ConfigLibrary(a.configStore.directory);
                for (ConfigLibrary.Entry entry : lib.entries()) {
                    if (entry == null) continue;
                    try {
                        String raw = lib.raw(entry);
                        if (raw == null || raw.trim().isEmpty()) continue;
                        Cms.Config parsed = Cms.parseConfig(raw, entry.origin);
                        if (parsed != null) {
                            SourcePicker.applyEdits(a, parsed, entry.origin);
                            if (activeConfig == null || !seenOrigins.contains(entry.origin)) {
                                outSubscriptions.add(parsed);
                                if (entry.origin != null && !entry.origin.isEmpty()) {
                                    seenOrigins.add(entry.origin);
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        // 2. Collect all multi-depot URLs across active & saved subscriptions
        Set<String> allDepotUrls = new LinkedHashSet<>();
        if (activeConfig != null && activeConfig.depots != null) {
            for (int i = 0; i < activeConfig.depots.length(); i++) {
                JSONObject item = activeConfig.depots.optJSONObject(i);
                String u = item == null ? "" : item.optString("url", "").trim();
                activeDepotOrderUrls.add(u);
                if (!u.isEmpty()) allDepotUrls.add(u);
            }
        }
        for (Cms.Config sub : outSubscriptions) {
            if (sub == null || sub.depots == null) continue;
            for (int i = 0; i < sub.depots.length(); i++) {
                JSONObject item = sub.depots.optJSONObject(i);
                String u = item == null ? "" : item.optString("url", "").trim();
                if (!u.isEmpty()) allDepotUrls.add(u);
            }
        }

        // 3. Include already-cached depots
        Map<String, Cms.Config> cachedDepots = MobileSearchPage.snapshotCachedDepotConfigs();
        for (Map.Entry<String, Cms.Config> e : cachedDepots.entrySet()) {
            if (e.getKey() != null && e.getValue() != null) {
                outDepots.put(e.getKey(), e.getValue());
            }
        }

        // 4. Fetch uncached HTTP(S) multi-depot child configs when explicitly requested
        if (fetchUncachedDepots && a != null && !allDepotUrls.isEmpty()) {
            List<String> toFetch = new ArrayList<>();
            for (String u : allDepotUrls) {
                if (u == null || u.isEmpty()) continue;
                if (outDepots.containsKey(u)) continue;
                if (Cms.isHttp(u)) {
                    toFetch.add(u);
                    if (toFetch.size() >= MAX_UNCACHED_DEPOTS) break;
                }
            }
            if (!toFetch.isEmpty()) {
                ExecutorService pool =
                        Executors.newFixedThreadPool(
                                Math.min(DEPOT_FETCH_POOL_SIZE, toFetch.size()));
                try {
                    List<Callable<Map.Entry<String, Cms.Config>>> tasks = new ArrayList<>();
                    for (final String depotUrl : toFetch) {
                        tasks.add(
                                () -> {
                                    try {
                                        String raw = SourceController.fetchImport(a, depotUrl);
                                        if (raw == null || raw.trim().isEmpty()) return null;
                                        Cms.Config parsed = Cms.parseConfig(raw, depotUrl);
                                        if (parsed != null) {
                                            SourcePicker.applyEdits(a, parsed, depotUrl);
                                            MobileSearchPage.putCachedDepotConfig(depotUrl, parsed);
                                        }
                                        return new java.util.AbstractMap.SimpleEntry<>(
                                                depotUrl, parsed);
                                    } catch (Throwable ignored) {
                                        return null;
                                    }
                                });
                    }
                    List<Future<Map.Entry<String, Cms.Config>>> futures =
                            pool.invokeAll(tasks, DEPOT_FETCH_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                    for (Future<Map.Entry<String, Cms.Config>> f : futures) {
                        try {
                            if (f.isDone() && !f.isCancelled()) {
                                Map.Entry<String, Cms.Config> res = f.get();
                                if (res != null && res.getValue() != null) {
                                    outDepots.put(res.getKey(), res.getValue());
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    pool.shutdownNow();
                }
            }
        }
        return allDepotUrls;
    }

    // An offline child of a still-subscribed depot can retain its exact previous grants.
    // A removed depot, changed account or newly seen site must be evaluated again.
    static Set<String> depotGrantRecords(
            Set<String> subscribed,
            Map<String, Cms.Config> loaded,
            Set<String> previous,
            boolean sameAccounts,
            Set<String> allowed) {
        Set<String> records = new LinkedHashSet<>();
        Set<String> unavailable = new LinkedHashSet<>();
        for (String address : subscribed) {
            String depot = sha256(address);
            Cms.Config cfg = loaded.get(address);
            if (cfg == null) {
                unavailable.add(depot);
                continue;
            }
            for (Cms.Site site : cfg.sites) {
                String scope = siteScope(cfg, site);
                if (scope.isEmpty()) continue;
                allowed.add(scope);
                records.add(depot + "/" + scope);
            }
        }
        if (sameAccounts) {
            for (String record : previous) {
                int split = record.indexOf('/');
                if (split <= 0 || !unavailable.contains(record.substring(0, split))) continue;
                allowed.add(record.substring(split + 1));
                records.add(record);
            }
        }
        return records;
    }

    static FullSyncReport syncAllSources(
            Context ctx,
            MainActivity a,
            Cms.Config config,
            boolean overwriteFromCoreStore,
            boolean fetchUncachedDepots) {
        return syncAllSources(ctx, a, config, null, overwriteFromCoreStore, fetchUncachedDepots);
    }

    static FullSyncReport syncAllSources(
            Context ctx,
            MainActivity a,
            Cms.Config config,
            Cms.Config extraConfig,
            boolean overwriteFromCoreStore,
            boolean fetchUncachedDepots) {
        if (ctx == null) return new FullSyncReport(0, 0, 0, 0, 0, 0, false);
        Context app = ctx.getApplicationContext();
        synchronized (SYNC_LOCK) {
            List<File> harvestDirs = buildHarvestDirs(app);
            List<File> spiderXmls = listSpiderPrefXmlFiles(app);
            Map<String, Long> diskMtimes = new LinkedHashMap<>();
            Map<String, String> diskBest = harvestDirectorySet(harvestDirs, spiderXmls, diskMtimes);

            NetdiskStore.KeyValueStore coreStore = NetdiskStore.storeFor(app);
            SharedPreferences vaultSp =
                    app.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE);
            discardAmbiguousAccounts(diskBest, legacyDriveDigest(vaultSp));
            SharedPreferences.Editor vaultEd = vaultSp.edit();
            boolean vaultChanged = false;

            // Reconcile core 4 drives (NetdiskStore authoritative unless empty) + extended drives.
            // Never resurrect a drive that the user explicitly logged out from stale files/prefs.
            Map<String, String> unified = new LinkedHashMap<>();
            for (String drive : SUPPORTED_DRIVES) {
                long loggedOutAt = NetdiskStore.loggedOutAt(coreStore, drive);
                long diskTs = diskMtimes.containsKey(drive) ? diskMtimes.get(drive) : 0L;
                boolean diskBlockedByLogout =
                        loggedOutAt > 0L && (diskTs <= 0L || diskTs <= loggedOutAt + 1000L);
                if (isCoreDrive(drive)) {
                    String coreRaw = NetdiskStore.getCredential(coreStore, drive);
                    String coreVal = toExternalCredential(drive, coreRaw);
                    String diskVal = diskBlockedByLogout ? null : diskBest.get(drive);
                    if (isValidCredentialForDrive(drive, coreVal)
                            && (overwriteFromCoreStore
                                    || !isValidCredentialForDrive(drive, diskVal))) {
                        unified.put(drive, coreVal);
                    } else if (!isValidCredentialForDrive(drive, coreVal)
                            && isValidCredentialForDrive(drive, diskVal)) {
                        NetdiskStore.setCredential(coreStore, drive, diskVal, "");
                        unified.put(drive, diskVal);
                        vaultChanged = true;
                    } else if (isValidCredentialForDrive(drive, coreVal)) {
                        unified.put(drive, coreVal);
                    }
                } else {
                    String stored = vaultSp.getString(vaultKey(drive), "");
                    long storedTs = vaultSp.getLong(KEY_TS_PREFIX + drive, 0L);
                    String diskVal = diskBlockedByLogout ? null : diskBest.get(drive);
                    if (isValidCredentialForDrive(drive, stored) && overwriteFromCoreStore) {
                        unified.put(drive, stored.trim());
                    } else if (isValidCredentialForDrive(drive, diskVal)) {
                        if (!diskVal.equals(stored)) {
                            NetdiskStore.clearExplicitlyLoggedOut(coreStore, drive);
                            vaultEd.putString(vaultKey(drive), diskVal);
                            vaultEd.putLong(
                                    KEY_TS_PREFIX + drive,
                                    Math.max(storedTs + 1L, System.currentTimeMillis()));
                            vaultChanged = true;
                        }
                        unified.put(drive, diskVal);
                    } else if (isValidCredentialForDrive(drive, stored)) {
                        unified.put(drive, stored.trim());
                    }
                }
            }
            if (vaultChanged) {
                vaultEd.apply();
            }
            int syncedDriveCount = unified.size();
            String ucTvToken = NetdiskStore.getUcTvRefreshToken(coreStore);
            if (!ucTvToken.isEmpty()) {
                unified.put(NetdiskStore.DRIVE_UC_TV, ucTvToken);
                if (!unified.containsKey(NetdiskStore.DRIVE_UC)) {
                    syncedDriveCount++;
                }
            }

            List<Cms.Config> subscriptions = new ArrayList<>();
            Map<String, Cms.Config> depots = new LinkedHashMap<>();
            List<String> activeDepotOrderUrls = new ArrayList<>();
            Set<String> subscribedDepots =
                    collectAllSubscriptionsAndDepots(
                            a,
                            config,
                            extraConfig,
                            fetchUncachedDepots,
                            subscriptions,
                            depots,
                            activeDepotOrderUrls);
            depots.keySet().retainAll(subscribedDepots);

            List<Cms.Config> allConfigs = new ArrayList<>(subscriptions);
            allConfigs.addAll(depots.values());

            int totalSites = 0;
            for (Cms.Config cfg : allConfigs) {
                if (cfg != null && cfg.sites != null) totalSites += cfg.sites.size();
            }

            if (unified.isEmpty()) {
                return new FullSyncReport(
                        0, subscriptions.size(), depots.size(), totalSites, 0, 0, false);
            }

            String orderCsv = TextUtilsJoin(NetdiskStore.getOrder(coreStore));
            List<File> primaryTvDirs = buildPrimaryTvDirs(app);
            List<File> secondaryDirs = buildSecondaryWriteDirs(app);
            List<File> catpawDirs = buildCatpawStateDirs(app, allConfigs);
            int filesWritten =
                    mirrorVaultToDirectories(
                            unified,
                            primaryTvDirs,
                            secondaryDirs,
                            harvestDirs,
                            catpawDirs,
                            orderCsv);
            filesWritten += mirrorVaultToPanDirs(unified, buildPanCacheDirs(app));
            filesWritten +=
                    mirrorUcMachineCodeAndScriptCaches(app, unified, primaryTvDirs, secondaryDirs);
            mirrorToWexPreferences(app, unified, true);
            mirrorToExistingSpiderSharedPrefs(app, spiderXmls, unified);

            for (Cms.Config sub : subscriptions) {
                mirrorToJsSites(app, sub, -1, unified);
            }
            for (Map.Entry<String, Cms.Config> depEntry : depots.entrySet()) {
                int dIdx = activeDepotOrderUrls.indexOf(depEntry.getKey());
                mirrorToJsSites(app, depEntry.getValue(), dIdx, unified);
            }

            Set<String> allowed = new LinkedHashSet<>();
            for (Cms.Config cfg : allConfigs) {
                if (cfg == null) continue;
                for (Cms.Site site : cfg.sites) {
                    if (site == null) continue;
                    String scope = siteScope(cfg, site);
                    if (!scope.isEmpty()) allowed.add(scope);
                }
            }
            Set<String> accounts = new LinkedHashSet<>();
            for (Map.Entry<String, String> entry : unified.entrySet()) {
                accounts.add(sha256(entry.getKey() + ":" + entry.getValue()));
            }
            Set<String> depotRecords =
                    depotGrantRecords(
                            subscribedDepots,
                            depots,
                            vaultSp.getStringSet("shared_depot_scopes", Collections.emptySet()),
                            accounts.equals(
                                    vaultSp.getStringSet(
                                            "shared_accounts", Collections.emptySet())),
                            allowed);
            vaultSp.edit()
                    .putStringSet("shared_sites", allowed)
                    .putStringSet("shared_accounts", accounts)
                    .putStringSet("shared_depot_scopes", depotRecords)
                    .apply();

            // Also keep ConfigCenterBridge runtime files in sync for the 4 core drives + UC TV
            try {
                List<String> coreDrives = new ArrayList<>();
                for (String d : NetdiskStore.DEFAULT_ORDER) {
                    String val = NetdiskStore.getCredential(coreStore, d);
                    if (!val.isEmpty()) coreDrives.add(d);
                }
                if (NetdiskStore.hasUcTvCredential(coreStore)
                        && !coreDrives.contains(NetdiskStore.DRIVE_UC_TV)) {
                    coreDrives.add(NetdiskStore.DRIVE_UC_TV);
                }
                if (!coreDrives.isEmpty()) {
                    ConfigCenterBridge.pushAuthorizedDrives(app, config, coreDrives, true);
                }
            } catch (Throwable ignored) {
            }

            return new FullSyncReport(
                    syncedDriveCount,
                    subscriptions.size(),
                    depots.size(),
                    totalSites,
                    filesWritten,
                    0,
                    vaultChanged);
        }
    }

    private static String TextUtilsJoin(List<String> list) {
        if (list == null || list.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(list.get(i));
        }
        return sb.toString();
    }

    static String siteScope(Cms.Config cfg, Cms.Site site) {
        if (site != null && site.ownerConfig != null) cfg = site.ownerConfig;
        if (cfg == null
                || site == null
                || cfg.origin == null
                || cfg.origin.isEmpty()
                || site.siteId() == null
                || site.siteId().isEmpty()) return "";
        return sha256(
                new JSONArray()
                        .put(cfg.origin)
                        .put(site.sourceOrigin)
                        .put(site.siteId())
                        .put(site.api)
                        .put(site.jar)
                        .put(cfg.spider)
                        .toString());
    }

    static boolean usesWexPreferences(Cms.Site site) {
        if (site == null) return false;
        String api = site.api == null ? "" : site.api.toLowerCase(Locale.ROOT);
        return api.startsWith("csp_wex")
                || api.startsWith("csp_ainew")
                || api.startsWith("csp_aiwex")
                || api.contains("wexconfig")
                || api.contains("wexokconfig");
    }

    private static final String[][] WEX_PREF_KEYS = {
        {"quark", "Wex_quark_cookie"},
        {"uc", "Wex_uc_cookie"},
        {NetdiskStore.DRIVE_UC_TV, "Wex_ucpan_token"},
        {"ali", "Wex_ali_token"},
        {"baidu", "Wex_baidu_cookie"},
        {"115", "Wex_115_cookie"},
        {"115", "Wex_pan115_cookie"},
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
            Map<String, String> accounts,
            boolean overwrite,
            boolean includeCanonicalAliases) {
        try {
            SharedPreferences prefs = ctx.getSharedPreferences(prefName, Context.MODE_PRIVATE);
            if (prefs == null) return;
            SharedPreferences.Editor ed = prefs.edit();
            boolean dirty = false;
            for (String[] pair : WEX_PREF_KEYS) {
                String drive = pair[0];
                String cred = accounts.get(drive);
                if (NetdiskStore.DRIVE_UC_TV.equals(drive)) {
                    if (!NetdiskStore.validUcTvToken(cred)) continue;
                } else if (!isValidCredentialForDrive(drive, cred)) {
                    continue;
                }
                String cur = prefs.getString(pair[1], "");
                boolean curHealthy =
                        cur != null
                                && !cur.trim().isEmpty()
                                && hasCompleteCleanCookieAuth(drive, cur.trim());
                if (!cred.equals(cur) && (overwrite || !curHealthy)) {
                    ed.putString(pair[1], cred);
                    dirty = true;
                }
                if (includeCanonicalAliases) {
                    for (String alias : canonicalJsonKeysForDrive(drive)) {
                        String curAlias = prefs.getString(alias, "");
                        boolean aliasHealthy =
                                curAlias != null
                                        && !curAlias.trim().isEmpty()
                                        && hasCompleteCleanCookieAuth(drive, curAlias.trim());
                        if (!cred.equals(curAlias) && (overwrite || !aliasHealthy)) {
                            ed.putString(alias, cred);
                            dirty = true;
                        }
                    }
                }
            }
            String ucTvToken = accounts.get(NetdiskStore.DRIVE_UC_TV);
            if (NetdiskStore.validUcTvToken(ucTvToken)) {
                for (String wexKey :
                        new String[] {"Wex_uc_tv_token", "Wex_uctv_cookie", "Wex_ucpan_token"}) {
                    String cur = prefs.getString(wexKey, "");
                    if (!ucTvToken.equals(cur) && (overwrite || cur.isEmpty())) {
                        ed.putString(wexKey, ucTvToken);
                        dirty = true;
                    }
                }
                try {
                    NetdiskStore.UcTvCredential ucTvObj = NetdiskStore.getUcTvCredential(ctx);
                    String devId =
                            ucTvObj != null && ucTvObj.deviceId != null
                                    ? ucTvObj.deviceId.trim()
                                    : "";
                    if (!devId.isEmpty()
                            && !devId.equals(prefs.getString("Wex_ucpan_device_id", ""))) {
                        ed.putString("Wex_ucpan_device_id", devId);
                        dirty = true;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (dirty) ed.apply();
        } catch (Throwable ignored) {
        }
    }

    private static void mirrorToWexPreferences(
            Context ctx, Map<String, String> accounts, boolean overwrite) {
        if (ctx == null || accounts == null || accounts.isEmpty()) return;
        mirrorToSingleWexPrefStore(ctx, WEX_PREFS, accounts, overwrite, false);
        File filesDir = ctx.getFilesDir();
        boolean hasAiWexDir = filesDir != null && new File(filesDir, "AiWex").isDirectory();
        File spDir =
                filesDir != null && filesDir.getParentFile() != null
                        ? new File(filesDir.getParentFile(), "shared_prefs")
                        : null;
        for (String extraPref : EXTRA_WEX_PREFS) {
            boolean exists = spDir != null && new File(spDir, extraPref + ".xml").isFile();
            if (exists || (hasAiWexDir && extraPref.startsWith("AiWex"))) {
                mirrorToSingleWexPrefStore(ctx, extraPref, accounts, overwrite, true);
            }
        }
        for (String observed : observedPluginPrefNames()) {
            String low = observed == null ? "" : observed.toLowerCase(Locale.ROOT);
            if (low.contains("wex") && !WEX_PREFS.equals(observed)) {
                mirrorToSingleWexPrefStore(ctx, observed, accounts, overwrite, true);
            }
        }
    }

    static void seedWexCredentials(Context ctx, Map<String, String> accounts, boolean overwrite) {
        mirrorToWexPreferences(ctx, accounts, overwrite);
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
            if (prefKey != null && prefs.contains(prefKey)) {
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
            if ("115".equals(driveKey) && prefs.contains("Wex_pan115_cookie")) {
                ed.remove("Wex_pan115_cookie");
                dirty = true;
            }
            if ("uc".equals(driveKey) || NetdiskStore.DRIVE_UC_TV.equals(driveKey)) {
                for (String extra :
                        new String[] {
                            "Wex_ucpan_token",
                            "Wex_ucpan_device_id",
                            "Wex_uc_tv_token",
                            "Wex_uctv_cookie",
                            "Wex_uc_tv_cookie"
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

    static boolean hasPlaybackGrant(java.util.Map<String, String> accounts, String drive) {
        return accounts.containsKey(drive)
                || (NetdiskStore.DRIVE_UC.equals(drive)
                        && accounts.containsKey(NetdiskStore.DRIVE_UC_TV));
    }

    static CloudMediaProxy.AccessGuard sitePlaybackGuard(
            Context ctx, String scope, String drive, String grant) {
        if (scope == null
                || scope.isEmpty()
                || grant == null
                || grant.isEmpty()
                || !grant.equals(authorizedSiteAccounts(ctx, scope).get(drive))) return () -> false;
        SharedPreferences prefs = ctx.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE);
        String account = sha256(drive + ":" + grant);
        CloudMediaProxy.AccessGuard credential =
                NetdiskStore.credentialGuard(NetdiskStore.storeFor(ctx), drive, grant);
        return () ->
                prefs.getStringSet("shared_sites", Collections.<String>emptySet()).contains(scope)
                        && prefs.getStringSet("shared_accounts", Collections.<String>emptySet())
                                .contains(account)
                        && credential.isCurrent();
    }

    static Map<String, String> authorizedSiteAccounts(Context ctx, String scope) {
        SharedPreferences prefs = ctx.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE);
        Set<String> allowed = prefs.getStringSet("shared_sites", Collections.<String>emptySet());
        if (scope.isEmpty() || allowed == null || !allowed.contains(scope))
            return Collections.emptyMap();
        Set<String> accounts =
                prefs.getStringSet("shared_accounts", Collections.<String>emptySet());
        Map<String, String> values = readUnifiedVaultMap(ctx);
        String ucTv = NetdiskStore.getUcTvRefreshToken(ctx);
        if (!ucTv.isEmpty()) {
            values.put(NetdiskStore.DRIVE_UC_TV, ucTv);
        }
        Iterator<Map.Entry<String, String>> entries = values.entrySet().iterator();
        while (entries.hasNext()) {
            Map.Entry<String, String> entry = entries.next();
            if (accounts == null
                    || !accounts.contains(sha256(entry.getKey() + ":" + entry.getValue())))
                entries.remove();
        }
        return values;
    }

    static String scopedAccountPayload(String resource, Map<String, String> values)
            throws org.json.JSONException {
        if (values.isEmpty()) return null;
        if ("cloud-drive.json".equals(resource)) {
            JSONObject obj = new JSONObject();
            if (values.containsKey("quark")) obj.put("quarkCookie", values.get("quark"));
            if (values.containsKey("uc")) obj.put("ucCookie", values.get("uc"));
            if (values.containsKey(NetdiskStore.DRIVE_UC_TV)) {
                String tvTok = values.get(NetdiskStore.DRIVE_UC_TV);
                obj.put("ucToken", tvTok);
                obj.put("ucTvToken", tvTok);
            }
            if (values.containsKey("ali")) obj.put("token", values.get("ali"));
            if (values.containsKey("baidu")) obj.put("baiduCookie", values.get("baidu"));
            if (values.containsKey("115")) obj.put("cookie115", values.get("115"));
            if (values.containsKey("189")) obj.put("tianyiCookie", values.get("189"));
            if (values.containsKey("139")) obj.put("ydCookie", values.get("139"));
            if (values.containsKey("123")) obj.put("pan123Cookie", values.get("123"));
            if (values.containsKey("pikpak")) obj.put("pikpakCookie", values.get("pikpak"));
            if (values.containsKey("thunder")) obj.put("xunleiCookie", values.get("thunder"));
            return obj.length() == 0 ? null : obj.toString();
        }
        return values.get(resource);
    }

    static void syncIfActiveConfigNeedsGrantAsync(final MainActivity a) {
        if (a == null || a.isFinishing() || a.privateMode || a.config == null || a.worker == null) {
            return;
        }
        if (!hasPreviouslySyncedAccounts(a)) return;
        final Cms.Config snap = a.config;
        a.worker.execute(
                () -> {
                    try {
                        Context app = a.getApplicationContext();
                        SharedPreferences sp =
                                app.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE);
                        Set<String> allowed =
                                sp.getStringSet("shared_sites", Collections.<String>emptySet());
                        boolean missingScope = false;
                        if (snap.sites != null) {
                            for (Cms.Site s : snap.sites) {
                                String sc = siteScope(snap, s);
                                if (!sc.isEmpty() && (allowed == null || !allowed.contains(sc))) {
                                    missingScope = true;
                                    break;
                                }
                            }
                        }
                        if (missingScope) {
                            syncAllSourcesAsync(a, false, null);
                        }
                    } catch (Throwable ignored) {
                    }
                });
    }

    static boolean hasPreviouslySyncedAccounts(Context ctx) {
        if (ctx == null) return false;
        try {
            SharedPreferences sp =
                    ctx.getApplicationContext()
                            .getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE);
            Set<String> accounts =
                    sp.getStringSet("shared_accounts", Collections.<String>emptySet());
            return accounts != null && !accounts.isEmpty();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Returns {@code true} iff the user has explicitly consented/synced the <em>current</em>
     * credential of {@code driveKey} into {@code shared_accounts} (never treating a previous Quark
     * sync as consent for an unsynced Baidu login or a switched account).
     */
    static boolean isDriveCredentialSynced(Context ctx, String driveKey) {
        if (ctx == null || driveKey == null || driveKey.trim().isEmpty()) return false;
        try {
            Context app = ctx.getApplicationContext();
            if (app == null) app = ctx;
            String dk = driveKey.trim().toLowerCase(Locale.ROOT);
            SharedPreferences sp = app.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE);
            Set<String> accounts =
                    sp.getStringSet("shared_accounts", Collections.<String>emptySet());
            if (accounts == null || accounts.isEmpty()) return false;
            Map<String, String> values = readUnifiedVaultMap(app);
            String currentCred = values.get(dk);
            if (currentCred == null || currentCred.isEmpty()) {
                if ("uc".equals(dk)) {
                    String ucTv = NetdiskStore.getUcTvRefreshToken(app);
                    if (!ucTv.isEmpty()) {
                        return accounts.contains(sha256(NetdiskStore.DRIVE_UC_TV + ":" + ucTv));
                    }
                }
                return false;
            }
            return accounts.contains(sha256(dk + ":" + currentCred));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Authorizes a newly encountered sub-depot {@code extraConfig} for {@code site} ONLY when the
     * user's current credential for {@code driveKey} is ALREADY consented in {@code
     * shared_accounts}, without calling {@link #syncAllSources} or modifying {@code
     * shared_accounts} (so an unconsented personal-only login on another drive is never exported).
     * Serialized under {@link #SYNC_LOCK} so parallel download workers never race or double-evict
     * engines; returns {@code true} only for the worker that transitioned {@code site} from
     * unauthorized to authorized.
     */
    static boolean authorizeExtraConfigIfDriveAlreadyConsented(
            MainActivity a,
            Cms.Config primaryCfg,
            Cms.Config extraCfg,
            Cms.Site site,
            String driveKey) {
        if (a == null
                || a.privateMode
                || site == null
                || driveKey == null
                || driveKey.trim().isEmpty()) {
            return false;
        }
        String dk = driveKey.trim().toLowerCase(Locale.ROOT);
        Cms.Config effCfg = extraCfg != null ? extraCfg : primaryCfg;
        String scope = siteScope(effCfg, site);
        if (scope.isEmpty() || effCfg == null) return false;
        if (!isDriveCredentialSynced(a, dk)) return false;
        if (hasPlaybackGrant(authorizedSiteAccounts(a, scope), dk)) return false;
        Context app = a.getApplicationContext();
        if (app == null) app = a;
        synchronized (SYNC_LOCK) {
            if (!isDriveCredentialSynced(app, dk)) return false;
            if (hasPlaybackGrant(authorizedSiteAccounts(app, scope), dk)) return false;
            SharedPreferences vaultSp =
                    app.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE);
            Set<String> accounts =
                    vaultSp.getStringSet("shared_accounts", Collections.<String>emptySet());
            if (accounts == null || accounts.isEmpty()) return false;
            Map<String, String> consentedOnly = readUnifiedVaultMap(app);
            String ucTv = NetdiskStore.getUcTvRefreshToken(app);
            if (!ucTv.isEmpty()) {
                consentedOnly.put(NetdiskStore.DRIVE_UC_TV, ucTv);
            }
            Iterator<Map.Entry<String, String>> it = consentedOnly.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, String> entry = it.next();
                if (!accounts.contains(sha256(entry.getKey() + ":" + entry.getValue()))) {
                    it.remove();
                }
            }
            boolean hasDrive =
                    consentedOnly.containsKey(dk)
                            || ("uc".equals(dk)
                                    && consentedOnly.containsKey(NetdiskStore.DRIVE_UC_TV));
            if (!hasDrive) return false;

            Set<String> existingSites =
                    vaultSp.getStringSet("shared_sites", Collections.<String>emptySet());
            Set<String> updatedSites =
                    existingSites == null
                            ? new LinkedHashSet<String>()
                            : new LinkedHashSet<String>(existingSites);
            updatedSites.add(scope);
            if (effCfg.sites != null) {
                for (Cms.Site s : effCfg.sites) {
                    if (s == null) continue;
                    String sc = siteScope(effCfg, s);
                    if (!sc.isEmpty()) updatedSites.add(sc);
                }
            }
            vaultSp.edit().putStringSet("shared_sites", updatedSites).apply();

            int depotIdx = -1;
            if (site.key != null && site.key.length() > 3 && site.key.charAt(0) == 'd') {
                int colon = site.key.indexOf(':');
                if (colon > 1) {
                    try {
                        depotIdx = Integer.parseInt(site.key.substring(1, colon));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            mirrorToJsSites(app, effCfg, depotIdx, consentedOnly);
            return authorizedSiteAccounts(app, scope).containsKey(dk)
                    || ("uc".equals(dk)
                            && authorizedSiteAccounts(app, scope)
                                    .containsKey(NetdiskStore.DRIVE_UC_TV));
        }
    }

    private static void autoAuthorizeConsentedConfigIfNeeded(
            MainActivity activity, Cms.Config cfg, Cms.Site site, String scope) {
        if (activity == null
                || activity.privateMode
                || cfg == null
                || site == null
                || scope == null
                || scope.isEmpty()) {
            return;
        }
        Context app = activity.getApplicationContext();
        if (app == null) app = activity;
        if (!hasPreviouslySyncedAccounts(app)) return;
        SharedPreferences vaultSp = app.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE);
        Set<String> existingSites =
                vaultSp.getStringSet("shared_sites", Collections.<String>emptySet());
        if (existingSites != null && existingSites.contains(scope)) return;
        synchronized (SYNC_LOCK) {
            Set<String> accounts =
                    vaultSp.getStringSet("shared_accounts", Collections.<String>emptySet());
            if (accounts == null || accounts.isEmpty()) return;
            Set<String> liveSites =
                    vaultSp.getStringSet("shared_sites", Collections.<String>emptySet());
            if (liveSites != null && liveSites.contains(scope)) return;
            Map<String, String> consentedOnly = readUnifiedVaultMap(app);
            String ucTv = NetdiskStore.getUcTvRefreshToken(app);
            if (!ucTv.isEmpty()) {
                consentedOnly.put(NetdiskStore.DRIVE_UC_TV, ucTv);
            }
            Iterator<Map.Entry<String, String>> it = consentedOnly.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, String> entry = it.next();
                if (!accounts.contains(sha256(entry.getKey() + ":" + entry.getValue()))) {
                    it.remove();
                }
            }
            if (consentedOnly.isEmpty()) return;
            Set<String> updatedSites =
                    liveSites == null
                            ? new LinkedHashSet<String>()
                            : new LinkedHashSet<String>(liveSites);
            updatedSites.add(scope);
            if (cfg.sites != null) {
                for (Cms.Site s : cfg.sites) {
                    if (s == null) continue;
                    String sc = siteScope(cfg, s);
                    if (!sc.isEmpty()) updatedSites.add(sc);
                }
            }
            vaultSp.edit().putStringSet("shared_sites", updatedSites).apply();
            int depotIdx = -1;
            if (site.key != null && site.key.length() > 3 && site.key.charAt(0) == 'd') {
                int colon = site.key.indexOf(':');
                if (colon > 1) {
                    try {
                        depotIdx = Integer.parseInt(site.key.substring(1, colon));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            mirrorToJsSites(app, cfg, depotIdx, consentedOnly);
        }
    }

    static Cms.Site siteForRuntime(MainActivity activity, Cms.Config cfg, Cms.Site site)
            throws java.io.IOException {
        boolean isConfigCenter = AccountPanel.isLikelyConfigCenterSite(site);
        boolean cloudCapable = isCloudDriveCapableSite(site.name, site.api);
        if (activity.privateMode
                || (site.ext == null
                        && !usesWexPreferences(site)
                        && !isConfigCenter
                        && !cloudCapable)) return site;
        String scope = siteScope(cfg, site);
        autoAuthorizeConsentedConfigIfNeeded(activity, cfg, site, scope);
        Map<String, String> values = authorizedSiteAccounts(activity, scope);
        if (values.isEmpty()) return site;
        if (usesWexPreferences(site) || isConfigCenter || cloudCapable) {
            seedWexCredentials(activity, values, false);
        }
        if (extNeedsLocalFileProxy(site.ext)
                || isConfigCenter
                || (cloudCapable && hasCloudDriveAccount(values))) {
            SourceController.ensureProxy(activity, cfg);
        }
        Object runtimeExt =
                rewriteSiteExtForRuntime(
                        site.ext, site.name, site.api, values, ProxyAddress.port, scope);
        if (site.api != null && site.api.toLowerCase(Locale.ROOT).contains("wogg")) {
            AppLog.i(
                    "CloudPlayback",
                    "adapter="
                            + (site.api.matches("csp_[A-Za-z0-9_]{1,72}") ? site.api : "other")
                            + " quarkShared="
                            + values.containsKey("quark")
                            + " extShape="
                            + (site.ext instanceof JSONObject
                                    ? "object"
                                    : site.ext == null ? "none" : "text")
                            + " accountFile="
                            + String.valueOf(runtimeExt)
                                    .replace("\\/", "/")
                                    .contains(SCOPED_ACCOUNT_PATH)
                            + " wexPrefs="
                            + usesWexPreferences(site));
        }
        return runtimeExt == site.ext ? site : site.withRuntimeExt(runtimeExt);
    }

    static void syncAllSourcesAsync(
            final MainActivity a, final boolean fetchUncachedDepots, final SyncCallback callback) {
        syncAllSourcesAsync(a, null, fetchUncachedDepots, callback);
    }

    static void syncAllSourcesAsync(
            final MainActivity a,
            final Cms.Config extraConfig,
            final boolean fetchUncachedDepots,
            final SyncCallback callback) {
        syncAllSourcesAsync(a, extraConfig, fetchUncachedDepots, false, callback);
    }

    static void syncAllSourcesAsync(
            final MainActivity a,
            final Cms.Config extraConfig,
            final boolean fetchUncachedDepots,
            final boolean preservePlaybackContext,
            final SyncCallback callback) {
        if (a == null || a.isFinishing() || a.worker == null) return;
        a.worker.execute(
                () -> {
                    try {
                        if (ProxyAddress.port <= 0 && (a.config != null || extraConfig != null)) {
                            try {
                                SourceController.ensureProxy(
                                        a, a.config != null ? a.config : extraConfig);
                            } catch (Throwable ignored) {
                            }
                        }
                        FullSyncReport raw =
                                syncAllSources(
                                        a, a, a.config, extraConfig, true, fetchUncachedDepots);
                        int evicted = 0;
                        if (raw.driveCount > 0) {
                            evicted =
                                    preservePlaybackContext
                                            ? SourceController.evictIdleVodEnginesSoftForCookieSync(
                                                    a)
                                            : SourceController.evictIdleVodEnginesForCookieSync(a);
                        }
                        final FullSyncReport finalReport =
                                new FullSyncReport(
                                        raw.driveCount,
                                        raw.subscriptionCount,
                                        raw.depotCount,
                                        raw.siteCount,
                                        raw.filesWritten,
                                        evicted,
                                        raw.vaultUpdated);
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing()) return;
                                    AccountPanel.refreshActivePage();
                                    if (callback != null) {
                                        callback.onComplete(finalReport);
                                    }
                                });
                    } catch (Throwable err) {
                        AppLog.w("NetdiskCookieSync", "Full cookie sync failed", err);
                        if (callback != null) {
                            a.ui.post(
                                    () -> {
                                        if (!a.isFinishing()) {
                                            callback.onComplete(null);
                                        }
                                    });
                        }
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
                        purgeDriveSync(a.getApplicationContext(), a, dk);
                        SourceController.evictIdleVodEnginesForCookieSync(a);
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing()) return;
                                    AccountPanel.refreshActivePage();
                                    if (onDone != null) onDone.run();
                                });
                    } catch (Throwable err) {
                        AppLog.w("NetdiskCookieSync", "Purge drive credential failed: " + dk, err);
                    }
                });
    }

    static void purgeDriveSync(Context ctx, MainActivity a, String driveKey) {
        if (ctx == null || driveKey == null || driveKey.trim().isEmpty()) return;
        Context app = ctx.getApplicationContext();
        String dk = driveKey.trim().toLowerCase(Locale.ROOT);
        long nowMs = System.currentTimeMillis();
        synchronized (SYNC_LOCK) {
            if (isCoreDrive(dk)) {
                NetdiskStore.clearCredential(app, dk);
            } else if (NetdiskStore.DRIVE_UC_TV.equals(dk)) {
                NetdiskStore.clearUcTvCredential(app);
            }
            NetdiskStore.markExplicitlyLoggedOut(app, dk, nowMs);
            clearDriveFromVault(app, dk);
            revokeFileGrantsForDrive(dk);
            ConfigCenterBridge.resetLastPushedPayload();
            PersonalNetdiskBrowser.releaseActiveLease();
            if (a != null) {
                AccountPanel.clearObservedSpiderStatus(a, dk);
            }
            clearDriveFromWexPreferences(app, dk);
            clearMatchingPanCache(app, dk);
            if ("baidu".equals(dk) && app.getFilesDir() != null) {
                deleteFileQuietly(new File(app.getFilesDir(), "mybd_cookie"));
            }

            List<Cms.Config> subscriptions = new ArrayList<>();
            Map<String, Cms.Config> depots = new LinkedHashMap<>();
            List<String> activeDepotUrls = new ArrayList<>();
            collectAllSubscriptionsAndDepots(
                    a,
                    a != null ? a.config : null,
                    null,
                    false,
                    subscriptions,
                    depots,
                    activeDepotUrls);
            List<Cms.Config> allConfigs = new ArrayList<>(subscriptions);
            allConfigs.addAll(depots.values());

            List<File> allDirs = new ArrayList<>();
            for (File d : buildPrimaryTvDirs(app)) addUniqueDir(allDirs, d);
            for (File d : buildSecondaryWriteDirs(app)) addUniqueDir(allDirs, d);
            for (File d : buildHarvestDirs(app)) addUniqueDir(allDirs, d);
            for (File d : buildCatpawStateDirs(app, allConfigs)) addUniqueDir(allDirs, d);
            try {
                File filesDir = app.getFilesDir();
                if (filesDir != null) {
                    File drpyStateRoot = new File(filesDir, "catpaw/drpy-state");
                    if (drpyStateRoot.isDirectory()) {
                        File[] kids = drpyStateRoot.listFiles();
                        if (kids != null) {
                            for (File kid : kids) {
                                if (kid != null && kid.isDirectory()) {
                                    clearDriveKeysFromJsonFile(new File(kid, "local.json"), dk);
                                }
                            }
                        }
                    }
                    // Also clean up any legacy py-cache/shared_cookies.json if previously created.
                    File legacyPyCache = new File(filesDir, "py-cache/shared_cookies.json");
                    if (legacyPyCache.isFile()) {
                        clearDriveKeysFromJsonFile(legacyPyCache, dk);
                    }
                }
            } catch (Throwable ignored) {
            }
            for (File d : ConfigCenterBridge.collectRuntimeDirs(app, true))
                addUniqueDir(allDirs, d);
            for (File d : ConfigCenterBridge.collectRuntimeDirs(app, false)) {
                addUniqueDir(allDirs, d);
            }
            try {
                File extTv = new File(android.os.Environment.getExternalStorageDirectory(), "TV");
                if (extTv.isDirectory() && extTv.canWrite()) addUniqueDir(allDirs, extTv);
            } catch (Throwable ignored) {
            }

            for (File dir : allDirs) {
                purgeDriveFromDirectory(dir, dk);
            }
            clearDriveKeysFromSpiderPrefs(app, dk);
            for (int i = 0; i < allConfigs.size(); i++) {
                clearDriveKeysFromJsPrefs(app, allConfigs.get(i), -1, dk);
            }
            for (Map.Entry<String, Cms.Config> entry : depots.entrySet()) {
                int idx = activeDepotUrls.indexOf(entry.getKey());
                if (idx >= 0) clearDriveKeysFromJsPrefs(app, entry.getValue(), idx, dk);
            }
            clearDriveKeysFromAllJsPrefFiles(app, dk);
        }
    }

    /** Pure-JVM testable helper: removes plaintext files and scrubs top-level & nested JSON keys. */
    static void purgeDriveFromDirectory(File dir, String driveKey) {
        if (dir == null || !dir.isDirectory() || driveKey == null || driveKey.trim().isEmpty()) {
            return;
        }
        String dk = driveKey.trim().toLowerCase(Locale.ROOT);
        String[] exact = exactFilesForDrive(dk);
        String[] targets = writeTargetsForDrive(dk);
        String[] pgNames = allPgCacheFilesForDrive(dk);
        for (String n : exact) deleteFileQuietly(new File(dir, n));
        for (String n : targets) deleteFileQuietly(new File(dir, n));
        if ("uc".equals(dk)) {
            for (String n : ucTvWriteTargets()) deleteFileQuietly(new File(dir, n));
            deleteFileQuietly(new File(dir, "uc_machine_code.txt"));
        }
        for (String pgName : pgNames) deleteFileQuietly(new File(dir, pgName));
        for (String jName : UNIFIED_JSON_NAMES) {
            clearDriveKeysFromJsonFile(new File(dir, jName), dk);
        }
    }

    private static void deleteFileQuietly(File f) {
        if (f == null || !f.isFile()) return;
        try {
            f.delete();
        } catch (Throwable ignored) {
        }
    }

    private static void clearDriveKeysFromJsonFile(File file, String driveKey) {
        if (file == null || !file.isFile() || !file.canWrite() || file.length() > 512 * 1024) {
            return;
        }
        String raw = readTextFile(file, 512 * 1024).trim();
        if (!raw.startsWith("{")) return;
        try {
            JSONObject obj = new JSONObject(raw);
            if (purgeDriveFromJsonObject(obj, driveKey, "", 0)) {
                writeTextIfChanged(file, obj.toString());
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Recursively clears top-level AND nested credential slots (e.g. {@code pan.quark.cookie},
     * {@code pan.uc.token}, {@code cloud-drive.json}) for {@code driveKey}. Pure-JVM testable.
     */
    static boolean purgeDriveFromJsonObject(JSONObject obj, String driveKey) {
        if (obj == null || driveKey == null || driveKey.trim().isEmpty()) return false;
        return purgeDriveFromJsonObject(obj, driveKey.trim().toLowerCase(Locale.ROOT), "", 0);
    }

    private static boolean purgeDriveFromJsonObject(
            JSONObject obj, String dk, String parentDrive, int depth) {
        if (obj == null || depth > 5) return false;
        boolean dirty = false;
        java.util.Set<String> canonical = new java.util.HashSet<>();
        for (String k : canonicalJsonKeysForDrive(dk)) canonical.add(k.toLowerCase(Locale.ROOT));
        if ("uc".equals(dk)) {
            for (String k : ucTvJsonKeys()) canonical.add(k.toLowerCase(Locale.ROOT));
        }
        List<String> keys = new ArrayList<>();
        for (Iterator<String> it = obj.keys(); it.hasNext(); ) keys.add(it.next());
        for (String k : keys) {
            Object val = obj.opt(k);
            String lower = k == null ? "" : k.trim().toLowerCase(Locale.ROOT);
            String mapped = driveForJsonOrPrefKey(k);
            boolean matchesDrive =
                    dk.equals(mapped)
                            || ("uc".equals(dk) && NetdiskStore.DRIVE_UC_TV.equals(mapped))
                            || canonical.contains(lower);
            if (val instanceof JSONObject) {
                String childParentDrive = matchesDrive ? dk : parentDrive;
                if (purgeDriveFromJsonObject((JSONObject) val, dk, childParentDrive, depth + 1)) {
                    dirty = true;
                }
                continue;
            }
            if (!(val instanceof String)) continue;
            String cur = ((String) val).trim();
            if (cur.isEmpty()
                    || cur.startsWith("http://127.0.0.1")
                    || cur.startsWith("https://127.0.0.1")) {
                continue;
            }
            boolean genericUnderDrive =
                    dk.equals(parentDrive)
                            && ("cookie".equals(lower)
                                    || "token".equals(lower)
                                    || "tv_token".equals(lower)
                                    || "refresh_token".equals(lower)
                                    || "refreshtoken".equals(lower)
                                    || "value".equals(lower)
                                    || "auth".equals(lower)
                                    || "ck".equals(lower));
            boolean explicitSlot =
                    matchesDrive
                            && (canonical.contains(lower)
                                    || isCredentialLikeKey(k)
                                    || lower.equals(dk));
            if (genericUnderDrive || explicitSlot) {
                try {
                    obj.put(k, "");
                    dirty = true;
                } catch (Throwable ignored) {
                }
            }
        }
        return dirty;
    }

    private static void clearDriveKeysFromSpiderPrefs(Context ctx, String driveKey) {
        Set<String> prefNames = new LinkedHashSet<>();
        for (File xf : listSpiderPrefXmlFiles(ctx)) {
            String name = xf.getName();
            if (!name.endsWith(".xml") || isExcludedAppPrefName(name)) continue;
            prefNames.add(name.substring(0, name.length() - 4));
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
                if (all == null || all.isEmpty()) continue;
                SharedPreferences.Editor ed = sp.edit();
                boolean dirty = false;
                for (Map.Entry<String, ?> kv : all.entrySet()) {
                    if (!(kv.getValue() instanceof String)) continue;
                    String k = kv.getKey();
                    if ("refresh_token".equalsIgnoreCase(k) && !isAliOrCloudPrefName(prefName)) {
                        continue;
                    }
                    String mapped = driveForJsonOrPrefKey(k);
                    boolean hit =
                            driveKey.equals(mapped)
                                    || ("uc".equals(driveKey)
                                            && NetdiskStore.DRIVE_UC_TV.equals(mapped));
                    if (hit && isCredentialLikeKey(k)) {
                        ed.remove(k);
                        dirty = true;
                    }
                }
                if (dirty) ed.apply();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void clearDriveKeysFromAllJsPrefFiles(Context ctx, String driveKey) {
        if (ctx == null || driveKey == null || driveKey.isEmpty()) return;
        try {
            File dataDir = ctx.getFilesDir() != null ? ctx.getFilesDir().getParentFile() : null;
            if (dataDir == null) return;
            File prefsDir = new File(dataDir, "shared_prefs");
            File[] files = prefsDir.isDirectory() ? prefsDir.listFiles() : null;
            if (files == null) return;
            for (File f : files) {
                if (f == null || !f.isFile()) continue;
                String name = f.getName();
                if (!name.endsWith(".xml")) continue;
                if (!name.startsWith("js-source-") && !name.startsWith("wvjs-source-")) continue;
                String prefName = name.substring(0, name.length() - 4);
                SharedPreferences sp = ctx.getSharedPreferences(prefName, Context.MODE_PRIVATE);
                Map<String, ?> all = sp.getAll();
                if (all == null || all.isEmpty()) continue;
                SharedPreferences.Editor ed = sp.edit();
                boolean dirty = false;
                for (String k : all.keySet()) {
                    String mapped = driveForJsStorageCompositeKey(k);
                    if (mapped == null) mapped = driveForJsonOrPrefKey(k);
                    if (driveKey.equals(mapped)
                            || ("uc".equals(driveKey) && NetdiskStore.DRIVE_UC_TV.equals(mapped))) {
                        ed.remove(k);
                        dirty = true;
                    }
                }
                if (dirty) ed.apply();
            }
        } catch (Throwable ignored) {
        }
    }

    private static void clearDriveKeysFromJsPrefs(
            Context ctx, Cms.Config config, int depotIdx, String driveKey) {
        if (ctx == null || config == null || config.sites == null) return;
        String primaryField = "ali".equals(driveKey) ? "token" : "cookie";
        for (Cms.Site s : config.sites) {
            if (s == null || s.key == null || s.key.isEmpty()) continue;
            if (!JsEngine.eligible(s)) continue;
            List<String> keys = new ArrayList<>();
            keys.add(s.key);
            if (s.originalKey != null && !s.originalKey.isEmpty() && !s.originalKey.equals(s.key)) {
                keys.add(s.originalKey);
            }
            if (depotIdx >= 0) keys.add("d" + depotIdx + ":" + s.key);
            for (String siteKey : keys) {
                try {
                    SharedPreferences qsp =
                            ctx.getSharedPreferences(
                                    "js-source-" + sha256(siteKey), Context.MODE_PRIVATE);
                    SharedPreferences.Editor qed = qsp.edit();
                    boolean qDirty = false;
                    for (String k :
                            new String[] {
                                driveKey + "\n" + primaryField,
                                driveKey + "_cookie\n" + primaryField
                            }) {
                        if (qsp.contains(k)) {
                            qed.remove(k);
                            qDirty = true;
                        }
                    }
                    if (qDirty) qed.apply();

                    SharedPreferences wsp =
                            ctx.getSharedPreferences(
                                    "wvjs-source-" + sha16(siteKey), Context.MODE_PRIVATE);
                    SharedPreferences.Editor wed = wsp.edit();
                    boolean wDirty = false;
                    for (String k :
                            new String[] {
                                driveKey + ":" + primaryField, driveKey + "_cookie:" + primaryField
                            }) {
                        if (wsp.contains(k)) {
                            wed.remove(k);
                            wDirty = true;
                        }
                    }
                    if (wDirty) wed.apply();
                } catch (Throwable ignored) {
                }
            }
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

    static String readTextFile(File file, int maxBytes) {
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

    static String sha256(String value) {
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

    static String sha16(String value) {
        String full = sha256(value);
        return full.length() > 16 ? full.substring(0, 16) : full;
    }
}
