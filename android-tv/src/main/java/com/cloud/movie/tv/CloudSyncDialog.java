package com.cloud.movie.tv;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.pilipala.source.WebdavBindCrypto;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.lang.ref.WeakReference;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * UI dialog and background coordinator for multi-device WebDAV cloud sync and LAN peer-to-peer
 * bidirectional sync ({@code marco-movie-sync} v2: watch history, favorites, and optional public
 * subscriptions).
 */
final class CloudSyncDialog {
    static final CloudSync.SyncRuntime RUNTIME = new CloudSync.SyncRuntime();
    private static final ExecutorService SYNC_EXEC = RUNTIME.syncExec;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final CloudSync.DelayScheduler MAIN_SCHEDULER =
            new CloudSync.DelayScheduler() {
                @Override
                public void postDelayed(Runnable task, long delayMs) {
                    MAIN.postDelayed(task, delayMs);
                }

                @Override
                public void removeCallbacks(Runnable task) {
                    MAIN.removeCallbacks(task);
                }
            };
    private static final AtomicBoolean IN_FLIGHT = new AtomicBoolean(false);
    private static WeakReference<AppDialog> activeDialogRef;
    private static WeakReference<MainActivity> activeDialogOwnerRef;
    private static WeakReference<MainActivity> lastExitPushActivityRef;

    static void cancel() {
        cancel(null);
    }

    static void cancel(MainActivity a) {
        RUNTIME.cancelOwned(a);
        if (activeDialogRef != null) {
            MainActivity dialogOwner =
                    activeDialogOwnerRef == null ? null : activeDialogOwnerRef.get();
            if (a == null || dialogOwner == null || dialogOwner == a) {
                AppDialog d = activeDialogRef.get();
                if (d != null) {
                    try {
                        d.dismiss();
                    } catch (Exception e) {
                        AppLog.w("CloudSync", "Failed to dismiss active CloudSyncDialog", e);
                    }
                }
                activeDialogRef = null;
                activeDialogOwnerRef = null;
            }
        }
    }

    private CloudSyncDialog() {}

    static boolean isConfigured(MainActivity a) {
        return false;
    }

    static boolean isAutoEnabled(MainActivity a) {
        return false;
    }

    static final String PREF_WEBDAV_SYNC_HISTORY = "webdav_sync_history";

    static boolean isSyncSubscriptionsEnabled(MainActivity a) {
        return false; // Subscriptions are owned by the website.
    }

    static boolean isSyncHistoryEnabled(MainActivity a) {
        return a == null || a.prefs == null || a.prefs.getBoolean(PREF_WEBDAV_SYNC_HISTORY, true);
    }

    static String statusSummary(MainActivity a) {
        return a != null && a.privateMode ? "隐私空间仅保存在本机" : "网站观影同步 · 局域网可单独使用";
    }

    /** Records a local watch-history deletion tombstone and schedules an auto-push. */
    static void onHistoryDeleted(final MainActivity a, final String itemKey) {
        scheduleAutoPush(a, true);
    }

    /** Records deletion tombstones for all collapsed cross-device sibling keys and schedules auto-push. */
    static void onHistoriesDeleted(final MainActivity a, final List<String> itemKeys) {
        scheduleAutoPush(a, true);
    }

    /** Records deletion tombstones for all cleared watch-history items and schedules auto-push. */
    static void onHistoryCleared(
            final MainActivity a, final List<WatchHistory.Entry> previousEntries) {
        scheduleAutoPush(a, true);
    }

    /** Records a local favorite addition/removal timestamp and schedules auto-push. */
    static void onFavoriteToggled(
            MainActivity a, String siteKey, String videoId, final boolean nowFavorited) {
        scheduleAutoPush(a, true);
    }

    /** Clears any prior deletion tombstone when a public subscription is imported or updated. */
    static void onSubscriptionSaved(MainActivity a, String origin, String raw) {
        // Subscriptions are owned by the website.
    }

    /** Records a subscription deletion tombstone so deleted subscriptions do not resurrect. */
    static void onSubscriptionDeleted(MainActivity a, final String subId) {
        // Subscriptions are owned by the website.
    }

    /** Dispatches explicit website library changes without starting WebDAV. */
    static void scheduleAutoPush(final MainActivity a, boolean immediate) {
        if (immediate && a != null && !a.privateMode && !a.isDestroyed() && !a.isFinishing()) {
            ViewingLibrary.flush(a);
        }
    }

