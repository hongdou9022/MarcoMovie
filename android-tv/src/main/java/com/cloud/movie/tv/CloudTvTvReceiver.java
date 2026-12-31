package com.cloud.movie.tv;

import android.app.AlertDialog;
import android.widget.Toast;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.*;
import org.json.*;

/** TV fetches once on connection or on request. Only an active claim is monitored. */
final class CloudTvTvReceiver {
    private static final ScheduledExecutorService io =
            Executors.newSingleThreadScheduledExecutor(
                    r -> {
                        Thread t = new Thread(r, "cloudtv-tv");
                        t.setDaemon(true);
                        return t;
                    });
    private static final Handler ui = new Handler(Looper.getMainLooper());
    private static final Object lifecycle = new Object();
    private static ScheduledFuture<?> scheduled;
    // Accessed only on the serial IO executor.
    private static final java.util.Set<String> startupFetched = new java.util.HashSet<>();
    private static volatile int epoch;
    private static volatile MainActivity active;
    private static volatile Pending pending;
    private static AlertDialog prompt;

    private static class Pending {
        int gen;
        long ownerGen;
        String id, lease, journal;
        long expires, lastRenew;
        volatile boolean started;
        int position;
        Cms.Site s;
        Cms.Video v;
        Cms.Line line;
        Cms.Episode ep;
        MoviePlayer previous;
        CloudTvTvPages.Prepared page;
    }

    private static CloudTvTvStation service(MainActivity a) {
        return CloudTvTvStation.of(a);
    }

    private static boolean valid(MainActivity a, int gen) {
        return active == a
                && epoch == gen
                && !a.privateMode
                && !a.isFinishing()
                && !a.isDestroyed();
    }

    private static final ExecutorService prefsIo = Executors.newSingleThreadExecutor();
    private static final ExecutorService catalogIo = Executors.newSingleThreadExecutor();
    private static final java.util.concurrent.atomic.AtomicLong catalogOrder =
            new java.util.concurrent.atomic.AtomicLong();

    static void resume(MainActivity a) {
        synchronized (lifecycle) {
            if (active == a) return;
            if (scheduled != null) scheduled.cancel(false);
            active = a;
            ++epoch;
        }
        refresh(a, false);
        connected(a);
    }

    // A rejected refresh can arrive from the receiver, settings or library worker.
    // Only clear the screen if no newer owner has already signed in.
    static void sessionExpired(CloudTvTvStation session, long signedOut) {
        expiredGeneration = signedOut;
        ui.post(
                () -> {
                    MainActivity a = MainActivity.activeActivity;
                    if (a == null
                            || a.isFinishing()
                            || a.isDestroyed()
                            || a.privateMode
                            || session.generation() != signedOut
                            || !session.name().isEmpty()) return;
                    pause(a);
                    TvRatingBinding.refresh(a);
                    prefsIo.execute(
                            () -> {
                                if (session.generation() != signedOut
                                        || !session.name().isEmpty()
                                        || a.privateMode) return;
                                new TvAccountSettings(a).detach();
                                ui.post(
                                        () -> {
                                            if (MainActivity.activeActivity == a
                                                    && !a.isFinishing()
                                                    && !a.isDestroyed()
                                                    && session.generation() == signedOut
                                                    && session.name().isEmpty()) a.recreate();
                                        });
                            });
                    if (a.player != null && a.cloudPlayingManaged) a.releasePlayer();
                    a.config = null;
                    a.cloudCatalogLabel = "";
                    TvTmdbArtworkClient.clearCache();
                    a.closeEngines();
                    a.back.clear();
                    Toast.makeText(a, "登录已失效，请使用大会员账号重新登录", Toast.LENGTH_SHORT).show();
                });
    }

