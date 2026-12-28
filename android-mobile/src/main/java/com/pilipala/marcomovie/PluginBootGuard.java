package com.pilipala.marcomovie;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.UUID;
import org.json.JSONObject;

/**
 * Crash circuit-breaker for external spider JAR / DEX + native {@code .so} loading.
 *
 * <p>Catches both synchronous native crashes inside {@code DexClassLoader} / {@code Init.init()}
 * and asynchronous native background-thread crashes within {@link #CRASH_WINDOW_MS} ({@code 8s}) of
 * loading a plugin JAR. Normal Java exceptions and clean foreground/background exits disarm the
 * probe so only genuine abrupt process deaths increment strikes. After {@link #MAX_CRASH_STRIKES}
 * ({@code 3}) strikes, the toxic JAR is quarantined until cleared by user retry or config update.
 */
final class PluginBootGuard {
    static final long CRASH_WINDOW_MS = 8_000L;
    static final int MAX_CRASH_STRIKES = 3;
    static final long STABLE_RESET_MS = 10L * 60L * 1000L;
    private static final String GUARD_FILE_NAME = "plugin-boot-guard.json";
    private static final Object LOCK = new Object();
    private static final String LIVE_PROCESS_TOKEN = UUID.randomUUID().toString();

    enum Decision {
        ALLOW,
        QUARANTINED
    }

    static final class CheckResult {
        final Decision decision;
        final int strikes;
        final String sha;

        CheckResult(Decision decision, int strikes, String sha) {
            this.decision = decision;
            this.strikes = strikes;
            this.sha = sha == null ? "" : sha;
        }

        boolean isQuarantined() {
            return decision == Decision.QUARANTINED;
        }
    }

    private PluginBootGuard() {}

    static String currentProcessToken() {
        return LIVE_PROCESS_TOKEN;
    }

    static CheckResult beginLoad(File guardDir, String sha, String label, long nowMs) {
        return beginLoad(guardDir, sha, label, nowMs, LIVE_PROCESS_TOKEN);
    }

    static CheckResult beginLoad(
            File guardDir, String sha, String label, long nowMs, String processToken) {
        if (guardDir == null || sha == null || sha.trim().isEmpty()) {
            return new CheckResult(Decision.ALLOW, 0, sha);
        }
        final String key = sha.trim();
        final String proc =
                (processToken == null || processToken.isEmpty())
                        ? LIVE_PROCESS_TOKEN
                        : processToken;
        synchronized (LOCK) {
            JSONObject root = readRootLocked(guardDir);
            JSONObject entries = root.optJSONObject("entries");
            if (entries == null) {
                entries = new JSONObject();
                putQuietly(root, "entries", entries);
            }
            JSONObject rec = entries.optJSONObject(key);
            if (rec == null) {
                rec = new JSONObject();
                putQuietly(entries, key, rec);
            }

            int strikes = Math.max(0, rec.optInt("strikes", 0));
            boolean pendingProbe = rec.optBoolean("pendingProbe", false);
            String lastProc = rec.optString("processToken", "");
            long stableSinceMs = rec.optLong("stableSinceMs", 0L);

            // Reconcile unconfirmed probe left behind by a dead previous process.
            if (pendingProbe && !proc.equals(lastProc)) {
                strikes++;
                pendingProbe = false;
                stableSinceMs = 0L;
                putQuietly(rec, "strikes", strikes);
                putQuietly(rec, "pendingProbe", false);
                putQuietly(rec, "stableSinceMs", 0L);
                putQuietly(rec, "lastCrashDetectedAtMs", nowMs);
            } else if (!pendingProbe
                    && strikes > 0
                    && strikes < MAX_CRASH_STRIKES
                    && stableSinceMs > 0L
                    && nowMs - stableSinceMs >= STABLE_RESET_MS) {
                // Survived stably for >= 10 minutes without incident -> decay strikes to 0.
                strikes = 0;
                putQuietly(rec, "strikes", 0);
            }

            if (strikes >= MAX_CRASH_STRIKES) {
                writeRootLocked(guardDir, root);
                return new CheckResult(Decision.QUARANTINED, strikes, key);
            }

            putQuietly(rec, "pendingProbe", true);
            putQuietly(rec, "inFlightInit", true);
            putQuietly(rec, "armedAtMs", nowMs);
            putQuietly(rec, "processToken", proc);
            if (label != null && !label.isEmpty()) {
                putQuietly(rec, "label", label.length() > 160 ? label.substring(0, 160) : label);
            }
            writeRootLocked(guardDir, root);
            return new CheckResult(Decision.ALLOW, strikes, key);
        }
    }

