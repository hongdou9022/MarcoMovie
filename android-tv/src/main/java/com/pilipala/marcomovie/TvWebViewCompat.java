// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Process;
import android.view.View;
import android.webkit.WebView;
import java.lang.ref.WeakReference;
import java.util.Locale;

/**
 * Android 6 (API 23) and legacy System WebView compatibility & crash-guard layer for Android TV.
 *
 * <p>Provides:
 *
 * <ul>
 *   <li>Accurate Chromium major-version probing across API 23-25 (where {@code
 *       WebView.getCurrentWebViewPackage()} is unavailable) and API 26+.
 *   <li>Persistent PID-anchored native crash guard stored in a dedicated preference file ({@code
 *       tv_webview_guard_v1}, keeping {@link Prefs#KEYS} strictly untouched at 46 keys).
 *   <li>Automatic disabling of WebView JS fallback when Chromium is below {@link
 *       #MIN_SAFE_JS_FALLBACK_CHROMIUM_MAJOR} on API &lt; 26 or when a previous WebView
 *       initialization crashed natively.
 *   <li>Safe Activity context resolution and {@code LAYER_TYPE_SOFTWARE} enforcement on API &lt; 26
 *       to avoid legacy Mali/Amlogic/Rockchip EGL texture crashes in hidden WebViews.
 * </ul>
 */
final class TvWebViewCompat {
    static final String GUARD_PREFS_NAME = "tv_webview_guard_v1";
    static final int MIN_SAFE_JS_FALLBACK_CHROMIUM_MAJOR = 70;

    private static final String KEY_TRIPPED = "tripped";
    private static final String KEY_REASON = "reason";
    private static final String KEY_INFLIGHT_PID = "inflight_pid";
    private static final String KEY_INFLIGHT_STAGE = "inflight_stage";

    private static final String[] API23_WEBVIEW_PACKAGES = {
        "com.google.android.webview", "com.android.webview"
    };
    private static final String[] API24_25_WEBVIEW_PACKAGES = {
        "com.google.android.webview",
        "com.android.webview",
        "com.android.chrome",
        "com.chrome.beta",
        "com.android.webview.debug"
    };

    private static final Object GUARD_LOCK = new Object();
    private static int inflightGuardDepth = 0;
    private static volatile WeakReference<Activity> activeActivityRef = new WeakReference<>(null);
    private static volatile ProbeResult cachedProbe;

    /**
     * Refcounted, idempotent native crash-guard lease. Ensures overlapping WebView initializations
     * never prematurely clear {@code KEY_INFLIGHT_PID} and duplicate releases never underflow.
     */
    static final class GuardToken implements java.io.Closeable {
        private final Context appCtx;
        private final java.util.concurrent.atomic.AtomicBoolean released =
                new java.util.concurrent.atomic.AtomicBoolean(false);

        GuardToken(Context ctx) {
            this.appCtx =
                    ctx == null
                            ? null
                            : (ctx.getApplicationContext() != null
                                    ? ctx.getApplicationContext()
                                    : ctx);
        }

        @Override
        public void close() {
            if (!released.compareAndSet(false, true)) return;
            releaseRefcountedGuard(appCtx);
        }
    }

    private static final class Api26WebViewHelper {
        static PackageInfo currentWebViewPackage() {
            return WebView.getCurrentWebViewPackage();
        }
    }

    private TvWebViewCompat() {}

    static final class ProbeResult {
        final int sdkInt;
        final String packageName;
        final String versionName;
        final int chromiumMajor;
        final boolean crashGuardTripped;
        final String crashGuardReason;
        final boolean safeForJsFallback;
        final boolean safeForSniff;

        ProbeResult(
                int sdkInt,
                String packageName,
                String versionName,
                int chromiumMajor,
                boolean crashGuardTripped,
                String crashGuardReason,
                boolean safeForJsFallback,
                boolean safeForSniff) {
            this.sdkInt = sdkInt;
            this.packageName = packageName == null ? "" : packageName;
            this.versionName = versionName == null ? "" : versionName;
            this.chromiumMajor = chromiumMajor;
            this.crashGuardTripped = crashGuardTripped;
            this.crashGuardReason = crashGuardReason == null ? "" : crashGuardReason;
            this.safeForJsFallback = safeForJsFallback;
            this.safeForSniff = safeForSniff;
        }

        boolean isLegacyLowChromium() {
            return sdkInt > 0
                    && sdkInt < 26
                    && ((chromiumMajor > 0 && chromiumMajor < MIN_SAFE_JS_FALLBACK_CHROMIUM_MAJOR)
                            || (sdkInt <= 23 && chromiumMajor <= 0));
        }

        String displayPackageAndVersion() {
            String base = packageName.isEmpty() ? "Android System WebView" : packageName;
            if (!versionName.isEmpty()) {
                return base + " (" + versionName + ")";
            }
            if (chromiumMajor > 0) {
                return base + " (Chromium " + chromiumMajor + ")";
            }
            return base + " (版本未知)";
        }

