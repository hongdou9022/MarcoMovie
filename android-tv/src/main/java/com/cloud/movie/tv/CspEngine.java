package com.cloud.movie.tv;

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
            android.app.Activity current = MainActivity.activeActivity;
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
                            && fallback.resolveActivity(base.getPackageManager()) != null) {
                        base.startActivity(fallback, options);
                        return;
                    }
                } catch (Throwable ignored) {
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

    public static void onPluginDanmaku(String path) {
        onPluginDanmaku(path, null);
    }

    static void onPluginDanmaku(String path, DanmuOwnership.RequestContext explicitOwner) {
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

    interface WebsiteGrant {
        boolean valid();

        JSONObject panExt(int port) throws Exception;
    }

    private final WebsiteGrant websiteGrant;
    private final Object websiteOwner;
    private volatile boolean websiteClosed;
    private static final Map<ClassLoader, Object> WEBSITE_OWNERS =
            Collections.synchronizedMap(new WeakHashMap<ClassLoader, Object>());

    // Nested loaders can surface later via plugin lifecycle callbacks. Keep ownership
    // for the lifetime of each loader, including after its session has been revoked.
    static Object websiteOwner(ClassLoader loader) {
        for (ClassLoader current = loader; current != null; current = current.getParent()) {
            Object owner = WEBSITE_OWNERS.get(current);
            if (owner != null) return owner;
        }
        return null;
    }

    private static void markWebsiteLoader(ClassLoader loader, Object owner) {
        if (loader == null || owner == null || loader == CspEngine.class.getClassLoader()) return;
        synchronized (WEBSITE_OWNERS) {
            if (websiteOwner(loader) == null) WEBSITE_OWNERS.put(loader, owner);
        }
        ALL_PLUGIN_LOADERS.remove(loader);
    }

    public CspEngine(Application application, Cms.Config config, Cms.Site selected)
            throws Exception {
        this(application, config, selected, null);
    }

    CspEngine(Application application, Cms.Config config, Cms.Site selected, WebsiteGrant grant)
            throws Exception {
        websiteGrant = grant;
        websiteOwner = grant == null ? null : new Object();
        app = wrapPluginApplication(application);
        this.config = config;
        site = selected;
        if (!eligible(selected)) throw new IOException("此来源不是实验 CSP JAR 接口支持的 csp_ 站点");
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
            if (grant != null && (!primaryJar.equals(requestedJar) || !grant.valid()))
                throw new IOException("网站网盘授权已变化，请重新选择线路");
            DexClassLoader loader = loader(app, artifact, resolvedSha, websiteOwner);
            try (InputStream resource = loader.getResourceAsStream("classes.dex")) {
                if (resource == null && Cms.isHttp(primaryJar.split(";", 2)[0])) {
                    // Only a missing loader resource warrants refreshing a downloaded artifact.
                    evictCachedArtifact(application, primaryJar, artifact, resolvedSha);
                    artifact = obtain(application, primaryJar);
                    resolvedSha = digest(artifact, "SHA-256");
                    loader = loader(app, artifact, resolvedSha, websiteOwner);
                    try (InputStream refreshed = loader.getResourceAsStream("classes.dex")) {
                        if (refreshed == null) throw new IOException("插件类加载器无法读取原始资源");
                    }
                } else if (resource == null) throw new IOException("插件类加载器无法读取原始资源");
            }
            pluginArtifact = artifact;
            pluginSha256 = resolvedSha;
            pluginLock = new Object();
            String className = "com.github.catvod.spider." + site.api.substring(4);
            boolean usingRequestedJar = primaryJar.equals(requestedJar);
            Thread caller = Thread.currentThread();
            ClassLoader previous = caller.getContextClassLoader();
            java.util.concurrent.locks.ReentrantLock guardInit = null;
            caller.setContextClassLoader(loader);
            try {
                Class<?> spiderType = loader.loadClass(className);
                guardInit = CspGuardInit.acquire(spiderType);
                if (grant != null && !grant.valid()) throw new IOException("网站网盘授权已变化，请重新选择线路");
                Map<String, String> approvedCreds =
                        usingRequestedJar
                                ? NetdiskCookieSync.approvedCredentials(
                                        unwrapApplication(app), config, site)
                                : Collections.<String, String>emptyMap();
                // FTY Guard spiders read files/mybd_cookie during construction, before init().
                if (usingRequestedJar
                        && grant == null
                        && guardInit != null
                        && approvedCreds.containsKey("baidu")) {
                    restoreFtyBaiduSession(
                            unwrapApplication(app), loader, approvedCreds.get("baidu"));
                }
                // Credential preparation can outlive a search or its website grant.
                if (guardInit != null) {
                    if (grant != null && !grant.valid()) throw new IOException("网站网盘授权已变化，请重新选择线路");
                    CspGuardInit.checkBudget();
                    AppLog.i("CspGuardInit", "constructor enter");
                }
                Object candidate;
                try {
                    candidate = spiderType.getDeclaredConstructor().newInstance();
                } finally {
                    if (guardInit != null) AppLog.i("CspGuardInit", "constructor leave");
                }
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
                            if (grant != null) {
                                collectPluginLoaders(loader, spider);
                                if (websiteOwner(panClass.getClassLoader()) != websiteOwner)
                                    throw new IOException("插件不支持独立网盘授权");
                                JSONObject urls = grant.panExt(ProxyAddress.port);
                                if (urls == null) throw new IOException("网站网盘授权已失效");
                                String raw = ext == null ? "" : ext.toString().trim();
                                if (raw.isEmpty() || raw.startsWith("{")) {
                                    JSONObject merged =
                                            raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
                                    for (Iterator<String> it = urls.keys(); it.hasNext(); ) {
                                        String field = it.next();
                                        merged.put(field, urls.getString(field));
                                    }
                                    ext = merged;
                                } else if (!Modifier.isAbstract(panClass.getModifiers())) {
                                    Object helper = panClass.getDeclaredConstructor().newInstance();
                                    if (helper instanceof Spider)
                                        ((Spider) helper).init(app, urls.toString());
                                }
                            } else if (verifiedPanAccountStore || !approvedCreds.isEmpty()) {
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
                    if (usingRequestedJar && grant == null && approvedCreds.containsKey("quark")) {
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
                if (guardInit != null) guardInit.unlock();
                caller.setContextClassLoader(previous);
            }
            if (grant == null) {
                activeJarDeclaration = primaryJar;
                activeProxyLoader = loader;
            }
            collectPluginLoaders(loader, spider);
            syncPluginProxyPort(loader, ProxyAddress.port);
            syncPluginActivity(loader, MainActivity.activeActivity);
            diagnostic("loaded", className, null);
        } catch (Throwable error) {
            Throwable cause = unwrap(error);
            if (grant != null) throw new IOException("网站授权的网盘插件初始化失败");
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
        return loader(app, artifact, sha, null);
    }

    // Pan keeps static drive clients. A grant must not seed the shared per-JAR loader.
    private static DexClassLoader loader(Application app, File artifact, String sha, Object owner)
            throws Exception {
        boolean isolated = owner != null;
        app = wrapPluginApplication(app);
        DexClassLoader fast = isolated ? null : LOADERS.get(sha);
        if (fast != null) {
            return fast;
        }
        synchronized (lockForArtifactSha(sha)) {
            DexClassLoader existing = isolated ? null : LOADERS.get(sha);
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
            if (isolated) markWebsiteLoader(loader, owner);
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
            if (!isolated) ALL_PLUGIN_LOADERS.add(loader);
            if (!isolated) LOADERS.put(sha, loader);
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
        Object owner = websiteOwner(rootLoader);
        if (owner != null) {
            for (ClassLoader child : found) {
                if (child instanceof dalvik.system.BaseDexClassLoader
                        && !LOADERS.containsValue(child)) markWebsiteLoader(child, owner);
            }
            for (Iterator<ClassLoader> it = found.iterator(); it.hasNext(); )
                if (websiteOwner(it.next()) != owner) it.remove();
            return found;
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
        for (Iterator<ClassLoader> it = found.iterator(); it.hasNext(); )
            if (websiteOwner(it.next()) != null) it.remove();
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
        synchronized (LOADER_LOCK) {
            Iterator<Map.Entry<String, DexClassLoader>> it = LOADERS.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, DexClassLoader> entry = it.next();
                String sha = entry.getKey();
                if (sha == null || NATIVE_LIB_SHAS.contains(sha)) {
                    // Never drop a ClassLoader that loaded native .so libs: reloading the same
                    // .so in a second ClassLoader throws UnsatisfiedLinkError on Android.
                    continue;
                }
                DexClassLoader cl = entry.getValue();
                it.remove();
                if (cl != null) {
                    ALL_PLUGIN_LOADERS.remove(cl);
                    INITIALIZED_PROXY_LOADERS.remove(cl);
                    if (activeProxyLoader == cl) activeProxyLoader = null;
                }
                evicted++;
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
                markWebsiteLoader(
                        dcl, websiteOwner(Thread.currentThread().getContextClassLoader()));
                if (websiteOwner(dcl) == null) ALL_PLUGIN_LOADERS.add(dcl);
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
        return s != null
                && s.type == 3
                && s.api != null
                && s.api.startsWith("csp_")
                && s.api.substring(4).matches("[A-Za-z0-9_$.]+");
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
        TvCloudShareResolver.clearAllLeases();
        WebsitePlayback.clear();
        PRIMED_PAN_EXT_BY_CLASS.clear();
    }

    // A private Pan loader has no generic proxy entry. Each playback result binds an
    // opaque URL to one immutable request. A caller may only vary the byte range.
    static final class WebsitePlayback {
        private static final LinkedHashMap<String, WebsitePlayback> routes = new LinkedHashMap<>();
        final java.lang.ref.WeakReference<CspEngine> owner;
        final Map<String, String> query;

        private WebsitePlayback(CspEngine engine, Map<String, String> query) {
            this.owner = new java.lang.ref.WeakReference<>(engine);
            this.query = query;
        }

        static synchronized void clear() {
            routes.clear();
        }

        static synchronized void revoke(CspEngine engine) {
            for (Iterator<WebsitePlayback> it = routes.values().iterator(); it.hasNext(); ) {
                CspEngine current = it.next().owner.get();
                if (current == null || current == engine) it.remove();
            }
        }

        static String bind(CspEngine engine, String raw) throws Exception {
            JSONObject result = new JSONObject(raw);
            if (result.has("url")) result.put("url", bindValue(engine, result.opt("url"), 0));
            return result.toString();
        }

        private static Object bindValue(CspEngine engine, Object value, int depth)
                throws Exception {
            if (depth > 8) throw new IOException("网盘播放结果无效");
            if (value instanceof JSONArray) {
                JSONArray array = (JSONArray) value;
                for (int i = 0; i < array.length(); i++)
                    array.put(i, bindValue(engine, array.get(i), depth + 1));
            } else if (value instanceof JSONObject) {
                JSONObject item = (JSONObject) value;
                for (String key : new String[] {"url", "urls", "values", "src", "playUrl"})
                    if (item.has(key)) item.put(key, bindValue(engine, item.get(key), depth + 1));
            } else if (value instanceof String) {
                String text = ((String) value).trim();
                if (text.startsWith("[") || text.startsWith("{")) {
                    Object decoded = new org.json.JSONTokener(text).nextValue();
                    if (decoded instanceof JSONArray || decoded instanceof JSONObject)
                        return bindValue(engine, decoded, depth + 1);
                }
                String url = ProxyAddress.rewrite(text, ProxyAddress.port);
                if (!url.startsWith(ProxyAddress.base() + "/proxy?")) return value;
                String rawQuery = new URI(url).getRawQuery();
                Map<String, String> original = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
                for (String pair : rawQuery.split("&")) {
                    String[] parts = pair.split("=", 2);
                    String key = URLDecoder.decode(parts[0], "UTF-8");
                    if ("_mm_token".equalsIgnoreCase(key)) continue;
                    original.put(
                            key, parts.length == 1 ? "" : URLDecoder.decode(parts[1], "UTF-8"));
                }
                String ticket = UUID.randomUUID().toString();
                synchronized (WebsitePlayback.class) {
                    while (routes.size() >= 128) routes.remove(routes.keySet().iterator().next());
                    routes.put(ticket, new WebsitePlayback(engine, original));
                }
                return ProxyAddress.rewrite("proxy://do=website-play&ticket=" + ticket);
            }
            return value;
        }

        static Object[] resolve(String ticket, String range) throws IOException {
            WebsitePlayback route;
            synchronized (WebsitePlayback.class) {
                route = routes.get(ticket);
            }
            CspEngine engine = route == null ? null : route.owner.get();
            if (engine == null || engine.websiteGrant == null) return null;
            engine.checkWebsiteGrant();
            Map<String, String> params = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            params.putAll(route.query);
            JSONObject headers = new JSONObject();
            try {
                if (range != null && range.matches("(?i)bytes=[0-9]{0,19}-[0-9]{0,19}")) {
                    params.put("Range", range);
                    headers.put("Range", range);
                }
                params.put("request-headers", headers.toString());
                ClassLoader loader = engine.spider.getClass().getClassLoader();
                Object[] result = invokeProxyOnLoader(loader, params, engine.websiteOwner);
                engine.checkWebsiteGrant();
                return result;
            } catch (Throwable denied) {
                throw new IOException("网站网盘播放代理不可用");
            }
        }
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

    private static Object[] invokeProxyOnLoader(
            ClassLoader rootLoader, Map<String, String> params, Object owner) throws Throwable {
        if (websiteOwner(rootLoader) != owner) return null;
        Throwable last = null;
        Object[] fallbackResult = null;
        String doVal = params == null ? "" : String.valueOf(params.get("do"));
        boolean isDanmuRoute = doVal != null && doVal.toLowerCase(Locale.ROOT).contains("danm");
        for (ClassLoader cl : collectPluginLoaders(rootLoader, null)) {
            if (websiteOwner(cl) != owner) continue;
            for (String proxyClassName :
                    new String[] {
                        "com.github.catvod.spider.Proxy", "com.github.catvod.spider.ProxyOrigin"
                    }) {
                try {
                    Class<?> proxyCls = Class.forName(proxyClassName, false, cl);
                    if (websiteOwner(proxyCls.getClassLoader()) != owner) continue;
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
            if (websiteOwner(candidate) != null) continue;
            syncPluginProxyPort(candidate, ProxyAddress.port);
            initPluginProxy(candidate);
            syncPluginActivity(candidate, MainActivity.activeActivity);
            try {
                Object[] res = invokeProxyOnLoader(candidate, params, null);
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

    private void checkWebsiteGrant() throws IOException {
        if (websiteGrant != null && (websiteClosed || !websiteGrant.valid()))
            throw new IOException("网站网盘授权已变化");
    }

    private String call(String operation, Call c, boolean cmsObject) throws Exception {
        synchronized (pluginLock) {
            checkWebsiteGrant();
            try {
                if ("player".equals(operation)
                        || "detail".equals(operation)
                        || "action".equals(operation)) {
                    syncAllPluginActivities(MainActivity.activeActivity);
                }
                String result = c.run();
                checkWebsiteGrant();
                if (result == null || result.trim().isEmpty()) throw new IOException("插件返回空结果");
                if (websiteGrant != null && "player".equals(operation))
                    result = WebsitePlayback.bind(this, result);
                if (cmsObject) new JSONObject(result);
                if ("player".equals(operation) || "action".equals(operation)) {
                    diagnostic(operation + "_ok", site.api, null);
                }
                return result;
            } catch (Throwable t) {
                Throwable error = unwrap(t);
                if (websiteGrant != null) throw new IOException("网站授权插件请求失败");
                String failure = com.pilipala.source.PluginResponse.formatFailure(error);
                if (!failure.isEmpty()) {
                    diagnostic(operation + "_failed", site.api, new IOException(failure));
                    throw new EngineException(failure, null);
                }
                diagnostic(operation + "_failed", site.api, error);
                throw new EngineException(
                        "扩展来源请求失败：" + error.getClass().getSimpleName() + "。请检查来源或稍后重试。", error);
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

    public String home() throws Exception {
        String res = call("home", () -> spider.homeContent(true));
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
        return call("category", () -> spider.categoryContent(id, "" + page, true, values));
    }

    private String requestSpiderDetail(String id) throws Exception {
        // Some JARs consume or rewrite this list while resolving folders and detail actions.
        ArrayList<String> ids = new ArrayList<>(1);
        ids.add(id);
        return spider.detailContent(ids);
    }

    public String detail(String id) throws Exception {
        return call(
                "detail",
                () -> {
                    ClassLoader spiderLoader = spider.getClass().getClassLoader();
                    if (websiteGrant == null && spiderLoader instanceof DexClassLoader) {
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

    private String search(String keyword, int page, boolean requireResponse) throws Exception {
        return call(
                "search",
                () -> {
                    Throwable lastError = null;
                    String raw = null;
                    boolean quick = site != null && site.quickSearch;
                    if (page <= 1) {
                        boolean signatureUnsupported = false;
                        try {
                            if (requireResponse
                                    && spider.getClass()
                                                    .getMethod(
                                                            "searchContent",
                                                            String.class,
                                                            boolean.class)
                                                    .getDeclaringClass()
                                            == Spider.class) {
                                if (spider.getClass()
                                                .getMethod(
                                                        "searchContent",
                                                        String.class,
                                                        boolean.class,
                                                        String.class)
                                                .getDeclaringClass()
                                        == Spider.class) throw new IOException("插件未提供搜索接口");
                                signatureUnsupported = true;
                            } else raw = spider.searchContent(keyword, quick);
                        } catch (NoSuchMethodError
                                | UnsupportedOperationException
                                | AbstractMethodError unsupported) {
                            signatureUnsupported = true;
                            lastError = unwrap(unsupported);
                        } catch (Throwable t) {
                            lastError = unwrap(t);
                            if (lastError instanceof InterruptedIOException
                                    || lastError instanceof InterruptedException
                                    || Thread.currentThread().isInterrupted()) {
                                if (lastError instanceof Exception) throw (Exception) lastError;
                                throw new InterruptedIOException("搜索已取消");
                            }
                            if (lastError instanceof NoSuchMethodException
                                    || lastError instanceof UnsupportedOperationException) {
                                signatureUnsupported = true;
                            }
                        }
                        if (((signatureUnsupported || raw == null) && lastError == null
                                        || signatureUnsupported)
                                && !Thread.currentThread().isInterrupted()) {
                            try {
                                String alt = spider.searchContent(keyword, quick, "1");
                                if (alt != null && !alt.trim().isEmpty()) {
                                    raw = alt;
                                    lastError = null;
                                }
                            } catch (Throwable t) {
                                if (lastError == null) lastError = unwrap(t);
                            }
                        }
                    } else {
                        try {
                            raw = spider.searchContent(keyword, quick, "" + page);
                        } catch (Throwable t) {
                            lastError = unwrap(t);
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
            Class<?> pan = TvFtyQuarkSession.findPanClass(spider);
            if (pan == null) return;
            Class<?> drive =
                    Class.forName("com.github.catvod.spider.Cloud_uc", false, pan.getClassLoader());
            if (drive.getClassLoader() != pan.getClassLoader()
                    || !Spider.class.isAssignableFrom(drive)) {
                return;
            }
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
            Class<?> cls = Class.forName("com.cloud.movie.tv.PluginDialogStyler");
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
                    Class.forName("com.cloud.movie.tv.PluginDialogStyler")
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
            Class.forName("com.cloud.movie.tv.PluginDialogStyler")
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

    public String player(String flag, String id) throws Exception {
        return call(
                "player",
                () -> {
                    ClassLoader spiderLoader = spider.getClass().getClassLoader();
                    if (websiteGrant == null) lastPlayerLoader = spiderLoader;
                    if (websiteGrant == null && spiderLoader instanceof DexClassLoader) {
                        activeProxyLoader = (DexClassLoader) spiderLoader;
                    }
                    initPluginProxy(spiderLoader);
                    DanmuOwnership.RequestContext ownerCtx = DanmuOwnership.GLOBAL.activeContext();
                    DanmuOwnership.GLOBAL.beginActiveResolveCall(ownerCtx);
                    try {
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
                                (isGuardSite || isQuarkLine || isUcLine)
                                        ? NetdiskCookieSync.approvedCredentials(
                                                unwrapApplication(app), config, site)
                                        : Collections.<String, String>emptyMap();

                        if (isGuardSite && isUcLine && approved.containsKey("uc")) {
                            String ucTvToken = approved.get("uc_tv");
                            if (ucTvToken != null
                                    && !ucTvToken.trim().isEmpty()
                                    && id != null
                                    && !id.trim().isEmpty()) {
                                try {
                                    String directUc =
                                            TvCloudShareResolver.resolveUcSharePlayerJson(
                                                    unwrapApplication(app),
                                                    config,
                                                    site,
                                                    id,
                                                    approved.get("uc"),
                                                    ucTvToken);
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

                        if (isGuardSite && isQuarkLine && approved.containsKey("quark")) {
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
                            // resolve the share directly before Cloud_quark can pop up a QR dialog.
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

                        boolean suppressUnsolicitedPluginQr =
                                isQuarkLine && (approved.containsKey("quark") || vaultHasQuark);
                        int qrLeaseId =
                                suppressUnsolicitedPluginQr
                                        ? beginManagedPlaybackResolveReflectively(
                                                site != null ? site.key : "", "quark")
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
                                            false,
                                            "");
                        } else if (isGuardSite
                                && "baidu".equals(lineDrive)
                                && resolved != null
                                && resolved.trim().startsWith("{")) {
                            resolved = TvFtyBaiduStream.route(this, flag, resolved);
                        }
                        return resolved;
                    } finally {
                        DanmuOwnership.GLOBAL.endActiveResolveCall(ownerCtx);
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
        boolean noResult = value.isEmpty();
        if (noResult) {
            if (lastError instanceof Exception) throw (Exception) lastError;
            if (lastError != null) throw new IOException(lastError);
            // Some direct-link spiders implement playerContent as a no-op.
            value = id == null ? "" : id.trim();
        }
        String problem = MediaOptions.addressFailure(value);
        if (problem != null)
            return new JSONObject().put("url", "").put("parse", 0).put("msg", problem).toString();
        if (!noResult && !Cms.isMedia(value) && !value.startsWith("magnet:?")) {
            String message = "来源未返回有效的播放地址，请切换线路";
            if (value.length() <= 200
                    && !value.contains("://")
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
        synchronized (pluginLock) {
            checkWebsiteGrant();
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
        synchronized (pluginLock) {
            checkWebsiteGrant();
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
                } catch (Throwable ignored) {
                }
                Throwable cause = unwrap(error);
                diagnostic("detail_action_failed", site.api, cause);
                throw new EngineException("来源交互失败：" + cause.getClass().getSimpleName(), cause);
            }
        }
    }

    public boolean requiresExternalRuntime() {
        return true;
    }

    public void close() {
        synchronized (pluginLock) {
            if (websiteGrant != null) {
                websiteClosed = true;
                WebsitePlayback.revoke(this);
                ClassLoader isolated = spider.getClass().getClassLoader();
                if (activeProxyLoader == isolated) activeProxyLoader = null;
                ALL_PLUGIN_LOADERS.remove(isolated);
                INITIALIZED_PROXY_LOADERS.remove(isolated);
            }
            try {
                spider.destroy();
            } catch (Throwable e) {
                AppLog.w("CspEngine", "destroy failed: " + site.api, e);
            }
        }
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
            File localFile = new File(URI.create(address));
            String allowedPrefix = app.getFilesDir().getCanonicalPath() + File.separator;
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
        SharedPreferences prefs = app.getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE);
        boolean onlyHttps = prefs.getBoolean(Prefs.ONLY_ALLOW_HTTPS_PLUGINS, false);
        boolean isCleartextHttp = address.toLowerCase(Locale.ROOT).startsWith("http://");
        if (onlyHttps && isCleartextHttp) {
            throw new IOException(
                    "安全策略已阻止加载明文 HTTP 插件，请使用 HTTPS 链接或在设置中关闭「仅允许 HTTPS 插件」: " + address);
        }
        if (isCleartextHttp && expected.isEmpty()) {
            AppLog.w("CspEngine", "安全警告：正在从明文 HTTP 地址加载未校验 MD5 的 Spider 插件: " + address);
            new Handler(Looper.getMainLooper())
                    .post(
                            () -> {
                                try {
                                    Toast.makeText(
                                                    app,
                                                    "安全提示：正在从明文 HTTP 地址加载未校验的插件 (" + address + ")",
                                                    Toast.LENGTH_LONG)
                                            .show();
                                } catch (Throwable ignored) {
                                }
                            });
        }
        File folder = new File(app.getFilesDir(), "csp");
        if (!folder.exists() && !folder.mkdirs()) throw new IOException("插件目录不可用");
        String key = hex(declaration.getBytes("UTF-8"));
        // Lock-free fast path for already-verified cached JARs so concurrent global search threads
        // never stall waiting on per-artifact monitor contention.
        File fastIdentity = new File(folder, "selection-" + key + ".txt");
        if (fastIdentity.isFile() && fastIdentity.length() == 64) {
            try (InputStream in = new FileInputStream(fastIdentity)) {
                String fastSha = Cms.read(in, 128).trim();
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
            if (identity.exists()) {
                String sha;
                try (InputStream in = new FileInputStream(identity)) {
                    sha = Cms.read(in, 128).trim();
                }
                if (sha.matches("[0-9a-f]{64}")) {
                    File cached = new File(folder, sha + ".jar");
                    if (verifyCachedArtifact(cached, sha, expected)) return cached;
                }
            }
            File temp = File.createTempFile("incoming-", ".tmp", folder);
            try {
                URL next = new URL(Cms.normalizeHttp(address));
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
                for (int redirect = 0; redirect < 5 && !done; redirect++) {
                    checkRequest();
                    boolean canFallbackDirect =
                            !forceDirect && ProxyAddress.hasActiveHttpProxy(next);
                    HttpURLConnection c = ProxyAddress.openHttpConnection(next, forceDirect);
                    boolean fastFail = RequestScope.isSearchFastFail();
                    c.setConnectTimeout(
                            RequestScope.boundedTimeoutMs(fastFail ? 4000 : 10000, 1200));
                    c.setReadTimeout(RequestScope.boundedTimeoutMs(fastFail ? 6000 : 18000, 1500));
                    c.setInstanceFollowRedirects(false);
                    c.setRequestProperty("User-Agent", Cms.USER_AGENT);
                    if (authorization != null) c.setRequestProperty("Authorization", authorization);
                    RequestScope.attach(c);
                    try {
                        int code;
                        try {
                            code = c.getResponseCode();
                        } catch (ConnectException | SocketTimeoutException proxyIo) {
                            if (canFallbackDirect) {
                                forceDirect = true;
                                redirect--;
                                continue;
                            }
                            throw proxyIo;
                        }
                        if (canFallbackDirect && ProxyAddress.shouldRetryDirectAfterStatus(code)) {
                            forceDirect = true;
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
                        if (code < 200 || code >= 300) throw new IOException("插件下载失败 HTTP " + code);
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
                        done = true;
                    } finally {
                        RequestScope.detach(c);
                        c.disconnect();
                    }
                }
                if (!done) throw new IOException("插件重定向次数过多");
                String actualMd5 = expected.isEmpty() ? "" : digest(temp, "MD5");
                if (!expected.isEmpty() && !expected.equals(actualMd5))
                    throw new IOException("插件 MD5 与配置不一致，已拒绝加载");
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
                return artifact;
            } finally {
                temp.delete();
            }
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
