package com.cloud.movie.tv;

import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/** Keeps native search outside the TV UI process. Health checks remain serial. */
public final class TvNativeCheckService extends Service {
    static final int SEARCH = 1, STARTED = 2, RESULT = 3, SEARCH_PAGE = 4, CANCEL_PAGE = 5;
    private static final int MAX_WARM_ENGINES = 20;
    private final ExecutorService engine = Executors.newSingleThreadExecutor();
    private final ThreadPoolExecutor pageWorkers = createPageWorkers();
    private final ConcurrentHashMap<IBinder, FutureTask<Void>> pages = new ConcurrentHashMap<>();
    private final java.util.LinkedHashMap<String, SourceEngine> warmEngines =
            new java.util.LinkedHashMap<String, SourceEngine>(24, 0.75f, true);
    private LocalProxy proxy;

    private static ThreadPoolExecutor createPageWorkers() {
        ThreadPoolExecutor pool =
                new ThreadPoolExecutor(6, 6, 30L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(48));
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    private final Messenger inbox =
            new Messenger(
                    new Handler(
                            Looper.getMainLooper(),
                            msg -> {
                                if (msg.what == SEARCH && msg.replyTo != null) {
                                    int id = msg.arg1;
                                    Bundle data = msg.getData();
                                    Messenger reply = msg.replyTo;
                                    engine.execute(() -> search(data, id, reply));
                                } else if (msg.what == SEARCH_PAGE && msg.replyTo != null) {
                                    enqueuePage(msg.replyTo.getBinder(), msg.getData());
                                } else if (msg.what == CANCEL_PAGE && msg.replyTo != null) {
                                    FutureTask<Void> task = pages.remove(msg.replyTo.getBinder());
                                    if (task != null) {
                                        task.cancel(true);
                                        pageWorkers.remove(task);
                                    }
                                }
                                return true;
                            }));

    @Override
    public void onCreate() {
        super.onCreate();
        if (android.os.Build.VERSION.SDK_INT >= 28)
            android.webkit.WebView.setDataDirectorySuffix("tv_source_check");
    }

    @Override
    public IBinder onBind(Intent intent) {
        return inbox.getBinder();
    }

    static boolean handles(Cms.Site site) {
        return CspEngine.eligible(site)
                && !DrpyEngine.eligible(site)
                && (GuardEngine.eligible(site) || !JsEngine.eligible(site));
    }

    static Bundle request(Cms.Config config, Cms.Site site) {
        Bundle b = new Bundle();
        b.putString("spider", site.defaultJar(config));
        b.putString("origin", config.origin);
        b.putString("api", site.api);
        b.putString("jar", site.jar);
        b.putString("key", site.key);
        b.putString("originalKey", site.originalKey);
        b.putString("originalApi", site.originalApi);
        b.putString("name", site.name);
        b.putString("playUrl", site.playUrl);
        b.putBoolean("requiresParser", site.requiresParser);
        b.putBoolean("quickSearch", site.quickSearch);
        b.putInt("timeoutSec", site.timeoutSec);
        Bundle headers = new Bundle();
        for (String name : site.headers.keySet()) headers.putString(name, site.headers.get(name));
        b.putBundle("headers", headers);
        if (site.ext != null) {
            b.putString("ext", site.ext.toString());
            b.putInt(
                    "kind",
                    site.ext instanceof JSONObject ? 1 : site.ext instanceof JSONArray ? 2 : 0);
        }
        return b;
    }

    private static Cms.Site unpack(Bundle b) throws Exception {
        Cms.Site s = new Cms.Site();
        s.type = 3;
        s.key = b.getString("key");
        s.originalKey = b.getString("originalKey");
        s.originalApi = b.getString("originalApi");
        s.api = b.getString("api");
        s.jar = b.getString("jar");
        s.name = b.getString("name");
        s.playUrl = b.getString("playUrl");
        s.requiresParser = b.getBoolean("requiresParser");
        s.quickSearch = b.getBoolean("quickSearch", false);
        s.timeoutSec = b.getInt("timeoutSec", 0);
        Bundle headers = b.getBundle("headers");
        if (headers != null)
            for (String name : headers.keySet()) s.headers.put(name, headers.getString(name));
        String ext = b.getString("ext");
        switch (b.getInt("kind")) {
            case 1:
                s.ext = new JSONObject(ext);
                break;
            case 2:
                s.ext = new JSONArray(ext);
                break;
            default:
                s.ext = ext;
        }
        return s;
    }

    private static void reply(Messenger target, int what, int id, Bundle result)
            throws RemoteException {
        Message msg = Message.obtain(null, what);
        msg.arg1 = id;
        if (result != null) msg.setData(result);
        target.send(msg);
    }

    private SourceEngine open(Cms.Site site, Bundle data) throws Exception {
        Cms.Config cfg = new Cms.Config();
        cfg.origin = data.getString("origin");
        cfg.spider = data.getString("spider");
        cfg.sites.add(site);
        synchronized (this) {
            if (proxy == null) proxy = new LocalProxy(getApplication(), cfg);
            else proxy.config = cfg;
        }
        return GuardEngine.eligible(site)
                ? GuardEngine.open(
                        this, cfg, site, () -> new CspEngine(getApplication(), cfg, site))
                : new CspEngine(getApplication(), cfg, site);
    }

    private static String warmEngineKey(Cms.Site site, Bundle data) {
        String ext = data.getString("ext");
        int extHash = ext == null ? 0 : ext.hashCode();
        int extLen = ext == null ? 0 : ext.length();
        return (data.getString("origin") == null ? "" : data.getString("origin"))
                + "|"
                + (data.getString("spider") == null ? "" : data.getString("spider"))
                + "|"
                + (site.key == null ? "" : site.key)
                + "|"
                + (site.api == null ? "" : site.api)
                + "|"
                + (site.jar == null ? "" : site.jar)
                + "|"
                + extLen
                + ":"
                + extHash;
    }

    private SourceEngine openWarm(Cms.Site site, Bundle data) throws Exception {
        String cacheKey = warmEngineKey(site, data);
        synchronized (warmEngines) {
            SourceEngine cached = warmEngines.get(cacheKey);
            if (cached != null) return cached;
        }
        SourceEngine created = open(site, data);
        SourceEngine evicted = null;
        synchronized (warmEngines) {
            SourceEngine race = warmEngines.get(cacheKey);
            if (race != null) {
                evicted = created;
                created = race;
            } else {
                warmEngines.put(cacheKey, created);
                if (warmEngines.size() > MAX_WARM_ENGINES) {
                    java.util.Iterator<java.util.Map.Entry<String, SourceEngine>> it =
                            warmEngines.entrySet().iterator();
                    if (it.hasNext()) {
                        evicted = it.next().getValue();
                        it.remove();
                    }
                }
            }
        }
        if (evicted != null) {
            try {
                evicted.close();
            } catch (Throwable ignored) {
            }
        }
        return created;
    }

    private void evictWarmEngine(String cacheKey, SourceEngine target) {
        if (cacheKey == null || target == null) return;
        boolean removed = false;
        synchronized (warmEngines) {
            if (warmEngines.get(cacheKey) == target) {
                warmEngines.remove(cacheKey);
                removed = true;
            }
        }
        if (removed) {
            try {
                target.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private void enqueuePage(IBinder owner, Bundle data) {
        ParcelFileDescriptor write = data.getParcelable("output");
        if (write == null) return;
        FutureTask<Void> task =
                new FutureTask<Void>(
                        () -> {
                            long until = data.getLong("until");
                            if (!TvNativeSearchPage.canRun(
                                    until, android.os.SystemClock.elapsedRealtime())) return null;
                            Cms.Site site = unpack(data);
                            if (!handles(site)) return null;
                            if (android.util.Log.isLoggable(
                                    "MarcoSearchIPC", android.util.Log.DEBUG))
                                android.util.Log.d(
                                        "MarcoSearchIPC", "page started in source_check");
                            String cacheKey = warmEngineKey(site, data);
                            SourceEngine source = openWarm(site, data);
                            try (ParcelFileDescriptor.AutoCloseOutputStream stream =
                                    new ParcelFileDescriptor.AutoCloseOutputStream(write)) {
                                if (!TvNativeSearchPage.canRun(
                                        until, android.os.SystemClock.elapsedRealtime()))
                                    return null;
                                long remainingMs = until - android.os.SystemClock.elapsedRealtime();
                                RequestScope scope = new RequestScope();
                                String raw =
                                        scope.call(
                                                () -> {
                                                    RequestScope.configureSearchBudget(
                                                            Math.max(1500L, remainingMs), true);
                                                    java.util.concurrent.Callable<String> search =
                                                            () ->
                                                                    source.search(
                                                                            data.getString("term"),
                                                                            data.getInt("page"));
                                                    return data.getBoolean("observeSearch")
                                                            ? TvNativeSearchPage.observed(
                                                                    stream, search)
                                                            : search.call();
                                                });
                                if (TvNativeSearchPage.canRun(
                                        until, android.os.SystemClock.elapsedRealtime()))
                                    TvNativeSearchPage.write(raw, stream);
                            } catch (Throwable err) {
                                evictWarmEngine(cacheKey, source);
                                if (err instanceof Exception) throw (Exception) err;
                                throw new IOException(err);
                            }
                            return null;
                        }) {
                    @Override
                    protected void done() {
                        pages.remove(owner, this);
                        try {
                            write.close();
                        } catch (IOException ignored) {
                        }
                    }
                };
        // Each bound client owns one page. Cancelling its work never calls into another plugin.
        if (pages.putIfAbsent(owner, task) != null) {
            task.cancel(false);
            return;
        }
        try {
            pageWorkers.execute(task);
        } catch (RejectedExecutionException busy) {
            task.cancel(false);
        }
    }

    private void search(Bundle b, int id, Messenger target) {
        try {
            reply(target, STARTED, id, null);
        } catch (RemoteException gone) {
            return;
        }
        SourceEngine source = null;
        Bundle result = new Bundle();
        try {
            Cms.Site site = unpack(b);
            source = open(site, b);
            String raw =
                    source instanceof CspEngine
                            ? ((CspEngine) source).checkSearch(TvSourceCheck.TERM)
                            : source.search(TvSourceCheck.TERM, 1);
            List<Cms.Video> videos = TvSourceCheck.parse(raw);
            result.putString(
                    "state",
                    (videos.isEmpty() ? TvSourceCheck.State.EMPTY : TvSourceCheck.State.HIT)
                            .name());
            result.putString(
                    "evidence",
                    videos.isEmpty() ? "native-empty-v1" : TvSourceCheck.evidence(videos));
        } catch (Exception | LinkageError error) {
            result.putString("state", TvSourceCheck.error(error).name());
        } finally {
            try {
                reply(target, RESULT, id, result);
            } catch (RemoteException ignored) {
            }
            if (source != null) source.close();
        }
    }

    @Override
    public void onDestroy() {
        for (FutureTask<Void> task : pages.values()) task.cancel(true);
        synchronized (warmEngines) {
            for (SourceEngine s : warmEngines.values()) {
                try {
                    s.close();
                } catch (Throwable ignored) {
                }
            }
            warmEngines.clear();
        }
        pageWorkers.shutdownNow();
        engine.shutdownNow();
        // A native plugin can ignore interruption. No other component lives in this private
        // process.
        super.onDestroy();
        android.os.Process.killProcess(android.os.Process.myPid());
    }
}