        String statusSummary() {
            if (crashGuardTripped) {
                return "闪退保护中" + (crashGuardReason.isEmpty() ? "" : " · " + crashGuardReason);
            }
            if (isLegacyLowChromium()) {
                String ver =
                        chromiumMajor > 0
                                ? ("Chromium "
                                        + chromiumMajor
                                        + " < "
                                        + MIN_SAFE_JS_FALLBACK_CHROMIUM_MAJOR)
                                : "内核版本未知";
                return "旧版系统自动保护（" + ver + "，已自动关闭 JS 兜底以防闪退）";
            }
            return "兼容可用";
        }
    }

    static void noteActiveActivity(Activity activity) {
        if (activity != null) {
            activeActivityRef = new WeakReference<>(activity);
        }
    }

    static void clearActiveActivity(Activity activity) {
        if (activity == null) return;
        WeakReference<Activity> ref = activeActivityRef;
        if (ref != null && ref.get() == activity) {
            activeActivityRef = new WeakReference<>(null);
        }
    }

    static Context resolveSafeWebViewContext(Context fallback) {
        if (Build.VERSION.SDK_INT < 26) {
            WeakReference<Activity> ref = activeActivityRef;
            Activity act = ref == null ? null : ref.get();
            if (act != null && !act.isFinishing()) {
                boolean destroyed = Build.VERSION.SDK_INT >= 17 && act.isDestroyed();
                if (!destroyed) return act;
            }
        }
        return fallback;
    }

    static boolean shouldUseSoftwareLayer(int sdkInt) {
        return sdkInt > 0 && sdkInt < 26;
    }

    static void applyLegacySafety(WebView webView) {
        if (webView == null) return;
        if (shouldUseSoftwareLayer(Build.VERSION.SDK_INT)) {
            try {
                webView.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
            } catch (Throwable ignored) {
            }
        }
    }