    /**
     * Submits a final un-cancellable WebDAV push using Application Context when exiting an
     * Activity ({@code isFinishing} / {@code onDestroy}).
     */
    static synchronized void pushOnExit(MainActivity a) {
        // Website library persistence is handled by ViewingLibrary.
    }

    /** Silently pulls and merges cloud state shortly after app launch. */
    static void pullOnStartup(final MainActivity a) {
        // Website library startup is handled by ViewingLibrary.
    }

    /** Collects non-private subscriptions from {@link ConfigLibrary} and active config. */
    static List<CloudSync.SubscriptionItem> collectPublicSubscriptions(MainActivity a) {
        List<CloudSync.SubscriptionItem> out = new ArrayList<>();
        if (!isSyncSubscriptionsEnabled(a) || a == null || a.privateMode || a.configStore == null)
            return out;
        try {
            ConfigLibrary library = ConfigLibrary.forWebsiteClient(a.configStore.directory);
            if (a.config != null
                    && a.config.raw != null
                    && !a.config.raw.isEmpty()
                    && !ConfigLibrary.isLocalFileOrigin(a.configOrigin)
                    && !TvMultiSourceStore.isEffectiveRuntimeConfig(a.config, a.configOrigin)
                    && !SubscriptionManager.isMergedOrigin(a.configOrigin)) {
                try {
                    library.rememberIfAbsent(
                            a.config.raw,
                            a.configOrigin,
                            SourceController.configName(a.config),
                            a.prefs.getString(Prefs.SELECTED_SITE, ""));
                } catch (Exception e) {
                    AppLog.w("CloudSync", "rememberIfAbsent active config failed", e);
                }
            }
            String activeId = "";
            if (a.config != null && a.config.raw != null && !a.config.raw.isEmpty()) {
                try {
                    activeId = ConfigLibrary.identity(a.configOrigin, a.config.raw);
                } catch (Exception e) {
                    AppLog.w("CloudSync", "identity active config failed", e);
                }
            }
            TvMultiSourceStore.State switches =
                    a.multiSourceStore.ensureMigrated(
                            library,
                            a.config == null ? "" : a.config.raw,
                            a.configOrigin,
                            a.prefs.getString(Prefs.SELECTED_SITE, ""));
            String currentSelectedSite = a.prefs.getString(Prefs.SELECTED_SITE, "");
            for (ConfigLibrary.Entry entry : library.entries()) {
                if (ConfigLibrary.isLocalFileOrigin(entry.origin)) {
                    continue;
                }
                try {
                    String raw = library.raw(entry);
                    String sel =
                            entry.id.equals(activeId) && !currentSelectedSite.isEmpty()
                                    ? currentSelectedSite
                                    : entry.selected;
                    CloudSync.SubscriptionItem item =
                            subscriptionForSync(switches, entry, raw, sel);
                    if (item != null) out.add(item);
                } catch (Exception e) {
                    AppLog.w("CloudSync", "collectPublicSubscriptions entry failed", e);
                }
            }
        } catch (Exception e) {
            AppLog.w("CloudSync", "collectPublicSubscriptions failed", e);
        }
        return out;
    }

    private static CloudSync.SubscriptionItem subscriptionForSync(
            TvMultiSourceStore.State state, ConfigLibrary.Entry entry, String raw, String selected)
            throws Exception {
        TvMultiSourceStore.SubscriptionRecord record = state.findByLibraryEntryId(entry.id);
        if (record == null && !entry.origin.isEmpty()) record = state.findByOrigin(entry.origin);
        return CloudSync.SubscriptionItem.create(
                entry.name,
                entry.origin,
                raw,
                record == null || record.enabled,
                selected,
                record == null ? entry.updated : Math.max(entry.updated, record.lastUpdated));
    }

    private static List<CloudSync.SubscriptionItem> collectPublicSubscriptionsFromDisk(
            File filesDir, SharedPreferences prefs) {
        List<CloudSync.SubscriptionItem> out = new ArrayList<>();
        if (filesDir == null || prefs == null) return out;
        try {
            ConfigLibrary library = ConfigLibrary.forWebsiteClient(filesDir);
            TvMultiSourceStore.State switches = new TvMultiSourceStore(filesDir).readState();
            String currentSelectedSite = prefs.getString(Prefs.SELECTED_SITE, "");
            for (ConfigLibrary.Entry entry : library.entries()) {
                if (ConfigLibrary.isLocalFileOrigin(entry.origin)) {
                    continue;
                }
                try {
                    String raw = library.raw(entry);
                    String sel =
                            (entry.selected == null || entry.selected.isEmpty())
                                    ? currentSelectedSite
                                    : entry.selected;
                    CloudSync.SubscriptionItem item =
                            subscriptionForSync(switches, entry, raw, sel);
                    if (item != null) out.add(item);
                } catch (Exception e) {
                    AppLog.w("CloudSync", "collectPublicSubscriptionsFromDisk entry failed", e);
                }
            }
        } catch (Exception e) {
            AppLog.w("CloudSync", "collectPublicSubscriptionsFromDisk failed", e);
        }
        return out;
    }

