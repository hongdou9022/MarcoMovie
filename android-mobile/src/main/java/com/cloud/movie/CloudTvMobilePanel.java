package com.cloud.movie;

import android.widget.Toast;
import java.util.concurrent.*;
import org.json.*;

/** CloudTV account and managed library. Never imports the account URL into the manual source library. */
final class CloudTvMobilePanel {
    private static final ExecutorService IO =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "cloudtv-account");
                        t.setDaemon(true);
                        return t;
                    });
    private static long lastCheck, lastCheckGeneration = -1;
    private static final ExecutorService PREFS = Executors.newSingleThreadExecutor();
    private static final java.util.concurrent.atomic.AtomicLong refreshOrder =
            new java.util.concurrent.atomic.AtomicLong();
    // Any protected call may discover a revoked login, including a background settings
    // sync. Only tear down the UI if this is still the generation that was signed out.
    static volatile long expiredGeneration = -1;

    static void sessionExpired(CloudTvSession session, long signedOut) {
        expiredGeneration = signedOut;
        MainActivity a = MainActivity.activeActivity;
        if (a == null) return;
        a.ui.post(
                () -> {
                    if (a != MainActivity.activeActivity
                            || a.isFinishing()
                            || a.isDestroyed()
                            || a.privateMode
                            || session.generation() != signedOut
                            || !session.username().isEmpty()) return;
                    if (a.player != null && a.cloudPlayingManaged) a.releasePlayer();
                    a.config = null;
                    a.cloudCatalogLabel = "";
                    a.closeEngines();
                    a.back.clear();
                    Toast.makeText(a, "登录已失效，请使用大会员账号重新登录", Toast.LENGTH_SHORT).show();
                    MobileAccountSettings.detachSignedOutAsync(
                            a,
                            () -> {
                                if (a == MainActivity.activeActivity
                                        && !a.isFinishing()
                                        && !a.isDestroyed()
                                        && !a.privateMode
                                        && session.generation() == signedOut
                                        && session.username().isEmpty()) a.recreate();
                            });
                });
    }

    static void foreground(MainActivity a) {
        refresh(a, false);
    }

    static void reconnected(MainActivity a) {
        if (!a.privateMode) UpdateManager.get(a).reconnected();
        lastCheck = 0;
        refresh(a, false);
    }

    enum Setting {
        DRIVES,
        MEDIA
    }

    // A manual refresh in the drive or metadata page only touches that account resource.
    static void refreshSetting(MainActivity a, Setting item, Runnable finished) {
        queueSetting(a, item, -1, true, finished);
    }

    private static void queueSetting(
            MainActivity a, Setting item, long order, boolean manual, Runnable finished) {
        CloudTvSession s = CloudTvSession.get(a);
        long gen = s.generation();
        boolean drive = item == Setting.DRIVES;
        String title = drive ? "网站网盘设置" : "影视元数据设置";
        PREFS.execute(
                () -> {
                    if (order >= 0 && order != refreshOrder.get()) return;
                    boolean changed = false, ok = false;
                    if (!a.privateMode && gen == s.generation()) {
                        try {
                            changed = drive ? s.syncDrives(gen) : s.syncMetadata(gen);
                            ok = (drive ? s.drives().revision : s.metadata().revision) >= 0;
                        } catch (Exception unavailable) {
                            // Keep the last valid profile. A failed request is not an empty
                            // profile.
                        }
                    }
                    final boolean refresh = changed, success = ok;
                    a.runOnUiThread(
                            () -> {
                                if (finished != null) finished.run();
                                if (a.isDestroyed()
                                        || a.isFinishing()
                                        || a.privateMode
                                        || gen != s.generation()) return;
                                // A 304 can make a restored profile usable after /me. Do not
                                // reopen or restart an already playing direct-watch page.
                                if (!drive) MobileDetailScreen.mediaSettingsReady(a);
                                if (!drive && a.mobilePlayerOverlay != null)
                                    a.mobilePlayerOverlay.mediaSettingsReady();
                                if (refresh && drive) {
                                    NetdiskStore.websiteChanged();
                                    AccountPanel.refreshActivePage();
                                } else if (refresh
                                        && a.current != null
                                        && a.current.home
                                        && s.metadata().revision > 0) {
                                    a.refresh();
                                }
                                if (manual && (!success || order < 0)) {
                                    // The in-app toast sits behind the full-screen settings dialog.
                                    String result = success ? "已刷新" : "未更新，请检查网络和账号后重试";
                                    Toast.makeText(a, title + result, Toast.LENGTH_SHORT).show();
                                }
                            });
                });
    }

    static void refresh(MainActivity a, boolean force) {
        CloudTvSession s = CloudTvSession.get(a);
        if (a.privateMode || s.username().isEmpty()) return;
        long gen = s.generation(), now = android.os.SystemClock.elapsedRealtime();
        if (!force && lastCheckGeneration == gen && lastCheck != 0 && now - lastCheck < 30000)
            return;
        lastCheck = now;
        lastCheckGeneration = gen;
        long order = refreshOrder.incrementAndGet();
        new MobileSeries(a).synchronize();
        queueSetting(a, Setting.DRIVES, order, force, null);
        queueSetting(a, Setting.MEDIA, order, force, null);
        PREFS.execute(
                () -> {
                    try {
                        s.assertGeneration(gen);
                        if (!a.privateMode) {
                            try {
                                if (s.deviceId().isEmpty()) s.verifyIdentity(a);
                            } catch (Exception retry) {
                            }
                            new MobileAccountSettings(a, gen).sync();
                        }
                    } catch (Exception ignored) {
                        /* independently retried */
                    }
                });
        IO.execute(
                () -> {
                    try {
                        s.assertGeneration(gen);
                        if (a.privateMode) return;
                        CloudTvManagedCatalog.Snapshot snap =
                                new CloudTvManagedCatalog(a).available();
                        Cms.Config cfg = snap.config;
                        String label =
                                snap.fromCache
                                        ? (snap.data.empty() ? "此账号暂无已启用线路 · " : "")
                                                + snap.data.cacheLabel()
                                        : snap.data.summary();
                        a.runOnUiThread(
                                () -> {
                                    if (a.isDestroyed()
                                            || a.isFinishing()
                                            || a.privateMode
                                            || s.generation() != gen
                                            || refreshOrder.get() != order) return;
                                    boolean same =
                                            (cfg == null && a.config == null)
                                                    || (cfg != null
                                                            && a.config != null
                                                            && cfg.raw.equals(a.config.raw));
                                    if (!same || a.cloudCatalogLabel.isEmpty())
                                        MobileWebsiteSources.install(
                                                a, snap.owner, gen, cfg, label);
                                    else a.cloudCatalogLabel = label;
                                    MobileLivePage.subscriptionResult(a, gen, snap, false, same);
                                    if (!same && a.current != null && a.current.home) a.refresh();
                                    if (force) a.toast(label);
                                });
                    } catch (Exception failed) {
                        a.runOnUiThread(
                                () -> {
                                    if (a.isFinishing() || a.isDestroyed() || a.privateMode) return;
                                    boolean denied = failed instanceof CloudTvSnapshot.AccessDenied;
                                    if (s.username().isEmpty() || s.generation() != gen) return;
                                    if (denied || refreshOrder.get() == order)
                                        MobileLivePage.subscriptionResult(
                                                a, gen, null, denied, !denied);
                                    if (denied) {
                                        a.cloudCatalogLabel = "网站未授权读取订阅";
                                        if (a.player != null && a.cloudPlayingManaged)
                                            a.releasePlayer();
                                        a.config = null;
                                        a.closeEngines();
                                        a.back.clear();
                                        if (a.current != null)
                                            a.open(new MainActivity.Screen(a::home), false);
                                    }
                                    if (failed instanceof CloudTvSnapshot.Unavailable)
                                        a.cloudCatalogLabel = failed.getMessage();
                                    if (force)
                                        a.toast(
                                                denied
                                                        ? "网站未授权读取订阅"
                                                        : failed
                                                                        instanceof
                                                                        CloudTvSnapshot.Unavailable
                                                                ? failed.getMessage()
                                                                : "暂时无法获取订阅，请稍后重试");
                                });
                    }
                });
    }

    static void openLibrary(MainActivity a) {
        MobileWebsiteSources.choose(a);
    }

    static void show(MainActivity a) {
        if (a.privateMode) {
            a.toast("请先退出隐私空间");
            return;
        }
        MobileAccountPage.open(a);
    }

    static void refreshAccount(MainActivity a, Runnable updated) {
        refresh(a, true);
        // Join the two existing serial queues without blocking the UI or starting a second fetch.
        java.util.concurrent.atomic.AtomicInteger pending =
                new java.util.concurrent.atomic.AtomicInteger(2);
        Runnable barrier =
                () -> {
                    if (pending.decrementAndGet() == 0) a.runOnUiThread(updated);
                };
        PREFS.execute(barrier);
        IO.execute(barrier);
    }

    /** Use the currently bound programme, never a browsed line or a resolved stream URL. */
    static void cast(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            Cms.Line line,
            Cms.Episode episode,
            int position,
            Runnable dlna) {
        if (a.privateMode) {
            a.toast("隐私空间已隔离推送和投屏");
            return;
        }
        if (site == null
                || video == null
                || line == null
                || episode == null
                || !CloudTvManagedSites.managed(a, site)) {
            dlna.run();
            return;
        }
        String key = CloudTvManagedSites.wireKey(site);
        if (!key.startsWith("ct_") || key.length() <= 3) {
            dlna.run();
            return;
        }
        final JSONObject page;
        try {
            page =
                    new JSONObject()
                            .put("kind", "vod")
                            .put("lineId", key.substring(3))
                            .put("vodId", video.id)
                            .put("title", video.title)
                            .put("groupId", line.name)
                            .put("episodeId", episode.name)
                            .put("positionMs", Math.max(0, position));
        } catch (Exception invalid) {
            a.toast("无法读取当前剧集");
            return;
        }
        long gen = CloudTvSession.get(a).generation();
        MobileBottomSheet.showPicker(
                a,
                "推送与投屏",
                video.title + " · " + episode.name,
                new String[] {"局域网推送", "远程推送", "投屏（DLNA）"},
                -1,
                choice -> {
                    if (a.privateMode
                            || a.isFinishing()
                            || a.isDestroyed()
                            || CloudTvSession.get(a).generation() != gen) return;
                    if (choice == 0) MobileTvRemote.sendPage(a, page);
                    else if (choice == 1) MobileTvCloud.send(a, page);
                    else if (choice == 2) dlna.run();
                });
    }
}