    static int parseChromiumMajorVersion(String versionName) {
        if (versionName == null) return -1;
        String trimmed = versionName.trim();
        if (trimmed.isEmpty()) return -1;
        int start = 0;
        while (start < trimmed.length() && !Character.isDigit(trimmed.charAt(start))) {
            start++;
        }
        if (start >= trimmed.length()) return -1;
        int end = start;
        while (end < trimmed.length() && Character.isDigit(trimmed.charAt(end))) {
            end++;
        }
        try {
            int major = Integer.parseInt(trimmed.substring(start, end));
            return major > 0 && major < 1000 ? major : -1;
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    static ProbeResult evaluateProbe(
            int sdkInt,
            String packageName,
            String versionName,
            boolean crashGuardTripped,
            String crashGuardReason) {
        int major = parseChromiumMajorVersion(versionName);
        boolean legacyTooOld =
                sdkInt > 0
                        && sdkInt < 26
                        && ((major > 0 && major < MIN_SAFE_JS_FALLBACK_CHROMIUM_MAJOR)
                                || (sdkInt <= 23 && major <= 0));
        boolean safeForJsFallback = !crashGuardTripped && !legacyTooOld;
        boolean safeForSniff = !crashGuardTripped;
        return new ProbeResult(
                sdkInt,
                packageName,
                versionName,
                major,
                crashGuardTripped,
                crashGuardReason,
                safeForJsFallback,
                safeForSniff);
    }

    static ProbeResult probe(Context ctx) {
        boolean tripped = isDisabledByCrashGuard(ctx);
        String reason = tripped ? crashGuardReason(ctx) : "";
        ProbeResult cached = cachedProbe;
        if (cached != null
                && cached.crashGuardTripped == tripped
                && cached.crashGuardReason.equals(reason)) {
            return cached;
        }
        String pkgName = "";
        String verName = "";
        int sdk = Build.VERSION.SDK_INT;
        if (sdk >= 26) {
            try {
                PackageInfo info = Api26WebViewHelper.currentWebViewPackage();
                if (info != null) {
                    pkgName = info.packageName == null ? "" : info.packageName;
                    verName = info.versionName == null ? "" : info.versionName;
                }
            } catch (Throwable ignored) {
            }
        }
        if ((pkgName.isEmpty() || verName.isEmpty()) && ctx != null) {
            PackageManager pm = ctx.getPackageManager();
            if (pm != null) {
                String[] candidates =
                        sdk <= 23 ? API23_WEBVIEW_PACKAGES : API24_25_WEBVIEW_PACKAGES;
                int bestMajor = -1;
                for (String candidate : candidates) {
                    try {
                        PackageInfo pi = pm.getPackageInfo(candidate, 0);
                        if (pi == null) continue;
                        if (pi.applicationInfo != null && !pi.applicationInfo.enabled) continue;
                        String vn = pi.versionName == null ? "" : pi.versionName;
                        int m = parseChromiumMajorVersion(vn);
                        if (pkgName.isEmpty() || m > bestMajor) {
                            pkgName = pi.packageName == null ? candidate : pi.packageName;
                            verName = vn;
                            bestMajor = m;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        ProbeResult res = evaluateProbe(sdk, pkgName, verName, tripped, reason);
        if (ctx != null) {
            cachedProbe = res;
        }
        return res;
    }

    static boolean isEffectiveJsFallbackAllowed(Context ctx, SharedPreferences prefs) {
        if (prefs == null || !prefs.getBoolean(Prefs.WEBVIEW_JS_FALLBACK, true)) return false;
        return probe(ctx).safeForJsFallback;
    }

    static boolean isDisabledByCrashGuard(Context ctx) {
        if (ctx == null) return false;
        synchronized (GUARD_LOCK) {
            try {
                SharedPreferences sp = ctx.getSharedPreferences(GUARD_PREFS_NAME, 0);
                if (sp.getBoolean(KEY_TRIPPED, false)) return true;
                int inflightPid = sp.getInt(KEY_INFLIGHT_PID, 0);
                int myPid = Process.myPid();
                if (inflightPid != 0 && inflightPid != myPid) {
                    String stage = sp.getString(KEY_INFLIGHT_STAGE, "init");
                    String reason = "上次 WebView 原生异常退出(" + stage + ")";
                    sp.edit()
                            .putBoolean(KEY_TRIPPED, true)
                            .putString(KEY_REASON, reason)
                            .remove(KEY_INFLIGHT_PID)
                            .remove(KEY_INFLIGHT_STAGE)
                            .commit();
                    cachedProbe = null;
                    AppLog.w("TvWebViewCompat", "Crash guard tripped: " + reason, null);
                    return true;
                }
                return false;
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    static String crashGuardReason(Context ctx) {
        if (ctx == null) return "";
        try {
            return ctx.getSharedPreferences(GUARD_PREFS_NAME, 0).getString(KEY_REASON, "");
        } catch (Throwable ignored) {
            return "";
        }
    }

    static GuardToken acquireNativeGuard(Context ctx, String stage) {
        beginNativeGuard(ctx, stage);
        return new GuardToken(ctx);
    }

    static void beginNativeGuard(Context ctx, String stage) {
        if (ctx == null) return;
        Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        synchronized (GUARD_LOCK) {
            inflightGuardDepth++;
            try {
                appCtx.getSharedPreferences(GUARD_PREFS_NAME, 0)
                        .edit()
                        .putInt(KEY_INFLIGHT_PID, Process.myPid())
                        .putString(KEY_INFLIGHT_STAGE, stage == null ? "init" : stage)
                        .commit();
            } catch (Throwable ignored) {
            }
        }
    }

    static void endNativeGuard(Context ctx) {
        releaseRefcountedGuard(ctx);
    }

    private static void releaseRefcountedGuard(Context ctx) {
        if (ctx == null) return;
        Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        synchronized (GUARD_LOCK) {
            if (inflightGuardDepth > 0) inflightGuardDepth--;
            if (inflightGuardDepth > 0) return;
            try {
                SharedPreferences sp = appCtx.getSharedPreferences(GUARD_PREFS_NAME, 0);
                if (sp.getInt(KEY_INFLIGHT_PID, 0) == Process.myPid()) {
                    sp.edit().remove(KEY_INFLIGHT_PID).remove(KEY_INFLIGHT_STAGE).commit();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    static int currentInflightGuardDepthForTests() {
        synchronized (GUARD_LOCK) {
            return inflightGuardDepth;
        }
    }

    static void recordWebViewCrash(Context ctx, String reason) {
        if (ctx == null) return;
        Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        synchronized (GUARD_LOCK) {
            inflightGuardDepth = 0;
            try {
                String cleaned =
                        reason == null || reason.trim().isEmpty()
                                ? "系统 WebView 初始化异常"
                                : reason.trim();
                if (cleaned.length() > 80) cleaned = cleaned.substring(0, 80);
                appCtx.getSharedPreferences(GUARD_PREFS_NAME, 0)
                        .edit()
                        .putBoolean(KEY_TRIPPED, true)
                        .putString(KEY_REASON, cleaned)
                        .remove(KEY_INFLIGHT_PID)
                        .remove(KEY_INFLIGHT_STAGE)
                        .commit();
                cachedProbe = null;
            } catch (Throwable ignored) {
            }
        }
    }

    static void resetCrashGuard(Context ctx) {
        if (ctx == null) return;
        Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        synchronized (GUARD_LOCK) {
            inflightGuardDepth = 0;
            try {
                appCtx.getSharedPreferences(GUARD_PREFS_NAME, 0)
                        .edit()
                        .remove(KEY_TRIPPED)
                        .remove(KEY_REASON)
                        .remove(KEY_INFLIGHT_PID)
                        .remove(KEY_INFLIGHT_STAGE)
                        .commit();
                cachedProbe = null;
            } catch (Throwable ignored) {
            }
        }
    }

    static boolean isFatalWebViewThrowable(Throwable t) {
        if (t == null) return false;
        if (t instanceof UnsatisfiedLinkError || t instanceof NoClassDefFoundError) return true;
        String cls = t.getClass().getName().toLowerCase(Locale.ROOT);
        String msg = t.getMessage() == null ? "" : t.getMessage().toLowerCase(Locale.ROOT);
        return cls.contains("missingwebviewpackage")
                || msg.contains("webview")
                || msg.contains("chromium")
                || msg.contains("failed to load webview");
    }
}