    private static void persistMergedSubscriptionsToLibrary(
            File filesDir, List<CloudSync.SubscriptionItem> mergedSubs, String tombstonesJson)
            throws Exception {
        storeMergedSubscriptions(null, filesDir, mergedSubs, tombstonesJson);
    }

    private static void storeMergedSubscriptions(
            MainActivity a,
            File filesDir,
            List<CloudSync.SubscriptionItem> mergedSubs,
            String tombstonesJson)
            throws Exception {
        ConfigLibrary library = ConfigLibrary.forWebsiteClient(filesDir);
        TvMultiSourceStore store = new TvMultiSourceStore(filesDir);
        CloudSync.Tombstones tombs = CloudSync.Tombstones.read(tombstonesJson);
        Set<String> keepIds = new HashSet<>();
        for (CloudSync.SubscriptionItem sub : mergedSubs) {
            if (sub == null) continue;
            try {
                String raw = sub.rawContent;
                String origin = sub.url;
                if (raw.isEmpty() && a != null && Cms.isHttp(origin)) {
                    raw = SourceController.fetchImport(a, origin);
                    origin = SourceController.importOrigin(origin);
                }
                if (raw.isEmpty()) continue;
                String id = ConfigLibrary.identity(origin, raw);
                keepIds.add(id);
                TvMultiSourceStore.SubscriptionRecord current =
                        store.readState().findByLibraryEntryId(id);
                if (current != null && current.lastUpdated > sub.updatedAt) continue;
                Cms.Config parsed = Cms.parseConfig(raw, origin);
                String name =
                        sub.name.isEmpty() || "我的订阅".equals(sub.name) || "备份订阅".equals(sub.name)
                                ? SourceController.configName(parsed)
                                : sub.name;
                ConfigLibrary.Entry saved =
                        library.remember(raw, origin, name, sub.selectedSiteKey, sub.updatedAt);
                store.applySyncedSubscription(saved, sub.enabled, sub.updatedAt);
            } catch (Exception failure) {
                AppLog.w("CloudSync", "Could not apply synced subscription", failure);
            }
        }
        for (ConfigLibrary.Entry existing : library.entries()) {
            if (ConfigLibrary.isLocalFileOrigin(existing.origin) || keepIds.contains(existing.id))
                continue;
            TvMultiSourceStore.SubscriptionRecord record =
                    store.readState().findByLibraryEntryId(existing.id);
            long updated =
                    record == null
                            ? existing.updated
                            : Math.max(record.lastUpdated, existing.updated);
            if (tombs.get("sub:" + existing.id) >= updated) {
                if (record == null) library.remove(existing.id);
                else store.deleteSubscription(library, record.id);
            }
        }
    }

    private static boolean applyMergedSubscriptions(
            MainActivity a, List<CloudSync.SubscriptionItem> mergedSubs, String tombstonesJson)
            throws Exception {
        if (!isSyncSubscriptionsEnabled(a)
                || a == null
                || a.privateMode
                || a.configStore == null
                || mergedSubs == null) return false;
        File dir = a.configStore.directory;
        long previousRevision = a.multiSourceStore.currentRevision();
        storeMergedSubscriptions(a, dir, mergedSubs, tombstonesJson);
        if (previousRevision == a.multiSourceStore.currentRevision()
                && TvMultiSourceStore.isEffectiveRuntimeConfig(a.config, a.configOrigin))
            return true;
        TvMultiSourceStore.EffectiveBuild built =
                a.multiSourceStore.buildEffectiveConfig(
                        ConfigLibrary.forWebsiteClient(dir),
                        a.prefs.getString(Prefs.PREFERRED_SITE, ""),
                        (cfg, site) -> SourceController.available(a, cfg, site));
        runOnMainSync(
                a,
                () -> {
                    if (a.privateMode || a.isFinishing() || a.isDestroyed()) return;
                    a.deferBackgroundHomeAction(
                            "cloud_sync_subs",
                            () -> {
                                if (!a.privateMode && !a.isFinishing() && !a.isDestroyed())
                                    a.applyMultiSourceEffectiveBuild(built, false, 0, 0, "");
                            });
                });
        return true;
    }

