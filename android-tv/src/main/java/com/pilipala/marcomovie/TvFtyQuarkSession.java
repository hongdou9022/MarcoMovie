package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import com.github.catvod.crawler.Spider;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Restores Quark web cookie and mobile service ticket onto FTY {@code *Guard} ({@code Cloud_quark})
 * singletons when the user has explicitly shared their Quark account with the site.
 */
final class TvFtyQuarkSession {
    enum RestoreOutcome {
        NOT_APPLICABLE,
        RESTORED_FULL,
        WEB_ONLY_NO_TICKET
    }

    static final class RestoreResult {
        static final RestoreResult NOT_APPLICABLE =
                new RestoreResult(
                        RestoreOutcome.NOT_APPLICABLE, "", false, "", "", null, "", "", 0L);
        static final RestoreResult WEB_ONLY =
                new RestoreResult(
                        RestoreOutcome.WEB_ONLY_NO_TICKET, "", false, "", "", null, "", "", 0L);

        final RestoreOutcome outcome;
        final String effectiveMobileTicket;
        final boolean usedVaultTicket;
        final String siteKey;
        final String cookieDigest;
        final java.lang.ref.WeakReference<Object> accountRef;
        final String webFieldName;
        final String mobileFieldName;
        final long vaultRevision;

        RestoreResult(
                RestoreOutcome outcome, String effectiveMobileTicket, boolean usedVaultTicket) {
            this(outcome, effectiveMobileTicket, usedVaultTicket, "", "", null, "", "", 0L);
        }

        RestoreResult(
                RestoreOutcome outcome,
                String effectiveMobileTicket,
                boolean usedVaultTicket,
                String siteKey,
                String cookieDigest,
                Object account,
                String webFieldName,
                String mobileFieldName,
                long vaultRevision) {
            this.outcome = outcome;
            this.effectiveMobileTicket =
                    effectiveMobileTicket == null ? "" : effectiveMobileTicket.trim();
            this.usedVaultTicket = usedVaultTicket;
            this.siteKey = siteKey == null ? "" : siteKey.trim();
            this.cookieDigest = cookieDigest == null ? "" : cookieDigest;
            this.accountRef = account == null ? null : new java.lang.ref.WeakReference<>(account);
            this.webFieldName = webFieldName == null ? "" : webFieldName;
            this.mobileFieldName = mobileFieldName == null ? "" : mobileFieldName;
            this.vaultRevision = vaultRevision;
        }
    }

    private static final class TrackedRestoreHandle {
        final java.lang.ref.WeakReference<Object> accountRef;
        final String webFieldName;
        final String mobileFieldName;
        final String cookieDigest;
        final String effectiveTicket;
        final String effectiveTicketDigest;
        final boolean usedVaultTicket;
        final String siteKey;
        final long vaultRevision;

        TrackedRestoreHandle(
                Object account,
                String webFieldName,
                String mobileFieldName,
                String cookieDigest,
                String effectiveTicket,
                boolean usedVaultTicket,
                String siteKey,
                long vaultRevision) {
            this.accountRef = new java.lang.ref.WeakReference<>(account);
            this.webFieldName = webFieldName == null ? "" : webFieldName;
            this.mobileFieldName = mobileFieldName == null ? "" : mobileFieldName;
            this.cookieDigest = cookieDigest == null ? "" : cookieDigest;
            this.effectiveTicket = effectiveTicket == null ? "" : effectiveTicket.trim();
            this.effectiveTicketDigest =
                    this.effectiveTicket.isEmpty() ? "" : sha256Hex(this.effectiveTicket);
            this.usedVaultTicket = usedVaultTicket;
            this.siteKey = siteKey == null ? "" : siteKey.trim();
            this.vaultRevision = vaultRevision;
        }
    }

    private static final String PAN = "com.github.catvod.spider.Pan";
    private static final String CLOUD = "com.github.catvod.spider.Cloud_quark";
    private static final String GUARD = "com.github.catvod.spider.BaseSpiderGuard";
    private static final String MERGE_PREFIX = "Lcom/github/catvod/spider/merge/";
    private static final String STRING = "Ljava/lang/String;";
    private static final String KEY_QUARK_ST_VAL = "quark_st_val";
    private static final String KEY_QUARK_ST_COOKIE_SHA = "quark_st_cookie_sha";
    private static final String KEY_QUARK_ST_SOURCE = "quark_st_source";
    private static final String KEY_QUARK_ST_REJ_CSHA = "quark_st_rej_csha";
    private static final String KEY_QUARK_ST_REJ_DIGESTS = "quark_st_rej_digests";
    private static final String KEY_VAULT_QUARK_CRED = "cred_quark";
    private static final String KEY_VAULT_QUARK_TS = "ts_quark";
    static final long REJECTED_TICKET_TTL_MS = 7L * 24L * 60L * 60L * 1000L;
    private static final int MAX_PERSISTED_REJECTED_DIGESTS = 8;
    private static final int MAX_TRACKED_HANDLES_PER_COOKIE = 16;
    private static final int MAX_DEX_BYTES = 24 * 1024 * 1024;
    private static final int MAX_DEX_FILES = 8;
    // Single unified monitor (TvFtyQuarkSession.class) protects ALL vault ticket reads/writes,
    // rejected-ticket markers, RESTORED provenance, and per-instance restore handles. Eliminates
    // any possibility of AB-BA lock inversion with NetdiskCookieSync.VAULT_LOCK.
    private static final WeakHashMap<Object, RestoredAccount> RESTORED = new WeakHashMap<>();
    private static final WeakHashMap<Class<?>, Binding> BINDINGS = new WeakHashMap<>();
    private static final java.util.Map<String, List<TrackedRestoreHandle>> TRACKED_RESTORES =
            new java.util.HashMap<>();
    private static final java.util.Map<String, java.util.LinkedHashMap<String, Long>>
            REJECTED_TICKET_EXPIRIES = new java.util.HashMap<>();

