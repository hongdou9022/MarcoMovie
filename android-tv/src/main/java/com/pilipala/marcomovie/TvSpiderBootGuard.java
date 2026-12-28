// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Boot guard and automatic quarantine for crash-looping spider JAR/DEX artifacts.
 *
 * <p>Persists a synchronous breadcrumb right before loading or initializing a spider JAR by its
 * SHA-256 fingerprint. If the process crashes natively (e.g. SIGSEGV/OOM inside broken {@code
 * DexNative} or obfuscated DEX code) before completing init, the next app launch detects the stale
 * process token and counts it toward quarantine. After {@link #QUARANTINE_THRESHOLD} consecutive
 * failures, that exact SHA-256 artifact is quarantined for {@link #QUARANTINE_TTL_MS} (or until the
 * user updates the JAR / refreshes subscriptions).
 */
final class TvSpiderBootGuard {
    static final String PREF_NAME = "tv_spider_boot_guard";
    static final int QUARANTINE_THRESHOLD = 2;
    static final long QUARANTINE_TTL_MS = 10L * 60L * 1000L;

    private static final String KEY_PENDING_SHA = "pending_sha";
    private static final String KEY_PENDING_TOKEN = "pending_token";
    private static final String KEY_PENDING_AT = "pending_at";
    private static final String KEY_FAIL_PREFIX = "fail_";
    private static final String KEY_QUARANTINE_AT_PREFIX = "qat_";
    private static final String KEY_REASON_PREFIX = "reason_";

    interface Store {
        String getString(String key, String defValue);

        int getInt(String key, int defValue);

        long getLong(String key, long defValue);

        void putString(String key, String value);

        void putInt(String key, int value);

        void putLong(String key, long value);

        void remove(String key);

        void clear();

        void commit();
    }

    static final class InMemoryStore implements Store {
        private final Map<String, Object> data = new HashMap<>();

        @Override
        public String getString(String key, String defValue) {
            Object v = data.get(key);
            return v instanceof String ? (String) v : defValue;
        }

        @Override
        public int getInt(String key, int defValue) {
            Object v = data.get(key);
            return v instanceof Integer ? (Integer) v : defValue;
        }

        @Override
        public long getLong(String key, long defValue) {
            Object v = data.get(key);
            return v instanceof Long ? (Long) v : defValue;
        }

        @Override
        public void putString(String key, String value) {
            data.put(key, value);
        }

        @Override
        public void putInt(String key, int value) {
            data.put(key, value);
        }

        @Override
        public void putLong(String key, long value) {
            data.put(key, value);
        }

        @Override
        public void remove(String key) {
            data.remove(key);
        }

        @Override
        public void clear() {
            data.clear();
        }

        @Override
        public void commit() {}
    }

    private static final class SharedPrefsStore implements Store {
        private final SharedPreferences prefs;
        private SharedPreferences.Editor editor;

        SharedPrefsStore(SharedPreferences prefs) {
            this.prefs = prefs;
        }

        private SharedPreferences.Editor edit() {
            if (editor == null) editor = prefs.edit();
            return editor;
        }

        @Override
        public String getString(String key, String defValue) {
            return prefs.getString(key, defValue);
        }

        @Override
        public int getInt(String key, int defValue) {
            return prefs.getInt(key, defValue);
        }

        @Override
        public long getLong(String key, long defValue) {
            return prefs.getLong(key, defValue);
        }

        @Override
        public void putString(String key, String value) {
            edit().putString(key, value);
        }

        @Override
        public void putInt(String key, int value) {
            edit().putInt(key, value);
        }

        @Override
        public void putLong(String key, long value) {
            edit().putLong(key, value);
        }

        @Override
        public void remove(String key) {
            edit().remove(key);
        }

        @Override
        public void clear() {
            edit().clear();
        }

        @Override
        public void commit() {
            if (editor != null) {
                SharedPreferences.Editor current = editor;
                editor = null;
                current.commit();
            }
        }
    }

    private static final String CURRENT_PROCESS_TOKEN = UUID.randomUUID().toString();
    private static volatile TvSpiderBootGuard shared;

    private final Store store;
    private final String processToken;
    private final int quarantineThreshold;
    private final long quarantineTtlMs;
    private final Map<String, Integer> activeInProcess = new HashMap<>();
    private boolean promotedPreviousCrash;

    TvSpiderBootGuard(Store store, String processToken, int threshold, long ttlMs) {
        this.store = store;
        this.processToken =
                (processToken == null || processToken.isEmpty())
                        ? CURRENT_PROCESS_TOKEN
                        : processToken;
        this.quarantineThreshold = Math.max(1, threshold);
        this.quarantineTtlMs = Math.max(1000L, ttlMs);
    }

    static TvSpiderBootGuard forContext(Context context) {
        if (context == null) return null;
        TvSpiderBootGuard existing = shared;
        if (existing != null) return existing;
        synchronized (TvSpiderBootGuard.class) {
            if (shared == null) {
                Context appCtx = context.getApplicationContext();
                Context target = appCtx != null ? appCtx : context;
                SharedPreferences sp = target.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
                shared =
                        new TvSpiderBootGuard(
                                new SharedPrefsStore(sp),
                                CURRENT_PROCESS_TOKEN,
                                QUARANTINE_THRESHOLD,
                                QUARANTINE_TTL_MS);
            }
            return shared;
        }
    }

    static void clearAllForContext(Context context) {
        try {
            TvSpiderBootGuard guard = forContext(context);
            if (guard != null) guard.clearAll();
        } catch (Throwable ignored) {
        }
    }

    /**
     * Returns {@code true} only for artifact-wide fatal load errors (corrupt DEX/ZIP, native
     * linkage/verify crash, OOM) — never site-specific network, JSON, or missing-class errors in
     * a shared multi-site subscription JAR.
     */
    static boolean isArtifactFatalError(Throwable cause) {
        if (cause == null) return false;
        int depth = 0;
        for (Throwable cur = cause; cur != null && depth < 12; cur = cur.getCause(), depth++) {
            if (cur instanceof LinkageError
                    || cur instanceof OutOfMemoryError
                    || cur instanceof SecurityException
                    || cur instanceof java.util.zip.ZipException
                    || cur instanceof java.io.EOFException) {
                return true;
            }
            String cls = cur.getClass().getName();
            if (cls.contains("Dex") && cls.contains("Exception")) {
                return true;
            }
            if (cur.getCause() == cur) break;
        }
        return false;
    }

    private static String normalizeSha(String jarSha) {
        if (jarSha == null) return "";
        String s = jarSha.trim().toLowerCase(Locale.ROOT);
        if (s.length() > 64) s = s.substring(0, 64);
        return s;
    }

    synchronized void promoteUncleanBootIfAny(long nowMs) {
        if (promotedPreviousCrash || store == null) return;
        promotedPreviousCrash = true;
        String rawPending = store.getString(KEY_PENDING_SHA, "");
        String pendingToken = store.getString(KEY_PENDING_TOKEN, "");
        if (rawPending != null
                && !rawPending.trim().isEmpty()
                && !processToken.equals(pendingToken)) {
            long pendingAt = store.getLong(KEY_PENDING_AT, nowMs);
            store.remove(KEY_PENDING_SHA);
            store.remove(KEY_PENDING_TOKEN);
            store.remove(KEY_PENDING_AT);
            // Only attribute an unclean crash when exactly one JAR was loading so concurrent
            // multi-JAR search never mis-blames an innocent JAR.
            String[] parts = rawPending.split(",");
            String soleSha = "";
            int validCount = 0;
            for (String p : parts) {
                String n = normalizeSha(p);
                if (!n.isEmpty()) {
                    soleSha = n;
                    validCount++;
                }
            }
            if (validCount == 1 && !soleSha.isEmpty()) {
                int fails = store.getInt(KEY_FAIL_PREFIX + soleSha, 0) + 1;
                store.putInt(KEY_FAIL_PREFIX + soleSha, fails);
                store.putString(KEY_REASON_PREFIX + soleSha, "上次加载该爬虫插件时进程异常退出");
                if (fails >= quarantineThreshold) {
                    store.putLong(
                            KEY_QUARANTINE_AT_PREFIX + soleSha,
                            pendingAt > 0L && pendingAt <= nowMs ? pendingAt : nowMs);
                }
            }
            store.commit();
        }
    }

    synchronized boolean isQuarantined(String jarSha, long nowMs) {
        if (store == null) return false;
        promoteUncleanBootIfAny(nowMs);
        String sha = normalizeSha(jarSha);
        if (sha.isEmpty()) return false;
        int fails = store.getInt(KEY_FAIL_PREFIX + sha, 0);
        if (fails < quarantineThreshold) return false;
        long qat = store.getLong(KEY_QUARANTINE_AT_PREFIX + sha, 0L);
        if (qat <= 0L) return false;
        long elapsed = nowMs - qat;
        if (elapsed < 0L || elapsed >= quarantineTtlMs) {
            clearJarLocked(sha);
            return false;
        }
        return true;
    }

    synchronized int failureCount(String jarSha) {
        if (store == null) return 0;
        String sha = normalizeSha(jarSha);
        if (sha.isEmpty()) return 0;
        return store.getInt(KEY_FAIL_PREFIX + sha, 0);
    }

    synchronized String quarantineReason(String jarSha) {
        if (store == null) return "";
        String sha = normalizeSha(jarSha);
        if (sha.isEmpty()) return "";
        return store.getString(KEY_REASON_PREFIX + sha, "");
    }

    synchronized void beginJarInit(String jarSha, long nowMs) {
        if (store == null) return;
        promoteUncleanBootIfAny(nowMs);
        String sha = normalizeSha(jarSha);
        if (sha.isEmpty()) return;
        Integer cur = activeInProcess.get(sha);
        activeInProcess.put(sha, cur == null ? 1 : cur + 1);
        persistActivePendingLocked(nowMs);
        store.commit();
    }

    synchronized void markJarHealthy(String jarSha) {
        if (store == null) return;
        String sha = normalizeSha(jarSha);
        if (sha.isEmpty()) return;
        decrementActiveLocked(sha);
        clearPendingIfMatchingLocked(sha);
        store.remove(KEY_FAIL_PREFIX + sha);
        store.remove(KEY_QUARANTINE_AT_PREFIX + sha);
        store.remove(KEY_REASON_PREFIX + sha);
        store.commit();
    }

    /** Clears an in-flight init breadcrumb without recording a crash when a load is cancelled. */
    synchronized void cancelJarInit(String jarSha) {
        if (store == null) return;
        String sha = normalizeSha(jarSha);
        if (sha.isEmpty()) return;
        decrementActiveLocked(sha);
        clearPendingIfMatchingLocked(sha);
        store.commit();
    }

    synchronized void recordJarFailure(String jarSha, String reason, long nowMs) {
        if (store == null) return;
        String sha = normalizeSha(jarSha);
        if (sha.isEmpty()) return;
        decrementActiveLocked(sha);
        clearPendingIfMatchingLocked(sha);
        int fails = store.getInt(KEY_FAIL_PREFIX + sha, 0) + 1;
        store.putInt(KEY_FAIL_PREFIX + sha, fails);
        String cleanReason =
                reason == null || reason.trim().isEmpty() ? "爬虫插件初始化连续失败" : reason.trim();
        if (cleanReason.length() > 160) cleanReason = cleanReason.substring(0, 160);
        store.putString(KEY_REASON_PREFIX + sha, cleanReason);
        if (fails >= quarantineThreshold) {
            store.putLong(KEY_QUARANTINE_AT_PREFIX + sha, nowMs);
        }
        store.commit();
    }

    synchronized void clearJar(String jarSha) {
        if (store == null) return;
        String sha = normalizeSha(jarSha);
        if (sha.isEmpty()) return;
        clearJarLocked(sha);
    }

    synchronized void clearAll() {
        if (store == null) return;
        activeInProcess.clear();
        store.clear();
        store.commit();
    }

    private void clearJarLocked(String sha) {
        activeInProcess.remove(sha);
        clearPendingIfMatchingLocked(sha);
        store.remove(KEY_FAIL_PREFIX + sha);
        store.remove(KEY_QUARANTINE_AT_PREFIX + sha);
        store.remove(KEY_REASON_PREFIX + sha);
        store.commit();
    }

    private void decrementActiveLocked(String sha) {
        Integer cur = activeInProcess.get(sha);
        if (cur == null || cur <= 1) activeInProcess.remove(sha);
        else activeInProcess.put(sha, cur - 1);
    }

    private void persistActivePendingLocked(long nowMs) {
        if (activeInProcess.isEmpty()) {
            store.remove(KEY_PENDING_SHA);
            store.remove(KEY_PENDING_TOKEN);
            store.remove(KEY_PENDING_AT);
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (String s : activeInProcess.keySet()) {
            if (sb.length() > 0) sb.append(',');
            sb.append(s);
        }
        store.putString(KEY_PENDING_SHA, sb.toString());
        store.putString(KEY_PENDING_TOKEN, processToken);
        if (nowMs > 0L) {
            store.putLong(KEY_PENDING_AT, nowMs);
        }
    }

    private void clearPendingIfMatchingLocked(String sha) {
        if (activeInProcess.containsKey(sha)) return;
        persistActivePendingLocked(0L);
    }
}