    static volatile long expiredGeneration = -1;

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
        CloudTvTvStation s = service(a);
        int g = epoch;
        long gen = s.generation();
        boolean drive = item == Setting.DRIVES;
        String title = drive ? "网站网盘设置" : "影视元数据设置";
        prefsIo.execute(
                () -> {
                    if (order >= 0 && order != catalogOrder.get()) return;
                    boolean changed = false, ok = false;
                    int oldCount = drive ? s.drives().size() : 0;
                    if (valid(a, g) && gen == s.generation()) {
                        try {
                            changed = drive ? s.refreshDrives(gen) : s.refreshArtwork(gen);
                            ok = (drive ? s.drives().revision : s.metadata().revision) >= 0;
                            if (!drive && changed) TvTmdbArtworkClient.clearCache();
                        } catch (Exception unavailable) {
                            // Keep the last valid profile. A failed request is not an empty
                            // profile.
                        }
                    }
                    final boolean refresh = changed, success = ok;
                    ui.post(
                            () -> {
                                if (finished != null) finished.run();
                                if (!valid(a, g) || gen != s.generation()) return;
                                if (!drive && (refresh || (manual && success)))
                                    TvRatingBinding.refresh(a);
                                if (refresh && drive) {
                                    if (oldCount > 0 || s.drives().size() > 0) {
                                        a.closeEngines();
                                    }
                                    AccountPanel.notifyLiveRefreshIfShowing();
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

    static void refresh(MainActivity a, boolean manual) {
        CloudTvTvStation s = service(a);
        if (a.privateMode || s.name().isEmpty()) return;
        final int g = epoch;
        long gen = s.generation(), order = catalogOrder.incrementAndGet();
        new TvSeries(a).synchronize();
        queueSetting(a, Setting.MEDIA, order, manual, null);
        queueSetting(a, Setting.DRIVES, order, manual, null);
        prefsIo.execute(
                () -> {
                    try {
                        if (valid(a, g) && gen == s.generation()) {
                            try {
                                if (s.deviceId().isEmpty()) s.verifyIdentity(a);
                            } catch (Exception retry) {
                            }
                            s.assertGeneration(gen);
                            CloudTvTvPreferences.sync(a, s);
                        }
                    } catch (Exception ignored) {
                    }
                });
        catalogIo.execute(
                () -> {
                    try {
                        if (!valid(a, g) || gen != s.generation()) return;
                        String scope = s.accountScope();
                        CloudTvTvStation.Library results = s.available();
                        Cms.Config cfg = s.cachedConfig();
                        String label =
                                results.suffix.isEmpty() ? s.catalogSummary() : s.cacheLabel();
                        ui.post(
                                () -> {
                                    if (!valid(a, g)
                                            || gen != s.generation()
                                            || order != catalogOrder.get()) return;
                                    a.updatesReconnected();
                                    boolean same =
                                            (cfg == null && a.config == null)
                                                    || (cfg != null
                                                            && a.config != null
                                                            && cfg.raw.equals(a.config.raw));
                                    TvV17LiveScreen.subscriptionResult(
                                            a, gen, results, false, same);
                                    if (!same || a.cloudCatalogLabel.isEmpty())
                                        TvWebsiteSources.install(a, scope, gen, cfg, label);
                                    else a.cloudCatalogLabel = label;
                                    if (!same && a.current != null && a.current.home) a.refresh();
                                    if (manual) a.toast(label);
                                });
                    } catch (Exception e) {
                        ui.post(
                                () -> {
                                    if (!valid(a, g)) return;
                                    if (s.generation() != gen) return;
                                    boolean denied = e instanceof CloudTvSnapshot.AccessDenied;
                                    if (denied || order == catalogOrder.get())
                                        TvV17LiveScreen.subscriptionResult(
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
                                    if (e instanceof CloudTvSnapshot.Unavailable)
                                        a.cloudCatalogLabel = e.getMessage();
                                    if (manual)
                                        a.toast(
                                                e instanceof CloudTvSnapshot.Unavailable
                                                        ? e.getMessage()
                                                        : "暂时无法获取网站线路");
                                });
                    }
                });
    }

    static void pause(MainActivity a) {
        Pending p;
        synchronized (lifecycle) {
            if (active != a) return;
            active = null;
            ++epoch;
            if (scheduled != null) {
                scheduled.cancel(false);
                scheduled = null;
            }
            p = pending;
            pending = null;
        }
        if (prompt != null) {
            prompt.dismiss();
            prompt = null;
        }
        if (p != null)
            io.execute(
                    () -> {
                        if (p.started) terminal(a, p, "failed");
                        else release(a, p);
                    });
    }

    /** Called after a real connection or foreground start, once per account per process. */
    static void connected(MainActivity a) {
        if (a.privateMode || service(a).name().isEmpty()) return;
        int g = epoch;
        // Wait for the catalog installation posted by refresh before handling a program.
        catalogIo.execute(
                () ->
                        ui.post(
                                () -> {
                                    if (valid(a, g)) {
                                        CloudTvLanBridge.retry(a);
                                        request(a, g, false);
                                    }
                                }));
    }

    static void getPushes(MainActivity a) {
        if (service(a).name().isEmpty()) {
            a.toast("请先登录网站账号");
            return;
        }
        int g = epoch;
        if (!valid(a, g)) {
            a.toast("当前无法获取推送");
            return;
        }
        request(a, g, true);
    }

    private static void clearPending(Pending expected) {
        synchronized (lifecycle) {
            if (pending == expected) pending = null;
        }
    }

    static void cancelForPairRevocation(MainActivity a) {
        ui.post(
                () -> {
                    Pending p = pending;
                    if (active != a || p == null) return;
                    clearPending(p);
                    if (prompt != null) {
                        prompt.dismiss();
                        prompt = null;
                    }
                    io.execute(() -> release(a, p));
                });
    }

    private static void request(MainActivity a, int gen, boolean manual) {
        io.execute(
                () -> {
                    if (!valid(a, gen)) return;
                    CloudTvTvStation s = service(a);
                    try {
                        long ownerGen = s.generation();
                        String scope = s.accountScope();
                        if (!manual && startupFetched.contains(scope)) return;
                        // A locally revoked pair must be removed on the server before accepting a
                        // push.
                        if (!CloudTvLanBridge.flush(a, ownerGen)) {
                            if (manual)
                                ui.post(
                                        () -> {
                                            if (valid(a, gen)) a.toast("请先联网完成配对解除");
                                        });
                            return;
                        }
                        if (pending != null) {
                            if (manual)
                                ui.post(
                                        () -> {
                                            if (valid(a, gen)) a.toast("正在处理上一次推送");
                                        });
                            return;
                        }
                        JSONObject msg =
                                s.api(ownerGen, "pushes/claim", "POST", new JSONObject(), null)
                                        .object()
                                        .optJSONObject("message");
                        s.assertGeneration(ownerGen);
                        startupFetched.add(scope);
                        if (msg == null) {
                            if (manual)
                                ui.post(
                                        () -> {
                                            if (valid(a, gen)) a.toast("暂无推送记录");
                                        });
                            return;
                        }
                        Pending p = new Pending();
                        p.gen = gen;
                        p.ownerGen = ownerGen;
                        p.id = msg.getString("messageId");
                        p.lease = msg.getString("lease");
                        p.expires = msg.getLong("expiresAt");
                        p.lastRenew = System.currentTimeMillis();
                        if (!p.id.matches("[A-Za-z0-9_-]{1,128}")) return;
                        p.journal = "seen." + scope + "." + p.id;
                        if (!valid(a, gen) || CloudTvLanBridge.hasPending(a, ownerGen)) {
                            release(a, p);
                            return;
                        }
                        synchronized (lifecycle) {
                            if (valid(a, gen) && ownerGen == s.generation()) pending = p;
                        }
                        if (!valid(a, gen) || ownerGen != s.generation()) {
                            clearPending(p);
                            release(a, p);
                            return;
                        }
                        String recorded =
                                a.getSharedPreferences("cloudtv_tv_receipts", 0)
                                        .getString(p.journal, "");
                        if (!recorded.isEmpty()) {
                            terminal(a, p, "started".equals(recorded) ? "failed" : recorded);
                            clearPending(p);
                            return;
                        }
                        try {
                            JSONObject page = msg.optJSONObject("page");
                            if (page != null) {
                                p.page =
                                        CloudTvTvPages.prepare(
                                                a, CloudTvTvPages.parse(page), ownerGen);
                            } else {
                                // Older senders still submit the original direct-play payload.
                                p.s =
                                        s.site(
                                                msg.getString("lineId"),
                                                msg.getLong("publishedRevision"),
                                                ownerGen);
                                s.assertGeneration(ownerGen);
                                String vid = msg.getString("vodId");
                                Cms.Listing result =
                                        Cms.listing(SourceController.engine(a, p.s).detail(vid));
                                for (Cms.Video v : result.videos)
                                    if (vid.equals(v.id)) {
                                        p.v = v;
                                        break;
                                    }
                                if (p.v == null) throw new IllegalArgumentException();
                                for (Cms.Line l : p.v.lines)
                                    if (msg.getString("groupId").equals(l.name)) {
                                        if (p.line != null) throw new IllegalArgumentException();
                                        p.line = l;
                                    }
                                if (p.line == null) throw new IllegalArgumentException();
                                for (Cms.Episode e : p.line.episodes)
                                    if (msg.getString("episodeId").equals(e.name)) {
                                        if (p.ep != null) throw new IllegalArgumentException();
                                        p.ep = e;
                                    }
                                if (p.ep == null) throw new IllegalArgumentException();
                                p.position =
                                        (int)
                                                Math.min(
                                                        2147483647L,
                                                        Math.max(0, msg.getLong("positionMs")));
                            }
                            ui.post(() -> offer(a, p));
                            scheduleMonitor(a, p);
                        } catch (Exception invalid) {
                            terminal(a, p, "failed");
                            clearPending(p);
                            if (manual)
                                ui.post(
                                        () -> {
                                            if (valid(a, gen)) a.toast("无法打开推送的节目");
                                        });
                        }
                    } catch (Exception offline) {
                        if (manual)
                            ui.post(
                                    () -> {
                                        if (valid(a, gen)) a.toast("获取推送失败，请检查网络和登录状态");
                                    });
                    }
                });
    }

    // This timer maintains an existing lease and checks playback. It never claims new messages.
    private static void scheduleMonitor(MainActivity a, Pending p) {
        synchronized (lifecycle) {
            if (!valid(a, p.gen) || pending != p) return;
            scheduled = io.schedule(() -> monitor(a, p), 1000, TimeUnit.MILLISECONDS);
        }
    }

    private static void monitor(MainActivity a, Pending p) {
        if (!valid(a, p.gen) || pending != p) return;
        if (p.ownerGen != service(a).generation()) {
            clearPending(p);
            return;
        }
        if (System.currentTimeMillis() >= p.expires) {
            clearPending(p);
            ui.post(
                    () -> {
                        if (prompt != null) {
                            prompt.dismiss();
                            prompt = null;
                        }
                    });
            return;
        }
        try {
            if (System.currentTimeMillis() - p.lastRenew > 9000) {
                service(a)
                        .api(
                                p.ownerGen,
                                "pushes/" + p.id + "/renew",
                                "POST",
                                new JSONObject().put("lease", p.lease),
                                null)
                        .ok();
                p.lastRenew = System.currentTimeMillis();
            }
            if (p.started) ui.post(() -> checkFrame(a, p));
        } catch (Exception offline) {
            if (System.currentTimeMillis() - p.lastRenew > 25000) {
                clearPending(p);
                ui.post(
                        () -> {
                            if (prompt != null) {
                                prompt.dismiss();
                                prompt = null;
                            }
                        });
                return;
            }
        }
        scheduleMonitor(a, p);
    }

    private static void offer(MainActivity a, Pending p) {
        if (!valid(a, p.gen) || p.ownerGen != service(a).generation() || p != pending) return;
        if (a.player == null) {
            authorizeStart(a, p);
            return;
        }
        String message =
                p.page != null
                        ? "收到节目页面推送，是否打开？"
                        : p.v.title
                                + " · "
                                + p.ep.name
                                + "\n从 "
                                + p.position / 1000
                                + " 秒开始，是否替换当前影片？";
        prompt =
                new TvWebsiteDialog(a)
                        .setTitle(p.page != null ? "收到页面推送" : "收到接播请求")
                        .setMessage(message)
                        .setNegativeButton("继续原片", (d, w) -> done(a, p, "rejected"))
                        .setPositiveButton(
                                p.page != null ? "打开" : "接播", (d, w) -> authorizeStart(a, p))
                        .setOnCancelListener(d -> done(a, p, "rejected"))
                        .create();
        prompt.show();
    }

    private static void authorizeStart(MainActivity a, Pending p) {
        if (!valid(a, p.gen) || p.ownerGen != service(a).generation() || p != pending) return;
        io.execute(
                () -> {
                    try {
                        if (!valid(a, p.gen)
                                || p.ownerGen != service(a).generation()
                                || p != pending) return;
                        service(a)
                                .api(
                                        p.ownerGen,
                                        "pushes/" + p.id + "/renew",
                                        "POST",
                                        new JSONObject().put("lease", p.lease),
                                        null)
                                .ok();
                        p.lastRenew = System.currentTimeMillis();
                        if (!valid(a, p.gen)
                                || p.ownerGen != service(a).generation()
                                || p != pending) return;
                        if (p.lastRenew >= p.expires || CloudTvLanBridge.hasPending(a, p.ownerGen))
                            throw new java.io.IOException("配对失效或请求已过期");
                        // The durable marker is written off the UI thread before opening
                        // anything, so process death cannot replay the same push.
                        if (!WorkerPreferences.persist(
                                a.getSharedPreferences("cloudtv_tv_receipts", 0)
                                        .edit()
                                        .putString(p.journal, "started"))) {
                            ui.post(() -> done(a, p, "failed"));
                            return;
                        }
                        // Disk pressure can outlast the lease. Never turn a stale write into a
                        // launch.
                        if (!valid(a, p.gen)
                                || p.ownerGen != service(a).generation()
                                || p != pending) return;
                        if (System.currentTimeMillis() >= p.expires
                                || System.currentTimeMillis() - p.lastRenew >= 25000
                                || CloudTvLanBridge.hasPending(a, p.ownerGen))
                            throw new java.io.IOException("配对失效或请求已过期");
                        ui.post(() -> start(a, p));
                    } catch (Exception e) {
                        ui.post(
                                () -> {
                                    if (pending == p) {
                                        pending = null;
                                        if (valid(a, p.gen)
                                                && p.ownerGen == service(a).generation())
                                            a.toast("配对失效或请求已过期");
                                    }
                                });
                    }
                });
    }

    private static void start(MainActivity a, Pending p) {
        if (!valid(a, p.gen)
                || p.ownerGen != service(a).generation()
                || p != pending
                || p.started
                || System.currentTimeMillis() >= p.expires) return;
        // authorizeStart has already persisted the receipt on the IO worker.
        if (p.page != null) {
            p.started = true;
            done(a, p, CloudTvTvPages.open(a, p.page) ? "opened" : "failed");
            return;
        }
        try {
            p.started = true;
            p.previous = a.player;
            a.resumeAt = p.position == 0 ? -1 : p.position;
            a.activeLine = p.line;
            a.playerPage(p.s, p.v, p.ep);
        } catch (RuntimeException e) {
            done(a, p, "failed");
        }
    }

    private static void checkFrame(MainActivity a, Pending p) {
        if (!valid(a, p.gen) || p.ownerGen != service(a).generation() || p != pending || !p.started)
            return;
        MoviePlayer player = a.player;
        if (player == null
                || player == p.previous
                || a.activeEpisode != p.ep
                || !player.hasRenderedFirstFrameOnCurrentSurface()) return;
        if (Math.abs((long) player.getCurrentPosition() - p.position) > 7000) {
            player.seekTo(p.position);
            return;
        }
        done(a, p, "played");
    }

    private static void done(MainActivity a, Pending p, String status) {
        if (p != pending) return;
        pending = null;
        prompt = null;
        io.execute(() -> terminal(a, p, status));
    }

    private static void terminal(MainActivity a, Pending p, String status) {
        try {
            service(a).assertGeneration(p.ownerGen);
            if (p.journal != null
                    && !WorkerPreferences.persist(
                            a.getSharedPreferences("cloudtv_tv_receipts", 0)
                                    .edit()
                                    .putString(p.journal, status))) return;
            service(a).assertGeneration(p.ownerGen);
            if (System.currentTimeMillis() >= p.expires) return;
            service(a)
                    .api(
                            p.ownerGen,
                            "pushes/" + p.id + "/ack",
                            "POST",
                            new JSONObject().put("status", status).put("lease", p.lease),
                            null)
                    .ok();
            if (p.journal != null)
                a.getSharedPreferences("cloudtv_tv_receipts", 0).edit().remove(p.journal).apply();
        } catch (Exception ignored) {
            /* Keep the receipt to avoid replay after a failed acknowledgement. */
        }
    }

    private static void release(MainActivity a, Pending p) {
        try {
            service(a)
                    .api(
                            p.ownerGen,
                            "pushes/" + p.id + "/release",
                            "POST",
                            new JSONObject().put("lease", p.lease),
                            null)
                    .ok();
        } catch (Exception ignored) {
        }
    }

    static void openLibrary(MainActivity a) {
        TvWebsiteSources.choose(a);
    }

    static void show(MainActivity a) {
        if (a.privateMode) {
            a.toast("请先退出隐私空间");
            return;
        }
        TvAccountPage.open(a);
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
        prefsIo.execute(barrier);
        catalogIo.execute(barrier);
    }

    static void paired(MainActivity a) {
        /* Pairing does not fetch pending pushes. */
    }
}
