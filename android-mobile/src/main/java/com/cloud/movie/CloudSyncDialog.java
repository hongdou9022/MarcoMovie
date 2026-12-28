package com.cloud.movie;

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
import android.text.TextWatcher;
import android.view.Gravity;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.cloud.movie.sync.LanLibrary;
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
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
    private static volatile Handler mainHandler;

    private static Handler mainHandler() {
        Handler h = mainHandler;
        if (h == null) {
            h = new Handler(Looper.getMainLooper());
            mainHandler = h;
        }
        return h;
    }

    private static final CloudSync.DelayScheduler MAIN_SCHEDULER =
            new CloudSync.DelayScheduler() {
                @Override
                public void postDelayed(Runnable task, long delayMs) {
                    mainHandler().postDelayed(task, delayMs);
                }

                @Override
                public void removeCallbacks(Runnable task) {
                    mainHandler().removeCallbacks(task);
                }
            };

    interface BooleanCallback {
        void onResult(boolean value);
    }

    interface SyncResultListener {
        void onDone(boolean ok, String summaryOrError);
    }

    private static final AtomicBoolean IN_FLIGHT = new AtomicBoolean(false);
    private static final AtomicBoolean PENDING_RESYNC = new AtomicBoolean(false);
    private static final List<Runnable> PENDING_COMPLETE_CALLBACKS =
            Collections.synchronizedList(new ArrayList<>());
    private static final List<SyncResultListener> PENDING_RESULT_LISTENERS =
            Collections.synchronizedList(new ArrayList<>());
    private static final ExecutorService CRED_EXEC =
            java.util.concurrent.Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "cloud-sync-cred");
                        t.setDaemon(true);
                        return t;
                    });
    private static WeakReference<android.app.Dialog> activeDialogRef;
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
                android.app.Dialog d = activeDialogRef.get();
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

    static String compactSettingsBadge(MainActivity a) {
        return a != null && a.privateMode ? "隐私空间" : "网站观影同步";
    }

    // Only public legacy rows participate in peer snapshots. The website editor
    // already records its own account-scoped events in the same preference edit.
    private static void recordLanHistory(
            SharedPreferences prefs,
            SharedPreferences.Editor edit,
            List<WatchHistory.Entry> previous,
            Set<String> removed,
            long when) {
        CloudSync.Tombstones stamps = null;
        for (WatchHistory.Entry entry : previous) {
            if (!LanLibrary.publicKey(entry.site)) continue;
            String key = entry.key();
            if (removed != null && !removed.contains(key)) continue;
            if (stamps == null)
                stamps = CloudSync.Tombstones.read(prefs.getString(Prefs.SYNC_TOMBSTONES, ""));
            stamps.putMax("hist:" + key, Math.max(when, entry.updated));
        }
        if (stamps != null) edit.putString(Prefs.SYNC_TOMBSTONES, stamps.json());
    }

    private static void recordLanFavorite(
            SharedPreferences prefs,
            SharedPreferences.Editor edit,
            String site,
            String id,
            boolean selected,
            long when) {
        if (!LanLibrary.publicKey(site)) return;
        String previous = prefs.getString(Prefs.SYNC_TOMBSTONES, "");
        edit.putString(
                Prefs.SYNC_TOMBSTONES,
                CloudSync.Tombstones.recordFavoriteToggle(
                        previous, site + "\n" + id, selected, when));
    }

    /**
     * Atomically removes one watch-history item and records its {@code hist:} tombstone in a single
     * {@link WatchHistory#STORAGE_EXECUTOR} step so {@link CloudSync#mergeSerial} can never
     * interleave and resurrect the deleted item.
     */
    static boolean removeHistoryWithTombstoneSync(
            SharedPreferences prefs, boolean privateMode, String itemKey, long deletedAt) {
        if (itemKey == null || itemKey.isEmpty()) return false;
        return removeHistoriesWithTombstoneSync(
                prefs, privateMode, Collections.singletonList(itemKey), deletedAt);
    }

    static boolean removeHistoriesWithTombstoneSync(
            SharedPreferences prefs,
            boolean privateMode,
            Collection<String> itemKeys,
            long deletedAt) {
        if (prefs == null || itemKeys == null || itemKeys.isEmpty()) return false;
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        for (String key : itemKeys) if (key != null && !key.isEmpty()) keys.add(key);
        if (keys.isEmpty()) return false;
        String previous = prefs.getString(Prefs.WATCH_HISTORY, "[]");
        String next = WatchHistory.removeAll(previous, keys);
        if (next == null || WatchHistory.isCorrupted()) throw new IllegalStateException("无法保存历史记录");
        SharedPreferences.Editor edit = prefs.edit().putString(Prefs.WATCH_HISTORY, next);
        if (!privateMode)
            recordLanHistory(prefs, edit, WatchHistory.read(previous), keys, deletedAt);
        if (!WorkerPreferences.persist(edit)) throw new IllegalStateException("无法保存历史记录");
        WatchHistory.bumpRevision();
        return true;
    }

    static void removeHistoryWithTombstone(
            final MainActivity a, final String itemKey, final Runnable onUiComplete) {
        if (itemKey == null || itemKey.isEmpty()) {
            if (onUiComplete != null) mainHandler().post(onUiComplete);
            return;
        }
        removeHistoriesWithTombstone(a, Collections.singletonList(itemKey), onUiComplete);
    }

    static void removeHistoriesWithTombstone(
            final MainActivity a, final Collection<String> itemKeys, final Runnable onUiComplete) {
        if (a == null || a.prefs == null || itemKeys == null || itemKeys.isEmpty()) {
            if (onUiComplete != null) mainHandler().post(onUiComplete);
            return;
        }
        final List<String> snapshotKeys = new ArrayList<>(itemKeys);
        final SharedPreferences prefs = a.prefs;
        final boolean isPrivate = a.privateMode;
        final long deletedAt = System.currentTimeMillis();
        WatchHistory.STORAGE_EXECUTOR.execute(
                () -> {
                    if (a.prefs != prefs) return;
                    try {
                        removeHistoriesWithTombstoneSync(prefs, isPrivate, snapshotKeys, deletedAt);
                    } catch (Exception e) {
                        AppLog.w("CloudSync", "Atomic history remove with tombstone failed", e);
                        mainHandler()
                                .post(
                                        () -> {
                                            if (!a.isFinishing()
                                                    && !a.isDestroyed()
                                                    && a.prefs == prefs)
                                                a.toast("历史记录未能写入存储，请检查剩余空间后重试");
                                        });
                        return;
                    }
                    mainHandler()
                            .post(
                                    () -> {
                                        if (a.prefs != prefs) return;
                                        if (onUiComplete != null
                                                && !a.isFinishing()
                                                && !a.isDestroyed()) {
                                            onUiComplete.run();
                                        }
                                        if (!isPrivate) {
                                            scheduleAutoPush(a, true);
                                        }
                                    });
                });
    }

    /**
     * Atomically clears all local watch history and records {@code hist:} tombstones for every
     * cleared item in one {@link WatchHistory#STORAGE_EXECUTOR} step.
     */
    static int clearHistoryWithTombstoneSync(
            SharedPreferences prefs, boolean privateMode, long clearedAt) {
        if (prefs == null) return 0;
        List<WatchHistory.Entry> previous =
                WatchHistory.read(prefs.getString(Prefs.WATCH_HISTORY, "[]"));
        int count = previous.size();
        SharedPreferences.Editor edit =
                prefs.edit()
                        .putString(Prefs.WATCH_HISTORY, "[]")
                        .putBoolean(WatchHistory.CORRUPTED_PREF, false);
        if (!privateMode) recordLanHistory(prefs, edit, previous, null, clearedAt);
        if (!WorkerPreferences.persist(edit)) throw new IllegalStateException("无法清除历史记录");
        WatchHistory.setCorrupted(false);
        WatchHistory.bumpRevision();
        return count;
    }

    static void clearHistoryWithTombstone(final MainActivity a, final Runnable onUiComplete) {
        if (a == null || a.prefs == null) {
            if (onUiComplete != null) mainHandler().post(onUiComplete);
            return;
        }
        final SharedPreferences prefs = a.prefs;
        final boolean isPrivate = a.privateMode;
        final long clearedAt = System.currentTimeMillis();
        WatchHistory.STORAGE_EXECUTOR.execute(
                () -> {
                    int clearedCount = 0;
                    if (a.prefs != prefs) return;
                    try {
                        clearedCount = clearHistoryWithTombstoneSync(prefs, isPrivate, clearedAt);
                    } catch (Exception e) {
                        AppLog.w("CloudSync", "Atomic history clear with tombstones failed", e);
                        mainHandler()
                                .post(
                                        () -> {
                                            if (!a.isFinishing()
                                                    && !a.isDestroyed()
                                                    && a.prefs == prefs)
                                                a.toast("历史记录未能写入存储，请检查剩余空间后重试");
                                        });
                        return;
                    }
                    final boolean shouldPush = !isPrivate && clearedCount > 0;
                    mainHandler()
                            .post(
                                    () -> {
                                        if (a.prefs != prefs) return;
                                        if (onUiComplete != null
                                                && !a.isFinishing()
                                                && !a.isDestroyed()) {
                                            onUiComplete.run();
                                        }
                                        if (shouldPush) {
                                            scheduleAutoPush(a, true);
                                        }
                                    });
                });
    }

    /**
     * Atomically toggles a favorite and persists its {@code add:} / {@code fav:} tombstone in one
     * {@link WatchHistory#STORAGE_EXECUTOR} step before scheduling auto-push.
     */
    static boolean toggleFavoriteWithTombstoneSync(
            SharedPreferences prefs,
            boolean privateMode,
            String siteKey,
            Cms.Video video,
            long now,
            MobileScopedLibrary.FavoriteGuard guard) {
        if (prefs == null
                || siteKey == null
                || siteKey.isEmpty()
                || video == null
                || video.id == null
                || video.id.isEmpty()) return false;
        synchronized (MobileScopedLibrary.writeLock(prefs)) {
            if (guard != null && !guard.current()) throw new IllegalStateException();
            String current = prefs.getString(Prefs.FAVORITES, "[]");
            boolean selected = !Favorites.contains(current, siteKey, video.id);
            if (selected && Favorites.keys(current).size() >= Favorites.LIMIT)
                throw new FavoriteFull();
            String next = Favorites.toggle(current, siteKey, video);
            if (current.equals(next)) throw new IllegalStateException();
            SharedPreferences.Editor edit =
                    prefs instanceof MobileScopedLibrary
                            ? ((MobileScopedLibrary) prefs).favoriteEdit(guard)
                            : new MobileScopedLibrary.FavoriteWrite(prefs, prefs.edit(), guard);
            edit.putString(Prefs.FAVORITES, next);
            if (!privateMode && !PersonalNetdiskLibrary.isPersonalCloudSiteKey(siteKey)) {
                recordLanFavorite(prefs, edit, siteKey, video.id, selected, now);
            }
            if (!WorkerPreferences.persist(edit)
                    || selected
                            != Favorites.contains(
                                    prefs.getString(Prefs.FAVORITES, "[]"), siteKey, video.id)) {
                throw new IllegalStateException();
            }
            // A short visit can return to a cached list without a history change or a new
            // projection.
            if (!privateMode) ViewingLibrary.favoritesRevision++;
            return selected;
        }
    }

    static boolean toggleFavoriteWithTombstoneSync(
            SharedPreferences prefs,
            boolean privateMode,
            String siteKey,
            Cms.Video video,
            long now) {
        return toggleFavoriteWithTombstoneSync(prefs, privateMode, siteKey, video, now, null);
    }

    static final class FavoriteFull extends IllegalStateException {}

    /**
     * Idempotently removes a favorite and records its {@code fav:} delete tombstone in one
     * {@link WatchHistory#STORAGE_EXECUTOR} step. Repeated clicks or duplicate invocations after a
     * remote deletion always keep the entry absent and never flip it back to favorited.
     *
     * @return always {@code false} (item is absent after removal)
     */
    static boolean removeFavoriteWithTombstoneSync(
            SharedPreferences prefs,
            boolean privateMode,
            String siteKey,
            String videoId,
            long now) {
        if (prefs == null
                || siteKey == null
                || siteKey.isEmpty()
                || videoId == null
                || videoId.isEmpty()) return false;
        String next = Favorites.remove(prefs.getString(Prefs.FAVORITES, "[]"), siteKey, videoId);
        SharedPreferences.Editor edit = prefs.edit().putString(Prefs.FAVORITES, next);
        if (!privateMode) recordLanFavorite(prefs, edit, siteKey, videoId, false, now);
        edit.apply();
        return false;
    }

    static final class FavoriteRemoval {
        final MainActivity a;
        final android.content.SharedPreferences prefs;
        final MobileScopedLibrary.FavoriteSnapshot shown;
        final Object screen;
        final int page;
        final long account;

        FavoriteRemoval(MainActivity a) {
            this.a = a;
            prefs = a.prefs;
            screen = a.current;
            page = a.generation;
            account = CloudTvSession.get(a).generation();
            shown = MobileScopedLibrary.favoriteSnapshot(prefs);
        }

        boolean current() {
            return a.current == screen
                    && a.generation == page
                    && a.prefs == prefs
                    && account == CloudTvSession.get(a).generation()
                    && !a.isFinishing()
                    && !a.isDestroyed();
        }
    }

    static void removeFavoriteWithTombstone(
            FavoriteRemoval action, String site, String id, Runnable reload) {
        if (!action.current()) return;
        MainActivity a = action.a;
        WatchHistory.STORAGE_EXECUTOR.execute(
                () -> {
                    if (!action.current()) return;
                    try {
                        synchronized (
                                MobileScopedLibrary.writeLock(
                                        a.getSharedPreferences(Prefs.FILE, 0))) {
                            if (!action.current()) return;
                            MobileScopedLibrary.FavoriteSnapshot latest =
                                    MobileScopedLibrary.favoriteSnapshot(action.prefs);
                            String next =
                                    action.shown.replacedWithSameContent(latest)
                                            ? null
                                            : Favorites.removeShown(
                                                    action.shown.visible, latest.visible, site, id);
                            if (next == null) {
                                a.ui.post(
                                        () -> {
                                            if (!action.current()) return;
                                            a.toast("收藏已变化，请重新选择");
                                            reload.run();
                                        });
                                return;
                            }
                            if (!action.current()) return;
                            SharedPreferences.Editor edit =
                                    action.prefs.edit().putString(Prefs.FAVORITES, next);
                            if (!a.privateMode)
                                recordLanFavorite(
                                        action.prefs,
                                        edit,
                                        site,
                                        id,
                                        false,
                                        System.currentTimeMillis());
                            if (!WorkerPreferences.persist(edit)
                                    || Favorites.contains(
                                            action.prefs.getString(Prefs.FAVORITES, "[]"),
                                            site,
                                            id)) {
                                throw new java.io.IOException();
                            }
                        }
                    } catch (Exception failed) {
                        a.ui.post(
                                () -> {
                                    if (action.current()) a.toast("取消收藏未能保存，请稍后重试");
                                });
                        return;
                    }
                    a.ui.post(
                            () -> {
                                if (!action.current()) return;
                                CloudSyncDialog.onFavoriteToggled(a, site, id, false);
                                reload.run();
                            });
                });
    }

    static void toggleFavoriteWithTombstone(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            MobileFavoriteScope scope,
            MobileScopedLibrary.FavoriteGuard bound,
            BooleanCallback done) {
        if (a == null
                || site == null
                || site.key == null
                || site.key.isEmpty()
                || video == null
                || video.id == null
                || video.id.isEmpty()) return;
        new FavoriteToggle(a, site, video, null).submit(scope, bound, done);
    }

    // File hearts have never created LAN markers or requested a website flush.
    static void togglePersonalFavorite(
            MainActivity a,
            PersonalNetdiskLibrary.CloudItem item,
            MobileScopedLibrary.FavoriteGuard bound,
            BooleanCallback done) {
        if (a == null
                || item == null
                || item.directory
                || item.accountId.isEmpty()
                || (item.fid.isEmpty() && item.path.isEmpty())) return;
        new FavoriteToggle(a, null, item.toVideo(), item).submit(null, bound, done);
    }

    private static final class FavoriteToggle {
        final MainActivity a;
        final SharedPreferences prefs;
        final Object screen;
        final int page;
        final boolean privateMode;
        final long account, driveRevision;
        final MobileWebsiteDrives drives;
        final Cms.Site site;
        final Cms.Video video;
        final Favorites.Entry target;
        final PersonalNetdiskLibrary.CloudItem file;

        FavoriteToggle(
                MainActivity a,
                Cms.Site site,
                Cms.Video video,
                PersonalNetdiskLibrary.CloudItem file) {
            this.a = a;
            prefs = a.prefs;
            screen = a.current;
            page = a.generation;
            privateMode = a.privateMode;
            account = CloudTvSession.get(a).generation();
            this.site = site;
            this.video = video;
            this.file = file;
            driveRevision = file == null ? 0 : NetdiskStore.revision();
            drives = file == null ? null : CloudTvSession.get(a).drives();
            target =
                    Favorites.entry(
                            file == null
                                    ? site.key
                                    : PersonalNetdiskLibrary.siteKeyFor(
                                            file.provider, file.accountId),
                            video);
        }

        boolean current() {
            if (prefs != a.prefs
                    || privateMode != a.privateMode
                    || account != CloudTvSession.get(a).generation()
                    || a.isFinishing()
                    || a.isDestroyed()
                    || !target.id.equals(video.id)) return false;
            if (file != null)
                return driveRevision == NetdiskStore.revision()
                        && drives == CloudTvSession.get(a).drives()
                        && (privateMode || drives.active());
            if (!target.site.equals(site.key) || target.site.startsWith("ct_")) return false;
            return !target.site.startsWith("ct@") || CloudTvManagedSites.managed(a, site);
        }

        // Widget bindings (including folder rows) are checked only on the UI thread.
        boolean visible(MobileScopedLibrary.FavoriteGuard bound) {
            return screen == a.current && page == a.generation && bound.current();
        }

        void submit(
                MobileFavoriteScope scope,
                MobileScopedLibrary.FavoriteGuard bound,
                BooleanCallback done) {
            if (prefs == null) return;
            WatchHistory.STORAGE_EXECUTOR.execute(
                    () -> {
                        final boolean selected;
                        try {
                            if (!current()) return;
                            // Credential reads (including local decryption) stay off the UI and
                            // outside the movie lock.
                            if (file != null
                                    && !NetdiskStore.getAccountAliases(
                                                    NetdiskStore.personalStore(a), file.provider)
                                            .contains(file.accountId)) {
                                a.ui.post(
                                        () -> {
                                            if (current() && visible(bound)) a.toast("请确认当前网盘账号");
                                        });
                                return;
                            }
                            selected =
                                    toggleFavoriteWithTombstoneSync(
                                            prefs,
                                            privateMode,
                                            target.site,
                                            target.video(),
                                            System.currentTimeMillis(),
                                            () ->
                                                    current()
                                                            && (scope == null
                                                                    || scope.sameRevision()));
                        } catch (Exception failed) {
                            a.ui.post(
                                    () -> {
                                        if (!current() || !visible(bound)) return;
                                        if (scope != null && !scope.current())
                                            a.toast("观影资料已更新，请重新选择");
                                        else if (failed instanceof FavoriteFull)
                                            a.toast("收藏已满 " + Favorites.LIMIT + " 部，请先取消部分收藏");
                                        else a.toast("收藏未能保存，请稍后重试");
                                    });
                            return;
                        }
                        a.ui.post(
                                () -> {
                                    if (!current()) return;
                                    if (!privateMode && file == null) scheduleAutoPush(a, true);
                                    // The user can return to the list before the storage queue
                                    // finishes.
                                    if (a.current != screen
                                            && a.current != null
                                            && a.current.favoritesChanged != null)
                                        a.current.favoritesChanged.run();
                                    if (visible(bound)
                                            && (scope == null || scope.current())
                                            && done != null) done.onResult(selected);
                                });
                    });
        }
    }

    /** Records a local watch-history deletion tombstone and schedules an auto-push. */
    static void onHistoryDeleted(final MainActivity a, final String itemKey) {
        scheduleAutoPush(a, true);
    }

    /** Records deletion tombstones for all cleared watch-history items and schedules auto-push. */
    static void onHistoryCleared(
            final MainActivity a, final List<WatchHistory.Entry> previousEntries) {
        scheduleAutoPush(a, true);
    }

    /** Records a local favorite addition/removal timestamp and schedules auto-push. */
    static void onFavoriteToggled(
            final MainActivity a, String siteKey, String videoId, final boolean nowFavorited) {
        scheduleAutoPush(a, true);
    }

    /** Clears any prior deletion tombstone when a public subscription is imported or updated. */
    static void onSubscriptionSaved(final MainActivity a, String origin, String raw) {
        // Subscriptions are owned by the website.
    }

    /** Records a subscription deletion tombstone so deleted subscriptions do not resurrect. */
    static void onSubscriptionDeleted(final MainActivity a, final String subId) {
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
                    && !ConfigLibrary.isLocalFileOrigin(a.configOrigin)) {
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
                            CloudSync.SubscriptionItem.create(
                                    entry.name, entry.origin, raw, true, sel, entry.updated);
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

    private static List<CloudSync.SubscriptionItem> collectPublicSubscriptionsFromDisk(
            File filesDir, SharedPreferences prefs) {
        List<CloudSync.SubscriptionItem> out = new ArrayList<>();
        if (filesDir == null || prefs == null) return out;
        try {
            ConfigLibrary library = ConfigLibrary.forWebsiteClient(filesDir);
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
                            CloudSync.SubscriptionItem.create(
                                    entry.name, entry.origin, raw, true, sel, entry.updated);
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
            File filesDir, List<CloudSync.SubscriptionItem> mergedSubs, String tombstonesJson) {
        if (filesDir == null || mergedSubs == null) return;
        try {
            ConfigLibrary library = ConfigLibrary.forWebsiteClient(filesDir);
            CloudSync.Tombstones tombs = CloudSync.Tombstones.read(tombstonesJson);
            Set<String> keepIds = new HashSet<>();
            for (CloudSync.SubscriptionItem sub : mergedSubs) {
                if (sub == null) continue;
                String raw = sub.rawContent == null ? "" : sub.rawContent.trim();
                String origin = sub.url == null ? "" : sub.url.trim();
                if (raw.isEmpty()) continue;
                try {
                    Cms.Config parsed = Cms.parseConfig(raw, origin);
                    String name =
                            sub.name == null
                                            || sub.name.isEmpty()
                                            || "我的订阅".equals(sub.name)
                                            || "备份订阅".equals(sub.name)
                                    ? SourceController.configName(parsed)
                                    : sub.name;
                    ConfigLibrary.Entry saved =
                            library.remember(raw, origin, name, sub.selectedSiteKey, sub.updatedAt);
                    keepIds.add(saved.id);
                } catch (Exception e) {
                    AppLog.w("CloudSync", "persistMergedSubscriptionsToLibrary item failed", e);
                }
            }
            for (ConfigLibrary.Entry existing : library.entries()) {
                if (ConfigLibrary.isLocalFileOrigin(existing.origin)) {
                    continue;
                }
                if (!keepIds.contains(existing.id)
                        && tombs.get("sub:" + existing.id) >= existing.updated) {
                    library.remove(existing.id);
                }
            }
        } catch (Exception e) {
            AppLog.w("CloudSync", "persistMergedSubscriptionsToLibrary failed", e);
        }
    }

    /**
     * Persists merged subscriptions into {@link ConfigLibrary} (fetching remote HTTP configs if
     * only a URL was present) and updates {@code a.config} on the UI thread when needed.
     */
    private static boolean applyMergedSubscriptions(
            final MainActivity a,
            List<CloudSync.SubscriptionItem> mergedSubs,
            String tombstonesJson)
            throws Exception {
        if (!isSyncSubscriptionsEnabled(a)
                || a == null
                || a.privateMode
                || a.configStore == null
                || mergedSubs == null) {
            return false;
        }
        ConfigLibrary library = ConfigLibrary.forWebsiteClient(a.configStore.directory);
        CloudSync.Tombstones tombs = CloudSync.Tombstones.read(tombstonesJson);
        Set<String> keepIds = new HashSet<>();
        CloudSync.SubscriptionItem firstValid = null;
        String firstValidRaw = null;

        for (CloudSync.SubscriptionItem sub : mergedSubs) {
            if (sub == null) continue;
            String raw = sub.rawContent == null ? "" : sub.rawContent.trim();
            String origin = sub.url == null ? "" : sub.url.trim();
            if (raw.isEmpty() && Cms.isHttp(origin)) {
                try {
                    raw = SourceController.fetchImport(a, origin);
                    origin = SourceController.importOrigin(origin);
                } catch (Exception e) {
                    AppLog.w("CloudSync", "fetchImport for merged subscription failed", e);
                }
            }
            if (raw.isEmpty()) continue;
            try {
                Cms.Config parsed = Cms.parseConfig(raw, origin);
                String name =
                        sub.name == null
                                        || sub.name.isEmpty()
                                        || "我的订阅".equals(sub.name)
                                        || "备份订阅".equals(sub.name)
                                ? SourceController.configName(parsed)
                                : sub.name;
                ConfigLibrary.Entry saved =
                        library.remember(raw, origin, name, sub.selectedSiteKey, sub.updatedAt);
                keepIds.add(saved.id);
                if (firstValid == null && sub.enabled) {
                    firstValid = sub;
                    firstValidRaw = raw;
                }
            } catch (Exception e) {
                AppLog.w("CloudSync", "parse/remember merged subscription failed", e);
            }
        }

        boolean removedActive = false;
        String activeId = "";
        if (a.config != null && a.config.raw != null && !a.config.raw.isEmpty()) {
            try {
                activeId = ConfigLibrary.identity(a.configOrigin, a.config.raw);
            } catch (Exception e) {
                AppLog.w("CloudSync", "identity check for active subscription failed", e);
            }
        }
        try {
            for (ConfigLibrary.Entry existing : library.entries()) {
                if (ConfigLibrary.isLocalFileOrigin(existing.origin)) {
                    continue;
                }
                if (!keepIds.contains(existing.id)
                        && tombs.get("sub:" + existing.id) >= existing.updated) {
                    library.remove(existing.id);
                    if (existing.id.equals(activeId)) {
                        removedActive = true;
                    }
                }
            }
        } catch (Exception e) {
            AppLog.w("CloudSync", "pruning tombstoned subscriptions failed", e);
        }

        final boolean needActivateNew =
                (a.config == null && firstValid != null && firstValidRaw != null) || removedActive;
        if (!needActivateNew) {
            return !keepIds.isEmpty();
        }

        String targetRaw = firstValidRaw;
        String targetOrigin = firstValid != null ? firstValid.url : "";
        String targetSelected = firstValid != null ? firstValid.selectedSiteKey : "";
        if (targetRaw == null) {
            try {
                List<ConfigLibrary.Entry> remaining = library.entries();
                if (!remaining.isEmpty()) {
                    ConfigLibrary.Entry fallback = remaining.get(0);
                    targetRaw = library.raw(fallback);
                    targetOrigin = fallback.origin;
                    targetSelected = fallback.selected;
                }
            } catch (Exception e) {
                AppLog.w("CloudSync", "reading fallback library entry failed", e);
            }
        }

        final String finalRaw = targetRaw;
        final String finalOrigin = targetOrigin == null ? "" : targetOrigin;
        final String finalSelected = targetSelected == null ? "" : targetSelected;
        final boolean finalRemovedActive = removedActive;
        final Cms.Config parsedConfig;
        final String resolvedPickSite;
        if (finalRaw != null && !finalRaw.isEmpty()) {
            parsedConfig = Cms.parseConfig(finalRaw, finalOrigin);
            SourcePicker.applyEdits(a, parsedConfig, finalOrigin);
            String candidateSite = "";
            for (Cms.Site s : parsedConfig.sites) {
                if (SourceController.available(a, parsedConfig, s)) {
                    if (candidateSite.isEmpty()) candidateSite = s.key;
                    if (!finalSelected.isEmpty() && s.key.equals(finalSelected)) {
                        candidateSite = s.key;
                        break;
                    }
                }
            }
            resolvedPickSite = candidateSite;
            a.configStore.writeSequenced(
                    parsedConfig.raw,
                    new ConfigStore.PointerSnapshot(
                            finalOrigin,
                            resolvedPickSite.isEmpty() ? null : resolvedPickSite,
                            new SourceController.SavedState(parsedConfig, finalOrigin)));
        } else {
            parsedConfig = null;
            resolvedPickSite = "";
            if (finalRemovedActive) {
                a.configStore.deleteSequenced();
            }
        }
        CountDownLatch uiLatch = new CountDownLatch(1);
        final AtomicReference<Throwable> uiError = new AtomicReference<>();
        a.ui.post(
                () -> {
                    try {
                        if (a.isFinishing() || a.isDestroyed() || a.privateMode) return;
                        if (parsedConfig != null) {
                            a.closeEngines();
                            a.config = parsedConfig;
                            a.configOrigin = finalOrigin;
                            String syncedSubId =
                                    ConfigStore.subscriptionIdentity(finalOrigin, parsedConfig.raw);
                            SharedPreferences.Editor ed =
                                    a.prefs
                                            .edit()
                                            .putString(Prefs.ORIGIN, finalOrigin)
                                            .putString(Prefs.ACTIVE_SUBSCRIPTION_ID, syncedSubId);
                            if (!resolvedPickSite.isEmpty()) {
                                ed.putString(Prefs.SELECTED_SITE, resolvedPickSite);
                            } else {
                                ed.remove(Prefs.SELECTED_SITE);
                            }
                            ed.apply();
                        } else if (finalRemovedActive) {
                            a.closeEngines();
                            a.config = null;
                            a.configOrigin = "";
                            a.prefs
                                    .edit()
                                    .remove(Prefs.ORIGIN)
                                    .remove(Prefs.SELECTED_SITE)
                                    .remove(Prefs.ACTIVE_SUBSCRIPTION_ID)
                                    .apply();
                        }
                    } catch (Throwable t) {
                        uiError.set(t);
                    } finally {
                        uiLatch.countDown();
                    }
                });
        boolean completed = false;
        try {
            completed = uiLatch.await(15, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new java.io.IOException("UI 主线程应用合并配置中断", e);
        }
        if (!completed) {
            throw new java.io.IOException("UI 主线程应用合并配置超时 (15s)");
        }
        if (uiError.get() != null) {
            throw new java.io.IOException(
                    "UI 主线程应用配置失败: " + uiError.get().getMessage(), uiError.get());
        }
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
                String currentRaw = prefs.getString(Prefs.WATCH_HISTORY, "[]");
                boolean rawMalformed = WatchHistory.isMalformed(currentRaw);
                boolean isHistCorrupt =
                        (WatchHistory.isCorrupted()
                                        || prefs.getBoolean(WatchHistory.CORRUPTED_PREF, false))
                                && rawMalformed;
                SharedPreferences.Editor ed = prefs.edit();
                if (!isHistCorrupt) {
                    WatchHistory.overwrite(
                            historyJson,
                            (json, corrupted) ->
                                    ed.putString(Prefs.WATCH_HISTORY, json)
                                            .putBoolean(WatchHistory.CORRUPTED_PREF, corrupted));
                }
                if (!WorkerPreferences.persist(
                        ed.putString(Prefs.FAVORITES, favoritesJson)
                                .putString(Prefs.SYNC_TOMBSTONES, tombstonesJson)))
                    throw new IllegalStateException("无法保存合并结果");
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
        final List<CloudSync.SubscriptionItem> localSubs =
                syncSubs ? collectPublicSubscriptions(a) : null;
        final SharedPreferences prefs =
                MobileScopedLibrary.forLan(a, a.getSharedPreferences(Prefs.FILE, 0));
        CloudSync.MergeResult res =
                CloudSync.mergeSerial(
                        WatchHistory.STORAGE_EXECUTOR,
                        buildPrefsStore(prefs),
                        localSubs,
                        syncSubs,
                        syncHist,
                        remoteJson,
                        now);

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
                MobileScopedLibrary.forLan(a, a.getSharedPreferences(Prefs.FILE, 0));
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
        if (rawUrl == null || rawUrl.trim().isEmpty()) return false;
        try {
            CloudSync.resolveWebdavFileUrl(rawUrl);
            return true;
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

    static void startScanToBindPeer(final MainActivity a, final Runnable onComplete) {
        if (a == null || a.privateMode) {
            if (a != null && a.privateMode) a.toast("隐私空间数据不参与 WebDAV 绑定或局域网同步");
            return;
        }
        MobileQrScannerDialog.show(
                a,
                rawText ->
                        runLanWebdavBindAndSync(
                                a,
                                rawText,
                                () -> {
                                    if (onComplete != null) onComplete.run();
                                    else a.refresh();
                                }));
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

    private static void runWebdavSyncInternal(
            final MainActivity a,
            final boolean silent,
            final String explicitPass,
            final Runnable onComplete,
            final SyncResultListener resultListener) {
        if (!silent && a != null) a.toast("WebDAV 同步已停用");
        if (onComplete != null) onComplete.run();
    }

    private static <T> List<T> drainCallbacks(List<T> list) {
        synchronized (list) {
            if (list.isEmpty()) return Collections.emptyList();
            List<T> copy = new ArrayList<>(list);
            list.clear();
            return copy;
        }
    }

    private static void notifyListeners(
            MainActivity act, SyncResultListener direct, boolean ok, String message) {
        final List<SyncResultListener> queued = drainCallbacks(PENDING_RESULT_LISTENERS);
        if (direct == null && queued.isEmpty()) return;
        Runnable notify =
                () -> {
                    if (direct != null) direct.onDone(ok, message);
                    for (SyncResultListener l : queued) l.onDone(ok, message);
                };
        if (act != null && !act.isDestroyed() && !act.isFinishing()) {
            act.ui.post(notify);
        } else {
            mainHandler().post(notify);
        }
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
                        if (PENDING_RESYNC.getAndSet(false)
                                && !a.isDestroyed()
                                && !a.isFinishing()
                                && !a.privateMode
                                && !a.switchingPrivacy) {
                            mainHandler().post(() -> scheduleAutoPush(a, true));
                        }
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

    private static TextView buildMobileSyncButton(
            MainActivity a,
            MobileTheme.Palette p,
            String label,
            boolean primary,
            Runnable onClick) {
        TextView btn = a.text(label, 14f, primary ? p.accentOnFill : p.textPrimary);
        btn.setTypeface(null, Typeface.BOLD);
        btn.setGravity(Gravity.CENTER);
        btn.setBackground(primary ? a.bg(p.accent, 14) : MobileTheme.subtleBg(a, 14));
        MobileMotion.bindPress(btn, 0.96f);
        btn.setOnClickListener(v -> onClick.run());
        return btn;
    }

    static void showLanConnectDialog(final MainActivity a, final Runnable onUpdated) {
        final boolean tv = a.isTvDevice();
        final MobileTheme.Palette p = tv ? null : MobileTheme.of(a);
        LinearLayout panel = a.vertical();
        panel.setPadding(a.dp(tv ? 6 : 2), a.dp(6), a.dp(tv ? 6 : 2), a.dp(4));

        TextView tip =
                a.text(
                        tv
                                ? "在另一台设备打开「局域网同步 → 本机局域网接收码」，点击输入框右侧二维码图标即可用手机扫码发送对方地址："
                                : "在另一台设备打开「局域网同步 → 本机局域网接收码」（或电视「手机扫码配置」），将该设备上显示的局域网地址输入或粘贴到下方：",
                        13,
                        tv ? MainActivity.MUTED : p.textSecondary);
        tip.setLineSpacing(a.dp(3), 1f);
        panel.addView(tip);
        a.gap(panel, 10);

        final EditText peerInput = styledInput(a, "http://…/configure/…", "", false);
        peerInput.setTag("lan-sync-peer-input");
        panel.addView(
                tv ? TvQrInputHelper.wrap(a, peerInput, "对方局域网同步地址") : peerInput,
                new LinearLayout.LayoutParams(-1, -2));

        final MobileBottomSheet.SheetHandle[] hRef = new MobileBottomSheet.SheetHandle[1];
        if (!tv) {
            a.gap(panel, 10);
            TextView scanQrBtn =
                    buildMobileSyncButton(
                            a,
                            p,
                            "扫一扫电视 / 电脑二维码绑定",
                            true,
                            () -> {
                                if (hRef[0] != null) hRef[0].dismiss();
                                startScanToBindPeer(a, onUpdated);
                            });
            scanQrBtn.setTag("lan-sync-scan-qr");
            panel.addView(scanQrBtn, new LinearLayout.LayoutParams(-1, a.dp(44)));
            a.gap(panel, 8);
            TextView pasteBtn =
                    buildMobileSyncButton(
                            a,
                            p,
                            "从剪贴板粘贴对方局域网地址",
                            false,
                            () -> {
                                ClipboardManager cm =
                                        (ClipboardManager)
                                                a.getSystemService(Context.CLIPBOARD_SERVICE);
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
            panel.addView(pasteBtn, new LinearLayout.LayoutParams(-1, a.dp(42)));
            a.gap(panel, 8);

            Runnable onSubmit =
                    () -> {
                        String raw = peerInput.getText().toString().trim();
                        if (raw.isEmpty()) {
                            a.toast("请输入对方设备的局域网同步地址");
                            return;
                        }
                        if (hRef[0] != null) hRef[0].dismiss();
                        runLanWebdavBindAndSync(
                                a,
                                raw,
                                () -> {
                                    if (onUpdated != null) onUpdated.run();
                                    else a.refresh();
                                });
                    };
            panel.addView(
                    buildMobileSyncButton(a, p, "立即局域网双向同步", false, onSubmit),
                    new LinearLayout.LayoutParams(-1, a.dp(44)));
            hRef[0] =
                    MobileBottomSheet.showHandle(
                            a, "连接局域网其他设备", "免网盘直连合并进度、收藏与公开订阅源", null, null, panel, true);
            activeDialogRef = new WeakReference<>(hRef[0].dialog);
            activeDialogOwnerRef = new WeakReference<>(a);
            return;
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

    private static void saveToggleOnly(MainActivity a, boolean autoEnabled, boolean syncSubs) {
        a.prefs
                .edit()
                .putBoolean(Prefs.WEBDAV_AUTO, autoEnabled)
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
        if (!a.isTvDevice()) {
            MobileBottomSheet.showConfirm(
                    a,
                    "明文传输风险提示",
                    "您配置的 WebDAV 服务使用未加密的 HTTP 协议（http://），账号与应用密码将以明文在网络中传输，建议使用 HTTPS。是否继续保存？",
                    "继续保存",
                    true,
                    onConfirm);
            return;
        }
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
            boolean autoEnabled,
            boolean syncSubs) {
        final String pass = passInput.getText().toString();
        RUNTIME.tracker.resetBackoff();
        a.prefs
                .edit()
                .putString(Prefs.WEBDAV_URL, urlInput.getText().toString().trim())
                .putString(Prefs.WEBDAV_USER, userInput.getText().toString().trim())
                .putBoolean(Prefs.WEBDAV_AUTO, autoEnabled)
                .putBoolean(Prefs.WEBDAV_SYNC_SUBS, syncSubs)
                .apply();
        if (shouldPersistPass) {
            final Context appCtx =
                    a.getApplicationContext() != null ? a.getApplicationContext() : a;
            final WeakReference<MainActivity> weakAct = new WeakReference<>(a);
            CRED_EXEC.execute(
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
        boolean tv = a.isTvDevice();
        MobileTheme.Palette p = tv ? null : MobileTheme.of(a);
        EditText input = new EditText(a);
        input.setHint(hint);
        input.setHintTextColor(tv ? 0xff6b7280 : p.textTertiary);
        input.setTextColor(tv ? MainActivity.WHITE : p.textPrimary);
        input.setTextSize(13.5f);
        input.setSingleLine(true);
        if (password) {
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        } else {
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        }
        input.setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(10));
        input.setBackground(tv ? a.bg(0xff1e2428, 10) : MobileTheme.subtleBg(a, 12));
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
}