    /** Marks synchronous {@code DexClassLoader} + {@code Init.init()} completion; keeps 8s window armed. */
    static void markInitReturned(File guardDir, String sha, long nowMs) {
        if (guardDir == null || sha == null || sha.trim().isEmpty()) return;
        synchronized (LOCK) {
            JSONObject root = readRootLocked(guardDir);
            JSONObject entries = root.optJSONObject("entries");
            if (entries == null) return;
            JSONObject rec = entries.optJSONObject(sha.trim());
            if (rec == null) return;
            putQuietly(rec, "inFlightInit", false);
            putQuietly(rec, "initReturnedAtMs", nowMs);
            if (nowMs - rec.optLong("armedAtMs", nowMs) >= CRASH_WINDOW_MS) {
                disarmEntryAsStable(rec, nowMs);
            }
            writeRootLocked(guardDir, root);
        }
    }

    /** Confirms the plugin survived past {@link #CRASH_WINDOW_MS} and applies 10-minute strike reset. */
    static void confirmStableWindow(File guardDir, String sha, long nowMs) {
        if (guardDir == null || sha == null || sha.trim().isEmpty()) return;
        synchronized (LOCK) {
            JSONObject root = readRootLocked(guardDir);
            JSONObject entries = root.optJSONObject("entries");
            if (entries == null) return;
            JSONObject rec = entries.optJSONObject(sha.trim());
            if (rec == null) return;
            disarmEntryAsStable(rec, nowMs);
            long stableSinceMs = rec.optLong("stableSinceMs", 0L);
            int strikes = rec.optInt("strikes", 0);
            if (strikes > 0
                    && strikes < MAX_CRASH_STRIKES
                    && stableSinceMs > 0L
                    && nowMs - stableSinceMs >= STABLE_RESET_MS) {
                putQuietly(rec, "strikes", 0);
            }
            writeRootLocked(guardDir, root);
        }
    }

    /** Caught Java exceptions are handled cleanly without crashing the VM; do not count as native crash. */
    static void abortCleanJavaFailure(File guardDir, String sha) {
        if (guardDir == null || sha == null || sha.trim().isEmpty()) return;
        synchronized (LOCK) {
            JSONObject root = readRootLocked(guardDir);
            JSONObject entries = root.optJSONObject("entries");
            if (entries == null) return;
            JSONObject rec = entries.optJSONObject(sha.trim());
            if (rec == null) return;
            putQuietly(rec, "pendingProbe", false);
            putQuietly(rec, "inFlightInit", false);
            writeRootLocked(guardDir, root);
        }
    }

    /** Disarms any pending 8s probes for the current process when the user backgrounds/exits normally. */
    static void disarmPendingOnCleanStop(File guardDir) {
        disarmPendingOnCleanStop(guardDir, LIVE_PROCESS_TOKEN, System.currentTimeMillis());
    }

