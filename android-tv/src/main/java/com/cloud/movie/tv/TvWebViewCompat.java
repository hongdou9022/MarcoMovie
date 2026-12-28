// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;

/** TV WebView compatibility. No preference writes or provider queries on the UI thread. */
final class TvWebViewCompat {
    static final int MIN_SAFE_JS_FALLBACK_CHROMIUM_MAJOR = 70;
    private static final String[] SYSTEM_PACKAGES = {
        "com.google.android.webview", "com.android.webview"
    };
    private static final String[] NOUGAT_PACKAGES = {
        "com.google.android.webview",
        "com.android.webview",
        "com.android.chrome",
        "com.chrome.beta",
        "com.android.webview.debug"
    };

    // Written on the UI thread. An ambiguous process exit is not a persistent WebView crash.
    private static volatile boolean providerFailed;

    private TvWebViewCompat() {}

    static boolean legacy(int sdk) {
        return sdk >= 23 && sdk <= 25;
    }

    static int parseChromiumMajorVersion(String version) {
        if (version == null) return -1;
        String trimmed = version.trim();
        int dot = trimmed.indexOf('.');
        String part = dot < 0 ? trimmed : trimmed.substring(0, dot);
        if (part.isEmpty() || part.length() > 3) return -1;
        int major = 0;
        for (int i = 0; i < part.length(); i++) {
            char c = part.charAt(i);
            if (c < '0' || c > '9') return -1;
            major = major * 10 + c - '0';
        }
        return major == 0 ? -1 : major;
    }

    /** Called only on the source worker, before downloading or evaluating fallback code. */
    static boolean supportsJsFallback(Context app) {
        int sdk = Build.VERSION.SDK_INT;
        if (!legacy(sdk)) return true;
        if (providerFailed) return false;
        // A newer Chrome alongside an old System WebView must not make the old
        // provider look safe. Before API 26 we cannot reliably identify the active one.
        boolean found = false;
        try {
            PackageManager pm = app.getPackageManager();
            for (String name : sdk == 23 ? SYSTEM_PACKAGES : NOUGAT_PACKAGES) {
                try {
                    PackageInfo info = pm.getPackageInfo(name, 0);
                    if (info.applicationInfo != null && !info.applicationInfo.enabled) continue;
                    if (parseChromiumMajorVersion(info.versionName)
                            < MIN_SAFE_JS_FALLBACK_CHROMIUM_MAJOR) return false;
                    found = true;
                } catch (PackageManager.NameNotFoundException absent) {
                    // Only installed, enabled providers count.
                }
            }
        } catch (RuntimeException unavailable) {
            return false;
        }
        return found;
    }

    /** Main-thread factory shared by sniffing, scripted sources and CatPaw settings. */
    static WebView create(Context context) {
        if (!legacy(Build.VERSION.SDK_INT)) return new WebView(context);
        if (providerFailed) throw new IllegalStateException("系统 WebView 初始化失败，请重启应用后重试");
        if (!(context instanceof Activity)) {
            MainActivity owner = MainActivity.activeActivity;
            if (owner != null
                    && owner.getApplication() == context
                    && !owner.isFinishing()
                    && !owner.isDestroyed()) {
                context = owner;
            }
        }
        WebView web = null;
        try {
            web = new WebView(context);
            web.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
            return web;
        } catch (RuntimeException | LinkageError failure) {
            providerFailed = true;
            destroy(web);
            throw failure;
        }
    }

    static void destroy(WebView web) {
        if (web == null) return;
        // A dead renderer must only be detached and destroyed, never navigated again.
        try {
            if (web.getParent() instanceof ViewGroup) ((ViewGroup) web.getParent()).removeView(web);
        } catch (Throwable ignored) {
        }
        try {
            web.destroy();
        } catch (Throwable ignored) {
        }
    }
}
