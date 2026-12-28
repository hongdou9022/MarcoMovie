package com.pilipala.marcomovie;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.SystemClock;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.Future;

/**
 * Manages source engine lifecycles, detail loading, phonetic title indexing, and configuration /
 * subtitle / danmaku document imports.
 */
final class SourceController {
    static final int MAX_CACHED_ENGINES_TV = 14;
    static final int MAX_CACHED_ENGINES_MOBILE = 24;
    private static final int MAX_CACHED_ENGINES_TV_2GB = 32;
    private static final int MAX_CACHED_ENGINES_TV_HIGH = 56;
    // A live player or account dialog may finish using its existing engine. Reload it on the
    // first lookup after that use ends; a source with the same key in a later config is distinct.
    private static final java.util.Map<SourceEngine, Boolean> pendingAccountReload =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    private static final java.util.concurrent.ExecutorService CLOSE_EXECUTOR =
            java.util.concurrent.Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "close-source-engines");
                        t.setDaemon(true);
                        return t;
                    });

    private SourceController() {}

    static int maxCachedEngines(boolean tvDevice) {
        return tvDevice ? MAX_CACHED_ENGINES_TV : MAX_CACHED_ENGINES_MOBILE;
    }

    static int maxCachedEngines(MainActivity a) {
        if (a == null || !a.isTvDevice()) return MAX_CACHED_ENGINES_TV_HIGH;
        try {
            android.app.ActivityManager am =
                    (android.app.ActivityManager)
                            a.getSystemService(android.content.Context.ACTIVITY_SERVICE);
            if (am != null && !am.isLowRamDevice()) {
                android.app.ActivityManager.MemoryInfo mi =
                        new android.app.ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                if (mi.totalMem >= 3L * 1024L * 1024L * 1024L) {
                    return MAX_CACHED_ENGINES_TV_HIGH;
                }
                if (mi.totalMem >= 1536L * 1024L * 1024L) {
                    return MAX_CACHED_ENGINES_TV_2GB;
                }
            }
        } catch (Throwable ignored) {
        }
        return MAX_CACHED_ENGINES_TV;
    }

    private static void closeEnginesAsync(final List<SourceEngine> toClose) {
        if (toClose == null || toClose.isEmpty()) return;
        CLOSE_EXECUTOR.execute(
                () -> {
                    for (SourceEngine e : toClose) {
                        if (e == null) continue;
                        try {
                            e.close();
                        } catch (Throwable ignored) {
                        }
                    }
                });
    }

    static String importOrigin(String address) {
        if (address == null) return "";
        return (com.pilipala.emby.CheckedScript.matches(address)
                        || com.pilipala.emby.CheckedScript.hasCredentials(address))
                ? ""
                : address;
    }

    private static String installOrWrapCheckedScript(
            android.content.Context context, com.pilipala.emby.CheckedScript script)
            throws Exception {
        if (com.pilipala.catpaw.CatPawHost.isBundle(script.code))
            return new com.pilipala.catpaw.CatPawHost(context).install(script.code);
        if (!Cms.looksLikeJsSpider(script.code, "")) throw new IOException("已校验的文件没有兼容的来源入口");
        org.json.JSONObject site =
                new org.json.JSONObject()
                        .put("key", "script_" + script.base.hashCode())
                        .put("name", new java.net.URL(script.base).getHost())
                        .put("type", 3)
                        .put("api", script.base)
                        .put("ext", new org.json.JSONObject().put("_mm_entrySource", script.code));
        return new org.json.JSONObject()
                .put("sites", new org.json.JSONArray().put(site))
                .toString();
    }

    static String fetchImport(android.content.Context context, String address) throws Exception {
        return fetchImportInternal(context, address, false);
    }

    static String fetchFreshImport(android.content.Context context, String address)
            throws Exception {
        return fetchImportInternal(context, address, true);
    }

    private static String fetchImportInternal(
            android.content.Context context, String address, boolean bypassCache) throws Exception {
        if (com.pilipala.emby.CheckedScript.matches(address)) {
            return installOrWrapCheckedScript(
                    context, com.pilipala.emby.CheckedScript.read(address));
        }
        if (com.pilipala.emby.CheckedScript.isConfigJs(address)) {
            boolean hasAuth = com.pilipala.emby.CheckedScript.hasCredentials(address);
            Exception lastErr = null;
            for (String candidate :
                    com.pilipala.emby.CheckedScript.companionBundleCandidates(address)) {
                try {
                    if (com.pilipala.emby.CheckedScript.matches(candidate)) {
                        return installOrWrapCheckedScript(
                                context, com.pilipala.emby.CheckedScript.read(candidate));
                    }
                    String raw =
                            bypassCache
                                    ? Cms.fetchFreshImport(candidate)
                                    : Cms.fetchImport(candidate);
                    if (com.pilipala.catpaw.CatPawHost.isBundle(raw)) {
                        return new com.pilipala.catpaw.CatPawHost(context).install(raw);
                    }
                } catch (Exception err) {
                    lastErr = err;
                }
            }
            if (hasAuth) {
                throw new IOException("猫源配置文件未找到可用的同目录入口，请改用 .js.md5 或检查账号密码");
            }
            if (lastErr != null) {
                AppLog.w(
                        "SourceController",
                        "CatPaw config.js companion resolution fallback: "
                                + lastErr.getClass().getSimpleName());
            }
        }
        String raw = bypassCache ? Cms.fetchFreshImport(address) : Cms.fetchImport(address);
        if (raw != null && com.pilipala.catpaw.CatPawHost.isBundle(raw)) {
            return new com.pilipala.catpaw.CatPawHost(context).install(raw);
        }
        return raw;
    }

    /**
     * Purges volatile disk caches (home snapshots, detail caches, JS/Python spider caches, and live
     * channel catalog caches) so refreshed subscriptions and updated remote spider scripts take
     * effect immediately.
     */
    static void purgeVolatileRefreshCaches(android.content.Context context) {
        TvSpiderBootGuard.clearAllForContext(context);
        purgeVolatileRefreshCaches(context != null ? context.getCacheDir() : null);
    }

    static void purgeVolatileRefreshCaches(java.io.File cacheDir) {
        try {
            LiveController.clearCatalogCache();
        } catch (Throwable ignored) {
        }
        if (cacheDir == null || !cacheDir.isDirectory()) return;
        for (String name :
                new String[] {
                    "home_snap_v1",
                    "detail_v1",
                    "js-modules",
                    "python-spiders",
                    "py_spiders",
                    "tv_curated_home_v1.json"
                }) {
            deleteRefreshCacheQuietly(new java.io.File(cacheDir, name));
        }
    }

    private static void deleteRefreshCacheQuietly(java.io.File target) {
        if (target == null || !target.exists()) return;
        if (target.isDirectory()) {
            java.io.File[] children = target.listFiles();
            if (children != null) {
                for (java.io.File child : children) {
                    deleteRefreshCacheQuietly(child);
                }
            }
        }
        try {
            target.delete();
        } catch (Throwable ignored) {
        }
    }

    static boolean available(MainActivity a, Cms.Site s) {
        return available(a, a != null ? a.config : null, s);
    }

    static boolean available(MainActivity a, Cms.Config cfg, Cms.Site s) {
        if (s == null) return false;
        String api = s.api == null ? "" : s.api;
        boolean catpawEnabled =
                a == null
                        || a.prefs == null
                        || TvHardwareCapability.isEffectiveEnabled(
                                a, a.prefs, Prefs.CATPAW_NODE_ENABLED, true);
        boolean jsDrpyEnabled =
                a == null || a.prefs == null || a.prefs.getBoolean(Prefs.JS_DRPY_ENABLED, true);
        boolean pyEnabled =
                a == null
                        || a.prefs == null
                        || TvHardwareCapability.isEffectiveEnabled(
                                a, a.prefs, Prefs.NATIVE_PYTHON_ENABLED, true);
        return PanSearchHub.isManagedSite(s)
                || api.startsWith(FnosAccounts.PREFIX)
                || api.startsWith(com.pilipala.emby.EmbyLibrary.PREFIX)
                || api.startsWith(AlistEngine.PREFIX)
                || api.startsWith(TvNetdiskDriveClient.ENGINE_PREFIX)
                || (api.startsWith("catpaw://") && catpawEnabled)
                || HttpT4Engine.eligible(s)
                || s.supported()
                || (a.prefs.getBoolean(Prefs.EXPERIMENTAL_CSP, true)
                        && ((CspEngine.eligible(s) && !s.primaryJar(cfg).isEmpty())
                                || (NativePythonEngine.eligible(s)
                                        && (pyEnabled || jsDrpyEnabled)
                                        && cfg != null)
                                || ((JsEngine.eligible(s) || DrpyEngine.eligible(s))
                                        && jsDrpyEnabled
                                        && cfg != null)));
    }

    static boolean shouldTryWebViewFallback(
            boolean prefEnabled, boolean searchFastFail, Throwable jsError) {
        return prefEnabled && !searchFastFail && WebViewJsEngine.shouldFallbackFromJsError(jsError);
    }

    static boolean shouldTryWebViewFallback(
            android.content.Context ctx,
            boolean prefEnabled,
            boolean searchFastFail,
            Throwable jsError) {
        if (!shouldTryWebViewFallback(prefEnabled, searchFastFail, jsError)) return false;
        TvWebViewCompat.ProbeResult probe = TvWebViewCompat.probe(ctx);
        if (!probe.safeForJsFallback) {
            AppLog.w(
                    "SourceController",
                    "Skip WebView JS fallback due to WebView compat guard: "
                            + probe.displayPackageAndVersion()
                            + " · "
                            + probe.statusSummary(),
                    null);
            return false;
        }
        return true;
    }

    static String siteSupportSummary(MainActivity a, Cms.Config cfg, Cms.Site s) {
        if (s == null) return "该线路当前不可用";
        String api = s.api == null ? "" : s.api;
        if (api.startsWith("catpaw://")
                && a != null
                && a.prefs != null
                && !TvHardwareCapability.isEffectiveEnabled(
                        a, a.prefs, Prefs.CATPAW_NODE_ENABLED, true)) {
            return "该线路需要猫源 (CatPaw / Node.js) 模块，请在「设置 → 模块管理」中开启。";
        }
        if (a != null
                && a.prefs != null
                && !a.prefs.getBoolean(Prefs.JS_DRPY_ENABLED, true)
                && (DrpyEngine.eligible(s)
                        || (JsEngine.eligible(s) && !NativePythonEngine.eligible(s)))) {
            return "该线路需要 JS / DRPY 脚本模块，请在「设置 → 模块管理」中开启。";
        }
        if (a != null
                && a.prefs != null
                && NativePythonEngine.eligible(s)
                && !TvHardwareCapability.isEffectiveEnabled(
                        a, a.prefs, Prefs.NATIVE_PYTHON_ENABLED, true)
                && !a.prefs.getBoolean(Prefs.JS_DRPY_ENABLED, true)) {
            return "该线路需要 Python 爬虫模块，请在「设置 → 模块管理」中开启并安装。";
        }
        if (!a.prefs.getBoolean(Prefs.EXPERIMENTAL_CSP, true)
                && (CspEngine.eligible(s) || JsEngine.eligible(s) || DrpyEngine.eligible(s))) {
            return "该线路依赖扩展插件支持，请先在「设置 → 模块管理」中开启对应模块。";
        }
        if (CspEngine.eligible(s) && s.primaryJar(cfg).isEmpty()) {
            return "该线路缺少独立 JAR 或配置级 spider，暂时无法加载。";
        }
        return "该线路类型暂不支持或缺少运行依赖，可点击“编辑线路”检查配置。";
    }

    static SourceEngine engine(MainActivity a, Cms.Site s) throws Exception {
        return engine(a, s, null);
    }

    /**
     * Evicts idle non-playing VOD engines after netdisk credentials sync so newly added or cached
     * sources immediately reload with updated cookies/tokens.
     */
    static int evictIdleVodEnginesForCookieSync(MainActivity a) {
        if (a == null) return 0;
        List<SourceEngine> evicted = new ArrayList<>();
        synchronized (a) {
            a.engineEpoch++;
            if (a.detailCache != null) {
                a.detailCache.clear();
            }
            if (!a.engines.isEmpty()) {
                java.util.Iterator<java.util.Map.Entry<String, SourceEngine>> it =
                        a.engines.entrySet().iterator();
                while (it.hasNext()) {
                    java.util.Map.Entry<String, SourceEngine> entry = it.next();
                    String key = entry.getKey();
                    if (accountEngineInUse(a, key)) {
                        pendingAccountReload.put(entry.getValue(), Boolean.TRUE);
                        continue;
                    }
                    evicted.add(entry.getValue());
                    it.remove();
                }
            }
        }
        CspEngine.evictPureDexLoadersForCookieSync();
        if (a.nextEpisodePreloader != null) {
            a.nextEpisodePreloader.cancelAll();
        }
        HlsStreamProxy.clearPrefetchCache();
        if (!evicted.isEmpty()) {
            closeEnginesAsync(evicted);
        }
        return evicted.size();
    }

    private static boolean accountEngineInUse(MainActivity a, String key) {
        if (a.player != null || (a.current != null && a.current.player)) {
            String playingKey =
                    a.playbackControls != null && a.playbackControls.site != null
                            ? a.playbackControls.site.key
                            : a.prefs != null ? a.prefs.getString(Prefs.SELECTED_SITE, "") : "";
            if (key.equals(playingKey)) return true;
        }
        if (NetdiskQrBubble.isActiveForSiteKey(key)) return true;
        boolean accountUiShowing =
                (a.accountDialog != null && a.accountDialog.isShowing())
                        || (a.body != null && a.body.findViewWithTag("account-panel") != null);
        if (!accountUiShowing) return false;
        if (a.prefs != null && key.equals(a.prefs.getString(Prefs.ACCOUNT_CONFIG_CENTER_KEY, "")))
            return true;
        if (a.config != null && a.config.sites != null) {
            for (Cms.Site site : a.config.sites) {
                if (site != null && key.equals(site.key)) return isDedicatedConfigSite(site);
            }
        }
        return false;
    }

    static SourceEngine engine(MainActivity a, Cms.Site s, TvSearchContext context)
            throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        final Cms.Config snapshot;
        final int epoch;
        SourceEngine retired = null;
        synchronized (a) {
            if (context != null && !context.matches(a.config, a.privateMode, a.engineEpoch))
                throw new IOException("搜索上下文已失效");
            SourceEngine existing = a.engines.get(s.key);
            if (existing != null
                    && (existing.isClosed()
                            || (existing instanceof QueuedSourceEngine
                                    && ((QueuedSourceEngine) existing).isWedged())
                            || (pendingAccountReload.containsKey(existing)
                                    && !accountEngineInUse(a, s.key)))) {
                pendingAccountReload.remove(existing);
                a.engines.remove(s.key);
                retired = existing;
                existing = null;
            }
            if (existing != null) return existing;
            snapshot = a.config;
            epoch = a.engineEpoch;
        }
        if (retired != null) {
            closeEnginesAsync(java.util.Collections.singletonList(retired));
        }
        long remainingBudget = RequestScope.remainingBudgetMs();
        long waitTimeoutMs =
                remainingBudget > 0L && remainingBudget < Long.MAX_VALUE ? remainingBudget : 0L;
        return a.engineInitializations.get(
                epoch + ":" + s.key,
                () -> {
                    synchronized (a) {
                        if (epoch != a.engineEpoch) throw new IOException("配置已更改，请重新选择来源");
                        if (context != null
                                && !context.matches(a.config, a.privateMode, a.engineEpoch))
                            throw new IOException("搜索上下文已失效");
                        SourceEngine existing = a.engines.get(s.key);
                        if (existing != null) return existing;
                    }
                    if (s == null) throw new IOException("来源配置无效");
                    if (!PanSearchHub.isManagedSite(s)
                            && !s.supported()
                            && !HttpT4Engine.eligible(s)
                            && snapshot != null
                            && a.prefs.getBoolean(Prefs.EXPERIMENTAL_CSP, true)) {
                        ensureProxy(a, snapshot);
                    }
                    SourceEngine raw;
                    String api = s.api == null ? "" : s.api;
                    if (PanSearchHub.isManagedSite(s))
                        raw = PanSearchHub.openEngine(a, snapshot, s);
                    else if (api.startsWith(FnosAccounts.PREFIX)) raw = new FnosEngine(a, s);
                    else if (api.startsWith(com.pilipala.emby.EmbyLibrary.PREFIX))
                        raw = new EmbyEngine(a, s);
                    else if (api.startsWith(AlistEngine.PREFIX)) raw = new AlistEngine(a, s);
                    else if (api.startsWith(TvNetdiskDriveClient.ENGINE_PREFIX))
                        raw = new TvNetdiskDriveClient.Engine(a, s);
                    else if (api.startsWith("catpaw://")) {
                        if (!TvHardwareCapability.isEffectiveEnabled(
                                a, a.prefs, Prefs.CATPAW_NODE_ENABLED, true)) {
                            throw new IOException("猫源 (CatPaw / Node.js) 模块未启用，请在「模块管理」中开启");
                        }
                        raw = new CatPawEngine(a, snapshot, s);
                    } else if (HttpT4Engine.eligible(s)) raw = new HttpT4Engine(s);
                    else if (s.supported()) raw = new JsonCmsEngine(s);
                    else if (a.prefs.getBoolean(Prefs.EXPERIMENTAL_CSP, true)
                            && a.prefs.getBoolean(Prefs.JS_DRPY_ENABLED, true)
                            && DrpyEngine.eligible(s)
                            && snapshot != null) raw = new DrpyEngine(a, snapshot, s);
                    else if (a.prefs.getBoolean(Prefs.EXPERIMENTAL_CSP, true)
                            && GuardEngine.eligible(s)
                            && snapshot != null) {
                        raw =
                                GuardEngine.open(
                                        a,
                                        snapshot,
                                        s,
                                        () -> {
                                            ensureProxy(a, snapshot);
                                            return new CspEngine(a.getApplication(), snapshot, s);
                                        });
                    } else if (a.prefs.getBoolean(Prefs.EXPERIMENTAL_CSP, true)
                            && !JsEngine.eligible(s)
                            && CspEngine.eligible(s)
                            && snapshot != null) {
                        ensureProxy(a, snapshot);
                        raw = new CspEngine(a.getApplication(), snapshot, s);
                    } else if (a.prefs.getBoolean(Prefs.EXPERIMENTAL_CSP, true)
                            && NativePythonEngine.eligible(s)
                            && TvHardwareCapability.isEffectiveEnabled(
                                    a, a.prefs, Prefs.NATIVE_PYTHON_ENABLED, true)
                            && NativePythonEngine.isAvailable()
                            && snapshot != null) {
                        ensureProxy(a, snapshot);
                        try {
                            raw = new NativePythonEngine(a.getApplication(), snapshot, s);
                        } catch (Throwable nativePyError) {
                            AppLog.w(
                                    "SourceController",
                                    "Native CPython failed for "
                                            + s.key
                                            + ", falling back to JsEngine",
                                    nativePyError);
                            raw = new JsEngine(a.getApplication(), snapshot, s);
                        }
                    } else if (a.prefs.getBoolean(Prefs.EXPERIMENTAL_CSP, true)
                            && a.prefs.getBoolean(Prefs.JS_DRPY_ENABLED, true)
                            && JsEngine.eligible(s)
                            && snapshot != null) {
                        ensureProxy(a, snapshot);
                        try {
                            raw = new JsEngine(a.getApplication(), snapshot, s);
                        } catch (JsEngine.DrpyRuleDetected rule) {
                            raw = new DrpyEngine(a, snapshot, s, rule.source);
                        } catch (Throwable jsError) {
                            if (shouldTryWebViewFallback(
                                    a,
                                    a.prefs.getBoolean(Prefs.WEBVIEW_JS_FALLBACK, true),
                                    RequestScope.isSearchFastFail(),
                                    jsError)) {
                                AppLog.w(
                                        "SourceController",
                                        "QuickJS failed for "
                                                + s.key
                                                + ", trying WebView JS fallback",
                                        jsError);
                                try {
                                    raw = new WebViewJsEngine(a.getApplication(), snapshot, s);
                                } catch (Throwable wvError) {
                                    if (jsError instanceof Exception) throw (Exception) jsError;
                                    throw new IOException(jsError.getMessage(), jsError);
                                }
                            } else {
                                if (jsError instanceof Exception) throw (Exception) jsError;
                                throw new IOException(jsError.getMessage(), jsError);
                            }
                        }
                    } else throw new IOException("来源需要尚未启用的扩展引擎");
                    SourceEngine created = new QueuedSourceEngine(raw);
                    List<SourceEngine> evicted = null;
                    boolean accepted = false;
                    synchronized (a) {
                        if (epoch == a.engineEpoch
                                && (context == null
                                        || context.matches(
                                                a.config, a.privateMode, a.engineEpoch))) {
                            if (raw instanceof JsEngine) ((JsEngine) raw).activate();
                            a.engines.put(s.key, created);
                            accepted = true;
                            int cap = maxCachedEngines(a);
                            if (a.engines.size() > cap) {
                                String selectedKey =
                                        a.prefs != null
                                                ? a.prefs.getString(Prefs.SELECTED_SITE, "")
                                                : "";
                                String configCenterKey =
                                        a.prefs != null
                                                ? a.prefs.getString(
                                                        Prefs.ACCOUNT_CONFIG_CENTER_KEY, "")
                                                : "";
                                String activeDetailKey =
                                        a.lastActiveDetailSiteKey == null
                                                ? ""
                                                : a.lastActiveDetailSiteKey;
                                String activePlayingKey =
                                        a.playbackControls != null
                                                        && a.playbackControls.site != null
                                                        && a.playbackControls.site.key != null
                                                ? a.playbackControls.site.key
                                                : "";
                                evicted = new ArrayList<>();
                                java.util.Iterator<java.util.Map.Entry<String, SourceEngine>> it =
                                        a.engines.entrySet().iterator();
                                while (a.engines.size() > cap && it.hasNext()) {
                                    java.util.Map.Entry<String, SourceEngine> entry = it.next();
                                    String ek = entry.getKey();
                                    if (ek.equals(s.key)
                                            || ek.equals(selectedKey)
                                            || ek.equals(configCenterKey)
                                            || (!activeDetailKey.isEmpty()
                                                    && ek.equals(activeDetailKey))
                                            || (!activePlayingKey.isEmpty()
                                                    && ek.equals(activePlayingKey))) {
                                        continue;
                                    }
                                    evicted.add(entry.getValue());
                                    it.remove();
                                }
                            }
                        }
                    }
                    if (evicted != null && !evicted.isEmpty()) {
                        closeEnginesAsync(evicted);
                    }
                    if (accepted) return created;
                    created.close();
                    throw new IOException("配置已更改，请重新选择来源");
                },
                waitTimeoutMs);
    }

    private static final Object PROXY_LOCK = new Object();

    static void ensureProxy(MainActivity a, Cms.Config snapshot) throws IOException {
        synchronized (PROXY_LOCK) {
            if (a.localProxy == null || a.localProxy.closed) {
                a.localProxy = new LocalProxy(a.getApplication(), snapshot);
                CspEngine.syncAllPluginProxyPorts(ProxyAddress.port);
            } else if (snapshot != null) {
                a.localProxy.config = snapshot;
            }
        }
    }

    static void closeEngines(MainActivity a) {
        if (a.markerHost != null) a.markerHost.abort();
        GlobalSearchScreen.invalidateContext(a);
        a.liveSession = null;
        CspEngine.resetActiveProxy();
        TvNativeCheckClient.resetSharedPageClient();
        if (a.detailPrefetch != null) a.detailPrefetch.cancel(true);
        if (a.historyEngineWarmup != null) a.historyEngineWarmup.cancel(true);
        a.detailCache.clear();
        a.homeData.clear();
        if (a.localProxy != null) {
            a.localProxy.close();
            a.localProxy = null;
        }
        final List<SourceEngine> old;
        synchronized (a) {
            a.engineEpoch++;
            old = new ArrayList<>(a.engines.values());
            a.engines.clear();
        }
        TvSpiderHttpGate.GLOBAL.advanceEpoch();
        PlaybackController.clearArmedSeamlessNext(a);
        if (a.nextEpisodePreloader != null) {
            a.nextEpisodePreloader.cancelAll();
        }
        HlsStreamProxy.clearPrefetchCache();
        if (!old.isEmpty()) closeEnginesAsync(old);
    }

    static volatile long lastConfigActionAt;
    static volatile boolean pendingConfigRefreshOnFocus;

    static boolean isDedicatedConfigSite(Cms.Site site) {
        if (site == null) return false;
        String api = site.api == null ? "" : site.api.toLowerCase(java.util.Locale.ROOT);
        String key = site.key == null ? "" : site.key.toLowerCase(java.util.Locale.ROOT);
        String name = site.name == null ? "" : site.name;
        boolean apiIsHttpScript = api.startsWith("http://") || api.startsWith("https://");
        boolean matchesConfigPattern =
                api.contains("mydrive")
                        || (!apiIsHttpScript && api.contains("config"))
                        || api.contains("panconfig")
                        || api.contains("wexconfig")
                        || api.contains("wexokconfig")
                        || api.contains("pconfig")
                        || api.contains("localconfig")
                        || api.contains("csp_token")
                        || key.contains("mydrive")
                        || key.contains("config")
                        || key.contains("panconfig")
                        || key.contains("wexconfig")
                        || key.contains("pconfig")
                        || name.contains("配置中心")
                        || name.contains("配置┃中心")
                        || name.contains("配置丨中心")
                        || name.contains("配置|中心")
                        || (name.contains("配置") && name.contains("中心"))
                        || name.contains("设置中心")
                        || name.contains("账号配置")
                        || name.contains("玩偶配置")
                        || (name.contains("云盘") && (name.contains("配置") || name.contains("设置")))
                        || (name.contains("网盘") && (name.contains("配置") || name.contains("设置")));
        if (!matchesConfigPattern) return false;
        return !PanSearchSupport.isPanSearchSite(site);
    }

    static boolean isConfigOrNetdiskSite(Cms.Site site) {
        if (site == null) return false;
        if (isDedicatedConfigSite(site)) return true;
        String api = site.api == null ? "" : site.api.toLowerCase(java.util.Locale.ROOT);
        String key = site.key == null ? "" : site.key.toLowerCase(java.util.Locale.ROOT);
        String name = site.name == null ? "" : site.name;
        return api.contains("mypan")
                || api.contains("csp_panquark")
                || api.contains("csp_panuc")
                || api.contains("csp_panbaidu")
                || api.contains("csp_pan123")
                || api.contains("csp_panali")
                || key.contains("mypan")
                || name.contains("我的云盘")
                || name.contains("我的网盘")
                || name.contains("我的┃网盘")
                || name.contains("我的┃云盘")
                || name.contains("我的夸克")
                || name.contains("我的UC")
                || name.contains("我的阿里")
                || name.contains("我的百度");
    }

    static boolean isConfigOrNetdiskActionCard(Cms.Site site, Cms.Video v) {
        if (!isConfigOrNetdiskSite(site) || v == null) return false;
        if ("folder".equalsIgnoreCase(v.tag)) return false;
        if (v.lines != null && !v.lines.isEmpty()) return false;
        String id = v.id == null ? "" : v.id.trim();
        if (id.isEmpty() || id.startsWith("msearch:")) return false;
        String api = site.api == null ? "" : site.api.toLowerCase(java.util.Locale.ROOT);
        String key = site.key == null ? "" : site.key.toLowerCase(java.util.Locale.ROOT);
        if ((api.contains("mydrive") || key.contains("mydrive")) && id.startsWith("{")) {
            return false;
        }
        String title = v.title == null ? "" : v.title.trim();
        String remarks = v.remarks == null ? "" : v.remarks.trim();
        // Never hijack real media files inside personal cloud drives (我的夸克 / 我的UC / 我的百度
        // / 我的阿里 / 我的115 / 我的云盘) as config action cards.
        if (looksLikePersonalNetdiskMediaFile(title, remarks, id)) {
            return false;
        }
        if (isDedicatedConfigSite(site)
                && !id.contains("/")
                && !id.startsWith("http://")
                && !id.startsWith("https://")) {
            return true;
        }
        if (title.contains("登入")
                || title.contains("登录")
                || title.contains("清除")
                || title.contains("配置")
                || title.contains("顺序")
                || title.contains("设置")
                || title.contains("扫码")
                || title.contains("Cookie")
                || title.contains("token")
                || title.contains("Token")
                || title.contains("刷新")
                || title.contains("注册")
                || title.contains("输入")
                || title.contains("代理")
                || title.contains("加速")
                || title.contains("适配")
                || title.contains("DNS")
                || title.contains("弹幕")
                || title.contains("日志")
                || title.contains("备份")
                || title.contains("还原")
                || title.contains("突破")) {
            return true;
        }
        String lowerId = id.toLowerCase(java.util.Locale.ROOT);
        return id.startsWith("{")
                || lowerId.startsWith("action")
                || lowerId.contains("cookie")
                || lowerId.contains("token")
                || lowerId.contains("login")
                || lowerId.contains("clear")
                || lowerId.contains("manual")
                || lowerId.contains("register");
    }

    static boolean looksLikePersonalNetdiskMediaFile(String title, String remarks, String id) {
        String tLower = title == null ? "" : title.trim().toLowerCase(java.util.Locale.ROOT);
        if (tLower.endsWith(".mp4")
                || tLower.endsWith(".mkv")
                || tLower.endsWith(".avi")
                || tLower.endsWith(".mov")
                || tLower.endsWith(".ts")
                || tLower.endsWith(".m2ts")
                || tLower.endsWith(".flv")
                || tLower.endsWith(".rmvb")
                || tLower.endsWith(".wmv")
                || tLower.endsWith(".webm")
                || tLower.endsWith(".m4v")
                || tLower.endsWith(".iso")) {
            return true;
        }
        String remUpper = remarks == null ? "" : remarks.trim().toUpperCase(java.util.Locale.ROOT);
        if (remUpper.matches(".*\\b\\d+(?:\\.\\d+)?\\s*(?:GB|MB|KB|TB)\\b.*")) {
            return true;
        }
        String trimId = id == null ? "" : id.trim();
        if (trimId.startsWith("{")) {
            String low = trimId.toLowerCase(java.util.Locale.ROOT);
            boolean hasActionCue =
                    low.contains("\"actionid\"")
                            || low.contains("\"cookie\"")
                            || low.contains("\"login\"")
                            || low.contains("\"qrcode\"");
            boolean hasFileCue =
                    low.contains("\"fid\"")
                            || low.contains("\"file_id\"")
                            || low.contains("\"fs_id\"")
                            || low.contains("\"pick_code\"")
                            || low.contains("\"pwd_id\"")
                            || low.contains("\"share_id\"")
                            || low.contains("\"path\"")
                            || low.contains("\"vod_id\"");
            if (hasFileCue && !hasActionCue) {
                return true;
            }
        }
        return false;
    }

    private static final long DETAIL_DISK_TTL_MS = 15L * 60L * 1000L;

    private static java.io.File detailDiskFile(MainActivity a, Cms.Site site, String id) {
        if (a == null || a.privateMode || a.reduced || site == null || id == null || id.isEmpty()) {
            return null;
        }
        if (isConfigOrNetdiskSite(site) || site.isNetdiskSite()) return null;
        if (site.api != null && site.api.contains("fixture.test")) return null;
        java.io.File cacheRoot = a.getCacheDir();
        if (cacheRoot == null) return null;
        java.io.File dir = new java.io.File(cacheRoot, "detail_v1");
        String material = (site.key == null ? "" : site.key) + "\u0000" + id;
        long h1 = 1125899906842597L;
        for (int i = 0; i < material.length(); i++) {
            h1 = h1 * 31L + material.charAt(i);
        }
        String name =
                Long.toHexString(h1) + "_" + Integer.toHexString(material.hashCode()) + ".json";
        return new java.io.File(dir, name);
    }

    static final class DiskCacheHit {
        final String raw;
        final long ageMs;

        DiskCacheHit(String raw, long ageMs) {
            this.raw = raw;
            this.ageMs = ageMs;
        }
    }

    static boolean isEphemeralDetailSite(Cms.Site site) {
        if (site == null) return false;
        String merged =
                ((site.key == null ? "" : site.key)
                                + " "
                                + (site.name == null ? "" : site.name)
                                + " "
                                + (site.api == null ? "" : site.api))
                        .toLowerCase(java.util.Locale.ROOT);
        return merged.contains("bili") || merged.contains("哔哩") || merged.contains("b站");
    }

    static boolean hasEphemeralDetailUrls(String raw) {
        if (raw == null || raw.isEmpty()) return false;
        String low = raw.toLowerCase(java.util.Locale.ROOT);
        return low.contains("/proxy?")
                || low.contains("proxy://")
                || low.contains("_mm_token=")
                || low.contains("bilivideo.")
                || low.contains("/upgcxcode/")
                || low.contains("upsig=");
    }

    static DiskCacheHit readDetailDiskCacheWithAge(MainActivity a, Cms.Site site, String id) {
        if (isEphemeralDetailSite(site)) return null;
        java.io.File f = detailDiskFile(a, site, id);
        if (f == null || !f.isFile() || f.length() < 16 || f.length() > 1024 * 1024) return null;
        long age = System.currentTimeMillis() - f.lastModified();
        if (age < 0 || age > DETAIL_DISK_TTL_MS) return null;
        try (java.io.FileInputStream in = new java.io.FileInputStream(f);
                java.io.ByteArrayOutputStream out =
                        new java.io.ByteArrayOutputStream((int) f.length())) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            String payload = new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
            if (hasEphemeralDetailUrls(payload)) {
                try {
                    f.delete();
                } catch (Throwable ignored) {
                }
                return null;
            }
            return new DiskCacheHit(payload, age);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String readDetailDiskCache(MainActivity a, Cms.Site site, String id) {
        DiskCacheHit hit = readDetailDiskCacheWithAge(a, site, id);
        return hit == null ? null : hit.raw;
    }

    private static void writeDetailDiskCache(MainActivity a, Cms.Site site, String id, String raw) {
        if (raw == null || raw.length() < 16 || raw.length() > 1024 * 1024) return;
        if (isEphemeralDetailSite(site) || hasEphemeralDetailUrls(raw)) return;
        java.io.File f = detailDiskFile(a, site, id);
        if (f == null) return;
        try {
            java.io.File dir = f.getParentFile();
            if (dir != null && !dir.isDirectory()) dir.mkdirs();
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(f)) {
                fos.write(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
        }
    }

    static void invalidateDetailDiskCache(MainActivity a, Cms.Site site, String id) {
        java.io.File f = detailDiskFile(a, site, id);
        if (f != null && f.isFile()) {
            try {
                f.delete();
            } catch (Throwable ignored) {
            }
        }
    }

    static void updateDetailDiskCache(MainActivity a, Cms.Site site, String id, String raw) {
        if (a == null || a.privateMode) return;
        writeDetailDiskCache(a, site, id, raw);
    }

    /**
     * Safely pre-warms at most ONE focused WatchHistory site's engine when the TV is idle, joining
     * {@code a.engineInitializations} single-flight so clicking before completion never duplicates
     * engine initialization work. Never downloads remote JARs or fans out to multiple sites.
     */
    static void warmSingleHistoryEngineIfIdle(MainActivity a, Cms.Site site) {
        if (a == null
                || a.reduced
                || a.privateMode
                || a.startupPriorBootCrashes > 0
                || site == null
                || site.key == null
                || site.key.isEmpty()
                || a.config == null
                || !a.available(site)) return;
        if (isConfigOrNetdiskSite(site) || SearchCoordinator.isSiteWedged(site.key)) return;
        synchronized (a) {
            if (a.engines.get(site.key) != null) return;
        }
        if (a.historyEngineWarmup != null && !a.historyEngineWarmup.isDone()) return;
        String api = site.api == null ? "" : site.api;
        boolean lightSite =
                site.supported()
                        || HttpT4Engine.eligible(site)
                        || api.startsWith(com.pilipala.emby.EmbyLibrary.PREFIX)
                        || api.startsWith(AlistEngine.PREFIX);
        boolean cachedCsp =
                !lightSite
                        && a.prefs.getBoolean(Prefs.EXPERIMENTAL_CSP, true)
                        && CspEngine.eligible(site)
                        && !GuardEngine.eligible(site)
                        && CspEngine.hasCachedArtifact(a, site.primaryJar(a.config));
        if (!lightSite && !cachedCsp) return;
        final TvSearchContext ctx = new TvSearchContext(a.config, a.privateMode, a.engineEpoch);
        a.historyEngineWarmup =
                RequestScope.submit(
                        a.details,
                        () -> {
                            try {
                                if (!ctx.matches(a.config, a.privateMode, a.engineEpoch)) return;
                                engine(a, site, ctx);
                            } catch (Throwable ignored) {
                            }
                        });
    }

    static void prefetchDetail(MainActivity a, Cms.Site site, Cms.Video video) {
        prefetchDetail(a, site, video, false);
    }

    static void prefetchDetail(
            MainActivity a, Cms.Site site, Cms.Video video, boolean networkOnlyForHistory) {
        if (a == null
                || a.reduced
                || site == null
                || video == null
                || video.id == null
                || video.id.isEmpty()) return;
        if (isConfigOrNetdiskSite(site)
                || site.isNetdiskSite()
                || isConfigOrNetdiskActionCard(site, video)) return;
        if (ListingRoute.isRedirect(video.tag, video.action, video.id)) return;
        if (SearchCoordinator.isSiteWedged(site.key)) return;
        // Speculation must never initialize a new source, and keeps at most one in-flight request.
        // Already-initialized engines (including TV CSP/JS/CatPaw sites) may safely prefetch while
        // idle so pressing OK opens the detail page immediately.
        final SourceEngine source;
        synchronized (a) {
            source = a.engines.get(site.key);
        }
        if (source == null) return;
        if (a.detailPrefetch != null && !a.detailPrefetch.isDone()) return;
        if (Cms.hasReadyLines(video)
                && video.description != null
                && !video.description.trim().isEmpty()) return;
        final int epoch = a.engineEpoch;
        final boolean privateAtStart = a.privateMode;
        final TvSearchContext prefetchContext =
                new TvSearchContext(a.config, privateAtStart, epoch);
        final String id = video.id;
        final String key = epoch + ":" + site.key.length() + ":" + site.key + id;
        if (networkOnlyForHistory
                ? a.detailCache.hasFreshNetwork(key)
                : a.detailCache.get(key) != null) return;
        a.detailPrefetch =
                RequestScope.submit(
                        a.details,
                        () -> {
                            RequestScope.configureSearchBudget(4_500L, true);
                            try {
                                if (networkOnlyForHistory
                                        ? a.detailCache.hasFreshNetwork(key)
                                        : a.detailCache.get(key) != null) return;
                                if (!networkOnlyForHistory) {
                                    DiskCacheHit diskHit = readDetailDiskCacheWithAge(a, site, id);
                                    String disk =
                                            diskHit == null
                                                    ? null
                                                    : usableDetailResponse(diskHit.raw);
                                    if (disk != null
                                            && prefetchContext.matches(
                                                    a.config, a.privateMode, a.engineEpoch)) {
                                        // Preserve real disk age & DISK provenance; never reset TTL
                                        // or masquerade disk data as a fresh in-session network
                                        // hit.
                                        a.detailCache.putFromDisk(key, disk, diskHit.ageMs);
                                        return;
                                    }
                                }
                                String raw =
                                        a.detailFlights.get(
                                                key,
                                                () -> {
                                                    String cached =
                                                            usableDetailResponse(
                                                                    networkOnlyForHistory
                                                                            ? a.detailCache
                                                                                    .getFreshNetwork(
                                                                                            key)
                                                                            : a.detailCache.get(
                                                                                    key));
                                                    if (cached != null) return cached;
                                                    long[] phases = new long[2];
                                                    String fetched =
                                                            SourceGate.measured(
                                                                    phases,
                                                                    () ->
                                                                            source.detailPrefetch(
                                                                                    id));
                                                    if (fetched != null
                                                            && prefetchContext.matches(
                                                                    a.config,
                                                                    a.privateMode,
                                                                    a.engineEpoch)
                                                            && usableDetailResponse(fetched)
                                                                    != null) {
                                                        a.detailCache.put(key, fetched);
                                                        if (!privateAtStart && !a.privateMode) {
                                                            writeDetailDiskCache(
                                                                    a, site, id, fetched);
                                                        }
                                                    }
                                                    return fetched;
                                                });
                            } catch (Throwable ignored) {
                            }
                        });
    }

    static String usableDetailResponse(String raw) {
        return parseUsableDetail(raw) != null ? raw : null;
    }

    static Cms.Video parseUsableDetail(String raw) {
        if (raw == null) return null;
        try {
            Cms.Listing listing = Cms.listing(raw);
            if (!listing.videos.isEmpty() && Cms.hasReadyLines(listing.videos.get(0))) {
                return listing.videos.get(0);
            }
            return null;
        } catch (Exception invalid) {
            return null;
        }
    }

    static void loadDetail(
            MainActivity a, Cms.Site site, String id, MainActivity.Done<Cms.Video> done) {
        loadDetail(a, site, id, done, null);
    }

    static void loadDetail(
            MainActivity a,
            Cms.Site site,
            String id,
            MainActivity.Done<Cms.Video> done,
            MainActivity.Done<Throwable> onError) {
        loadDetail(a, site, id, done, onError, false);
    }

    static void loadDetail(
            MainActivity a,
            Cms.Site site,
            String id,
            MainActivity.Done<Cms.Video> done,
            MainActivity.Done<Throwable> onError,
            boolean refresh) {
        loadDetail(a, site, id, done, onError, refresh, false);
    }

    static void loadDetail(
            MainActivity a,
            Cms.Site site,
            String id,
            MainActivity.Done<Cms.Video> done,
            MainActivity.Done<Throwable> onError,
            boolean refresh,
            boolean requireFreshNetwork) {
        final int ticket = a.generation, epoch = a.engineEpoch;
        final TvSearchContext detailContext =
                new TvSearchContext(a.config, a.privateMode, a.engineEpoch);
        final String key = epoch + ":" + site.key.length() + ":" + site.key + id;
        final DetailRequest timing = new DetailRequest();
        Future<?> request =
                RequestScope.submit(
                        a.details,
                        () -> {
                            try {
                                timing.dispatched = SystemClock.elapsedRealtime();
                                final boolean skipDetailCache =
                                        refresh || site != null && site.isNetdiskSite();
                                String raw = null;
                                Cms.Video cachedVideo = null;
                                if (!skipDetailCache) {
                                    String memRaw =
                                            requireFreshNetwork
                                                    ? a.detailCache.getFreshNetwork(key)
                                                    : a.detailCache.get(key);
                                    cachedVideo = parseUsableDetail(memRaw);
                                    if (cachedVideo != null) {
                                        raw = memRaw;
                                    } else if (!requireFreshNetwork) {
                                        DiskCacheHit diskHit =
                                                readDetailDiskCacheWithAge(a, site, id);
                                        String diskRaw = diskHit == null ? null : diskHit.raw;
                                        cachedVideo = parseUsableDetail(diskRaw);
                                        if (cachedVideo != null) {
                                            raw = diskRaw;
                                            if (detailContext.matches(
                                                    a.config, a.privateMode, a.engineEpoch)) {
                                                a.detailCache.putFromDisk(
                                                        key, diskRaw, diskHit.ageMs);
                                            }
                                        }
                                    }
                                }
                                timing.cached = cachedVideo != null;
                                if (cachedVideo == null) {
                                    final long[] phases = new long[2];
                                    Throwable detailFetchErr = null;
                                    final String flightKey =
                                            refresh ? "manual-refresh:" + key : key;
                                    for (int attempt = 0; attempt < 2; attempt++) {
                                        try {
                                            raw =
                                                    a.detailFlights.get(
                                                            attempt == 0
                                                                    ? flightKey
                                                                    : ("retry:" + flightKey),
                                                            () -> {
                                                                String cached =
                                                                        skipDetailCache
                                                                                ? null
                                                                                : usableDetailResponse(
                                                                                        requireFreshNetwork
                                                                                                ? a
                                                                                                        .detailCache
                                                                                                        .getFreshNetwork(
                                                                                                                key)
                                                                                                : a
                                                                                                        .detailCache
                                                                                                        .get(
                                                                                                                key));
                                                                if (cached != null) return cached;
                                                                SourceEngine source =
                                                                        engine(
                                                                                a,
                                                                                site,
                                                                                detailContext);
                                                                timing.engineReady =
                                                                        SystemClock
                                                                                .elapsedRealtime();
                                                                String fetched =
                                                                        SourceGate.measured(
                                                                                phases,
                                                                                () ->
                                                                                        source
                                                                                                .detail(
                                                                                                        id));
                                                                return fetched;
                                                            });
                                            break;
                                        } catch (Throwable err) {
                                            boolean cancelledByCoalescedPrefetch =
                                                    attempt == 0
                                                            && !Thread.currentThread()
                                                                    .isInterrupted()
                                                            && (RequestScope.current() == null
                                                                    || !RequestScope.current()
                                                                            .cancelled)
                                                            && (err instanceof InterruptedException
                                                                    || err
                                                                            instanceof
                                                                            java.io
                                                                                    .InterruptedIOException);
                                            if (cancelledByCoalescedPrefetch) {
                                                continue;
                                            }
                                            if (err instanceof InterruptedException
                                                    || Thread.currentThread().isInterrupted()) {
                                                throw err;
                                            }
                                            if (!PanSearchSupport.isShareOrPushTarget(id)) {
                                                throw err;
                                            }
                                            detailFetchErr = err;
                                            break;
                                        }
                                    }
                                    if (timing.engineReady == 0)
                                        timing.engineReady = SystemClock.elapsedRealtime();
                                    timing.gateWaitNanos = phases[0];
                                    timing.delegateNanos = phases[1];
                                    timing.returned = SystemClock.elapsedRealtime();
                                    if (raw == null && detailFetchErr != null) {
                                        raw = "{\"list\":[]}";
                                    }
                                } else
                                    timing.engineReady =
                                            timing.returned = SystemClock.elapsedRealtime();
                                if (Thread.currentThread().isInterrupted()) return;
                                Cms.Video video = cachedVideo;
                                if (video == null) {
                                    Cms.Listing listing = Cms.listing(raw);
                                    if (!listing.videos.isEmpty()) {
                                        video = listing.videos.get(0);
                                    }
                                }
                                boolean expandedViaPush = false;
                                List<String> shareTargets =
                                        PanSearchSupport.extractExpandableShareTargets(video, id);
                                if (!shareTargets.isEmpty()) {
                                    Cms.Site pushSite = PanSearchSupport.findPushSite(a);
                                    if (pushSite != null
                                            && !PanSearchSupport.isSameSite(site, pushSite)) {
                                        NetdiskCookieSync.ensureVaultMirrorsForPanSearch(
                                                a, NetdiskCookieSync.readVaultMap(a));
                                        PanSearchSupport.PushExpansionResult expansion =
                                                PanSearchSupport.expandTargetsViaPush(
                                                        site,
                                                        pushSite,
                                                        shareTargets,
                                                        (ps, target) ->
                                                                engine(a, ps, detailContext)
                                                                        .detail(target));
                                        if (expansion.expanded) {
                                            video =
                                                    PanSearchSupport.applyPushExpansion(
                                                            video, id, expansion);
                                            expandedViaPush = true;
                                        }
                                    }
                                }
                                if (video == null) throw new IOException("来源没有返回影片详情");
                                timing.parsed = SystemClock.elapsedRealtime();
                                final Cms.Video resolvedVideo = video;
                                if ((resolvedVideo.id == null || resolvedVideo.id.trim().isEmpty())
                                        && id != null) {
                                    resolvedVideo.id = id.trim();
                                }
                                if (!timing.cached
                                        && !expandedViaPush
                                        && (site == null || !site.isNetdiskSite())
                                        && Cms.hasReadyLines(resolvedVideo)
                                        && !PanSearchSupport.isPlaceholderFailureDetail(
                                                resolvedVideo)
                                        && detailContext.matches(
                                                a.config, a.privateMode, a.engineEpoch)) {
                                    a.detailCache.put(key, raw);
                                    if (!a.privateMode) {
                                        writeDetailDiskCache(a, site, id, raw);
                                    }
                                }
                                a.ui.post(
                                        () -> {
                                            if (a.isFinishing()
                                                    || ticket != a.generation
                                                    || !detailContext.matches(
                                                            a.config, a.privateMode, a.engineEpoch))
                                                return;
                                            try {
                                                done.accept(resolvedVideo);
                                                a.root.postOnAnimation(timing::ready);
                                            } catch (Throwable error) {
                                                a.paragraph("详情数据无法显示，请返回后重试。");
                                            }
                                        });
                            } catch (Throwable error) {
                                if (Thread.currentThread().isInterrupted()) return;
                                a.ui.post(
                                        () -> {
                                            if (a.isFinishing()
                                                    || ticket != a.generation
                                                    || !detailContext.matches(
                                                            a.config, a.privateMode, a.engineEpoch))
                                                return;
                                            if (onError != null) {
                                                try {
                                                    onError.accept(error);
                                                    return;
                                                } catch (Throwable ignored) {
                                                }
                                            }
                                            View state = a.root.findViewWithTag("detail-loading");
                                            if (state instanceof TextView) {
                                                state.setVisibility(View.VISIBLE);
                                                ((TextView) state).setText(a.message(error));
                                            }
                                            LinearLayout target =
                                                    state != null
                                                                    && state.getParent()
                                                                            instanceof LinearLayout
                                                            ? (LinearLayout) state.getParent()
                                                            : a.body;
                                            a.addButton(
                                                    target, a.button("重试", "primary", a::refresh));
                                        });
                            }
                        });
        for (int i = a.pageRequests.size() - 1; i >= 0; i--) {
            if (a.pageRequests.get(i).isDone()) a.pageRequests.remove(i);
        }
        a.pageRequests.add(request);
    }

    static <T> void load(
            MainActivity a, String label, MainActivity.Work<T> task, MainActivity.Done<T> done) {
        final int ticket = a.generation;
        TextView loading = a.text(label, 17, MainActivity.MUTED);
        a.body.addView(loading);
        a.submitPage(
                () -> {
                    try {
                        T value = task.run();
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing() || ticket != a.generation) return;
                                    a.body.removeView(loading);
                                    try {
                                        done.accept(value);
                                    } catch (Throwable e) {
                                        a.notice("数据格式不符合此版本支持的格式。");
                                    }
                                });
                    } catch (Throwable e) {
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing() || ticket != a.generation) return;
                                    a.body.removeView(loading);
                                    a.paragraph(a.message(e));
                                    a.addButton(a.body, a.button("重试", "primary", a::refresh));
                                });
                    }
                });
    }

    static String message(Throwable e) {
        if (e == null) return "连接超时、来源不可达或数据格式不受支持。请检查配置与网络后重试。";
        String s = e.getMessage();
        if (e instanceof CspEngine.EngineException) return s;
        if (e instanceof com.pilipala.catpaw.CatPawHost.DrpySourceException
                && s != null
                && !s.isEmpty()) return s;
        if (e instanceof OutOfMemoryError) return "设备运行内存不足，已保护性中止加载。建议切换轻量片源。";
        if (e instanceof LinkageError) return "此片源扩展与当前电视系统版本不兼容，请切换其他片源。";
        Cms.NetworkFailureKind netKind = Cms.classifyNetworkFailure(e);
        if (netKind == Cms.NetworkFailureKind.DNS_NO_ADDRESS) {
            return "无法解析来源域名（DNS 无可用地址），请检查网络或切换其他来源。";
        }
        if (netKind == Cms.NetworkFailureKind.TLS_HOSTNAME_MISMATCH) {
            return "来源 HTTPS 证书与域名不匹配，已安全拒绝连接。";
        }
        if (netKind == Cms.NetworkFailureKind.TLS_CERT_TIME) {
            return "来源 HTTPS 证书已过期或设备时间不准确，请检查电视系统时间。";
        }
        if (netKind == Cms.NetworkFailureKind.TLS_CERT_CHAIN) {
            return "来源 HTTPS 证书链校验失败（证书不受信任），已拒绝连接。";
        }
        if (netKind == Cms.NetworkFailureKind.TLS_HANDSHAKE) {
            return "与来源建立 TLS 安全握手失败（协议不兼容或链路中断），请重试或切换其他来源。";
        }
        if (netKind == Cms.NetworkFailureKind.TCP_TIMEOUT) {
            return "来源连接或响应超时，请重试或切换其他来源。";
        }
        if (netKind == Cms.NetworkFailureKind.TCP_CONNECT) {
            return "无法建立来源 TCP 连接，请检查网络或切换其他来源。";
        }
        if (s != null
                && (s.startsWith("直播列表")
                        || s.startsWith("配置")
                        || s.startsWith("来源返回 HTTP")
                        || s.startsWith("来源没有")
                        || s.startsWith("来源重定向")
                        || s.startsWith("单页超过")
                        || s.startsWith("响应超过")
                        || s.startsWith("剧集返回")
                        || s.startsWith("媒体地址返回")
                        || s.startsWith("此剧集")
                        || s.startsWith("该网盘")
                        || s.startsWith("CatPaw "))) return s;
        return "连接超时、来源不可达或数据格式不受支持。请检查配置与网络后重试。";
    }

    static void learnTitles(MainActivity a, List<Cms.Video> videos) {
        if (a.privateMode || a.switchingPrivacy) return;
        if (a.phonetic == null || videos == null || videos.isEmpty()) return;
        for (Cms.Video video : videos)
            if (video.title != null && !video.title.isEmpty()) a.pendingTitles.add(video.title);
        while (a.pendingTitles.size() > 400)
            a.pendingTitles.remove(a.pendingTitles.iterator().next());
        a.ui.removeCallbacks(a.learnPendingTitles);
        a.ui.postDelayed(a.learnPendingTitles, 500);
    }

    static void learnPendingTitles(MainActivity a) {
        List<String> titles = new ArrayList<>(a.pendingTitles);
        a.pendingTitles.clear();
        final PhoneticSearchIndex index = a.phonetic;
        final android.content.SharedPreferences target = a.prefs;
        if (index == null || titles.isEmpty() || a.privateMode || a.switchingPrivacy) return;
        final TvSearchContext context = new TvSearchContext(a.config, a.privateMode, a.engineEpoch);
        a.phoneticWork.execute(
                () -> {
                    if (!context.matches(a.config, a.privateMode, a.engineEpoch)) return;
                    final PhoneticSearchIndex.PreparedTitles prepared = index.prepareTitles(titles);
                    if (!context.matches(a.config, a.privateMode, a.engineEpoch)) return;
                    // Commit on the UI thread with the space switch, not between worker checks.
                    // A stale worker may finish parsing, but cannot mutate an index or persist it.
                    a.ui.post(
                            () -> {
                                if (a.isDestroyed()
                                        || a.isFinishing()
                                        || a.switchingPrivacy
                                        || a.phonetic != index
                                        || !context.matches(a.config, a.privateMode, a.engineEpoch))
                                    return;
                                // Merge with the latest committed cache here. Multiple workers can
                                // finish
                                // before either UI commit; a worker's earlier snapshot would lose a
                                // batch.
                                LinkedHashSet<String> values = new LinkedHashSet<>();
                                try {
                                    org.json.JSONArray previous =
                                            new org.json.JSONArray(
                                                    target.getString(
                                                            Prefs.PHONETIC_PUBLIC_TITLES_V2, "[]"));
                                    for (int i = 0; i < previous.length(); i++)
                                        values.add(previous.optString(i));
                                } catch (Exception ignored) {
                                }
                                values.addAll(titles);
                                while (values.size() > 400) values.remove(values.iterator().next());
                                index.learnPrepared(prepared);
                                target.edit()
                                        .putString(
                                                Prefs.PHONETIC_PUBLIC_TITLES_V2,
                                                new org.json.JSONArray(values).toString())
                                        .apply();
                            });
                });
    }

    static void onActivityFocusChanged(MainActivity a, boolean focus) {
        if (a == null) return;
        if (!focus) {
            if (SystemClock.elapsedRealtime() - lastConfigActionAt < 15000) {
                pendingConfigRefreshOnFocus = true;
            }
            return;
        }
        if (pendingConfigRefreshOnFocus) {
            pendingConfigRefreshOnFocus = false;
            a.ui.postDelayed(() -> refreshCurrentConfigCategory(a, null), 250);
        }
    }

    static void refreshCurrentConfigCategory(MainActivity a, Cms.Site targetSite) {
        AccountPanel.notifyLiveRefreshIfShowing();
        if (a == null
                || a.isFinishing()
                || a.current == null
                || !a.current.home
                || a.config == null) return;
        String selKey = a.prefs.getString(Prefs.SELECTED_SITE, "");
        Cms.Site currentSite = null;
        for (Cms.Site s : a.config.sites) {
            if (s.key.equals(selKey)) {
                currentSite = s;
                break;
            }
        }
        if (currentSite == null || !isConfigOrNetdiskSite(currentSite)) return;
        if (targetSite != null
                && targetSite.key != null
                && !targetSite.key.equals(currentSite.key)) {
            return;
        }
        a.detailCache.clear();
        a.homeData.remove(currentSite.key);
        if (a.current.retainedHome != null) {
            a.current.retainedHome.reloadCurrentCategory();
        } else if (a.current.mobileHome != null && a.current.mobileHome.reloadCategory != null) {
            a.current.mobileHome.reloadCategory.run();
        }
    }

    static boolean isInternalActionCode(String s, String action) {
        if (s == null) return true;
        String trimmed = s.trim();
        if (trimmed.isEmpty()) return true;
        if (action != null && trimmed.equalsIgnoreCase(action.trim())) return true;
        return "LoginShow".equalsIgnoreCase(trimmed)
                || "pushCkShow".equalsIgnoreCase(trimmed)
                || "panSortShow".equalsIgnoreCase(trimmed)
                || "panSourceSortShow".equalsIgnoreCase(trimmed)
                || "null".equalsIgnoreCase(trimmed)
                || "{}".equals(trimmed)
                || "[]".equals(trimmed);
    }

    static void invokeConfigPlayerAction(MainActivity a, Cms.Site site, String flag, String id) {
        lastConfigActionAt = SystemClock.elapsedRealtime();
        pendingConfigRefreshOnFocus = false;
        CspEngine.syncAllPluginActivities(a);
        PluginDialogStyler.watch(a);
        final int ticket = a.generation;
        a.worker.execute(
                () -> {
                    try {
                        CspEngine.syncAllPluginActivities(a);
                        SourceEngine eng = a.engine(site);
                        if (a.isTvDevice()) {
                            try {
                                ensureProxy(a, a.config);
                                TvLanConfigBridge.arm(
                                        a.getApplication(),
                                        a.config,
                                        CspEngine::proxy,
                                        ProxyAddress.port,
                                        TvLanConfigBridge.DEFAULT_ARM_MS);
                            } catch (Throwable ignored) {
                            }
                        }
                        CspEngine.syncAllPluginActivities(a);
                        final String resp = eng.player(flag, id);
                        a.ui.post(
                                () -> {
                                    if (ticket != a.generation || a.isFinishing()) return;
                                    a.ui.postDelayed(
                                            () -> {
                                                if (a.isFinishing() || ticket != a.generation)
                                                    return;
                                                if (!a.hasWindowFocus()) {
                                                    pendingConfigRefreshOnFocus = true;
                                                } else {
                                                    refreshCurrentConfigCategory(a, site);
                                                }
                                            },
                                            550);
                                    if (resp == null || resp.trim().isEmpty()) return;
                                    try {
                                        org.json.JSONObject obj = new org.json.JSONObject(resp);
                                        if (handleStructuredActionJson(a, site, obj)) {
                                            return;
                                        }
                                        String msg =
                                                obj.optString("msg", obj.optString("message", ""));
                                        if (!msg.isEmpty() && !isInternalActionCode(msg, id)) {
                                            a.notice(msg);
                                        }
                                    } catch (Throwable ignored) {
                                    }
                                });
                    } catch (Throwable error) {
                        a.ui.post(
                                () -> {
                                    if (ticket == a.generation) a.notice(a.message(error));
                                });
                    }
                });
    }

    static void sourceAction(MainActivity a, Cms.Site site, String action) {
        sourceAction(a, site, action, false);
    }

    static void sourceAction(MainActivity a, Cms.Site site, String action, boolean preferDetail) {
        a.detailCache.clear();
        lastConfigActionAt = SystemClock.elapsedRealtime();
        pendingConfigRefreshOnFocus = false;
        CspEngine.syncAllPluginActivities(a);
        PluginDialogStyler.watch(a);
        final int ticket = a.generation;
        a.worker.execute(
                () -> {
                    try {
                        CspEngine.syncAllPluginActivities(a);
                        SourceEngine eng = a.engine(site);
                        if (a.isTvDevice()) {
                            try {
                                ensureProxy(a, a.config);
                                TvLanConfigBridge.arm(
                                        a.getApplication(),
                                        a.config,
                                        CspEngine::proxy,
                                        ProxyAddress.port,
                                        TvLanConfigBridge.DEFAULT_ARM_MS);
                            } catch (Throwable ignored) {
                            }
                        }
                        CspEngine.syncAllPluginActivities(a);
                        String actResp = null;
                        boolean detailFallback = false;
                        if (eng.supportsCustomAction()) {
                            try {
                                actResp = eng.action(action);
                            } catch (Throwable actionErr) {
                                if (preferDetail) {
                                    actResp = eng.detailAction(action);
                                    detailFallback = true;
                                } else {
                                    throw actionErr;
                                }
                            }
                            if (preferDetail
                                    && (actResp == null || actResp.trim().isEmpty())
                                    && !NetdiskQrBubble.isArmedOrShowing()) {
                                try {
                                    String alt = eng.detailAction(action);
                                    if (alt != null && !alt.trim().isEmpty()) {
                                        actResp = alt;
                                        detailFallback = true;
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                        } else {
                            actResp = eng.detailAction(action);
                            detailFallback = true;
                        }
                        final String response = actResp;
                        final boolean usedDetailFallback = detailFallback;
                        a.ui.post(
                                () -> {
                                    if (ticket != a.generation || a.isFinishing()) return;
                                    a.ui.postDelayed(
                                            () -> {
                                                if (a.isFinishing() || ticket != a.generation)
                                                    return;
                                                if (!a.hasWindowFocus()) {
                                                    pendingConfigRefreshOnFocus = true;
                                                } else {
                                                    AccountPanel.notifyLiveRefreshIfShowing();
                                                    if (usedDetailFallback) {
                                                        refreshCurrentConfigCategory(a, site);
                                                    }
                                                }
                                            },
                                            550);
                                    if (response == null || response.trim().isEmpty()) return;
                                    try {
                                        org.json.JSONObject result =
                                                new org.json.JSONObject(response);
                                        if (result.has("list")) {
                                            Cms.Listing list = Cms.listing(response);
                                            if (usedDetailFallback) {
                                                if (list.videos.size() == 1) {
                                                    Cms.Video v = list.videos.get(0);
                                                    Cms.Line pickedLine = null;
                                                    for (Cms.Line line : v.lines) {
                                                        if (line != null
                                                                && !line.episodes.isEmpty()) {
                                                            if ("Config"
                                                                    .equalsIgnoreCase(line.name)) {
                                                                pickedLine = line;
                                                                break;
                                                            }
                                                            if (pickedLine == null) {
                                                                pickedLine = line;
                                                            }
                                                        }
                                                    }
                                                    if (pickedLine != null) {
                                                        final Cms.Line activeLine = pickedLine;
                                                        if (activeLine.episodes.size() == 1) {
                                                            dispatchConfigEpisodeAction(
                                                                    a,
                                                                    site,
                                                                    activeLine.name,
                                                                    activeLine.episodes.get(0).url);
                                                        } else {
                                                            String[] epNames =
                                                                    new String
                                                                            [activeLine.episodes
                                                                                    .size()];
                                                            for (int i = 0;
                                                                    i < activeLine.episodes.size();
                                                                    i++) {
                                                                epNames[i] =
                                                                        activeLine.episodes.get(i)
                                                                                .name;
                                                            }
                                                            new AppDialog.Builder(a)
                                                                    .setTitle(
                                                                            v.title != null
                                                                                            && !v
                                                                                                    .title
                                                                                                    .isEmpty()
                                                                                    ? v.title
                                                                                    : site.name)
                                                                    .setItems(
                                                                            epNames,
                                                                            (d, idx) ->
                                                                                    dispatchConfigEpisodeAction(
                                                                                            a,
                                                                                            site,
                                                                                            activeLine
                                                                                                    .name,
                                                                                            activeLine
                                                                                                    .episodes
                                                                                                    .get(
                                                                                                            idx)
                                                                                                    .url))
                                                                    .setNegativeButton("关闭", null)
                                                                    .show();
                                                        }
                                                        return;
                                                    }
                                                    if (v.remarks != null
                                                            && !v.remarks.trim().isEmpty()
                                                            && !isInternalActionCode(
                                                                    v.remarks, action)) {
                                                        a.notice(
                                                                (v.title != null
                                                                                        && !v.title
                                                                                                .trim()
                                                                                                .isEmpty()
                                                                                ? v.title.trim()
                                                                                        + "："
                                                                                : "")
                                                                        + v.remarks.trim());
                                                    }
                                                }
                                                return;
                                            }
                                            if (list.videos.size() == 1
                                                    && (list.videos.get(0).title.contains("刷新配置中心")
                                                            || "配置中心"
                                                                    .equals(
                                                                            list.videos.get(0)
                                                                                    .remarks))) {
                                                return;
                                            }
                                            String[] titles = new String[list.videos.size()];
                                            for (int i = 0; i < list.videos.size(); i++)
                                                titles[i] = list.videos.get(i).title;
                                            new AppDialog.Builder(a)
                                                    .setTitle(site.name)
                                                    .setItems(
                                                            titles,
                                                            (dialog, index) ->
                                                                    a.openListing(
                                                                            site,
                                                                            list.videos.get(index)))
                                                    .setNegativeButton("关闭", null)
                                                    .show();
                                        } else if (handleStructuredActionJson(a, site, result)) {
                                            return;
                                        } else {
                                            String msg =
                                                    result.optString(
                                                            "msg", result.optString("message", ""));
                                            if (!msg.isEmpty()
                                                    && !isInternalActionCode(msg, action)) {
                                                a.notice(msg);
                                            } else if (!usedDetailFallback
                                                    && !isInternalActionCode(response, action)) {
                                                a.notice(response);
                                            }
                                        }
                                    } catch (Throwable ignored) {
                                        if (!usedDetailFallback
                                                && !isInternalActionCode(response, action)) {
                                            a.notice(response);
                                        }
                                    }
                                });
                    } catch (Throwable error) {
                        a.ui.post(
                                () -> {
                                    if (ticket == a.generation) a.notice(a.message(error));
                                });
                    }
                });
    }

    private static void dispatchConfigEpisodeAction(
            MainActivity a, Cms.Site site, String lineName, String rawEpUrl) {
        if (rawEpUrl == null || rawEpUrl.trim().isEmpty()) return;
        String ep = rawEpUrl.trim();
        if (ep.startsWith("action://")) {
            sourceAction(a, site, ep.substring("action://".length()), false);
            return;
        }
        if (ep.startsWith("{") && ep.endsWith("}")) {
            sourceAction(a, site, ep, false);
            return;
        }
        if (Cms.isHttp(ep) && a.isTvDevice()) {
            if (TvLanConfigBridge.isLocalProxyConfigUrl(ep)) {
                a.showLanProxyConfigQr(ep, site != null ? site.name : "配置中心");
                return;
            }
        }
        invokeConfigPlayerAction(a, site, lineName, ep);
    }

    static void showExternalWebUrlQrDialog(MainActivity a, String rawUrl, String dialogTitle) {
        if (a == null || a.isFinishing() || rawUrl == null || rawUrl.trim().isEmpty()) return;
        String cleanUrl = rawUrl.trim();
        if (TvLanConfigBridge.isLocalProxyConfigUrl(cleanUrl)) {
            a.showLanProxyConfigQr(cleanUrl, dialogTitle != null ? dialogTitle : "局域网扫码配置");
            return;
        }
        String title =
                dialogTitle != null && !dialogTitle.trim().isEmpty()
                        ? dialogTitle.trim()
                        : "手机扫码打开网页";
        android.widget.LinearLayout box = a.vertical();
        box.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        android.widget.TextView tipTv = a.text("电视端无内置外部浏览器，请用手机扫码打开以下网页完成操作：", 13f, 0xffd0d6e2);
        tipTv.setGravity(android.view.Gravity.CENTER);
        tipTv.setPadding(0, 0, 0, a.dp(10));
        box.addView(tipTv);
        android.widget.ImageView iv = new android.widget.ImageView(a);
        int sz = a.dp(a.isTvDevice() ? 176 : 196);
        iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        android.graphics.drawable.GradientDrawable frame =
                new android.graphics.drawable.GradientDrawable();
        frame.setColor(0xffffffff);
        frame.setCornerRadius(a.dp(14));
        iv.setBackground(frame);
        iv.setPadding(a.dp(8), a.dp(8), a.dp(8), a.dp(8));
        box.addView(iv, new android.widget.LinearLayout.LayoutParams(sz, sz));
        try {
            android.graphics.Bitmap bmp = TvQrInputHelper.renderQrBitmap(cleanUrl, sz);
            if (bmp != null) iv.setImageBitmap(bmp);
        } catch (Throwable ignored) {
        }
        android.widget.TextView urlTv = a.text(cleanUrl, 11.5f, MainActivity.MUTED);
        urlTv.setGravity(android.view.Gravity.CENTER);
        urlTv.setMaxLines(2);
        urlTv.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        urlTv.setPadding(0, a.dp(10), 0, 0);
        box.addView(urlTv);
        new AppDialog.Builder(a).setTitle(title).setView(box).setPositiveButton("关闭", null).show();
    }

    /**
     * Renders TVBox / FongMi / OK structured JSON action responses ({@code actionId}, {@code type}:
     * {@code input}, {@code edit}, {@code multiInput}, {@code multiInputX}, {@code menu}, {@code
     * select}, {@code list}, {@code msg}, {@code help}, {@code confirm}, {@code button}, {@code
     * qrcode}, {@code qr}, {@code url}, {@code webview}) inside a strictly bounded native {@link
     * AppDialog} instead of dumping raw JSON text.
     */
    static boolean isStructuredActionJson(org.json.JSONObject result) {
        if (result == null) return false;
        String type = result.optString("type", "").trim().toLowerCase(java.util.Locale.ROOT);
        if ("input".equals(type)
                || "edit".equals(type)
                || "multiinput".equals(type)
                || "multiinputx".equals(type)
                || "menu".equals(type)
                || "select".equals(type)
                || "list".equals(type)
                || "msg".equals(type)
                || "help".equals(type)
                || "confirm".equals(type)
                || "button".equals(type)
                || "qrcode".equals(type)
                || "qr".equals(type)
                || "webview".equals(type)
                || "url".equals(type)) {
            return true;
        }
        String rawUrl = result.optString("url", "").trim();
        if (!rawUrl.isEmpty() && rawUrl.contains("/proxy")) {
            return true;
        }
        return result.has("actionId")
                && (result.has("option")
                        || result.has("initValue")
                        || result.has("imageUrl")
                        || result.has("qrcode")
                        || result.has("button")
                        || result.has("buttons"));
    }

    static boolean handleStructuredActionJson(
            final MainActivity a, final Cms.Site site, final org.json.JSONObject result) {
        if (!isStructuredActionJson(result)) return false;
        final String actionId = result.optString("actionId", "").trim();
        final String type = result.optString("type", "").trim().toLowerCase(java.util.Locale.ROOT);
        final String title =
                !result.optString("title", "").trim().isEmpty()
                        ? result.optString("title", "").trim()
                        : (site != null ? site.name : "配置中心");
        final String msg = result.optString("msg", result.optString("tip", "")).trim();

        org.json.JSONArray btnArr = result.optJSONArray("button");
        if (btnArr == null) btnArr = result.optJSONArray("buttons");

        if ("msg".equals(type)
                || "help".equals(type)
                || "confirm".equals(type)
                || "button".equals(type)) {
            if (btnArr != null && btnArr.length() > 0) {
                final String[] labels = new String[btnArr.length()];
                final String[] actions = new String[btnArr.length()];
                final String[] urls = new String[btnArr.length()];
                for (int i = 0; i < btnArr.length(); i++) {
                    org.json.JSONObject bo = btnArr.optJSONObject(i);
                    if (bo != null) {
                        labels[i] =
                                bo.optString(
                                        "name", bo.optString("title", bo.optString("text", "操作")));
                        actions[i] =
                                bo.optString(
                                        "action", bo.optString("id", bo.optString("value", "")));
                        urls[i] = bo.optString("url", "");
                    } else {
                        labels[i] = btnArr.optString(i, "确定");
                        actions[i] = labels[i];
                        urls[i] = "";
                    }
                }
                new AppDialog.Builder(a)
                        .setTitle(title)
                        .setMessage(msg.isEmpty() ? null : msg)
                        .setItems(
                                labels,
                                (d, idx) -> {
                                    if (!urls[idx].trim().isEmpty()
                                            && Cms.isHttp(urls[idx].trim())) {
                                        showExternalWebUrlQrDialog(
                                                a, urls[idx].trim(), labels[idx]);
                                        return;
                                    }
                                    String picked = actions[idx];
                                    if (picked != null && picked.trim().startsWith("{")) {
                                        sourceAction(a, site, picked);
                                    } else if (!actionId.isEmpty()
                                            && picked != null
                                            && !picked.isEmpty()) {
                                        try {
                                            org.json.JSONObject payload = new org.json.JSONObject();
                                            payload.put("actionId", actionId);
                                            payload.put("value", picked);
                                            sourceAction(a, site, payload.toString());
                                        } catch (Exception ignored) {
                                        }
                                    } else if (picked != null && !picked.isEmpty()) {
                                        sourceAction(a, site, picked);
                                    }
                                })
                        .setNegativeButton("关闭", null)
                        .show();
                return true;
            }
            AppDialog.Builder b =
                    new AppDialog.Builder(a)
                            .setTitle(title)
                            .setMessage(msg.isEmpty() ? "操作已完成" : msg);
            if ("confirm".equals(type) && !actionId.isEmpty()) {
                b.setNegativeButton("取消", null)
                        .setPositiveButton(
                                "确定",
                                (d, w) -> {
                                    try {
                                        org.json.JSONObject payload = new org.json.JSONObject();
                                        payload.put("actionId", actionId);
                                        payload.put("value", "ok");
                                        sourceAction(a, site, payload.toString());
                                    } catch (Exception ignored) {
                                    }
                                });
            } else {
                b.setPositiveButton("知道了", null);
            }
            b.show();
            return true;
        }

        if ("webview".equals(type)
                || "url".equals(type)
                || (!"qrcode".equals(type)
                        && !"qr".equals(type)
                        && result.optString("imageUrl", "").trim().isEmpty()
                        && a.isTvDevice()
                        && TvLanConfigBridge.isLocalProxyConfigUrl(
                                result.optString("url", "").trim()))) {
            String targetUrl = result.optString("url", "").trim();
            if (a.isTvDevice() && TvLanConfigBridge.isLocalProxyConfigUrl(targetUrl)) {
                a.showLanProxyConfigQr(targetUrl, title);
                return true;
            }
            if (!targetUrl.isEmpty() && Cms.isHttp(targetUrl)) {
                showExternalWebUrlQrDialog(a, targetUrl, title);
                return true;
            }
            return false;
        }

        if ("qrcode".equals(type)
                || "qr".equals(type)
                || !result.optString("imageUrl", "").trim().isEmpty()
                || !result.optString("qrcode", "").trim().isEmpty()) {
            String qrImgUrl = result.optString("imageUrl", "").trim();
            String qrText = result.optString("url", result.optString("qrcode", "")).trim();
            if (a.isTvDevice()
                    && !qrText.isEmpty()
                    && TvLanConfigBridge.isLocalProxyConfigUrl(qrText)) {
                a.showLanProxyConfigQr(qrText, title);
                return true;
            }
            if (NetdiskQrBubble.tryShowForStructuredAction(a, site, title, msg, qrImgUrl, qrText)) {
                return true;
            }
            android.widget.LinearLayout box = a.vertical();
            box.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
            if (!msg.isEmpty()) {
                android.widget.TextView mt = a.text(msg, 13f, 0xffd0d6e2);
                mt.setGravity(android.view.Gravity.CENTER);
                mt.setPadding(0, 0, 0, a.dp(10));
                box.addView(mt);
            }
            android.widget.ImageView iv = new android.widget.ImageView(a);
            int sz = a.dp(a.isTvDevice() ? 164 : 188);
            iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            android.graphics.drawable.GradientDrawable frame =
                    new android.graphics.drawable.GradientDrawable();
            frame.setColor(0xffffffff);
            frame.setCornerRadius(a.dp(14));
            iv.setBackground(frame);
            iv.setPadding(a.dp(8), a.dp(8), a.dp(8), a.dp(8));
            box.addView(iv, new android.widget.LinearLayout.LayoutParams(sz, sz));
            if (!qrText.isEmpty()) {
                try {
                    android.graphics.Bitmap bmp = TvQrInputHelper.renderQrBitmap(qrText, sz);
                    if (bmp != null) iv.setImageBitmap(bmp);
                } catch (Exception ignored) {
                }
            } else if (!qrImgUrl.isEmpty()) {
                a.poster(qrImgUrl, iv);
            }
            new AppDialog.Builder(a)
                    .setTitle(title)
                    .setView(box)
                    .setPositiveButton("关闭", null)
                    .show();
            return true;
        }

        if ("menu".equals(type) || "select".equals(type) || "list".equals(type)) {
            org.json.JSONArray opts = result.optJSONArray("option");
            if (opts == null) opts = result.optJSONArray("options");
            if (opts == null) opts = result.optJSONArray("list");
            if (opts == null || opts.length() == 0) return false;
            final String[] labels = new String[opts.length()];
            final String[] values = new String[opts.length()];
            for (int i = 0; i < opts.length(); i++) {
                org.json.JSONObject o = opts.optJSONObject(i);
                if (o != null) {
                    labels[i] = o.optString("name", o.optString("title", o.optString("value", "")));
                    values[i] = o.optString("action", o.optString("value", labels[i]));
                } else {
                    labels[i] = opts.optString(i, "");
                    values[i] = labels[i];
                }
            }
            new AppDialog.Builder(a)
                    .setTitle(title)
                    .setMessage(msg.isEmpty() ? null : msg)
                    .setItems(
                            labels,
                            (d, idx) -> {
                                String picked = values[idx];
                                if (picked != null && picked.trim().startsWith("{")) {
                                    sourceAction(a, site, picked);
                                } else if (!actionId.isEmpty()) {
                                    try {
                                        org.json.JSONObject payload = new org.json.JSONObject();
                                        payload.put("actionId", actionId);
                                        payload.put("value", picked);
                                        sourceAction(a, site, payload.toString());
                                    } catch (Exception ignored) {
                                    }
                                } else if (picked != null && !picked.isEmpty()) {
                                    sourceAction(a, site, picked);
                                }
                            })
                    .setNegativeButton("取消", null)
                    .show();
            return true;
        }

        if ("multiinput".equals(type) || "multiinputx".equals(type)) {
            org.json.JSONArray opts = result.optJSONArray("option");
            if (opts == null || opts.length() == 0) return false;
            android.widget.LinearLayout form = a.vertical();
            final java.util.List<String> keys = new java.util.ArrayList<>();
            final java.util.List<android.widget.EditText> inputs = new java.util.ArrayList<>();
            for (int i = 0; i < opts.length(); i++) {
                org.json.JSONObject o = opts.optJSONObject(i);
                if (o == null) continue;
                String k = o.optString("id", o.optString("key", "field" + i));
                String lbl = o.optString("name", k);
                String val = o.optString("value", o.optString("initValue", ""));
                String hint = o.optString("tip", lbl);
                android.widget.TextView labelTv = a.text(lbl, 12.5f, MainActivity.MUTED);
                labelTv.setPadding(0, i > 0 ? a.dp(8) : 0, 0, a.dp(4));
                form.addView(labelTv);
                android.widget.EditText et = new android.widget.EditText(a);
                et.setText(val);
                et.setHint(hint);
                et.setTextColor(MainActivity.WHITE);
                et.setHintTextColor(0x88cbd5e1);
                et.setSingleLine(true);
                et.setPadding(a.dp(12), a.dp(9), a.dp(12), a.dp(9));
                android.graphics.drawable.GradientDrawable bg =
                        new android.graphics.drawable.GradientDrawable();
                bg.setColor(0x28ffffff);
                bg.setCornerRadius(a.dp(10));
                bg.setStroke(Math.max(1, a.dp(1)), 0x44ffffff);
                et.setBackground(bg);
                android.view.View wrapped = TvQrInputHelper.wrap(a, et, lbl);
                form.addView(wrapped, new android.widget.LinearLayout.LayoutParams(-1, -2));
                keys.add(k);
                inputs.add(et);
            }
            new AppDialog.Builder(a)
                    .setTitle(title)
                    .setMessage(msg.isEmpty() ? null : msg)
                    .setView(form)
                    .setNegativeButton("取消", null)
                    .setPositiveButton(
                            "确定",
                            (d, w) -> {
                                try {
                                    org.json.JSONObject payload = new org.json.JSONObject();
                                    if (!actionId.isEmpty()) payload.put("actionId", actionId);
                                    for (int i = 0; i < keys.size(); i++) {
                                        CharSequence cs = inputs.get(i).getText();
                                        payload.put(keys.get(i), cs == null ? "" : cs.toString());
                                    }
                                    sourceAction(a, site, payload.toString());
                                } catch (Exception ignored) {
                                }
                            })
                    .show();
            return true;
        }

        final String idKey = result.optString("id", "value");
        final String initVal = result.optString("initValue", result.optString("value", ""));
        final String tip = result.optString("tip", msg.isEmpty() ? "请输入内容" : msg);
        android.widget.LinearLayout form = a.vertical();
        android.widget.EditText et = new android.widget.EditText(a);
        et.setText(initVal);
        et.setHint(tip);
        et.setTextColor(MainActivity.WHITE);
        et.setHintTextColor(0x88cbd5e1);
        et.setSingleLine(false);
        et.setMaxLines(4);
        et.setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(10));
        android.graphics.drawable.GradientDrawable bg =
                new android.graphics.drawable.GradientDrawable();
        bg.setColor(0x28ffffff);
        bg.setCornerRadius(a.dp(12));
        bg.setStroke(Math.max(1, a.dp(1)), 0x44ffffff);
        et.setBackground(bg);
        form.addView(
                TvQrInputHelper.wrap(a, et, title),
                new android.widget.LinearLayout.LayoutParams(-1, -2));
        new AppDialog.Builder(a)
                .setTitle(title)
                .setMessage(msg.isEmpty() ? null : msg)
                .setView(form)
                .setNegativeButton("取消", null)
                .setPositiveButton(
                        "确定",
                        (d, w) -> {
                            try {
                                org.json.JSONObject payload = new org.json.JSONObject();
                                if (!actionId.isEmpty()) payload.put("actionId", actionId);
                                String val = et.getText() == null ? "" : et.getText().toString();
                                payload.put(idKey, val);
                                if (!"value".equals(idKey)) payload.put("value", val);
                                sourceAction(a, site, payload.toString());
                            } catch (Exception ignored) {
                            }
                        })
                .show();
        return true;
    }

    static boolean isStubDocumentPicker(String packageName, String className) {
        if (packageName == null || packageName.trim().isEmpty()) return true;
        String pkg = packageName.trim().toLowerCase(java.util.Locale.ROOT);
        String cls = className == null ? "" : className.trim().toLowerCase(java.util.Locale.ROOT);
        if (pkg.contains("frameworkpackagestubs")) return true;
        if (cls.contains("documentsstub") || cls.contains("stubactivity")) return true;
        return pkg.contains("stub") && cls.contains("stub");
    }

    private static boolean tryLaunchSystemDocumentPicker(
            MainActivity a, String action, int requestCode) {
        try {
            Intent intent = new Intent(action);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            if (requestCode == 41) intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            android.content.pm.ResolveInfo ri = a.getPackageManager().resolveActivity(intent, 0);
            if (ri == null
                    || ri.activityInfo == null
                    || isStubDocumentPicker(ri.activityInfo.packageName, ri.activityInfo.name)) {
                return false;
            }
            a.startActivityForResult(intent, requestCode);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    static void pickDocument(MainActivity a, int requestCode, String missingPickerNotice) {
        if (tryLaunchSystemDocumentPicker(a, Intent.ACTION_OPEN_DOCUMENT, requestCode)) {
            return;
        }
        if (requestCode == 41 || requestCode == 47) {
            if (tryLaunchSystemDocumentPicker(a, Intent.ACTION_GET_CONTENT, requestCode)) {
                return;
            }
            LocalConfigBrowser.open(a, requestCode == 47);
            return;
        }
        a.notice(missingPickerNotice);
    }

    static void addressImportDialog(MainActivity a) {
        String existingOrigin = a.prefs.getString(Prefs.ORIGIN, "");
        if (SubscriptionManager.isMergedOrigin(existingOrigin)) existingOrigin = "";
        AddressInput input =
                new AddressInput(a, "https://…/config.json（支持每行一个，多源自动分组）", existingOrigin, true);
        LinearLayout container = a.vertical();
        container.addView(input, new LinearLayout.LayoutParams(-1, -2));
        final android.widget.CheckBox appendCheck = new android.widget.CheckBox(a);
        boolean hasExisting =
                (a.config != null && !a.config.sites.isEmpty())
                        || (a.isTvDevice()
                                && !a.privateMode
                                && a.multiSourceStore != null
                                && !a.multiSourceStore.readState().subscriptions.isEmpty());
        if (hasExisting) {
            appendCheck.setText("追加到现有片源并按源自动分组（多源线路同时显示；取消勾选则替换）");
            appendCheck.setTextColor(MainActivity.WHITE);
            appendCheck.setTextSize(13f);
            appendCheck.setChecked(true);
            LinearLayout.LayoutParams chkLp = new LinearLayout.LayoutParams(-1, -2);
            chkLp.topMargin = a.dp(8);
            container.addView(appendCheck, chkLp);
        }
        AppDialog d =
                new AppDialog.Builder(a)
                        .setTitle("导入配置")
                        .setView(container)
                        .setNegativeButton("取消", null)
                        .setNeutralButton("选择本地文件", (x, y) -> a.pickConfig())
                        .setPositiveButton("导入地址", null)
                        .create();
        final String existingOriginFinal = existingOrigin;
        d.setOnShowListener(
                x ->
                        d.getButton(-1)
                                .setOnClickListener(
                                        view -> {
                                            String rawAddress = input.value();
                                            final List<SubscriptionManager.ImportSpec> specs;
                                            try {
                                                specs =
                                                        SubscriptionManager.parseImportSpecsStrict(
                                                                rawAddress);
                                            } catch (Exception err) {
                                                input.invalid(
                                                        err.getMessage() != null
                                                                ? err.getMessage()
                                                                : "请输入 HTTP(S) 配置地址");
                                                return;
                                            }
                                            boolean useTvMultiSource =
                                                    a.isTvDevice()
                                                            && !a.privateMode
                                                            && a.multiSourceStore != null
                                                            && a.multiSourceStore.readState()
                                                                    .initialized;
                                            boolean refreshingSameSingle =
                                                    !useTvMultiSource
                                                            && specs.size() == 1
                                                            && !existingOriginFinal.isEmpty()
                                                            && existingOriginFinal.equals(
                                                                    specs.get(0).url.trim());
                                            final boolean appendMerge =
                                                    hasExisting
                                                            && appendCheck.isChecked()
                                                            && !refreshingSameSingle;
                                            d.dismiss();
                                            if (specs.size() == 1
                                                    && !appendMerge
                                                    && !useTvMultiSource) {
                                                final String onlyUrl = specs.get(0).url;
                                                a.open(
                                                        new MainActivity.Screen(
                                                                () -> {
                                                                    a.renderPage(
                                                                            "正在导入",
                                                                            "IMPORT CONFIGURATION");
                                                                    a.load(
                                                                            "连接配置并读取来源…",
                                                                            () -> {
                                                                                String raw =
                                                                                        fetchImport(
                                                                                                a,
                                                                                                onlyUrl);
                                                                                return Cms
                                                                                        .parseConfig(
                                                                                                raw,
                                                                                                importOrigin(
                                                                                                        onlyUrl));
                                                                            },
                                                                            c ->
                                                                                    a.saveConfig(
                                                                                            c,
                                                                                            importOrigin(
                                                                                                    onlyUrl)));
                                                                }),
                                                        true);
                                                return;
                                            }
                                            final String pageTitle =
                                                    appendMerge ? "多源分组导入" : "导入并替换片源";
                                            final String pageSub =
                                                    appendMerge
                                                            ? "MULTI-SOURCE IMPORT"
                                                            : "IMPORT CONFIGURATION";
                                            a.open(
                                                    new MainActivity.Screen(
                                                            () -> {
                                                                a.renderPage(pageTitle, pageSub);
                                                                a.load(
                                                                        specs.size() == 1
                                                                                ? "连接配置并读取来源…"
                                                                                : ("正在读取 "
                                                                                        + specs
                                                                                                .size()
                                                                                        + " 个订阅源并自动分组…"),
                                                                        () ->
                                                                                fetchAndMergeImportSpecs(
                                                                                        a,
                                                                                        specs,
                                                                                        appendMerge),
                                                                        merged -> {
                                                                            a.saveConfig(
                                                                                    merged.config,
                                                                                    merged.origin);
                                                                            a.toast(
                                                                                    appendMerge
                                                                                            ? ("已导入 "
                                                                                                    + merged.sourceCount
                                                                                                    + " 个源并自动分组（共"
                                                                                                    + " "
                                                                                                    + merged
                                                                                                            .config
                                                                                                            .sites
                                                                                                            .size()
                                                                                                    + " 条线路）")
                                                                                            : ("已切换为新片源（共"
                                                                                                    + " "
                                                                                                    + merged
                                                                                                            .config
                                                                                                            .sites
                                                                                                            .size()
                                                                                                    + " 条线路，旧源已保留在管理订阅源）"));
                                                                        });
                                                            }),
                                                    true);
                                        }));
        d.show();
    }

    static String extractGroupRawJson(Cms.Config cfg, String groupName) {
        if (cfg == null || cfg.sites == null || cfg.sites.isEmpty()) return "";
        String target = groupName == null ? "" : groupName.trim();
        try {
            org.json.JSONArray arr = new org.json.JSONArray();
            for (Cms.Site s : cfg.sites) {
                if (s == null) continue;
                String g = SourcePicker.siteGroup(s);
                if (!target.isEmpty() && !target.equals(g)) continue;
                org.json.JSONObject obj =
                        new org.json.JSONObject()
                                .put("key", s.key)
                                .put("name", s.name)
                                .put("group", g)
                                .put("type", s.type)
                                .put("api", s.api)
                                .put("searchable", s.searchable ? 1 : 0);
                String jar =
                        s.jar != null && !s.jar.isEmpty()
                                ? s.jar
                                : (cfg.spider == null ? "" : cfg.spider);
                if (!jar.isEmpty()) obj.put("jar", jar);
                if (s.playUrl != null && !s.playUrl.isEmpty()) obj.put("playUrl", s.playUrl);
                if (s.ext != null) obj.put("ext", s.ext);
                arr.put(obj);
            }
            if (arr.length() == 0) return "";
            org.json.JSONObject root = new org.json.JSONObject().put("sites", arr);
            if (cfg.spider != null && !cfg.spider.isEmpty()) root.put("spider", cfg.spider);
            return root.toString();
        } catch (Exception ignored) {
            return "";
        }
    }

    /**
     * Fetches one or more subscription URLs (optionally appending onto the currently active
     * config), persists each individual HTTP subscription in {@link ConfigLibrary}, and merges all
     * bundles into an auto-grouped {@link Cms.Config}.
     */
    private static String injectPreservedDepots(
            String rawJson, org.json.JSONArray preserveDepots, String preserveWarehouseRoot) {
        if (rawJson == null || preserveDepots == null || preserveDepots.length() == 0) {
            return rawJson;
        }
        try {
            org.json.JSONObject obj = new org.json.JSONObject(Cms.withoutComments(rawJson));
            org.json.JSONArray existing = obj.optJSONArray(com.pilipala.source.Warehouse.DEPOTS);
            if (existing == null || existing.length() == 0) {
                org.json.JSONArray clean = new org.json.JSONArray();
                for (int i = 0; i < preserveDepots.length(); i++) {
                    org.json.JSONObject row = preserveDepots.optJSONObject(i);
                    if (row == null) continue;
                    String u = row.optString("url", "").trim();
                    if (u.isEmpty()) continue;
                    org.json.JSONObject copy = new org.json.JSONObject();
                    copy.put("name", row.optString("name", "子仓库 " + (i + 1)));
                    copy.put("url", u);
                    clean.put(copy);
                }
                if (clean.length() > 0) {
                    obj.put(com.pilipala.source.Warehouse.DEPOTS, clean);
                }
            }
            if (preserveWarehouseRoot != null
                    && !preserveWarehouseRoot.trim().isEmpty()
                    && obj.optString(com.pilipala.source.Warehouse.ROOT, "").trim().isEmpty()) {
                obj.put(com.pilipala.source.Warehouse.ROOT, preserveWarehouseRoot.trim());
            }
            return obj.toString();
        } catch (Throwable ignored) {
            return rawJson;
        }
    }

    static SubscriptionManager.MergedResult fetchAndMergeImportSpecs(
            MainActivity a, List<SubscriptionManager.ImportSpec> specs, boolean appendToExisting)
            throws Exception {
        return fetchAndMergeImportSpecs(a, specs, appendToExisting, null, "");
    }

    static SubscriptionManager.MergedResult fetchAndMergeImportSpecs(
            MainActivity a,
            List<SubscriptionManager.ImportSpec> specs,
            boolean appendToExisting,
            org.json.JSONArray preserveDepots,
            String preserveWarehouseRoot)
            throws Exception {
        if (specs == null || specs.isEmpty()) {
            throw new IOException("请至少提供一个有效的订阅地址");
        }
        ConfigLibrary library = new ConfigLibrary(a.configStore.directory);
        long now = System.currentTimeMillis();
        final class FetchedSpecOutcome {
            final SubscriptionManager.ImportSpec spec;
            Cms.Config parsed;
            String effectiveOrigin = "";
            String savedName = "";
            Exception error;

            FetchedSpecOutcome(SubscriptionManager.ImportSpec spec) {
                this.spec = spec;
            }
        }
        final List<FetchedSpecOutcome> fetchedOutcomes = new ArrayList<>(specs.size());
        if (specs.size() <= 1) {
            for (SubscriptionManager.ImportSpec spec : specs) {
                FetchedSpecOutcome o = new FetchedSpecOutcome(spec);
                try {
                    String origin = importOrigin(spec.url);
                    String fetched = fetchImport(a, spec.url);
                    o.parsed = Cms.parseConfig(fetched, origin);
                    o.effectiveOrigin =
                            !o.parsed.warehouse.isEmpty()
                                    ? o.parsed.warehouse
                                    : (!o.parsed.origin.isEmpty() ? o.parsed.origin : origin);
                    o.savedName = !spec.name.isEmpty() ? spec.name : configName(o.parsed);
                } catch (Exception err) {
                    o.error = err;
                }
                fetchedOutcomes.add(o);
            }
        } else {
            int poolSize = Math.min(6, specs.size());
            java.util.concurrent.ExecutorService batchPool =
                    java.util.concurrent.Executors.newFixedThreadPool(
                            poolSize,
                            r -> {
                                Thread t = new Thread(r, "batch-import-fetch");
                                t.setDaemon(true);
                                return t;
                            });
            try {
                List<Future<FetchedSpecOutcome>> futures = new ArrayList<>(specs.size());
                for (final SubscriptionManager.ImportSpec spec : specs) {
                    futures.add(
                            batchPool.submit(
                                    () -> {
                                        FetchedSpecOutcome o = new FetchedSpecOutcome(spec);
                                        try {
                                            String origin = importOrigin(spec.url);
                                            String fetched = fetchImport(a, spec.url);
                                            o.parsed = Cms.parseConfig(fetched, origin);
                                            o.effectiveOrigin =
                                                    !o.parsed.warehouse.isEmpty()
                                                            ? o.parsed.warehouse
                                                            : (!o.parsed.origin.isEmpty()
                                                                    ? o.parsed.origin
                                                                    : origin);
                                            o.savedName =
                                                    !spec.name.isEmpty()
                                                            ? spec.name
                                                            : configName(o.parsed);
                                        } catch (Exception err) {
                                            o.error = err;
                                        }
                                        return o;
                                    }));
                }
                for (int i = 0; i < futures.size(); i++) {
                    SubscriptionManager.ImportSpec spec = specs.get(i);
                    Future<FetchedSpecOutcome> f = futures.get(i);
                    FetchedSpecOutcome o = new FetchedSpecOutcome(spec);
                    try {
                        o = f.get(55L, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (Exception err) {
                        f.cancel(true);
                        o.error =
                                err instanceof java.util.concurrent.TimeoutException
                                        ? new IOException("读取子仓库超时 (20s): " + spec.url)
                                        : err;
                    }
                    fetchedOutcomes.add(o);
                }
            } finally {
                batchPool.shutdownNow();
            }
        }
        boolean useTvMultiSource =
                a.isTvDevice()
                        && !a.privateMode
                        && a.multiSourceStore != null
                        && a.multiSourceStore.readState().initialized;
        if (useTvMultiSource) {
            int succeeded = 0;
            Exception lastError = null;
            java.util.Set<String> importedSubIds = new java.util.LinkedHashSet<>();
            for (FetchedSpecOutcome o : fetchedOutcomes) {
                if (o.error != null || o.parsed == null) {
                    lastError = o.error;
                    AppLog.w(
                            "SourceController",
                            "Batch import source failed: " + o.spec.url,
                            o.error);
                    continue;
                }
                try {
                    String persistedRaw =
                            injectPreservedDepots(
                                    o.parsed.raw, preserveDepots, preserveWarehouseRoot);
                    TvMultiSourceStore.SubscriptionRecord rec =
                            a.multiSourceStore.registerSubscription(
                                    library,
                                    persistedRaw,
                                    o.effectiveOrigin,
                                    o.savedName,
                                    true,
                                    now);
                    if (rec != null && !rec.id.isEmpty()) importedSubIds.add(rec.id);
                    succeeded++;
                } catch (Exception err) {
                    lastError = err;
                    AppLog.w("SourceController", "Batch import source failed: " + o.spec.url, err);
                }
            }
            if (succeeded == 0) {
                if (lastError != null) throw lastError;
                throw new IOException("未能成功读取任何订阅源，请检查地址与网络");
            }
            if (!appendToExisting && !importedSubIds.isEmpty()) {
                a.multiSourceStore.enableOnlySubscriptions(importedSubIds);
            }
            TvMultiSourceStore.EffectiveBuild built =
                    a.multiSourceStore.buildEffectiveConfig(
                            library,
                            a.prefs.getString(Prefs.PREFERRED_SITE, ""),
                            (cfg, st) -> available(a, cfg, st));
            List<String> enabledNames = new ArrayList<String>();
            for (TvMultiSourceStore.SubscriptionRecord r :
                    a.multiSourceStore.readState().subscriptions) {
                if (r.enabled && r.name != null && !r.name.isEmpty()) enabledNames.add(r.name);
            }
            return new SubscriptionManager.MergedResult(
                    built.config,
                    built.config != null && built.config.raw != null ? built.config.raw : "",
                    built.effectiveOrigin,
                    enabledNames,
                    Math.max(1, built.enabledSubscriptionCount));
        }
        java.util.LinkedHashMap<String, SubscriptionManager.SourceBundle> ordered =
                new java.util.LinkedHashMap<String, SubscriptionManager.SourceBundle>();

        if (appendToExisting
                && a.config != null
                && a.config.raw != null
                && !a.config.raw.trim().isEmpty()) {
            List<SubscriptionManager.MultiSourceMeta> existingMeta =
                    SubscriptionManager.readMultiSourceMeta(a.config.raw);
            if (!existingMeta.isEmpty()) {
                java.util.Map<String, ConfigLibrary.Entry> byOrigin =
                        new java.util.HashMap<String, ConfigLibrary.Entry>();
                try {
                    for (ConfigLibrary.Entry e : library.entries()) {
                        if (e != null && e.origin != null && !e.origin.isEmpty()) {
                            byOrigin.put(e.origin.trim(), e);
                        }
                    }
                } catch (Exception ignored) {
                }
                for (SubscriptionManager.MultiSourceMeta m : existingMeta) {
                    ConfigLibrary.Entry saved = byOrigin.get(m.url);
                    String mapKey = m.url.isEmpty() ? ("existing:" + ordered.size()) : m.url;
                    if (saved != null) {
                        try {
                            String raw = library.raw(saved);
                            ordered.put(
                                    mapKey,
                                    new SubscriptionManager.SourceBundle(
                                            m.name, m.url, raw, saved.updated));
                            continue;
                        } catch (Exception ignored) {
                        }
                    }
                    // Fallback: preserve existing sites for this group directly from active config
                    // so local/unindexed subscription lines are never dropped when appending.
                    String synthRaw = extractGroupRawJson(a.config, m.name);
                    if (!synthRaw.isEmpty()) {
                        ordered.put(
                                mapKey,
                                new SubscriptionManager.SourceBundle(
                                        m.name, m.url, synthRaw, m.updated));
                    }
                }
            }
            if (ordered.isEmpty()) {
                String prevOrigin = a.configOrigin == null ? "" : a.configOrigin.trim();
                String prevName = configName(a.config);
                String mapKey = prevOrigin.isEmpty() ? "existing:0" : prevOrigin;
                ordered.put(
                        mapKey,
                        new SubscriptionManager.SourceBundle(
                                prevName, prevOrigin, a.config.raw, now));
            }
        }

        int succeeded = 0;
        Exception lastError = null;
        for (FetchedSpecOutcome o : fetchedOutcomes) {
            if (o.error != null || o.parsed == null) {
                lastError = o.error;
                AppLog.w("SourceController", "Batch import source failed: " + o.spec.url, o.error);
                continue;
            }
            try {
                Cms.Config parsed = o.parsed;
                String effectiveOrigin = o.effectiveOrigin;
                String savedName = o.savedName;
                if (Cms.isHttp(effectiveOrigin)) {
                    try {
                        library.remember(parsed.raw, effectiveOrigin, savedName, "", now);
                    } catch (Exception ignored) {
                    }
                }
                if (a.isTvDevice()
                        && !a.privateMode
                        && a.multiSourceStore != null
                        && a.multiSourceStore.readState().initialized) {
                    try {
                        a.multiSourceStore.registerSubscription(
                                library,
                                parsed.raw,
                                effectiveOrigin,
                                o.spec.name.isEmpty() ? savedName : o.spec.name,
                                true,
                                now);
                    } catch (Throwable ignored) {
                    }
                }
                String mapKey =
                        effectiveOrigin.isEmpty() ? ("spec:" + ordered.size()) : effectiveOrigin;
                ordered.put(
                        mapKey,
                        new SubscriptionManager.SourceBundle(
                                o.spec.name.isEmpty() ? savedName : o.spec.name,
                                effectiveOrigin,
                                parsed.raw,
                                now));
                succeeded++;
            } catch (Exception err) {
                lastError = err;
                AppLog.w("SourceController", "Batch import source failed: " + o.spec.url, err);
            }
        }
        if (succeeded == 0) {
            if (lastError != null) throw lastError;
            throw new IOException("未能成功读取任何订阅源，请检查地址与网络");
        }
        SubscriptionManager.MergedResult mergedResult =
                SubscriptionManager.mergeSources(
                        new ArrayList<SubscriptionManager.SourceBundle>(ordered.values()));
        if (preserveDepots != null
                && preserveDepots.length() > 0
                && mergedResult != null
                && mergedResult.config != null
                && (mergedResult.config.depots == null
                        || mergedResult.config.depots.length() == 0)) {
            String enrichedRaw =
                    injectPreservedDepots(
                            mergedResult.rawJson, preserveDepots, preserveWarehouseRoot);
            Cms.Config enrichedCfg = Cms.parseConfig(enrichedRaw, mergedResult.origin);
            return new SubscriptionManager.MergedResult(
                    enrichedCfg,
                    enrichedRaw,
                    mergedResult.origin,
                    mergedResult.groupNames,
                    mergedResult.sourceCount);
        }
        return mergedResult;
    }

    /**
     * Merges user-selected saved subscriptions from {@link ConfigLibrary} into auto-grouped tabs.
     */
    static void mergeSavedSubscriptions(
            final MainActivity a, final List<ConfigLibrary.Entry> chosen) {
        if (a == null || chosen == null || chosen.isEmpty()) return;
        final ConfigLibrary library = new ConfigLibrary(a.configStore.directory);
        a.toast("正在合并 " + chosen.size() + " 个订阅并自动分组…");
        a.worker.execute(
                () -> {
                    try {
                        List<SubscriptionManager.SourceBundle> bundles =
                                new ArrayList<SubscriptionManager.SourceBundle>();
                        for (ConfigLibrary.Entry entry : chosen) {
                            if (entry == null) continue;
                            String raw = library.raw(entry);
                            bundles.add(
                                    new SubscriptionManager.SourceBundle(
                                            entry.name, entry.origin, raw, entry.updated));
                        }
                        final SubscriptionManager.MergedResult merged =
                                SubscriptionManager.mergeSources(bundles);
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing() || a.isDestroyed()) return;
                                    try {
                                        saveConfig(a, merged.config, merged.origin);
                                        a.toast(
                                                "已合并 "
                                                        + merged.sourceCount
                                                        + " 个订阅并自动分组（共 "
                                                        + merged.config.sites.size()
                                                        + " 条线路）");
                                        SourcePicker.show(a);
                                    } catch (Exception err) {
                                        a.notice("合并保存失败：" + a.message(err));
                                    }
                                });
                    } catch (Exception err) {
                        a.ui.post(
                                () -> {
                                    if (!a.isFinishing()) {
                                        a.notice("合并订阅失败：" + a.message(err));
                                    }
                                });
                    }
                });
    }

    private static final java.util.concurrent.atomic.AtomicBoolean AUTO_UPDATE_RUNNING =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    static String subscriptionAutoUpdateSummary(MainActivity a) {
        if (a == null || a.prefs == null) return "每天自动检查并更新导入的 HTTP 订阅源";
        String lastStatus = a.prefs.getString(Prefs.SUBSCRIPTION_LAST_AUTO_STATUS, "");
        if (!lastStatus.isEmpty()) return lastStatus;
        long lastTs = a.prefs.getLong(Prefs.SUBSCRIPTION_LAST_AUTO_UPDATE, 0L);
        if (lastTs > 0L) {
            return "上次检查：" + formatShortTimestamp(lastTs) + " · 点击立即刷新全部订阅";
        }
        return "每天自动更新已导入的订阅源 · 点击立即刷新";
    }

    static String formatShortTimestamp(long epochMs) {
        if (epochMs <= 1L) return "";
        try {
            return new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.ROOT)
                    .format(new java.util.Date(epochMs));
        } catch (Throwable ignored) {
            return "";
        }
    }

    /**
     * Checks imported HTTP(S) subscriptions daily (every 24h) or on explicit manual request,
     * refreshes stale configs atomically without interrupting active video playback, and preserves
     * user site edits and multi-source groups.
     */
    static void runDailyAutoUpdateIfNeeded(final MainActivity a, final boolean force) {
        if (a == null
                || a.privateMode
                || a.prefs == null
                || a.configStore == null
                || a.isFinishing()
                || a.isDestroyed()) {
            return;
        }
        if (!force && !a.prefs.getBoolean(Prefs.SUBSCRIPTION_AUTO_UPDATE, true)) {
            return;
        }
        final long now = System.currentTimeMillis();
        if (!force) {
            long lastGlobal = a.prefs.getLong(Prefs.SUBSCRIPTION_LAST_AUTO_UPDATE, 0L);
            if (lastGlobal > 0L && !SubscriptionManager.isDueForDailyUpdate(lastGlobal, now)) {
                return;
            }
        }
        if (!AUTO_UPDATE_RUNNING.compareAndSet(false, true)) {
            if (force) a.toast("正在刷新订阅源，请稍候…");
            return;
        }
        if (force) {
            a.toast("正在检查并更新全部订阅源…");
        }
        final String snapshotOrigin = a.configOrigin == null ? "" : a.configOrigin;
        final String snapshotRaw = a.config != null && a.config.raw != null ? a.config.raw : "";
        final ConfigLibrary library = new ConfigLibrary(a.configStore.directory);
        a.worker.execute(
                () -> {
                    try {
                        if (a.isTvDevice()
                                && a.multiSourceStore != null
                                && a.multiSourceStore.readState().initialized) {
                            TvMultiSourceStore.State msSnap = a.multiSourceStore.readState();
                            int checked = 0;
                            int updated = 0;
                            int failed = 0;
                            for (TvMultiSourceStore.SubscriptionRecord sub : msSnap.subscriptions) {
                                if (!sub.enabled || sub.origin == null || !Cms.isHttp(sub.origin)) {
                                    continue;
                                }
                                if (!force
                                        && !SubscriptionManager.isDueForDailyUpdate(
                                                sub.lastUpdated, now)) {
                                    continue;
                                }
                                checked++;
                                try {
                                    boolean changed =
                                            a.multiSourceStore.refreshSingleSubscription(
                                                    library,
                                                    sub.id,
                                                    url -> fetchFreshImport(a, url),
                                                    now);
                                    if (changed) updated++;
                                    else {
                                        TvMultiSourceStore.SubscriptionRecord latest =
                                                a.multiSourceStore.readState().findById(sub.id);
                                        if (latest != null && !latest.lastError.isEmpty()) failed++;
                                    }
                                } catch (Throwable err) {
                                    failed++;
                                }
                            }
                            String stamp = formatShortTimestamp(now);
                            String statusText =
                                    checked == 0
                                            ? stamp + " · 暂无需要更新的已启用订阅"
                                            : (updated > 0
                                                    ? stamp + " · 已更新 " + updated + "/" + checked
                                                            + " 个已启用订阅"
                                                    : (failed == checked
                                                            ? stamp + " · 检查失败（保留上次可用配置）"
                                                            : stamp
                                                                    + " · 已检查 "
                                                                    + checked
                                                                    + " 个已启用订阅，均为最新"));
                            if (checked == 0 || failed < checked) {
                                a.prefs
                                        .edit()
                                        .putLong(Prefs.SUBSCRIPTION_LAST_AUTO_UPDATE, now)
                                        .putString(Prefs.SUBSCRIPTION_LAST_AUTO_STATUS, statusText)
                                        .apply();
                            } else {
                                a.prefs
                                        .edit()
                                        .putString(Prefs.SUBSCRIPTION_LAST_AUTO_STATUS, statusText)
                                        .apply();
                            }
                            if (updated > 0 || (force && checked > 0 && failed < checked)) {
                                purgeVolatileRefreshCaches(a);
                                CspEngine.invalidateHttpJarSelectorsForRefresh(a);
                                final long postRev = a.multiSourceStore.currentRevision();
                                final TvMultiSourceStore.EffectiveBuild freshBuild =
                                        a.multiSourceStore.buildEffectiveConfig(
                                                library,
                                                a.prefs.getString(Prefs.PREFERRED_SITE, ""),
                                                (cfg, site) -> available(a, cfg, site));
                                final int updCount = updated;
                                final String toastText =
                                        updCount > 0
                                                ? ((force ? "已刷新并更新 " : "已自动更新 ")
                                                        + updCount
                                                        + " 个已启用订阅")
                                                : statusText;
                                final Runnable applyFreshMulti =
                                        () -> {
                                            if (a.isFinishing()
                                                    || a.isDestroyed()
                                                    || freshBuild.stale
                                                    || a.multiSourceStore.currentRevision()
                                                            != postRev) {
                                                return;
                                            }
                                            a.applyMultiSourceEffectiveBuild(
                                                    freshBuild, false, 0, 0, toastText);
                                        };
                                a.ui.post(
                                        () -> {
                                            if (force) applyFreshMulti.run();
                                            else
                                                a.deferBackgroundHomeAction(
                                                        "daily_sub_ms", applyFreshMulti);
                                        });
                            } else if (force) {
                                final String finalStatus = statusText;
                                a.ui.post(
                                        () -> {
                                            if (!a.isFinishing()) a.toast(finalStatus);
                                        });
                            }
                            return;
                        }
                        final SubscriptionManager.RefreshSummary summary =
                                SubscriptionManager.refreshDueSubscriptions(
                                        library,
                                        snapshotOrigin,
                                        snapshotRaw,
                                        now,
                                        force,
                                        url -> fetchFreshImport(a, url));
                        String stamp = formatShortTimestamp(now);
                        String statusText;
                        if (summary.checkedCount == 0) {
                            statusText = stamp + " · 暂无需要更新的在线订阅";
                        } else if (summary.updatedCount > 0) {
                            statusText =
                                    stamp
                                            + " · 已更新 "
                                            + summary.updatedCount
                                            + "/"
                                            + summary.checkedCount
                                            + " 个订阅";
                        } else if (summary.failedCount == summary.checkedCount) {
                            statusText = stamp + " · 检查失败（请检查网络）";
                        } else {
                            statusText = stamp + " · 已检查 " + summary.checkedCount + " 个订阅，均为最新";
                        }
                        if (summary.checkedCount == 0
                                || summary.failedCount < summary.checkedCount) {
                            a.prefs
                                    .edit()
                                    .putLong(Prefs.SUBSCRIPTION_LAST_AUTO_UPDATE, now)
                                    .putString(Prefs.SUBSCRIPTION_LAST_AUTO_STATUS, statusText)
                                    .apply();
                        } else {
                            a.prefs
                                    .edit()
                                    .putString(Prefs.SUBSCRIPTION_LAST_AUTO_STATUS, statusText)
                                    .apply();
                        }

                        if (summary.activeChanged && !summary.updatedActiveRaw.isEmpty()) {
                            purgeVolatileRefreshCaches(a);
                            CspEngine.invalidateHttpJarSelectorsForRefresh(a);
                            final Cms.Config fresh =
                                    Cms.parseFreshConfig(
                                            summary.updatedActiveRaw, summary.updatedActiveOrigin);
                            a.configStore.write(fresh.raw);
                            final Runnable applyFreshSingle =
                                    () -> {
                                        if (a.isFinishing() || a.isDestroyed()) return;
                                        boolean playingNow =
                                                a.player != null
                                                        || (a.current != null && a.current.player);
                                        boolean searchingOrConfiguring =
                                                a.searchScreen != null
                                                        || (a.accountDialog != null
                                                                && a.accountDialog.isShowing());
                                        if (!playingNow && !searchingOrConfiguring) {
                                            SourcePicker.applyEdits(
                                                    a, fresh, summary.updatedActiveOrigin);
                                            boolean siteInvalidated = false;
                                            if (a.current != null
                                                    && a.current.home
                                                    && a.current.retainedHome != null
                                                    && a.current.retainedHome.site != null) {
                                                String activeKey = a.current.retainedHome.site.key;
                                                Cms.Site match = null;
                                                for (Cms.Site candidate : fresh.sites) {
                                                    if (activeKey.equals(candidate.key)) {
                                                        match = candidate;
                                                        break;
                                                    }
                                                }
                                                siteInvalidated =
                                                        match == null
                                                                || !available(a, fresh, match);
                                            }
                                            closeEngines(a);
                                            for (MainActivity.Screen s : a.back) {
                                                if (s != null) {
                                                    s.retainedHome = null;
                                                    s.retainedSearch = null;
                                                }
                                            }
                                            a.config = fresh;
                                            a.configOrigin = summary.updatedActiveOrigin;
                                            if (a.current != null && a.current.home) {
                                                if (force) {
                                                    a.current.retainedHome = null;
                                                    a.refresh();
                                                } else {
                                                    a.applyBackgroundHomeDataSync(
                                                            "daily_sub", siteInvalidated);
                                                }
                                            } else if (force
                                                    && a.current != null
                                                    && !a.current.player) {
                                                a.refresh();
                                            }
                                            a.toast(
                                                    (force ? "已刷新并更新 " : "已自动更新 ")
                                                            + summary.updatedCount
                                                            + " 个订阅源");
                                        } else {
                                            AppLog.i(
                                                    "SourceController",
                                                    "Daily subscription update saved; deferring"
                                                            + " live reload during active"
                                                            + " playback/search");
                                        }
                                    };
                            a.ui.post(
                                    () -> {
                                        if (force) applyFreshSingle.run();
                                        else
                                            a.deferBackgroundHomeAction(
                                                    "daily_sub", applyFreshSingle);
                                    });
                        } else if (force) {
                            final boolean refreshedPlugins =
                                    summary.checkedCount > 0
                                            && summary.failedCount < summary.checkedCount;
                            if (refreshedPlugins) {
                                purgeVolatileRefreshCaches(a);
                                CspEngine.invalidateHttpJarSelectorsForRefresh(a);
                            }
                            final String msg =
                                    summary.checkedCount == 0
                                            ? "当前没有可在线刷新的 HTTP 订阅源"
                                            : summary.updatedCount > 0
                                                    ? ("已更新 " + summary.updatedCount + " 个订阅源")
                                                    : summary.failedCount == summary.checkedCount
                                                            ? "订阅刷新失败，原配置已保留"
                                                            : "已刷新全部订阅源与脚本缓存（共检查 "
                                                                    + summary.checkedCount
                                                                    + " 个）";
                            a.ui.post(
                                    () -> {
                                        if (!a.isFinishing()) {
                                            boolean playingNow =
                                                    a.player != null
                                                            || (a.current != null
                                                                    && a.current.player);
                                            if (refreshedPlugins && !playingNow) {
                                                closeEngines(a);
                                                for (MainActivity.Screen s : a.back) {
                                                    if (s != null) {
                                                        s.retainedHome = null;
                                                        s.retainedSearch = null;
                                                    }
                                                }
                                                if (a.current != null && a.current.home) {
                                                    a.current.retainedHome = null;
                                                }
                                            }
                                            a.toast(msg);
                                            if (a.current != null && !a.current.player) {
                                                a.refresh();
                                            }
                                        }
                                    });
                        }
                    } catch (Throwable err) {
                        AppLog.w("SourceController", "Subscription auto-update failed", err);
                        if (force) {
                            a.ui.post(
                                    () -> {
                                        if (!a.isFinishing()) {
                                            a.toast("订阅刷新失败：" + a.message(err));
                                        }
                                    });
                        }
                    } finally {
                        AUTO_UPDATE_RUNNING.set(false);
                    }
                });
    }

    static void onActivityResult(MainActivity a, int request, int result, Intent data) {
        if (UpdateScreen.isInstallRequestCode(request)) {
            UpdateScreen.result(a, request, result);
            return;
        }
        if (request == LocalDriveScanner.REQ_LOCAL_DRIVE_TREE) {
            if (result == Activity.RESULT_OK && data != null && data.getData() != null) {
                TvLocalDriveScreen.onTreeSelected(a, data);
            }
            return;
        }
        if (request >= 44 && request <= 46) {
            if (result == Activity.RESULT_OK && data != null && data.getData() != null)
                SettingsScreen.result(a, request, data.getData());
            return;
        }
        if (request == 43
                && result == Activity.RESULT_OK
                && data != null
                && data.getData() != null) {
            final PlaybackControls controls = a.playbackControls;
            if (controls != null) {
                Uri file = data.getData();
                a.worker.execute(
                        () -> {
                            try (InputStream in = a.getContentResolver().openInputStream(file)) {
                                String text = LocalProxy.decodeDanmakuResponseStream(in, "");
                                a.ui.post(
                                        () -> {
                                            if (controls == a.playbackControls) {
                                                controls.loadLocalDanmakuText(text);
                                            }
                                        });
                            } catch (Throwable error) {
                                AppLog.w("SourceController", "load danmaku file failed", error);
                                a.ui.post(
                                        () ->
                                                a.notice(
                                                        error instanceof OutOfMemoryError
                                                                ? "弹幕文件过大，内存不足无法读取。"
                                                                : "弹幕文件无法读取。"));
                            }
                        });
            }
            return;
        }
        if (request == 42
                && result == Activity.RESULT_OK
                && data != null
                && data.getData() != null) {
            Uri subtitle = data.getData();
            if (a.player != null && a.prepared) {
                String name = "外挂字幕";
                try (android.database.Cursor cursor =
                        a.getContentResolver()
                                .query(
                                        subtitle,
                                        new String[] {
                                            android.provider.OpenableColumns.DISPLAY_NAME
                                        },
                                        null,
                                        null,
                                        null)) {
                    if (cursor != null && cursor.moveToFirst()) name = cursor.getString(0);
                } catch (Exception ignored) {
                }
                try {
                    a.player.addExternalSubtitle(
                            subtitle, name, MediaOptions.subtitleMime(name, ""));
                    a.toast("已导入字幕");
                } catch (Exception error) {
                    AppLog.w("SourceController", "load subtitle file failed", error);
                    a.notice("字幕无法读取，请选择 SRT、VTT、ASS 或 TTML 文件。");
                }
            }
            return;
        }
        if ((request == 41 || request == 47) && result == Activity.RESULT_OK && data != null) {
            TvLocalSourceImporter.importSelection(a, data, request == 47);
        }
    }

    static void pickLiveSource(MainActivity a) {
        pickDocument(a, 47, "这台设备没有文件选择器，请使用网址或剪贴板导入直播源。");
    }

    static void upsertCustomLiveSource(MainActivity a, String name, String url) {
        upsertCustomLiveSource(a, name, url, "");
    }

    static void upsertCustomLiveSource(MainActivity a, String name, String url, String userAgent) {
        if (a == null || a.prefs == null || url == null || url.trim().isEmpty()) return;
        java.util.List<LiveQualityPolicy.CustomLiveSource> list =
                LiveQualityPolicy.parseCustomSources(
                        a.prefs.getString(Prefs.LIVE_SOURCES_JSON, ""),
                        a.prefs.getString(Prefs.LIVE_URL, ""),
                        a.prefs.getString(Prefs.LIVE_NAME, ""));
        String[] split = LiveQualityPolicy.splitLiveUrlAndInlineUa(url);
        String cleanUrl = split[0];
        String effUa =
                LiveQualityPolicy.sanitizeCustomUserAgent(
                        (userAgent == null || userAgent.trim().isEmpty()) ? split[1] : userAgent);
        String cleanName = name == null || name.trim().isEmpty() ? "自定义直播源" : name.trim();
        java.util.List<LiveQualityPolicy.CustomLiveSource> updated = new java.util.ArrayList<>();
        for (LiveQualityPolicy.CustomLiveSource item : list) {
            if (item.url.equals(cleanUrl) && effUa.isEmpty() && !item.userAgent.isEmpty()) {
                effUa = item.userAgent;
            }
        }
        updated.add(new LiveQualityPolicy.CustomLiveSource(cleanName, cleanUrl, effUa));
        for (LiveQualityPolicy.CustomLiveSource item : list) {
            if (!item.url.equals(cleanUrl) && updated.size() < 16) {
                updated.add(item);
            }
        }
        a.prefs
                .edit()
                .putString(Prefs.LIVE_SOURCES_JSON, LiveQualityPolicy.encodeCustomSources(updated))
                .putString(Prefs.LIVE_URL, updated.get(0).url)
                .putString(Prefs.LIVE_NAME, updated.get(0).name)
                .apply();
        LiveController.clearCatalogCache();
    }

    static void showUdpxyDialog(MainActivity a) {
        LinearLayout panel = a.vertical();
        if (!a.isTvDevice()) panel.setPadding(a.dp(4), a.dp(6), a.dp(4), a.dp(4));
        TextView tip =
                a.text(
                        "填写路由器或 NAS 上的 udpxy / rtp2httpd 单播代理根地址后，列表中 rtp:// 与 udp:// 运营商高清组播源将自动转为"
                                + " HTTP 单播播放：",
                        13,
                        MainActivity.MUTED);
        panel.addView(tip);
        a.gap(panel, 10);
        final android.widget.EditText input = new android.widget.EditText(a);
        input.setSingleLine(true);
        input.setHint("例如 http://…:4022（路由器局域网地址:端口）");
        input.setHintTextColor(0xff6b7280);
        input.setTextColor(MainActivity.WHITE);
        input.setTextSize(14);
        input.setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(10));
        input.setBackground(a.bg(0xff1e2623, 12));
        String current = a.prefs.getString(Prefs.LIVE_UDPXY_URL, "");
        if (!current.isEmpty()) {
            input.setText(current);
            input.setSelection(current.length());
        }
        panel.addView(
                TvQrInputHelper.wrap(a, input, "组播网关地址"), new LinearLayout.LayoutParams(-1, -2));
        AppDialog.Builder builder =
                new AppDialog.Builder(a)
                        .live()
                        .setTitle("组播转单播网关 (udpxy)")
                        .setView(panel)
                        .setNegativeButton("取消", null)
                        .setPositiveButton(
                                "保存",
                                (d, w) -> {
                                    String raw = input.getText().toString().trim();
                                    try {
                                        String norm = LiveQualityPolicy.normalizeUdpxyBase(raw);
                                        a.prefs
                                                .edit()
                                                .putString(Prefs.LIVE_UDPXY_URL, norm)
                                                .apply();
                                        LiveController.clearCatalogCache();
                                        a.toast(norm.isEmpty() ? "已关闭 udpxy 组播重写" : "已保存组播网关");
                                        if (!a.isTvDevice()) MobileShell.show(a);
                                        else a.refresh();
                                    } catch (Exception ex) {
                                        a.toast(a.isTvDevice() ? "地址无效，请检查后重试" : a.message(ex));
                                    }
                                });
        if (!current.isEmpty()) {
            builder.setNeutralButton(
                    "清除网关",
                    (d, w) -> {
                        a.prefs.edit().remove(Prefs.LIVE_UDPXY_URL).apply();
                        LiveController.clearCatalogCache();
                        a.toast("已清除 udpxy 组播网关");
                        if (!a.isTvDevice()) MobileShell.show(a);
                        else a.refresh();
                    });
        }
        builder.show();
    }

    static void showEpgDialog(MainActivity a) {
        LinearLayout panel = a.vertical();
        if (!a.isTvDevice()) panel.setPadding(a.dp(4), a.dp(6), a.dp(4), a.dp(4));
        TextView tip =
                a.text(
                        "填写自定义节目单地址（支持 XMLTV .xml / .xml.gz / .zip 及 DIYP 接口"
                                + " ?ch={name}&date={date}，留空自动读取订阅声明）：",
                        13,
                        MainActivity.MUTED);
        panel.addView(tip);
        a.gap(panel, 10);
        final android.widget.EditText input = new android.widget.EditText(a);
        input.setSingleLine(true);
        input.setHint("例如 https://…/epg.xml.gz 或 https://…/?ch={name}&date={date}");
        input.setHintTextColor(0xff6b7280);
        input.setTextColor(MainActivity.WHITE);
        input.setTextSize(14);
        input.setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(10));
        input.setBackground(a.bg(0xff1e2623, 12));
        String current = a.prefs.getString(Prefs.LIVE_EPG_URL, "");
        if (!current.isEmpty()) {
            input.setText(current);
            input.setSelection(current.length());
        }
        panel.addView(
                TvQrInputHelper.wrap(a, input, "EPG 节目单地址"), new LinearLayout.LayoutParams(-1, -2));
        AppDialog.Builder builder =
                new AppDialog.Builder(a)
                        .live()
                        .setTitle("自定义节目单 (EPG)")
                        .setView(panel)
                        .setNegativeButton("取消", null)
                        .setPositiveButton(
                                "保存",
                                (d, w) -> {
                                    String raw = input.getText().toString().trim();
                                    if (raw.isEmpty()) {
                                        a.prefs.edit().remove(Prefs.LIVE_EPG_URL).apply();
                                        LiveController.clearCatalogCache();
                                        a.toast("已恢复使用列表自带 EPG");
                                    } else if (!Cms.isHttp(raw.split("[,\\s]+")[0].trim())) {
                                        a.toast("请输入有效的 HTTP(S) 节目单地址");
                                        return;
                                    } else {
                                        try {
                                            String norm =
                                                    LiveEpgService.normalizeEpgUrlForStorage(raw);
                                            a.prefs
                                                    .edit()
                                                    .putString(Prefs.LIVE_EPG_URL, norm)
                                                    .apply();
                                            LiveController.clearCatalogCache();
                                            a.toast("已保存 EPG 节目单地址");
                                        } catch (Exception ex) {
                                            a.toast(a.isTvDevice() ? "地址无效，请检查后重试" : a.message(ex));
                                            return;
                                        }
                                    }
                                    if (!a.isTvDevice()) MobileShell.show(a);
                                    else a.refresh();
                                });
        if (!current.isEmpty()) {
            builder.setNeutralButton(
                    "清除",
                    (d, w) -> {
                        a.prefs.edit().remove(Prefs.LIVE_EPG_URL).apply();
                        LiveController.clearCatalogCache();
                        a.toast("已清除自定义 EPG");
                        if (!a.isTvDevice()) MobileShell.show(a);
                        else a.refresh();
                    });
        }
        builder.show();
    }

    private static android.view.View liveDialogAction(
            MainActivity a, String label, boolean primary, Runnable onClick) {
        if (a.isTvDevice()) {
            android.widget.Button b = a.navButton(label, null, onClick);
            b.setGravity(android.view.Gravity.CENTER);
            return b;
        }
        TextView btn = a.text(label, 13, android.graphics.Color.WHITE);
        if (primary) btn.setTypeface(null, android.graphics.Typeface.BOLD);
        btn.setGravity(android.view.Gravity.CENTER);
        btn.setPadding(a.dp(14), a.dp(11), a.dp(14), a.dp(11));
        btn.setBackground(a.bg(primary ? 0xff0a84ff : 0xff1e2623, 999));
        MobileDetailScreen.bindTouchFeedback(btn);
        btn.setOnClickListener(v -> onClick.run());
        return btn;
    }

    static void showLiveImportDialog(MainActivity a) {
        LinearLayout panel = a.vertical();
        if (!a.isTvDevice()) panel.setPadding(a.dp(4), a.dp(6), a.dp(4), a.dp(4));

        java.util.List<LiveQualityPolicy.CustomLiveSource> savedList =
                LiveQualityPolicy.parseCustomSources(
                        a.prefs.getString(Prefs.LIVE_SOURCES_JSON, ""),
                        a.prefs.getString(Prefs.LIVE_URL, ""),
                        a.prefs.getString(Prefs.LIVE_NAME, ""));
        TextView tip =
                a.text(
                        a.isTvDevice()
                                ? "支持叠加导入多份 M3U / TXT (#genre#) / JSON"
                                        + " 直播源；点击右侧二维码图标，手机扫码即可输入网址或直接上传文件："
                                : "支持叠加导入多份 M3U / TXT (#genre#) / JSON 高清直播源（如 IPv6"
                                        + " 源、组播源），同名频道将自动合并优选：",
                        13,
                        MainActivity.MUTED);
        panel.addView(tip);
        if (!savedList.isEmpty()) {
            a.gap(panel, 6);
            StringBuilder summary =
                    new StringBuilder("已添加自定义源（").append(savedList.size()).append("）：");
            for (int i = 0; i < Math.min(3, savedList.size()); i++) {
                if (i > 0) summary.append(" · ");
                summary.append(
                        TvLiveGuideLayout.safeName(savedList.get(i).name, "自定义源 " + (i + 1)));
            }
            if (savedList.size() > 3) summary.append(" …");
            panel.addView(a.text(summary.toString(), 12, 0xff60a5fa));
        }
        a.gap(panel, 10);

        final AppDialog[] holder = new AppDialog[1];
        final android.widget.EditText input = new android.widget.EditText(a);
        input.setHint("https://…/ipv6.m3u 或 #EXTM3U…（添加新直播源）");
        input.setHintTextColor(0xff6b7280);
        input.setTextColor(MainActivity.WHITE);
        input.setTextSize(14);
        input.setMaxLines(4);
        input.setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(10));
        input.setBackground(a.bg(0xff1e2623, 12));
        panel.addView(
                TvQrInputHelper.wrapWithFileUpload(
                        a,
                        input,
                        "直播源网址或文件",
                        true,
                        ".txt,.json,.m3u,.m3u8",
                        "支持选择手机本地 TXT / JSON / M3U / M3U8 直播源文件直接导入电视（最大 8MB）",
                        (fileName, data) -> importLiveFileBytesSync(a, fileName, data),
                        () -> {
                            if (holder[0] != null) holder[0].dismiss();
                        }),
                new LinearLayout.LayoutParams(-1, -2));
        a.gap(panel, 12);

        if (!a.isTvDevice()) {
            panel.addView(
                    liveDialogAction(
                            a,
                            "📋 从剪贴板一键粘贴添加直播源",
                            true,
                            () -> {
                                if (holder[0] != null) holder[0].dismiss();
                                android.content.ClipboardManager cm =
                                        (android.content.ClipboardManager)
                                                a.getSystemService(
                                                        android.content.Context.CLIPBOARD_SERVICE);
                                String clipText = "";
                                if (cm != null
                                        && cm.hasPrimaryClip()
                                        && cm.getPrimaryClip() != null) {
                                    android.content.ClipData clip = cm.getPrimaryClip();
                                    if (clip.getItemCount() > 0
                                            && clip.getItemAt(0).getText() != null) {
                                        clipText = clip.getItemAt(0).getText().toString().trim();
                                    }
                                }
                                if (clipText.isEmpty()) {
                                    a.toast("剪贴板为空，请先复制直播源网址或内容");
                                    return;
                                }
                                importLiveTextOrUrl(a, clipText);
                            }),
                    new LinearLayout.LayoutParams(-1, -2));
            a.gap(panel, 8);
        }

        if (a.isTvDevice() && !a.privateMode) {
            panel.addView(
                    liveDialogAction(
                            a,
                            "📱 微信扫码管理直播源与排台（推荐 · 关码不断联）",
                            true,
                            () -> {
                                if (holder[0] != null) holder[0].dismiss();
                                TvRemoteConfigDialog.show(a, "live", a::refresh);
                            }),
                    new LinearLayout.LayoutParams(-1, -2));
            a.gap(panel, 8);
        }

        panel.addView(
                liveDialogAction(
                        a,
                        "选择本地直播源文件",
                        false,
                        () -> {
                            if (holder[0] != null) holder[0].dismiss();
                            pickLiveSource(a);
                        }),
                new LinearLayout.LayoutParams(-1, -2));
        a.gap(panel, 8);

        String udpxyCur = a.prefs.getString(Prefs.LIVE_UDPXY_URL, "");
        panel.addView(
                liveDialogAction(
                        a,
                        udpxyCur.isEmpty() ? "配置组播网关" : "组播网关 · 已配置",
                        false,
                        () -> {
                            if (holder[0] != null) holder[0].dismiss();
                            showUdpxyDialog(a);
                        }),
                new LinearLayout.LayoutParams(-1, -2));
        a.gap(panel, 8);

        if (a.config != null) {
            panel.addView(
                    liveDialogAction(
                            a,
                            "订阅自带直播源 · 启用或停用",
                            false,
                            () ->
                                    TvLiveSourceManager.showSubscriptions(
                                            a,
                                            () -> {
                                                if (holder[0] != null) holder[0].dismiss();
                                                a.refresh();
                                            })),
                    new LinearLayout.LayoutParams(-1, -2));
            a.gap(panel, 8);
        }
        String epgCur = a.prefs.getString(Prefs.LIVE_EPG_URL, "");
        panel.addView(
                liveDialogAction(
                        a,
                        epgCur.isEmpty() ? "配置 XMLTV 节目单" : "节目单 · 已配置",
                        false,
                        () -> {
                            if (holder[0] != null) holder[0].dismiss();
                            showEpgDialog(a);
                        }),
                new LinearLayout.LayoutParams(-1, -2));

        AppDialog.Builder builder =
                new AppDialog.Builder(a)
                        .live()
                        .setTitle("导入或管理直播源")
                        .setView(panel)
                        .setNegativeButton("取消", null)
                        .setPositiveButton(
                                "添加输入内容",
                                (d, w) -> {
                                    String raw = input.getText().toString().trim();
                                    if (raw.isEmpty()) {
                                        a.toast("请输入直播源网址或内容");
                                        return;
                                    }
                                    importLiveTextOrUrl(a, raw);
                                });
        if (!savedList.isEmpty()) {
            builder.setNeutralButton(
                    "管理 (" + savedList.size() + ")",
                    (d, w) -> showManageCustomLiveSourcesDialog(a, savedList));
        }
        holder[0] = builder.create();
        holder[0].show();
    }

    private static void showManageCustomLiveSourcesDialog(
            MainActivity a, java.util.List<LiveQualityPolicy.CustomLiveSource> savedList) {
        if (a.isTvDevice()) {
            TvLiveSourceManager.show(a, savedList);
            return;
        }
        String[] labels = new String[savedList.size() + 1];
        for (int i = 0; i < savedList.size(); i++) {
            labels[i] = "移除 · " + savedList.get(i).name;
        }
        labels[savedList.size()] = "清空全部自定义直播源";
        new AppDialog.Builder(a)
                .live()
                .setTitle("管理已添加的直播源")
                .setItems(
                        labels,
                        (d, idx) -> {
                            if (idx == savedList.size()) {
                                a.prefs
                                        .edit()
                                        .remove(Prefs.LIVE_SOURCES_JSON)
                                        .remove(Prefs.LIVE_URL)
                                        .remove(Prefs.LIVE_NAME)
                                        .apply();
                                LiveController.clearCatalogCache();
                                a.toast("已清空自定义直播源");
                            } else if (idx >= 0 && idx < savedList.size()) {
                                java.util.List<LiveQualityPolicy.CustomLiveSource> next =
                                        new java.util.ArrayList<>(savedList);
                                LiveQualityPolicy.CustomLiveSource removed = next.remove(idx);
                                android.content.SharedPreferences.Editor ed = a.prefs.edit();
                                if (next.isEmpty()) {
                                    ed.remove(Prefs.LIVE_SOURCES_JSON)
                                            .remove(Prefs.LIVE_URL)
                                            .remove(Prefs.LIVE_NAME);
                                } else {
                                    ed.putString(
                                                    Prefs.LIVE_SOURCES_JSON,
                                                    LiveQualityPolicy.encodeCustomSources(next))
                                            .putString(Prefs.LIVE_URL, next.get(0).url)
                                            .putString(Prefs.LIVE_NAME, next.get(0).name);
                                }
                                ed.apply();
                                LiveController.clearCatalogCache();
                                a.toast("已移除：" + removed.name);
                            }
                            if (!a.isTvDevice()) MobileShell.show(a);
                            else a.refresh();
                        })
                .setNegativeButton("返回", null)
                .show();
    }

    static String stripFileExtension(String fileName) {
        String safe = RemoteInputServer.sanitizeFileName(fileName);
        int dot = safe.lastIndexOf('.');
        String base = dot > 0 ? safe.substring(0, dot).trim() : safe.trim();
        return base.isEmpty() ? "本地直播" : base;
    }

    /**
     * Parses, validates, persists, and activates a live source file uploaded from a phone (supports
     * M3U / M3U8, TXT {@code #genre#}, JSON channel lists, TVBox {@code lives} JSON manifests, and
     * single-URL TXT files, with automatic UTF-8/GBK decoding).
     */
    static String importLiveFileBytesSync(MainActivity a, String fileName, byte[] rawBytes)
            throws Exception {
        if (rawBytes == null || rawBytes.length == 0) {
            throw new IllegalArgumentException("上传的文件为空");
        }
        if (rawBytes.length > LiveCatalog.MAX_BYTES) {
            throw new IllegalArgumentException("文件超过 8MB 大小限制");
        }
        String safeName = RemoteInputServer.sanitizeFileName(fileName);
        String baseName = stripFileExtension(safeName);
        String text = Cms.document(rawBytes);
        String trimmed = text == null ? "" : text.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("文件内容为空或无法识别编码");
        }

        // 1. Single HTTP(S) live URL stored inside a .txt file (supports url|User-Agent=...)
        String[] singleSplit = LiveQualityPolicy.splitLiveUrlAndInlineUa(trimmed);
        if (!trimmed.contains("\n") && Cms.isHttp(singleSplit[0])) {
            String norm = Cms.normalizeHttp(singleSplit[0]);
            final String inlineUa = singleSplit[1];
            LiveCatalog.Source src = new LiveCatalog.Source();
            src.name = baseName;
            src.url = norm;
            src.origin = norm;
            src.headers.put("User-Agent", inlineUa.isEmpty() ? Cms.USER_AGENT : inlineUa);
            LiveCatalog.Catalog cat = LiveCatalog.load(src);
            int count = cat.channelCount();
            if (count <= 0) {
                throw new IllegalArgumentException("网址中未解析到有效直播频道");
            }
            final String savedName = baseName + " (" + count + "台)";
            final String savedUrl = norm;
            a.ui.post(
                    () -> {
                        upsertCustomLiveSource(a, savedName, savedUrl, inlineUa);
                        a.toast("已导入 " + safeName + "（共 " + count + " 个频道）");
                        if (!a.isTvDevice()) MobileShell.show(a);
                        else a.refresh();
                    });
            return "已导入 " + safeName + "（共 " + count + " 个频道）";
        }

        // 2. Direct M3U / M3U8 / TXT (#genre#) / channel-list JSON
        Exception parseErr = null;
        try {
            LiveCatalog.Catalog cat = LiveCatalog.parse(trimmed, "", null);
            int count = cat.channelCount();
            if (count > 0) {
                String suffix = LiveQualityPolicy.metricKey(trimmed);
                if (suffix.length() > 8) suffix = suffix.substring(0, 8);
                java.io.File liveFile =
                        new java.io.File(a.getFilesDir(), "custom_live_" + suffix + ".txt");
                try (java.io.OutputStream out = new java.io.FileOutputStream(liveFile)) {
                    out.write(trimmed.getBytes("UTF-8"));
                }
                final String savedUrl = Cms.fileUri(liveFile);
                final String savedName = baseName + " (" + count + "台)";
                a.ui.post(
                        () -> {
                            upsertCustomLiveSource(a, savedName, savedUrl);
                            a.toast("已导入 " + safeName + "（共 " + count + " 个频道）");
                            if (!a.isTvDevice()) MobileShell.show(a);
                            else a.refresh();
                        });
                return "已导入 " + safeName + "（共 " + count + " 个频道）";
            }
        } catch (Exception e) {
            parseErr = e;
        }

        // 3. TVBox-style JSON manifest containing a "lives" array of remote live URLs
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            try {
                java.util.List<LiveCatalog.Source> manifestSources =
                        LiveCatalog.sources(trimmed, "");
                final java.util.List<LiveCatalog.Source> validHttp =
                        new java.util.ArrayList<LiveCatalog.Source>();
                for (LiveCatalog.Source s : manifestSources) {
                    if (s != null && s.url != null && Cms.isHttp(s.url)) {
                        validHttp.add(s);
                    }
                }
                if (!validHttp.isEmpty()) {
                    a.ui.post(
                            () -> {
                                for (int i = validHttp.size() - 1; i >= 0; i--) {
                                    LiveCatalog.Source s = validHttp.get(i);
                                    String label =
                                            s.name == null || s.name.trim().isEmpty()
                                                    ? baseName
                                                    : s.name.trim();
                                    upsertCustomLiveSource(a, label, s.url);
                                }
                                a.toast("已导入 " + safeName + "（共 " + validHttp.size() + " 个直播源）");
                                if (!a.isTvDevice()) MobileShell.show(a);
                                else a.refresh();
                            });
                    return "已导入 " + safeName + "（共 " + validHttp.size() + " 个直播源）";
                }
            } catch (Exception ignored) {
            }
        }

        throw new IllegalArgumentException(
                parseErr != null && parseErr.getMessage() != null
                        ? "未识别到有效直播源：" + parseErr.getMessage()
                        : "未在文件中识别到有效的 M3U / TXT / JSON 直播频道");
    }

    static void importLiveTextOrUrl(MainActivity a, String rawInput) {
        final String text = rawInput == null ? "" : rawInput.trim();
        if (text.isEmpty()) {
            a.toast("请输入直播源网址或内容");
            return;
        }
        a.toast("正在读取并校验直播源…");
        a.worker.execute(
                () -> {
                    try {
                        final String savedUrl;
                        final String savedName;
                        final String savedUa;
                        final int count;
                        String[] splitInput = LiveQualityPolicy.splitLiveUrlAndInlineUa(text);
                        if (!text.contains("\n") && Cms.isHttp(splitInput[0])) {
                            String norm = Cms.normalizeHttp(splitInput[0]);
                            savedUa = splitInput[1];
                            LiveCatalog.Source src = new LiveCatalog.Source();
                            src.name = "自定义直播源";
                            src.url = norm;
                            src.origin = norm;
                            src.headers.put(
                                    "User-Agent", savedUa.isEmpty() ? Cms.USER_AGENT : savedUa);
                            LiveCatalog.Catalog cat = LiveCatalog.load(src);
                            count = cat.channelCount();
                            savedUrl = norm;
                            String hostLabel = "";
                            try {
                                hostLabel = new java.net.URI(norm).getHost();
                            } catch (Exception ignored) {
                            }
                            savedName =
                                    (hostLabel != null && !hostLabel.isEmpty()
                                                    ? hostLabel
                                                    : "自定义直播")
                                            + " ("
                                            + count
                                            + "台)";
                        } else {
                            savedUa = "";
                            LiveCatalog.Catalog cat = LiveCatalog.parse(text, "", null);
                            count = cat.channelCount();
                            String suffix = LiveQualityPolicy.metricKey(text);
                            if (suffix.length() > 8) suffix = suffix.substring(0, 8);
                            java.io.File liveFile =
                                    new java.io.File(
                                            a.getFilesDir(), "custom_live_" + suffix + ".txt");
                            try (java.io.OutputStream out =
                                    new java.io.FileOutputStream(liveFile)) {
                                out.write(text.getBytes("UTF-8"));
                            }
                            savedUrl = Cms.fileUri(liveFile);
                            savedName = "本地直播 (" + count + "台)";
                        }
                        a.ui.post(
                                () -> {
                                    upsertCustomLiveSource(a, savedName, savedUrl, savedUa);
                                    a.toast("直播源添加成功（共 " + count + " 个频道）");
                                    if (!a.isTvDevice()) MobileShell.show(a);
                                    else a.refresh();
                                });
                    } catch (Exception e) {
                        a.ui.post(
                                () ->
                                        a.toast(
                                                a.isTvDevice()
                                                        ? "直播源导入失败，请检查地址或文件格式"
                                                        : "直播源导入失败：" + a.message(e)));
                    }
                });
    }

    static void mergeOrSaveConfig(MainActivity a, Cms.Config incoming, String origin, boolean merge)
            throws Exception {
        String resolvedOrigin = origin != null ? origin.trim() : "";
        if (resolvedOrigin.isEmpty() && incoming != null && incoming.origin != null) {
            resolvedOrigin = incoming.origin.trim();
        }
        if (resolvedOrigin.isEmpty()
                && incoming != null
                && !incoming.sites.isEmpty()
                && incoming.sites.get(0) != null
                && incoming.sites.get(0).api != null) {
            resolvedOrigin = incoming.sites.get(0).api.trim();
        }
        if (a.isTvDevice()
                && !a.privateMode
                && a.multiSourceStore != null
                && a.configStore != null) {
            ConfigLibrary library = new ConfigLibrary(a.configStore.directory);
            if (!a.multiSourceStore.readState().initialized
                    && a.config != null
                    && a.config.raw != null
                    && !a.config.raw.trim().isEmpty()) {
                a.multiSourceStore.ensureMigrated(
                        library,
                        a.config.raw,
                        a.configOrigin,
                        a.prefs != null ? a.prefs.getString(Prefs.SELECTED_SITE, "") : "");
            }
            if (a.multiSourceStore.readState().initialized) {
                saveConfig(a, incoming, resolvedOrigin, merge);
                return;
            }
        }
        if (!merge || a.config == null || a.config.sites.isEmpty()) {
            saveConfig(a, incoming, resolvedOrigin, merge);
            return;
        }
        org.json.JSONObject baseJson;
        try {
            baseJson = new org.json.JSONObject(Cms.withoutComments(a.config.raw));
        } catch (Exception ignored) {
            saveConfig(a, incoming, resolvedOrigin, merge);
            return;
        }
        org.json.JSONArray sitesArr = baseJson.optJSONArray("sites");
        if (sitesArr == null) {
            sitesArr = new org.json.JSONArray();
            baseJson.put("sites", sitesArr);
        }
        for (Cms.Site ns : incoming.sites) {
            for (int i = sitesArr.length() - 1; i >= 0; i--) {
                org.json.JSONObject existing = sitesArr.optJSONObject(i);
                if (existing != null
                        && (ns.key.equals(existing.optString("key"))
                                || ns.api.equals(existing.optString("api")))) {
                    sitesArr.remove(i);
                }
            }
            org.json.JSONObject sObj =
                    new org.json.JSONObject()
                            .put("key", ns.key)
                            .put("name", ns.name)
                            .put("type", ns.type)
                            .put("api", ns.api)
                            .put("searchable", ns.searchable ? 1 : 0);
            if (ns.jar != null && !ns.jar.isEmpty()) sObj.put("jar", ns.jar);
            if (ns.ext != null) sObj.put("ext", ns.ext);
            sitesArr.put(sObj);
        }
        String mergedRaw = baseJson.toString(2);
        Cms.Config merged = Cms.parseConfig(mergedRaw, a.configOrigin);
        if (!incoming.sites.isEmpty()) {
            a.prefs.edit().putString(Prefs.SELECTED_SITE, incoming.sites.get(0).key).apply();
        }
        saveConfig(a, merged, a.configOrigin, false);
    }

    static void applyLocalPackage(MainActivity a, LocalSourcePackage pkg) throws Exception {
        if (pkg.liveChannels > 0) {
            upsertCustomLiveSource(a, "本地包直播 (" + pkg.liveChannels + "台)", pkg.origin);
            a.toast("本地播放列表导入成功（共 " + pkg.liveChannels + " 个频道）");
            if (!a.isTvDevice()) MobileShell.show(a);
            else a.refresh();
        } else {
            saveConfig(a, pkg.config, pkg.origin);
            a.toast("本地包导入成功（共 " + pkg.config.sites.size() + " 个片源）");
        }
    }

    static final class SavedState {
        final Cms.Config config;
        final String configOrigin;

        SavedState(Cms.Config config, String configOrigin) {
            this.config = config;
            this.configOrigin = configOrigin;
        }
    }

    static ConfigStore.PointerStore pointerStoreFor(final MainActivity a) {
        return new ConfigStore.PointerStore() {
            @Override
            public ConfigStore.PointerSnapshot readCurrentPointers() {
                String curOrigin =
                        a.prefs.contains(Prefs.ORIGIN)
                                ? a.prefs.getString(Prefs.ORIGIN, null)
                                : null;
                String curSelected =
                        a.prefs.contains(Prefs.SELECTED_SITE)
                                ? a.prefs.getString(Prefs.SELECTED_SITE, null)
                                : null;
                return new ConfigStore.PointerSnapshot(
                        curOrigin, curSelected, new SavedState(a.config, a.configOrigin));
            }

            @Override
            public void applyPointers(ConfigStore.PointerSnapshot snapshot) {
                if (snapshot == null || a.prefs == null) return;
                android.content.SharedPreferences.Editor editor = a.prefs.edit();
                if (snapshot.origin != null) {
                    editor.putString(Prefs.ORIGIN, snapshot.origin);
                } else {
                    editor.remove(Prefs.ORIGIN);
                }
                if (snapshot.selectedSite != null) {
                    editor.putString(Prefs.SELECTED_SITE, snapshot.selectedSite);
                } else {
                    editor.remove(Prefs.SELECTED_SITE);
                }
                editor.apply();
            }
        };
    }

    static void saveConfig(MainActivity a, Cms.Config c, String origin) throws Exception {
        saveConfig(a, c, origin, false);
    }

    static void saveConfig(MainActivity a, Cms.Config c, String origin, boolean appendToExisting)
            throws Exception {
        if (!c.warehouse.isEmpty()) origin = c.warehouse;
        else if (!c.origin.isEmpty()) origin = c.origin;
        if (origin == null) origin = "";
        ConfigLibrary library = new ConfigLibrary(a.configStore.directory);
        String selected = a.prefs.getString(Prefs.SELECTED_SITE, "");
        boolean isLocalFile = ConfigLibrary.isLocalFileOrigin(origin);
        boolean incomingIsEffectiveRuntime =
                TvMultiSourceStore.isEffectiveRuntimeConfig(c, origin)
                        || SubscriptionManager.isMergedOrigin(origin);
        if (a.isTvDevice() || !isLocalFile) {
            try {
                if (a.isTvDevice()
                        && !a.privateMode
                        && a.multiSourceStore != null
                        && !incomingIsEffectiveRuntime
                        && !a.multiSourceStore.readState().initialized) {
                    String prevRaw = a.config != null && a.config.raw != null ? a.config.raw : "";
                    String prevOrigin = a.configOrigin == null ? "" : a.configOrigin;
                    a.multiSourceStore.ensureMigrated(library, prevRaw, prevOrigin, selected);
                }
                rememberConfig(a, library);
                if (!incomingIsEffectiveRuntime) {
                    if (c.raw == null
                            || Cms.utf8ByteLength(c.raw) > ConfigLibrary.MAX_SUBSCRIPTION_BYTES) {
                        throw new IOException("订阅正文超过 16 MB 限制，原片库已保留");
                    }
                    String id = ConfigLibrary.identity(origin, c.raw);
                    String previousId =
                            a.config == null
                                    ? ""
                                    : ConfigLibrary.identity(a.configOrigin, a.config.raw);
                    if (!id.equals(previousId)) {
                        selected = "";
                        for (ConfigLibrary.Entry entry : library.entries()) {
                            if (id.equals(entry.id)) selected = entry.selected;
                        }
                    }
                    if (a.isTvDevice()
                            && !a.privateMode
                            && a.multiSourceStore != null
                            && a.multiSourceStore.readState().initialized) {
                        // Validate byte limit, stage candidate content, read back & verify BEFORE
                        // committing index or disabling previous subscriptions on replace.
                        a.multiSourceStore.importSubscriptionAtomic(
                                library,
                                c.raw,
                                origin,
                                configName(c),
                                appendToExisting,
                                !appendToExisting || isLocalFile,
                                System.currentTimeMillis());
                        TvMultiSourceStore.EffectiveBuild rebuilt =
                                a.multiSourceStore.buildEffectiveConfig(
                                        library,
                                        a.prefs.getString(Prefs.PREFERRED_SITE, ""),
                                        (cfg, st) -> available(a, cfg, st));
                        if (rebuilt != null && !rebuilt.stale && rebuilt.config != null) {
                            c = rebuilt.config;
                            origin = rebuilt.effectiveOrigin;
                            if (!rebuilt.resolvedCurrentSiteKey.isEmpty()) {
                                selected = rebuilt.resolvedCurrentSiteKey;
                            }
                            incomingIsEffectiveRuntime = true;
                        }
                    } else {
                        library.remember(c.raw, origin, configName(c), selected);
                    }
                }
            } catch (Exception e) {
                if (a.isTvDevice()) throw e;
            }
        }
        final String rawConfig = c.raw;
        final String targetOrigin = origin;
        SourcePicker.applyEdits(a, c, targetOrigin);
        String currentKey = selected;
        boolean hasSelected = false;
        Cms.Site firstAvailable = null;
        for (Cms.Site s : c.sites) {
            if (available(a, c, s)) {
                if (firstAvailable == null) firstAvailable = s;
                if (s.key.equals(currentKey)) hasSelected = true;
            }
        }
        final String nextSelectedSite =
                !hasSelected && firstAvailable != null
                        ? firstAvailable.key
                        : (hasSelected ? currentKey : null);
        final ConfigStore store = a.configStore;
        final ConfigStore.PointerStore pointerStore = pointerStoreFor(a);
        final ConfigStore.PointerSnapshot nextPointers =
                new ConfigStore.PointerSnapshot(
                        targetOrigin, nextSelectedSite, new SavedState(c, targetOrigin));
        if (store != null) {
            store.saveAsync(
                    rawConfig,
                    nextPointers,
                    pointerStore,
                    (seq, error, rolledBackTo) ->
                            a.ui.post(
                                    () -> {
                                        if (store.latestWriteSeq() != seq
                                                || a.isFinishing()
                                                || a.isDestroyed()) {
                                            return;
                                        }
                                        if (rolledBackTo != null
                                                && rolledBackTo.stateTag instanceof SavedState) {
                                            SavedState prev = (SavedState) rolledBackTo.stateTag;
                                            a.closeEngines();
                                            a.config = prev.config;
                                            a.configOrigin =
                                                    prev.configOrigin == null
                                                            ? ""
                                                            : prev.configOrigin;
                                            if (a.current != null && a.player == null) {
                                                a.refresh();
                                            }
                                        }
                                        a.notice("配置保存失败，已回滚至原配置：" + a.message(error));
                                    }));
        } else {
            pointerStore.applyPointers(nextPointers);
        }
        a.closeEngines();
        SourcePicker.clearCachedShell(a);
        a.config = c;
        a.configOrigin = targetOrigin;
        if (!isLocalFile && !incomingIsEffectiveRuntime) {
            CloudSyncDialog.onSubscriptionSaved(a, targetOrigin, c.raw);
        }
        a.back.clear();
        a.current = new MainActivity.Screen(a::home);
        a.current.render.run();
        a.restore(a.current);
        a.toast("已导入 " + c.sites.size() + " 个来源");
    }

    static String configName(Cms.Config config) {
        if (config == null || config.sites.isEmpty()) return "我的订阅";
        List<SubscriptionManager.MultiSourceMeta> multi =
                SubscriptionManager.readMultiSourceMeta(config.raw);
        if (multi.size() >= 2) {
            List<String> names = new ArrayList<String>(multi.size());
            for (SubscriptionManager.MultiSourceMeta m : multi) {
                if (!m.name.isEmpty()) names.add(m.name);
            }
            return SubscriptionManager.mergedSubscriptionName(names)
                    + " · "
                    + config.sites.size()
                    + " 个片源";
        }
        return config.sites.get(0).name
                + (config.sites.size() > 1 ? " · " + config.sites.size() + " 个片源" : "");
    }

    static void rememberConfig(MainActivity a, ConfigLibrary library) throws Exception {
        if (a == null
                || a.config == null
                || a.config.raw == null
                || a.config.raw.isEmpty()
                || library == null) {
            return;
        }
        // Never write a filtered/merged TV runtime effective config back into ConfigLibrary:
        // raw subscription content is owned per subscription and only updated on import/refresh.
        if (TvMultiSourceStore.isEffectiveRuntimeConfig(a.config, a.configOrigin)
                || SubscriptionManager.isMergedOrigin(a.configOrigin)) {
            return;
        }
        library.remember(
                a.config.raw,
                a.configOrigin,
                configName(a.config),
                a.prefs != null ? a.prefs.getString(Prefs.SELECTED_SITE, "") : "");
    }
}