    private static java.util.LinkedHashMap<String, Long> loadPersistedRejectedLocked(
            SharedPreferences sp, String cookieDigest, long nowMs) {
        java.util.LinkedHashMap<String, Long> out = new java.util.LinkedHashMap<>();
        if (sp == null || cookieDigest == null || cookieDigest.isEmpty()) return out;
        String storedCsha = sp.getString(KEY_QUARK_ST_REJ_CSHA, "").trim();
        if (!cookieDigest.equals(storedCsha)) return out;
        String raw = sp.getString(KEY_QUARK_ST_REJ_DIGESTS, "").trim();
        if (raw.isEmpty()) return out;
        for (String entry : raw.split(",")) {
            String trimmed = entry.trim();
            int at = trimmed.indexOf('@');
            if (at <= 0 || at >= trimmed.length() - 1) continue;
            String digest = trimmed.substring(0, at).trim();
            if (digest.length() != 64) continue;
            try {
                long expiresAt = Long.parseLong(trimmed.substring(at + 1).trim());
                if (expiresAt > nowMs) {
                    out.put(digest, expiresAt);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }

    private static void writePersistedRejectedLocked(
            SharedPreferences.Editor edit,
            String cookieDigest,
            java.util.LinkedHashMap<String, Long> entries) {
        if (edit == null) return;
        if (cookieDigest == null
                || cookieDigest.isEmpty()
                || entries == null
                || entries.isEmpty()) {
            edit.remove(KEY_QUARK_ST_REJ_CSHA).remove(KEY_QUARK_ST_REJ_DIGESTS);
            return;
        }
        List<java.util.Map.Entry<String, Long>> list = new ArrayList<>(entries.entrySet());
        int start = Math.max(0, list.size() - MAX_PERSISTED_REJECTED_DIGESTS);
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < list.size(); i++) {
            java.util.Map.Entry<String, Long> e = list.get(i);
            if (sb.length() > 0) sb.append(',');
            sb.append(e.getKey()).append('@').append(e.getValue());
        }
        edit.putString(KEY_QUARK_ST_REJ_CSHA, cookieDigest)
                .putString(KEY_QUARK_ST_REJ_DIGESTS, sb.toString());
    }

    private static boolean isTicketRejectedLocked(
            SharedPreferences sp, String cookieDigest, String ticket, long nowMs) {
        if (cookieDigest == null || cookieDigest.isEmpty() || !validQuarkServiceTicket(ticket)) {
            return false;
        }
        String ticketDigest = sha256Hex(ticket.trim());
        java.util.LinkedHashMap<String, Long> mem = REJECTED_TICKET_EXPIRIES.get(cookieDigest);
        if (mem != null) {
            Long exp = mem.get(ticketDigest);
            if (exp != null) {
                if (exp > nowMs) return true;
                mem.remove(ticketDigest);
                if (mem.isEmpty()) REJECTED_TICKET_EXPIRIES.remove(cookieDigest);
            }
        }
        if (sp != null) {
            java.util.LinkedHashMap<String, Long> persisted =
                    loadPersistedRejectedLocked(sp, cookieDigest, nowMs);
            Long exp = persisted.get(ticketDigest);
            if (exp != null && exp > nowMs) {
                java.util.LinkedHashMap<String, Long> cache =
                        REJECTED_TICKET_EXPIRIES.get(cookieDigest);
                if (cache == null) {
                    cache = new java.util.LinkedHashMap<>();
                    REJECTED_TICKET_EXPIRIES.put(cookieDigest, cache);
                }
                cache.put(ticketDigest, exp);
                return true;
            }
        }
        return false;
    }

    private static void markTicketRejectedLocked(
            SharedPreferences sp, String cookieDigest, String ticket, long nowMs) {
        if (cookieDigest == null || cookieDigest.isEmpty() || !validQuarkServiceTicket(ticket)) {
            return;
        }
        String ticketDigest = sha256Hex(ticket.trim());
        long expiresAt = nowMs + REJECTED_TICKET_TTL_MS;
        java.util.LinkedHashMap<String, Long> mem = REJECTED_TICKET_EXPIRIES.get(cookieDigest);
        if (mem == null) {
            mem = new java.util.LinkedHashMap<>();
            REJECTED_TICKET_EXPIRIES.put(cookieDigest, mem);
        }
        mem.remove(ticketDigest);
        mem.put(ticketDigest, expiresAt);
        while (mem.size() > MAX_PERSISTED_REJECTED_DIGESTS) {
            String oldest = mem.keySet().iterator().next();
            mem.remove(oldest);
        }
        if (sp != null) {
            java.util.LinkedHashMap<String, Long> persisted =
                    loadPersistedRejectedLocked(sp, cookieDigest, nowMs);
            persisted.remove(ticketDigest);
            persisted.put(ticketDigest, expiresAt);
            SharedPreferences.Editor edit = sp.edit();
            writePersistedRejectedLocked(edit, cookieDigest, persisted);
            edit.apply();
        }
    }

    private static void clearRejectedTicketForFreshSaveLocked(
            SharedPreferences sp,
            SharedPreferences.Editor pendingEdit,
            String cookieDigest,
            String ticket,
            long nowMs) {
        if (cookieDigest == null || cookieDigest.isEmpty() || !validQuarkServiceTicket(ticket)) {
            return;
        }
        String ticketDigest = sha256Hex(ticket.trim());
        java.util.LinkedHashMap<String, Long> mem = REJECTED_TICKET_EXPIRIES.get(cookieDigest);
        if (mem != null) {
            mem.remove(ticketDigest);
            if (mem.isEmpty()) REJECTED_TICKET_EXPIRIES.remove(cookieDigest);
        }
        if (sp != null && pendingEdit != null) {
            java.util.LinkedHashMap<String, Long> persisted =
                    loadPersistedRejectedLocked(sp, cookieDigest, nowMs);
            if (persisted.remove(ticketDigest) != null) {
                writePersistedRejectedLocked(pendingEdit, cookieDigest, persisted);
            }
        }
    }

    private static void recordTrackedRestoreLocked(TrackedRestoreHandle handle) {
        if (handle == null || handle.cookieDigest.isEmpty()) return;
        Object targetAccount = handle.accountRef.get();
        List<TrackedRestoreHandle> list = TRACKED_RESTORES.get(handle.cookieDigest);
        if (list == null) {
            list = new ArrayList<>();
            TRACKED_RESTORES.put(handle.cookieDigest, list);
        }
        // Prune dead WeakReferences and replace any previous record for the SAME plugin account
        // instance (preserving concurrent handles belonging to distinct plugin instances).
        for (int i = list.size() - 1; i >= 0; i--) {
            TrackedRestoreHandle existing = list.get(i);
            Object exAcc = existing.accountRef.get();
            if (exAcc == null || (targetAccount != null && exAcc == targetAccount)) {
                list.remove(i);
            }
        }
        list.add(handle);
        while (list.size() > MAX_TRACKED_HANDLES_PER_COOKIE) {
            list.remove(0);
        }
    }

    private static void removeTrackedRestoreMatchingLocked(
            String cookieDigest, Object targetAccount, String ticketDigest) {
        if (cookieDigest == null || cookieDigest.isEmpty() || targetAccount == null) return;
        List<TrackedRestoreHandle> list = TRACKED_RESTORES.get(cookieDigest);
        if (list == null) return;
        for (int i = list.size() - 1; i >= 0; i--) {
            TrackedRestoreHandle h = list.get(i);
            Object exAcc = h.accountRef.get();
            if (exAcc == null) {
                list.remove(i);
                continue;
            }
            if (exAcc == targetAccount
                    && (ticketDigest == null
                            || ticketDigest.isEmpty()
                            || ticketDigest.equals(h.effectiveTicketDigest))) {
                list.remove(i);
            }
        }
        if (list.isEmpty()) TRACKED_RESTORES.remove(cookieDigest);
    }

    private static void removeTrackedRestoreForAccountLocked(
            String cookieDigest, Object targetAccount) {
        removeTrackedRestoreMatchingLocked(cookieDigest, targetAccount, "");
    }

    static synchronized void clearRejectedTicketInMemory(String cookie, String ticket) {
        if (cookie == null || cookie.trim().isEmpty() || !validQuarkServiceTicket(ticket)) {
            return;
        }
        clearRejectedTicketForFreshSaveLocked(
                null, null, sha256Hex(cookie.trim()), ticket.trim(), System.currentTimeMillis());
    }

    private static void scrubLiveRejectedMobileIfMatching(
            Object account,
            String webFieldName,
            String mobileFieldName,
            String cleanCookie,
            String targetTicket) {
        if (account == null
                || webFieldName == null
                || webFieldName.isEmpty()
                || mobileFieldName == null
                || mobileFieldName.isEmpty()
                || cleanCookie == null
                || !validQuarkServiceTicket(targetTicket)) {
            return;
        }
        try {
            Field webField = account.getClass().getField(webFieldName);
            Field mobileField = account.getClass().getField(mobileFieldName);
            Object curWeb = webField.get(account);
            Object curMob = mobileField.get(account);
            String curWebStr = curWeb instanceof String ? ((String) curWeb).trim() : "";
            String curMobStr = curMob instanceof String ? ((String) curMob).trim() : "";
            if (cleanCookie.equals(curWebStr) && targetTicket.trim().equals(curMobStr)) {
                mobileField.set(account, "");
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
    }

    private TvFtyQuarkSession() {}

    static boolean validQuarkServiceTicket(String raw) {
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

    /**
     * Checks whether the persisted vault permits reading or writing a Quark service ticket for
     * {@code cleanCookie}. Rejects post-logout state ({@code cred_quark} cleared while {@code
     * ts_quark > 0}) and mismatched active vault accounts, while remaining compatible with
     * isolated tests where {@code cred_quark} was never written ({@code ts_quark == 0}).
     */
    private static boolean vaultAllowsQuarkAccount(SharedPreferences sp, String cleanCookie) {
        if (sp == null || cleanCookie == null || cleanCookie.isEmpty()) return false;
        String activeVault = sp.getString(KEY_VAULT_QUARK_CRED, "").trim();
        long activeRev = sp.getLong(KEY_VAULT_QUARK_TS, 0L);
        if (activeVault.isEmpty()) {
            return activeRev == 0L;
        }
        return activeVault.equals(cleanCookie);
    }

    static synchronized String readQuarkServiceTicket(Context context, String cookie) {
        if (context == null || cookie == null || cookie.trim().isEmpty()) return "";
        String cleanCookie = cookie.trim();
        try {
            SharedPreferences sp =
                    context.getApplicationContext()
                            .getSharedPreferences(
                                    NetdiskCookieSync.VAULT_PREF_NAME, Context.MODE_PRIVATE);
            if (!vaultAllowsQuarkAccount(sp, cleanCookie)) return "";
            String boundSha = sp.getString(KEY_QUARK_ST_COOKIE_SHA, "");
            String ticket = sp.getString(KEY_QUARK_ST_VAL, "").trim();
            if (!boundSha.isEmpty()
                    && boundSha.equals(sha256Hex(cleanCookie))
                    && validQuarkServiceTicket(ticket)) {
                return ticket;
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    static synchronized String readQuarkServiceTicketSource(Context context, String cookie) {
        if (context == null || cookie == null || cookie.trim().isEmpty()) return "";
        String cleanCookie = cookie.trim();
        try {
            SharedPreferences sp =
                    context.getApplicationContext()
                            .getSharedPreferences(
                                    NetdiskCookieSync.VAULT_PREF_NAME, Context.MODE_PRIVATE);
            if (!vaultAllowsQuarkAccount(sp, cleanCookie)) return "";
            String boundSha = sp.getString(KEY_QUARK_ST_COOKIE_SHA, "");
            if (!boundSha.isEmpty() && boundSha.equals(sha256Hex(cleanCookie))) {
                return sp.getString(KEY_QUARK_ST_SOURCE, "").trim();
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    static void saveQuarkServiceTicket(Context context, String cookie, String ticket) {
        saveQuarkServiceTicketIfAllowed(context, cookie, ticket, -1L, "");
    }

    static boolean saveQuarkServiceTicketWithSource(
            Context context, String cookie, String ticket, String source) {
        return saveQuarkServiceTicketIfAllowed(context, cookie, ticket, -1L, source);
    }

    static boolean saveQuarkServiceTicketAtRevision(
            Context context, String cookie, String ticket, long expectedRevision) {
        if (expectedRevision < 0L) return false;
        return saveQuarkServiceTicketIfAllowed(context, cookie, ticket, expectedRevision, "");
    }

    private static synchronized boolean saveQuarkServiceTicketIfAllowed(
            Context context, String cookie, String ticket, long expectedRevision, String source) {
        if (context == null
                || cookie == null
                || cookie.trim().isEmpty()
                || !validQuarkServiceTicket(ticket)) {
            return false;
        }
        String cleanCookie = cookie.trim();
        String cleanTicket = ticket.trim();
        String cleanSource = source == null ? "" : source.trim();
        try {
            SharedPreferences sp =
                    context.getApplicationContext()
                            .getSharedPreferences(
                                    NetdiskCookieSync.VAULT_PREF_NAME, Context.MODE_PRIVATE);
            if (!vaultAllowsQuarkAccount(sp, cleanCookie)) return false;
            if (expectedRevision >= 0L && sp.getLong(KEY_VAULT_QUARK_TS, 0L) != expectedRevision) {
                return false;
            }
            String cookieSha = sha256Hex(cleanCookie);
            SharedPreferences.Editor edit =
                    sp.edit()
                            .putString(KEY_QUARK_ST_COOKIE_SHA, cookieSha)
                            .putString(KEY_QUARK_ST_VAL, cleanTicket);
            if (cleanSource.isEmpty()) {
                edit.remove(KEY_QUARK_ST_SOURCE);
            } else {
                edit.putString(KEY_QUARK_ST_SOURCE, cleanSource);
            }
            clearRejectedTicketForFreshSaveLocked(
                    sp, edit, cookieSha, cleanTicket, System.currentTimeMillis());
            edit.apply();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static synchronized void clearQuarkServiceTicket(Context context) {
        clearRestoredAccounts();
        if (context == null) return;
        try {
            context.getApplicationContext()
                    .getSharedPreferences(NetdiskCookieSync.VAULT_PREF_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .remove(KEY_QUARK_ST_COOKIE_SHA)
                    .remove(KEY_QUARK_ST_VAL)
                    .remove(KEY_QUARK_ST_SOURCE)
                    .remove(KEY_QUARK_ST_REJ_CSHA)
                    .remove(KEY_QUARK_ST_REJ_DIGESTS)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    /**
     * Per-request rejection using the immutable {@link RestoreResult} returned by {@link
     * #restoreWithDetail}: operates strictly on the exact plugin account instance, ticket, and
     * vault revision used by THAT playback request without affecting any concurrent request.
     */
    static synchronized boolean invalidateRejectedRestore(
            Context context, String cookie, RestoreResult restore) {
        if (context == null
                || cookie == null
                || cookie.trim().isEmpty()
                || restore == null
                || !validQuarkServiceTicket(restore.effectiveMobileTicket)) {
            return false;
        }
        String cleanCookie = cookie.trim();
        String cookieSha = sha256Hex(cleanCookie);
        if (!restore.cookieDigest.isEmpty() && !cookieSha.equals(restore.cookieDigest)) {
            return false;
        }
        String targetTicket = restore.effectiveMobileTicket.trim();
        String ticketSha = sha256Hex(targetTicket);
        long nowMs = System.currentTimeMillis();
        SharedPreferences sp =
                context.getApplicationContext()
                        .getSharedPreferences(
                                NetdiskCookieSync.VAULT_PREF_NAME, Context.MODE_PRIVATE);
        if (restore.usedVaultTicket && restore.vaultRevision > 0L) {
            try {
                long curRev = sp.getLong(KEY_VAULT_QUARK_TS, 0L);
                String boundSha = sp.getString(KEY_QUARK_ST_COOKIE_SHA, "");
                String curTicket = sp.getString(KEY_QUARK_ST_VAL, "").trim();
                if (curRev != restore.vaultRevision
                        && cookieSha.equals(boundSha)
                        && targetTicket.equals(curTicket)) {
                    // Vault was explicitly renewed after this playback request began and still
                    // holds this ticket; do not poison or delete the freshly renewed ticket.
                    return false;
                }
            } catch (Throwable ignored) {
            }
        }
        markTicketRejectedLocked(sp, cookieSha, targetTicket, nowMs);

        Object targetAccount = restore.accountRef != null ? restore.accountRef.get() : null;
        if (targetAccount != null) {
            removeTrackedRestoreMatchingLocked(cookieSha, targetAccount, ticketSha);
        }

        if (!restore.usedVaultTicket) {
            scrubLiveRejectedMobileIfMatching(
                    targetAccount,
                    restore.webFieldName,
                    restore.mobileFieldName,
                    cleanCookie,
                    targetTicket);
            AppLog.i(
                    "CloudPlayback",
                    "Rejected plugin live Quark mobile ticket for request while preserving vault and other sites");
            return true;
        }

        boolean clearedVault = false;
        try {
            if (vaultAllowsQuarkAccount(sp, cleanCookie)) {
                long curRev = sp.getLong(KEY_VAULT_QUARK_TS, 0L);
                String boundSha = sp.getString(KEY_QUARK_ST_COOKIE_SHA, "");
                String curTicket = sp.getString(KEY_QUARK_ST_VAL, "").trim();
                boolean revMatches = restore.vaultRevision == 0L || curRev == restore.vaultRevision;
                if (revMatches && cookieSha.equals(boundSha) && targetTicket.equals(curTicket)) {
                    sp.edit()
                            .remove(KEY_QUARK_ST_COOKIE_SHA)
                            .remove(KEY_QUARK_ST_VAL)
                            .remove(KEY_QUARK_ST_SOURCE)
                            .apply();
                    clearedVault = true;
                }
            }
        } catch (Throwable ignored) {
        }
        boolean clearedLive = clearRejectedMobileFromRestoredAccounts(cookieSha, ticketSha);
        if (!clearedLive) {
            scrubLiveRejectedMobileIfMatching(
                    targetAccount,
                    restore.webFieldName,
                    restore.mobileFieldName,
                    cleanCookie,
                    targetTicket);
        }
        return clearedVault || clearedLive;
    }

    /**
     * Safe recovery for rejected mobile tickets: matches the exact ticket against per-instance
     * restore handles so overlapping requests for the same account never clobber one another,
     * never deletes an unrelated verified vault ticket, and persists a bounded rejected-ticket
     * digest so cold restarts do not re-adopt the rejected ticket.
     */
    static synchronized boolean invalidateRejectedTicket(
            Context context, String cookie, String rejectedTicket) {
        if (context == null
                || cookie == null
                || cookie.trim().isEmpty()
                || !validQuarkServiceTicket(rejectedTicket)) {
            return false;
        }
        String cleanCookie = cookie.trim();
        String cleanTicket = rejectedTicket.trim();
        String cookieSha = sha256Hex(cleanCookie);
        String cleanTicketSha = sha256Hex(cleanTicket);
        long nowMs = System.currentTimeMillis();
        SharedPreferences sp =
                context.getApplicationContext()
                        .getSharedPreferences(
                                NetdiskCookieSync.VAULT_PREF_NAME, Context.MODE_PRIVATE);

        List<TrackedRestoreHandle> allHandles = TRACKED_RESTORES.get(cookieSha);
        List<TrackedRestoreHandle> liveHandles = new ArrayList<>();
        List<TrackedRestoreHandle> exactMatches = new ArrayList<>();
        if (allHandles != null) {
            for (int i = allHandles.size() - 1; i >= 0; i--) {
                TrackedRestoreHandle h = allHandles.get(i);
                if (h.accountRef.get() == null) {
                    allHandles.remove(i);
                    continue;
                }
                liveHandles.add(h);
                if (cleanTicketSha.equals(h.effectiveTicketDigest)) {
                    exactMatches.add(h);
                }
            }
            if (allHandles.isEmpty()) TRACKED_RESTORES.remove(cookieSha);
        }

        if (!exactMatches.isEmpty()) {
            markTicketRejectedLocked(sp, cookieSha, cleanTicket, nowMs);
            boolean anyUsedVault = false;
            for (TrackedRestoreHandle match : exactMatches) {
                Object acc = match.accountRef.get();
                if (acc != null) {
                    removeTrackedRestoreMatchingLocked(cookieSha, acc, cleanTicketSha);
                    scrubLiveRejectedMobileIfMatching(
                            acc,
                            match.webFieldName,
                            match.mobileFieldName,
                            cleanCookie,
                            cleanTicket);
                }
                if (match.usedVaultTicket) anyUsedVault = true;
            }
            if (!anyUsedVault) {
                AppLog.i(
                        "CloudPlayback",
                        "Rejected plugin live Quark mobile ticket while preserving distinct vault ticket and concurrent sites");
                return true;
            }
            boolean clearedVault = false;
            try {
                if (vaultAllowsQuarkAccount(sp, cleanCookie)) {
                    String boundSha = sp.getString(KEY_QUARK_ST_COOKIE_SHA, "");
                    String curTicket = sp.getString(KEY_QUARK_ST_VAL, "").trim();
                    if (cookieSha.equals(boundSha) && cleanTicket.equals(curTicket)) {
                        sp.edit()
                                .remove(KEY_QUARK_ST_COOKIE_SHA)
                                .remove(KEY_QUARK_ST_VAL)
                                .remove(KEY_QUARK_ST_SOURCE)
                                .apply();
                        clearedVault = true;
                    }
                }
            } catch (Throwable ignored) {
            }
            boolean clearedLive =
                    clearRejectedMobileFromRestoredAccounts(cookieSha, cleanTicketSha);
            return clearedVault || clearedLive;
        }

        // Compatibility fallback for legacy callers that passed vault ticket while a single
        // unambiguous plugin instance actually ran with its own unverified live ticket.
        if (liveHandles.size() == 1 && !liveHandles.get(0).usedVaultTicket) {
            TrackedRestoreHandle sole = liveHandles.get(0);
            String actualRejected = sole.effectiveTicket;
            markTicketRejectedLocked(sp, cookieSha, actualRejected, nowMs);
            Object acc = sole.accountRef.get();
            if (acc != null) {
                removeTrackedRestoreForAccountLocked(cookieSha, acc);
                scrubLiveRejectedMobileIfMatching(
                        acc, sole.webFieldName, sole.mobileFieldName, cleanCookie, actualRejected);
            }
            AppLog.i(
                    "CloudPlayback",
                    "Rejected sole live plugin Quark ticket while preserving distinct vault ticket");
            return true;
        }

        // Ambiguous legacy caller with multiple concurrent handles where none used cleanTicket:
        // do NOT delete any verified vault ticket or alter any concurrent plugin handle.
        if (!liveHandles.isEmpty()) {
            return false;
        }

        // Direct call with no active handle (e.g. isolated recovery or post-restart): reject ONLY
        // the exact cleanTicket if matching in vault or RESTORED.
        markTicketRejectedLocked(sp, cookieSha, cleanTicket, nowMs);
        boolean clearedVault = false;
        try {
            if (vaultAllowsQuarkAccount(sp, cleanCookie)) {
                String boundSha = sp.getString(KEY_QUARK_ST_COOKIE_SHA, "");
                String curTicket = sp.getString(KEY_QUARK_ST_VAL, "").trim();
                if (cookieSha.equals(boundSha) && cleanTicket.equals(curTicket)) {
                    sp.edit()
                            .remove(KEY_QUARK_ST_COOKIE_SHA)
                            .remove(KEY_QUARK_ST_VAL)
                            .remove(KEY_QUARK_ST_SOURCE)
                            .apply();
                    clearedVault = true;
                }
            }
        } catch (Throwable ignored) {
        }
        boolean clearedLive = clearRejectedMobileFromRestoredAccounts(cookieSha, cleanTicketSha);
        if (clearedVault || clearedLive) {
            AppLog.i(
                    "CloudPlayback",
                    "Cleared rejected Quark mobile ticket while preserving web login and grants");
        }
        return clearedVault || clearedLive;
    }

    static RestoreOutcome restore(
            Context context, String cookie, Cms.Site site, Object spider, File jar, String sha) {
        return restoreWithDetail(context, cookie, site, spider, jar, sha).outcome;
    }

    static RestoreResult restoreWithDetail(
            Context context, String cookie, Cms.Site site, Object spider, File jar, String sha) {
        if (context == null
                || site == null
                || site.api == null
                || spider == null
                || cookie == null
                || cookie.trim().isEmpty()) {
            return RestoreResult.NOT_APPLICABLE;
        }
        String cleanCookie = cookie.trim();
        try {
            Class<?> cloud = null;
            Class<?> pan = findPanClass(spider);
            if (pan != null) {
                for (Field field : pan.getDeclaredFields()) {
                    if (!CLOUD.equals(field.getType().getName())) continue;
                    if (cloud != null) return RestoreResult.NOT_APPLICABLE;
                    cloud = field.getType();
                }
            }
            if (cloud == null) {
                Set<ClassLoader> candidates = new java.util.LinkedHashSet<>();
                ClassLoader primaryLoader = spider.getClass().getClassLoader();
                if (primaryLoader != null) candidates.add(primaryLoader);
                if (spider instanceof com.github.catvod.crawler.Spider) {
                    candidates.addAll(
                            CspEngine.collectPluginLoaders(
                                    primaryLoader, (com.github.catvod.crawler.Spider) spider));
                }
                for (ClassLoader cl : candidates) {
                    if (cl == null) continue;
                    try {
                        Class<?> c = Class.forName(CLOUD, false, cl);
                        if (c.getClassLoader() == cl) {
                            cloud = c;
                            break;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (cloud == null) return RestoreResult.NOT_APPLICABLE;
            ClassLoader loader = cloud.getClassLoader();
            Binding binding;
            synchronized (BINDINGS) {
                binding = BINDINGS.get(cloud);
            }
            if (binding == null) {
                File contract =
                        loader == spider.getClass().getClassLoader()
                                ? jar
                                : delegateFile(context, loader);
                binding = contract == null ? null : find(contract);
                if (binding == null
                        && jar != null
                        && loader != spider.getClass().getClassLoader()) {
                    binding = packagedBinding(jar);
                }
                if (binding == null) {
                    return RestoreResult.WEB_ONLY;
                }
                synchronized (BINDINGS) {
                    BINDINGS.put(cloud, binding);
                }
            }
            Class<?> type = Class.forName(binding.owner, false, loader);
            if (type.getClassLoader() != loader) return RestoreResult.WEB_ONLY;
            Method factory = type.getMethod(binding.factory);
            Field web = type.getField(binding.webField);
            Field mobile = type.getField(binding.mobileField);
            if (!Modifier.isStatic(factory.getModifiers())
                    || factory.getReturnType() != type
                    || web.getDeclaringClass() != type
                    || mobile.getDeclaringClass() != type
                    || !accountField(web)
                    || !accountField(mobile)) {
                return RestoreResult.WEB_ONLY;
            }
            Object account = factory.invoke(null);
            if (account == null) return RestoreResult.WEB_ONLY;

            return restoreLocked(
                    context, cleanCookie, site.key == null ? "" : site.key, account, web, mobile);
        } catch (ReflectiveOperationException
                | IOException
                | RuntimeException
                | LinkageError unsupported) {
            return RestoreResult.WEB_ONLY;
        }
    }

    private static synchronized RestoreResult restoreLocked(
            Context context,
            String cleanCookie,
            String siteKey,
            Object account,
            Field web,
            Field mobile)
            throws IllegalAccessException {
        SharedPreferences sp =
                context.getApplicationContext()
                        .getSharedPreferences(
                                NetdiskCookieSync.VAULT_PREF_NAME, Context.MODE_PRIVATE);
        if (!vaultAllowsQuarkAccount(sp, cleanCookie)) {
            return RestoreResult.WEB_ONLY;
        }
        long nowMs = System.currentTimeMillis();
        long vaultRev = sp.getLong(KEY_VAULT_QUARK_TS, 0L);

        Object existingWebObj = web.get(account);
        Object existingMobileObj = mobile.get(account);
        String existingWeb =
                existingWebObj instanceof String ? ((String) existingWebObj).trim() : "";
        String existingMobile =
                existingMobileObj instanceof String ? ((String) existingMobileObj).trim() : "";
        String cleanCookieDigest = sha256Hex(cleanCookie);
        RestoredAccount prior = RESTORED.get(account);

        boolean webMatches = !existingWeb.isEmpty() && cleanCookie.equals(existingWeb);
        boolean foreignWeb = !existingWeb.isEmpty() && !webMatches;
        boolean liveMobileValid = validQuarkServiceTicket(existingMobile);
        boolean liveMobileRejected =
                liveMobileValid
                        && isTicketRejectedLocked(sp, cleanCookieDigest, existingMobile, nowMs);
        boolean webWrittenByAppWebOnly =
                prior != null && prior.webOnlyByApp && cleanCookieDigest.equals(prior.webDigest);
        boolean liveMobileWrittenByApp =
                prior != null
                        && prior.wroteMobile
                        && liveMobileValid
                        && sha256Hex(existingMobile).equals(prior.mobileDigest);

        // Only treat the singleton's live (web, mobile) pair as plugin-confirmed when:
        // (1) web matches cleanCookie, (2) mobile is valid and NOT previously rejected (including
        // across cold restarts via persisted digests), (3) we did NOT inject cleanCookie in
        // web-only mode, and (4) the live mobile value is NOT merely our own earlier write.
        boolean pluginLiveMatchingPair =
                webMatches
                        && liveMobileValid
                        && !liveMobileRejected
                        && !webWrittenByAppWebOnly
                        && !liveMobileWrittenByApp;

        String ticket = readQuarkServiceTicket(context, cleanCookie);
        boolean vaultTicketUsable =
                !ticket.isEmpty() && !isTicketRejectedLocked(sp, cleanCookieDigest, ticket, nowMs);

        if (pluginLiveMatchingPair) {
            boolean usedVault = vaultTicketUsable && ticket.equals(existingMobile);
            if (!vaultTicketUsable) {
                // Capture the plugin's verified live pair for this exact account without
                // overwriting
                // or claiming ownership of the plugin's own fields.
                saveQuarkServiceTicketWithSource(
                        context, cleanCookie, existingMobile, "live_singleton");
                usedVault = true;
            } else if (!ticket.equals(existingMobile)) {
                // Conflict between a local cached ticket and a live matching plugin ticket:
                // NEVER overwrite the live plugin ticket with a local value. If the stored local
                // ticket has no verified provenance (legacy pre-fix entry), safely heal it with
                // the live plugin's matching ticket.
                String storedSource = readQuarkServiceTicketSource(context, cleanCookie);
                if (storedSource.isEmpty()) {
                    saveQuarkServiceTicketWithSource(
                            context, cleanCookie, existingMobile, "live_singleton");
                    usedVault = true;
                }
                AppLog.i(
                        "CloudPlayback",
                        "FTY Quark live ticket differs from cached value; preserving live session");
            }
            recordTrackedRestoreLocked(
                    new TrackedRestoreHandle(
                            account,
                            web.getName(),
                            mobile.getName(),
                            cleanCookieDigest,
                            existingMobile,
                            usedVault,
                            siteKey,
                            vaultRev));
            return new RestoreResult(
                    RestoreOutcome.RESTORED_FULL,
                    existingMobile,
                    usedVault,
                    siteKey,
                    cleanCookieDigest,
                    account,
                    web.getName(),
                    mobile.getName(),
                    vaultRev);
        }

        if (vaultTicketUsable) {
            if (applyAccount(account, web, mobile, existingWebObj, cleanCookie, ticket)) {
                recordTrackedRestoreLocked(
                        new TrackedRestoreHandle(
                                account,
                                web.getName(),
                                mobile.getName(),
                                cleanCookieDigest,
                                ticket,
                                true,
                                siteKey,
                                vaultRev));
                AppLog.i(
                        "CloudPlayback",
                        "FTY Quark account restored with web cookie and mobile ticket");
                return new RestoreResult(
                        RestoreOutcome.RESTORED_FULL,
                        ticket,
                        true,
                        siteKey,
                        cleanCookieDigest,
                        account,
                        web.getName(),
                        mobile.getName(),
                        vaultRev);
            }
        }

        removeTrackedRestoreForAccountLocked(cleanCookieDigest, account);
        // Web-only fallback (no usable paired mobile ticket in vault):
        // Never overwrite a foreign account's live session or attach our web cookie alongside an
        // unowned/foreign mobile ticket — preserve independent plugin accounts and let CspEngine
        // resolve directly with the web cookie instead.
        if (foreignWeb || (liveMobileValid && !liveMobileRejected)) {
            return RestoreResult.WEB_ONLY;
        }
        if (webMatches && liveMobileRejected) {
            return RestoreResult.WEB_ONLY;
        }

        applyWebOnly(account, web, cleanCookie);
        return RestoreResult.WEB_ONLY;
    }

    /**
     * Reads live Quark web cookie and mobile service ticket from an initialized FTY {@code *Guard}
     * spider (including {@code csp_MyDriveGuard} which may reference {@code Cloud_quark} without
     * extending {@code Pan}). Returns {@code null} if unavailable or empty; never mutates state.
     */
    static String[] readLiveAccount(
            Context context, Object spider, File jar, Iterable<ClassLoader> extraLoaders) {
        if (context == null || spider == null) return null;
        try {
            Class<?> cloud = null;
            Class<?> pan = findPanClass(spider);
            if (pan != null) {
                for (Field field : pan.getDeclaredFields()) {
                    if (!CLOUD.equals(field.getType().getName())) continue;
                    cloud = field.getType();
                    break;
                }
            }
            if (cloud == null) {
                java.util.LinkedHashSet<ClassLoader> loaders = new java.util.LinkedHashSet<>();
                if (spider.getClass().getClassLoader() != null) {
                    loaders.add(spider.getClass().getClassLoader());
                }
                if (extraLoaders != null) {
                    for (ClassLoader cl : extraLoaders) {
                        if (cl != null) loaders.add(cl);
                    }
                }
                for (ClassLoader cl : loaders) {
                    try {
                        Class<?> candidate = Class.forName(CLOUD, false, cl);
                        if (candidate.getClassLoader()
                                != TvFtyQuarkSession.class.getClassLoader()) {
                            cloud = candidate;
                            break;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (cloud == null) return null;
            ClassLoader loader = cloud.getClassLoader();
            Binding binding;
            synchronized (BINDINGS) {
                binding = BINDINGS.get(cloud);
            }
            if (binding == null) {
                File contract =
                        loader == spider.getClass().getClassLoader()
                                ? jar
                                : delegateFile(context, loader);
                binding = contract == null ? null : find(contract);
                if (binding == null
                        && jar != null
                        && loader != spider.getClass().getClassLoader()) {
                    binding = packagedBinding(jar);
                }
                if (binding == null && jar != null) {
                    binding = find(jar);
                }
                if (binding == null) return null;
                synchronized (BINDINGS) {
                    BINDINGS.put(cloud, binding);
                }
            }
            Class<?> type = Class.forName(binding.owner, false, loader);
            if (type.getClassLoader() != loader) return null;
            Method factory = type.getMethod(binding.factory);
            Field web = type.getField(binding.webField);
            Field mobile = type.getField(binding.mobileField);
            if (!Modifier.isStatic(factory.getModifiers())
                    || factory.getReturnType() != type
                    || web.getDeclaringClass() != type
                    || mobile.getDeclaringClass() != type
                    || !accountField(web)
                    || !accountField(mobile)) {
                return null;
            }
            Object account = factory.invoke(null);
            if (account == null) return null;
            return readAccountState(context, account, web, mobile);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static synchronized String[] readAccountState(
            Context context, Object account, Field web, Field mobile)
            throws IllegalAccessException {
        Object rawWeb = web.get(account);
        Object rawMobile = mobile.get(account);
        String webStr = rawWeb instanceof String ? ((String) rawWeb).trim() : "";
        String mobStr = rawMobile instanceof String ? ((String) rawMobile).trim() : "";
        RestoredAccount prior = RESTORED.get(account);
        boolean untrustedWebOnlyMobile =
                prior != null
                        && prior.webOnlyByApp
                        && !webStr.isEmpty()
                        && sha256Hex(webStr).equals(prior.webDigest);
        if (webStr.isEmpty() && mobStr.isEmpty()) return null;
        SharedPreferences sp = null;
        try {
            if (context != null) {
                sp =
                        context.getApplicationContext()
                                .getSharedPreferences(
                                        NetdiskCookieSync.VAULT_PREF_NAME, Context.MODE_PRIVATE);
            }
        } catch (Throwable ignored) {
        }
        boolean rejectedLive =
                !webStr.isEmpty()
                        && isTicketRejectedLocked(
                                sp, sha256Hex(webStr), mobStr, System.currentTimeMillis());
        String safeMobile =
                !untrustedWebOnlyMobile && !rejectedLive && validQuarkServiceTicket(mobStr)
                        ? mobStr
                        : "";
        return new String[] {webStr, safeMobile};
    }

    /**
     * Returns {@code true} ONLY when the plugin's live Quark singleton carries a genuine
     * plugin-owned login (not an account written onto the shared singleton by this app via {@link
     * #restore}). Checks {@link #RESTORED} provenance against live {@code web} and {@code mobile}
     * fields so an unauthorized site sharing the same plugin singleton or ClassLoader can never
     * ride on another authorized site's app-restored login.
     */
    static boolean hasIndependentLiveAccount(
            Context context, Object spider, File jar, Iterable<ClassLoader> extraLoaders) {
        if (context == null || spider == null) return false;
        try {
            Class<?> cloud = null;
            Class<?> pan = findPanClass(spider);
            if (pan != null) {
                for (Field field : pan.getDeclaredFields()) {
                    if (!CLOUD.equals(field.getType().getName())) continue;
                    cloud = field.getType();
                    break;
                }
            }
            if (cloud == null) {
                java.util.LinkedHashSet<ClassLoader> loaders = new java.util.LinkedHashSet<>();
                if (spider.getClass().getClassLoader() != null) {
                    loaders.add(spider.getClass().getClassLoader());
                }
                if (extraLoaders != null) {
                    for (ClassLoader cl : extraLoaders) {
                        if (cl != null) loaders.add(cl);
                    }
                }
                for (ClassLoader cl : loaders) {
                    try {
                        Class<?> candidate = Class.forName(CLOUD, false, cl);
                        if (candidate.getClassLoader()
                                != TvFtyQuarkSession.class.getClassLoader()) {
                            cloud = candidate;
                            break;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (cloud == null) return false;
            ClassLoader loader = cloud.getClassLoader();
            Binding binding;
            synchronized (BINDINGS) {
                binding = BINDINGS.get(cloud);
            }
            if (binding == null) {
                File contract =
                        loader == spider.getClass().getClassLoader()
                                ? jar
                                : delegateFile(context, loader);
                binding = contract == null ? null : find(contract);
                if (binding == null
                        && jar != null
                        && loader != spider.getClass().getClassLoader()) {
                    binding = packagedBinding(jar);
                }
                if (binding == null && jar != null) {
                    binding = find(jar);
                }
                if (binding == null) return false;
                synchronized (BINDINGS) {
                    BINDINGS.put(cloud, binding);
                }
            }
            Class<?> type = Class.forName(binding.owner, false, loader);
            if (type.getClassLoader() != loader) return false;
            Method factory = type.getMethod(binding.factory);
            Field web = type.getField(binding.webField);
            Field mobile = type.getField(binding.mobileField);
            if (!Modifier.isStatic(factory.getModifiers())
                    || factory.getReturnType() != type
                    || web.getDeclaringClass() != type
                    || mobile.getDeclaringClass() != type
                    || !accountField(web)
                    || !accountField(mobile)) {
                return false;
            }
            Object account = factory.invoke(null);
            if (account == null) return false;
            synchronized (TvFtyQuarkSession.class) {
                Object rawWeb = web.get(account);
                Object rawMobile = mobile.get(account);
                String webStr = rawWeb instanceof String ? ((String) rawWeb).trim() : "";
                String mobStr = rawMobile instanceof String ? ((String) rawMobile).trim() : "";
                boolean hasWeb = !webStr.isEmpty();
                boolean hasValidMobile = validQuarkServiceTicket(mobStr);
                if (!hasWeb && !hasValidMobile) return false;
                RestoredAccount prior = RESTORED.get(account);
                if (prior == null) return true;
                boolean webWrittenByApp =
                        prior.wroteWeb && hasWeb && sha256Hex(webStr).equals(prior.webDigest);
                boolean mobileWrittenByApp =
                        prior.wroteMobile
                                && hasValidMobile
                                && sha256Hex(mobStr).equals(prior.mobileDigest);
                if (webWrittenByApp) {
                    // The live web session currently on this singleton was injected by this app.
                    // Neither web-only injection nor full app restoration counts as an independent
                    // plugin login; only if the plugin replaced web with its own different account
                    // (webWrittenByApp == false) is it treated as independent.
                    return false;
                }
                if (!hasWeb && mobileWrittenByApp) {
                    return false;
                }
                return true;
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    static Binding packagedBinding(File jar) throws IOException {
        if (jar == null || !jar.isFile()) return null;
        try (ZipFile outer = new ZipFile(jar)) {
            ZipEntry entry = outer.getEntry("assets/ftyshinidie.guard");
            if (entry == null || entry.getSize() < 30 || entry.getSize() > MAX_DEX_BYTES) {
                return null;
            }
            byte[] payload;
            try (InputStream in = outer.getInputStream(entry)) {
                payload = readDex(in, (int) entry.getSize());
            }
            for (int i = 0; i < payload.length; i++) {
                byte b = payload[i];
                if (b == 1 || b == 2 || b == 5 || b == 6) payload[i] ^= 7;
            }
            try (java.util.zip.ZipInputStream in =
                    new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(payload))) {
                ZipEntry dex = in.getNextEntry();
                if (dex == null || !"classes.dex".equals(dex.getName())) return null;
                byte[] header = new byte[112];
                new java.io.DataInputStream(in).readFully(header);
                int size = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getInt(32);
                if (size < header.length || size > MAX_DEX_BYTES) return null;
                byte[] bytes = java.util.Arrays.copyOf(header, size);
                new java.io.DataInputStream(in)
                        .readFully(bytes, header.length, size - header.length);
                if (in.read() != -1) return null;
                return findBinding(java.util.Collections.singletonList(new Dex(bytes)));
            }
        }
    }

    static Class<?> findPanClass(Object spider) throws IllegalAccessException {
        if (spider == null) return null;
        for (Class<?> type = spider.getClass(); type != null; type = type.getSuperclass()) {
            if (PAN.equals(type.getName())) return type;
            if (GUARD.equals(type.getName())) return wrappedPanClass(type, spider);
        }
        return null;
    }

    private static Class<?> wrappedPanClass(Class<?> guard, Object wrapper)
            throws IllegalAccessException {
        Class<?> pan = null;
        for (Field field : guard.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())
                    || !Spider.class.isAssignableFrom(field.getType())) {
                continue;
            }
            field.setAccessible(true);
            Object delegate = field.get(wrapper);
            if (delegate == null || delegate == wrapper) continue;
            Class<?> type = delegate.getClass();
            if (type.getClassLoader() == guard.getClassLoader()
                    || type.getClassLoader() == TvFtyQuarkSession.class.getClassLoader()) {
                continue;
            }
            while (type != null && !PAN.equals(type.getName())) type = type.getSuperclass();
            if (type == null) continue;
            if (pan != null) return null;
            pan = type;
        }
        return pan;
    }

    private static File delegateFile(Context context, ClassLoader loader) throws IOException {
        if (!(loader instanceof dalvik.system.DexClassLoader)) return null;
        File filesDir = context.getFilesDir();
        File dataDir = filesDir != null ? filesDir.getParentFile() : null;
        if (dataDir == null) return null;
        String dataPath = dataDir.getCanonicalPath() + File.separator;
        File matched = null;
        for (String path : dexLoaderPaths(loader.toString())) {
            File candidate = new File(path).getCanonicalFile();
            if (!candidate.getPath().startsWith(dataPath)
                    || !candidate.isFile()
                    || candidate.length() < 112
                    || candidate.length() > MAX_DEX_BYTES) {
                continue;
            }
            if (matched != null && !matched.equals(candidate)) return null;
            matched = candidate;
        }
        return matched;
    }

    static List<String> dexLoaderPaths(String description) {
        List<String> paths = new ArrayList<>();
        if (description == null) return paths;
        java.util.regex.Matcher matches =
                java.util.regex.Pattern.compile("(?:zip|dex) file \"([^\"]+)\"")
                        .matcher(description);
        while (matches.find()) paths.add(matches.group(1));
        return paths;
    }

    private static boolean accountField(Field field) {
        int flags = field.getModifiers();
        return field.getType() == String.class
                && !Modifier.isStatic(flags)
                && !Modifier.isFinal(flags);
    }

    private static synchronized boolean applyAccount(
            Object account,
            Field web,
            Field mobile,
            Object previousWeb,
            String cookie,
            String ticket)
            throws IllegalAccessException {
        if (account == null) return false;
        RestoredAccount previousRestored = RESTORED.get(account);
        RestoredAccount restored =
                new RestoredAccount(
                        web.getName(),
                        mobile.getName(),
                        sha256Hex(cookie),
                        sha256Hex(ticket),
                        true,
                        true,
                        false);
        RESTORED.put(account, restored);
        web.set(account, cookie);
        try {
            mobile.set(account, ticket);
        } catch (IllegalAccessException | RuntimeException failed) {
            try {
                web.set(account, previousWeb instanceof String ? previousWeb : "");
            } catch (IllegalAccessException | RuntimeException ignored) {
                restored.clearMatching(account);
            }
            if (previousRestored != null) RESTORED.put(account, previousRestored);
            else RESTORED.remove(account);
            throw failed;
        }
        return true;
    }

    private static synchronized void applyWebOnly(Object account, Field web, String cookie)
            throws IllegalAccessException {
        if (account == null) return;
        RESTORED.put(
                account,
                new RestoredAccount(web.getName(), "", sha256Hex(cookie), "", true, false, true));
        web.set(account, cookie);
    }

    static synchronized void clearRestoredAccounts() {
        for (java.util.Map.Entry<Object, RestoredAccount> entry : RESTORED.entrySet()) {
            Object account = entry.getKey();
            if (account != null) entry.getValue().clearMatching(account);
        }
        RESTORED.clear();
        TRACKED_RESTORES.clear();
        REJECTED_TICKET_EXPIRIES.clear();
    }

    private static synchronized boolean clearRejectedMobileFromRestoredAccounts(
            String cookieSha, String ticketSha) {
        boolean cleared = false;
        java.util.List<Object> demoteKeys = new java.util.ArrayList<>();
        for (java.util.Map.Entry<Object, RestoredAccount> entry : RESTORED.entrySet()) {
            Object account = entry.getKey();
            RestoredAccount ra = entry.getValue();
            if (account == null || ra == null) continue;
            if (ra.wroteMobile
                    && cookieSha.equals(ra.webDigest)
                    && ticketSha.equals(ra.mobileDigest)) {
                ra.clearMobileMatching(account);
                demoteKeys.add(account);
                cleared = true;
            }
        }
        for (Object account : demoteKeys) {
            RestoredAccount ra = RESTORED.get(account);
            if (ra != null) {
                RESTORED.put(
                        account,
                        new RestoredAccount(
                                ra.webName, "", ra.webDigest, "", ra.wroteWeb, false, true));
            }
        }
        return cleared;
    }

    private static final class RestoredAccount {
        private final String webName, mobileName, webDigest, mobileDigest;
        private final boolean wroteWeb, wroteMobile, webOnlyByApp;

        RestoredAccount(
                String webName,
                String mobileName,
                String webDigest,
                String mobileDigest,
                boolean wroteWeb,
                boolean wroteMobile,
                boolean webOnlyByApp) {
            this.webName = webName;
            this.mobileName = mobileName;
            this.webDigest = webDigest;
            this.mobileDigest = mobileDigest;
            this.wroteWeb = wroteWeb;
            this.wroteMobile = wroteMobile;
            this.webOnlyByApp = webOnlyByApp;
        }

        void clearMatching(Object account) {
            if (wroteWeb && !webName.isEmpty() && !webDigest.isEmpty()) {
                clearField(account, webName, webDigest);
            }
            clearMobileMatching(account);
        }

        void clearMobileMatching(Object account) {
            if (wroteMobile && !mobileName.isEmpty() && !mobileDigest.isEmpty()) {
                clearField(account, mobileName, mobileDigest);
            }
        }

        private void clearField(Object account, String name, String digest) {
            try {
                Field field = account.getClass().getField(name);
                Object current = field.get(account);
                if (current instanceof String && digest.equals(sha256Hex((String) current))) {
                    field.set(account, "");
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }
        }
    }

    static final class Binding {
        final String owner, factory, webField, mobileField;

        Binding(String owner, String factory, String webField, String mobileField) {
            this.owner = owner;
            this.factory = factory;
            this.webField = webField;
            this.mobileField = mobileField;
        }
    }

    static Binding find(File jar) throws IOException {
        if (jar == null || !jar.isFile()) return null;
        List<Dex> dexFiles = new ArrayList<>();
        try (InputStream header = new FileInputStream(jar)) {
            if (header.read() == 'd' && header.read() == 'e' && header.read() == 'x') {
                long size = jar.length();
                if (size < 112 || size > MAX_DEX_BYTES) return null;
                try (InputStream dex = new FileInputStream(jar)) {
                    dexFiles.add(new Dex(readDex(dex, (int) size)));
                }
                return findBinding(dexFiles);
            }
        }
        int total = 0;
        try (ZipFile archive = new ZipFile(jar)) {
            Enumeration<? extends ZipEntry> entries = archive.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (!entry.getName().matches("classes(?:[2-9]|[1-9][0-9]+)?\\.dex")) continue;
                if (dexFiles.size() == MAX_DEX_FILES
                        || entry.getSize() < 112
                        || entry.getSize() > MAX_DEX_BYTES - total) {
                    return null;
                }
                byte[] bytes;
                try (InputStream input = archive.getInputStream(entry)) {
                    bytes = readDex(input, (int) entry.getSize());
                }
                total += bytes.length;
                dexFiles.add(new Dex(bytes));
            }
        }
        return findBinding(dexFiles);
    }

    private static byte[] readDex(InputStream input, int size) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream(size);
        byte[] buffer = new byte[8192];
        int left = size;
        while (left > 0) {
            int length = input.read(buffer, 0, Math.min(left, buffer.length));
            if (length <= 0) throw new IOException("Incomplete plugin DEX");
            output.write(buffer, 0, length);
            left -= length;
        }
        if (input.read() != -1) throw new IOException("Plugin DEX size changed");
        return output.toByteArray();
    }

    private static Binding findBinding(List<Dex> dexFiles) {
        Set<String> singletons = new HashSet<>();
        for (Dex dex : dexFiles) {
            dex.visitClass(
                    "L" + CLOUD.replace('.', '/') + ";",
                    (index, access, code) ->
                            dex.visitInstructions(
                                    code,
                                    (opcode, operand) -> {
                                        if (opcode != 0x71 && opcode != 0x77) return;
                                        String owner = dex.methodOwner(operand);
                                        if (owner.startsWith(MERGE_PREFIX)
                                                && dex.methodSignature(operand)
                                                        .equals("()" + owner)) {
                                            singletons.add(owner + dex.methodName(operand));
                                        }
                                    }));
        }
        if (singletons.size() != 1) return null;
        String singleton = singletons.iterator().next();
        int end = singleton.indexOf(';') + 1;
        String owner = singleton.substring(0, end);
        Set<String> webFields = new HashSet<>();
        Set<String> mobileFields = new HashSet<>();
        for (Dex dex : dexFiles) {
            dex.visitClass(
                    owner,
                    (index, access, code) -> {
                        String signature = dex.methodSignature(index);
                        boolean isStatic = (access & Modifier.STATIC) != 0;
                        Set<String> target = null;
                        if (!isStatic
                                && ("(Lokhttp3/Response;" + STRING + ")Z").equals(signature)) {
                            target = webFields;
                        } else if (isStatic
                                && signature.startsWith("(" + owner + STRING)
                                && signature.endsWith(")V")) {
                            target = mobileFields;
                        }
                        if (target == null) return;
                        final Set<String> fields = target;
                        dex.visitInstructions(
                                code,
                                (opcode, operand) -> {
                                    if (opcode == 0x5b
                                            && owner.equals(dex.fieldOwner(operand))
                                            && STRING.equals(dex.fieldType(operand))) {
                                        fields.add(dex.fieldName(operand));
                                    }
                                });
                    });
        }
        if (webFields.size() != 1 || mobileFields.size() != 1 || webFields.equals(mobileFields)) {
            return null;
        }
        return new Binding(
                owner.substring(1, end - 1).replace('/', '.'),
                singleton.substring(end),
                webFields.iterator().next(),
                mobileFields.iterator().next());
    }

    static String sha256Hex(String value) {
        if (value == null) return "";
        try {
            byte[] bytes =
                    MessageDigest.getInstance("SHA-256")
                            .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder s = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) s.append(String.format(Locale.ROOT, "%02x", b & 255));
            return s.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private interface MethodVisitor {
        void visit(int index, int access, int code);
    }

    private interface InstructionVisitor {
        void visit(int opcode, int operand);
    }

    private static final class Dex {
        private final ByteBuffer bytes;

        Dex(byte[] input) throws IOException {
            bytes = ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN);
            if (bytes.getInt(0) != 0x0a786564
                    || bytes.getInt(32) != input.length
                    || bytes.getInt(36) != 112
                    || bytes.getInt(40) != 0x12345678) {
                throw new IOException("Unsupported plugin DEX");
            }
        }

        private int item(int header, int index, int width) {
            int count = bytes.getInt(header);
            int offset = bytes.getInt(header + 4);
            long position = (long) offset + (long) index * width;
            if (index < 0 || index >= count || offset < 112 || position + width > bytes.limit()) {
                throw new IllegalArgumentException("Invalid DEX table");
            }
            return (int) position;
        }

        private int u16(int offset) {
            return bytes.getShort(offset) & 0xffff;
        }

        private String string(int index) {
            int[] cursor = {bytes.getInt(item(56, index, 4))};
            uleb(cursor);
            int start = cursor[0], end = start;
            while (bytes.get(end) != 0) end++;
            return new String(bytes.array(), start, end - start, StandardCharsets.UTF_8);
        }

        private String type(int index) {
            return string(bytes.getInt(item(64, index, 4)));
        }

        String methodOwner(int index) {
            return type(u16(item(88, index, 8)));
        }

        String methodName(int index) {
            return string(bytes.getInt(item(88, index, 8) + 4));
        }

        String fieldOwner(int index) {
            return type(u16(item(80, index, 8)));
        }

        String fieldType(int index) {
            return type(u16(item(80, index, 8) + 2));
        }

        String fieldName(int index) {
            return string(bytes.getInt(item(80, index, 8) + 4));
        }

        String methodSignature(int index) {
            int proto = item(72, u16(item(88, index, 8) + 2), 12);
            int parameters = bytes.getInt(proto + 8);
            StringBuilder result = new StringBuilder("(");
            if (parameters != 0) {
                int count = bytes.getInt(parameters);
                if (count < 0 || count > 255) {
                    throw new IllegalArgumentException("Invalid DEX prototype");
                }
                for (int i = 0; i < count; i++) {
                    result.append(type(u16(parameters + 4 + i * 2)));
                }
            }
            return result.append(')').append(type(bytes.getInt(proto + 4))).toString();
        }

        private int uleb(int[] cursor) {
            int value = 0;
            for (int shift = 0; shift <= 28; shift += 7) {
                int unit = bytes.get(cursor[0]++) & 0xff;
                value |= (unit & 0x7f) << shift;
                if ((unit & 0x80) == 0 && value >= 0) return value;
            }
            throw new IllegalArgumentException("Invalid DEX index");
        }

        void visitClass(String descriptor, MethodVisitor visitor) {
            int classes = bytes.getInt(96);
            for (int i = 0; i < classes; i++) {
                int row = item(96, i, 32);
                if (!descriptor.equals(type(bytes.getInt(row)))) continue;
                int position = bytes.getInt(row + 24);
                if (position == 0) return;
                int[] cursor = {position};
                int staticFields = uleb(cursor), instanceFields = uleb(cursor);
                int directMethods = uleb(cursor), virtualMethods = uleb(cursor);
                for (int n = 0; n < staticFields + instanceFields; n++) {
                    uleb(cursor);
                    uleb(cursor);
                }
                visitMethods(cursor, directMethods, visitor);
                visitMethods(cursor, virtualMethods, visitor);
                return;
            }
        }

        private void visitMethods(int[] cursor, int count, MethodVisitor visitor) {
            int index = 0;
            for (int i = 0; i < count; i++) {
                int delta = uleb(cursor);
                if (delta > Integer.MAX_VALUE - index) {
                    throw new IllegalArgumentException("Invalid DEX method");
                }
                index += delta;
                int access = uleb(cursor), code = uleb(cursor);
                if (code != 0) visitor.visit(index, access, code);
            }
        }

        void visitInstructions(int code, InstructionVisitor visitor) {
            int count = bytes.getInt(code + 12);
            int start = code + 16;
            if (count < 0 || start < 112 || (long) start + 2L * count > bytes.limit()) {
                throw new IllegalArgumentException("Invalid DEX code item");
            }
            for (int pc = 0; pc < count; ) {
                int offset = start + pc * 2, unit = u16(offset), opcode = unit & 0xff;
                int width = instructionWidth(opcode, unit, offset);
                if (width <= 0 || width > count - pc) {
                    throw new IllegalArgumentException("Invalid DEX opcode");
                }
                if (opcode == 0x71 || opcode == 0x77 || opcode == 0x5b) {
                    visitor.visit(opcode, u16(offset + 2));
                }
                pc += width;
            }
        }

        private int instructionWidth(int opcode, int unit, int offset) {
            if (opcode == 0 && unit != 0) {
                switch (unit) {
                    case 0x100:
                        return 4 + 2 * u16(offset + 2);
                    case 0x200:
                        return 2 + 4 * u16(offset + 2);
                    case 0x300:
                        long elements = bytes.getInt(offset + 4) & 0xffffffffL;
                        long length = 4 + (u16(offset + 2) * elements + 1) / 2;
                        return length > Integer.MAX_VALUE ? 0 : (int) length;
                    default:
                        return 0;
                }
            }
            if (opcode == 0x18) return 5;
            if (opcode == 0xfa || opcode == 0xfb) return 4;
            if (opcode == 0x03
                    || opcode == 0x06
                    || opcode == 0x09
                    || opcode == 0x14
                    || opcode == 0x17
                    || opcode == 0x1b
                    || (opcode >= 0x24 && opcode <= 0x26)
                    || (opcode >= 0x2a && opcode <= 0x2c)
                    || (opcode >= 0x6e && opcode <= 0x72)
                    || (opcode >= 0x74 && opcode <= 0x78)
                    || opcode == 0xfc
                    || opcode == 0xfd) {
                return 3;
            }
            if (opcode == 0x02
                    || opcode == 0x05
                    || opcode == 0x08
                    || opcode == 0x13
                    || opcode == 0x15
                    || opcode == 0x16
                    || opcode == 0x19
                    || opcode == 0x1a
                    || opcode == 0x1c
                    || opcode == 0x1f
                    || opcode == 0x20
                    || opcode == 0x22
                    || opcode == 0x23
                    || opcode == 0x29
                    || (opcode >= 0x2d && opcode <= 0x3d)
                    || (opcode >= 0x44 && opcode <= 0x6d)
                    || (opcode >= 0x90 && opcode <= 0xaf)
                    || (opcode >= 0xd0 && opcode <= 0xe2)
                    || opcode >= 0xfe) {
                return 2;
            }
            if (opcode <= 0x28
                    || (opcode >= 0x7b && opcode <= 0x8f)
                    || (opcode >= 0xb0 && opcode <= 0xcf)) {
                return 1;
            }
            return 0;
        }
    }
}