    private static CloudSync.LocalStore buildPrefsStore(final SharedPreferences prefs) {
        return new CloudSync.LocalStore() {
            @Override
            public String readHistoryJson() {
                return prefs.getString(Prefs.WATCH_HISTORY, "[]");
            }

            @Override
            public String readFavoritesJson() {
                return prefs.getString(Prefs.FAVORITES, "[]");
            }

            @Override
            public String readTombstonesJson() {
                return prefs.getString(Prefs.SYNC_TOMBSTONES, "");
            }

            @Override
            public void writeMerged(
                    String historyJson,
                    String favoritesJson,
                    String tombstonesJson,
                    CloudSync.MergeResult result) {
                synchronized (WatchHistory.PERSISTENCE_LOCK) {
                    boolean isHistCorrupt =
                            WatchHistory.isCorrupted()
                                    || prefs.getBoolean(WatchHistory.CORRUPTED_PREF, false);
                    SharedPreferences.Editor ed = prefs.edit();
                    if (!isHistCorrupt) {
                        WatchHistory.overwrite(
                                historyJson,
                                (json, corrupted) ->
                                        ed.putString(Prefs.WATCH_HISTORY, json)
                                                .putBoolean(
                                                        WatchHistory.CORRUPTED_PREF, corrupted));
                    }
                    ed.putString(Prefs.FAVORITES, favoritesJson)
                            .putString(Prefs.SYNC_TOMBSTONES, tombstonesJson)
                            .apply();
                }
            }
        };
    }

    private static void runOnMainSync(MainActivity a, Runnable task) throws java.io.IOException {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            task.run();
            return;
        }
        CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<Throwable> mainError = new AtomicReference<>();
        a.ui.post(
                () -> {
                    try {
                        task.run();
                    } catch (Throwable t) {
                        mainError.set(t);
                    } finally {
                        latch.countDown();
                    }
                });
        try {
            if (!latch.await(15, TimeUnit.SECONDS)) {
                throw new java.io.IOException("主线程同步超时 (15s)");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new java.io.IOException("主线程同步中断", e);
        }
        if (mainError.get() != null) {
            throw new java.io.IOException(
                    "主线程执行失败: " + mainError.get().getMessage(), mainError.get());
        }
    }

    private static CloudSync.MergeResult mergeAndPersistLocal(
            final MainActivity a, final String remoteJson, final long now) throws Exception {
        final boolean[] syncFlags = new boolean[] {true, true};
        runOnMainSync(
                a,
                () -> {
                    syncFlags[0] = isSyncSubscriptionsEnabled(a);
                    syncFlags[1] = isSyncHistoryEnabled(a);
                });
        final boolean syncSubs = syncFlags[0];
        final boolean syncHist = syncFlags[1];
        final SharedPreferences prefs =
                TvScopedLibrary.forLan(a, a.getSharedPreferences(Prefs.FILE, 0));
        CloudSync.MergeResult res = null;
        final int maxSubEpochRetries = syncSubs ? 3 : 0;
        for (int attempt = 0; attempt <= maxSubEpochRetries; attempt++) {
            long epochBeforeCollect = WatchHistory.restoreEpoch();
            final List<CloudSync.SubscriptionItem> localSubs =
                    syncSubs ? collectPublicSubscriptions(a) : null;
            CloudSync.MergeResult candidate =
                    CloudSync.mergeSerial(
                            WatchHistory.STORAGE_EXECUTOR,
                            buildPrefsStore(prefs),
                            localSubs,
                            syncSubs,
                            syncHist,
                            remoteJson,
                            now);
            if (!syncSubs || WatchHistory.restoreEpoch() == epochBeforeCollect) {
                res = candidate;
                break;
            }
            if (attempt == maxSubEpochRetries) {
                throw new java.io.IOException("本地配置刚被备份还原更新，已取消过期云同步合并");
            }
        }
        if (res == null) {
            throw new java.io.IOException("云同步合并结果为空");
        }

        if (syncSubs && res.subscriptions != null && !a.isDestroyed() && !a.isFinishing()) {
            applyMergedSubscriptions(a, res.subscriptions, res.tombstonesJson);
        }
        return res;
    }

