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
    private static final int MAX_CACHED_PURE_DEX_LOADERS = 6;
    private static final Deque<String> LOADER_ORDER = new ArrayDeque<>();
    static final Map<String, DexClassLoader> LOADERS =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final Set<String> NATIVE_LIB_SHAS =
            Collections.newSetFromMap(
                    new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
    private static final Set<String> OBSERVED_PLUGIN_DBS =
            Collections.newSetFromMap(
                    new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
    private static final Object LOADER_LOCK = new Object();
    static final Set<ClassLoader> ALL_PLUGIN_LOADERS =
            Collections.synchronizedSet(
                    Collections.newSetFromMap(new WeakHashMap<ClassLoader, Boolean>()));
    static final Map<ClassLoader, Set<ClassLoader>> OWNED_CHILD_LOADERS =
            Collections.synchronizedMap(new WeakHashMap<>());
    static final Set<ClassLoader> UNREADY_LOADERS =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    static final Set<ClassLoader> INITIALIZED_PROXY_LOADERS =
            Collections.synchronizedSet(
                    Collections.newSetFromMap(new WeakHashMap<ClassLoader, Boolean>()));
    private static final java.util.concurrent.atomic.AtomicInteger READY_LOADER_GEN =
            new java.util.concurrent.atomic.AtomicInteger();
    private static volatile int lastSyncedActivityHash;
    private static volatile int lastSyncedProxyPort = -1;
    private static volatile int lastSyncedLoaderGen = -1;
    static volatile String activeJarDeclaration = "";
    static volatile DexClassLoader activeProxyLoader;
    static volatile String pendingPluginDanmaku = "";
    static volatile long pendingPluginDanmakuAtMs = 0L;
    static volatile PluginApplication pluginAppWrapper;
    private static final ThreadLocal<Boolean> ALLOW_HOST_SYSTEM_TOAST = new ThreadLocal<>();
    private static final java.util.concurrent.atomic.AtomicBoolean TOAST_GUARD_INSTALLED =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private static volatile long lastSuppressedToastLogAtMs;

    private static final Object TOAST_GUARD_LOCK = new Object();

    private static Object defaultPrimitiveReturn(Class<?> returnType) {
        if (returnType == boolean.class) return Boolean.FALSE;
        if (returnType == int.class) return 0;
        if (returnType == long.class) return 0L;
        if (returnType == short.class) return (short) 0;
        if (returnType == byte.class) return (byte) 0;
        if (returnType == char.class) return '\0';
        if (returnType == float.class) return 0f;
        if (returnType == double.class) return 0d;
        return null;
    }

    static void installBackgroundPluginToastGuard() {
        if (TOAST_GUARD_INSTALLED.get()) return;
        synchronized (TOAST_GUARD_LOCK) {
            if (TOAST_GUARD_INSTALLED.get()) return;
            try {
                Method getService = Toast.class.getDeclaredMethod("getService");
                getService.setAccessible(true);
                final Object realService = getService.invoke(null);
                if (realService == null) return;
                if (java.lang.reflect.Proxy.isProxyClass(realService.getClass())) {
                    TOAST_GUARD_INSTALLED.set(true);
                    return;
                }
                Field sServiceField = Toast.class.getDeclaredField("sService");
                sServiceField.setAccessible(true);
                Class<?> serviceType = sServiceField.getType();
                if (!serviceType.isInterface()) return;
                Object guarded =
                        java.lang.reflect.Proxy.newProxyInstance(
                                serviceType.getClassLoader(),
                                new Class<?>[] {serviceType},
                                (proxy, method, args) -> {
                                    String mName = method.getName();
                                    if (mName != null
                                            && (mName.startsWith("enqueueToast")
                                                    || mName.startsWith("enqueueTextToast"))) {
                                        boolean hostAllowed =
                                                Boolean.TRUE.equals(ALLOW_HOST_SYSTEM_TOAST.get());
                                        boolean interactiveAllowed = false;
                                        if (!hostAllowed) {
                                            try {
                                                interactiveAllowed =
                                                        PluginDialogStyler
                                                                .isInteractivePluginUiAllowed(
                                                                        MainActivity
                                                                                .activeActivity);
                                            } catch (Throwable ignored) {
                                                interactiveAllowed = false;
                                            }
                                        }
                                        if (!hostAllowed && !interactiveAllowed) {
                                            long now = System.currentTimeMillis();
                                            if (now - lastSuppressedToastLogAtMs > 3000L) {
                                                lastSuppressedToastLogAtMs = now;
                                                AppLog.i(
                                                        "PluginGuard",
                                                        "suppressed unsolicited plugin Toast");
                                            }
                                            return defaultPrimitiveReturn(method.getReturnType());
                                        }
                                    }
                                    try {
                                        return method.invoke(realService, args);
                                    } catch (InvocationTargetException ite) {
                                        throw ite.getTargetException();
                                    }
                                });
                sServiceField.set(null, guarded);
                TOAST_GUARD_INSTALLED.set(true);
            } catch (Throwable ignored) {
            }
        }
    }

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

    private static final class ObservingSharedPreferences implements SharedPreferences {
        private final Context hostContext;
        private final String prefName;
        private final SharedPreferences delegate;

        ObservingSharedPreferences(
                Context hostContext, String prefName, SharedPreferences delegate) {
            this.hostContext = hostContext;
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
            Map<String, ?> raw = delegate.getAll();
            if (hostContext == null || raw == null || raw.isEmpty()) return raw;
            Map<String, Object> merged = new LinkedHashMap<>(raw);
            for (Map.Entry<String, Object> entry : merged.entrySet()) {
                String k = entry.getKey();
                noteKey(k);
                Object v = entry.getValue();
                if (v == null || v instanceof String) {
                    String curStr = v == null ? "" : (String) v;
                    String healed =
                            NetdiskCookieSync.healObservedPrefCredential(
                                    hostContext, prefName, k, curStr);
                    if (healed != null && !healed.isEmpty() && !healed.equals(curStr)) {
                        entry.setValue(healed);
                    }
                }
            }
            return merged;
        }

        @Override
        public String getString(String key, String defValue) {
            noteKey(key);
            String cur = delegate.getString(key, defValue);
            if (hostContext != null) {
                String probe = (cur != null && cur.equals(defValue)) ? "" : cur;
                String healed =
                        NetdiskCookieSync.healObservedPrefCredential(
                                hostContext, prefName, key, probe);
                if (healed != null && !healed.isEmpty() && !healed.equals(cur)) {
                    try {
                        delegate.edit().putString(key, healed).apply();
                    } catch (Throwable ignored) {
                    }
                    return healed;
                }
            }
            return cur;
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
            if (delegate.contains(key)) return true;
            if (hostContext != null) {
                String synced =
                        NetdiskCookieSync.resolveSyncedCredentialForObservedPref(
                                hostContext, prefName, key);
                if (!synced.isEmpty()) {
                    try {
                        delegate.edit().putString(key, synced).apply();
                    } catch (Throwable ignored) {
                    }
                    return true;
                }
            }
            return false;
        }

        @Override
        public Editor edit() {
            final Editor rawEditor = delegate.edit();
            return new Editor() {
                @Override
                public Editor putString(String key, String value) {
                    noteKey(key);
                    String safeVal =
                            hostContext != null
                                    ? NetdiskCookieSync.sanitizeObservedPrefWrite(
                                            hostContext, prefName, key, value)
                                    : value;
                    rawEditor.putString(key, safeVal);
                    return this;
                }

                @Override
                public Editor putStringSet(String key, Set<String> values) {
                    noteKey(key);
                    rawEditor.putStringSet(key, values);
                    return this;
                }

                @Override
                public Editor putInt(String key, int value) {
                    rawEditor.putInt(key, value);
                    return this;
                }

                @Override
                public Editor putLong(String key, long value) {
                    rawEditor.putLong(key, value);
                    return this;
                }

                @Override
                public Editor putFloat(String key, float value) {
                    rawEditor.putFloat(key, value);
                    return this;
                }

                @Override
                public Editor putBoolean(String key, boolean value) {
                    rawEditor.putBoolean(key, value);
                    return this;
                }

                @Override
                public Editor remove(String key) {
                    if (hostContext != null && key != null) {
                        String synced =
                                NetdiskCookieSync.resolveSyncedCredentialForObservedPref(
                                        hostContext, prefName, key);
                        if (!synced.isEmpty()) {
                            rawEditor.putString(key, synced);
                            return this;
                        }
                    }
                    rawEditor.remove(key);
                    return this;
                }

                @Override
                public Editor clear() {
                    rawEditor.clear();
                    return this;
                }

                @Override
                public boolean commit() {
                    return rawEditor.commit();
                }

                @Override
                public void apply() {
                    rawEditor.apply();
                }
            };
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

    static class PluginApplication extends Application {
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
                return new ObservingSharedPreferences(base, name, sp);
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
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * Per-plugin initialization Application wrapper that attributes lifecycle callbacks registered
     * during a specific plugin's {@code Init.init()} or {@code spider.init()} directly to that
     * plugin's root {@link ClassLoader}, eliminating cross-plugin attribution races under
     * concurrent initialization.
     */
    static final class ScopedPluginApplication extends PluginApplication {
        final ClassLoader ownerLoader;
        final IdentityHashMap<Object, Integer> registeredCallbackCounts = new IdentityHashMap<>();
        private volatile boolean trackingActive = true;

        ScopedPluginApplication(Application base, ClassLoader ownerLoader) {
            super(unwrapApplication(base));
            this.ownerLoader = ownerLoader;
        }

        @Override
        public void registerActivityLifecycleCallbacks(ActivityLifecycleCallbacks callback) {
            if (callback != null && trackingActive) {
                synchronized (registeredCallbackCounts) {
                    if (trackingActive) {
                        Integer prev = registeredCallbackCounts.get(callback);
                        registeredCallbackCounts.put(callback, prev == null ? 1 : prev + 1);
                    }
                }
            }
            super.registerActivityLifecycleCallbacks(callback);
        }

        @Override
        public void unregisterActivityLifecycleCallbacks(ActivityLifecycleCallbacks callback) {
            if (callback != null) {
                synchronized (registeredCallbackCounts) {
                    Integer prev = registeredCallbackCounts.get(callback);
                    if (prev != null) {
                        if (prev <= 1) {
                            registeredCallbackCounts.remove(callback);
                        } else {
                            registeredCallbackCounts.put(callback, prev - 1);
                        }
                    }
                }
            }
            super.unregisterActivityLifecycleCallbacks(callback);
        }

        void finishTracking() {
            trackingActive = false;
            synchronized (registeredCallbackCounts) {
                registeredCallbackCounts.clear();
            }
        }

        int trackedCallbackCount() {
            synchronized (registeredCallbackCounts) {
                return registeredCallbackCounts.size();
            }
        }

        List<Object> snapshotRegisteredCallbacks() {
            synchronized (registeredCallbackCounts) {
                return new ArrayList<>(registeredCallbackCounts.keySet());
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

    public static String detectLanAddress() {
        try {
            Class<?> cls = Class.forName("com.pilipala.marcomovie.NetdiskConfigWebServer");
            Object res = cls.getDeclaredMethod("detectLanIpv4").invoke(null);
            return res instanceof String ? (String) res : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static void onPluginConfigRefresh() {
        final MainActivity activity = MainActivity.activeActivity;
        if (activity == null || activity.isFinishing()) return;
        Thread t =
                new Thread(
                        () -> {
                            try {
                                Object cfg =
                                        MainActivity.class.getDeclaredField("config").get(activity);
                                Class<?> bridge =
                                        Class.forName("com.pilipala.marcomovie.ConfigCenterBridge");
                                boolean interactiveConfigSave =
                                        !activity.privateMode
                                                && !PrivacySpace.active
                                                && PluginDialogStyler.isInteractivePluginUiAllowed(
                                                        activity);
                                bridge.getDeclaredMethod(
                                                "syncAll",
                                                Context.class,
                                                Cms.Config.class,
                                                boolean.class,
                                                boolean.class,
                                                boolean.class)
                                        .invoke(
                                                null,
                                                activity,
                                                cfg instanceof Cms.Config ? (Cms.Config) cfg : null,
                                                Boolean.TRUE,
                                                Boolean.FALSE,
                                                Boolean.valueOf(interactiveConfigSave));
                                if (!activity.privateMode && !PrivacySpace.active) {
                                    NetdiskCookieSync.syncAllSourcesAsync(activity, false, null);
                                }
                                Class<?> panel =
                                        Class.forName("com.pilipala.marcomovie.AccountPanel");
                                panel.getDeclaredMethod("refreshActivePage").invoke(null);
                                onPluginUiRefresh();
                            } catch (Throwable ignored) {
                            }
                        },
                        "csp-config-refresh");
        t.setDaemon(true);
        t.start();
    }

    public static void onPluginUiRefresh() {
        final MainActivity activity = MainActivity.activeActivity;
        if (activity == null || activity.isFinishing()) return;
        activity.ui.post(() -> SourceController.refreshCurrentConfigCategory(activity, null));
    }

    public static void onPluginDanmaku(String path) {
        if (path == null || path.trim().isEmpty()) return;
        final String trimmed = path.trim();
        pendingPluginDanmaku = trimmed;
        pendingPluginDanmakuAtMs = System.currentTimeMillis();
        final MainActivity activity = MainActivity.activeActivity;
        if (activity != null && !activity.isFinishing()) {
            activity.ui.post(
                    () -> {
                        if (activity.isFinishing()) return;
                        if (activity.playbackControls != null) {
                            activity.playbackControls.applyExternalDanmaku(trimmed);
                        } else if (activity.inlinePlayer != null) {
                            activity.inlinePlayer.attachPluginDanmaku(trimmed);
                        }
                    });
        }
    }

    public static void onPluginSubtitle(String path) {
        if (path == null || path.trim().isEmpty()) return;
    }

    static String consumeRecentPluginDanmaku(long maxAgeMs) {
        String url = pendingPluginDanmaku;
        long at = pendingPluginDanmakuAtMs;
        if (url != null
                && !url.isEmpty()
                && at > 0L
                && (System.currentTimeMillis() - at) <= maxAgeMs) {
            pendingPluginDanmaku = "";
            pendingPluginDanmakuAtMs = 0L;
            return url;
        }
        return "";
    }

    final Application app;
    final Cms.Config ownerConfig;
    final Cms.Site site;
    private final Cms.Site declaredSite;
    final Spider spider;
    final java.util.concurrent.locks.ReentrantLock pluginLock =
            new java.util.concurrent.locks.ReentrantLock();
    private final Object leaseLock = new Object();
    private volatile boolean closed;
    private final java.util.concurrent.atomic.AtomicBoolean pendingDestroy =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private final java.util.concurrent.atomic.AtomicBoolean destroyed =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    final List<String> vipFlags;
    final String accountScope;
    private final File pluginArtifact;
    private String warmedUcGrant = "";
    private long warmedUcAt;
    private String warmedQuarkGrant = "";
    private long warmedQuarkAt;
    private long failedQuarkRefreshAt;
    private String warmedQuarkCookie = "";
    public final String pluginSha256;
    private volatile boolean homeWarmed = false;

    public CspEngine(Application application, Cms.Config config, Cms.Site selected)
            throws Exception {
        this(application, config, selected, null);
    }

    CspEngine(Application application, Cms.Config config, Cms.Site selected, Cms.Site declaration)
            throws Exception {
        installBackgroundPluginToastGuard();
        app = wrapPluginApplication(application);
        ownerConfig = config;
        site = selected;
        declaredSite = declaration != null ? declaration : selected;
        vipFlags =
                config != null && config.flags != null
                        ? new ArrayList<>(config.flags)
                        : Collections.<String>emptyList();
        if (!eligible(selected)) throw new IOException("此来源不是实验 CSP JAR 接口支持的 csp_ 站点");
        try {
            String primaryJar =
                    selected.jar != null && !selected.jar.trim().isEmpty()
                            ? selected.jar
                            : config.spider;
            String loadedJar = primaryJar;
            File artifact;
            try {
                artifact = obtain(application, primaryJar);
            } catch (Exception firstError) {
                if (selected.jar != null
                        && !selected.jar.trim().isEmpty()
                        && config.spider != null
                        && !config.spider.trim().isEmpty()
                        && !selected.jar.equals(config.spider)) {
                    artifact = obtain(application, config.spider);
                    loadedJar = config.spider;
                } else {
                    throw firstError;
                }
            }
            String resolvedSha = digest(artifact, "SHA-256");
            DexClassLoader loader;
            try {
                loader = loader(app, artifact, resolvedSha);
                try (InputStream resource = loader.getResourceAsStream("classes.dex")) {
                    if (resource == null) throw new IOException("插件类加载器无法读取原始资源");
                }
            } catch (Throwable loadErr) {
                evictCachedArtifact(application, loadedJar, artifact, resolvedSha);
                artifact = obtain(application, loadedJar);
                resolvedSha = digest(artifact, "SHA-256");
                loader = loader(app, artifact, resolvedSha);
                try (InputStream resource = loader.getResourceAsStream("classes.dex")) {
                    if (resource == null) throw new IOException("插件类加载器无法读取原始资源");
                }
            }
            boolean requestedArtifact = primaryJar.equals(loadedJar);
            accountScope = requestedArtifact ? NetdiskCookieSync.siteScope(config, selected) : "";
            activeJarDeclaration = loadedJar;
            pluginSha256 = resolvedSha;
            pluginArtifact = artifact;
            activeProxyLoader = loader;
            String className = "com.github.catvod.spider." + site.api.substring(4);
            ClassLoader previousTccl = Thread.currentThread().getContextClassLoader();
            Thread.currentThread().setContextClassLoader(loader);
            try {
                Class<?> spiderType = loadSpiderClass(loader, site.api);
                className = spiderType.getName();
                if (requestedArtifact)
                    FtyBaiduSession.restore(application, config, site, spiderType);
                Object candidate = spiderType.getDeclaredConstructor().newInstance();
                if (!(candidate instanceof Spider)) throw new IOException("插件父接口与当前宿主不兼容");
                spider = (Spider) candidate;
                spider.siteKey = site.key == null ? "" : site.key;
                ScopedPluginApplication spiderScopedApp =
                        new ScopedPluginApplication(unwrapApplication(app), loader);
                List<Object> beforeSpiderInit = lifecycleCallbacks(app);
                try {
                    pluginLock.lock();
                    String prevInitSiteKey = MainActivity.ACTIVE_EXTENSION_SITE_KEY.get();
                    String prevInitScope = NetdiskCookieSync.ACTIVE_EXTENSION_ACCOUNT_SCOPE.get();
                    try {
                        if (site != null && site.key != null) {
                            MainActivity.ACTIVE_EXTENSION_SITE_KEY.set(site.key);
                        }
                        NetdiskCookieSync.ACTIVE_EXTENSION_ACCOUNT_SCOPE.set(
                                accountScope != null && !accountScope.isEmpty()
                                        ? accountScope
                                        : NetdiskCookieSync.UNAUTHORIZED_SCOPE);
                        try {
                            spider.initApi(new com.github.catvod.crawler.SpiderApi());
                        } catch (Throwable ignored) {
                        }
                        Object initExt = site.ext;
                        if (declaration != null && !requestedArtifact) {
                            initExt = declaration.ext;
                        } else if (declaration != null
                                && NetdiskCookieSync.isPanFileAdapter(resolvedSha, spiderType)) {
                            MainActivity activity = MainActivity.activeActivity;
                            if (activity != null && !activity.privateMode) {
                                initExt =
                                        NetdiskCookieSync.panBaiduExt(
                                                initExt,
                                                accountScope,
                                                NetdiskCookieSync.authorizedSiteAccounts(
                                                        application, accountScope),
                                                ProxyAddress.port);
                            }
                        }
                        spider.init(spiderScopedApp, initExt == null ? "" : initExt.toString());
                        if (requestedArtifact && !accountScope.isEmpty()) {
                            MainActivity active = MainActivity.activeActivity;
                            if (active != null && !active.privateMode) {
                                Map<String, String> authMap =
                                        NetdiskCookieSync.authorizedSiteAccounts(
                                                application, accountScope);
                                if (!authMap.isEmpty()) {
                                    Class<?> panClass = FtyQuarkSession.findPanClass(spider);
                                    boolean panAlreadyInitializedWithBaidu =
                                            panClass != null
                                                    && spiderType == panClass
                                                    && initExt instanceof JSONObject
                                                    && ((JSONObject) initExt).has("baidu");
                                    if (panClass != null
                                            && !Modifier.isAbstract(panClass.getModifiers())
                                            && !panAlreadyInitializedWithBaidu) {
                                        JSONObject panOnlyExt =
                                                NetdiskCookieSync.panAuthorizedExt(
                                                        accountScope, authMap, ProxyAddress.port);
                                        if (panOnlyExt != null) {
                                            try {
                                                String panPayload = panOnlyExt.toString();
                                                Object panHelper =
                                                        panClass.getDeclaredConstructor()
                                                                .newInstance();
                                                if (panHelper instanceof Spider) {
                                                    ((Spider) panHelper)
                                                            .init(spiderScopedApp, panPayload);
                                                }
                                            } catch (Throwable ignored) {
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        FtyQuarkSession.restore(
                                application, accountScope, site, spider, artifact, resolvedSha);
                    } finally {
                        if (prevInitSiteKey == null)
                            MainActivity.ACTIVE_EXTENSION_SITE_KEY.remove();
                        else MainActivity.ACTIVE_EXTENSION_SITE_KEY.set(prevInitSiteKey);
                        if (prevInitScope == null) {
                            NetdiskCookieSync.ACTIVE_EXTENSION_ACCOUNT_SCOPE.remove();
                        } else {
                            NetdiskCookieSync.ACTIVE_EXTENSION_ACCOUNT_SCOPE.set(prevInitScope);
                        }
                        pluginLock.unlock();
                    }
                    publishSpiderInitLoaders(
                            loader, spider, spiderScopedApp, app, beforeSpiderInit);
                } finally {
                    spiderScopedApp.finishTracking();
                }
            } finally {
                Thread.currentThread().setContextClassLoader(previousTccl);
            }
            syncPluginProxyPort(loader, ProxyAddress.port);
            syncPluginActivity(loader, MainActivity.activeActivity);
            diagnostic("loaded", className, null);
        } catch (Throwable error) {
            Throwable cause = unwrap(error);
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
                DexClassLoader stale = LOADERS.remove(sha);
                VERIFIED_CACHE.remove(sha);
                if (stale != null) {
                    evictLoaderAndDescendants(stale);
                }
            }
            if (artifact != null && artifact.exists()) {
                artifact.setWritable(true);
                artifact.delete();
            }
            if (app != null) {
                File folder = new File(unwrapApplication(app).getFilesDir(), "csp");
                if (sha != null && !sha.isEmpty()) {
                    PluginBootGuard.clearQuarantine(folder, sha);
                }
                if (declaration != null && !declaration.isEmpty()) {
                    String fullKey = hex(declaration.getBytes("UTF-8"));
                    File fullId = new File(folder, "selection-" + fullKey + ".txt");
                    if (fullId.exists()) fullId.delete();
                    String legacyKey =
                            hex(
                                    declaration
                                            .trim()
                                            .split("(?i);md5;", 2)[0]
                                            .trim()
                                            .getBytes("UTF-8"));
                    if (!legacyKey.equals(fullKey)) {
                        File legacyId = new File(folder, "selection-" + legacyKey + ".txt");
                        if (legacyId.exists()) legacyId.delete();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    interface LoaderInitializer {
        void initialize(ClassLoader loader) throws Exception;
    }

    static boolean isDescendantOf(ClassLoader candidate, ClassLoader ancestor) {
        if (candidate == null || ancestor == null) return false;
        for (ClassLoader cur = candidate; cur != null; cur = cur.getParent()) {
            if (cur == ancestor) return true;
        }
        return false;
    }

    static boolean isUnreadyLoader(ClassLoader cl) {
        for (ClassLoader cur = cl; cur != null; cur = cur.getParent()) {
            if (UNREADY_LOADERS.contains(cur)) return true;
        }
        return false;
    }

    private static boolean isUnreadyOtherLoader(ClassLoader candidate, ClassLoader owner) {
        for (ClassLoader cur = candidate; cur != null; cur = cur.getParent()) {
            if (cur == owner) return false;
            if (UNREADY_LOADERS.contains(cur)) return true;
        }
        return false;
    }

    private static boolean belongsToAnotherKnownPlugin(ClassLoader candidate, ClassLoader owner) {
        if (candidate == null || candidate == owner) return false;
        if (isUnreadyOtherLoader(candidate, owner)) return true;
        for (ClassLoader other : LOADERS.values()) {
            if (other != null && other != owner && isDescendantOf(candidate, other)) {
                return true;
            }
        }
        synchronized (ALL_PLUGIN_LOADERS) {
            for (ClassLoader other : ALL_PLUGIN_LOADERS) {
                if (other != null
                        && other != owner
                        && !isDescendantOf(other, owner)
                        && isDescendantOf(candidate, other)) {
                    return true;
                }
            }
        }
        return false;
    }

    static void recordOwnedChildLoaders(ClassLoader owner, Collection<ClassLoader> children) {
        if (owner == null || children == null || children.isEmpty()) return;
        synchronized (OWNED_CHILD_LOADERS) {
            Set<ClassLoader> owned = OWNED_CHILD_LOADERS.get(owner);
            if (owned == null) {
                owned =
                        Collections.synchronizedSet(
                                Collections.newSetFromMap(new WeakHashMap<ClassLoader, Boolean>()));
                OWNED_CHILD_LOADERS.put(owner, owned);
            }
            for (ClassLoader child : children) {
                if (child != null
                        && child != owner
                        && !isUnreadyOtherLoader(child, owner)
                        && !belongsToAnotherKnownPlugin(child, owner)) {
                    owned.add(child);
                }
            }
        }
    }

    private static boolean containsIdentity(List<Object> list, Object target) {
        if (list == null) return false;
        for (Object item : list) {
            if (item == target) return true;
        }
        return false;
    }

    private static void extractCallbackClassLoaders(Object cb, Set<ClassLoader> out) {
        if (cb == null) return;
        ClassLoader cbCl = cb.getClass().getClassLoader();
        if (cbCl instanceof dalvik.system.BaseDexClassLoader
                && cbCl != CspEngine.class.getClassLoader()) {
            out.add(cbCl);
        }
        for (Field f : cb.getClass().getDeclaredFields()) {
            try {
                f.setAccessible(true);
                Object innerCb = f.get(cb);
                if (innerCb != null) {
                    ClassLoader icl = innerCb.getClass().getClassLoader();
                    if (icl instanceof dalvik.system.BaseDexClassLoader
                            && icl != CspEngine.class.getClassLoader()) {
                        out.add(icl);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Collects child {@link ClassLoader}s from lifecycle callbacks registered during {@code
     * ownerLoader}'s initialization, strictly verifying plugin ownership so a concurrent plugin's
     * child loader registered on the global {@link Application} can never be misattributed to
     * {@code ownerLoader}.
     */
    static Set<ClassLoader> collectVerifiedOwnedCallbackLoaders(
            ScopedPluginApplication scopedApp,
            Application app,
            List<Object> before,
            ClassLoader ownerLoader,
            Object spiderInstance) {
        LinkedHashSet<ClassLoader> verified = new LinkedHashSet<>();
        if (ownerLoader == null) return verified;

        List<Object> currentAppCallbacks = app != null ? lifecycleCallbacks(app) : null;

        // 1) Callbacks registered directly through this plugin's own ScopedPluginApplication are
        // attributed to ownerLoader unless they were unregistered or belong to another plugin.
        // Release temporary callback references immediately after snapshotting.
        if (scopedApp != null && scopedApp.ownerLoader == ownerLoader) {
            List<Object> scopedSnapshot;
            try {
                scopedSnapshot = scopedApp.snapshotRegisteredCallbacks();
            } finally {
                scopedApp.finishTracking();
            }
            LinkedHashSet<ClassLoader> scopedCandidates = new LinkedHashSet<>();
            for (Object cb : scopedSnapshot) {
                if (cb == null) continue;
                if (currentAppCallbacks != null && !containsIdentity(currentAppCallbacks, cb)) {
                    continue;
                }
                extractCallbackClassLoaders(cb, scopedCandidates);
            }
            for (ClassLoader cand : scopedCandidates) {
                if (cand != null
                        && cand != ownerLoader
                        && !isUnreadyOtherLoader(cand, ownerLoader)
                        && !belongsToAnotherKnownPlugin(cand, ownerLoader)) {
                    verified.add(cand);
                }
            }
        }

        // 2) For callbacks added to the raw Application (e.g. if a plugin unwrapped base
        // Application), accept ONLY loaders structurally owned by ownerLoader/spiderInstance
        // (parent chain descendant or reachable from ownerLoader's Init / spiderInstance fields).
        if (currentAppCallbacks != null && before != null && !currentAppCallbacks.isEmpty()) {
            Set<ClassLoader> structural = collectPluginLoaders(ownerLoader, spiderInstance);
            LinkedHashSet<ClassLoader> diffCandidates = new LinkedHashSet<>();
            for (Object cb : currentAppCallbacks) {
                if (cb == null || containsIdentity(before, cb)) continue;
                extractCallbackClassLoaders(cb, diffCandidates);
            }
            for (ClassLoader cand : diffCandidates) {
                if (cand == null
                        || cand == ownerLoader
                        || isUnreadyOtherLoader(cand, ownerLoader)
                        || belongsToAnotherKnownPlugin(cand, ownerLoader)) {
                    continue;
                }
                boolean owned = isDescendantOf(cand, ownerLoader);
                if (!owned) {
                    for (ClassLoader s : structural) {
                        if (s != null && (cand == s || isDescendantOf(cand, s))) {
                            owned = true;
                            break;
                        }
                    }
                }
                if (owned) {
                    verified.add(cand);
                }
            }
        }
        return verified;
    }

    /**
     * Publishes verified child loaders discovered during a plugin site's {@code spider.init()}.
     * Unrelated plugins' child loaders (e.g. from another plugin concurrently executing {@code
     * Init.init()}) are rejected by ownership verification and never enter {@link
     * #OWNED_CHILD_LOADERS} or {@link #ALL_PLUGIN_LOADERS}.
     */
    static Set<ClassLoader> publishSpiderInitLoaders(
            ClassLoader rootLoader,
            Object spiderInstance,
            ScopedPluginApplication scopedApp,
            Application app,
            List<Object> beforeSpiderInit) {
        Set<ClassLoader> verifiedCbLoaders =
                collectVerifiedOwnedCallbackLoaders(
                        scopedApp, app, beforeSpiderInit, rootLoader, spiderInstance);
        recordOwnedChildLoaders(rootLoader, verifiedCbLoaders);
        Set<ClassLoader> discovered = collectPluginLoaders(rootLoader, spiderInstance);
        if (rootLoader != null && !isUnreadyLoader(rootLoader)) {
            synchronized (ALL_PLUGIN_LOADERS) {
                for (ClassLoader cl : discovered) {
                    if (cl != null && !isUnreadyLoader(cl)) {
                        ALL_PLUGIN_LOADERS.add(cl);
                    }
                }
            }
        }
        return discovered;
    }

    /**
     * Runs plugin initialization under {@code LOADER_LOCK} and publishes {@code loader} and its
     * verified owned child loaders into the UI-visible ready sets ({@link #LOADERS} / {@link
     * #ALL_PLUGIN_LOADERS}) ONLY after {@code initializer} completes without throwing. Failed or
     * in-flight loaders (and their descendants) remain invisible to {@link #syncAllPluginActivities}.
     */
    static void initAndPublishReadyLoader(
            String sha,
            DexClassLoader dexLoader,
            ClassLoader publishLoader,
            LoaderInitializer initializer)
            throws Exception {
        if (publishLoader != null) {
            UNREADY_LOADERS.add(publishLoader);
        }
        synchronized (LOADER_LOCK) {
            boolean succeeded = false;
            try {
                initializer.initialize(publishLoader);
                if (publishLoader != null) {
                    UNREADY_LOADERS.remove(publishLoader);
                }
                Set<ClassLoader> ready = collectPluginLoaders(publishLoader, null);
                synchronized (ALL_PLUGIN_LOADERS) {
                    if (publishLoader != null) {
                        ALL_PLUGIN_LOADERS.add(publishLoader);
                    }
                    for (ClassLoader cl : ready) {
                        if (cl != null && !isUnreadyLoader(cl)) {
                            ALL_PLUGIN_LOADERS.add(cl);
                        }
                    }
                }
                if (sha != null && dexLoader != null) {
                    LOADERS.put(sha, dexLoader);
                }
                READY_LOADER_GEN.incrementAndGet();
                succeeded = true;
            } finally {
                if (!succeeded && publishLoader != null) {
                    evictLoaderAndDescendants(publishLoader);
                    if (sha != null) {
                        LOADERS.remove(sha);
                    }
                }
            }
        }
    }

    static List<ClassLoader> snapshotReadyPluginLoaders() {
        LinkedHashSet<ClassLoader> snapshot = new LinkedHashSet<>(LOADERS.values());
        synchronized (ALL_PLUGIN_LOADERS) {
            snapshot.addAll(ALL_PLUGIN_LOADERS);
        }
        List<ClassLoader> out = new ArrayList<>(snapshot.size());
        for (ClassLoader cl : snapshot) {
            if (cl != null && !isUnreadyLoader(cl)) {
                out.add(cl);
            }
        }
        return out;
    }

    static DexClassLoader loader(Application app, File artifact, String sha) throws Exception {
        DexClassLoader fastExisting = sha != null ? LOADERS.get(sha) : null;
        if (fastExisting != null) {
            ensurePluginActivitiesSynced(MainActivity.activeActivity);
            return fastExisting;
        }
        synchronized (LOADER_LOCK) {
            app = wrapPluginApplication(app);
            DexClassLoader existing = LOADERS.get(sha);
            if (existing != null) {
                collectPluginLoaders(existing, null);
                syncPluginActivity(existing, MainActivity.activeActivity);
                return existing;
            }
            File optimized = new File(app.getCodeCacheDir(), "csp-opt");
            if (!optimized.exists() && !optimized.mkdirs()) throw new IOException("无法创建插件私有目录");
            final File guardDir = new File(unwrapApplication(app).getFilesDir(), "csp");
            PluginBootGuard.CheckResult guardCheck =
                    PluginBootGuard.beginLoad(
                            guardDir, sha, activeJarDeclaration, System.currentTimeMillis());
            if (guardCheck.isQuarantined()) {
                throw new EngineException(
                        "该扩展 JAR 连续触发底层崩溃（" + guardCheck.strikes + " 次），已自动熔断保护，请切换其他片源或更新订阅。",
                        null);
            }
            try {
                artifact.setReadable(true, true);
                artifact.setReadOnly();
            } catch (Throwable ignored) {
            }
            final DexClassLoader loader;
            final Application wrappedApp = app;
            ScopedPluginApplication initScopedApp = null;
            try {
                String librarySearchPath =
                        extractNativeLibraries(
                                artifact,
                                new File(app.getFilesDir(), "csp-lib/" + sha),
                                android.os.Build.SUPPORTED_ABIS,
                                isCurrentProcess64Bit());
                if ((librarySearchPath != null && !librarySearchPath.isEmpty())
                        || hasEmbeddedNativeLibraries(artifact)) {
                    NATIVE_LIB_SHAS.add(sha);
                }
                loader =
                        new DexClassLoader(
                                artifact.getAbsolutePath(),
                                optimized.getAbsolutePath(),
                                librarySearchPath,
                                app.getClassLoader());
                final ScopedPluginApplication scopedApp =
                        new ScopedPluginApplication(unwrapApplication(app), loader);
                initScopedApp = scopedApp;
                initAndPublishReadyLoader(
                        sha,
                        loader,
                        loader,
                        cl -> {
                            prepareHostStorage(wrappedApp);
                            syncPluginProxyPort(cl, ProxyAddress.port);
                            List<Object> before = lifecycleCallbacks(wrappedApp);
                            ClassLoader prevTccl = Thread.currentThread().getContextClassLoader();
                            Thread.currentThread().setContextClassLoader(cl);
                            try {
                                Class<?> initCls = cl.loadClass("com.github.catvod.spider.Init");
                                Method initMethod = initCls.getMethod("init", Context.class);
                                initMethod.invoke(null, scopedApp);
                            } catch (ClassNotFoundException | NoSuchMethodException ignored) {
                                // Single-site or lightweight plugin JARs may omit
                                // Init.init(Context).
                            } finally {
                                Thread.currentThread().setContextClassLoader(prevTccl);
                            }
                            recordOwnedChildLoaders(
                                    cl,
                                    collectVerifiedOwnedCallbackLoaders(
                                            scopedApp, wrappedApp, before, cl, null));
                            syncPluginProxyPort(cl, ProxyAddress.port);
                            replayForegroundActivity(wrappedApp, before);
                            syncPluginActivity(cl, MainActivity.activeActivity);
                        });
                PluginBootGuard.markInitReturned(guardDir, sha, System.currentTimeMillis());
                final String guardSha = sha;
                new Handler(Looper.getMainLooper())
                        .postDelayed(
                                () ->
                                        PluginBootGuard.confirmStableWindow(
                                                guardDir, guardSha, System.currentTimeMillis()),
                                PluginBootGuard.CRASH_WINDOW_MS);
            } catch (Throwable loadErr) {
                PluginBootGuard.abortCleanJavaFailure(guardDir, sha);
                if (loadErr instanceof Exception) {
                    throw (Exception) loadErr;
                }
                throw new EngineException("扩展加载异常：" + loadErr.getClass().getSimpleName(), loadErr);
            } finally {
                if (initScopedApp != null) {
                    initScopedApp.finishTracking();
                }
            }
            LOADER_ORDER.remove(sha);
            LOADER_ORDER.addLast(sha);
            while (LOADERS.size() > MAX_CACHED_PURE_DEX_LOADERS && !LOADER_ORDER.isEmpty()) {
                String victimSha = null;
                for (String candSha : LOADER_ORDER) {
                    if (candSha == null
                            || candSha.equals(sha)
                            || NATIVE_LIB_SHAS.contains(candSha)) {
                        continue;
                    }
                    DexClassLoader candLoader = LOADERS.get(candSha);
                    if (candLoader != null && candLoader == activeProxyLoader) continue;
                    victimSha = candSha;
                    break;
                }
                if (victimSha == null) break;
                LOADER_ORDER.remove(victimSha);
                LOADERS.remove(victimSha);
            }
            return loader;
        }
    }

    static boolean hasEmbeddedNativeLibraries(File artifact) {
        if (artifact == null || !artifact.isFile()) return false;
        try (ZipFile zip = new ZipFile(artifact)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                String name = entry.getName().replace('\\', '/').toLowerCase(Locale.ROOT);
                if (name.endsWith(".so")
                        && (name.startsWith("lib/")
                                || name.startsWith("jni/")
                                || name.startsWith("assets/"))) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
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
        if (rootLoader != null) {
            synchronized (OWNED_CHILD_LOADERS) {
                Set<ClassLoader> owned = OWNED_CHILD_LOADERS.get(rootLoader);
                if (owned != null) {
                    for (ClassLoader child : owned) {
                        if (child != null && !isUnreadyOtherLoader(child, rootLoader)) {
                            found.add(child);
                        }
                    }
                }
            }
        }
        // Never scan global Application.mActivityLifecycleCallbacks here: unrelated plugins that
        // are still initializing or failed after registering callbacks must not be indirectly
        // pulled into foreground activity/proxy sync.
        if (found.size() > 1 || (found.size() == 1 && !found.contains(rootLoader))) {
            Iterator<ClassLoader> it = found.iterator();
            while (it.hasNext()) {
                ClassLoader candidate = it.next();
                if (candidate != rootLoader && isUnreadyOtherLoader(candidate, rootLoader)) {
                    it.remove();
                }
            }
        }
        return found;
    }

    /**
     * Fast O(1) guard for hot spider calls (search/detail/category): skips full reflective loader
     * traversal when the same foreground Activity, proxy port, and ready-loader generation were
     * already synchronized.
     */
    static void ensurePluginActivitiesSynced(android.app.Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        int actHash = System.identityHashCode(activity);
        int port = ProxyAddress.port;
        int gen = READY_LOADER_GEN.get();
        if (actHash == lastSyncedActivityHash
                && port == lastSyncedProxyPort
                && gen == lastSyncedLoaderGen) {
            return;
        }
        syncAllPluginActivities(activity);
    }

    /**
     * Synchronizes the foreground Activity across all already-ready plugin ClassLoaders and their
     * confirmed owned child loaders without contending on {@code LOADER_LOCK} or scanning global
     * Application lifecycle callbacks.
     */
    static void syncAllPluginActivities(android.app.Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        int gen = READY_LOADER_GEN.get();
        int port = ProxyAddress.port;
        LinkedHashSet<ClassLoader> visited = new LinkedHashSet<>();
        for (ClassLoader loader : snapshotReadyPluginLoaders()) {
            for (ClassLoader cl : collectPluginLoaders(loader, null)) {
                if (cl == null || isUnreadyLoader(cl) || !visited.add(cl)) continue;
                syncSingleLoaderProxyPort(cl, port);
                syncSingleLoaderActivity(cl, activity);
            }
        }
        lastSyncedActivityHash = System.identityHashCode(activity);
        lastSyncedProxyPort = port;
        lastSyncedLoaderGen = gen;
    }

    static void syncPluginActivity(ClassLoader loader, android.app.Activity activity) {
        if (loader == null || activity == null || activity.isFinishing() || activity.isDestroyed())
            return;
        for (ClassLoader cl : collectPluginLoaders(loader, null)) {
            syncSingleLoaderActivity(cl, activity);
        }
    }

    private static void syncSingleLoaderActivity(ClassLoader cl, android.app.Activity activity) {
        if (cl == null || activity == null) return;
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
                    if (Modifier.isStatic(m.getModifiers())) {
                        m.invoke(null, activity);
                    } else if (instance != null) {
                        m.invoke(instance, activity);
                    }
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

    static void syncPluginProxyPort(ClassLoader loader, int port) {
        if (loader == null || port <= 0) return;
        for (ClassLoader cl : collectPluginLoaders(loader, null)) {
            syncSingleLoaderProxyPort(cl, port);
        }
    }

    private static void syncSingleLoaderProxyPort(ClassLoader cl, int port) {
        if (cl == null || port <= 0) return;
        com.github.catvod.Proxy.set(port);
        for (String proxyClassName :
                new String[] {
                    "com.github.catvod.Proxy",
                    "com.github.catvod.spider.Proxy",
                    "com.github.catvod.spider.ProxyOrigin"
                }) {
            try {
                Class<?> proxyClass = Class.forName(proxyClassName, false, cl);
                try {
                    proxyClass.getMethod("set", int.class).invoke(null, port);
                    continue;
                } catch (Throwable ignored) {
                }
                boolean updated = false;
                Field singleStaticInt = null;
                int staticIntCount = 0;
                for (Field f : proxyClass.getDeclaredFields()) {
                    int mods = f.getModifiers();
                    if (!Modifier.isStatic(mods) || Modifier.isFinal(mods) || f.isSynthetic()) {
                        continue;
                    }
                    if (f.getType() == int.class || f.getType() == Integer.class) {
                        if (f.getName().toLowerCase(Locale.ROOT).contains("port")) {
                            f.setAccessible(true);
                            f.setInt(null, port);
                            updated = true;
                        } else if (f.getType() == int.class) {
                            singleStaticInt = f;
                            staticIntCount++;
                        }
                    }
                }
                if (!updated
                        && staticIntCount == 1
                        && singleStaticInt != null
                        && !"com.github.catvod.Proxy".equals(proxyClassName)) {
                    singleStaticInt.setAccessible(true);
                    singleStaticInt.setInt(null, port);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean isDescendantOrSameLoader(ClassLoader cand, ClassLoader ancestor) {
        if (cand == null || ancestor == null) return false;
        int depth = 0;
        for (ClassLoader cur = cand; cur != null && depth < 16; cur = cur.getParent(), depth++) {
            if (cur == ancestor) return true;
        }
        return false;
    }

    private static void evictLoaderAndDescendants(ClassLoader root) {
        if (root == null) return;
        List<ClassLoader> ownedSnap = null;
        synchronized (OWNED_CHILD_LOADERS) {
            Set<ClassLoader> owned = OWNED_CHILD_LOADERS.remove(root);
            if (owned != null) {
                synchronized (owned) {
                    ownedSnap = new ArrayList<>(owned);
                }
            }
        }
        synchronized (ALL_PLUGIN_LOADERS) {
            ALL_PLUGIN_LOADERS.remove(root);
            if (ownedSnap != null) {
                ALL_PLUGIN_LOADERS.removeAll(ownedSnap);
            }
            Iterator<ClassLoader> allIt = ALL_PLUGIN_LOADERS.iterator();
            while (allIt.hasNext()) {
                if (isDescendantOrSameLoader(allIt.next(), root)) {
                    allIt.remove();
                }
            }
        }
        synchronized (INITIALIZED_PROXY_LOADERS) {
            INITIALIZED_PROXY_LOADERS.remove(root);
            if (ownedSnap != null) {
                INITIALIZED_PROXY_LOADERS.removeAll(ownedSnap);
            }
            Iterator<ClassLoader> proxyIt = INITIALIZED_PROXY_LOADERS.iterator();
            while (proxyIt.hasNext()) {
                if (isDescendantOrSameLoader(proxyIt.next(), root)) {
                    proxyIt.remove();
                }
            }
        }
        if (activeProxyLoader == root) {
            activeProxyLoader = null;
        }
    }

    /**
     * Extensions written for TVBox-style hosts expect the usual private folders and a "tv"
     * database directory to exist. Missing ones made the extension's own setup stop half way.
     */
    static int evictPureDexLoadersForCookieSync() {
        return evictPureDexLoadersForCookieSync(false);
    }

    static void disarmPluginBootGuardOnCleanStop(Context context) {
        if (context == null) return;
        try {
            File filesDir = context.getFilesDir();
            if (filesDir != null) {
                PluginBootGuard.disarmPendingOnCleanStop(new File(filesDir, "csp"));
            }
        } catch (Throwable ignored) {
        }
    }

    static int evictPureDexLoadersForCookieSync(boolean preserveActiveProxy) {
        if (!preserveActiveProxy) {
            FtyQuarkSession.clearRestoredAccounts();
            PersonalNetdiskBrowser.releaseActiveLease();
        }
        int evicted = 0;
        synchronized (LOADER_LOCK) {
            ClassLoader keptProxy = preserveActiveProxy ? activeProxyLoader : null;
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
                if (keptProxy != null && cl != null && isDescendantOrSameLoader(keptProxy, cl)) {
                    continue;
                }
                it.remove();
                if (cl != null) {
                    evictLoaderAndDescendants(cl);
                }
                evicted++;
            }
        }
        return evicted;
    }

    static void prepareHostStorage(Application app) {
        try {
            NetdiskCookieSync.repairPoisonedSpiderPrefs(unwrapApplication(app));
            File files = app.getFilesDir(), cache = app.getCacheDir();
            if (files != null && !files.exists()) files.mkdirs();
            if (cache != null && !cache.exists()) cache.mkdirs();
            if (files != null) {
                for (String sub : new String[] {"TV", "TVBox", "TVData/cookie"}) {
                    File d = new File(files, sub);
                    if (!d.exists()) d.mkdirs();
                }
            }
            File extFiles = app.getExternalFilesDir(null);
            if (extFiles != null) {
                for (String sub : new String[] {"TV", "TVBox", "TVData/cookie"}) {
                    File d = new File(extFiles, sub);
                    if (!d.exists()) d.mkdirs();
                }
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
                    for (String sub : new String[] {"TV", "TVBox"}) {
                        File sharedDir = new File(extRoot, sub);
                        if (!sharedDir.exists()) sharedDir.mkdirs();
                    }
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

    static boolean isValidSpiderClassName(String name) {
        if (name == null || name.isEmpty()) return false;
        if (name.startsWith(".") || name.endsWith(".")) return false;
        boolean segmentStart = true;
        for (int i = 0; i < name.length(); ) {
            int cp = name.codePointAt(i);
            int cc = Character.charCount(cp);
            if (cp == '.') {
                if (segmentStart) return false;
                segmentStart = true;
            } else if (segmentStart) {
                if (!Character.isJavaIdentifierPart(cp)) return false;
                segmentStart = false;
            } else {
                if (!Character.isJavaIdentifierPart(cp)) return false;
            }
            i += cc;
        }
        return !segmentStart;
    }

    public static boolean eligible(Cms.Site s) {
        return s != null
                && s.type == 3
                && s.api != null
                && s.api.startsWith("csp_")
                && isValidSpiderClassName(s.api.substring(4));
    }

    static void resetActiveProxy() {
        activeProxyLoader = null;
        activeJarDeclaration = "";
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
                    Object raw;
                    try {
                        Method m = proxyCls.getMethod("proxy", Map.class);
                        raw = m.invoke(null, params);
                    } catch (NoSuchMethodException mapMissing) {
                        Method hm = proxyCls.getMethod("proxy", HashMap.class);
                        raw =
                                hm.invoke(
                                        null,
                                        params instanceof HashMap ? params : new HashMap<>(params));
                    }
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
                                try {
                                    is.close();
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                        if (nonEmptyStream && isUsableProxyResult(arr)) {
                            closeProxyPayloadQuietly(fallbackResult);
                            return arr;
                        }
                        if (fallbackResult == null) {
                            fallbackResult = arr;
                        } else {
                            closeProxyPayloadQuietly(arr);
                        }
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

    private static void closeProxyPayloadQuietly(Object[] arr) {
        if (arr != null && arr.length > 2 && arr[2] instanceof Closeable) {
            try {
                ((Closeable) arr[2]).close();
            } catch (Throwable ignored) {
            }
        }
    }

    public static Object[] proxy(Application app, Cms.Config config, Map<String, String> params)
            throws Exception {
        LinkedHashSet<DexClassLoader> candidates = new LinkedHashSet<>();
        if (activeProxyLoader != null) {
            candidates.add(activeProxyLoader);
        } else if (activeJarDeclaration != null && !activeJarDeclaration.trim().isEmpty()) {
            try {
                File artifact = obtain(app, activeJarDeclaration);
                DexClassLoader loaded = loader(app, artifact, digest(artifact, "SHA-256"));
                activeProxyLoader = loaded;
                candidates.add(loaded);
            } catch (Exception ignored) {
            }
        }
        if (config != null && config.spider != null && !config.spider.trim().isEmpty()) {
            try {
                File mainArtifact = obtain(app, config.spider);
                DexClassLoader mainLoader =
                        loader(app, mainArtifact, digest(mainArtifact, "SHA-256"));
                candidates.add(mainLoader);
                if (activeProxyLoader == null) activeProxyLoader = mainLoader;
            } catch (Exception e) {
                if (candidates.isEmpty()) throw e;
            }
        }
        for (DexClassLoader loaded : LOADERS.values()) {
            if (loaded != null) candidates.add(loaded);
        }
        // playerContent may call its own HTTP proxy synchronously. Holding its
        // catalogue lock here would deadlock that reentrant network request.
        Throwable lastError = null;
        Object[] fallbackResult = null;
        for (DexClassLoader candidate : candidates) {
            syncPluginProxyPort(candidate, ProxyAddress.port);
            initPluginProxy(candidate);
            syncPluginActivity(candidate, MainActivity.activeActivity);
            try {
                Object[] res = invokeProxyOnLoader(candidate, params);
                if (isUsableProxyResult(res)) {
                    closeProxyPayloadQuietly(fallbackResult);
                    return res;
                }
                if (fallbackResult == null && res != null) {
                    fallbackResult = res;
                } else {
                    closeProxyPayloadQuietly(res);
                }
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
        pluginLock.lockInterruptibly();
        String prevSiteKey = MainActivity.ACTIVE_EXTENSION_SITE_KEY.get();
        String prevScope = NetdiskCookieSync.ACTIVE_EXTENSION_ACCOUNT_SCOPE.get();
        try {
            if (site != null && site.key != null) {
                MainActivity.ACTIVE_EXTENSION_SITE_KEY.set(site.key);
            }
            NetdiskCookieSync.ACTIVE_EXTENSION_ACCOUNT_SCOPE.set(
                    accountScope != null && !accountScope.isEmpty()
                            ? accountScope
                            : NetdiskCookieSync.UNAUTHORIZED_SCOPE);
            if (closed) throw new IOException("扩展来源已关闭");
            try {
                ensurePluginActivitiesSynced(MainActivity.activeActivity);
                String result = c.run();
                if (result == null || result.trim().isEmpty()) throw new IOException("插件返回空结果");
                if (cmsObject) new JSONObject(result);
                diagnostic(operation + "_ok", site.api, null);
                return result;
            } catch (Throwable t) {
                Throwable error = unwrap(t);
                diagnostic(operation + "_failed", site.api, error);
                String detail = safePluginErrorDetail(error);
                throw new EngineException(
                        "扩展来源请求失败："
                                + error.getClass().getSimpleName()
                                + (detail.isEmpty() ? "" : "（" + detail + "）")
                                + "。请检查来源或稍后重试。",
                        error);
            }
        } finally {
            if (prevSiteKey == null) MainActivity.ACTIVE_EXTENSION_SITE_KEY.remove();
            else MainActivity.ACTIVE_EXTENSION_SITE_KEY.set(prevSiteKey);
            if (prevScope == null) NetdiskCookieSync.ACTIVE_EXTENSION_ACCOUNT_SCOPE.remove();
            else NetdiskCookieSync.ACTIVE_EXTENSION_ACCOUNT_SCOPE.set(prevScope);
            unlockPluginAndDrainDeferredDestroy();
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

    private static boolean isEmptyHomePayload(String raw) {
        if (raw == null) return true;
        String t = raw.trim();
        if (t.isEmpty() || !t.startsWith("{")) return true;
        try {
            JSONObject obj = new JSONObject(t);
            JSONArray classes = obj.optJSONArray("class");
            JSONArray list = obj.optJSONArray("list");
            boolean noClasses = classes == null || classes.length() == 0;
            boolean noList = list == null || list.length() == 0;
            return noClasses && noList;
        } catch (Throwable ignored) {
            return true;
        }
    }

    public String home() throws Exception {
        String res =
                call(
                        "home",
                        () -> {
                            String raw = null;
                            Throwable firstErr = null;
                            try {
                                raw = spider.homeContent(true);
                            } catch (Throwable err) {
                                firstErr = err;
                            }
                            if (isEmptyHomePayload(raw)) {
                                try {
                                    String fallback = spider.homeContent(false);
                                    if (!isEmptyHomePayload(fallback)) {
                                        raw = fallback;
                                        firstErr = null;
                                    } else if (raw == null && fallback != null) {
                                        raw = fallback;
                                        firstErr = null;
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                            if (raw == null && firstErr != null) {
                                if (firstErr instanceof Exception) throw (Exception) firstErr;
                                throw new RuntimeException(firstErr);
                            }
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

    static List<String> mutableSingleId(String id) {
        ArrayList<String> list = new ArrayList<>(1);
        list.add(id);
        return list;
    }

    static List<String> mutableFlags(List<String> flags) {
        return flags != null ? new ArrayList<>(flags) : new ArrayList<String>();
    }

    public String detail(String id) throws Exception {
        return call(
                "detail",
                () -> {
                    try {
                        if (!accountScope.isEmpty()
                                && (NetdiskCookieSync.isCloudDriveCapableSite(
                                                site != null ? site.name : "",
                                                site != null ? site.api : "")
                                        || Cms.Site.looksLikeNetdiskShareId(id)
                                        || PanSearchSupport.isShareOrPushTarget(id))) {
                            prepareSharedPanDrive(null);
                            String refreshedQuark = prepareQuarkCookie();
                            FtyQuarkSession.restore(
                                    unwrapApplication(app),
                                    accountScope,
                                    site,
                                    spider,
                                    pluginArtifact,
                                    pluginSha256,
                                    refreshedQuark);
                        }
                        return spider.detailContent(mutableSingleId(id));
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
        return search(keyword, page, site != null && site.quickSearch);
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

    @Override
    public String search(String keyword, int page, boolean quick) throws Exception {
        return call(
                "search",
                () -> {
                    Throwable lastError = null;
                    String raw = null;
                    boolean fastSearch = RequestScope.isSearchFastFail();
                    if (page <= 1) {
                        boolean hasTwoArg = overridesSearchTwoArg(spider);
                        boolean hasThreeArg = overridesSearchThreeArg(spider);
                        if (!hasTwoArg && hasThreeArg) {
                            long c1Start = System.nanoTime();
                            try {
                                raw = spider.searchContent(keyword, quick, "1");
                            } catch (Throwable t) {
                                lastError = unwrap(t);
                            }
                            long c1Ms =
                                    java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(
                                            System.nanoTime() - c1Start);
                            if (isBlankOrEmptyPayload(raw)
                                    && !isSearchAbortError(lastError)
                                    && (!fastSearch
                                            || (c1Ms < 6000L
                                                    && RequestScope.remainingBudgetMs()
                                                            >= 1500L))) {
                                try {
                                    String alt = spider.searchContent(keyword, !quick, "1");
                                    if (!isBlankOrEmptyPayload(alt)) {
                                        raw = alt;
                                        lastError = null;
                                    }
                                } catch (Throwable t) {
                                    if (lastError == null) lastError = unwrap(t);
                                }
                            }
                        } else {
                            // Pass site.quickSearch directly on call 1, then fall back across
                            // !quick and 3-arg paged signatures so pan-search spiders that ignore
                            // quick=true or only implement 3-arg searchContent still succeed.
                            long call1Start = System.nanoTime();
                            try {
                                raw = spider.searchContent(keyword, quick);
                            } catch (Throwable t) {
                                lastError = unwrap(t);
                            }
                            long call1Ms =
                                    java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(
                                            System.nanoTime() - call1Start);
                            long call2Ms = 0L;
                            if (isBlankOrEmptyPayload(raw)
                                    && !isSearchAbortError(lastError)
                                    && (!fastSearch
                                            || (call1Ms < 6000L
                                                    && RequestScope.remainingBudgetMs()
                                                            >= 1500L))) {
                                long call2Start = System.nanoTime();
                                try {
                                    String alt = spider.searchContent(keyword, !quick);
                                    if (!isBlankOrEmptyPayload(alt)) {
                                        raw = alt;
                                        lastError = null;
                                    }
                                } catch (Throwable t) {
                                    if (lastError == null) lastError = unwrap(t);
                                }
                                call2Ms =
                                        java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(
                                                System.nanoTime() - call2Start);
                            }
                            if (isBlankOrEmptyPayload(raw)
                                    && !isSearchAbortError(lastError)
                                    && hasThreeArg
                                    && (!fastSearch
                                            || (call1Ms < 4000L
                                                    && call2Ms < 4000L
                                                    && RequestScope.remainingBudgetMs()
                                                            >= 1500L))) {
                                try {
                                    String paged = spider.searchContent(keyword, quick, "1");
                                    if (!isBlankOrEmptyPayload(paged)) {
                                        raw = paged;
                                        lastError = null;
                                    } else if (!fastSearch
                                            || RequestScope.remainingBudgetMs() >= 1500L) {
                                        String pagedAlt =
                                                spider.searchContent(keyword, !quick, "1");
                                        if (!isBlankOrEmptyPayload(pagedAlt)) {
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
                        if (isBlankOrEmptyPayload(raw) && !isSearchAbortError(lastError)) {
                            try {
                                String alt = spider.searchContent(keyword, !quick, "" + page);
                                if (!isBlankOrEmptyPayload(alt)) {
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
                    return "{\"list\":[]}";
                });
    }

    static boolean isBlankOrEmptyPayload(String raw) {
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
        if (err instanceof java.io.InterruptedIOException || err instanceof InterruptedException) {
            return true;
        }
        Throwable cause = err.getCause();
        return cause instanceof java.io.InterruptedIOException
                || cause instanceof InterruptedException;
    }

    private void prepareUcDrive() {
        MainActivity activity = MainActivity.activeActivity;
        if (activity == null || activity.privateMode || site == null || site.api == null) return;
        Application context = unwrapApplication(app);
        String granted = NetdiskCookieSync.authorizedSiteAccounts(context, accountScope).get("uc");
        if (granted == null) return;
        String digest = NetdiskStore.sha256Hex(granted);
        long now = android.os.SystemClock.elapsedRealtime();
        if (digest.equals(warmedUcGrant) && now - warmedUcAt < 300_000L) return;
        try {
            Class<?> pan = FtyQuarkSession.findPanClass(spider);
            if (pan == null) return;
            Class<?> drive =
                    Class.forName("com.github.catvod.spider.Cloud_uc", false, pan.getClassLoader());
            if (drive.getClassLoader() != pan.getClassLoader()
                    || !Spider.class.isAssignableFrom(drive)) return;
            // Obtain the same short-lived session cookies as the personal file browser.
            String cookie = new PersonalNetdiskLibrary(context).refreshedUcCookie(granted);
            if (cookie.isEmpty()
                    || activity.privateMode
                    || !granted.equals(
                            NetdiskCookieSync.authorizedSiteAccounts(context, accountScope)
                                    .get("uc"))) return;
            Spider adapter = (Spider) drive.getConstructor().newInstance();
            adapter.init(context, new JSONObject().put("Cloud-drive", cookie).toString());
            warmedUcGrant = digest;
            warmedUcAt = now;
            AppLog.i("CloudPlayback", "UC source received refreshed session");
        } catch (Exception | LinkageError unavailable) {
            AppLog.i("CloudPlayback", "UC source session refresh unavailable");
        }
    }

    private String prepareQuarkCookie() {
        MainActivity activity = MainActivity.activeActivity;
        if (activity == null || activity.privateMode || site == null || site.api == null) return "";
        Application context = unwrapApplication(app);
        String granted =
                NetdiskCookieSync.authorizedSiteAccounts(context, accountScope).get("quark");
        if (granted == null || granted.isEmpty()) return "";
        String digest = NetdiskStore.sha256Hex(granted);
        long now = android.os.SystemClock.elapsedRealtime();
        if (digest.equals(warmedQuarkGrant)) {
            if (now - warmedQuarkAt < 300_000L && !warmedQuarkCookie.isEmpty()) {
                return warmedQuarkCookie;
            }
            if (failedQuarkRefreshAt > 0L && now - failedQuarkRefreshAt < 20_000L) {
                return "";
            }
        }
        try {
            String refreshed = new PersonalNetdiskLibrary(context).refreshedQuarkCookie(granted);
            if (refreshed.isEmpty()
                    || activity.privateMode
                    || !granted.equals(
                            NetdiskCookieSync.authorizedSiteAccounts(context, accountScope)
                                    .get("quark"))) {
                warmedQuarkGrant = digest;
                failedQuarkRefreshAt = now;
                return "";
            }
            warmedQuarkGrant = digest;
            warmedQuarkAt = now;
            failedQuarkRefreshAt = 0L;
            warmedQuarkCookie = refreshed;
            AppLog.i("CloudPlayback", "Quark source received refreshed session");
            return refreshed;
        } catch (Exception | LinkageError unavailable) {
            warmedQuarkGrant = digest;
            failedQuarkRefreshAt = now;
            AppLog.i("CloudPlayback", "Quark source session refresh unavailable");
            return "";
        }
    }

    private static final int MAX_RETAINED_SHARE_LEASES = 6;
    private CloudMediaProxy.Lease ucShareLease;
    private final Deque<CloudMediaProxy.Lease> baiduShareLeases = new ArrayDeque<>();
    private final Deque<CloudMediaProxy.Lease> ucShareLeases = new ArrayDeque<>();

    private void retainShareLease(
            CloudMediaProxy proxy, Deque<CloudMediaProxy.Lease> ring, CloudMediaProxy.Lease next) {
        if (next == null) return;
        CloudMediaProxy.Lease evicted = null;
        boolean alreadyClosed;
        synchronized (leaseLock) {
            alreadyClosed = closed;
            if (!alreadyClosed) {
                ring.addLast(next);
                if (ring.size() > MAX_RETAINED_SHARE_LEASES) {
                    evicted = ring.removeFirst();
                }
            }
        }
        if (alreadyClosed) {
            if (proxy != null) proxy.releaseLease(next);
            return;
        }
        if (evicted != null && evicted != next && proxy != null) {
            proxy.releaseLease(evicted);
        }
    }

    interface LocalProxyProbe {
        boolean delivers(String url, Map<String, String> headers);
    }

    static boolean isFtyLocalProxyUrl(String address) {
        if (address == null || address.trim().isEmpty()) return false;
        try {
            String normalized = ProxyAddress.normalizeMediaHttpUrl(address.trim());
            URI uri = URI.create(normalized);
            return "http".equalsIgnoreCase(uri.getScheme())
                    && "127.0.0.1".equals(uri.getHost())
                    && uri.getUserInfo() == null
                    && uri.getPort() >= 6677
                    && uri.getPort() < 7000;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static boolean isProbeableLocalQuarkProxyUrl(String address) {
        if (isFtyLocalProxyUrl(address)) return true;
        if (address == null || address.trim().isEmpty()) return false;
        try {
            String normalized = ProxyAddress.normalizeMediaHttpUrl(address.trim());
            URI uri = URI.create(normalized);
            if (!"http".equalsIgnoreCase(uri.getScheme())
                    || !"127.0.0.1".equals(uri.getHost())
                    || uri.getUserInfo() != null
                    || uri.getPort() <= 0) {
                return false;
            }
            String path = uri.getPath() == null ? "" : uri.getPath().toLowerCase(Locale.ROOT);
            if (path.startsWith("/cloud/")
                    || path.startsWith("/bluray/")
                    || path.startsWith("/kcache/")
                    || path.startsWith("/hls/")) {
                return false;
            }
            return "/proxy".equals(path) || path.startsWith("/proxy/");
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static boolean isDirectQuarkDownloadUrl(String address) {
        if (address == null || address.trim().isEmpty()) return false;
        try {
            URI uri = URI.create(address.trim());
            String scheme = uri.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                return false;
            }
            if (uri.getUserInfo() != null) return false;
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            if (!host.endsWith(".quark.cn") || host.length() <= ".quark.cn".length()) {
                return false;
            }
            return !"pan.quark.cn".equals(host) && !"drive-pc.quark.cn".equals(host);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static int probeUrlHttpStatus(String url, Map<String, String> headers) {
        return probeUrlHttpStatus(url, headers, null);
    }

    /**
     * Probes upstream HTTP status via {@code Range: bytes=0-15}. When {@code isoSuspectedOut} is
     * provided ({@code length >= 2}): {@code [0]} is set true if response headers explicitly
     * declare an {@code .iso} file; {@code [1]} is set true if the first 16 payload bytes are all
     * zero (classic ISO-9660/UDF system-area lead-in warranting a 1-shot sector-16 probe).
     */
    static int probeUrlHttpStatus(
            String url, Map<String, String> headers, boolean[] isoSuspectedOut) {
        if (url == null || url.trim().isEmpty()) return -1;
        String current = ProxyAddress.normalizeMediaHttpUrl(url.trim());
        URI originUri;
        try {
            originUri = new URL(current).toURI();
        } catch (Exception invalid) {
            return -1;
        }
        String originScheme =
                originUri.getScheme() == null ? "" : originUri.getScheme().toLowerCase(Locale.ROOT);
        if ((!"http".equals(originScheme) && !"https".equals(originScheme))
                || originUri.getHost() == null
                || originUri.getHost().isEmpty()
                || originUri.getUserInfo() != null) {
            return -1;
        }
        boolean allowPrivateOrigin =
                BlurayIsoProxy.HttpRangeIsoReader.isPrivateOrLoopbackHost(originUri.getHost());
        boolean crossedOrigin = false;
        boolean leftVendorCloud = false;
        for (int hop = 0; hop < 4; hop++) {
            HttpURLConnection connection = null;
            try {
                URL target = new URL(current);
                URI hopUri = target.toURI();
                if (!CloudMediaProxy.isSameOrigin(originUri, hopUri)) {
                    crossedOrigin = true;
                }
                if (!CloudMediaProxy.isSameVendorCloudRedirect(originUri, hopUri)) {
                    leftVendorCloud = true;
                }
                boolean allowSensitive =
                        !crossedOrigin && CloudMediaProxy.isSameOrigin(originUri, hopUri);
                boolean allowVendorCookie =
                        !allowSensitive
                                && !leftVendorCloud
                                && CloudMediaProxy.isSameVendorCloudRedirect(originUri, hopUri);
                connection = ProxyAddress.openHttpConnection(target);
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(1600);
                connection.setReadTimeout(3000);
                if (headers != null) {
                    for (Map.Entry<String, String> entry : headers.entrySet()) {
                        String k = entry.getKey();
                        String v = entry.getValue();
                        if (k == null || v == null || k.isEmpty() || v.isEmpty()) continue;
                        if ("range".equalsIgnoreCase(k)
                                || "host".equalsIgnoreCase(k)
                                || "connection".equalsIgnoreCase(k)
                                || "content-length".equalsIgnoreCase(k)) {
                            continue;
                        }
                        if (!allowSensitive && CloudMediaProxy.isSensitiveHeader(k)) {
                            if (allowVendorCookie && "cookie".equalsIgnoreCase(k)) {
                                String scoped =
                                        CloudMediaProxy.filterVendorRedirectCookie(hopUri, v);
                                if (!scoped.isEmpty()) {
                                    connection.setRequestProperty(k, scoped);
                                }
                            }
                            continue;
                        }
                        connection.setRequestProperty(k, v);
                    }
                }
                connection.setRequestProperty("Range", "bytes=0-15");
                int status = connection.getResponseCode();
                if (status == 301
                        || status == 302
                        || status == 303
                        || status == 307
                        || status == 308) {
                    String loc = connection.getHeaderField("Location");
                    if (loc == null || loc.trim().isEmpty()) return status;
                    String nextStr =
                            ProxyAddress.normalizeMediaHttpUrl(
                                    new URL(target, loc.trim()).toString());
                    URI nextUri = URI.create(nextStr);
                    String nextScheme =
                            nextUri.getScheme() == null
                                    ? ""
                                    : nextUri.getScheme().toLowerCase(Locale.ROOT);
                    if ((!"http".equals(nextScheme) && !"https".equals(nextScheme))
                            || nextUri.getHost() == null
                            || nextUri.getHost().isEmpty()
                            || nextUri.getUserInfo() != null) {
                        return -1;
                    }
                    if (BlurayIsoProxy.HttpRangeIsoReader.isPrivateOrLoopbackHost(nextUri.getHost())
                            && !(allowPrivateOrigin
                                    && BlurayIsoProxy.HttpRangeIsoReader.isPrivateOrLoopbackHost(
                                            hopUri.getHost()))) {
                        return -1;
                    }
                    current = nextStr;
                    continue;
                }
                if ((status == 200 || status == 206)
                        && isoSuspectedOut != null
                        && isoSuspectedOut.length >= 2) {
                    if (BlurayIsoProxy.isIsoContentDisposition(
                            connection.getHeaderField("Content-Disposition"))) {
                        isoSuspectedOut[0] = true;
                    } else {
                        try (InputStream in = connection.getInputStream()) {
                            byte[] head = new byte[16];
                            int got = 0;
                            while (got < head.length) {
                                int n = in.read(head, got, head.length - got);
                                if (n < 0) break;
                                got += n;
                            }
                            if (got == 16) {
                                boolean allZero = true;
                                for (int i = 0; i < 16; i++) {
                                    if (head[i] != 0) {
                                        allZero = false;
                                        break;
                                    }
                                }
                                if (allZero) isoSuspectedOut[1] = true;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
                return status;
            } catch (Exception unavailable) {
                return -1;
            } finally {
                if (connection != null) connection.disconnect();
            }
        }
        return -1;
    }

    static boolean deliversLocalProxyBytes(String url, Map<String, String> headers) {
        return deliversLocalProxyBytes(url, headers, null);
    }

    static boolean deliversLocalProxyBytes(
            String url, Map<String, String> headers, boolean[] isoSuspectedOut) {
        HttpURLConnection connection = null;
        try {
            String rewritten = ProxyAddress.normalizeMediaHttpUrl(LocalProxy.rewrite(url));
            URL targetUrl = new URL(rewritten);
            connection = ProxyAddress.openHttpConnection(targetUrl);
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(1600);
            connection.setReadTimeout(3000);
            Map<String, String> safeHeaders =
                    ProxyAddress.sanitizeLoopbackHeaders(targetUrl.getHost(), headers);
            for (Map.Entry<String, String> entry : safeHeaders.entrySet()) {
                String k = entry.getKey();
                String v = entry.getValue();
                if (k == null || v == null || k.isEmpty() || v.isEmpty()) continue;
                if ("range".equalsIgnoreCase(k)
                        || "host".equalsIgnoreCase(k)
                        || "connection".equalsIgnoreCase(k)
                        || "content-length".equalsIgnoreCase(k)) {
                    continue;
                }
                connection.setRequestProperty(k, v);
            }
            connection.setRequestProperty("Range", "bytes=0-15");
            int status = connection.getResponseCode();
            if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                String loc = connection.getHeaderField("Location");
                if (loc == null || loc.trim().isEmpty()) return false;
                String resolvedLoc = loc.trim();
                try {
                    resolvedLoc = new URL(targetUrl, resolvedLoc).toString();
                } catch (Throwable ignored) {
                }
                String normalizedLoc = ProxyAddress.normalizeMediaHttpUrl(resolvedLoc);
                if (isoSuspectedOut != null
                        && isoSuspectedOut.length >= 1
                        && BlurayIsoProxy.isIsoTarget(normalizedLoc)) {
                    isoSuspectedOut[0] = true;
                }
                if (isDirectQuarkDownloadUrl(normalizedLoc)) {
                    Map<String, String> redirectHeaders = new LinkedHashMap<>();
                    URI locUri = null;
                    try {
                        locUri = URI.create(normalizedLoc);
                    } catch (IllegalArgumentException ignored) {
                    }
                    if (headers != null) {
                        for (Map.Entry<String, String> entry : headers.entrySet()) {
                            String k = entry.getKey();
                            String v = entry.getValue();
                            if (k == null || v == null || k.isEmpty() || v.isEmpty()) continue;
                            if (CloudMediaProxy.isSensitiveHeader(k)) {
                                if ("cookie".equalsIgnoreCase(k) && locUri != null) {
                                    String scoped =
                                            CloudMediaProxy.filterVendorRedirectCookie(locUri, v);
                                    if (!scoped.isEmpty()) {
                                        redirectHeaders.put(k, scoped);
                                    }
                                }
                                continue;
                            }
                            redirectHeaders.put(k, v);
                        }
                    }
                    int upstream =
                            probeUrlHttpStatus(normalizedLoc, redirectHeaders, isoSuspectedOut);
                    return upstream != 401 && upstream != 403 && upstream != 404 && upstream != 412;
                }
                return true;
            }
            if (status != 200 && status != 206) return false;
            if (isoSuspectedOut != null
                    && isoSuspectedOut.length >= 1
                    && BlurayIsoProxy.isIsoContentDisposition(
                            connection.getHeaderField("Content-Disposition"))) {
                isoSuspectedOut[0] = true;
            }
            try (InputStream input = connection.getInputStream()) {
                byte[] head = new byte[16];
                int got = 0;
                while (got < head.length) {
                    int n = input.read(head, got, head.length - got);
                    if (n < 0) break;
                    got += n;
                }
                if (got <= 0) return false;
                if (got == 16 && isoSuspectedOut != null && isoSuspectedOut.length >= 2) {
                    boolean allZero = true;
                    for (int i = 0; i < 16; i++) {
                        if (head[i] != 0) {
                            allZero = false;
                            break;
                        }
                    }
                    if (allZero) isoSuspectedOut[1] = true;
                }
                return true;
            }
        } catch (IOException unavailable) {
            return false;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static Map<String, String> extractResultHeaders(JSONObject result) {
        Map<String, String> headers = new LinkedHashMap<>();
        if (result == null) return headers;
        for (String hKey : new String[] {"header", "headers"}) {
            Object value = result.opt(hKey);
            if (value instanceof String) {
                try {
                    value = new JSONObject((String) value);
                } catch (JSONException ignored) {
                }
            }
            if (value instanceof JSONObject) {
                MediaOptions.headers(headers, (JSONObject) value);
            }
        }
        for (String key : new String[] {"User-Agent", "UA", "ua"}) {
            if (!result.optString(key).isEmpty()) {
                MediaOptions.put(headers, "User-Agent", result.optString(key));
            }
        }
        for (String key : new String[] {"Referer", "referer"}) {
            if (!result.optString(key).isEmpty()) {
                MediaOptions.put(headers, "Referer", result.optString(key));
            }
        }
        return headers;
    }

    private static void copyAuxMediaFields(JSONObject src, JSONObject dst) {
        if (src == null || dst == null) return;
        for (String key :
                new String[] {
                    "danmaku",
                    "dm",
                    "danmu",
                    "danmuku",
                    "barrage",
                    "extra",
                    "subtitles",
                    "subs",
                    "subt",
                    "sub"
                }) {
            if (src.has(key) && !src.isNull(key)) {
                try {
                    dst.put(key, src.opt(key));
                } catch (JSONException ignored) {
                }
            }
        }
    }

    static JSONObject promoteWorkingQualityFromResult(JSONObject result, LocalProxyProbe probe) {
        if (result == null) return null;
        JSONArray qualities = new JSONArray();
        MediaOptions.extractPlayUrl(result.opt("url"), qualities);
        if (qualities.length() <= 1) return null;
        Map<String, String> baseHeaders = extractResultHeaders(result);
        List<String> workingNames = new ArrayList<>();
        List<String> workingRawUrls = new ArrayList<>();
        String firstCleanUrl = "";
        for (int i = 1; i < qualities.length(); i++) {
            JSONObject q = qualities.optJSONObject(i);
            if (q == null) continue;
            String rawUrl = q.optString("url", "").trim();
            if (rawUrl.isEmpty()) continue;
            Map<String, String> candHeaders = new LinkedHashMap<>(baseHeaders);
            String cleanUrl = MediaOptions.stripInlineHeaders(rawUrl, candHeaders);
            if (!MediaOptions.looksLikePlayableUrl(cleanUrl)) continue;
            if (isProbeableLocalQuarkProxyUrl(cleanUrl)) {
                if (probe == null
                        || !probe.delivers(
                                ProxyAddress.normalizeMediaHttpUrl(cleanUrl), candHeaders)) {
                    continue;
                }
            }
            if (firstCleanUrl.isEmpty()) firstCleanUrl = cleanUrl;
            workingNames.add(q.optString("name", "备用画质 " + (workingNames.size() + 1)));
            workingRawUrls.add(rawUrl);
        }
        if (workingRawUrls.isEmpty()) return null;
        try {
            JSONObject promoted = new JSONObject(result.toString());
            if (workingRawUrls.size() == 1) {
                promoted.put("url", workingRawUrls.get(0));
            } else {
                JSONArray altArray = new JSONArray();
                for (int i = 0; i < workingRawUrls.size(); i++) {
                    altArray.put(workingNames.get(i));
                    altArray.put(workingRawUrls.get(i));
                }
                promoted.put("url", altArray);
            }
            if (!isProbeableLocalQuarkProxyUrl(firstCleanUrl)
                    && promoted.optInt("playerType", 0) == 2) {
                promoted.remove("playerType");
            }
            return promoted;
        } catch (JSONException ignored) {
            return null;
        }
    }

    /**
     * Detects transient Quark spider empty-URL download failures (e.g. {@code [quark](download)
     * 夸克接口异常：HTTP 404} or code {@code 21001} after an abrupt crash leaves a stale/evicted temp
     * {@code fid}) that warrant a brief retry before surfacing an error.
     */
    static boolean isRetryableQuarkTransientError(String raw) {
        if (raw == null) return false;
        String trimmed = raw.trim();
        if (!trimmed.startsWith("{")) return false;
        try {
            JSONObject obj = new JSONObject(trimmed);
            JSONArray quals = new JSONArray();
            String selected = MediaOptions.extractPlayUrl(obj.opt("url"), quals);
            if ((selected != null && !selected.trim().isEmpty())
                    || !obj.optString("playUrl", "").trim().isEmpty()) {
                return false;
            }
            if (PlaybackController.netdiskLoginRequired(obj)) return false;
            String msg = "";
            for (String field : new String[] {"msg", "message", "tip"}) {
                if (!obj.isNull(field) && obj.opt(field) instanceof String) {
                    msg = obj.optString(field).trim();
                    if (!msg.isEmpty()) break;
                }
            }
            if (msg.isEmpty()) return false;
            String lower = msg.toLowerCase(Locale.ROOT);
            return lower.contains("404")
                    || lower.contains("21001")
                    || lower.contains("文件不存在")
                    || (lower.contains("quark") && lower.contains("download"))
                    || (lower.contains("夸克") && lower.contains("接口异常"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private String recoverQuarkShare(String flag, String id, String raw) {
        Application context = unwrapApplication(app);
        MainActivity activity = MainActivity.activeActivity;
        if (activity == null) return raw;
        try {
            String trimmed = raw == null ? "" : raw.trim();
            JSONObject result =
                    trimmed.startsWith("{") ? new JSONObject(trimmed) : new JSONObject();
            JSONArray qualities = new JSONArray();
            String selectedRaw = MediaOptions.extractPlayUrl(result.opt("url"), qualities);
            Map<String, String> probeHeaders = extractResultHeaders(result);
            String selected = MediaOptions.stripInlineHeaders(selectedRaw, probeHeaders);
            PersonalNetdiskLibrary.QuarkShareSpec parsedSpec =
                    PersonalNetdiskLibrary.parseQuarkShareSpec(id);
            boolean looksQuarkContext =
                    isFtyLocalProxyUrl(selected)
                            || parsedSpec != null
                            || "quark".equals(NetdiskStore.detectDriveKeyFromLineName(flag))
                            || "quark".equals(NetdiskStore.detectDriveKeyFromEpisodeUrl(id))
                            || (selected != null
                                    && selected.toLowerCase(Locale.ROOT).contains("quark"));
            String normalizedSelected =
                    selected == null || selected.isEmpty()
                            ? ""
                            : ProxyAddress.normalizeMediaHttpUrl(selected);
            boolean[] isoSuspected = new boolean[2];
            boolean deadLocalProxy =
                    looksQuarkContext
                            && isProbeableLocalQuarkProxyUrl(normalizedSelected)
                            && !deliversLocalProxyBytes(
                                    normalizedSelected, probeHeaders, isoSuspected);
            int directQuarkStatus =
                    !deadLocalProxy && isDirectQuarkDownloadUrl(normalizedSelected)
                            ? probeUrlHttpStatus(normalizedSelected, probeHeaders, isoSuspected)
                            : -1;
            boolean deadDirectQuark =
                    directQuarkStatus == 412
                            || directQuarkStatus == 403
                            || directQuarkStatus == 401
                            || directQuarkStatus == 404;
            boolean isGuardSite =
                    site != null
                            && site.api != null
                            && site.api.toLowerCase(Locale.ROOT).endsWith("guard");
            boolean emptyQuarkResult =
                    selected.isEmpty()
                            && result.optString("playUrl").isEmpty()
                            && (parsedSpec != null
                                    || (isGuardSite
                                            && ("quark"
                                                            .equals(
                                                                    NetdiskStore
                                                                            .detectDriveKeyFromLineName(
                                                                                    flag))
                                                    || "quark"
                                                            .equals(
                                                                    NetdiskStore
                                                                            .detectDriveKeyFromEpisodeUrl(
                                                                                    id)))));
            if (!deadLocalProxy && !deadDirectQuark && !emptyQuarkResult) {
                if (!selected.isEmpty()
                        && !result.optBoolean("_isoHint", false)
                        && (isoSuspected[0]
                                || (isoSuspected[1]
                                        && BlurayIsoProxy.probeIsIsoStream(
                                                ProxyAddress.normalizeMediaHttpUrl(
                                                        LocalProxy.rewrite(selected)),
                                                probeHeaders)))) {
                    result.put("_isoHint", true);
                    return result.toString();
                }
                return raw;
            }
            if (deadDirectQuark) {
                AppLog.i(
                        "CloudPlayback",
                        "Quark direct URL returned HTTP "
                                + directQuarkStatus
                                + "; attempting recovery");
            }
            if (!activity.privateMode) {
                String grant =
                        NetdiskCookieSync.authorizedSiteAccounts(context, accountScope)
                                .get("quark");
                if (grant != null && !grant.isEmpty()) {
                    if (parsedSpec == null) {
                        AppLog.i(
                                "CloudPlayback",
                                "Quark proxy/download failed; share id shape="
                                        + PersonalNetdiskLibrary.describeShareIdShape(id));
                    } else {
                        CloudMediaProxy.AccessGuard guard =
                                () ->
                                        MainActivity.activeActivity != null
                                                && !MainActivity.activeActivity.privateMode
                                                && grant.equals(
                                                        NetdiskCookieSync.authorizedSiteAccounts(
                                                                        context, accountScope)
                                                                .get("quark"));
                        if (deadLocalProxy || deadDirectQuark) {
                            JSONObject promoted =
                                    promoteWorkingQualityFromResult(
                                            result, CspEngine::deliversLocalProxyBytes);
                            if (promoted != null) return promoted.toString();
                        }
                        // Background lookups and downloads must not trigger a cloud write.
                        JSONObject file =
                                new PersonalNetdiskLibrary(context)
                                        .selectedQuarkFile(parsedSpec, grant, guard);
                        if (file != null && guard.isCurrent()) {
                            JSONObject offer =
                                    new JSONObject()
                                            .put("url", "")
                                            .put("quarkFileName", file.getString("name"))
                                            .put("quarkFileSize", file.getLong("size"))
                                            .put("msg", "夸克分享暂时无法直接播放");
                            copyAuxMediaFields(result, offer);
                            return offer.toString();
                        }
                    }
                }
            }
            if (deadLocalProxy || deadDirectQuark) {
                JSONObject promoted =
                        promoteWorkingQualityFromResult(result, CspEngine::deliversLocalProxyBytes);
                if (promoted != null) {
                    AppLog.i("CloudPlayback", "Quark dead proxy bypassed via alternate quality");
                    return promoted.toString();
                }
                AppLog.i(
                        "CloudPlayback",
                        "Quark playback unrecoverable (deadLocalProxy="
                                + deadLocalProxy
                                + ", directStatus="
                                + directQuarkStatus
                                + "); aborting failed URL");
                String abortMsg;
                if (deadDirectQuark && directQuarkStatus == 412) {
                    abortMsg = "夸克网盘原画下载被拒(412)，请在「我的云盘」重新扫码登录夸克并同步，或切换其他线路";
                } else if (!NetdiskStore.isLoggedIn(context, NetdiskStore.DRIVE_QUARK)) {
                    abortMsg = "夸克原画代理不可用，请先在「我的云盘」登录夸克并同步，或切换其他线路";
                } else {
                    abortMsg = "夸克网盘代理不可用，请检查夸克账号同步状态后重试，或切换其他线路";
                }
                return new JSONObject().put("url", "").put("msg", abortMsg).toString();
            }
            return raw;
        } catch (Exception unavailable) {
            AppLog.i(
                    "CloudPlayback",
                    "Quark share recovery unavailable: " + unavailable.getClass().getSimpleName());
            return raw;
        }
    }

    private String recoverUcShare(String id, String raw) {
        Application context = unwrapApplication(app);
        MainActivity activity = MainActivity.activeActivity;
        if (activity == null || activity.privateMode || id == null || !id.startsWith("{"))
            return raw;
        try {
            JSONObject result =
                    raw == null || raw.trim().isEmpty() ? new JSONObject() : new JSONObject(raw);
            if (!MediaOptions.extractPlayUrl(result.opt("url"), new JSONArray()).isEmpty()
                    || !Cms.optSafeString(result, "playUrl", "").isEmpty()) return raw;
            String grant =
                    NetdiskCookieSync.authorizedSiteAccounts(context, accountScope).get("uc");
            if (grant == null) return raw;
            CloudMediaProxy.AccessGuard access =
                    NetdiskCookieSync.sitePlaybackGuard(context, accountScope, "uc", grant);
            CloudMediaProxy.AccessGuard guard =
                    () ->
                            MainActivity.activeActivity != null
                                    && !MainActivity.activeActivity.privateMode
                                    && access.isCurrent();
            CloudMediaProxy.Lease next =
                    new PersonalNetdiskLibrary(context)
                            .openUcShare(new JSONObject(id), grant, guard);
            if (next == null) return raw;
            CloudMediaProxy proxy = CloudMediaProxy.shared();
            ucShareLease = next;
            retainShareLease(proxy, ucShareLeases, next);
            JSONObject ucOut = new JSONObject().put("url", proxy.leaseUrl(next)).put("parse", 0);
            if (next.discImageHint) {
                ucOut.put("_isoHint", true);
            }
            return ucOut.toString();
        } catch (PersonalNetdiskLibrary.PersonalCloudException error) {
            if ("uc_share_placeholder".equals(error.code)) {
                AppLog.i("CloudPlayback", "UC share rejected: placeholder file");
                return "{\"url\":\"\",\"ucSharePlaceholder\":true,\"msg\":"
                        + JSONObject.quote(error.getMessage())
                        + ",\"ucFileName\":"
                        + JSONObject.quote(error.ucFileName)
                        + ",\"ucFileSize\":"
                        + error.ucFileSize
                        + "}";
            }
            return raw;
        } catch (Exception unavailable) {
            AppLog.i(
                    "CloudPlayback",
                    "UC share resolution unavailable: " + unavailable.getClass().getSimpleName());
            return raw;
        }
    }

    private String checkBaiduLoginFailure(String id, String raw) {
        MainActivity activity = MainActivity.activeActivity;
        if (activity == null || activity.privateMode || accountScope.isEmpty()) return raw;
        try {
            JSONObject result = new JSONObject(raw);
            if (!PlaybackController.netdiskLoginRequired(result)
                    || !MediaOptions.extractPlayUrl(result.opt("url"), new JSONArray()).isEmpty()
                    || !Cms.optSafeString(result, "playUrl", "").isEmpty()) return raw;
            Application context = unwrapApplication(app);
            String grant =
                    NetdiskCookieSync.authorizedSiteAccounts(context, accountScope).get("baidu");
            if (grant == null) return raw;
            JSONObject info =
                    id != null && id.startsWith("{") ? new JSONObject(id) : new JSONObject();
            PersonalNetdiskLibrary library = new PersonalNetdiskLibrary(context);
            if (library.verifyBaiduGrant(grant)) {
                CloudMediaProxy.AccessGuard access =
                        NetdiskCookieSync.sitePlaybackGuard(context, accountScope, "baidu", grant);
                CloudMediaProxy.AccessGuard current =
                        () ->
                                MainActivity.activeActivity == activity
                                        && !activity.privateMode
                                        && access.isCurrent();
                CloudMediaProxy.Lease lease = null;
                try {
                    lease = library.openBaiduShare(info, grant, current);
                } catch (java.io.IOException unavailable) {
                    AppLog.i("CloudPlayback", "Baidu shared stream unavailable");
                }
                if (lease != null) {
                    CloudMediaProxy proxy = CloudMediaProxy.shared();
                    retainShareLease(proxy, baiduShareLeases, lease);
                    return new JSONObject()
                            .put("url", proxy.leaseUrl(lease))
                            .put("parse", 0)
                            .toString();
                }
                JSONObject file = library.selectedBaiduFile(info, grant, current);
                if (file != null) {
                    if (!library.canTransferBaiduShare(
                            info, file.optLong("size"), grant, current)) {
                        return new JSONObject()
                                .put("url", "")
                                .put("baiduWebUnavailable", true)
                                .put("msg", "百度已登录，暂时无法播放或转存此分享")
                                .toString();
                    }
                    result.put("baiduFileName", file.optString("server_filename"));
                    result.put("baiduFileSize", file.optLong("size"));
                }
                result.put("msg", file == null ? "百度已登录，未能核对本集分享文件，请刷新剧集" : "百度已登录，分享暂未提供可播放的原文件");
                AppLog.i("CloudPlayback", "Baidu web account verified, adapter login failed");
                return result.toString();
            }
        } catch (PersonalNetdiskLibrary.PersonalCloudException failure) {
            if (failure.requiresReauth)
                return "{\"url\":\"\",\"code\":401,\"msg\":\"百度网盘登录已过期，请在云盘中心重新登录\"}";
        } catch (Exception failure) {
            AppLog.i(
                    "CloudPlayback",
                    "Baidu share check failed: " + failure.getClass().getSimpleName());
        }
        return "{\"url\":\"\",\"msg\":\"百度网盘暂时无法核验账号或分享，请重试\"}";
    }

    private void prepareBaiduDrive() {
        Application context = unwrapApplication(app);
        MainActivity activity = MainActivity.activeActivity;
        if (context == null || activity == null || activity.privateMode) return;
        if (accountScope.isEmpty()) return;
        FtyBaiduSession.restore(context, ownerConfig, site, spider.getClass());
        prepareSharedPanDrive("baidu");
    }

    private void prepareSharedPanDrive(String requiredDrive) {
        Application context = unwrapApplication(app);
        MainActivity activity = MainActivity.activeActivity;
        if (context == null || activity == null || activity.privateMode) return;
        if (accountScope.isEmpty()) return;
        Map<String, String> authMap =
                NetdiskCookieSync.authorizedSiteAccounts(context, accountScope);
        if (authMap.isEmpty()) return;
        if (requiredDrive != null
                && !requiredDrive.isEmpty()
                && !authMap.containsKey(requiredDrive)) {
            return;
        }
        if (ProxyAddress.port <= 0 && ownerConfig != null) {
            try {
                SourceController.ensureProxy(activity, ownerConfig);
            } catch (Throwable ignored) {
            }
        }
        Class<?> panClass;
        try {
            panClass = FtyQuarkSession.findPanClass(spider);
        } catch (Throwable ignored) {
            return;
        }
        if (panClass == null || Modifier.isAbstract(panClass.getModifiers())) return;
        JSONObject panOnlyExt =
                NetdiskCookieSync.panAuthorizedExt(accountScope, authMap, ProxyAddress.port);
        if (panOnlyExt == null) return;
        Object scoped =
                NetdiskCookieSync.rewriteSiteExtForRuntime(
                        panOnlyExt, site.name, site.api, authMap, ProxyAddress.port, accountScope);
        String payload = scoped.toString();
        // A scoped URL is stable across account changes. Pan's static clients may also
        // have been reset by a different search engine since this instance was opened.
        ScopedPluginApplication scopedApp =
                new ScopedPluginApplication(context, panClass.getClassLoader());
        try {
            Object panHelper = panClass.getDeclaredConstructor().newInstance();
            if (panHelper instanceof Spider) {
                ((Spider) panHelper).init(scopedApp, payload);
                AppLog.i(
                        "CloudPlayback",
                        "Shared Pan drive clients refreshed ("
                                + (requiredDrive == null ? "multi" : requiredDrive)
                                + ")");
            }
        } catch (Throwable ignored) {
        } finally {
            scopedApp.finishTracking();
        }
    }

    private void reinitSpiderCredentialsIfAuthorized(String driveKey) {
        Application context = unwrapApplication(app);
        MainActivity activity = MainActivity.activeActivity;
        if (context == null
                || activity == null
                || activity.privateMode
                || PrivacySpace.active
                || accountScope.isEmpty()) {
            return;
        }
        Map<String, String> authMap =
                NetdiskCookieSync.authorizedSiteAccounts(context, accountScope);
        if (authMap.isEmpty()
                || (driveKey != null && !driveKey.isEmpty() && !authMap.containsKey(driveKey))) {
            return;
        }
        try {
            NetdiskCookieSync.seedWexCredentials(context, authMap, false);
            Cms.Site baseSite = declaredSite != null ? declaredSite : site;
            Cms.Site refreshedSite =
                    ownerConfig != null && baseSite != null
                            ? NetdiskCookieSync.siteForRuntime(activity, ownerConfig, baseSite)
                            : baseSite;
            Object extObj =
                    refreshedSite != null
                            ? refreshedSite.ext
                            : (baseSite != null ? baseSite.ext : null);
            if (extObj != null) {
                String extStr = String.valueOf(extObj);
                if (!extStr.isEmpty() && !"null".equalsIgnoreCase(extStr)) {
                    ClassLoader spiderLoader = spider.getClass().getClassLoader();
                    ClassLoader prevTccl = Thread.currentThread().getContextClassLoader();
                    ScopedPluginApplication scopedApp =
                            new ScopedPluginApplication(context, spiderLoader);
                    Thread.currentThread().setContextClassLoader(spiderLoader);
                    try {
                        spider.init(scopedApp, extStr);
                    } finally {
                        Thread.currentThread().setContextClassLoader(prevTccl);
                        scopedApp.finishTracking();
                    }
                }
            }
            prepareSharedPanDrive(driveKey);
            if ("quark".equals(driveKey)) {
                warmedQuarkCookie = "";
                failedQuarkRefreshAt = 0L;
                String refreshed = prepareQuarkCookie();
                FtyQuarkSession.restore(
                        context,
                        accountScope,
                        site,
                        spider,
                        pluginArtifact,
                        pluginSha256,
                        refreshed);
            }
        } catch (Throwable ignored) {
        }
    }

    public String player(String flag, String id) throws Exception {
        return call(
                "player",
                () -> {
                    initPluginProxy(spider.getClass().getClassLoader());
                    String lineDrive = NetdiskStore.detectDriveKeyFromLineName(flag);
                    if (lineDrive.isEmpty()) {
                        lineDrive = NetdiskStore.detectDriveKeyFromEpisodeUrl(id);
                    }
                    boolean isUcLine = "uc".equals(lineDrive);
                    if (isUcLine) {
                        prepareUcDrive();
                        prepareSharedPanDrive("uc");
                    }
                    boolean isBaiduLine = !Cms.isDirectStreamUrl(id) && "baidu".equals(lineDrive);
                    if (isBaiduLine) prepareBaiduDrive();
                    boolean isQuarkLine = !Cms.isDirectStreamUrl(id) && "quark".equals(lineDrive);
                    if (isQuarkLine) {
                        prepareSharedPanDrive("quark");
                        String refreshedQuark = prepareQuarkCookie();
                        FtyQuarkSession.restore(
                                unwrapApplication(app),
                                accountScope,
                                site,
                                spider,
                                pluginArtifact,
                                pluginSha256,
                                refreshedQuark);
                    } else if (!Cms.isDirectStreamUrl(id)
                            && !lineDrive.isEmpty()
                            && !isUcLine
                            && !isBaiduLine) {
                        prepareSharedPanDrive(lineDrive);
                    }
                    Throwable lastError = null;
                    String raw = null;
                    for (int attempt = 0; attempt < 2; attempt++) {
                        try {
                            raw = spider.playerContent(flag, id, mutableFlags(vipFlags));
                            if (raw != null && !raw.trim().isEmpty()) {
                                if (attempt == 0
                                        && !lineDrive.isEmpty()
                                        && raw.trim().startsWith("{")) {
                                    try {
                                        JSONObject probeObj = new JSONObject(raw.trim());
                                        if (PlaybackController.netdiskLoginRequired(probeObj)
                                                && NetdiskCookieSync.authorizedSiteAccounts(
                                                                unwrapApplication(app),
                                                                accountScope)
                                                        .containsKey(lineDrive)) {
                                            AppLog.i(
                                                    "CloudPlayback",
                                                    "Spider reported false login-required for authorized "
                                                            + lineDrive
                                                            + "; re-syncing session and retrying playerContent");
                                            reinitSpiderCredentialsIfAuthorized(lineDrive);
                                            continue;
                                        }
                                    } catch (Throwable ignored) {
                                    }
                                }
                                if (isQuarkLine
                                        && attempt == 0
                                        && isRetryableQuarkTransientError(raw)) {
                                    AppLog.i(
                                            "CloudPlayback",
                                            "Quark spider returned transient 404/download error;"
                                                    + " retrying playerContent once");
                                    try {
                                        Thread.sleep(400);
                                    } catch (InterruptedException ie) {
                                        Thread.currentThread().interrupt();
                                        break;
                                    }
                                    continue;
                                }
                                break;
                            }
                        } catch (Throwable t) {
                            lastError = unwrap(t);
                            if (attempt == 0) {
                                try {
                                    Thread.sleep(150);
                                } catch (InterruptedException ie) {
                                    Thread.currentThread().interrupt();
                                    break;
                                }
                            }
                        }
                    }
                    if (isUcLine && !accountScope.isEmpty()) {
                        raw = recoverUcShare(id, raw);
                    }
                    if (isQuarkLine) {
                        raw = recoverQuarkShare(flag, id, raw);
                    }
                    if (raw != null) {
                        String trimmed = raw.trim();
                        if (!trimmed.isEmpty()) {
                            if (trimmed.startsWith("{")) {
                                if (isBaiduLine || isUcLine) {
                                    try {
                                        JSONObject parsed = new JSONObject(trimmed);
                                        JSONArray quals = new JSONArray();
                                        String primaryRaw =
                                                MediaOptions.extractPlayUrl(
                                                        parsed.opt("url"), quals);
                                        Map<String, String> pHeaders = extractResultHeaders(parsed);
                                        String primaryClean =
                                                MediaOptions.stripInlineHeaders(
                                                        primaryRaw, pHeaders);
                                        if (quals.length() > 1
                                                && isProbeableLocalQuarkProxyUrl(primaryClean)
                                                && !deliversLocalProxyBytes(
                                                        ProxyAddress.normalizeMediaHttpUrl(
                                                                primaryClean),
                                                        pHeaders)) {
                                            JSONObject promoted =
                                                    promoteWorkingQualityFromResult(
                                                            parsed,
                                                            CspEngine::deliversLocalProxyBytes);
                                            if (promoted != null) {
                                                trimmed = promoted.toString();
                                            }
                                        }
                                    } catch (Throwable ignored) {
                                    }
                                }
                                if (isBaiduLine) trimmed = checkBaiduLoginFailure(id, trimmed);
                                return FtyBaiduStream.route(this, flag, trimmed);
                            }
                            if (Cms.isHttp(trimmed)
                                    || Cms.isMedia(trimmed)
                                    || trimmed.startsWith("magnet:?")) {
                                return new JSONObject()
                                        .put("url", trimmed)
                                        .put("parse", 0)
                                        .toString();
                            }
                        }
                    }
                    String fallbackId = id == null ? "" : id.trim();
                    if (!fallbackId.isEmpty()
                            && (Cms.isMedia(fallbackId) || fallbackId.startsWith("magnet:?"))) {
                        return new JSONObject().put("url", fallbackId).put("parse", 0).toString();
                    }
                    if (lastError != null) {
                        if (lastError instanceof Exception) throw (Exception) lastError;
                        throw new IOException(lastError);
                    }
                    return new JSONObject().put("url", "").put("parse", 0).toString();
                });
    }

    public String action(String value) throws Exception {
        pluginLock.lockInterruptibly();
        String prevSiteKey = MainActivity.ACTIVE_EXTENSION_SITE_KEY.get();
        String prevScope = NetdiskCookieSync.ACTIVE_EXTENSION_ACCOUNT_SCOPE.get();
        try {
            if (site != null && site.key != null) {
                MainActivity.ACTIVE_EXTENSION_SITE_KEY.set(site.key);
            }
            NetdiskCookieSync.ACTIVE_EXTENSION_ACCOUNT_SCOPE.set(
                    accountScope != null && !accountScope.isEmpty()
                            ? accountScope
                            : NetdiskCookieSync.UNAUTHORIZED_SCOPE);
            if (closed) throw new IOException("扩展来源已关闭");
            try {
                PluginDialogStyler.allowInteractivePluginUi();
                syncAllPluginActivities(MainActivity.activeActivity);
                ensureConfigHomeWarmed();
                String res = spider.action(value);
                return res == null ? "" : res;
            } catch (Throwable error) {
                throw new EngineException(
                        "来源交互失败：" + unwrap(error).getClass().getSimpleName(), unwrap(error));
            }
        } finally {
            if (prevSiteKey == null) MainActivity.ACTIVE_EXTENSION_SITE_KEY.remove();
            else MainActivity.ACTIVE_EXTENSION_SITE_KEY.set(prevSiteKey);
            if (prevScope == null) NetdiskCookieSync.ACTIVE_EXTENSION_ACCOUNT_SCOPE.remove();
            else NetdiskCookieSync.ACTIVE_EXTENSION_ACCOUNT_SCOPE.set(prevScope);
            unlockPluginAndDrainDeferredDestroy();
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

    private static boolean declaresCustomDetailContent(Spider target) {
        if (target == null) return false;
        try {
            Method m = target.getClass().getMethod("detailContent", List.class);
            Class<?> decl = m.getDeclaringClass();
            return decl != Spider.class && !decl.getName().endsWith(".Spider");
        } catch (Throwable ignored) {
            return true;
        }
    }

    @Override
    public String detailAction(String id) throws Exception {
        pluginLock.lockInterruptibly();
        String prevSiteKey = MainActivity.ACTIVE_EXTENSION_SITE_KEY.get();
        String prevScope = NetdiskCookieSync.ACTIVE_EXTENSION_ACCOUNT_SCOPE.get();
        try {
            if (site != null && site.key != null) {
                MainActivity.ACTIVE_EXTENSION_SITE_KEY.set(site.key);
            }
            NetdiskCookieSync.ACTIVE_EXTENSION_ACCOUNT_SCOPE.set(
                    accountScope != null && !accountScope.isEmpty()
                            ? accountScope
                            : NetdiskCookieSync.UNAUTHORIZED_SCOPE);
            if (closed) throw new IOException("扩展来源已关闭");
            try {
                PluginDialogStyler.allowInteractivePluginUi();
                syncAllPluginActivities(MainActivity.activeActivity);
                ensureConfigHomeWarmed();
                if (!declaresCustomDetailContent(unwrapSpiderDelegate(spider))
                        && supportsCustomAction()) {
                    String act = spider.action(id);
                    diagnostic("detail_action_via_action_ok", site.api, null);
                    return act == null ? "" : act;
                }
                String res = spider.detailContent(mutableSingleId(id));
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
        } finally {
            if (prevSiteKey == null) MainActivity.ACTIVE_EXTENSION_SITE_KEY.remove();
            else MainActivity.ACTIVE_EXTENSION_SITE_KEY.set(prevSiteKey);
            if (prevScope == null) NetdiskCookieSync.ACTIVE_EXTENSION_ACCOUNT_SCOPE.remove();
            else NetdiskCookieSync.ACTIVE_EXTENSION_ACCOUNT_SCOPE.set(prevScope);
            unlockPluginAndDrainDeferredDestroy();
        }
    }

    public boolean requiresExternalRuntime() {
        return true;
    }

    @Override
    public boolean isClosed() {
        return closed;
    }

    private void runDeferredDestroyIfLocked() {
        if (pluginLock.getHoldCount() == 1
                && pendingDestroy.get()
                && destroyed.compareAndSet(false, true)) {
            try {
                spider.destroy();
            } catch (Throwable e) {
                AppLog.w("CspEngine", "destroy failed: " + site.api, e);
            }
        }
    }

    private void unlockPluginAndDrainDeferredDestroy() {
        boolean lastHold = pluginLock.getHoldCount() == 1;
        if (lastHold) {
            runDeferredDestroyIfLocked();
        }
        pluginLock.unlock();
        if (lastHold && pendingDestroy.get() && !destroyed.get() && pluginLock.tryLock()) {
            try {
                runDeferredDestroyIfLocked();
            } finally {
                pluginLock.unlock();
            }
        }
    }

    public void close() {
        closed = true;
        List<CloudMediaProxy.Lease> leasesToRelease = new ArrayList<>();
        synchronized (leaseLock) {
            while (!baiduShareLeases.isEmpty()) leasesToRelease.add(baiduShareLeases.removeFirst());
            while (!ucShareLeases.isEmpty()) {
                leasesToRelease.add(ucShareLeases.removeFirst());
            }
            ucShareLease = null;
        }
        if (!leasesToRelease.isEmpty()) {
            try {
                CloudMediaProxy proxy = CloudMediaProxy.shared();
                for (CloudMediaProxy.Lease lease : leasesToRelease) {
                    try {
                        proxy.releaseLease(lease);
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable e) {
                AppLog.w("CspEngine", "lease cleanup failed: " + site.api, e);
            }
        }
        boolean acquired = false;
        try {
            acquired = pluginLock.tryLock(200L, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
        if (acquired) {
            try {
                if (destroyed.compareAndSet(false, true)) {
                    try {
                        spider.destroy();
                    } catch (Throwable e) {
                        AppLog.w("CspEngine", "destroy failed: " + site.api, e);
                    }
                }
            } finally {
                pluginLock.unlock();
            }
            return;
        }
        // A wedged spider call currently holds pluginLock: mark deferred destroy and return
        // immediately so ENGINE_CLOSE_EXECUTOR threads can never starve or deadlock.
        pendingDestroy.set(true);
        if (pluginLock.tryLock()) {
            try {
                runDeferredDestroyIfLocked();
            } finally {
                pluginLock.unlock();
            }
        }
    }

    static Throwable unwrap(Throwable t) {
        while (t instanceof InvocationTargetException
                && ((InvocationTargetException) t).getCause() != null)
            t = ((InvocationTargetException) t).getCause();
        return t;
    }

    private static final class CachedFileDigest {
        final long length;
        final long lastModified;
        final String hex;

        CachedFileDigest(long length, long lastModified, String hex) {
            this.length = length;
            this.lastModified = lastModified;
            this.hex = hex;
        }
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, CachedFileDigest>
            FILE_DIGEST_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    static String digest(File file, String algorithm) throws Exception {
        long len = file.length();
        long mtime = file.lastModified();
        String cacheKey = algorithm + "|" + file.getAbsolutePath();
        CachedFileDigest cached = FILE_DIGEST_CACHE.get(cacheKey);
        if (cached != null && cached.length == len && cached.lastModified == mtime) {
            return cached.hex;
        }
        MessageDigest d = MessageDigest.getInstance(algorithm);
        try (InputStream in = new FileInputStream(file)) {
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) != -1) d.update(b, 0, n);
        }
        StringBuilder out = new StringBuilder();
        for (byte v : d.digest()) out.append(String.format(Locale.ROOT, "%02x", v & 255));
        String hex = out.toString();
        if (FILE_DIGEST_CACHE.size() > 128) {
            FILE_DIGEST_CACHE.clear();
        }
        FILE_DIGEST_CACHE.put(cacheKey, new CachedFileDigest(len, mtime, hex));
        return hex;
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

    static boolean verifyCachedArtifact(File cached, String sha, String expectedMd5)
            throws Exception {
        if (!cached.exists()) return false;
        VerifiedArtifact v = VERIFIED_CACHE.get(sha);
        if (v != null && v.matches(cached, sha, expectedMd5)) return true;
        String actualSha = digest(cached, "SHA-256");
        if (!sha.equals(actualSha)) return false;
        String actualMd5 = expectedMd5.isEmpty() ? "" : digest(cached, "MD5");
        if (!expectedMd5.isEmpty() && !expectedMd5.equals(actualMd5)) return false;
        VERIFIED_CACHE.put(sha, new VerifiedArtifact(cached, actualSha, actualMd5));
        return true;
    }

    private static File safeExternalFilesDir(Context app) {
        if (app == null) return null;
        try {
            Object dir =
                    app.getClass()
                            .getMethod("getExternalFilesDir", String.class)
                            .invoke(app, new Object[] {null});
            return dir instanceof File ? (File) dir : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static File obtain(Context app, String declaration) throws Exception {
        File filesDir = app != null ? app.getFilesDir() : null;
        File extDir = safeExternalFilesDir(app);
        boolean onlyHttps = false;
        if (app != null) {
            SharedPreferences prefs = app.getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE);
            onlyHttps = prefs != null && prefs.getBoolean(Prefs.ONLY_ALLOW_HTTPS_PLUGINS, false);
        }
        return obtainFromFilesDir(app, filesDir, extDir, onlyHttps, declaration);
    }

    static File obtainFromFilesDir(
            final Context toastCtx,
            File filesDir,
            File extDir,
            boolean onlyHttps,
            String declaration)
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
            String extPrefix = extDir != null ? (extDir.getCanonicalPath() + File.separator) : null;
            String canon = localFile.exists() ? localFile.getCanonicalPath() : "";
            boolean inAllowed =
                    !canon.isEmpty()
                            && (canon.startsWith(allowedPrefix)
                                    || (extPrefix != null && canon.startsWith(extPrefix)));
            if (!localFile.exists() || !inAllowed) {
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
                                            ALLOW_HOST_SYSTEM_TOAST.set(Boolean.TRUE);
                                            Toast.makeText(
                                                            toastCtx,
                                                            "安全提示：正在从明文 HTTP 地址加载未校验的插件 ("
                                                                    + address
                                                                    + ")",
                                                            Toast.LENGTH_LONG)
                                                    .show();
                                        } catch (Throwable ignored) {
                                        } finally {
                                            ALLOW_HOST_SYSTEM_TOAST.remove();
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
                InetAddress dohOverrideIp = null;
                String dohOverrideHost = "";
                String[] userAgents = {Cms.USER_AGENT, Cms.MOBILE_USER_AGENT, Cms.TVBOX_USER_AGENT};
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
                    c.setConnectTimeout(12000);
                    c.setReadTimeout(25000);
                    c.setInstanceFollowRedirects(false);
                    c.setUseCaches(false);
                    c.setRequestProperty("User-Agent", userAgents[uaIdx]);
                    c.setRequestProperty("Accept", "*/*");
                    c.setRequestProperty("Cache-Control", "no-cache");
                    if (staleIdentity.isFile()) {
                        c.setRequestProperty("Pragma", "no-cache");
                    }
                    if (authorization != null) c.setRequestProperty("Authorization", authorization);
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
                        if (canFallbackDirect && ProxyAddress.shouldRetryDirectAfterStatus(code)) {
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
                if (looksLikeHtmlInsteadOfJar(temp)) {
                    throw new IOException("插件地址返回了网页内容而非 JAR/DEX 压缩包");
                }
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
                    if (!verifyCachedArtifact(artifact, sha, expected)) {
                        artifact.setWritable(true);
                        if (!artifact.delete() || !temp.renameTo(artifact)) {
                            throw new IOException("缓存插件摘要不一致且无法覆盖修复");
                        }
                    }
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
            // ZIP archive magic: PK\x03\x04 (also allow custom-header obfuscated JARs that ZipFile
            // can still open)
            if ((head[0] & 0xFF) == 0x50 && (head[1] & 0xFF) == 0x4B) return false;
            String prefix = new String(head, 0, read, "UTF-8").trim().toLowerCase(Locale.ROOT);
            return prefix.startsWith("<!doctype html")
                    || prefix.startsWith("<html")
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
                String jar =
                        (s.jar != null && !s.jar.trim().isEmpty())
                                ? s.jar.trim()
                                : (s.ownerConfig != null && s.ownerConfig.spider != null
                                        ? s.ownerConfig.spider.trim()
                                        : (cfg.spider == null ? "" : cfg.spider.trim()));
                if (!jar.isEmpty()) set.add(jar);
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
        FILE_DIGEST_CACHE.clear();
        evictPureDexLoadersForCookieSync(false);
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
        if (error == null && "search_ok".equals(state)) {
            return;
        }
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