    static void disarmPendingOnCleanStop(File guardDir, String processToken, long nowMs) {
        if (guardDir == null) return;
        final String proc =
                (processToken == null || processToken.isEmpty())
                        ? LIVE_PROCESS_TOKEN
                        : processToken;
        synchronized (LOCK) {
            JSONObject root = readRootLocked(guardDir);
            JSONObject entries = root.optJSONObject("entries");
            if (entries == null) return;
            boolean dirty = false;
            Iterator<String> keys = entries.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                JSONObject rec = entries.optJSONObject(k);
                if (rec != null
                        && rec.optBoolean("pendingProbe", false)
                        && proc.equals(rec.optString("processToken", ""))) {
                    disarmEntryAsStable(rec, nowMs);
                    dirty = true;
                }
            }
            if (dirty) {
                writeRootLocked(guardDir, root);
            }
        }
    }

    static boolean isQuarantined(File guardDir, String sha) {
        if (guardDir == null || sha == null || sha.trim().isEmpty()) return false;
        synchronized (LOCK) {
            JSONObject root = readRootLocked(guardDir);
            JSONObject entries = root.optJSONObject("entries");
            if (entries == null) return false;
            JSONObject rec = entries.optJSONObject(sha.trim());
            return rec != null && rec.optInt("strikes", 0) >= MAX_CRASH_STRIKES;
        }
    }

    static int getStrikes(File guardDir, String sha) {
        if (guardDir == null || sha == null || sha.trim().isEmpty()) return 0;
        synchronized (LOCK) {
            JSONObject root = readRootLocked(guardDir);
            JSONObject entries = root.optJSONObject("entries");
            if (entries == null) return 0;
            JSONObject rec = entries.optJSONObject(sha.trim());
            return rec == null ? 0 : Math.max(0, rec.optInt("strikes", 0));
        }
    }

    static void clearQuarantine(File guardDir, String sha) {
        if (guardDir == null || sha == null || sha.trim().isEmpty()) return;
        synchronized (LOCK) {
            JSONObject root = readRootLocked(guardDir);
            JSONObject entries = root.optJSONObject("entries");
            if (entries == null) return;
            entries.remove(sha.trim());
            writeRootLocked(guardDir, root);
        }
    }

    static void clearAll(File guardDir) {
        if (guardDir == null) return;
        synchronized (LOCK) {
            File f = new File(guardDir, GUARD_FILE_NAME);
            if (f.exists()) {
                f.delete();
            }
        }
    }

    private static void disarmEntryAsStable(JSONObject rec, long nowMs) {
        putQuietly(rec, "pendingProbe", false);
        putQuietly(rec, "inFlightInit", false);
        if (rec.optLong("stableSinceMs", 0L) <= 0L) {
            putQuietly(rec, "stableSinceMs", nowMs);
        }
    }

    private static void putQuietly(JSONObject obj, String key, Object val) {
        if (obj == null || key == null) return;
        try {
            obj.put(key, val);
        } catch (Exception ignored) {
        }
    }

    private static JSONObject readRootLocked(File guardDir) {
        File file = new File(guardDir, GUARD_FILE_NAME);
        if (!file.isFile()) return new JSONObject();
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] data = new byte[(int) Math.min(file.length(), 256 * 1024L)];
            int off = 0;
            while (off < data.length) {
                int n = in.read(data, off, data.length - off);
                if (n < 0) break;
                off += n;
            }
            String text = new String(data, 0, off, StandardCharsets.UTF_8).trim();
            if (!text.isEmpty()) {
                return new JSONObject(text);
            }
        } catch (Throwable ignored) {
        }
        return new JSONObject();
    }

    private static void writeRootLocked(File guardDir, JSONObject root) {
        if (guardDir == null || root == null) return;
        if (!guardDir.exists() && !guardDir.mkdirs()) return;
        File target = new File(guardDir, GUARD_FILE_NAME);
        File tmp = new File(guardDir, GUARD_FILE_NAME + ".tmp");
        try {
            byte[] bytes = root.toString().getBytes(StandardCharsets.UTF_8);
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(bytes);
                out.getFD().sync();
            }
            if (target.exists() && !target.delete()) {
                // Fall back to direct overwrite on filesystems where rename over existing fails.
                try (FileOutputStream out = new FileOutputStream(target)) {
                    out.write(bytes);
                    out.getFD().sync();
                }
                tmp.delete();
                return;
            }
            if (!tmp.renameTo(target)) {
                try (FileOutputStream out = new FileOutputStream(target)) {
                    out.write(bytes);
                    out.getFD().sync();
                }
                tmp.delete();
            }
        } catch (IOException ignored) {
            if (tmp.exists()) tmp.delete();
        }
    }
}