    private static String exportCurrentPayload(final MainActivity a, final long now)
            throws Exception {
        final boolean[] syncFlags = new boolean[] {true, true};
        runOnMainSync(
                a,
                () -> {
                    syncFlags[0] = isSyncSubscriptionsEnabled(a);
                    syncFlags[1] = isSyncHistoryEnabled(a);
                });
        final boolean syncSubs = syncFlags[0];
        final boolean syncHist = syncFlags[1];
        final List<CloudSync.SubscriptionItem> localSubs =
                syncSubs ? collectPublicSubscriptions(a) : null;
        final SharedPreferences prefs =
                TvScopedLibrary.forLan(a, a.getSharedPreferences(Prefs.FILE, 0));
        final String[] snap =
                WatchHistory.callOnStorageExecutor(
                        () ->
                                new String[] {
                                    syncHist ? prefs.getString(Prefs.WATCH_HISTORY, "[]") : "[]",
                                    syncHist ? prefs.getString(Prefs.FAVORITES, "[]") : "[]",
                                    syncHist ? prefs.getString(Prefs.SYNC_TOMBSTONES, "") : ""
                                });
        return CloudSync.exportPayload(snap[0], snap[1], snap[2], localSubs, syncSubs, now);
    }

    /** Sync handler mounted onto {@link ConfigTransferServer} for LAN peer-to-peer sync. */
    static ConfigTransferServer.SyncHandler lanSyncHandler(final MainActivity a) {
        return remotePayloadJson -> {
            if (a.privateMode) {
                throw new IllegalStateException("隐私空间不允许局域网同步");
            }
            long now = System.currentTimeMillis();
            if (remotePayloadJson == null) {
                return exportCurrentPayload(a, now);
            }
            CloudSync.MergeResult merged = mergeAndPersistLocal(a, remotePayloadJson, now);
            final String summary = formatCounts("局域网已合并", merged, isSyncSubscriptionsEnabled(a));
            a.ui.post(
                    () -> {
                        a.prefs
                                .edit()
                                .putLong(Prefs.SYNC_LAST_TIME, now)
                                .putString(Prefs.SYNC_LAST_STATUS, summary)
                                .apply();
                        if (!a.isFinishing()) {
                            a.toast(summary);
                            if (a.current != null && a.current.home && a.player == null) {
                                a.refresh();
                            }
                        }
                    });
            return merged.payloadJson;
        };
    }

    static ConfigTransferServer.BindHandler lanBindHandler(
            final MainActivity a, final Runnable onBound) {
        return (method, bindKey, requestBody) -> {
            throw new IOException("WebDAV 绑定已停用");
        };
    }

    private static boolean isValidHttpUrl(String rawUrl) {
        if (rawUrl == null) return false;
        String trimmed = rawUrl.trim();
        if (trimmed.isEmpty()) return false;
        try {
            URI uri = URI.create(trimmed);
            String scheme = uri.getScheme();
            return ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    && uri.getHost() != null
                    && !uri.getHost().trim().isEmpty();
        } catch (Exception ignored) {
            return false;
        }
    }

    private static void applyBoundWebdavPrefs(
            MainActivity a,
            Context appCtx,
            String url,
            String user,
            String pass,
            boolean auto,
            boolean syncSubs,
            boolean syncHist) {
        RUNTIME.tracker.resetBackoff();
        a.prefs
                .edit()
                .putString(Prefs.WEBDAV_URL, url)
                .putString(Prefs.WEBDAV_USER, user)
                .putBoolean(Prefs.WEBDAV_AUTO, auto)
                .putBoolean(Prefs.WEBDAV_SYNC_SUBS, syncSubs)
                .putBoolean(PREF_WEBDAV_SYNC_HISTORY, syncHist)
                .apply();
        final String safePass = pass == null ? "" : pass;
        SYNC_EXEC.execute(
                () -> {
                    SecureStorage.setWebdavPass(appCtx, safePass);
                    SecureStorage.consumeReenterPasswordRequired(appCtx);
                });
    }

