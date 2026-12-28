package com.pilipala.marcomovie;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;
import dalvik.system.DexClassLoader;
import com.github.catvod.crawler.Spider;
import java.io.*;
import java.net.*;
import java.lang.reflect.*;
import java.security.*;
import java.util.*;
import java.util.zip.*;
import org.json.*;

/** Experimental ordinary CSP host. Never unwraps, patches, or bypasses plugin protection. */
public final class CspEngine implements SourceEngine {
    static final int MAX_PLUGIN_BYTES = 64 * 1024 * 1024;
    private static final long MAX_NATIVE_EXTRACT_BYTES = 128L * 1024 * 1024;
    static final Map<String, DexClassLoader> LOADERS =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final Set<String> NATIVE_LIB_SHAS =
            Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());
    private static final Object LOADER_LOCK = new Object();
    private static final java.util.concurrent.ConcurrentHashMap<String, Object> SHA_LOADER_LOCKS =
            new java.util.concurrent.ConcurrentHashMap<>();

    static Object lockForArtifactSha(String sha) {
        String key = sha == null ? "" : sha;
        Object existing = SHA_LOADER_LOCKS.get(key);
        if (existing != null) return existing;
        Object created = new Object();
        Object prev = SHA_LOADER_LOCKS.putIfAbsent(key, created);
        return prev != null ? prev : created;
    }

    static final Set<ClassLoader> ALL_PLUGIN_LOADERS =
            Collections.synchronizedSet(new LinkedHashSet<>());
    static final Set<ClassLoader> INITIALIZED_PROXY_LOADERS =
            Collections.synchronizedSet(new LinkedHashSet<>());
    static volatile String activeJarDeclaration = "";
    static volatile DexClassLoader activeProxyLoader;
    static volatile ClassLoader lastPlayerLoader;
    static volatile PluginApplication pluginAppWrapper;
    private static volatile String pendingPluginSubtitlePath = "";
    private static volatile long pendingPluginSubtitleAtMs = 0L;
    private static final java.util.WeakHashMap<
                    ClassLoader, java.lang.ref.WeakReference<android.app.Activity>>
            SYNCED_ACTIVITY_BY_LOADER = new java.util.WeakHashMap<>();

    static boolean hasGrantedAllFilesAccess() {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            try {
                return android.os.Environment.isExternalStorageManager();
            } catch (Throwable ignored) {
                return false;
            }
        }
        return false;
    }

    static boolean isStoragePermission(String permission) {
        if (permission == null) return false;
        return "android.permission.READ_EXTERNAL_STORAGE".equals(permission)
                || "android.permission.WRITE_EXTERNAL_STORAGE".equals(permission)
                || "android.permission.MANAGE_EXTERNAL_STORAGE".equals(permission);
    }

    private static final Set<String> OBSERVED_PLUGIN_DBS =
            Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());

    private static final class ObservingSharedPreferences implements SharedPreferences {
        private final String prefName;
        private final SharedPreferences delegate;

        ObservingSharedPreferences(String prefName, SharedPreferences delegate) {
            this.prefName = prefName;
            this.delegate = delegate;
        }

        private void noteKey(String key) {
            if (NetdiskCookieSync.recordObservedPluginPrefKey(prefName, key)) {
                AppLog.i("CspEngine", "plugin read pref key: " + prefName + "." + key);
            }
        }

        @Override
        public Map<String, ?> getAll() {
            return delegate.getAll();
        }

        @Override
        public String getString(String key, String defValue) {
            noteKey(key);
            return delegate.getString(key, defValue);
        }

        @Override
        public Set<String> getStringSet(String key, Set<String> defValues) {
            noteKey(key);
            return delegate.getStringSet(key, defValues);
        }

        @Override
        public int getInt(String key, int defValue) {
            return delegate.getInt(key, defValue);
        }

        @Override
        public long getLong(String key, long defValue) {
            return delegate.getLong(key, defValue);
        }

        @Override
        public float getFloat(String key, float defValue) {
            return delegate.getFloat(key, defValue);
        }

        @Override
        public boolean getBoolean(String key, boolean defValue) {
            return delegate.getBoolean(key, defValue);
        }

        @Override
        public boolean contains(String key) {
            noteKey(key);
            return delegate.contains(key);
        }

        @Override
        public Editor edit() {
            return delegate.edit();
        }

        @Override
        public void registerOnSharedPreferenceChangeListener(
                OnSharedPreferenceChangeListener listener) {
            delegate.registerOnSharedPreferenceChangeListener(listener);
        }

        @Override
        public void unregisterOnSharedPreferenceChangeListener(
                OnSharedPreferenceChangeListener listener) {
            delegate.unregisterOnSharedPreferenceChangeListener(listener);
        }
    }

    static SharedPreferences wrapObservedSharedPreferences(String name, SharedPreferences sp) {
        if (sp != null
                && name != null
                && !name.isEmpty()
                && !NetdiskCookieSync.isExcludedAppPrefName(name)) {
            return new ObservingSharedPreferences(name, sp);
        }
        return sp;
    }

    static final class PluginApplication extends Application {
        final Application base;

        PluginApplication(Application base) {
            this.base = base;
            attachBaseContext(base);
        }

        @Override
        public SharedPreferences getSharedPreferences(String name, int mode) {
            if (NetdiskCookieSync.recordObservedPluginPref(name)) {
                AppLog.i("CspEngine", "plugin opened SharedPreferences: " + name);
            }
            SharedPreferences sp = base.getSharedPreferences(name, mode);
            if (sp != null
                    && name != null
                    && !name.isEmpty()
                    && !NetdiskCookieSync.isExcludedAppPrefName(name)) {
                return new ObservingSharedPreferences(name, sp);
            }
            return sp;
        }

        @Override
        public android.database.sqlite.SQLiteDatabase openOrCreateDatabase(
                String name,
                int mode,
                android.database.sqlite.SQLiteDatabase.CursorFactory factory) {
            if (name != null && !name.isEmpty() && OBSERVED_PLUGIN_DBS.add(name)) {
                AppLog.i("CspEngine", "plugin opened DB: " + name);
            }
            return base.openOrCreateDatabase(name, mode, factory);
        }

        @Override
        public android.database.sqlite.SQLiteDatabase openOrCreateDatabase(
                String name,
                int mode,
                android.database.sqlite.SQLiteDatabase.CursorFactory factory,
                android.database.DatabaseErrorHandler errorHandler) {
            if (name != null && !name.isEmpty() && OBSERVED_PLUGIN_DBS.add(name)) {
                AppLog.i("CspEngine", "plugin opened DB: " + name);
            }
            return base.openOrCreateDatabase(name, mode, factory, errorHandler);
        }

        @Override
        public Context getApplicationContext() {
            return this;
        }

        @Override
        public void registerActivityLifecycleCallbacks(ActivityLifecycleCallbacks callback) {
            base.registerActivityLifecycleCallbacks(callback);
        }

        @Override
        public void unregisterActivityLifecycleCallbacks(ActivityLifecycleCallbacks callback) {
            base.unregisterActivityLifecycleCallbacks(callback);
        }

        @Override
        public void registerComponentCallbacks(android.content.ComponentCallbacks callback) {
            base.registerComponentCallbacks(callback);
        }

        @Override
        public void unregisterComponentCallbacks(android.content.ComponentCallbacks callback) {
            base.unregisterComponentCallbacks(callback);
        }

        @Override
        public int checkSelfPermission(String permission) {
            if (isStoragePermission(permission) && hasGrantedAllFilesAccess()) {
                return android.content.pm.PackageManager.PERMISSION_GRANTED;
            }
            return base.checkSelfPermission(permission);
        }

        @Override
        public int checkPermission(String permission, int pid, int uid) {
            if (isStoragePermission(permission) && hasGrantedAllFilesAccess()) {
                return android.content.pm.PackageManager.PERMISSION_GRANTED;
            }
            return base.checkPermission(permission, pid, uid);
        }

        @Override
        public void startActivity(android.content.Intent intent) {
            startActivity(intent, null);
        }

        @Override
        public void startActivity(android.content.Intent intent, android.os.Bundle options) {
            if (intent == null) return;
            if (isPrefetchSuppressionActive()) return;
            android.net.Uri dataUri = intent.getData();
            String httpUrl =
                    dataUri != null && Cms.isHttp(dataUri.toString())
                            ? dataUri.toString().trim()
                            : "";
            android.app.Activity current = MainActivity.activeActivity;
            boolean tvNoBrowser =
                    !httpUrl.isEmpty()
                            && current != null
                            && isTvOrMissingBrowserForHttpView(base, intent);
            if (tvNoBrowser) {
                if (showExternalHttpQrReflectively(current, httpUrl)) {
                    return;
                }
            }
            if (current != null && !current.isFinishing() && !current.isDestroyed()) {
                try {
                    current.startActivity(intent, options);
                    return;
                } catch (Throwable ignored) {
                }
            }
            try {
                android.content.Intent copy = new android.content.Intent(intent);
                copy.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                base.startActivity(copy, options);
            } catch (android.content.ActivityNotFoundException | SecurityException e) {
                AppLog.w("CspEngine", "Blocked unresolvable plugin startActivity: " + intent, e);
                android.content.Intent fallback = new android.content.Intent(intent);
                fallback.setPackage(null);
                fallback.setComponent(null);
                fallback.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    if (fallback.getData() != null
                            && fallback.resolveActivity(base.getPackageManager()) != null
                            && (httpUrl.isEmpty()
                                    || !isTvOrMissingBrowserForHttpView(base, fallback))) {
                        base.startActivity(fallback, options);
                        return;
                    }
                } catch (Throwable ignored) {
                }
                if (!httpUrl.isEmpty() && showExternalHttpQrReflectively(current, httpUrl)) {
                    return;
                }
                new Handler(Looper.getMainLooper())
                        .post(
                                () -> {
                                    try {
                                        Toast.makeText(
                                                        base,
                                                        "未安装插件请求的外部应用，请在配置中心扫码或手动配置",
                                                        Toast.LENGTH_SHORT)
                                                .show();
                                    } catch (Throwable ignored) {
                                    }
                                });
            }
        }
    }

    private static boolean isTvOrMissingBrowserForHttpView(
            Application app, android.content.Intent intent) {
        if (app == null || intent == null) return false;
        try {
            android.content.pm.PackageManager pm = app.getPackageManager();
            if (pm == null) return false;
            android.content.pm.ResolveInfo ri = pm.resolveActivity(intent, 0);
            if (ri == null || ri.activityInfo == null) return true;
            String pkg =
                    ri.activityInfo.packageName == null
                            ? ""
                            : ri.activityInfo.packageName.toLowerCase(Locale.ROOT);
            String cls =
                    ri.activityInfo.name == null
                            ? ""
                            : ri.activityInfo.name.toLowerCase(Locale.ROOT);
            if (pkg.contains("frameworkpackagestubs")
                    || cls.contains("stub")
                    || cls.contains("fallback")) {
                return true;
            }
            android.app.UiModeManager um =
                    (android.app.UiModeManager) app.getSystemService("uimode");
            boolean isTv =
                    um != null
                            && um.getCurrentModeType()
                                    == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION;
            if (isTv && "android".equals(pkg) && cls.contains("resolveractivity")) {
                java.util.List<android.content.pm.ResolveInfo> all =
                        pm.queryIntentActivities(intent, 0);
                return all == null || all.isEmpty();
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean showExternalHttpQrReflectively(
            final android.app.Activity activity, final String url) {
        if (activity == null || activity.isFinishing() || url == null || url.isEmpty()) {
            return false;
        }
        try {
            final java.lang.reflect.Method m =
                    Class.forName("com.pilipala.marcomovie.SourceController")
                            .getDeclaredMethod(
                                    "showExternalWebUrlQrDialog",
                                    MainActivity.class,
                                    String.class,
                                    String.class);
            new Handler(Looper.getMainLooper())
                    .post(
                            () -> {
                                try {
                                    if (!activity.isFinishing()
                                            && activity instanceof MainActivity) {
                                        m.invoke(null, activity, url, "手机扫码打开网页");
                                    }
                                } catch (Throwable ignored) {
                                }
                            });
            return activity instanceof MainActivity;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static Application wrapPluginApplication(Application app) {
        if (app == null || app instanceof PluginApplication) return app;
        PluginApplication current = pluginAppWrapper;
        if (current != null && current.base == app) return current;
        synchronized (CspEngine.class) {
            current = pluginAppWrapper;
            if (current == null || current.base != app) {
                current = new PluginApplication(app);
                pluginAppWrapper = current;
            }
            return current;
        }
    }

    static Application unwrapApplication(Application app) {
        return app instanceof PluginApplication ? ((PluginApplication) app).base : app;
    }

    public static int proxyPort() {
        return ProxyAddress.port > 0 ? ProxyAddress.port : 9978;
    }

    private static final ThreadLocal<Boolean> IN_PREFETCH_CALL = new ThreadLocal<>();
    private static final java.util.concurrent.atomic.AtomicInteger ACTIVE_PREFETCH_CALLS =
            new java.util.concurrent.atomic.AtomicInteger(0);
    private static final java.util.concurrent.atomic.AtomicInteger ACTIVE_FOREGROUND_RESOLVES =
            new java.util.concurrent.atomic.AtomicInteger(0);

    private static boolean isPrefetchSuppressionActive() {
        return Boolean.TRUE.equals(IN_PREFETCH_CALL.get())
                || (ACTIVE_PREFETCH_CALLS.get() > 0 && ACTIVE_FOREGROUND_RESOLVES.get() == 0);
    }

    public static void onPluginDanmaku(String path) {
        onPluginDanmaku(path, null);
    }

    static void onPluginDanmaku(String path, DanmuOwnership.RequestContext explicitOwner) {
        if (Boolean.TRUE.equals(IN_PREFETCH_CALL.get())) return;
        if (explicitOwner == null
                && ACTIVE_PREFETCH_CALLS.get() > 0
                && ACTIVE_FOREGROUND_RESOLVES.get() == 0) {
            return;
        }
        if (path == null || path.trim().isEmpty()) return;
        final DanmuOwnership.PushResolution resolution =
                DanmuOwnership.GLOBAL.onPluginPush(path, explicitOwner);
        if (!resolution.accepted || resolution.owner == null) {
            AppLog.w(
                    "CspEngine",
                    "Rejected plugin danmaku push ("
                            + resolution.rejectReason
                            + ") "
                            + DanmuProvider.FailureInfo.sanitizedDiagnostic(
                                    "plugin_push_reject", 0, "plugin", 0),
                    null);
            return;
        }
        final String trimmed = resolution.url;
        final DanmuOwnership.RequestContext boundOwner = resolution.owner;
        final MainActivity activity = MainActivity.activeActivity;
        if (activity != null && !activity.isFinishing()) {
            activity.ui.post(
                    () -> {
                        if (activity.isFinishing()) return;
                        if (!DanmuOwnership.GLOBAL.isCurrentOwner(boundOwner)) return;
                        if (activity.playbackControls != null) {
                            activity.playbackControls.applyExternalDanmaku(trimmed, boundOwner);
                        }
                    });
        }
    }

    public static void onPluginSubtitle(String path) {
        if (isPrefetchSuppressionActive()) return;
        if (path == null || path.trim().isEmpty()) return;
        pendingPluginSubtitlePath = path.trim();
        pendingPluginSubtitleAtMs = android.os.SystemClock.elapsedRealtime();
    }

    static String consumeRecentPluginSubtitle(long maxAgeMs) {
        String p = pendingPluginSubtitlePath;
        long at = pendingPluginSubtitleAtMs;
        if (p == null || p.isEmpty()) return "";
        long age = android.os.SystemClock.elapsedRealtime() - at;
        if (age < 0 || age > maxAgeMs) return "";
        pendingPluginSubtitlePath = "";
        pendingPluginSubtitleAtMs = 0L;
        return p;
    }

    public static void onPluginConfigRefreshed() {
        AccountPanel.onPluginConfigRefreshed();
    }

    static String consumeRecentPluginDanmaku(long maxAgeMs) {
        return DanmuOwnership.GLOBAL.consumePending(
                DanmuOwnership.GLOBAL.activeContext(), maxAgeMs);
    }

    static String consumeRecentPluginDanmaku(
            DanmuOwnership.RequestContext expectedOwner, long maxAgeMs) {
        return DanmuOwnership.GLOBAL.consumePending(expectedOwner, maxAgeMs);
    }

    final Application app;
    final Cms.Config config;
    final Cms.Site site;
    final Spider spider;
    final Object pluginLock;
    final File pluginArtifact;
    public final String pluginSha256;
    final boolean verifiedPanAccountStore;
    private volatile boolean homeWarmed = false;
    private volatile String warmedUcGrant = "";
    private volatile long warmedUcAt = 0L;
    private volatile String lastDetailVodId = "";
    private final java.util.concurrent.atomic.AtomicBoolean closed =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    public CspEngine(Application application, Cms.Config config, Cms.Site selected)
            throws Exception {
        app = wrapPluginApplication(application);
        this.config = config;
        site = selected;
        if (!eligible(selected)) throw new IOException("此来源不是实验 CSP JAR 接口支持的 csp_ 站点");
        TvSpiderBootGuard bootGuard = TvSpiderBootGuard.forContext(unwrapApplication(app));
        String guardedSha = "";
        boolean bootGuardArmed = false;
        try {
            String primaryJar = selected.primaryJar(config);
            String ownerDefault = selected.defaultJar(config);
            String requestedJar = primaryJar;
            File artifact;
            try {
                artifact = obtain(application, primaryJar);
            } catch (Exception firstError) {
                if (ownerDefault.isEmpty() || ownerDefault.equals(primaryJar)) {
                    throw firstError;
                }
                artifact = obtain(application, ownerDefault);
                primaryJar = ownerDefault;
            }
            String resolvedSha = verifiedShaForFile(artifact);
            if (resolvedSha == null) resolvedSha = digest(artifact, "SHA-256");
            boolean coldJarLoad = !LOADERS.containsKey(resolvedSha);
            if (bootGuard != null && coldJarLoad) {
                long nowMs = System.currentTimeMillis();
                if (bootGuard.isQuarantined(resolvedSha, nowMs)) {
                    String reason = bootGuard.quarantineReason(resolvedSha);
                    throw new IOException(
                            "爬虫插件近期多次异常崩溃已临时隔离，请刷新配置或更换线路"
                                    + (reason == null || reason.isEmpty() ? "" : "：" + reason));
                }
                guardedSha = resolvedSha;
                bootGuard.beginJarInit(guardedSha, nowMs);
                bootGuardArmed = true;
            }
            DexClassLoader loader = loader(app, artifact, resolvedSha);
            try (InputStream resource = loader.getResourceAsStream("classes.dex")) {
                if (resource == null && Cms.isHttp(primaryJar.split(";", 2)[0])) {
                    // Only a missing loader resource warrants refreshing a downloaded artifact.
                    if (bootGuard != null && bootGuardArmed && !guardedSha.isEmpty()) {
                        bootGuard.cancelJarInit(guardedSha);
                        bootGuardArmed = false;
                    }
                    evictCachedArtifact(application, primaryJar, artifact, resolvedSha);
                    artifact = obtain(application, primaryJar);
                    resolvedSha = digest(artifact, "SHA-256");
                    if (bootGuard != null && !LOADERS.containsKey(resolvedSha)) {
                        long nowMs = System.currentTimeMillis();
                        if (bootGuard.isQuarantined(resolvedSha, nowMs)) {
                            String reason = bootGuard.quarantineReason(resolvedSha);
                            throw new IOException(
                                    "爬虫插件近期多次异常崩溃已临时隔离，请刷新配置或更换线路"
                                            + (reason == null || reason.isEmpty()
                                                    ? ""
                                                    : "：" + reason));
                        }
                        guardedSha = resolvedSha;
                        bootGuard.beginJarInit(guardedSha, nowMs);
                        bootGuardArmed = true;
                    }
                    loader = loader(app, artifact, resolvedSha);
                    try (InputStream refreshed = loader.getResourceAsStream("classes.dex")) {
                        if (refreshed == null) throw new IOException("插件类加载器无法读取原始资源");
                    }
                } else if (resource == null) throw new IOException("插件类加载器无法读取原始资源");
            }
            // JAR/DEX bootstrap succeeded; disarm bootGuard before site-specific spider.init() so
            // individual broken sites never quarantine a shared multi-site spider.jar.
            if (bootGuard != null && bootGuardArmed && !guardedSha.isEmpty()) {
                bootGuard.markJarHealthy(guardedSha);
                bootGuardArmed = false;
            }
            pluginArtifact = artifact;
            pluginSha256 = resolvedSha;
            pluginLock = new Object();
            String className = "com.github.catvod.spider." + site.api.substring(4);
            boolean usingRequestedJar = primaryJar.equals(requestedJar);
            Map<String, String> approvedCreds =
                    usingRequestedJar
                            ? NetdiskCookieSync.approvedCredentials(
                                    unwrapApplication(app), config, site)
                            : Collections.<String, String>emptyMap();
            Thread caller = Thread.currentThread();
            ClassLoader previous = caller.getContextClassLoader();
            caller.setContextClassLoader(loader);
            try {
                Class<?> spiderType = loadSpiderClass(loader, site.api);
                className = spiderType.getName();
                // FTY/PG/DexNative spiders read files/mybd_cookie and spUtils during construction,
                // before init(). Attempt restore for any approved spider whose loader defines
                // DexNative (no-op when DexNative is absent).
                if (usingRequestedJar && !approvedCreds.isEmpty()) {
                    if (approvedCreds.containsKey("baidu")) {
                        restoreFtyBaiduSession(
                                unwrapApplication(app), loader, approvedCreds.get("baidu"));
                    }
                    restoreDexNativeSpUtilsSession(unwrapApplication(app), loader, approvedCreds);
                }
                Object candidate = spiderType.getDeclaredConstructor().newInstance();
                if (!(candidate instanceof Spider)) throw new IOException("插件父接口与当前宿主不兼容");
                spider = (Spider) candidate;
                spider.siteKey = rawSpiderSiteKey(site.key);
                synchronized (pluginLock) {
                    try {
                        spider.initApi(new com.github.catvod.crawler.SpiderApi());
                    } catch (Throwable ignored) {
                    }
                    Object ext =
                            usingRequestedJar
                                    ? NetdiskCookieSync.approvedExt(app, config, site)
                                    : site.ext;
                    verifiedPanAccountStore =
                            usingRequestedJar
                                    && "767edff08eb9cd63c69e3a82059cd5b4cbed082d5aa377370c9f857fe00de6dd"
                                            .equals(pluginSha256);
                    // Pan subclasses (and Guard wrappers delegating to a Pan subclass, e.g.
                    // WoGGGuard -> BaseSpiderGuard -> WoGG -> Pan) fetch each provider field as a
                    // URL during init. Only supply panFileExt when the user has already approved
                    // credentials for this site.
                    if (usingRequestedJar) {
                        Class<?> panClass = findPanClass(candidate, loader, className);
                        if (panClass != null) {
                            if (verifiedPanAccountStore || !approvedCreds.isEmpty()) {
                                Object panUpdated =
                                        NetdiskCookieSync.panFileExt(app, ext, approvedCreds);
                                if (panUpdated instanceof JSONObject) {
                                    ext = panUpdated;
                                } else if (!approvedCreds.isEmpty()
                                        && !Modifier.isAbstract(panClass.getModifiers())) {
                                    // Plain-URL or $$$ Pan subclasses (e.g. WoGG with a URL ext)
                                    // cannot receive a JSONObject in their own ext without
                                    // breaking site-URL parsing; prime Pan's static drive clients
                                    // directly so in-memory singletons refresh after cookie sync.
                                    Object panOnlyExt =
                                            NetdiskCookieSync.panFileExt(app, "", approvedCreds);
                                    if (panOnlyExt instanceof JSONObject
                                            && ((JSONObject) panOnlyExt).length() > 0) {
                                        String panOnlyJson = panOnlyExt.toString();
                                        if (shouldPrimePanHelper(
                                                resolvedSha, panClass.getName(), panOnlyJson)) {
                                            try {
                                                Object panHelper =
                                                        panClass.getDeclaredConstructor()
                                                                .newInstance();
                                                if (panHelper instanceof Spider) {
                                                    ((Spider) panHelper).init(app, panOnlyJson);
                                                    markPanHelperPrimed(
                                                            resolvedSha,
                                                            panClass.getName(),
                                                            panOnlyJson);
                                                }
                                            } catch (Throwable ignored) {
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    String extStr = ext == null ? "" : ext.toString();
                    spider.init(app, extStr);
                    if (usingRequestedJar && approvedCreds.containsKey("quark")) {
                        TvFtyQuarkSession.restore(
                                unwrapApplication(app),
                                approvedCreds.get("quark"),
                                site,
                                spider,
                                artifact,
                                resolvedSha);
                    }
                }
            } finally {
                caller.setContextClassLoader(previous);
            }
            activeJarDeclaration = primaryJar;
            activeProxyLoader = loader;
            Set<ClassLoader> discoveredLoaders = collectPluginLoaders(loader, spider);
            if (usingRequestedJar && !approvedCreds.isEmpty()) {
                Context baseCtx = unwrapApplication(app);
                for (ClassLoader cl : discoveredLoaders) {
                    if (cl == null || cl == loader) continue;
                    if (approvedCreds.containsKey("baidu")) {
                        restoreFtyBaiduSession(baseCtx, cl, approvedCreds.get("baidu"));
                    }
                    restoreDexNativeSpUtilsSession(baseCtx, cl, approvedCreds);
                }
            }
            syncPluginProxyPort(loader, ProxyAddress.port);
            syncPluginActivity(loader, MainActivity.activeActivity);
            diagnostic("loaded", className, null);
        } catch (Throwable error) {
            Throwable cause = unwrap(error);
            if (bootGuard != null && bootGuardArmed && !guardedSha.isEmpty()) {
                if (TvSpiderBootGuard.isArtifactFatalError(cause)) {
                    bootGuard.recordJarFailure(
                            guardedSha,
                            cause.getClass().getSimpleName(),
                            System.currentTimeMillis());
                } else {
                    bootGuard.cancelJarInit(guardedSha);
                }
            }
            diagnostic("load_failed", site.api, cause);
            String detail = safePluginErrorDetail(cause);
            throw new EngineException(
                    "扩展引擎初始化失败："
                            + cause.getClass().getSimpleName()
                            + (detail.isEmpty() ? "" : "（" + detail + "）")
                            + "。此来源尚未验证兼容。",
                    cause);
        }
    }

    private static boolean isBaseSpiderGuardClass(Class<?> clazz) {
        for (Class<?> c = clazz; c != null && c != Object.class; c = c.getSuperclass()) {
            if ("com.github.catvod.spider.BaseSpiderGuard".equals(c.getName())) return true;
        }
        return false;
    }

    private static void restoreDexNativeSpUtilsSession(
            Context context, ClassLoader loader, Map<String, String> approvedCreds) {
        if (context == null || loader == null || approvedCreds == null || approvedCreds.isEmpty()) {
            return;
        }
        try {
            Class<?> codec = Class.forName("com.github.catvod.spider.DexNative", false, loader);
            if (codec.getClassLoader() != loader) return;
            Method enc = codec.getMethod("encrypt", String.class);
            Method dec = null;
            try {
                dec = codec.getMethod("decrypt", String.class);
            } catch (NoSuchMethodException ignored) {
            }
            if (!Modifier.isStatic(enc.getModifiers()) || enc.getReturnType() != String.class) {
                return;
            }
            SharedPreferences sp = context.getSharedPreferences("spUtils", Context.MODE_PRIVATE);
            if (sp == null) return;
            Map<String, ?> all = sp.getAll();
            SharedPreferences.Editor ed = sp.edit();
            if (ed == null) return;
            boolean dirty = false;
            if (all != null && !all.isEmpty()) {
                for (Map.Entry<String, ?> entry : all.entrySet()) {
                    if (!(entry.getValue() instanceof String)) continue;
                    String key = entry.getKey();
                    String drive = NetdiskCookieSync.driveForJsonOrPrefKey(key);
                    if (drive == null || !NetdiskCookieSync.isCredentialLikeKey(key)) continue;
                    String cred = approvedCreds.get(drive);
                    if (cred == null || cred.trim().isEmpty()) continue;
                    String existing = ((String) entry.getValue()).trim();
                    if (cred.equals(existing)) continue;
                    if (dec != null && !existing.isEmpty() && existing.indexOf('=') <= 0) {
                        try {
                            Object plain = dec.invoke(null, existing);
                            if (cred.equals(plain)) continue;
                        } catch (Throwable ignored) {
                        }
                    }
                    Object cipherObj = enc.invoke(null, cred);
                    if (cipherObj instanceof String) {
                        String cipher = ((String) cipherObj).trim();
                        if (!cipher.isEmpty() && !cipher.equals(existing)) {
                            ed.putString(key, cipher);
                            dirty = true;
                        }
                    }
                }
            }
            String[][] canonicalSpKeys = {
                {"quark", "quark_ck"},
                {"uc", "uc_ck"},
                {"ali", "ali_token"},
                {"baidu", "baidu_ck"},
                {"baidu", "bd_cookie"}
            };
            boolean spFileExists = false;
            if (context.getFilesDir() != null && context.getFilesDir().getParentFile() != null) {
                spFileExists =
                        new File(
                                        new File(
                                                context.getFilesDir().getParentFile(),
                                                "shared_prefs"),
                                        "spUtils.xml")
                                .isFile();
            }
            if (spFileExists || (all != null && !all.isEmpty())) {
                for (String[] pair : canonicalSpKeys) {
                    if (all != null && all.containsKey(pair[1])) continue;
                    String cred = approvedCreds.get(pair[0]);
                    if (cred == null || cred.trim().isEmpty()) continue;
                    Object cipherObj = enc.invoke(null, cred);
                    if (cipherObj instanceof String && !((String) cipherObj).trim().isEmpty()) {
                        ed.putString(pair[1], ((String) cipherObj).trim());
                        dirty = true;
                    }
                }
            }
            if (dirty) ed.apply();
        } catch (Throwable ignored) {
        }
    }

    private static void restoreFtyBaiduSession(Context context, ClassLoader loader, String cookie) {
        if (context == null || loader == null || cookie == null || cookie.trim().isEmpty()) return;
        try {
            String bduss = "", stoken = "", ptoken = "";
            for (String part : cookie.split(";")) {
                String trimmed = part.trim();
                int eq = trimmed.indexOf('=');
                if (eq <= 0) continue;
                String k = trimmed.substring(0, eq).trim();
                String v = trimmed.substring(eq + 1).trim();
                if ("BDUSS".equalsIgnoreCase(k)) bduss = v;
                else if ("STOKEN".equalsIgnoreCase(k)) stoken = v;
                else if ("PTOKEN".equalsIgnoreCase(k)) ptoken = v;
            }
            if (bduss.isEmpty()) return;
            Class<?> codec = Class.forName("com.github.catvod.spider.DexNative", false, loader);
            if (codec.getClassLoader() != loader) return;
            File file = new File(context.getFilesDir(), "mybd_cookie");
            JSONObject existing = null;
            if (file.isFile() && file.length() > 0 && file.length() <= 65536) {
                try (FileInputStream fis = new FileInputStream(file)) {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = fis.read(buf)) > 0) baos.write(buf, 0, n);
                    String dec =
                            (String)
                                    codec.getMethod("decrypt", String.class)
                                            .invoke(
                                                    null,
                                                    new String(
                                                            baos.toByteArray(),
                                                            java.nio.charset.StandardCharsets
                                                                    .UTF_8));
                    if (dec != null && dec.trim().startsWith("{")) {
                        existing = new JSONObject(dec.trim());
                    }
                } catch (Throwable ignored) {
                }
            }
            boolean sameBduss = existing != null && bduss.equals(existing.optString("bduss"));
            JSONObject next = new JSONObject();
            next.put("bduss", bduss);
            next.put("devuid", sameBduss ? existing.optString("devuid") : "");
            next.put(
                    "stoken",
                    sameBduss && stoken.isEmpty() ? existing.optString("stoken") : stoken);
            next.put(
                    "ptoken",
                    sameBduss && ptoken.isEmpty() ? existing.optString("ptoken") : ptoken);
            if (existing != null
                    && next.optString("bduss").equals(existing.optString("bduss"))
                    && next.optString("stoken").equals(existing.optString("stoken"))
                    && next.optString("ptoken").equals(existing.optString("ptoken"))) {
                return;
            }
            String encrypted =
                    (String) codec.getMethod("encrypt", String.class).invoke(null, next.toString());
            if (encrypted == null || encrypted.isEmpty() || encrypted.contains(bduss)) return;
            File tmp = new File(context.getFilesDir(), "mybd_cookie.tmp");
            try (FileOutputStream out = new FileOutputStream(tmp, false)) {
                out.write(encrypted.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                out.flush();
            }
            if (!tmp.renameTo(file)) {
                try (FileOutputStream out = new FileOutputStream(file, false)) {
                    out.write(encrypted.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    out.flush();
                }
                tmp.delete();
            }
        } catch (Throwable ignored) {
        }
    }

    private static Class<?> findPanSuperclass(Class<?> clazz) {
        for (Class<?> parent = clazz; parent != null; parent = parent.getSuperclass()) {
            if ("com.github.catvod.spider.Pan".equals(parent.getName())) {
                return parent;
            }
        }
        return null;
    }

    private static Class<?> findPanClass(Object candidate, ClassLoader loader, String className) {
        if (candidate == null) return null;
        Class<?> direct = findPanSuperclass(candidate.getClass());
        if (direct != null) return direct;
        for (Class<?> c = candidate.getClass();
                c != null && c != Object.class;
                c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                try {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    Class<?> ft = f.getType();
                    if (!Spider.class.isAssignableFrom(ft) && ft != Object.class) continue;
                    f.setAccessible(true);
                    Object delegate = f.get(candidate);
                    if (delegate instanceof Spider) {
                        Class<?> pan = findPanSuperclass(delegate.getClass());
                        if (pan != null) return pan;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        if (loader != null && className != null && className.endsWith("Guard")) {
            try {
                Class<?> inner =
                        Class.forName(
                                className.substring(0, className.length() - 5), false, loader);
                Class<?> pan = findPanSuperclass(inner);
                if (pan != null) return pan;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static String safePluginErrorDetail(Throwable cause) {
        if (cause == null || cause.getMessage() == null) return "";
        String msg = cause.getMessage().trim();
        if (msg.isEmpty()) return "";
        msg = msg.replaceAll("(?i)https?://\\S+", "<url>");
        if (msg.length() > 80) msg = msg.substring(0, 80) + "…";
        return msg;
    }

    private static void evictCachedArtifact(
            Application app, String declaration, File artifact, String sha) {
        try {
            if (sha != null && !sha.isEmpty()) {
                LOADERS.remove(sha);
                VERIFIED_CACHE.remove(sha);
            }
            if (artifact != null && artifact.exists()) {
                artifact.setWritable(true);
                artifact.delete();
            }
            if (app != null && declaration != null && !declaration.isEmpty()) {
                File folder = new File(unwrapApplication(app).getFilesDir(), "csp");
                String key = hex(declaration.getBytes("UTF-8"));
                File identity = new File(folder, "selection-" + key + ".txt");
                if (identity.exists()) identity.delete();
            }
        } catch (Throwable ignored) {
        }
    }

    static String rawSpiderSiteKey(String key) {
        if (key == null) return "";
        String trimmed = key.trim();
        int sep = trimmed.lastIndexOf("::");
        if (sep > 0 && sep + 10 == trimmed.length()) {
            boolean allHex = true;
            for (int i = sep + 2; i < trimmed.length(); i++) {
                char c = trimmed.charAt(i);
                if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) {
                    allHex = false;
                    break;
                }
            }
            if (allHex) {
                return trimmed.substring(0, sep);
            }
        }
        return trimmed;
    }

    static DexClassLoader loader(Application app, File artifact, String sha) throws Exception {
        app = wrapPluginApplication(app);
        DexClassLoader fast = LOADERS.get(sha);
        if (fast != null) {
            return fast;
        }
        synchronized (lockForArtifactSha(sha)) {
            DexClassLoader existing = LOADERS.get(sha);
            if (existing != null) {
                collectPluginLoaders(existing, null);
                syncPluginActivity(existing, MainActivity.activeActivity);
                return existing;
            }
            File optimized = new File(app.getCodeCacheDir(), "csp-opt");
            if (!optimized.exists() && !optimized.mkdirs()) throw new IOException("无法创建插件私有目录");
            String librarySearchPath =
                    extractNativeLibraries(
                            artifact,
                            new File(app.getFilesDir(), "csp-lib/" + sha),
                            android.os.Build.SUPPORTED_ABIS,
                            isCurrentProcess64Bit());
            if (librarySearchPath != null && !librarySearchPath.isEmpty()) {
                NATIVE_LIB_SHAS.add(sha);
            }
            DexClassLoader loader =
                    new DexClassLoader(
                            artifact.getAbsolutePath(),
                            optimized.getAbsolutePath(),
                            librarySearchPath,
                            app.getClassLoader());
            prepareHostStorage(app);
            List<Object> before = lifecycleCallbacks(app);
            // Single-site JARs can implement only Spider.init(Context, String).
            java.lang.reflect.Method bootstrap = null;
            try {
                bootstrap =
                        loader.loadClass("com.github.catvod.spider.Init")
                                .getMethod("init", Context.class);
            } catch (ClassNotFoundException | NoSuchMethodException optionalBootstrapMissing) {
                // The selected spider still has to load and initialize successfully.
            }
            if (bootstrap != null) {
                syncPluginProxyPort(loader, ProxyAddress.port);
                Thread caller = Thread.currentThread();
                ClassLoader previous = caller.getContextClassLoader();
                caller.setContextClassLoader(loader);
                try {
                    bootstrap.invoke(null, app);
                } finally {
                    caller.setContextClassLoader(previous);
                }
            }
            collectPluginLoaders(loader, null);
            syncPluginProxyPort(loader, ProxyAddress.port);
            replayForegroundActivity(app, before);
            syncPluginActivity(loader, MainActivity.activeActivity);
            ALL_PLUGIN_LOADERS.add(loader);
            LOADERS.put(sha, loader);
            return loader;
        }
    }

    static boolean isCurrentProcess64Bit() {
        try {
            return android.os.Process.is64Bit();
        } catch (Throwable ignored) {
            String model = System.getProperty("sun.arch.data.model", "");
            if ("64".equals(model)) return true;
            if ("32".equals(model)) return false;
            String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
            return arch.contains("64") || arch.contains("aarch64");
        }
    }

    static List<String> selectCompatibleAbis(String[] supportedAbis, boolean is64Bit) {
        if (supportedAbis == null || supportedAbis.length == 0) return Collections.emptyList();
        List<String> result = new ArrayList<>();
        for (String raw : supportedAbis) {
            if (raw == null) continue;
            String abi = raw.trim();
            if (abi.isEmpty() || !abi.matches("[A-Za-z0-9_-]+")) continue;
            boolean abi64 = abi.contains("64");
            if (abi64 == is64Bit && !result.contains(abi)) {
                result.add(abi);
            }
        }
        return result;
    }

    static String extractNativeLibraries(
            File artifact, File baseDir, String[] supportedAbis, boolean is64Bit)
            throws IOException {
        if (artifact == null || !artifact.isFile() || baseDir == null) return null;
        List<String> candidateAbis = selectCompatibleAbis(supportedAbis, is64Bit);
        if (candidateAbis.isEmpty()) return null;

        try (ZipFile zip = new ZipFile(artifact)) {
            Map<String, Map<String, ZipEntry>> byAbi = new LinkedHashMap<>();
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                String name = entry.getName().replace('\\', '/');
                boolean fromLib = name.startsWith("lib/");
                boolean fromJni = !fromLib && name.startsWith("jni/");
                if (!fromLib && !fromJni) continue;
                String rest = name.substring(4);
                int slash = rest.indexOf('/');
                if (slash <= 0 || slash + 1 >= rest.length()) continue;
                String abi = rest.substring(0, slash);
                String soName = rest.substring(slash + 1);
                if (abi.contains("..") || soName.contains("..")) {
                    throw new IOException("插件原生库路径越界");
                }
                if (soName.indexOf('/') >= 0
                        || !abi.matches("[A-Za-z0-9_-]+")
                        || !soName.matches("[A-Za-z0-9._+-]+\\.so")) {
                    continue;
                }
                Map<String, ZipEntry> abiMap = byAbi.get(abi);
                if (abiMap == null) {
                    abiMap = new LinkedHashMap<>();
                    byAbi.put(abi, abiMap);
                }
                // Prefer standard lib/<abi>/*.so over jni/<abi>/*.so if both exist
                if (fromLib || !abiMap.containsKey(soName)) {
                    abiMap.put(soName, entry);
                }
            }

            String selectedAbi = null;
            Map<String, ZipEntry> selectedEntries = null;
            for (String candidate : candidateAbis) {
                Map<String, ZipEntry> found = byAbi.get(candidate);
                if (found != null && !found.isEmpty()) {
                    selectedAbi = candidate;
                    selectedEntries = found;
                    break;
                }
            }
            if (selectedAbi == null || selectedEntries == null) return null;

            File abiDir = new File(baseDir, selectedAbi);
            if (abiDir.isDirectory() && allNativeLibrariesPresent(abiDir, selectedEntries)) {
                for (String soName : selectedEntries.keySet()) {
                    File existingSo = new File(abiDir, soName);
                    existingSo.setReadable(true, true);
                    existingSo.setExecutable(true, true);
                    existingSo.setReadOnly();
                }
                abiDir.setReadable(true, true);
                abiDir.setExecutable(true, true);
                abiDir.setReadOnly();
                return abiDir.getAbsolutePath();
            }

            if (baseDir.exists()) baseDir.setWritable(true, true);
            if (abiDir.exists()) abiDir.setWritable(true, true);
            if (!abiDir.exists() && !abiDir.mkdirs()) {
                throw new IOException("无法创建插件原生库目录");
            }

            String canonicalPrefix = abiDir.getCanonicalPath() + File.separator;
            long totalExtracted = 0L;
            byte[] buf = new byte[8192];
            for (Map.Entry<String, ZipEntry> item : selectedEntries.entrySet()) {
                String soName = item.getKey();
                ZipEntry zipEntry = item.getValue();
                File target = new File(abiDir, soName);
                if (!target.getCanonicalPath().startsWith(canonicalPrefix)) {
                    throw new IOException("插件原生库路径越界");
                }
                if (target.exists()) {
                    target.setWritable(true, true);
                    if (!target.delete()) {
                        throw new IOException("无法更新插件原生库：" + soName);
                    }
                }
                File temp = File.createTempFile("native-", ".tmp", abiDir);
                try {
                    try (InputStream in = zip.getInputStream(zipEntry);
                            OutputStream out = new FileOutputStream(temp)) {
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            checkRequest();
                            totalExtracted += n;
                            if (totalExtracted > MAX_NATIVE_EXTRACT_BYTES) {
                                throw new IOException("插件原生库总大小超过限制");
                            }
                            out.write(buf, 0, n);
                        }
                    }
                    if (!temp.renameTo(target)) {
                        throw new IOException("无法写入插件原生库：" + soName);
                    }
                    target.setReadable(true, true);
                    target.setExecutable(true, true);
                    target.setReadOnly();
                } finally {
                    if (temp.exists()) temp.delete();
                }
            }

            abiDir.setReadable(true, true);
            abiDir.setExecutable(true, true);
            abiDir.setReadOnly();
            return abiDir.getAbsolutePath();
        }
    }

    private static boolean allNativeLibrariesPresent(File abiDir, Map<String, ZipEntry> expected) {
        for (Map.Entry<String, ZipEntry> entry : expected.entrySet()) {
            File so = new File(abiDir, entry.getKey());
            if (!so.isFile() || !so.canRead()) return false;
            long expectedSize = entry.getValue().getSize();
            if (expectedSize >= 0 && so.length() != expectedSize) return false;
        }
        return true;
    }

    static Set<ClassLoader> collectPluginLoaders(ClassLoader rootLoader, Object spiderInstance) {
        LinkedHashSet<ClassLoader> found = new LinkedHashSet<>();
        if (rootLoader != null) {
            found.add(rootLoader);
            try {
                Class<?> initClass =
                        Class.forName("com.github.catvod.spider.Init", false, rootLoader);
                for (String methodName : new String[] {"loader", "classLoader", "getClassLoader"}) {
                    try {
                        Method m = initClass.getDeclaredMethod(methodName);
                        if (Modifier.isStatic(m.getModifiers())
                                && ClassLoader.class.isAssignableFrom(m.getReturnType())) {
                            m.setAccessible(true);
                            Object inner = m.invoke(null);
                            if (inner instanceof ClassLoader) found.add((ClassLoader) inner);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                for (Field f : initClass.getDeclaredFields()) {
                    try {
                        if (Modifier.isStatic(f.getModifiers())
                                && ClassLoader.class.isAssignableFrom(f.getType())) {
                            f.setAccessible(true);
                            Object inner = f.get(null);
                            if (inner instanceof ClassLoader) found.add((ClassLoader) inner);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                for (Class<?> dc : initClass.getDeclaredClasses()) {
                    for (Field f : dc.getDeclaredFields()) {
                        try {
                            if (Modifier.isStatic(f.getModifiers())) {
                                f.setAccessible(true);
                                Object holder = f.get(null);
                                if (holder instanceof ClassLoader) {
                                    found.add((ClassLoader) holder);
                                } else if (holder != null) {
                                    for (Field hf : holder.getClass().getDeclaredFields()) {
                                        try {
                                            hf.setAccessible(true);
                                            Object v = hf.get(holder);
                                            if (v instanceof ClassLoader) {
                                                found.add((ClassLoader) v);
                                            }
                                        } catch (Throwable ignored) {
                                        }
                                    }
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (spiderInstance != null) {
            ClassLoader sc = spiderInstance.getClass().getClassLoader();
            if (sc != null) found.add(sc);
            for (Class<?> c = spiderInstance.getClass();
                    c != null && c != Object.class;
                    c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    try {
                        f.setAccessible(true);
                        Object val = f.get(spiderInstance);
                        if (val instanceof ClassLoader) {
                            found.add((ClassLoader) val);
                        } else if (val != null) {
                            ClassLoader vc = val.getClass().getClassLoader();
                            if (vc instanceof dalvik.system.BaseDexClassLoader
                                    && vc != CspEngine.class.getClassLoader()) {
                                found.add(vc);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        MainActivity active = MainActivity.activeActivity;
        if (active != null) {
            List<Object> cbs = lifecycleCallbacks(active.getApplication());
            if (cbs != null) {
                for (Object cb : cbs) {
                    if (cb == null) continue;
                    ClassLoader cbCl = cb.getClass().getClassLoader();
                    if (cbCl instanceof dalvik.system.BaseDexClassLoader
                            && cbCl != CspEngine.class.getClassLoader()) {
                        found.add(cbCl);
                    }
                    for (Field f : cb.getClass().getDeclaredFields()) {
                        try {
                            f.setAccessible(true);
                            Object innerCb = f.get(cb);
                            if (innerCb != null) {
                                ClassLoader icl = innerCb.getClass().getClassLoader();
                                if (icl instanceof dalvik.system.BaseDexClassLoader
                                        && icl != CspEngine.class.getClassLoader()) {
                                    found.add(icl);
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        }
        ALL_PLUGIN_LOADERS.addAll(found);
        return found;
    }

    private static final java.util.concurrent.ExecutorService ACTIVITY_SYNC_POOL =
            java.util.concurrent.Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "csp-activity-sync");
                        t.setDaemon(true);
                        return t;
                    });

    /**
     * Synchronizes the foreground Activity across all already-loaded plugin ClassLoaders without
     * ever contending on {@code LOADER_LOCK} or invoking third-party plugin {@code <clinit>} /
     * {@code Init.get()} / {@code Proxy.set()} synchronously on the Android main thread.
     */
    static void syncAllPluginActivities(final android.app.Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        final LinkedHashSet<ClassLoader> snapshot = new LinkedHashSet<>(LOADERS.values());
        synchronized (ALL_PLUGIN_LOADERS) {
            snapshot.addAll(ALL_PLUGIN_LOADERS);
        }
        if (snapshot.isEmpty()) return;
        final java.lang.ref.WeakReference<android.app.Activity> actRef =
                new java.lang.ref.WeakReference<>(activity);
        Runnable work =
                () -> {
                    android.app.Activity target = actRef.get();
                    if (target == null || target.isFinishing() || target.isDestroyed()) return;
                    int curPort = ProxyAddress.port;
                    for (ClassLoader loader : snapshot) {
                        boolean alreadySynced = false;
                        synchronized (SYNCED_ACTIVITY_BY_LOADER) {
                            java.lang.ref.WeakReference<android.app.Activity> ref =
                                    SYNCED_ACTIVITY_BY_LOADER.get(loader);
                            if (ref != null && ref.get() == target) {
                                alreadySynced = true;
                            }
                        }
                        syncPluginProxyPort(loader, curPort);
                        if (!alreadySynced) {
                            syncPluginActivity(loader, target);
                            synchronized (SYNCED_ACTIVITY_BY_LOADER) {
                                SYNCED_ACTIVITY_BY_LOADER.put(
                                        loader, new java.lang.ref.WeakReference<>(target));
                            }
                        }
                    }
                };
        if (Looper.getMainLooper() != null && Looper.myLooper() == Looper.getMainLooper()) {
            ACTIVITY_SYNC_POOL.execute(work);
        } else {
            work.run();
        }
    }

    static void syncPluginActivity(ClassLoader loader, android.app.Activity activity) {
        if (loader == null || activity == null || activity.isFinishing() || activity.isDestroyed())
            return;
        for (ClassLoader cl : collectPluginLoaders(loader, null)) {
            for (String initName :
                    new String[] {
                        "com.github.catvod.spider.Init",
                        "com.github.catvod.spider.InitOrigin",
                        "com.github.catvod.spider.AwInit"
                    }) {
                try {
                    Class<?> initClass = Class.forName(initName, false, cl);
                    syncSingleInitClass(initClass, activity);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void syncSingleInitClass(Class<?> initClass, android.app.Activity activity) {
        if (initClass == null || activity == null) return;
        Object instance = null;
        try {
            Method getMethod = initClass.getDeclaredMethod("get");
            getMethod.setAccessible(true);
            instance = getMethod.invoke(null);
        } catch (Throwable ignored) {
        }
        if (instance == null) {
            for (Field f : initClass.getDeclaredFields()) {
                try {
                    if (Modifier.isStatic(f.getModifiers())
                            && initClass.isAssignableFrom(f.getType())) {
                        f.setAccessible(true);
                        instance = f.get(null);
                        if (instance != null) break;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        if (instance == null) {
            for (Class<?> inner : initClass.getDeclaredClasses()) {
                for (Field f : inner.getDeclaredFields()) {
                    try {
                        if (Modifier.isStatic(f.getModifiers())
                                && initClass.isAssignableFrom(f.getType())) {
                            f.setAccessible(true);
                            instance = f.get(null);
                            if (instance != null) break;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (instance != null) break;
            }
        }
        bindActivityFields(initClass, null, activity);
        if (instance != null) {
            bindActivityFields(initClass, instance, activity);
        }
        for (Method m : initClass.getDeclaredMethods()) {
            try {
                Class<?>[] params = m.getParameterTypes();
                if (params.length == 1
                        && params[0].isAssignableFrom(android.app.Activity.class)
                        && m.getName().toLowerCase(Locale.ROOT).contains("activity")) {
                    m.setAccessible(true);
                    final Method targetMethod = m;
                    final Object targetInstance =
                            Modifier.isStatic(m.getModifiers()) ? null : instance;
                    if (!Modifier.isStatic(m.getModifiers()) && targetInstance == null) continue;
                    Runnable invoke =
                            () -> {
                                try {
                                    if (!activity.isFinishing() && !activity.isDestroyed()) {
                                        targetMethod.invoke(targetInstance, activity);
                                    }
                                } catch (Throwable ignored) {
                                }
                            };
                    new Handler(Looper.getMainLooper()).post(invoke);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void bindActivityFields(
            Class<?> clazz, Object target, android.app.Activity activity) {
        if (clazz == null || activity == null) return;
        for (Field f : clazz.getDeclaredFields()) {
            try {
                boolean isStatic = Modifier.isStatic(f.getModifiers());
                if (target == null && !isStatic) continue;
                if (target != null && isStatic) continue;
                Class<?> type = f.getType();
                if (android.app.Activity.class.isAssignableFrom(type)) {
                    f.setAccessible(true);
                    f.set(target, activity);
                } else if (Application.class.isAssignableFrom(type)) {
                    f.setAccessible(true);
                    f.set(target, wrapPluginApplication(activity.getApplication()));
                } else if (java.lang.ref.WeakReference.class.isAssignableFrom(type)) {
                    f.setAccessible(true);
                    Object current = f.get(target);
                    Object refVal =
                            current instanceof java.lang.ref.WeakReference
                                    ? ((java.lang.ref.WeakReference<?>) current).get()
                                    : null;
                    if (refVal == null
                            || refVal instanceof android.app.Activity
                            || f.getName().toLowerCase(Locale.ROOT).contains("activity")) {
                        f.set(target, new java.lang.ref.WeakReference<>(activity));
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    static void initPluginProxy(ClassLoader loader) {
        if (loader == null) return;
        for (ClassLoader cl : collectPluginLoaders(loader, null)) {
            if (!INITIALIZED_PROXY_LOADERS.add(cl)) continue;
            for (String proxyClassName :
                    new String[] {
                        "com.github.catvod.spider.Proxy", "com.github.catvod.spider.ProxyOrigin"
                    }) {
                try {
                    Class<?> proxyClass = Class.forName(proxyClassName, false, cl);
                    Method initMethod = proxyClass.getMethod("init");
                    if (Modifier.isStatic(initMethod.getModifiers())) {
                        initMethod.invoke(null);
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static int evictPureDexLoadersForCookieSync() {
        TvFtyQuarkSession.clearRestoredAccounts();
        TvCloudShareResolver.clearAllLeases();
        TvUcTvOpenApi.clearRefreshedCache();
        int evicted = 0;
        List<String> shas = new ArrayList<>(LOADERS.keySet());
        for (String sha : shas) {
            if (sha == null || NATIVE_LIB_SHAS.contains(sha)) {
                // Never drop a ClassLoader that loaded native .so libs: reloading the same
                // .so in a second ClassLoader throws UnsatisfiedLinkError on Android.
                continue;
            }
            synchronized (lockForArtifactSha(sha)) {
                if (NATIVE_LIB_SHAS.contains(sha)) continue;
                DexClassLoader cl = LOADERS.remove(sha);
                if (cl != null) {
                    ALL_PLUGIN_LOADERS.remove(cl);
                    INITIALIZED_PROXY_LOADERS.remove(cl);
                    if (activeProxyLoader == cl) activeProxyLoader = null;
                    evicted++;
                }
            }
        }
        return evicted;
    }

    static void syncAllPluginProxyPorts(int port) {
        if (port <= 0) return;
        syncPluginProxyPort(null, port);
        List<ClassLoader> snapshot;
        synchronized (ALL_PLUGIN_LOADERS) {
            snapshot = new ArrayList<>(ALL_PLUGIN_LOADERS);
        }
        for (ClassLoader cl : snapshot) {
            syncPluginProxyPort(cl, port);
        }
    }

    static void syncPluginProxyPort(ClassLoader loader, int port) {
        if (port > 0) {
            try {
                Class.forName("com.github.catvod.Proxy")
                        .getMethod("set", int.class)
                        .invoke(null, port);
            } catch (Throwable ignored) {
            }
        }
        if (loader == null || port <= 0) return;
        for (ClassLoader cl : collectPluginLoaders(loader, null)) {
            for (String proxyClassName :
                    new String[] {
                        "com.github.catvod.spider.Proxy", "com.github.catvod.spider.ProxyOrigin"
                    }) {
                try {
                    Class<?> proxyClass = Class.forName(proxyClassName, false, cl);
                    try {
                        proxyClass.getMethod("set", int.class).invoke(null, port);
                        continue;
                    } catch (Throwable ignored) {
                    }
                    boolean matchedNamedPort = false;
                    Field singleStaticIntField = null;
                    int staticIntCount = 0;
                    for (Field f : proxyClass.getDeclaredFields()) {
                        int mods = f.getModifiers();
                        if (Modifier.isStatic(mods)
                                && (f.getType() == int.class || f.getType() == Integer.class)) {
                            if (!Modifier.isFinal(mods)) {
                                singleStaticIntField = f;
                                staticIntCount++;
                            }
                            if (f.getName().toLowerCase(Locale.ROOT).contains("port")) {
                                f.setAccessible(true);
                                if (f.getType() == int.class) f.setInt(null, port);
                                else f.set(null, port);
                                matchedNamedPort = true;
                            }
                        }
                    }
                    // ProGuarded CatVod JARs rename Proxy.port to a single `private static int a`.
                    if (!matchedNamedPort && staticIntCount == 1 && singleStaticIntField != null) {
                        singleStaticIntField.setAccessible(true);
                        if (singleStaticIntField.getType() == int.class) {
                            singleStaticIntField.setInt(null, port);
                        } else {
                            singleStaticIntField.set(null, port);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * Extensions written for TVBox-style hosts expect the usual private folders and a "tv"
     * database directory to exist. Missing ones made the extension's own setup stop half way.
     */
    static void prepareHostStorage(Application app) {
        try {
            NetdiskCookieSync.repairPoisonedSpiderPrefs(unwrapApplication(app));
            File files = app.getFilesDir(), cache = app.getCacheDir();
            if (files != null && !files.exists()) files.mkdirs();
            if (cache != null && !cache.exists()) cache.mkdirs();
            if (files != null) {
                File privateTv = new File(files, "TV");
                if (!privateTv.exists()) privateTv.mkdirs();
            }
            File extFiles = app.getExternalFilesDir(null);
            if (extFiles != null) {
                File extAppTv = new File(extFiles, "TV");
                if (!extAppTv.exists()) extAppTv.mkdirs();
            }
            boolean canWriteExternal =
                    hasGrantedAllFilesAccess()
                            || android.os.Build.VERSION.SDK_INT < 23
                            || app.checkSelfPermission(
                                            android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
            if (canWriteExternal) {
                File extRoot = android.os.Environment.getExternalStorageDirectory();
                if (extRoot != null) {
                    File sharedTv = new File(extRoot, "TV");
                    if (!sharedTv.exists()) sharedTv.mkdirs();
                }
            }
            File database = app.getDatabasePath("tv");
            File folder = database.getParentFile();
            if (folder != null && !folder.exists()) folder.mkdirs();
        } catch (Throwable error) {
            AppLog.w("CspEngine", "prepare host storage failed", error);
        }
    }

    @SuppressWarnings("unchecked")
    static List<Object> lifecycleCallbacks(Application app) {
        try {
            Application raw = unwrapApplication(app);
            Field field = Application.class.getDeclaredField("mActivityLifecycleCallbacks");
            field.setAccessible(true);
            Object value = field.get(raw);
            if (value instanceof List)
                synchronized (value) {
                    return new ArrayList<>((List<Object>) value);
                }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * The extension registers lifecycle callbacks when it is first loaded, which is after the
     * app screen is already open. Tell only those new callbacks about the visible screen, so
     * login dialogs have a window to attach to instead of crashing on a missing activity.
     */
    static void replayForegroundActivity(Application app, List<Object> before) {
        if (before == null) return;
        final Application rawApp = unwrapApplication(app);
        List<Object> after = lifecycleCallbacks(rawApp);
        if (after == null) return;
        final List<Application.ActivityLifecycleCallbacks> rawCallbacks = new ArrayList<>();
        for (Object callback : after)
            if (!before.contains(callback)
                    && callback instanceof Application.ActivityLifecycleCallbacks) {
                rawCallbacks.add((Application.ActivityLifecycleCallbacks) callback);
            }
        android.os.Handler mainHandler = new android.os.Handler(android.os.Looper.getMainLooper());
        if (!rawCallbacks.isEmpty()) {
            mainHandler.post(
                    () -> {
                        List<Application.ActivityLifecycleCallbacks> added = new ArrayList<>();
                        for (Application.ActivityLifecycleCallbacks rawCb : rawCallbacks) {
                            Application.ActivityLifecycleCallbacks safeCb =
                                    wrapLifecycleCallback(rawCb);
                            try {
                                rawApp.unregisterActivityLifecycleCallbacks(rawCb);
                                rawApp.registerActivityLifecycleCallbacks(safeCb);
                            } catch (Throwable ignored) {
                            }
                            added.add(safeCb);
                        }
                        MainActivity activity = MainActivity.activeActivity;
                        if (activity == null || activity.isFinishing() || activity.isDestroyed())
                            return;
                        for (Application.ActivityLifecycleCallbacks callback : added)
                            try {
                                callback.onActivityCreated(activity, null);
                                callback.onActivityStarted(activity);
                                callback.onActivityResumed(activity);
                            } catch (Throwable error) {
                                AppLog.w("CspEngine", "extension lifecycle replay failed", error);
                            }
                    });
        }
        mainHandler.postDelayed(() -> syncAllPluginActivities(MainActivity.activeActivity), 350);
    }

    private static Application.ActivityLifecycleCallbacks wrapLifecycleCallback(
            final Application.ActivityLifecycleCallbacks delegate) {
        if (delegate != null) {
            ClassLoader dcl = delegate.getClass().getClassLoader();
            if (dcl instanceof dalvik.system.BaseDexClassLoader
                    && dcl != CspEngine.class.getClassLoader()) {
                ALL_PLUGIN_LOADERS.add(dcl);
            }
        }
        return new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityCreated(android.app.Activity a, android.os.Bundle b) {
                try {
                    delegate.onActivityCreated(a, b);
                } catch (Throwable e) {
                    AppLog.w("CspEngine", "plugin onActivityCreated failed", e);
                }
            }

            @Override
            public void onActivityStarted(android.app.Activity a) {
                try {
                    delegate.onActivityStarted(a);
                } catch (Throwable e) {
                    AppLog.w("CspEngine", "plugin onActivityStarted failed", e);
                }
            }

            @Override
            public void onActivityResumed(android.app.Activity a) {
                try {
                    delegate.onActivityResumed(a);
                } catch (Throwable e) {
                    AppLog.w("CspEngine", "plugin onActivityResumed failed", e);
                }
            }

            @Override
            public void onActivityPaused(android.app.Activity a) {
                if (MainActivity.activeActivity != null && MainActivity.activeActivity != a) return;
                try {
                    delegate.onActivityPaused(a);
                } catch (Throwable e) {
                    AppLog.w("CspEngine", "plugin onActivityPaused failed", e);
                }
            }

            @Override
            public void onActivityStopped(android.app.Activity a) {
                if (MainActivity.activeActivity != null && MainActivity.activeActivity != a) return;
                try {
                    delegate.onActivityStopped(a);
                } catch (Throwable e) {
                    AppLog.w("CspEngine", "plugin onActivityStopped failed", e);
                }
            }

            @Override
            public void onActivitySaveInstanceState(android.app.Activity a, android.os.Bundle b) {
                try {
                    delegate.onActivitySaveInstanceState(a, b);
                } catch (Throwable e) {
                    AppLog.w("CspEngine", "plugin onActivitySaveInstanceState failed", e);
                }
            }

            @Override
            public void onActivityDestroyed(android.app.Activity a) {
                if (MainActivity.activeActivity != null && MainActivity.activeActivity != a) return;
                try {
                    delegate.onActivityDestroyed(a);
                } catch (Throwable e) {
                    AppLog.w("CspEngine", "plugin onActivityDestroyed failed", e);
                }
            }
        };
    }

    public static boolean eligible(Cms.Site s) {
        if (s == null || s.type != 3 || s.api == null) return false;
        String api = s.api;
        int len = api.length();
        if (len <= 4 || !api.startsWith("csp_")) return false;
        for (int i = 4; i < len; i++) {
            char c = api.charAt(i);
            boolean ok =
                    (c >= 'A' && c <= 'Z')
                            || (c >= 'a' && c <= 'z')
                            || (c >= '0' && c <= '9')
                            || c == '_'
                            || c == '$'
                            || c == '.';
            if (!ok) return false;
        }
        return true;
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, String>
            PRIMED_PAN_EXT_BY_CLASS = new java.util.concurrent.ConcurrentHashMap<>();

    static boolean shouldPrimePanHelper(String sha, String panClassName, String panExtJson) {
        if (sha == null || sha.isEmpty() || panClassName == null || panClassName.isEmpty()) {
            return true;
        }
        String key = sha + ":" + panClassName;
        String material =
                NetdiskCookieSync.credentialMutationEpoch()
                        + "\u0000"
                        + (panExtJson == null ? "" : panExtJson);
        String fp;
        try {
            fp = hex(material.getBytes("UTF-8"));
        } catch (Exception ignored) {
            fp = String.valueOf(material.hashCode());
        }
        String prev = PRIMED_PAN_EXT_BY_CLASS.get(key);
        return !fp.equals(prev);
    }

    static void markPanHelperPrimed(String sha, String panClassName, String panExtJson) {
        if (sha == null || sha.isEmpty() || panClassName == null || panClassName.isEmpty()) return;
        String key = sha + ":" + panClassName;
        String material =
                NetdiskCookieSync.credentialMutationEpoch()
                        + "\u0000"
                        + (panExtJson == null ? "" : panExtJson);
        String fp;
        try {
            fp = hex(material.getBytes("UTF-8"));
        } catch (Exception ignored) {
            fp = String.valueOf(material.hashCode());
        }
        PRIMED_PAN_EXT_BY_CLASS.put(key, fp);
    }

    static void clearPrimedPanHelpers() {
        PRIMED_PAN_EXT_BY_CLASS.clear();
    }

    static boolean hasCachedArtifact(Context app, String declaration) {
        if (app == null || declaration == null || declaration.trim().isEmpty()) return false;
        Context base = app instanceof Application ? unwrapApplication((Application) app) : app;
        File filesDir = base.getFilesDir();
        return filesDir != null && selectedContentId(filesDir, declaration) != null;
    }

    static void resetActiveProxy() {
        activeProxyLoader = null;
        activeJarDeclaration = "";
        PRIMED_PAN_EXT_BY_CLASS.clear();
    }

    private static boolean isUsableProxyResult(Object[] res) {
        if (res == null || res.length < 3) return false;
        if (res[0] instanceof Number && ((Number) res[0]).intValue() >= 400) return false;
        Object body = res[2];
        if (body == null) return false;
        if (body instanceof String) return !((String) body).trim().isEmpty();
        if (body instanceof byte[]) return ((byte[]) body).length > 0;
        if (body instanceof ByteArrayInputStream) {
            return ((ByteArrayInputStream) body).available() > 0;
        }
        return true;
    }

    private static Object[] invokeProxyOnLoader(ClassLoader rootLoader, Map<String, String> params)
            throws Throwable {
        Throwable last = null;
        Object[] fallbackResult = null;
        String doVal = params == null ? "" : String.valueOf(params.get("do"));
        boolean isDanmuRoute = doVal != null && doVal.toLowerCase(Locale.ROOT).contains("danm");
        for (ClassLoader cl : collectPluginLoaders(rootLoader, null)) {
            for (String proxyClassName :
                    new String[] {
                        "com.github.catvod.spider.Proxy", "com.github.catvod.spider.ProxyOrigin"
                    }) {
                try {
                    Class<?> proxyCls = Class.forName(proxyClassName, false, cl);
                    Method m = proxyCls.getMethod("proxy", Map.class);
                    Object raw = m.invoke(null, params);
                    if (raw instanceof Object[]) {
                        Object[] arr = (Object[]) raw;
                        boolean nonEmptyStream = true;
                        if (isDanmuRoute && arr.length > 2 && arr[2] instanceof InputStream) {
                            InputStream is = (InputStream) arr[2];
                            try {
                                byte[] peek = new byte[4096];
                                int read = is.read(peek);
                                if (read <= 0) {
                                    nonEmptyStream = false;
                                    try {
                                        is.close();
                                    } catch (Throwable ignored) {
                                    }
                                    arr = arr.clone();
                                    arr[2] = new ByteArrayInputStream(new byte[0]);
                                } else {
                                    arr = arr.clone();
                                    arr[2] =
                                            new SequenceInputStream(
                                                    new ByteArrayInputStream(peek, 0, read), is);
                                }
                            } catch (Throwable peekErr) {
                                nonEmptyStream = false;
                                last = peekErr;
                            }
                        }
                        if (nonEmptyStream && isUsableProxyResult(arr)) return arr;
                        if (fallbackResult == null) fallbackResult = arr;
                    }
                } catch (ClassNotFoundException | NoSuchMethodException ignored) {
                } catch (InvocationTargetException ite) {
                    last = unwrap(ite);
                } catch (Throwable t) {
                    last = t;
                }
            }
        }
        if (fallbackResult != null) return fallbackResult;
        if (last != null) throw last;
        return null;
    }

    public static Object[] proxy(Application app, Cms.Config config, Map<String, String> params)
            throws Exception {
        if (params != null) {
            String doKey = params.get("do");
            if (TvFtyBaiduStream.ACTION.equalsIgnoreCase(doKey)) {
                return TvFtyBaiduStream.resolve(params.get("stream"), params);
            }
            if (TvCloudShareResolver.ACTION.equalsIgnoreCase(doKey)) {
                return TvCloudShareResolver.resolveLease(params.get("lease"), params);
            }
        }
        LinkedHashSet<ClassLoader> candidates = new LinkedHashSet<>();
        if (lastPlayerLoader != null) {
            candidates.add(lastPlayerLoader);
        }
        if (activeProxyLoader != null) {
            candidates.add(activeProxyLoader);
        } else if (activeJarDeclaration != null && !activeJarDeclaration.trim().isEmpty()) {
            try {
                File artifact = obtain(app, activeJarDeclaration);
                String sha = verifiedShaForFile(artifact);
                if (sha == null) sha = digest(artifact, "SHA-256");
                DexClassLoader loaded = loader(app, artifact, sha);
                activeProxyLoader = loaded;
                candidates.add(loaded);
            } catch (Exception ignored) {
            }
        }
        if (config != null && config.spider != null && !config.spider.trim().isEmpty()) {
            try {
                File mainArtifact = obtain(app, config.spider);
                String sha = verifiedShaForFile(mainArtifact);
                if (sha == null) sha = digest(mainArtifact, "SHA-256");
                DexClassLoader mainLoader = loader(app, mainArtifact, sha);
                candidates.add(mainLoader);
                if (activeProxyLoader == null) activeProxyLoader = mainLoader;
            } catch (Exception e) {
                if (candidates.isEmpty()) throw e;
            }
        }
        synchronized (ALL_PLUGIN_LOADERS) {
            candidates.addAll(ALL_PLUGIN_LOADERS);
        }
        // playerContent may call its own HTTP proxy synchronously. Holding its
        // catalogue lock here would deadlock that reentrant network request.
        Throwable lastError = null;
        Object[] fallbackResult = null;
        for (ClassLoader candidate : candidates) {
            syncPluginProxyPort(candidate, ProxyAddress.port);
            initPluginProxy(candidate);
            syncPluginActivity(candidate, MainActivity.activeActivity);
            try {
                Object[] res = invokeProxyOnLoader(candidate, params);
                if (isUsableProxyResult(res)) return res;
                if (fallbackResult == null && res != null) fallbackResult = res;
            } catch (Throwable t) {
                lastError = t;
            }
        }
        if (fallbackResult != null) return fallbackResult;
        if (lastError != null) throw new IOException("来源代理执行失败", lastError);
        return null;
    }

    public static final class EngineException extends Exception {
        EngineException(String message, Throwable t) {
            super(message, t);
        }
    }

    private interface Call {
        String run() throws Exception;
    }

    private String call(String operation, Call c) throws Exception {
        return call(operation, c, true);
    }

    private String call(String operation, Call c, boolean cmsObject) throws Exception {
        if (closed.get()) throw new IOException("扩展来源已关闭");
        try (TvSpiderReaper.Lease ignored = TvSpiderReaper.GLOBAL.acquire(spider)) {
            if (closed.get()) throw new IOException("扩展来源已关闭");
            synchronized (pluginLock) {
                try {
                    if ("player".equals(operation)
                            || "detail".equals(operation)
                            || "action".equals(operation)) {
                        syncAllPluginActivities(MainActivity.activeActivity);
                    }
                    String result = c.run();
                    if (result == null || result.trim().isEmpty()) throw new IOException("插件返回空结果");
                    if (cmsObject) new JSONObject(result);
                    if ("player".equals(operation) || "action".equals(operation)) {
                        diagnostic(operation + "_ok", site.api, null);
                    }
                    return result;
                } catch (Throwable t) {
                    Throwable error = unwrap(t);
                    if (!"player_prefetch".equals(operation)
                            && !"category_prefetch".equals(operation)
                            && !(error instanceof InterruptedException)
                            && !(error instanceof InterruptedIOException)) {
                        diagnostic(operation + "_failed", site.api, error);
                    }
                    throw new EngineException(
                            "扩展来源请求失败：" + error.getClass().getSimpleName() + "。请检查来源或稍后重试。", error);
                }
            }
        }
    }

    private void ensureConfigHomeWarmed() {
        if (homeWarmed || !SourceController.isConfigOrNetdiskSite(site)) return;
        homeWarmed = true;
        try {
            spider.homeContent(true);
        } catch (Throwable ignored) {
        }
    }

    static Spider unwrapSpiderDelegate(Spider root) {
        if (root == null) return null;
        Spider current = root;
        for (int depth = 0; depth < 4; depth++) {
            Spider next = null;
            for (Class<?> c = current.getClass();
                    c != null && c != Object.class && c != Spider.class;
                    c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    try {
                        f.setAccessible(true);
                        Object val = f.get(current);
                        if (val instanceof Spider && val != current) {
                            next = (Spider) val;
                            break;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (next != null) break;
            }
            if (next == null) break;
            current = next;
        }
        return current;
    }

    static Class<?> loadSpiderClass(ClassLoader loader, String api) throws ClassNotFoundException {
        List<String> candidates = PanSearchSupport.resolveSpiderClassNameCandidates(api);
        ClassNotFoundException firstErr = null;
        for (String name : candidates) {
            try {
                return loader.loadClass(name);
            } catch (ClassNotFoundException e) {
                if (firstErr == null) firstErr = e;
            }
        }
        if (firstErr != null) throw firstErr;
        throw new ClassNotFoundException(api == null ? "" : api);
    }

    public String home() throws Exception {
        String res =
                call(
                        "home",
                        () -> {
                            String raw = spider.homeContent(true);
                            return raw == null || raw.trim().isEmpty()
                                    ? "{\"class\":[],\"list\":[]}"
                                    : raw;
                        });
        homeWarmed = true;
        return res;
    }

    public String homeVideos() throws Exception {
        return call(
                "recommendations",
                () -> {
                    String raw = spider.homeVideoContent();
                    return raw == null || raw.trim().isEmpty() ? "{\"list\":[]}" : raw;
                });
    }

    public String liveContent(String url) throws Exception {
        return call("live", () -> spider.liveContent(url), false);
    }

    public String category(String id, int page) throws Exception {
        return category(id, page, Collections.emptyMap());
    }

    public String category(String id, int page, Map<String, String> filters) throws Exception {
        HashMap<String, String> values = new HashMap<>(filters);
        return call(
                "category",
                () -> {
                    String raw = spider.categoryContent(id, "" + page, true, values);
                    return raw == null || raw.trim().isEmpty() ? "{\"list\":[]}" : raw;
                });
    }

    @Override
    public String categoryPrefetch(String id, int page) throws Exception {
        final HashMap<String, String> values = new HashMap<>();
        return call(
                "category_prefetch",
                () -> {
                    IN_PREFETCH_CALL.set(Boolean.TRUE);
                    ACTIVE_PREFETCH_CALLS.incrementAndGet();
                    int qrLeaseId =
                            beginManagedPlaybackResolveReflectively(
                                    site != null ? site.key : "", "");
                    boolean cancelled = false;
                    try {
                        String raw = spider.categoryContent(id, "" + page, true, values);
                        if (qrLeaseId > 0) {
                            boolean triedQr = endManagedPlaybackResolveReflectively(qrLeaseId);
                            qrLeaseId = 0;
                            if (triedQr) return "{\"list\":[]}";
                        }
                        return raw == null || raw.trim().isEmpty() ? "{\"list\":[]}" : raw;
                    } catch (InterruptedException | InterruptedIOException cancelledErr) {
                        cancelled = true;
                        throw cancelledErr;
                    } finally {
                        IN_PREFETCH_CALL.remove();
                        ACTIVE_PREFETCH_CALLS.decrementAndGet();
                        if (qrLeaseId > 0) {
                            if (cancelled || Thread.currentThread().isInterrupted()) {
                                cancelManagedPlaybackResolveReflectively(qrLeaseId);
                            } else {
                                endManagedPlaybackResolveReflectively(qrLeaseId);
                            }
                        }
                    }
                });
    }

    private static boolean isGenericPlaceholderVodId(String rawId) {
        if (rawId == null) return true;
        String s = rawId.trim().toLowerCase(Locale.ROOT);
        return s.isEmpty()
                || "0".equals(s)
                || "1".equals(s)
                || "vod".equals(s)
                || "detail".equals(s)
                || "play".equals(s)
                || "null".equals(s)
                || "undefined".equals(s);
    }

    private String requestSpiderDetail(String id) throws Exception {
        // Some JARs consume or rewrite this list while resolving folders and detail actions.
        ArrayList<String> ids = new ArrayList<>(1);
        ids.add(id);
        String detailJson = spider.detailContent(ids);
        if (id != null && !id.trim().isEmpty()) {
            lastDetailVodId = id.trim();
        }
        return detailJson;
    }

    public String detail(String id) throws Exception {
        return call(
                "detail",
                () -> {
                    ClassLoader spiderLoader = spider.getClass().getClassLoader();
                    if (spiderLoader instanceof DexClassLoader) {
                        activeProxyLoader = (DexClassLoader) spiderLoader;
                    }
                    initPluginProxy(spiderLoader);
                    try {
                        return requestSpiderDetail(id);
                    } catch (Throwable t) {
                        Throwable cause = unwrap(t);
                        if (SourceController.isConfigOrNetdiskSite(site)
                                && cause.getClass().getSimpleName().contains("JsonSyntax")) {
                            String act = spider.action(id);
                            if (act == null || act.trim().isEmpty()) {
                                return "{\"list\":[]}";
                            }
                            return act;
                        }
                        if (t instanceof Exception) throw (Exception) t;
                        throw new RuntimeException(t);
                    }
                });
    }

    public String search(String keyword, int page) throws Exception {
        return search(keyword, page, false);
    }

    String checkSearch(String keyword) throws Exception {
        return search(keyword, 1, true);
    }

    static boolean isBlankOrEmptySearchPayload(String raw) {
        if (raw == null) return true;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return true;
        try {
            return Cms.listing(trimmed).videos.isEmpty();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isSearchAbortError(Throwable err) {
        if (err == null) return false;
        return err instanceof InterruptedIOException
                || err instanceof InterruptedException
                || Thread.currentThread().isInterrupted();
    }

    private static boolean overridesSearchTwoArg(Spider spider) {
        try {
            return spider.getClass()
                            .getMethod("searchContent", String.class, boolean.class)
                            .getDeclaringClass()
                    != Spider.class;
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static boolean overridesSearchThreeArg(Spider spider) {
        try {
            return spider.getClass()
                            .getMethod("searchContent", String.class, boolean.class, String.class)
                            .getDeclaringClass()
                    != Spider.class;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private String search(String keyword, int page, boolean requireResponse) throws Exception {
        return call(
                "search",
                () -> {
                    Throwable lastError = null;
                    String raw = null;
                    boolean quick = site != null && site.quickSearch;
                    boolean fastSearch = RequestScope.isSearchFastFail();
                    if (page <= 1) {
                        boolean hasTwoArg = overridesSearchTwoArg(spider);
                        boolean hasThreeArg = overridesSearchThreeArg(spider);
                        if (requireResponse && !hasTwoArg && !hasThreeArg) {
                            throw new IOException("插件未提供搜索接口");
                        }
                        if (!hasTwoArg && hasThreeArg) {
                            long c1Start = System.nanoTime();
                            try {
                                raw = spider.searchContent(keyword, quick, "1");
                            } catch (Throwable t) {
                                lastError = unwrap(t);
                                if (isSearchAbortError(lastError)) {
                                    if (lastError instanceof Exception) throw (Exception) lastError;
                                    throw new InterruptedIOException("搜索已取消");
                                }
                            }
                            long c1Ms =
                                    java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(
                                            System.nanoTime() - c1Start);
                            if (isBlankOrEmptySearchPayload(raw)
                                    && !isSearchAbortError(lastError)
                                    && (!fastSearch
                                            || (c1Ms < 6000L
                                                    && RequestScope.remainingBudgetMs()
                                                            >= 1500L))) {
                                try {
                                    String alt = spider.searchContent(keyword, !quick, "1");
                                    if (!isBlankOrEmptySearchPayload(alt)) {
                                        raw = alt;
                                        lastError = null;
                                    }
                                } catch (Throwable t) {
                                    if (lastError == null) lastError = unwrap(t);
                                }
                            }
                        } else {
                            boolean signatureUnsupported = false;
                            long c1Start = System.nanoTime();
                            try {
                                raw = spider.searchContent(keyword, quick);
                            } catch (NoSuchMethodError
                                    | UnsupportedOperationException
                                    | AbstractMethodError unsupported) {
                                signatureUnsupported = true;
                                lastError = unwrap(unsupported);
                            } catch (Throwable t) {
                                lastError = unwrap(t);
                                if (isSearchAbortError(lastError)) {
                                    if (lastError instanceof Exception) throw (Exception) lastError;
                                    throw new InterruptedIOException("搜索已取消");
                                }
                                if (lastError instanceof NoSuchMethodException
                                        || lastError instanceof UnsupportedOperationException) {
                                    signatureUnsupported = true;
                                }
                            }
                            long c1Ms =
                                    java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(
                                            System.nanoTime() - c1Start);
                            long c2Ms = 0L;
                            if (!signatureUnsupported
                                    && isBlankOrEmptySearchPayload(raw)
                                    && !isSearchAbortError(lastError)
                                    && (!fastSearch
                                            || (c1Ms < 6000L
                                                    && RequestScope.remainingBudgetMs()
                                                            >= 1500L))) {
                                long c2Start = System.nanoTime();
                                try {
                                    String alt = spider.searchContent(keyword, !quick);
                                    if (!isBlankOrEmptySearchPayload(alt)) {
                                        raw = alt;
                                        lastError = null;
                                    }
                                } catch (Throwable t) {
                                    if (lastError == null) lastError = unwrap(t);
                                }
                                c2Ms =
                                        java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(
                                                System.nanoTime() - c2Start);
                            }
                            if ((signatureUnsupported
                                            || (hasThreeArg && isBlankOrEmptySearchPayload(raw)))
                                    && !isSearchAbortError(lastError)
                                    && (!fastSearch
                                            || (c1Ms < 4000L
                                                    && c2Ms < 4000L
                                                    && RequestScope.remainingBudgetMs()
                                                            >= 1500L))) {
                                try {
                                    String paged = spider.searchContent(keyword, quick, "1");
                                    if (!isBlankOrEmptySearchPayload(paged)) {
                                        raw = paged;
                                        lastError = null;
                                    } else if (!fastSearch
                                            || RequestScope.remainingBudgetMs() >= 1500L) {
                                        String pagedAlt =
                                                spider.searchContent(keyword, !quick, "1");
                                        if (!isBlankOrEmptySearchPayload(pagedAlt)) {
                                            raw = pagedAlt;
                                            lastError = null;
                                        }
                                    }
                                } catch (Throwable t) {
                                    if (lastError == null) lastError = unwrap(t);
                                }
                            }
                        }
                    } else {
                        try {
                            raw = spider.searchContent(keyword, quick, "" + page);
                        } catch (Throwable t) {
                            lastError = unwrap(t);
                        }
                        if (isBlankOrEmptySearchPayload(raw) && !isSearchAbortError(lastError)) {
                            try {
                                String alt = spider.searchContent(keyword, !quick, "" + page);
                                if (!isBlankOrEmptySearchPayload(alt)) {
                                    raw = alt;
                                    lastError = null;
                                }
                            } catch (Throwable t) {
                                if (lastError == null) lastError = unwrap(t);
                            }
                        }
                    }
                    if (raw != null && !raw.trim().isEmpty()) {
                        return raw;
                    }
                    if (lastError != null) {
                        if (lastError instanceof Exception) throw (Exception) lastError;
                        throw new IOException(lastError);
                    }
                    if (requireResponse) throw new IOException("插件未返回搜索响应");
                    return "{\"list\":[]}";
                });
    }

    private void prepareUcDrive(String grantedUc) {
        if (grantedUc == null || grantedUc.trim().isEmpty()) return;
        String digest = TvFtyQuarkSession.sha256Hex(grantedUc.trim());
        long now = android.os.SystemClock.elapsedRealtime();
        if (digest.equals(warmedUcGrant) && now - warmedUcAt < 300_000L) return;
        try {
            Class<?> drive = null;
            Class<?> pan = TvFtyQuarkSession.findPanClass(spider);
            if (pan != null && pan.getClassLoader() != null) {
                try {
                    Class<?> c =
                            Class.forName(
                                    "com.github.catvod.spider.Cloud_uc",
                                    false,
                                    pan.getClassLoader());
                    if (c.getClassLoader() == pan.getClassLoader()
                            && Spider.class.isAssignableFrom(c)) {
                        drive = c;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (drive == null) {
                for (ClassLoader cl :
                        collectPluginLoaders(spider.getClass().getClassLoader(), spider)) {
                    if (cl == null) continue;
                    try {
                        Class<?> c = Class.forName("com.github.catvod.spider.Cloud_uc", false, cl);
                        if (c.getClassLoader() == cl && Spider.class.isAssignableFrom(c)) {
                            drive = c;
                            break;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (drive == null) return;
            String refreshed = TvCloudShareResolver.refreshedUcCookie(grantedUc);
            if (refreshed.isEmpty()) return;
            if (!grantedUc.equals(
                    NetdiskCookieSync.approvedCredentials(unwrapApplication(app), config, site)
                            .get("uc"))) {
                return;
            }
            Spider adapter = (Spider) drive.getConstructor().newInstance();
            adapter.init(
                    unwrapApplication(app),
                    new JSONObject().put("Cloud-drive", refreshed).toString());
            warmedUcGrant = digest;
            warmedUcAt = now;
            AppLog.i("CloudPlayback", "UC source received refreshed session");
        } catch (Throwable unavailable) {
            AppLog.i("CloudPlayback", "UC source session refresh unavailable");
        }
    }

    private static int beginManagedPlaybackResolveReflectively(String siteKey, String driveKey) {
        try {
            Class<?> cls = Class.forName("com.pilipala.marcomovie.PluginDialogStyler");
            try {
                Object res =
                        cls.getDeclaredMethod(
                                        "beginManagedPlaybackResolve", String.class, String.class)
                                .invoke(
                                        null,
                                        siteKey == null ? "" : siteKey,
                                        driveKey == null ? "" : driveKey);
                return res instanceof Integer ? ((Integer) res) : 0;
            } catch (NoSuchMethodException fallback) {
                Object res = cls.getDeclaredMethod("beginManagedPlaybackResolve").invoke(null);
                return res instanceof Integer ? ((Integer) res) : 0;
            }
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static boolean endManagedPlaybackResolveReflectively(int leaseId) {
        if (leaseId <= 0) return false;
        try {
            Object res =
                    Class.forName("com.pilipala.marcomovie.PluginDialogStyler")
                            .getDeclaredMethod("endManagedPlaybackResolve", int.class)
                            .invoke(null, leaseId);
            return Boolean.TRUE.equals(res);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void cancelManagedPlaybackResolveReflectively(int leaseId) {
        if (leaseId <= 0) return;
        try {
            Class.forName("com.pilipala.marcomovie.PluginDialogStyler")
                    .getDeclaredMethod("cancelManagedPlaybackResolve", int.class)
                    .invoke(null, leaseId);
        } catch (Throwable ignored) {
        }
    }

    private static String cloudErrorPlayerJson(int code, String msg) throws JSONException {
        return new JSONObject()
                .put("url", "")
                .put("parse", 0)
                .put("code", code)
                .put("msg", msg == null ? "" : msg)
                .toString();
    }

    static boolean shouldShortCircuitUnauthorizedGuardQuark(
            boolean isGuardSite,
            boolean isQuarkLine,
            boolean siteApprovedForQuark,
            boolean vaultHasQuarkLogin,
            boolean pluginHasIndependentLiveAccount) {
        return isGuardSite
                && isQuarkLine
                && !siteApprovedForQuark
                && vaultHasQuarkLogin
                && !pluginHasIndependentLiveAccount;
    }

    static boolean shouldBlockPluginFallthroughAfterWebOnlyDirectNull(
            boolean isGuardSite,
            boolean isQuarkLine,
            TvFtyQuarkSession.RestoreOutcome outcome,
            boolean hasQuarkSpec) {
        return isGuardSite
                && isQuarkLine
                && outcome == TvFtyQuarkSession.RestoreOutcome.WEB_ONLY_NO_TICKET
                && hasQuarkSpec;
    }

    private String recoverGuardCloudResult(
            String drive,
            String flag,
            String id,
            String raw,
            String grantedCookie,
            String grantedUcTvToken,
            boolean pluginTriedQr,
            String restoredQuarkTicket) {
        return recoverGuardCloudResult(
                drive,
                flag,
                id,
                raw,
                grantedCookie,
                grantedUcTvToken,
                pluginTriedQr,
                restoredQuarkTicket,
                null);
    }

    private String recoverGuardCloudResult(
            String drive,
            String flag,
            String id,
            String raw,
            String grantedCookie,
            String grantedUcTvToken,
            boolean pluginTriedQr,
            String restoredQuarkTicket,
            TvFtyQuarkSession.RestoreResult quarkRestore) {
        if (grantedCookie == null || grantedCookie.trim().isEmpty()) return raw;
        try {
            String trimmed = raw == null ? "" : raw.trim();
            JSONObject result =
                    trimmed.startsWith("{") ? new JSONObject(trimmed) : new JSONObject();
            JSONArray qualities = new JSONArray();
            String selectedRaw = MediaOptions.extractPlayUrl(result.opt("url"), qualities);
            Map<String, String> probeHeaders = new LinkedHashMap<>();
            Object hdrObj = result.opt("header");
            if (hdrObj instanceof String && ((String) hdrObj).trim().startsWith("{")) {
                try {
                    hdrObj = new JSONObject(((String) hdrObj).trim());
                } catch (Throwable ignored) {
                }
            }
            if (hdrObj instanceof JSONObject) {
                JSONObject ho = (JSONObject) hdrObj;
                Iterator<String> it = ho.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    String v = ho.optString(k, "");
                    if (!v.isEmpty()) probeHeaders.put(k, v);
                }
            }
            String selected = MediaOptions.stripInlineHeaders(selectedRaw, probeHeaders);
            String playerMsg = MediaOptions.playerMessage(result);
            boolean loginRequired = PlaybackFailure.requiresNetdiskLogin(playerMsg);
            boolean deadLocalProxy =
                    TvCloudShareResolver.isFtyLocalProxyUrl(selected)
                            && !TvCloudShareResolver.deliversLocalProxyBytes(
                                    Cms.normalizeHttp(selected), probeHeaders);
            boolean emptyUrl = selected.isEmpty() && result.optString("playUrl", "").isEmpty();
            // Never override a valid playable stream solely due to a suppressed QR flag; try
            // direct web recovery only when playback actually failed (dead proxy, empty URL, or
            // explicit login rejection).
            if (!deadLocalProxy && !emptyUrl && !loginRequired) return raw;

            String recovered = null;
            try {
                if ("quark".equals(drive)) {
                    TvCloudShareResolver.QuarkShareSpec spec =
                            TvCloudShareResolver.parseQuarkShareSpec(id);
                    if (spec != null) {
                        recovered =
                                TvCloudShareResolver.resolveQuarkSharePlayerJson(
                                        unwrapApplication(app),
                                        config,
                                        site,
                                        spec,
                                        grantedCookie,
                                        flag);
                    }
                } else if ("uc".equals(drive)) {
                    recovered =
                            TvCloudShareResolver.resolveUcSharePlayerJson(
                                    unwrapApplication(app),
                                    config,
                                    site,
                                    id,
                                    grantedCookie,
                                    grantedUcTvToken);
                }
            } catch (TvCloudShareResolver.CloudAuthExpiredException authErr) {
                return cloudErrorPlayerJson(401, authErr.getMessage());
            } catch (TvCloudShareResolver.CloudSharePasscodeException passErr) {
                return cloudErrorPlayerJson(422, passErr.getMessage());
            } catch (TvCloudShareResolver.CloudShareInvalidException shareErr) {
                return cloudErrorPlayerJson(404, shareErr.getMessage());
            } catch (IOException netErr) {
                return cloudErrorPlayerJson(503, "连接网盘超时或网络异常，请检查网络后重试");
            }
            if (recovered != null && !recovered.trim().isEmpty()) {
                // Separate transient playback fallback from confirmed login rejection:
                // emptyUrl, deadLocalProxy, or an unverified QR popup alone NEVER delete a stored
                // mobile ticket. Invalidate ONLY on explicit loginRequired, using this request's
                // immutable RestoreResult whenever available so concurrent sites never interfere.
                if ("quark".equals(drive) && loginRequired) {
                    if (quarkRestore != null
                            && TvFtyQuarkSession.validQuarkServiceTicket(
                                    quarkRestore.effectiveMobileTicket)) {
                        TvFtyQuarkSession.invalidateRejectedRestore(
                                unwrapApplication(app), grantedCookie, quarkRestore);
                    } else if (TvFtyQuarkSession.validQuarkServiceTicket(restoredQuarkTicket)) {
                        TvFtyQuarkSession.invalidateRejectedTicket(
                                unwrapApplication(app), grantedCookie, restoredQuarkTicket);
                    }
                }
                return recovered;
            }
            if (deadLocalProxy) {
                return cloudErrorPlayerJson(503, "网盘本地代理不可用，请重试或切换其他线路");
            }
            if ("quark".equals(drive) && pluginTriedQr) {
                return cloudErrorPlayerJson(503, "夸克网盘直连解析暂未获取到播放地址，请重试或切换其他线路");
            }
        } catch (Throwable ignored) {
        }
        return raw;
    }

    @Override
    public String playerPrefetch(String flag, String id) throws Exception {
        // Side-effect-isolated background prefetch for VOD & already-authenticated netdisk CSP
        // spiders: suppresses plugin danmaku/subtitle pushes (including async spider threads) and
        // external startActivity prompts, never binds Episode 1's DanmuOwnership context, never
        // mutates lastDetailVodId or single-slot Baidu/cloud temp state, and unconditionally
        // suppresses ALL unsolicited QR dialogs via wildcard drive lease (returning "{}" if
        // authorization or login is missing).
        return call(
                "player_prefetch",
                () -> {
                    IN_PREFETCH_CALL.set(Boolean.TRUE);
                    ACTIVE_PREFETCH_CALLS.incrementAndGet();
                    boolean isGuardSite =
                            site != null
                                    && site.api != null
                                    && site.api.toLowerCase(Locale.ROOT).endsWith("guard");
                    String lineDrive = TvCloudShareResolver.detectDriveFromLineName(flag);
                    TvCloudShareResolver.QuarkShareSpec quarkSpec =
                            ("quark".equals(lineDrive) || lineDrive.isEmpty())
                                    ? TvCloudShareResolver.parseQuarkShareSpec(id)
                                    : null;
                    boolean isQuarkLine =
                            "quark".equals(lineDrive) || (lineDrive.isEmpty() && quarkSpec != null);
                    Map<String, String> approved =
                            (isGuardSite || isQuarkLine || !lineDrive.isEmpty())
                                    ? NetdiskCookieSync.approvedCredentials(
                                            unwrapApplication(app), config, site)
                                    : Collections.<String, String>emptyMap();
                    // Wildcard driveKey ("") ensures ManagedPlaybackQrLease suppresses ANY
                    // unsolicited QR popup regardless of line name wording.
                    int qrLeaseId =
                            beginManagedPlaybackResolveReflectively(
                                    site != null ? site.key : "", "");
                    boolean cancelled = false;
                    boolean pluginTriedQr = false;
                    try {
                        boolean vaultHasQuark =
                                isQuarkLine
                                        && !approved.containsKey("quark")
                                        && NetdiskCookieSync.hasVaultCredential(
                                                unwrapApplication(app), "quark");
                        if (isGuardSite && vaultHasQuark) {
                            ClassLoader spiderLoader = spider.getClass().getClassLoader();
                            boolean pluginIndependentLive =
                                    TvFtyQuarkSession.hasIndependentLiveAccount(
                                            unwrapApplication(app),
                                            spider,
                                            pluginArtifact,
                                            collectPluginLoaders(spiderLoader, spider));
                            if (shouldShortCircuitUnauthorizedGuardQuark(
                                    isGuardSite,
                                    isQuarkLine,
                                    false,
                                    vaultHasQuark,
                                    pluginIndependentLive)) {
                                return "{}";
                            }
                        }

                        if (isQuarkLine && approved.containsKey("quark")) {
                            TvFtyQuarkSession.RestoreResult quarkRestore =
                                    TvFtyQuarkSession.restoreWithDetail(
                                            unwrapApplication(app),
                                            approved.get("quark"),
                                            site,
                                            spider,
                                            pluginArtifact,
                                            pluginSha256);
                            if (shouldBlockPluginFallthroughAfterWebOnlyDirectNull(
                                    isGuardSite,
                                    isQuarkLine,
                                    quarkRestore.outcome,
                                    quarkSpec != null)) {
                                return "{}";
                            }
                        }

                        String resolved = resolveSpiderPlayer(spider, flag, id, true);
                        if (qrLeaseId > 0) {
                            pluginTriedQr = endManagedPlaybackResolveReflectively(qrLeaseId);
                            qrLeaseId = 0;
                        }
                        if (pluginTriedQr
                                || resolved == null
                                || resolved.trim().isEmpty()
                                || PlaybackFailure.requiresNetdiskLogin(resolved)) {
                            return "{}";
                        }
                        return resolved;
                    } catch (InterruptedException | InterruptedIOException cancelledErr) {
                        cancelled = true;
                        throw cancelledErr;
                    } finally {
                        IN_PREFETCH_CALL.remove();
                        ACTIVE_PREFETCH_CALLS.decrementAndGet();
                        if (qrLeaseId > 0) {
                            if (cancelled || Thread.currentThread().isInterrupted()) {
                                cancelManagedPlaybackResolveReflectively(qrLeaseId);
                            } else {
                                endManagedPlaybackResolveReflectively(qrLeaseId);
                            }
                        }
                    }
                });
    }

    public String player(String flag, String id) throws Exception {
        return call(
                "player",
                () -> {
                    ACTIVE_FOREGROUND_RESOLVES.incrementAndGet();
                    ClassLoader spiderLoader = spider.getClass().getClassLoader();
                    lastPlayerLoader = spiderLoader;
                    if (spiderLoader instanceof DexClassLoader) {
                        activeProxyLoader = (DexClassLoader) spiderLoader;
                    }
                    initPluginProxy(spiderLoader);
                    DanmuOwnership.RequestContext ownerCtx = DanmuOwnership.GLOBAL.activeContext();
                    DanmuOwnership.GLOBAL.beginActiveResolveCall(ownerCtx);
                    try {
                        // Prime spider's current show context when detail was served from cache
                        // so plugins pushing danmaku by internal currentTitle never leak Show B's
                        // danmaku onto Show A (Issue #378).
                        if (ownerCtx != null
                                && !isGenericPlaceholderVodId(ownerCtx.videoId)
                                && !ownerCtx.videoId.trim().equals(lastDetailVodId)
                                && (site == null
                                        || site.api == null
                                        || !site.api.toLowerCase(Locale.ROOT).contains("config"))) {
                            try {
                                requestSpiderDetail(ownerCtx.videoId.trim());
                            } catch (Throwable ignored) {
                            }
                        }
                        boolean isGuardSite =
                                site != null
                                        && site.api != null
                                        && site.api.toLowerCase(Locale.ROOT).endsWith("guard");
                        String lineDrive = TvCloudShareResolver.detectDriveFromLineName(flag);
                        TvCloudShareResolver.QuarkShareSpec quarkSpec =
                                ("quark".equals(lineDrive) || lineDrive.isEmpty())
                                        ? TvCloudShareResolver.parseQuarkShareSpec(id)
                                        : null;
                        boolean isQuarkLine =
                                "quark".equals(lineDrive)
                                        || (lineDrive.isEmpty() && quarkSpec != null);
                        boolean isUcLine = "uc".equals(lineDrive);
                        Map<String, String> approved =
                                (isGuardSite || isQuarkLine || isUcLine || !lineDrive.isEmpty())
                                        ? NetdiskCookieSync.approvedCredentials(
                                                unwrapApplication(app), config, site)
                                        : Collections.<String, String>emptyMap();

                        if (isUcLine && approved.containsKey("uc")) {
                            String ucTvToken = approved.get("uc_tv");
                            if (id != null && !id.trim().isEmpty()) {
                                try {
                                    String directUc =
                                            TvCloudShareResolver.resolveUcSharePlayerJson(
                                                    unwrapApplication(app),
                                                    config,
                                                    site,
                                                    id,
                                                    approved.get("uc"),
                                                    ucTvToken == null ? "" : ucTvToken);
                                    if (directUc != null && !directUc.trim().isEmpty()) {
                                        return directUc;
                                    }
                                } catch (TvCloudShareResolver.CloudAuthExpiredException authErr) {
                                    return new JSONObject()
                                            .put("url", "")
                                            .put("parse", 0)
                                            .put("code", 401)
                                            .put("msg", authErr.getMessage())
                                            .toString();
                                }
                            }
                            prepareUcDrive(approved.get("uc"));
                        }

                        TvFtyQuarkSession.RestoreOutcome quarkRestoreOutcome =
                                TvFtyQuarkSession.RestoreOutcome.NOT_APPLICABLE;
                        TvFtyQuarkSession.RestoreResult quarkRestore = null;
                        String restoredQuarkTicket = "";
                        boolean vaultHasQuark =
                                isQuarkLine
                                        && !approved.containsKey("quark")
                                        && NetdiskCookieSync.hasVaultCredential(
                                                unwrapApplication(app), "quark");
                        if (isGuardSite && vaultHasQuark) {
                            boolean pluginIndependentLive =
                                    TvFtyQuarkSession.hasIndependentLiveAccount(
                                            unwrapApplication(app),
                                            spider,
                                            pluginArtifact,
                                            collectPluginLoaders(spiderLoader, spider));
                            if (shouldShortCircuitUnauthorizedGuardQuark(
                                    isGuardSite,
                                    isQuarkLine,
                                    false,
                                    vaultHasQuark,
                                    pluginIndependentLive)) {
                                return cloudErrorPlayerJson(
                                        403, "当前来源尚未获得本机夸克账号授权，如需复用请在「网盘登录」中手动确认同步");
                            }
                        }

                        if (isQuarkLine && approved.containsKey("quark")) {
                            String quarkCookie = approved.get("quark");
                            quarkRestore =
                                    TvFtyQuarkSession.restoreWithDetail(
                                            unwrapApplication(app),
                                            quarkCookie,
                                            site,
                                            spider,
                                            pluginArtifact,
                                            pluginSha256);
                            quarkRestoreOutcome = quarkRestore.outcome;
                            if (quarkRestoreOutcome
                                    == TvFtyQuarkSession.RestoreOutcome.RESTORED_FULL) {
                                restoredQuarkTicket = quarkRestore.effectiveMobileTicket;
                            }
                            // When no FTY mobile ticket exists for this synced Quark web cookie,
                            // resolve the share directly before Cloud_quark or standalone spiders
                            // can reject with "还未登录夸克账号" or pop up an unsolicited QR dialog.
                            if (quarkRestoreOutcome
                                            != TvFtyQuarkSession.RestoreOutcome.RESTORED_FULL
                                    && quarkSpec != null) {
                                try {
                                    String direct =
                                            TvCloudShareResolver.resolveQuarkSharePlayerJson(
                                                    unwrapApplication(app),
                                                    config,
                                                    site,
                                                    quarkSpec,
                                                    quarkCookie,
                                                    flag);
                                    if (direct != null && !direct.trim().isEmpty()) {
                                        return direct;
                                    }
                                } catch (TvCloudShareResolver.CloudAuthExpiredException authErr) {
                                    return cloudErrorPlayerJson(401, authErr.getMessage());
                                } catch (TvCloudShareResolver.CloudSharePasscodeException passErr) {
                                    return cloudErrorPlayerJson(422, passErr.getMessage());
                                } catch (TvCloudShareResolver.CloudShareInvalidException shareErr) {
                                    return cloudErrorPlayerJson(404, shareErr.getMessage());
                                } catch (IOException netErr) {
                                    return cloudErrorPlayerJson(503, "连接夸克网盘超时或网络异常，请检查网络后重试");
                                }
                                if (shouldBlockPluginFallthroughAfterWebOnlyDirectNull(
                                        isGuardSite,
                                        isQuarkLine,
                                        quarkRestoreOutcome,
                                        quarkSpec != null)) {
                                    boolean stillApproved =
                                            quarkCookie.equals(
                                                    NetdiskCookieSync.approvedCredentials(
                                                                    unwrapApplication(app),
                                                                    config,
                                                                    site)
                                                            .get("quark"));
                                    return stillApproved
                                            ? cloudErrorPlayerJson(
                                                    503, "夸克网盘直连解析暂未获取到播放地址，请重试或切换其他线路")
                                            : cloudErrorPlayerJson(401, "夸克网盘授权状态已变化，请重试");
                                }
                            }
                        }

                        String suppressDrive =
                                isQuarkLine && (approved.containsKey("quark") || vaultHasQuark)
                                        ? "quark"
                                        : (!lineDrive.isEmpty() && approved.containsKey(lineDrive)
                                                ? lineDrive
                                                : "");
                        boolean suppressUnsolicitedPluginQr = !suppressDrive.isEmpty();
                        int qrLeaseId =
                                suppressUnsolicitedPluginQr
                                        ? beginManagedPlaybackResolveReflectively(
                                                site != null ? site.key : "", suppressDrive)
                                        : 0;
                        String resolved;
                        boolean pluginTriedQr = false;
                        boolean resolveCancelled = false;
                        try {
                            resolved = resolveSpiderPlayer(spider, flag, id);
                        } catch (InterruptedException | InterruptedIOException cancelledErr) {
                            resolveCancelled = true;
                            throw cancelledErr;
                        } finally {
                            if (suppressUnsolicitedPluginQr && qrLeaseId > 0) {
                                if (resolveCancelled || Thread.currentThread().isInterrupted()) {
                                    cancelManagedPlaybackResolveReflectively(qrLeaseId);
                                } else {
                                    pluginTriedQr =
                                            endManagedPlaybackResolveReflectively(qrLeaseId);
                                }
                            }
                        }
                        if (isQuarkLine
                                && !approved.containsKey("quark")
                                && vaultHasQuark
                                && (pluginTriedQr
                                        || (resolved != null
                                                && PlaybackFailure.requiresNetdiskLogin(
                                                        resolved)))) {
                            return cloudErrorPlayerJson(
                                    403, "当前来源尚未获得本机夸克账号授权，如需复用请在「网盘登录」中手动确认同步");
                        }
                        if (isQuarkLine && approved.containsKey("quark")) {
                            String before = resolved;
                            resolved =
                                    recoverGuardCloudResult(
                                            "quark",
                                            flag,
                                            id,
                                            resolved,
                                            approved.get("quark"),
                                            null,
                                            pluginTriedQr,
                                            restoredQuarkTicket,
                                            quarkRestore);
                            if (resolved == before
                                    && before != null
                                    && PlaybackFailure.requiresNetdiskLogin(before)) {
                                AppLog.i(
                                        "CloudPlayback",
                                        "quark login required after spider api="
                                                + (site != null ? site.api : "")
                                                + " guard="
                                                + isGuardSite
                                                + " specMatched="
                                                + (quarkSpec != null)
                                                + " idLen="
                                                + (id == null ? 0 : id.length())
                                                + " idStartsJson="
                                                + (id != null && id.trim().startsWith("{")));
                            }
                        } else if (isUcLine && approved.containsKey("uc")) {
                            resolved =
                                    recoverGuardCloudResult(
                                            "uc",
                                            flag,
                                            id,
                                            resolved,
                                            approved.get("uc"),
                                            approved.get("uc_tv"),
                                            pluginTriedQr,
                                            "");
                        } else if ("baidu".equals(lineDrive)
                                && resolved != null
                                && resolved.trim().startsWith("{")) {
                            resolved = TvFtyBaiduStream.route(this, flag, resolved);
                        }
                        return resolved;
                    } finally {
                        DanmuOwnership.GLOBAL.endActiveResolveCall(ownerCtx);
                        ACTIVE_FOREGROUND_RESOLVES.decrementAndGet();
                    }
                });
    }

    private static boolean isWrongThreadUiError(Throwable err) {
        if (err == null) return false;
        String cls = err.getClass().getName();
        if (cls.contains("CalledFromWrongThreadException")) return true;
        String msg = err.getMessage();
        return msg != null
                && (msg.contains("Only the original thread that created a view hierarchy")
                        || msg.contains(
                                "Can't toast on a thread that has not called Looper.prepare")
                        || msg.contains("Looper.prepare()"));
    }

    static String resolveSpiderPlayer(Spider spider, String flag, String id) throws Exception {
        return resolveSpiderPlayer(spider, flag, id, false);
    }

    static String resolveSpiderPlayer(Spider spider, String flag, String id, boolean isPrefetch)
            throws Exception {
        Throwable lastError = null;
        String raw = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                raw = spider.playerContent(flag, id, Collections.emptyList());
                if (raw != null && !raw.trim().isEmpty()) break;
            } catch (Throwable t) {
                lastError = unwrap(t);
                if (lastError instanceof InterruptedIOException
                        || lastError instanceof InterruptedException
                        || Thread.currentThread().isInterrupted()) {
                    if (lastError instanceof Exception) throw (Exception) lastError;
                    throw new InterruptedIOException("解析已取消");
                }
                if (PlaybackFailure.requiresNetdiskLogin(lastError.getMessage())) {
                    return loginRequiredPlayerResult();
                }
                if (isWrongThreadUiError(lastError)) {
                    AppLog.w(
                            "CspEngine",
                            "Spider touched UI on worker thread during playerContent",
                            lastError);
                    break;
                }
                if (attempt == 0) {
                    try {
                        Thread.sleep(150);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw ie;
                    }
                }
            }
        }
        String value = raw == null ? "" : raw.trim();
        if (value.startsWith("{")) {
            if (isPrefetch) return value;
            String sub = consumeRecentPluginSubtitle(25000L);
            if (sub.isEmpty()) return value;
            JSONObject result = new JSONObject(value);
            if (!result.has("subs") && !result.has("subtitles")) {
                result.put(
                        "subs",
                        new JSONArray()
                                .put(new JSONObject().put("name", "插件外挂字幕").put("url", sub)));
            }
            return result.toString();
        }
        return unstructuredPlayerResult(value, id, lastError);
    }

    private static String loginRequiredPlayerResult() throws JSONException {
        return new JSONObject()
                .put("url", "")
                .put("parse", 0)
                .put("msg", "来源提示需要登录，请检查对应账号的登录状态")
                .toString();
    }

    private static String unstructuredPlayerResult(String value, String id, Throwable lastError)
            throws Exception {
        if (value.isEmpty()) {
            if (lastError instanceof Exception) throw (Exception) lastError;
            if (lastError != null) throw new IOException(lastError);
            // Some direct-link spiders implement playerContent as a no-op.
            value = id == null ? "" : id.trim();
        } else if (!Cms.isMedia(value) && !value.startsWith("magnet:?")) {
            String message = "来源未返回有效的播放地址";
            if (value.length() <= 200
                    && !value.startsWith("<")
                    && !value.startsWith("[")
                    && !value.startsWith("{")
                    && !value.contains("\n")
                    && !value.contains("\r")
                    && !"null".equals(value)
                    && !"false".equals(value)) {
                if (PlaybackFailure.requiresNetdiskLogin(value)) return loginRequiredPlayerResult();
                message = CrashReportStore.sanitize(value);
            }
            return new JSONObject().put("url", "").put("parse", 0).put("msg", message).toString();
        }
        if (Cms.isNetdiskSharePage(value)) {
            return new JSONObject()
                    .put("url", "")
                    .put("parse", 0)
                    .put("msg", "来源返回了网盘分享页，请重试或切换线路")
                    .toString();
        }
        boolean direct = Cms.isMedia(value) || value.startsWith("magnet:?");
        return new JSONObject().put("url", direct ? value : "").put("parse", 0).toString();
    }

    public String action(String value) throws Exception {
        if (closed.get()) throw new IOException("扩展来源已关闭");
        try (TvSpiderReaper.Lease ignored = TvSpiderReaper.GLOBAL.acquire(spider)) {
            if (closed.get()) throw new IOException("扩展来源已关闭");
            synchronized (pluginLock) {
                try {
                    syncAllPluginActivities(MainActivity.activeActivity);
                    ensureConfigHomeWarmed();
                    String res = spider.action(value);
                    return res == null ? "" : res;
                } catch (Throwable error) {
                    throw new EngineException(
                            "来源交互失败：" + unwrap(error).getClass().getSimpleName(), unwrap(error));
                }
            }
        }
    }

    @Override
    public boolean supportsCustomAction() {
        try {
            String apiLower =
                    site != null && site.api != null ? site.api.toLowerCase(Locale.ROOT) : "";
            if (apiLower.contains("mydrive")
                    || apiLower.contains("wexokconfig")
                    || apiLower.contains("amns")) {
                return true;
            }
            if (apiLower.contains("panconfig") || apiLower.contains("wexconfig")) {
                return false;
            }
            Spider target = unwrapSpiderDelegate(spider);
            if (target == null) return false;
            Method m = target.getClass().getMethod("action", String.class);
            Class<?> declaring = m.getDeclaringClass();
            if (declaring == Spider.class) return false;
            String declName = declaring.getName();
            if (declName.endsWith("BaseSpiderGuard")) {
                String clsName = target.getClass().getName();
                String innerName =
                        clsName.endsWith("Guard")
                                ? clsName.substring(0, clsName.length() - 5)
                                : clsName;
                for (ClassLoader cl :
                        collectPluginLoaders(target.getClass().getClassLoader(), spider)) {
                    try {
                        Class<?> innerCls = Class.forName(innerName, false, cl);
                        if (innerCls != target.getClass()) {
                            Method im = innerCls.getMethod("action", String.class);
                            Class<?> idc = im.getDeclaringClass();
                            return idc != Spider.class && !idc.getName().endsWith(".Spider");
                        }
                    } catch (Throwable ignored) {
                    }
                }
                return true;
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public String detailAction(String id) throws Exception {
        if (closed.get()) throw new IOException("扩展来源已关闭");
        try (TvSpiderReaper.Lease ignored = TvSpiderReaper.GLOBAL.acquire(spider)) {
            if (closed.get()) throw new IOException("扩展来源已关闭");
            synchronized (pluginLock) {
                try {
                    syncAllPluginActivities(MainActivity.activeActivity);
                    ensureConfigHomeWarmed();
                    String res = requestSpiderDetail(id);
                    diagnostic("detail_action_ok", site.api, null);
                    return res == null ? "" : res;
                } catch (Throwable error) {
                    try {
                        String fallback = spider.action(id);
                        diagnostic("detail_action_fallback_ok", site.api, null);
                        return fallback == null ? "" : fallback;
                    } catch (Throwable ignoredFallback) {
                    }
                    Throwable cause = unwrap(error);
                    diagnostic("detail_action_failed", site.api, cause);
                    throw new EngineException("来源交互失败：" + cause.getClass().getSimpleName(), cause);
                }
            }
        }
    }

    public boolean requiresExternalRuntime() {
        return true;
    }

    @Override
    public boolean isClosed() {
        return closed.get();
    }

    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        final Spider target = spider;
        final String apiName = site != null ? site.api : "";
        TvSpiderReaper.GLOBAL.scheduleDestroy(
                target,
                () -> {
                    try {
                        if (target != null) target.destroy();
                    } catch (Throwable e) {
                        AppLog.w("CspEngine", "destroy failed: " + apiName, e);
                    }
                });
    }

    static Throwable unwrap(Throwable t) {
        while (t instanceof InvocationTargetException
                && ((InvocationTargetException) t).getCause() != null)
            t = ((InvocationTargetException) t).getCause();
        return t;
    }

    static String digest(File file, String algorithm) throws Exception {
        MessageDigest d = MessageDigest.getInstance(algorithm);
        try (InputStream in = new FileInputStream(file)) {
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) != -1) d.update(b, 0, n);
        }
        StringBuilder out = new StringBuilder();
        for (byte v : d.digest()) out.append(String.format(Locale.ROOT, "%02x", v & 255));
        return out.toString();
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, Object> ARTIFACT_LOCKS =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.ConcurrentHashMap<String, VerifiedArtifact>
            VERIFIED_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    private static final class VerifiedArtifact {
        final String path;
        final long length;
        final long lastModified;
        final String sha256;
        final String md5;

        VerifiedArtifact(File file, String sha256, String md5) {
            this.path = file.getAbsolutePath();
            this.length = file.length();
            this.lastModified = file.lastModified();
            this.sha256 = sha256;
            this.md5 = md5;
        }

        boolean matches(File file, String expectedSha, String expectedMd5) {
            return file.exists()
                    && path.equals(file.getAbsolutePath())
                    && length == file.length()
                    && lastModified == file.lastModified()
                    && sha256.equals(expectedSha)
                    && (expectedMd5.isEmpty() || expectedMd5.equals(md5));
        }
    }

    private static String verifiedShaForFile(File file) {
        if (file == null || !file.exists()) return null;
        String abs = file.getAbsolutePath();
        long len = file.length();
        long mtime = file.lastModified();
        for (VerifiedArtifact v : VERIFIED_CACHE.values()) {
            if (v != null
                    && abs.equals(v.path)
                    && len == v.length
                    && mtime == v.lastModified
                    && v.sha256 != null
                    && !v.sha256.isEmpty()) {
                return v.sha256;
            }
        }
        return null;
    }

    static boolean verifyCachedArtifact(File cached, String sha, String expectedMd5)
            throws Exception {
        if (!cached.exists()) return false;
        VerifiedArtifact v = VERIFIED_CACHE.get(sha);
        if (v != null && v.matches(cached, sha, expectedMd5)) return true;
        // Compute SHA-256 and optional MD5 in a single streaming read pass over the JAR.
        MessageDigest shaDigest = MessageDigest.getInstance("SHA-256");
        MessageDigest md5Digest =
                expectedMd5 != null && !expectedMd5.isEmpty()
                        ? MessageDigest.getInstance("MD5")
                        : null;
        try (InputStream in = new FileInputStream(cached)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) >= 0) {
                shaDigest.update(buf, 0, n);
                if (md5Digest != null) md5Digest.update(buf, 0, n);
            }
        }
        String actualSha = bytesToHex(shaDigest.digest());
        if (!sha.equals(actualSha)) return false;
        String actualMd5 = md5Digest == null ? "" : bytesToHex(md5Digest.digest());
        if (md5Digest != null && !expectedMd5.equals(actualMd5)) return false;
        VERIFIED_CACHE.put(sha, new VerifiedArtifact(cached, actualSha, actualMd5));
        return true;
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder s = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) s.append(String.format(Locale.ROOT, "%02x", b & 255));
        return s.toString();
    }

    /** Routing hint only. The selector is written after verification in obtain(); loading still verifies the JAR. */
    static String selectedContentId(File filesDir, String declaration) {
        try {
            String address = declaration.split("(?i);md5;", 2)[0];
            if (address.startsWith("file:")) {
                File local = new File(URI.create(address)).getCanonicalFile();
                return local.getPath().startsWith(filesDir.getCanonicalPath() + File.separator)
                        ? verifiedShaForFile(local)
                        : null;
            }
            if (!Cms.isHttp(address)) return null;
            File folder = new File(filesDir, "csp");
            File choice =
                    new File(folder, "selection-" + hex(declaration.getBytes("UTF-8")) + ".txt");
            if (!choice.isFile() || choice.length() != 64) return null;
            try (InputStream input = new FileInputStream(choice)) {
                String id = Cms.read(input, 64);
                return id.matches("[0-9a-f]{64}") && new File(folder, id + ".jar").isFile()
                        ? id
                        : null;
            }
        } catch (Exception ignored) {
            return null;
        }
    }

    static File obtain(Context app, String declaration) throws Exception {
        File filesDir = app != null ? app.getFilesDir() : null;
        boolean onlyHttps = false;
        if (app != null) {
            SharedPreferences prefs = app.getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE);
            onlyHttps = prefs != null && prefs.getBoolean(Prefs.ONLY_ALLOW_HTTPS_PLUGINS, false);
        }
        return obtainFromFilesDir(app, filesDir, onlyHttps, declaration);
    }

    static File obtainFromFilesDir(
            final Context toastCtx, File filesDir, boolean onlyHttps, String declaration)
            throws Exception {
        if (declaration == null || declaration.trim().isEmpty())
            throw new IOException("配置没有声明 spider 插件");
        String[] parts = declaration.split("(?i);md5;", 2);
        String address = parts[0];
        // An explicit checksum is mandatory even when empty. Do not trim it or
        // treat a malformed declaration as an unchecked cache lookup.
        if (parts.length == 2 && !parts[1].matches("[0-9a-fA-F]{32}"))
            throw new IOException("插件 MD5 声明无效");
        String expected = parts.length == 2 ? parts[1].toLowerCase(Locale.ROOT) : "";
        if (address.startsWith("file:")) {
            if (filesDir == null) throw new IOException("插件目录不可用");
            File localFile = new File(URI.create(address));
            String allowedPrefix = filesDir.getCanonicalPath() + File.separator;
            if (!localFile.exists() || !localFile.getCanonicalPath().startsWith(allowedPrefix)) {
                throw new IOException("本地 spider 插件不存在或不在受保护目录内");
            }
            if (!expected.isEmpty() && !expected.equals(digest(localFile, "MD5")))
                throw new IOException("插件 MD5 与配置不一致，已拒绝加载");
            try (ZipFile zip = new ZipFile(localFile)) {
                if (zip.getEntry("classes.dex") == null)
                    throw new IOException("本地插件不含 classes.dex");
            }
            return localFile;
        }
        if (!Cms.isHttp(address)) throw new IOException("spider 需要 HTTP(S) 插件地址");
        boolean isCleartextHttp = address.toLowerCase(Locale.ROOT).startsWith("http://");
        if (onlyHttps && isCleartextHttp) {
            throw new IOException(
                    "安全策略已阻止加载明文 HTTP 插件，请使用 HTTPS 链接或在设置中关闭「仅允许 HTTPS 插件」: " + address);
        }
        if (isCleartextHttp && expected.isEmpty()) {
            AppLog.w("CspEngine", "安全警告：正在从明文 HTTP 地址加载未校验 MD5 的 Spider 插件: " + address);
            if (toastCtx != null) {
                try {
                    new Handler(Looper.getMainLooper())
                            .post(
                                    () -> {
                                        try {
                                            Toast.makeText(
                                                            toastCtx,
                                                            "安全提示：正在从明文 HTTP 地址加载未校验的插件 ("
                                                                    + address
                                                                    + ")",
                                                            Toast.LENGTH_LONG)
                                                    .show();
                                        } catch (Throwable ignored) {
                                        }
                                    });
                } catch (Throwable ignored) {
                }
            }
        }
        if (filesDir == null) throw new IOException("插件目录不可用");
        File folder = new File(filesDir, "csp");
        if (!folder.exists() && !folder.mkdirs()) throw new IOException("插件目录不可用");
        String key = hex(declaration.getBytes("UTF-8"));
        // Lock-free fast path for already-verified cached JARs so concurrent global search threads
        // never stall waiting on per-artifact monitor contention.
        File fastIdentity = new File(folder, "selection-" + key + ".txt");
        if (fastIdentity.isFile() && fastIdentity.length() == 64) {
            try {
                String fastSha = readSmallAsciiToken(fastIdentity, 128);
                if (fastSha.matches("[0-9a-f]{64}")) {
                    File fastCached = new File(folder, fastSha + ".jar");
                    VerifiedArtifact verified = VERIFIED_CACHE.get(fastSha);
                    if (verified != null && verified.matches(fastCached, fastSha, expected)) {
                        return fastCached;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        Object lock = ARTIFACT_LOCKS.get(key);
        if (lock == null) {
            Object candidate = new Object();
            Object prev = ARTIFACT_LOCKS.putIfAbsent(key, candidate);
            lock = prev != null ? prev : candidate;
        }
        synchronized (lock) {
            File identity = new File(folder, "selection-" + key + ".txt");
            File staleIdentity = new File(folder, "stale-" + key + ".txt");
            if (identity.exists()) {
                String sha = readSmallAsciiToken(identity, 128);
                if (sha.matches("[0-9a-f]{64}")) {
                    File cached = new File(folder, sha + ".jar");
                    if (verifyCachedArtifact(cached, sha, expected)) return cached;
                }
            }
            File temp = File.createTempFile("incoming-", ".tmp", folder);
            try {
                String actualMd5 = "";
                for (int md5Attempt = 0; md5Attempt < 2; md5Attempt++) {
                    String fetchAddress = Cms.normalizeHttp(address);
                    if (md5Attempt > 0 && !fetchAddress.contains("?")) {
                        fetchAddress = fetchAddress + "?_mm_cb=" + System.currentTimeMillis();
                    }
                    URL next = new URL(fetchAddress);
                    String authorization = null;
                    if (next.getUserInfo() != null) {
                        authorization =
                                Cms.basicAuthorization(
                                        URLDecoder.decode(
                                                next.getUserInfo().replace("+", "%2B"), "UTF-8"));
                        next =
                                new URL(
                                        next.getProtocol(),
                                        next.getHost(),
                                        next.getPort(),
                                        next.getFile());
                    }
                    boolean done = false;
                    boolean forceDirect = false;
                    InetAddress dohOverrideIp = null;
                    String dohOverrideHost = "";
                    String[] userAgents = {
                        Cms.USER_AGENT, Cms.MOBILE_USER_AGENT, Cms.TVBOX_USER_AGENT
                    };
                    int uaIdx = 0;
                    for (int redirect = 0; redirect < 10 && !done; redirect++) {
                        checkRequest();
                        InetAddress activeDohIp =
                                dohOverrideIp != null
                                                && next.getHost() != null
                                                && next.getHost().equalsIgnoreCase(dohOverrideHost)
                                        ? dohOverrideIp
                                        : null;
                        boolean canFallbackDirect =
                                !forceDirect
                                        && activeDohIp == null
                                        && ProxyAddress.hasActiveHttpProxy(next);
                        HttpURLConnection c =
                                activeDohIp != null
                                        ? Cms.openConnectionWithOverride(next, activeDohIp, true)
                                        : ProxyAddress.openHttpConnection(next, forceDirect);
                        boolean fastFail = RequestScope.isSearchFastFail();
                        c.setConnectTimeout(
                                RequestScope.boundedTimeoutMs(fastFail ? 5000 : 12000, 1200));
                        c.setReadTimeout(
                                RequestScope.boundedTimeoutMs(fastFail ? 8000 : 25000, 1500));
                        c.setInstanceFollowRedirects(false);
                        c.setUseCaches(false);
                        c.setRequestProperty("User-Agent", userAgents[uaIdx]);
                        c.setRequestProperty("Accept", "*/*");
                        c.setRequestProperty(
                                "Cache-Control",
                                md5Attempt > 0 ? "no-cache, no-store, max-age=0" : "no-cache");
                        if (md5Attempt > 0 || staleIdentity.isFile()) {
                            c.setRequestProperty("Pragma", "no-cache");
                        }
                        if (authorization != null)
                            c.setRequestProperty("Authorization", authorization);
                        RequestScope.attach(c);
                        try {
                            int code;
                            try {
                                code = c.getResponseCode();
                            } catch (ConnectException
                                    | SocketTimeoutException
                                    | javax.net.ssl.SSLException
                                    | EOFException
                                    | UnknownHostException proxyIo) {
                                if (canFallbackDirect) {
                                    forceDirect = true;
                                    redirect--;
                                    continue;
                                }
                                if (activeDohIp == null) {
                                    List<InetAddress> dohAddrs = Cms.resolveViaDoh(next.getHost());
                                    if (!dohAddrs.isEmpty()) {
                                        dohOverrideHost = next.getHost();
                                        dohOverrideIp = dohAddrs.get(0);
                                        forceDirect = true;
                                        redirect--;
                                        continue;
                                    }
                                }
                                throw proxyIo;
                            }
                            if (canFallbackDirect
                                    && ProxyAddress.shouldRetryDirectAfterStatus(code)) {
                                forceDirect = true;
                                redirect--;
                                continue;
                            }
                            if (code == 403 && uaIdx + 1 < userAgents.length) {
                                uaIdx++;
                                redirect--;
                                continue;
                            }
                            if (code == 301
                                    || code == 302
                                    || code == 303
                                    || code == 307
                                    || code == 308) {
                                String loc = c.getHeaderField("Location");
                                if (loc == null) throw new IOException("插件重定向无地址");
                                URL target = new URL(next, loc);
                                if (!Cms.isHttp(target.toString()))
                                    throw new IOException("插件重定向协议不受支持");
                                if (onlyHttps && target.getProtocol().equalsIgnoreCase("http")) {
                                    throw new IOException("安全策略已阻止插件重定向至明文 HTTP 地址: " + target);
                                }
                                if (target.getUserInfo() != null)
                                    throw new IOException("插件重定向不能注入登录凭据");
                                if (!Cms.sameOrigin(next.toString(), target.toString()))
                                    authorization = null;
                                next = target;
                                continue;
                            }
                            if (code < 200 || code >= 300)
                                throw new IOException("插件下载失败 HTTP " + code);
                            try (InputStream in = c.getInputStream();
                                    OutputStream out = new FileOutputStream(temp)) {
                                byte[] b = new byte[8192];
                                int n, total = 0;
                                while ((n = in.read(b)) != -1) {
                                    checkRequest();
                                    total += n;
                                    if (total > MAX_PLUGIN_BYTES)
                                        throw new IOException("插件超过 64 MB 限制");
                                    out.write(b, 0, n);
                                }
                            }
                            if (looksLikeHtmlInsteadOfJar(temp) && uaIdx + 1 < userAgents.length) {
                                uaIdx++;
                                redirect--;
                                continue;
                            }
                            done = true;
                        } finally {
                            RequestScope.detach(c);
                            c.disconnect();
                        }
                    }
                    if (!done) throw new IOException("插件重定向次数过多");
                    if (looksLikeHtmlInsteadOfJar(temp)) {
                        throw new IOException("插件地址返回了网页内容而非 JAR/DEX 压缩包");
                    }
                    actualMd5 = expected.isEmpty() ? "" : digest(temp, "MD5");
                    if (expected.isEmpty() || expected.equals(actualMd5)) {
                        break;
                    }
                    if (md5Attempt == 1) {
                        throw new IOException("插件 MD5 与配置不一致，已拒绝加载");
                    }
                }
                try (ZipFile zip = new ZipFile(temp)) {
                    if (zip.getEntry("classes.dex") == null)
                        throw new IOException("插件不含 classes.dex");
                }
                String sha = digest(temp, "SHA-256");
                File artifact = new File(folder, sha + ".jar");
                if (artifact.exists()) {
                    if (!verifyCachedArtifact(artifact, sha, expected))
                        throw new IOException("缓存插件摘要不一致");
                } else if (!temp.renameTo(artifact)) throw new IOException("无法保存插件");
                artifact.setReadOnly();
                VERIFIED_CACHE.put(sha, new VerifiedArtifact(artifact, sha, actualMd5));
                try (OutputStream out = new FileOutputStream(identity)) {
                    out.write(sha.getBytes("UTF-8"));
                }
                if (staleIdentity.exists()) {
                    staleIdentity.delete();
                }
                return artifact;
            } catch (Exception fetchErr) {
                if (staleIdentity.isFile()) {
                    try {
                        String fallbackSha = readSmallAsciiToken(staleIdentity, 128);
                        if (fallbackSha.matches("[0-9a-f]{64}")) {
                            File fallbackJar = new File(folder, fallbackSha + ".jar");
                            if (verifyCachedArtifact(fallbackJar, fallbackSha, expected)) {
                                try (OutputStream out = new FileOutputStream(identity)) {
                                    out.write(fallbackSha.getBytes("UTF-8"));
                                }
                                staleIdentity.delete();
                                try {
                                    AppLog.w(
                                            "CspEngine",
                                            "Plugin refresh failed, restored last good cached JAR: "
                                                    + address,
                                            fetchErr);
                                } catch (Throwable ignored) {
                                }
                                return fallbackJar;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
                throw fetchErr;
            } finally {
                temp.delete();
            }
        }
    }

    private static String readSmallAsciiToken(File file, int maxBytes) throws IOException {
        if (file == null || !file.isFile()) return "";
        byte[] buf = new byte[Math.max(16, maxBytes)];
        int off = 0;
        try (InputStream in = new FileInputStream(file)) {
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n < 0) break;
                off += n;
            }
        }
        return new String(buf, 0, off, "UTF-8").trim();
    }

    static boolean looksLikeHtmlInsteadOfJar(File file) {
        if (file == null || !file.isFile() || file.length() < 4) return true;
        byte[] head = new byte[(int) Math.min(256L, file.length())];
        try (InputStream in = new FileInputStream(file)) {
            int read = in.read(head);
            if (read < 4) return true;
            if ((head[0] & 0xFF) == 0x50 && (head[1] & 0xFF) == 0x4B) return false;
            String rawPrefix = new String(head, 0, read, "UTF-8");
            if (!rawPrefix.isEmpty() && rawPrefix.charAt(0) == '\uFEFF') {
                rawPrefix = rawPrefix.substring(1);
            }
            String prefix = rawPrefix.trim().toLowerCase(Locale.ROOT);
            return prefix.startsWith("<!doctype html")
                    || prefix.startsWith("<html")
                    || prefix.startsWith("<head")
                    || prefix.startsWith("<script")
                    || prefix.startsWith("<!--")
                    || prefix.startsWith("<?xml")
                    || (prefix.startsWith("{")
                            && prefix.contains("\"code\"")
                            && !prefix.contains("dex"));
        } catch (Exception ignored) {
            return false;
        }
    }

    private static void checkRequest() throws IOException {
        RequestScope scope = RequestScope.current();
        if (scope != null) scope.check();
        else if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
    }

    static String hex(byte[] bytes) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder s = new StringBuilder();
        for (byte b : d) s.append(String.format(Locale.ROOT, "%02x", b & 255));
        return s.toString();
    }

    static int cachedJarCount(Context ctx) {
        if (ctx == null || ctx.getFilesDir() == null) return 0;
        File folder = new File(ctx.getFilesDir(), "csp");
        File[] files = folder.listFiles();
        if (files == null) return 0;
        int count = 0;
        for (File f : files) {
            if (f != null && f.isFile() && f.getName().endsWith(".jar")) count++;
        }
        return count;
    }

    static long cachedJarBytes(Context ctx) {
        if (ctx == null || ctx.getFilesDir() == null) return 0L;
        File folder = new File(ctx.getFilesDir(), "csp");
        File[] files = folder.listFiles();
        if (files == null) return 0L;
        long bytes = 0L;
        for (File f : files) {
            if (f != null && f.isFile()) bytes += Math.max(0L, f.length());
        }
        return bytes;
    }

    static List<String> collectDistinctJarDeclarations(Cms.Config cfg) {
        if (cfg == null) return Collections.emptyList();
        LinkedHashSet<String> set = new LinkedHashSet<>();
        if (cfg.spider != null && !cfg.spider.trim().isEmpty()) {
            set.add(cfg.spider.trim());
        }
        if (cfg.sites != null) {
            for (Cms.Site s : cfg.sites) {
                if (s == null) continue;
                String jar = s.primaryJar(cfg);
                if (jar != null && !jar.trim().isEmpty()) {
                    set.add(jar.trim());
                }
                if (set.size() >= 8) break;
            }
        }
        return new ArrayList<>(set);
    }

    static int preloadConfigJars(Context ctx, Cms.Config cfg) throws Exception {
        List<String> decls = collectDistinctJarDeclarations(cfg);
        if (decls.isEmpty()) return 0;
        int loaded = 0;
        Exception lastErr = null;
        for (String decl : decls) {
            try {
                File f = obtain(ctx, decl);
                if (f != null && f.isFile()) loaded++;
            } catch (Exception e) {
                lastErr = e;
            }
        }
        if (loaded == 0 && lastErr != null) throw lastErr;
        return loaded;
    }

    /**
     * Marks cached HTTP spider JAR selectors for revalidation on next engine open while preserving
     * last-good {@code <sha256>.jar} files as offline fallback if upstream spider hosting fails.
     */
    static int invalidateHttpJarSelectorsForRefresh(Context ctx) {
        return invalidateHttpJarSelectorsForRefresh(ctx != null ? ctx.getFilesDir() : null);
    }

    static int invalidateHttpJarSelectorsForRefresh(File filesDir) {
        if (filesDir == null) return 0;
        VERIFIED_CACHE.clear();
        clearPrimedPanHelpers();
        evictPureDexLoadersForCookieSync();
        File folder = new File(filesDir, "csp");
        File[] files = folder.listFiles();
        if (files == null) return 0;
        int invalidated = 0;
        for (File f : files) {
            if (f == null || !f.isFile()) continue;
            String name = f.getName();
            if (!name.startsWith("selection-") || !name.endsWith(".txt")) continue;
            String keyPart = name.substring("selection-".length());
            File stale = new File(folder, "stale-" + keyPart);
            if (stale.exists()) stale.delete();
            if (f.renameTo(stale)) {
                invalidated++;
            } else if (f.delete()) {
                invalidated++;
            }
        }
        return invalidated;
    }

    static long clearCachedJars(Context ctx) {
        if (ctx == null || ctx.getFilesDir() == null) return 0L;
        VERIFIED_CACHE.clear();
        File folder = new File(ctx.getFilesDir(), "csp");
        File[] files = folder.listFiles();
        if (files == null) return 0L;
        long freed = 0L;
        for (File f : files) {
            if (f != null
                    && f.isFile()
                    && (f.getName().endsWith(".jar")
                            || f.getName().endsWith(".txt")
                            || f.getName().endsWith(".tmp"))) {
                long len = Math.max(0L, f.length());
                if (f.delete()) freed += len;
            }
        }
        return freed;
    }

    void diagnostic(String state, String className, Throwable error) {
        if (error != null) AppLog.w("CspEngine", state + ":" + className, error);
        try {
            JSONObject j = new JSONObject();
            j.put("state", state);
            j.put("class", className);
            j.put("error_type", error == null ? JSONObject.NULL : error.getClass().getName());
            j.put("elapsed_ms", android.os.SystemClock.elapsedRealtime());
            if (error != null) {
                JSONArray stack = new JSONArray();
                StackTraceElement[] elements = error.getStackTrace();
                for (int i = 0; i < Math.min(8, elements.length); i++)
                    stack.put(elements[i].getClassName() + "." + elements[i].getMethodName());
                j.put("frames", stack);
            }
            try (OutputStream out =
                    app.openFileOutput("csp-diagnostic.json", Context.MODE_PRIVATE)) {
                out.write(j.toString(2).getBytes("UTF-8"));
            }
        } catch (Exception ignored) {
        }
    }
}