    private static String exchangeLanBindHttp(String url, String method, String jsonBody)
            throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(8000);
        conn.setUseCaches(false);
        conn.setRequestMethod(method);
        conn.setRequestProperty("User-Agent", "MarcoMovie-Sync/2.0");
        conn.setRequestProperty("Accept", "application/json");
        try {
            if ("POST".equals(method)) {
                byte[] bytes = (jsonBody == null ? "" : jsonBody).getBytes(StandardCharsets.UTF_8);
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(bytes.length);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(bytes);
                }
            }
            int code = conn.getResponseCode();
            if (code == 410) {
                throw new IOException("对方设备的二维码会话已过期，请刷新后重试");
            }
            if (code < 200 || code >= 300) {
                throw new IOException("WebDAV 绑定请求失败 (HTTP " + code + ")");
            }
            try (InputStream in = conn.getInputStream();
                    ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (bos.size() + n > 65536) {
                        throw new IOException("绑定响应超出大小限制");
                    }
                    bos.write(buf, 0, n);
                }
                return new String(bos.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            conn.disconnect();
        }
    }

    static void runLanWebdavBindAndSync(
            final MainActivity a, final String rawInput, final Runnable onComplete) {
        if (WebdavBindCrypto.parseBindQrInput(rawInput) != null) {
            if (a != null) a.toast("WebDAV 绑定已停用");
            return;
        }
        runLanPeerSync(a, rawInput, onComplete);
    }

    private static String formatCounts(
            String prefix, CloudSync.MergeResult r, boolean includeSubs) {
        String base = prefix + " · 历史 " + r.historyCount + " / 收藏 " + r.favoriteCount;
        return includeSubs ? base + " / 订阅 " + r.subscriptionCount : base;
    }

    static void runWebdavSync(
            final MainActivity a, final boolean silent, final Runnable onComplete) {
        if (!silent && a != null) a.toast("WebDAV 同步已停用");
        if (onComplete != null) onComplete.run();
    }

    static void runLanPeerSync(
            final MainActivity a, final String peerInput, final Runnable onComplete) {
        if (a == null || a.privateMode) {
            if (a != null && a.privateMode) a.toast("隐私空间数据不参与局域网同步");
            return;
        }
        if (!IN_FLIGHT.compareAndSet(false, true)) {
            a.toast("正在同步中，请稍候…");
            return;
        }
        final boolean syncSubs = isSyncSubscriptionsEnabled(a);
        a.toast("正在连接局域网设备双向同步…");
        SYNC_EXEC.execute(
                () -> {
                    try {
                        final long now = System.currentTimeMillis();
                        final CloudSync.MergeResult r =
                                CloudSync.syncLanPeer(
                                        peerInput,
                                        new CloudSync.LanPeerCallback() {
                                            @Override
                                            public String exportLocalPayload() throws Exception {
                                                return exportCurrentPayload(a, now);
                                            }

                                            @Override
                                            public CloudSync.MergeResult applyMergedPayload(
                                                    String remoteMergedPayloadJson)
                                                    throws Exception {
                                                return mergeAndPersistLocal(
                                                        a, remoteMergedPayloadJson, now);
                                            }
                                        });
                        final String okSummary = formatCounts("局域网同步成功", r, syncSubs);
                        a.ui.post(
                                () -> {
                                    a.prefs
                                            .edit()
                                            .putLong(Prefs.SYNC_LAST_TIME, now)
                                            .putString(Prefs.SYNC_LAST_STATUS, okSummary)
                                            .apply();
                                    if (!a.isFinishing()) {
                                        a.toast(okSummary);
                                        if (onComplete != null) onComplete.run();
                                    }
                                });
                    } catch (Exception e) {
                        AppLog.w("CloudSync", "LAN sync failed", e);
                        final String errMsg =
                                e.getMessage() == null
                                        ? e.getClass().getSimpleName()
                                        : e.getMessage();
                        a.ui.post(
                                () -> {
                                    if (!a.isFinishing()) {
                                        a.notice("局域网同步未完成：" + errMsg);
                                    }
                                });
                    } finally {
                        IN_FLIGHT.set(false);
                    }
                });
    }

    /** Opens the Multi-Device Cloud & LAN Sync configuration dialog. */
    static void show(final MainActivity a, final Runnable onUpdated) {
        if (a == null || a.isDestroyed() || a.isFinishing()) return;
        if (a.privateMode) {
            a.toast("隐私空间数据仅保存在本机");
            return;
        }
        ViewingLibrary.show(a, onUpdated);
    }

    static void showLanConnectDialog(final MainActivity a, final Runnable onUpdated) {
        LinearLayout panel = a.vertical();
        panel.setPadding(a.dp(6), a.dp(6), a.dp(6), a.dp(4));

        TextView tip =
                a.text(
                        a.isTvDevice()
                                ? "在另一台设备打开「局域网同步 → 本机局域网接收码」，点击输入框右侧二维码图标即可用手机扫码发送对方地址："
                                : "在另一台设备打开「局域网同步 → 本机局域网接收码」（或电视「手机扫码配置」），将该设备上显示的局域网地址输入或粘贴到下方：",
                        13,
                        MainActivity.MUTED);
        tip.setLineSpacing(a.dp(3), 1f);
        panel.addView(tip);
        a.gap(panel, 10);

        final EditText peerInput = styledInput(a, "http://…/configure/…", "", false);
        peerInput.setTag("lan-sync-peer-input");
        panel.addView(
                TvQrInputHelper.wrap(a, peerInput, "对方局域网同步地址"),
                new LinearLayout.LayoutParams(-1, -2));

        if (!a.isTvDevice()) {
            a.gap(panel, 8);
            TextView pasteBtn = a.text("从剪贴板粘贴对方局域网地址", 13, Color.WHITE);
            pasteBtn.setTypeface(null, Typeface.BOLD);
            pasteBtn.setGravity(Gravity.CENTER);
            pasteBtn.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
            pasteBtn.setBackground(a.bg(0xff1e2623, 999));
            MobileDetailScreen.bindTouchFeedback(pasteBtn);
            pasteBtn.setOnClickListener(
                    v -> {
                        ClipboardManager cm =
                                (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null && cm.hasPrimaryClip()) {
                            ClipData clip = cm.getPrimaryClip();
                            if (clip != null
                                    && clip.getItemCount() > 0
                                    && clip.getItemAt(0).getText() != null) {
                                String txt = clip.getItemAt(0).getText().toString().trim();
                                peerInput.setText(txt);
                                peerInput.setSelection(txt.length());
                            }
                        }
                    });
            panel.addView(pasteBtn, new LinearLayout.LayoutParams(-1, -2));
        }

        AppDialog lanDialog =
                new AppDialog.Builder(a)
                        .setTitle("连接局域网其他设备")
                        .setView(panel)
                        .setNegativeButton("取消", null)
                        .setPositiveButton(
                                "立即双向同步",
                                (d, w) -> {
                                    String raw = peerInput.getText().toString().trim();
                                    if (raw.isEmpty()) {
                                        a.toast("请输入对方设备的局域网同步地址");
                                        return;
                                    }
                                    runLanWebdavBindAndSync(
                                            a,
                                            raw,
                                            () -> {
                                                if (onUpdated != null) onUpdated.run();
                                                else a.refresh();
                                            });
                                })
                        .create();
        activeDialogRef = new WeakReference<>(lanDialog);
        activeDialogOwnerRef = new WeakReference<>(a);
        lanDialog.show();
    }

    private static void saveToggleOnly(MainActivity a, boolean autoSync, boolean syncSubs) {
        a.prefs
                .edit()
                .putBoolean(Prefs.WEBDAV_AUTO, autoSync)
                .putBoolean(Prefs.WEBDAV_SYNC_SUBS, syncSubs)
                .apply();
    }

    static boolean isCleartextHttpWithPassword(String url, String password) {
        return url != null
                && url.trim().toLowerCase(Locale.ROOT).startsWith("http://")
                && password != null
                && !password.isEmpty();
    }

    private static void confirmCleartextHttpWarning(MainActivity a, Runnable onConfirm) {
        new AppDialog.Builder(a)
                .setTitle("明文传输风险提示")
                .setMessage(
                        "您配置的 WebDAV 服务使用未加密的 HTTP 协议（http://），账号与应用密码将以明文在网络中传输，可能存在凭据泄露风险。建议使用 HTTPS 协议。\n\n是否确认继续保存？")
                .setPositiveButton("继续保存", (dialog, which) -> onConfirm.run())
                .setNegativeButton("取消", null)
                .show();
    }

    private static void saveWebdavPrefs(
            MainActivity a,
            EditText urlInput,
            EditText userInput,
            EditText passInput,
            boolean shouldPersistPass,
            boolean notifyReauth,
            boolean autoSync,
            boolean syncSubs) {
        final String pass = passInput.getText().toString();
        RUNTIME.tracker.resetBackoff();
        a.prefs
                .edit()
                .putString(Prefs.WEBDAV_URL, urlInput.getText().toString().trim())
                .putString(Prefs.WEBDAV_USER, userInput.getText().toString().trim())
                .putBoolean(Prefs.WEBDAV_AUTO, autoSync)
                .putBoolean(Prefs.WEBDAV_SYNC_SUBS, syncSubs)
                .apply();
        if (shouldPersistPass) {
            final Context appCtx =
                    a.getApplicationContext() != null ? a.getApplicationContext() : a;
            final WeakReference<MainActivity> weakAct = new WeakReference<>(a);
            SYNC_EXEC.execute(
                    () -> {
                        SecureStorage.setWebdavPass(appCtx, pass);
                        if (notifyReauth && SecureStorage.consumeReenterPasswordRequired(appCtx)) {
                            MainActivity cur = weakAct.get();
                            if (cur != null && !cur.isDestroyed() && !cur.isFinishing()) {
                                cur.ui.post(
                                        () -> {
                                            if (!cur.isDestroyed() && !cur.isFinishing()) {
                                                cur.notice(SecureStorage.REENTER_PASSWORD_MESSAGE);
                                            }
                                        });
                            }
                        }
                    });
        }
    }

    private static EditText styledInput(
            MainActivity a, String hint, String value, boolean password) {
        EditText input = new EditText(a);
        input.setHint(hint);
        input.setHintTextColor(0xff6b7280);
        input.setTextColor(MainActivity.WHITE);
        input.setTextSize(13.5f);
        input.setSingleLine(true);
        if (password) {
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        } else {
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        }
        input.setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(10));
        input.setBackground(a.bg(0xff1e2428, 10));
        if (value != null && !value.isEmpty()) {
            input.setText(value);
            input.setSelection(value.length());
        }
        return input;
    }

    private static final class ViewSpacer {
        static void add(MainActivity a, LinearLayout row, int dpWidth) {
            android.view.View v = new android.view.View(a);
            row.addView(v, new LinearLayout.LayoutParams(a.dp(dpWidth), 1));
        }
    }

    private interface ToggleListener {
        void onChanged(boolean checked);
    }

    private static final class TvToggleRow {
        final LinearLayout row;
        final TextView titleTv;
        final TextView statePill;
        boolean checked;

        TvToggleRow(
                final MainActivity a,
                String title,
                String tag,
                boolean initialChecked,
                final ToggleListener listener) {
            this.checked = initialChecked;
            this.row = a.row();
            this.row.setTag(tag);
            this.row.setGravity(Gravity.CENTER_VERTICAL);
            this.row.setPadding(a.dp(12), a.dp(9), a.dp(12), a.dp(9));
            this.row.setFocusable(true);
            this.row.setFocusableInTouchMode(false);
            this.row.setClickable(true);
            UiCompat.setDefaultFocusHighlightEnabled(this.row, false);

            this.titleTv = a.text(title, 12.8f, MainActivity.WHITE);
            this.titleTv.setMaxLines(2);
            this.titleTv.setEllipsize(TextUtils.TruncateAt.END);
            this.titleTv.setLineSpacing(a.dp(2), 1f);
            this.row.addView(this.titleTv, new LinearLayout.LayoutParams(0, -2, 1f));

            this.statePill = a.text("", 12f, MainActivity.WHITE);
            this.statePill.setTypeface(null, Typeface.BOLD);
            this.statePill.setSingleLine(true);
            this.statePill.setPadding(a.dp(10), a.dp(4), a.dp(10), a.dp(4));
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-2, -2);
            plp.leftMargin = a.dp(10);
            this.row.addView(this.statePill, plp);

            applyVisual(a, this.row.hasFocus());
            this.row.setOnFocusChangeListener((v, f) -> applyVisual(a, f));
            this.row.setOnClickListener(
                    v -> {
                        this.checked = !this.checked;
                        applyVisual(a, this.row.hasFocus());
                        if (listener != null) listener.onChanged(this.checked);
                    });
        }

        private void applyVisual(MainActivity a, boolean focused) {
            this.row.setBackground(
                    TvV17Surface.rounded(
                            focused ? MainActivity.WHITE : 0x18ffffff,
                            a.dp(12),
                            focused ? 0xffffffff : 0x26ffffff,
                            Math.max(1, a.dp(focused ? 1.5f : 1f))));
            this.row.setScaleX(focused && !a.reduced ? 1.012f : 1f);
            this.row.setScaleY(focused && !a.reduced ? 1.012f : 1f);
            this.titleTv.setTextColor(focused ? MainActivity.DARK : MainActivity.WHITE);
            this.statePill.setText(this.checked ? "已开启" : "已关闭");
            if (focused) {
                this.statePill.setBackground(
                        TvV17Surface.rounded(
                                this.checked ? 0x2216a34a : 0x1f000000,
                                a.dp(999),
                                this.checked ? 0x5516a34a : 0x33000000,
                                1));
                this.statePill.setTextColor(this.checked ? 0xff15803d : MainActivity.DARK);
            } else if (this.checked) {
                this.statePill.setBackground(
                        TvV17Surface.rounded(0x3330d158, a.dp(999), 0x7330d158, 1));
                this.statePill.setTextColor(0xff4ade80);
            } else {
                this.statePill.setBackground(
                        TvV17Surface.rounded(0xa63a3a42, a.dp(999), 0x28ffffff, 1));
                this.statePill.setTextColor(0xd9f5f5f7);
            }
        }
    }
}
