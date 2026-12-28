// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.Base64;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.pilipala.emby.EmbyLibrary;
import com.pilipala.marcomovie.hud.PlayerHudPrefs;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * TV QR-code controller for the Unified Persistent WeChat/Mobile Web Configuration Center
 * ({@link TvRemoteConfigServer}).
 *
 * <p>Unlike ephemeral dialogs that cut off the phone on dismiss, this controller hosts a single
 * app-lifecycle persistent LAN server that keeps running continuously after the TV QR dialog is
 * dismissed, survives {@code Activity.recreate()}, and never auto-expires. Users can explicitly
 * rotate the token or stop the background server at any time; entering Privacy Space or exiting the
 * TV app also shuts it down cleanly.
 */
final class TvRemoteConfigDialog {
    private static final Object SESSION_LOCK = new Object();
    private static volatile TvRemoteConfigServer persistentServer;
    private static volatile PersistentAdminDelegate persistentDelegate;
    private static volatile String persistentHost = "";
    private static volatile WeakReference<MainActivity> fallbackActivityRef =
            new WeakReference<>(null);
    private static final AtomicReference<WeakReference<TextView>> activeStatusTvRef =
            new AtomicReference<>(null);
    private static final AtomicReference<Runnable> activeOnDoneRef = new AtomicReference<>(null);
    private static final AtomicInteger activeDialogGen = new AtomicInteger(0);
    private static final ConcurrentHashMap<String, CopyOnWriteArrayList<Runnable>> TOPIC_LISTENERS =
            new ConcurrentHashMap<>();
    private static final AtomicBoolean dialogShowing = new AtomicBoolean(false);
    private static final AtomicBoolean pendingChanged = new AtomicBoolean(false);
    private static final AtomicBoolean pendingRecreate = new AtomicBoolean(false);
    private static volatile String lastStatusLine = "局域网持续在线 · 关闭此二维码后手机仍可继续配置";

    /** Registers a UI-thread listener notified whenever WeChat commits edits to {@code topic}. */
    static Closeable registerRemoteChangeListener(final String topic, final Runnable listener) {
        if (topic == null || topic.isEmpty() || listener == null) return () -> {};
        CopyOnWriteArrayList<Runnable> list = TOPIC_LISTENERS.get(topic);
        if (list == null) {
            CopyOnWriteArrayList<Runnable> created = new CopyOnWriteArrayList<>();
            CopyOnWriteArrayList<Runnable> prev = TOPIC_LISTENERS.putIfAbsent(topic, created);
            list = prev != null ? prev : created;
        }
        list.add(listener);
        final CopyOnWriteArrayList<Runnable> ref = list;
        return () -> ref.remove(listener);
    }

    private static void notifyTopicListeners(final String topic) {
        if (topic == null || topic.isEmpty()) return;
        final CopyOnWriteArrayList<Runnable> list = TOPIC_LISTENERS.get(topic);
        if (list == null || list.isEmpty()) return;
        MainActivity act = resolveLiveActivity();
        if (act == null || act.ui == null) return;
        act.ui.post(
                () -> {
                    if (act.isFinishing() || act.isDestroyed()) return;
                    for (Runnable r : list) {
                        try {
                            r.run();
                        } catch (Throwable ignored) {
                        }
                    }
                });
    }

    private TvRemoteConfigDialog() {}

    static boolean isPersistentRunning() {
        TvRemoteConfigServer srv = persistentServer;
        return srv != null && srv.isRunning();
    }

    static String runningAddress() {
        TvRemoteConfigServer srv = persistentServer;
        if (srv == null || !srv.isRunning()) return "";
        return srv.host() + ":" + srv.port();
    }

    static String tabDisplayName(String tab) {
        if (tab == null) return "全能配置中心";
        switch (tab.trim()) {
            case "nav":
                return "导航与首页板块";
            case "netdisk":
                return "网盘排序、盘搜与 AList";
            case "danmu":
                return "弹幕服务与屏蔽规则";
            case "live":
                return "直播源与频道排台";
            case "backup":
                return "壁纸与配置备份";
            case "sync":
                return "云同步与 Emby";
            case "subs":
                return "多仓与订阅源排序编辑";
            case "sites":
                return "源管理（线路排序与编辑）";
            case "health":
                return "一键核验与缓存清理";
            case "settings":
                return "全部电视设置";
            default:
                return "全能配置中心";
        }
    }

    /** Stops the persistent background LAN server explicitly (user action / app exit / privacy). */
    static void stopPersistentServer() {
        TvRemoteConfigServer toClose;
        synchronized (SESSION_LOCK) {
            toClose = persistentServer;
            persistentServer = null;
            persistentDelegate = null;
            persistentHost = "";
        }
        if (toClose != null) {
            try {
                toClose.close();
            } catch (Throwable ignored) {
            }
        }
        activeOnDoneRef.set(null);
        activeStatusTvRef.set(null);
        lastStatusLine = "后台配置服务已停止";
    }

    /** Called when switching into Privacy Space to isolate private sessions from LAN control. */
    static void onEnterPrivacySpace() {
        stopPersistentServer();
    }

    /**
     * Called from {@link MainActivity#onDestroy()}. Shuts down the server ONLY when the app is
     * genuinely finishing (not during {@code recreate()} or configuration change, so the phone
     * stays connected seamlessly when applying UI scale or theme updates).
     */
    static void onActivityDestroyed(MainActivity a) {
        if (a == null) return;
        if (a.isFinishing() && !a.switchingPrivacy && !a.isChangingConfigurations()) {
            MainActivity active = MainActivity.activeActivity;
            if (active == null || active == a) {
                stopPersistentServer();
            }
        }
    }

    /** Ensures the persistent LAN server is running and returns its deep-link URL for {@code tab}. */
    static String ensurePersistentUrl(MainActivity a, String tab) {
        if (a == null || a.isFinishing() || a.privateMode) return "";
        try {
            TvRemoteConfigServer srv = ensureServerRunning(a, false);
            return srv != null ? srv.urlForTab(tab) : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static TvRemoteConfigServer ensureServerRunning(MainActivity a, boolean forceRestart)
            throws Exception {
        String lanIp = PhoneConfigDialog.lanAddress();
        if (lanIp == null || lanIp.trim().isEmpty()) {
            throw new Exception("未检测到电视局域网 IP，请先连接 Wi-Fi 或有线网络。");
        }
        fallbackActivityRef = new WeakReference<>(a);
        synchronized (SESSION_LOCK) {
            if (!forceRestart
                    && persistentServer != null
                    && persistentServer.isRunning()
                    && lanIp.equals(persistentHost)) {
                return persistentServer;
            }
            if (persistentServer != null) {
                try {
                    persistentServer.close();
                } catch (Throwable ignored) {
                }
                persistentServer = null;
            }
            PersistentAdminDelegate del = new PersistentAdminDelegate();
            TvRemoteConfigServer srv = new TvRemoteConfigServer(lanIp, del);
            persistentDelegate = del;
            persistentServer = srv;
            persistentHost = lanIp;
            lastStatusLine = "局域网持久在线 · 关闭此二维码后手机仍可继续配置";
            return srv;
        }
    }

    static void show(final MainActivity a, final Runnable onDone) {
        show(a, "nav", onDone);
    }

    static void show(final MainActivity a, final String initialTab, final Runnable onDone) {
        if (a == null || a.isFinishing()) return;
        if (a.privateMode) {
            a.notice("隐私空间已隔离局域网扫码配置，请返回主空间后再使用。");
            return;
        }
        final String targetTab =
                initialTab == null || initialTab.trim().isEmpty() ? "nav" : initialTab.trim();
        final TvRemoteConfigServer server;
        try {
            server = ensureServerRunning(a, false);
        } catch (Exception err) {
            a.notice("启动手机扫码配置中心失败：" + a.message(err));
            return;
        }

        final int myGen = activeDialogGen.incrementAndGet();
        pendingChanged.set(false);
        pendingRecreate.set(false);
        activeOnDoneRef.set(onDone);

        final String url = server.urlForTab(targetTab);
        final int qrPx =
                Math.min(a.dp(206), Math.max(a.dp(156), Math.round(a.windowHeight() * 0.34f)));
        Bitmap qrBmp = null;
        try {
            qrBmp = TvQrInputHelper.renderQrBitmap(url, qrPx);
        } catch (Exception ignored) {
        }

        LinearLayout panel = a.row();
        panel.setGravity(Gravity.CENTER_VERTICAL);
        panel.setClipChildren(false);
        panel.setClipToPadding(false);
        panel.setPadding(a.dp(10), a.dp(8), a.dp(10), a.dp(8));

        // Left: QR Card
        LinearLayout leftCol = a.vertical();
        leftCol.setGravity(Gravity.CENTER_HORIZONTAL);
        leftCol.setPadding(a.dp(12), a.dp(12), a.dp(12), a.dp(12));
        leftCol.setBackground(TvV17Surface.rounded(0x3a161c26, a.dp(16), 0x26ffffff, 1));

        ImageView qrImg = new ImageView(a);
        qrImg.setTag("tv-remote-config-qr");
        qrImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
        GradientDrawable qrFrame = new GradientDrawable();
        qrFrame.setColor(Color.WHITE);
        qrFrame.setCornerRadius(a.dp(12));
        qrImg.setBackground(qrFrame);
        qrImg.setPadding(a.dp(8), a.dp(8), a.dp(8), a.dp(8));
        if (qrBmp != null) qrImg.setImageBitmap(qrBmp);
        leftCol.addView(qrImg, new LinearLayout.LayoutParams(qrPx, qrPx));
        a.gap(leftCol, 8);

        TextView qrHint = a.text("微信 / 手机浏览器扫码直达", 12f, MainActivity.WHITE);
        qrHint.setTypeface(null, Typeface.BOLD);
        qrHint.setGravity(Gravity.CENTER);
        leftCol.addView(qrHint);

        TextView persistBadge = a.text("● 持续在线 · 关码不断联", 11f, 0xff6ee7b7);
        persistBadge.setGravity(Gravity.CENTER);
        persistBadge.setPadding(a.dp(8), a.dp(3), a.dp(8), a.dp(3));
        persistBadge.setBackground(TvV17Surface.rounded(0x2630d158, a.dp(99), 0x4430d158, 1));
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(-2, -2);
        pbLp.topMargin = a.dp(5);
        leftCol.addView(persistBadge, pbLp);

        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(-2, -2);
        leftLp.rightMargin = a.dp(18);
        panel.addView(leftCol, leftLp);

        // Right: Unified persistent guide + live URL + live status
        LinearLayout rightCol = a.vertical();
        rightCol.setClipChildren(false);
        rightCol.setClipToPadding(false);

        TextView headline = a.text("扫码直达：" + tabDisplayName(targetTab), 16f, MainActivity.WHITE);
        headline.setTypeface(null, Typeface.BOLD);
        rightCol.addView(headline);
        a.gap(rightCol, 8);

        String[] bullets =
                new String[] {
                    "• 持久后台在线：扫码后可立即关闭本弹窗，手机端在局域网内持续可用、不限时不断联",
                    "• 首页与导航：切换首页海报来源（自动拉取 / 从订阅源拉取）、调整导航栏与首页板块排序",
                    "• 源与线路管理：触控拖拽排序多仓订阅源与片源线路、可视化编辑源地址与线路全部参数",
                    "• 网盘/弹幕/直播：配 PanSou 与 AList、danmu_api 弹幕与屏蔽词、直播排台、壁纸、云同步与备份"
                };
        for (String line : bullets) {
            TextView tv = a.text(line, 12.2f, 0xffd5deeb);
            tv.setLineSpacing(a.dp(2), 1f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = a.dp(4);
            rightCol.addView(tv, lp);
        }
        a.gap(rightCol, 6);

        TextView urlTv = a.text(url, 11.5f, 0xff7dd3fc);
        urlTv.setTag("tv-remote-config-url");
        urlTv.setSingleLine(true);
        urlTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        urlTv.setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(8));
        urlTv.setBackground(TvV17Surface.rounded(0x28000000, a.dp(10), 0x2cffffff, 1));
        rightCol.addView(urlTv, new LinearLayout.LayoutParams(-1, -2));
        a.gap(rightCol, 8);

        TextView statusTv = a.text(lastStatusLine, 12.2f, 0xff93c5fd);
        statusTv.setTag("tv-remote-config-status");
        activeStatusTvRef.set(new WeakReference<>(statusTv));
        rightCol.addView(statusTv);

        panel.addView(rightCol, new LinearLayout.LayoutParams(0, -2, 1f));

        final AppDialog dialog =
                new AppDialog.Builder(a)
                        .setTitle("微信扫码配置中心（持久在线）")
                        .setWide(true)
                        .setView(panel)
                        .setNeutralButton(
                                "停止后台服务",
                                (d, w) -> {
                                    stopPersistentServer();
                                    a.toast("已停止手机扫码后台配置服务");
                                    if (onDone != null) onDone.run();
                                })
                        .setPositiveButton(
                                "刷新令牌",
                                (d, w) -> {
                                    try {
                                        ensureServerRunning(a, true);
                                        a.toast("已刷新安全访问令牌，请重新扫码");
                                        show(a, targetTab, onDone);
                                    } catch (Exception err) {
                                        a.notice("刷新令牌失败：" + a.message(err));
                                    }
                                })
                        .setNegativeButton("关闭（保持在线）", null)
                        .setDefaultFocusButton(DialogInterface.BUTTON_NEGATIVE)
                        .create();

        dialogShowing.set(true);
        dialog.setOnDismissListener(
                d -> {
                    if (activeDialogGen.get() != myGen) {
                        // A newer QR dialog (e.g. token rotation) is already open; only clear
                        // this stale dialog's own window flag without clobbering active state.
                        try {
                            if (dialog.getWindow() != null) {
                                dialog.getWindow()
                                        .clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                            }
                        } catch (Throwable ignored) {
                        }
                        return;
                    }
                    dialogShowing.set(false);
                    activeStatusTvRef.set(null);
                    Runnable doneCb = activeOnDoneRef.getAndSet(null);
                    releaseKeepScreenOn(a, dialog);
                    // CRITICAL: DO NOT close persistentServer on dialog dismiss!
                    if (pendingRecreate.getAndSet(false)) {
                        a.recreate();
                    } else if (pendingChanged.getAndSet(false)) {
                        if (doneCb != null) doneCb.run();
                        else a.refresh();
                    }
                });
        dialog.show();
        acquireKeepScreenOn(a, dialog);
        if (dialog.getButton(DialogInterface.BUTTON_NEGATIVE) != null) {
            dialog.getButton(DialogInterface.BUTTON_NEGATIVE).requestFocus();
        }
    }

    private static void acquireKeepScreenOn(MainActivity a, AppDialog dialog) {
        try {
            if (dialog != null && dialog.getWindow() != null) {
                dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
            if (a != null && a.getWindow() != null) {
                a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void releaseKeepScreenOn(MainActivity a, AppDialog dialog) {
        try {
            if (dialog != null && dialog.getWindow() != null) {
                dialog.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
            if (a != null && a.player == null && a.getWindow() != null) {
                a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
        } catch (Throwable ignored) {
        }
    }

    private static MainActivity resolveLiveActivity() {
        MainActivity active = MainActivity.activeActivity;
        if (active != null && !active.isFinishing() && !active.isDestroyed()) {
            return active;
        }
        MainActivity fb = fallbackActivityRef != null ? fallbackActivityRef.get() : null;
        if (fb != null && !fb.isFinishing() && !fb.isDestroyed()) {
            return fb;
        }
        return null;
    }

    private static void publishRemoteUpdate(
            String msg, boolean requestRefresh, boolean requestRecreate) {
        lastStatusLine = "最近同步：" + msg;
        if (requestRecreate) pendingRecreate.set(true);
        if (requestRefresh) pendingChanged.set(true);
        MainActivity act = resolveLiveActivity();
        if (act == null || act.ui == null) return;
        act.ui.post(
                () -> {
                    if (act.isFinishing() || act.isDestroyed()) return;
                    WeakReference<TextView> tvRef = activeStatusTvRef.get();
                    TextView stv = tvRef != null ? tvRef.get() : null;
                    if (stv != null) {
                        stv.setText(lastStatusLine);
                        stv.setTextColor(0xff4ade80);
                    }
                    if (!dialogShowing.get()) {
                        act.toast("微信已同步：" + msg);
                        if (requestRecreate && pendingRecreate.getAndSet(false)) {
                            if (act.player == null) act.recreate();
                        } else if (requestRefresh && pendingChanged.getAndSet(false)) {
                            if (act.player == null) {
                                act.refresh();
                            }
                        }
                    }
                });
    }

    // ==================== Persistent Multi-Module AdminDelegate ====================

    private static final class PersistentAdminDelegate
            implements TvRemoteConfigServer.AdminDelegate {
        private volatile LiveCatalog.Catalog cachedLiveCatalog;
        private volatile boolean cachedLiveMerged;

        private MainActivity requireActivity() throws Exception {
            MainActivity act = resolveLiveActivity();
            if (act == null) throw new Exception("电视应用已退出或暂不可用");
            if (act.privateMode) throw new Exception("隐私空间已隔离局域网配置");
            return act;
        }

        private interface UiTask {
            void run(MainActivity a) throws Exception;
        }

        private void runOnUiSync(final UiTask task) throws Exception {
            final MainActivity a = requireActivity();
            if (a.ui == null) {
                task.run(a);
                return;
            }
            final CountDownLatch latch = new CountDownLatch(1);
            final AtomicReference<Throwable> err = new AtomicReference<>();
            a.ui.post(
                    () -> {
                        try {
                            if (!a.isFinishing() && !a.isDestroyed()) task.run(a);
                        } catch (Throwable t) {
                            err.set(t);
                        } finally {
                            latch.countDown();
                        }
                    });
            if (!latch.await(15, TimeUnit.SECONDS)) {
                throw new Exception("电视响应超时");
            }
            if (err.get() != null) {
                Throwable t = err.get();
                throw t instanceof Exception ? (Exception) t : new Exception(t);
            }
        }

        private JSONObject failMsg(String error) throws Exception {
            return new JSONObject().put("ok", false).put("error", error);
        }

        private JSONObject okMsg(String message) throws Exception {
            return new JSONObject().put("ok", true).put("message", message);
        }

        @Override
        public JSONObject buildStateJson() throws Exception {
            final MainActivity a = requireActivity();
            JSONObject root = new JSONObject();
            root.put("version", UpdateManager.installedVersion(a));
            root.put("privateMode", a.privateMode);
            String selectedKey = a.prefs != null ? a.prefs.getString(Prefs.SELECTED_SITE, "") : "";
            String currentSiteName = "";
            if (a.config != null && a.config.sites != null) {
                for (Cms.Site s : a.config.sites) {
                    if (s != null && selectedKey.equals(s.key)) {
                        currentSiteName = s.name;
                        break;
                    }
                }
            }
            root.put("currentSiteKey", selectedKey);
            root.put("currentSiteName", currentSiteName);

            // 1. Navigation & Home Sections
            JSONObject nav = new JSONObject();
            nav.put("mode", a.useLeftDock() ? 1 : 0);
            JSONObject navRaw = new JSONObject(TvNavConfig.toJson(TvNavConfig.load(a)));
            nav.put("items", navRaw.optJSONArray("items"));
            root.put("nav", nav);

            JSONArray homeSecs = new JSONArray();
            Set<String> hiddenSecs = TvHomeSections.hiddenIds(a);
            for (TvHomeSections.SectionSpec spec : TvHomeSections.orderedSpecs(a)) {
                homeSecs.put(
                        new JSONObject()
                                .put("id", spec.id)
                                .put("title", spec.title)
                                .put("description", spec.description)
                                .put("visible", !hiddenSecs.contains(spec.id)));
            }
            root.put("homeSections", homeSecs);
            root.put("homePosterSource", TvHomeSections.posterSource(a));

            // 2. Netdisk Priority, PanSou, Custom Pan APIs, Auto-Extracted & AList
            root.put("netdisk", buildNetdiskJson(a));

            // 3. Danmu & Blocklist + Online Subtitle APIs
            root.put("danmu", buildDanmuJson(a));
            root.put("subtitle", buildSubtitleJson(a));

            // 4. Live Sources & Prefs
            root.put("live", buildLiveJson(a));

            // 5. Wallpaper
            JSONObject wp = new JSONObject();
            wp.put("bgMode", HomeAmbient.effectiveBgMode(a));
            wp.put(
                    "ambientPercent",
                    a.prefs != null ? a.prefs.getInt(Prefs.TV_AMBIENT_PERCENT, 80) : 80);
            wp.put(
                    "glowPreset",
                    a.prefs != null
                            ? Prefs.clampGlowPreset(a.prefs.getInt(Prefs.TV_GLOW_PRESET, 0))
                            : 0);
            File wpFile = new File(a.getFilesDir(), "wallpaper.jpg");
            wp.put("hasCustomFile", wpFile.isFile() && wpFile.length() > 0L);
            root.put("wallpaper", wp);

            // 6. Sync (WebDAV + Emby)
            root.put("sync", buildSyncJson(a));

            // 7. Subscriptions & Depots
            JSONArray subsArr = new JSONArray();
            if (a.multiSourceStore != null && a.configStore != null && !a.privateMode) {
                ConfigLibrary lib = new ConfigLibrary(a.configStore.directory);
                String activeRaw = a.config != null && a.config.raw != null ? a.config.raw : "";
                String activeOrigin = a.configOrigin == null ? "" : a.configOrigin;
                TvMultiSourceStore.State st =
                        a.multiSourceStore.ensureMigrated(
                                lib, activeRaw, activeOrigin, selectedKey);
                for (TvMultiSourceStore.SubscriptionRecord r : st.subscriptions) {
                    JSONObject o = new JSONObject();
                    o.put("id", r.id);
                    o.put("name", r.name);
                    o.put("origin", r.origin == null ? "" : r.origin);
                    o.put("http", r.origin != null && Cms.isHttp(r.origin));
                    o.put("enabled", r.enabled);
                    o.put("current", r.enabled && r.id.equals(st.currentSubscriptionId));
                    o.put("totalSiteCount", r.totalSiteCount);
                    o.put("loadedSiteCount", r.loadedSiteCount);
                    o.put("lastError", r.lastError == null ? "" : r.lastError);
                    subsArr.put(o);
                }
            }
            root.put("subs", subsArr);

            JSONArray depotsArr = new JSONArray();
            if (a.config != null && a.config.depots != null) {
                for (int i = 0; i < a.config.depots.length(); i++) {
                    JSONObject d = a.config.depots.optJSONObject(i);
                    if (d == null) continue;
                    String dUrl = d.optString("url", "");
                    JSONObject out = new JSONObject();
                    out.put("name", d.optString("name", "子仓库 " + (i + 1)));
                    out.put("url", dUrl);
                    out.put("active", !dUrl.isEmpty() && dUrl.equals(a.config.origin));
                    depotsArr.put(out);
                }
            }
            root.put("depots", depotsArr);

            // 8. Sites & removed sites
            JSONArray sitesArr = new JSONArray();
            if (a.config != null && a.config.sites != null) {
                Set<String> overriddenIds = SourcePicker.overriddenSiteIds(a, a.config);
                for (Cms.Site s : a.config.sites) {
                    if (s == null) continue;
                    boolean avail = a.available(s);
                    String sid = s.siteId();
                    JSONObject o = new JSONObject();
                    o.put("key", s.key == null ? "" : s.key);
                    o.put("siteId", sid);
                    o.put("name", s.name == null ? "" : s.name);
                    o.put("group", SourcePicker.siteGroup(s));
                    o.put("api", s.api == null ? "" : s.api);
                    o.put("playUrl", s.playUrl == null ? "" : s.playUrl);
                    o.put("ext", s.ext == null ? "" : String.valueOf(s.ext));
                    o.put("searchable", s.searchable);
                    o.put("available", avail);
                    o.put("current", selectedKey.equals(s.key));
                    o.put("preferred", avail && SourcePreferences.isPreferred(a, s));
                    o.put(
                            "overridden",
                            overriddenIds.contains(sid)
                                    || (s.key != null && overriddenIds.contains(s.key)));
                    sitesArr.put(o);
                }
            }
            root.put("sites", sitesArr);

            JSONArray siteGroupsArr = new JSONArray();
            for (String g : SourcePicker.collectGroupsForAdmin(a.config)) {
                if (g != null && !g.trim().isEmpty()) siteGroupsArr.put(g.trim());
            }
            root.put("siteGroups", siteGroupsArr);

            List<Cms.Site> searchableSites = new ArrayList<>();
            if (a.config != null && a.config.sites != null) {
                for (Cms.Site s : a.config.sites) {
                    if (s != null && TvSourceCheck.eligible(a, s)) {
                        searchableSites.add(s);
                    }
                }
            }
            root.put("searchGroups", TvSearchGroupStore.buildAdminStateJson(a, searchableSites));

            JSONArray removedArr = new JSONArray();
            for (String[] pair : SourcePicker.listRemovedSitesProgrammatic(a)) {
                removedArr.put(new JSONObject().put("id", pair[0]).put("name", pair[1]));
            }
            root.put("removedSites", removedArr);

            // 9. Verify & Cache
            root.put("verify", TvSourceHealthTools.snapshot().toJson());
            root.put("cache", TvCacheManager.measure(a).toJson());
            root.put("cachePolicy", TvCacheManager.policyToJson(a));

            // 10. All TV Settings
            root.put("settings", buildSettingsJson(a));
            return root;
        }

        private JSONObject buildNetdiskJson(MainActivity a) throws Exception {
            JSONObject nd = new JSONObject();
            nd.put("driveOrder", TvNetdiskOrderStore.driveOrderToJson(a));
            boolean autoExt = PanSearchHub.isAutoExtractEnabled(a);
            boolean incVod = PanSearchHub.isIncludeNetdiskVodEnabled(a);
            nd.put("autoExtract", autoExt);
            nd.put("includeNetdiskVod", incVod);

            List<PanSearchHub.PanSouInstance> pansous = PanSearchHub.listPanSouInstances(a);
            JSONArray psArr = new JSONArray();
            for (PanSearchHub.PanSouInstance inst : pansous) {
                JSONObject o = inst.toJson();
                // Do not leak secret auth credentials back to browser state
                o.put("auth", inst.auth != null && !inst.auth.isEmpty() ? "***" : "");
                psArr.put(o);
            }
            nd.put("pansou", psArr);

            List<PanSearchHub.CustomPanApi> customApis = PanSearchHub.listCustomApis(a);
            JSONArray apiArr = new JSONArray();
            for (PanSearchHub.CustomPanApi api : customApis) {
                JSONObject o = api.toJson();
                o.put("headers", api.headers != null && !api.headers.isEmpty() ? "***" : "");
                apiArr.put(o);
            }
            nd.put("customApis", apiArr);

            // Combined ordered pan-search source list (PanSou + Custom APIs + Extracted)
            List<Cms.Site> allCandidates = new ArrayList<>();
            Map<String, String> kindMap = new java.util.HashMap<>();
            Map<String, Boolean> enabledMap = new java.util.HashMap<>();
            for (PanSearchHub.PanSouInstance inst : pansous) {
                Cms.Site s = inst.toSite();
                allCandidates.add(s);
                kindMap.put(s.key, "pansou");
                enabledMap.put(s.key, inst.enabled);
            }
            for (PanSearchHub.CustomPanApi api : customApis) {
                Cms.Site s = api.toSite();
                allCandidates.add(s);
                kindMap.put(s.key, "custom");
                enabledMap.put(s.key, api.enabled);
            }
            Set<String> disabledExt = PanSearchHub.getDisabledExtractedKeys(a);
            if (autoExt && a.config != null && a.config.sites != null) {
                List<Cms.Site> extracted =
                        PanSearchHub.extractAutoPanSitesFromSubscription(a, a.config.sites, incVod);
                for (Cms.Site s : extracted) {
                    if (s == null || kindMap.containsKey(s.key)) continue;
                    allCandidates.add(s);
                    kindMap.put(s.key, "extracted");
                    enabledMap.put(s.key, !disabledExt.contains(s.key));
                }
            }
            List<Cms.Site> ordered =
                    TvNetdiskOrderStore.applyPanSearchOrder(
                            allCandidates, TvNetdiskOrderStore.loadPanSearchOrder(a));
            JSONArray panOrdArr = new JSONArray();
            for (Cms.Site s : ordered) {
                panOrdArr.put(
                        new JSONObject()
                                .put("key", s.key == null ? "" : s.key)
                                .put("name", s.name == null ? "" : s.name)
                                .put("group", SourcePicker.siteGroup(s))
                                .put("kind", kindMap.get(s.key))
                                .put("enabled", Boolean.TRUE.equals(enabledMap.get(s.key))));
            }
            nd.put("panSearchSources", panOrdArr);

            JSONArray alistArr = new JSONArray();
            for (AlistEngine.MountConfig m : AlistAccounts.list(a)) {
                alistArr.put(
                        new JSONObject()
                                .put("id", m.id)
                                .put("name", m.name)
                                .put("baseUrl", m.baseUrl)
                                .put("rootPath", m.rootPath));
            }
            nd.put("alist", alistArr);
            return nd;
        }

        private JSONObject buildDanmuJson(MainActivity a) throws Exception {
            DanmuSettingsPanel.DanmuConfig dm = DanmuSettingsPanel.loadConfig(a, true);
            JSONObject d = new JSONObject();
            d.put("enabled", dm.enabled);
            d.put("defaultOn", a.prefs == null || a.prefs.getBoolean(Prefs.DANMAKU_DEFAULT, true));
            d.put("serverUrls", dm.serverUrls);
            d.put("serverCount", DandanplayProvider.parseConfiguredOrigins(dm.serverUrls).size());
            d.put("appId", dm.appId);
            d.put("hasSecret", dm.appSecret != null && !dm.appSecret.isEmpty());
            d.put("displayArea", dm.displayArea);
            d.put("fontSizeSp", Math.round(dm.fontSizeSp));
            d.put("speedMultiplier", dm.speedMultiplier);
            d.put("opacity", dm.opacity);
            d.put("maxRows", dm.maxRows);
            d.put("timeOffsetMs", dm.timeOffsetMs);
            d.put("showScroll", dm.showScroll);
            d.put("showTop", dm.showTop);
            d.put("showBottom", dm.showBottom);
            JSONArray blk = new JSONArray();
            for (String rule : dm.blockRules) blk.put(rule);
            d.put("blockRules", blk);
            return d;
        }

        private JSONObject buildSubtitleJson(MainActivity a) throws Exception {
            TvOnlineSubtitleService.Config cfg = TvOnlineSubtitleService.loadConfig(a);
            JSONObject s = new JSONObject();
            s.put("hasAssrtToken", cfg.hasAssrt());
            s.put("hasOpenSubtitlesKey", cfg.hasOpenSubtitles());
            s.put("customApiUrl", cfg.customApiUrl);
            s.put("hasCustomApiKey", !cfg.customApiKey.isEmpty());
            s.put("customApiName", cfg.customApiName);
            s.put("configuredCount", cfg.configuredCount());
            s.put("summary", cfg.summaryLabel());
            return s;
        }

        private JSONObject buildLiveJson(MainActivity a) throws Exception {
            JSONObject lv = new JSONObject();
            JSONArray customArr = new JSONArray();
            for (LiveQualityPolicy.CustomLiveSource c : TvLiveSourceManager.custom(a.prefs)) {
                customArr.put(new JSONObject().put("name", c.name).put("url", c.url));
            }
            lv.put("customSources", customArr);

            Set<String> disabledFeeds =
                    a.prefs != null
                            ? a.prefs.getStringSet(
                                    Prefs.TV_DISABLED_LIVE_FEEDS, Collections.emptySet())
                            : Collections.emptySet();
            JSONArray subArr = new JSONArray();
            Set<String> seen = new LinkedHashSet<>();
            for (LiveCatalog.Source feed : LiveController.subscriptionFeeds(a)) {
                String id = LiveController.liveFeedId(feed);
                if (!seen.add(id)) continue;
                subArr.put(
                        new JSONObject()
                                .put("id", id)
                                .put("owner", TvLiveGuideLayout.safeName(feed.owner, "当前订阅"))
                                .put("name", TvLiveGuideLayout.safeName(feed.name, "直播源"))
                                .put(
                                        "enabled",
                                        disabledFeeds == null || !disabledFeeds.contains(id)));
            }
            lv.put("subFeeds", subArr);
            lv.put("epgUrl", a.prefs != null ? a.prefs.getString(Prefs.LIVE_EPG_URL, "") : "");
            lv.put("udpxyUrl", a.prefs != null ? a.prefs.getString(Prefs.LIVE_UDPXY_URL, "") : "");
            lv.put(
                    "highQuality",
                    a.prefs == null || a.prefs.getBoolean(Prefs.LIVE_HIGH_QUALITY, true));
            lv.put(
                    "mergeSources",
                    a.prefs == null || a.prefs.getBoolean(Prefs.LIVE_MERGE_SOURCES, true));
            LiveLineMemory mem = LiveController.lineMemory(a);
            lv.put("mergeSameName", mem.mergeSameName());
            lv.put("autoPlayLast", mem.autoPlayLastChannel());
            return lv;
        }

        private JSONObject buildSyncJson(MainActivity a) throws Exception {
            JSONObject sy = new JSONObject();
            JSONObject wd = new JSONObject();
            String url = a.prefs != null ? a.prefs.getString(Prefs.WEBDAV_URL, "") : "";
            String user = a.prefs != null ? a.prefs.getString(Prefs.WEBDAV_USER, "") : "";
            String storedPass = "";
            try {
                storedPass = SecureStorage.getWebdavPass(a.getApplicationContext());
            } catch (Throwable ignored) {
            }
            wd.put("url", url);
            wd.put("user", user);
            wd.put("configured", !url.trim().isEmpty());
            wd.put("hasPassword", storedPass != null && !storedPass.isEmpty());
            wd.put("auto", CloudSyncDialog.isAutoEnabled(a));
            wd.put("syncSubs", CloudSyncDialog.isSyncSubscriptionsEnabled(a));
            wd.put("syncHistory", CloudSyncDialog.isSyncHistoryEnabled(a));
            wd.put("summary", CloudSyncDialog.statusSummary(a));
            sy.put("webdav", wd);

            JSONArray embyArr = new JSONArray();
            SharedPreferences emSp = a.getSharedPreferences("emby.accounts", 0);
            Set<String> localKeys = emSp.getAll().keySet();
            List<Cms.Site> curSites = a.config == null ? Collections.emptyList() : a.config.sites;
            for (Cms.Site site : TvMediaLibraryPicker.embySites(curSites, localKeys)) {
                boolean connected = localKeys.contains(site.api);
                String serverStr = "";
                String uname = "";
                if (connected) {
                    try {
                        JSONObject sess = new JSONObject(emSp.getString(site.api, "{}"));
                        serverStr = sess.optString("base", sess.optString("server", ""));
                        uname = sess.optString("username", "");
                    } catch (Throwable ignored) {
                    }
                }
                embyArr.put(
                        new JSONObject()
                                .put("api", site.api)
                                .put("name", site.name == null ? "Emby 媒体库" : site.name)
                                .put("connected", connected)
                                .put("server", serverStr)
                                .put("username", uname));
            }
            sy.put("emby", embyArr);
            return sy;
        }

        // ==================== New 7-Module POST Handlers ====================

        @Override
        public JSONObject handleHomeAction(JSONObject body) throws Exception {
            String action = body.optString("action", "save").trim();
            if ("setPosterSource".equals(action)) {
                final int nextSource =
                        TvHomeSections.normalizePosterSource(
                                body.optInt("posterSource", TvHomeSections.POSTER_SOURCE_AUTO));
                runOnUiSync(act -> TvHomeSections.setPosterSource(act, nextSource));
                String label = TvHomeSections.posterSourceLabel(nextSource);
                publishRemoteUpdate("首页海报来源已切换为「" + label + "」", true, false);
                return okMsg("首页海报来源已切换为：" + label + " ✓");
            }
            if ("reset".equals(action)) {
                runOnUiSync(TvHomeSections::reset);
                publishRemoteUpdate("已恢复默认首页板块与海报来源", true, false);
                return okMsg("已恢复默认首页板块与海报来源 ✓");
            }
            JSONArray ordArr = body.optJSONArray("order");
            List<String> order = new ArrayList<>();
            if (ordArr != null) {
                for (int i = 0; i < ordArr.length(); i++) {
                    String id = ordArr.optString(i, "").trim();
                    if (!id.isEmpty()) order.add(id);
                }
            }
            JSONArray hidArr = body.optJSONArray("hidden");
            Set<String> hidden = new LinkedHashSet<>();
            if (hidArr != null) {
                for (int i = 0; i < hidArr.length(); i++) {
                    String id = hidArr.optString(i, "").trim();
                    if (!id.isEmpty()) hidden.add(id);
                }
            }
            final boolean hasPosterSource = body.has("posterSource");
            final int posterSourceVal =
                    TvHomeSections.normalizePosterSource(
                            body.optInt("posterSource", TvHomeSections.POSTER_SOURCE_AUTO));
            final AtomicBoolean ok = new AtomicBoolean(false);
            runOnUiSync(
                    act -> {
                        ok.set(TvHomeSections.saveState(act, order, hidden));
                        if (ok.get() && hasPosterSource) {
                            TvHomeSections.setPosterSource(act, posterSourceVal);
                        }
                    });
            if (!ok.get()) throw new Exception("至少需要保留 1 个可见的首页板块");
            publishRemoteUpdate("已更新首页板块顺序与显隐", true, false);
            return okMsg("首页板块已同步到电视 ✓");
        }

        @Override
        public JSONObject handleNetdiskAction(JSONObject body) throws Exception {
            final MainActivity a = requireActivity();
            String action = body.optString("action", "").trim();
            if ("saveDriveOrder".equals(action)) {
                JSONArray arr = body.optJSONArray("order");
                List<String> keys = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) keys.add(arr.optString(i, ""));
                }
                runOnUiSync(act -> TvNetdiskOrderStore.saveDriveOrder(act, keys));
                publishRemoteUpdate("已更新网盘优先顺序", true, false);
                return okMsg("网盘优先顺序已保存：" + TvNetdiskOrderStore.driveSummary(a, 5));
            }
            if ("resetDriveOrder".equals(action)) {
                runOnUiSync(TvNetdiskOrderStore::resetDriveOrder);
                publishRemoteUpdate("已恢复默认网盘优先顺序", true, false);
                return okMsg("已恢复默认网盘优先顺序 ✓");
            }
            if ("savePanSearchOrder".equals(action)) {
                JSONArray arr = body.optJSONArray("order");
                List<String> keys = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        String k = arr.optString(i, "").trim();
                        if (!k.isEmpty()) keys.add(k);
                    }
                }
                runOnUiSync(act -> TvNetdiskOrderStore.savePanSearchOrder(act, keys));
                publishRemoteUpdate("已更新网盘搜索排序", false, false);
                return okMsg("网盘搜索顺序已保存 ✓");
            }
            if ("resetPanSearchOrder".equals(action)) {
                runOnUiSync(TvNetdiskOrderStore::resetPanSearchOrder);
                publishRemoteUpdate("已恢复默认网盘搜索排序", false, false);
                return okMsg("已恢复默认网盘搜索顺序 ✓");
            }
            if ("setPanFlags".equals(action)) {
                String field = body.optString("field", "");
                boolean enabled = body.optBoolean("enabled", true);
                runOnUiSync(
                        act -> {
                            if ("autoExtract".equals(field)) {
                                PanSearchHub.setAutoExtractEnabled(act, enabled);
                            } else if ("includeNetdiskVod".equals(field)) {
                                PanSearchHub.setIncludeNetdiskVodEnabled(act, enabled);
                            }
                            synchronized (act) {
                                act.engineEpoch++;
                            }
                            if (act.searchScreen != null) {
                                act.searchScreen.onPanSearchConfigChanged();
                            }
                        });
                publishRemoteUpdate("已更新盘搜自动提取设置", false, false);
                return okMsg("已保存盘搜提取设置 ✓");
            }
            if ("toggleExtracted".equals(action)) {
                String key = body.optString("key", "").trim();
                boolean enabled = body.optBoolean("enabled", true);
                if (key.isEmpty()) throw new Exception("缺少站点标识");
                runOnUiSync(act -> PanSearchHub.setExtractedSiteEnabled(act, key, enabled));
                publishRemoteUpdate(enabled ? "已启用盘搜站点" : "已停用盘搜站点", false, false);
                return okMsg(enabled ? "已启用该盘搜站点 ✓" : "已停用该盘搜站点 ✓");
            }
            if ("addPanSou".equals(action)) {
                String norm = PanSearchHub.normalizePanSouBaseUrl(body.optString("baseUrl", ""));
                if (norm.isEmpty()) throw new Exception("请输入有效的 PanSou 服务地址");
                final PanSearchHub.PanSouInstance inst = new PanSearchHub.PanSouInstance();
                inst.id = UUID.randomUUID().toString().substring(0, 8);
                inst.baseUrl = norm;
                String nm = body.optString("name", "").trim();
                inst.name = nm.isEmpty() ? norm : nm;
                inst.auth = body.optString("auth", "").trim();
                inst.cloudTypes = body.optString("cloudTypes", "").trim();
                inst.enabled = true;
                runOnUiSync(
                        act -> {
                            List<PanSearchHub.PanSouInstance> all =
                                    PanSearchHub.listPanSouInstances(act);
                            all.add(inst);
                            PanSearchHub.savePanSouInstances(act, all);
                            synchronized (act) {
                                act.engineEpoch++;
                            }
                            if (act.searchScreen != null) {
                                act.searchScreen.onPanSearchConfigChanged();
                            }
                        });
                publishRemoteUpdate("已添加 PanSou：" + inst.name, false, false);
                return okMsg("已添加 PanSou 并启用 ✓");
            }
            if ("togglePanSou".equals(action) || "deletePanSou".equals(action)) {
                String id = body.optString("id", "").trim();
                boolean en = body.optBoolean("enabled", true);
                runOnUiSync(
                        act -> {
                            List<PanSearchHub.PanSouInstance> all =
                                    PanSearchHub.listPanSouInstances(act);
                            for (Iterator<PanSearchHub.PanSouInstance> it = all.iterator();
                                    it.hasNext(); ) {
                                PanSearchHub.PanSouInstance item = it.next();
                                if (id.equals(item.id)) {
                                    if ("deletePanSou".equals(action)) it.remove();
                                    else item.enabled = en;
                                }
                            }
                            PanSearchHub.savePanSouInstances(act, all);
                            synchronized (act) {
                                act.engineEpoch++;
                            }
                            if (act.searchScreen != null) {
                                act.searchScreen.onPanSearchConfigChanged();
                            }
                        });
                publishRemoteUpdate("已更新 PanSou 列表", false, false);
                return okMsg("deletePanSou".equals(action) ? "已删除 PanSou ✓" : "已更新状态 ✓");
            }
            if ("testPanSou".equals(action)) {
                String norm = PanSearchHub.normalizePanSouBaseUrl(body.optString("baseUrl", ""));
                if (norm.isEmpty()) throw new Exception("PanSou 地址无效");
                PanSearchHub.PanSouInstance probe = new PanSearchHub.PanSouInstance();
                probe.id = "probe";
                probe.baseUrl = norm;
                probe.auth = body.optString("auth", "").trim();
                probe.cloudTypes = body.optString("cloudTypes", "").trim();
                int hits = PanSearchHub.executePanSouSearch(probe, "流浪地球", 1).size();
                return okMsg("PanSou 连接正常，测试命中 " + hits + " 条网盘分享结果");
            }
            if ("addCustomApi".equals(action)) {
                String rawUrl = body.optString("url", "").trim();
                if (rawUrl.isEmpty()) throw new Exception("接口地址不能为空");
                if (rawUrl.startsWith("{") || rawUrl.startsWith("[")) {
                    final String jsonPayload = rawUrl;
                    final int[] count = {0};
                    runOnUiSync(act -> count[0] = PanSearchHub.importJsonConfig(act, jsonPayload));
                    if (count[0] <= 0) throw new Exception("JSON 格式无效或未识别到有效盘搜接口");
                    publishRemoteUpdate("已从 JSON 导入 " + count[0] + " 个盘搜接口", false, false);
                    return okMsg("已导入 " + count[0] + " 个盘搜接口 ✓");
                }
                if (!rawUrl.toLowerCase(Locale.ROOT).startsWith("http://")
                        && !rawUrl.toLowerCase(Locale.ROOT).startsWith("https://")) {
                    rawUrl = "https://" + rawUrl;
                }
                final PanSearchHub.CustomPanApi api = new PanSearchHub.CustomPanApi();
                api.id = UUID.randomUUID().toString().substring(0, 8);
                api.url = rawUrl;
                String nm = body.optString("name", "").trim();
                api.name = nm.isEmpty() ? rawUrl : nm;
                api.method =
                        "POST".equalsIgnoreCase(body.optString("method", "GET")) ? "POST" : "GET";
                api.headers = body.optString("headers", "").trim();
                api.bodyTemplate = body.optString("bodyTemplate", "").trim();
                api.enabled = true;
                runOnUiSync(
                        act -> {
                            List<PanSearchHub.CustomPanApi> all = PanSearchHub.listCustomApis(act);
                            all.add(api);
                            PanSearchHub.saveCustomApis(act, all);
                            synchronized (act) {
                                act.engineEpoch++;
                            }
                            if (act.searchScreen != null) {
                                act.searchScreen.onPanSearchConfigChanged();
                            }
                        });
                publishRemoteUpdate("已添加自定义盘搜：" + api.name, false, false);
                return okMsg("已添加自定义盘搜接口 ✓");
            }
            if ("toggleCustomApi".equals(action) || "deleteCustomApi".equals(action)) {
                String id = body.optString("id", "").trim();
                boolean en = body.optBoolean("enabled", true);
                runOnUiSync(
                        act -> {
                            List<PanSearchHub.CustomPanApi> all = PanSearchHub.listCustomApis(act);
                            for (Iterator<PanSearchHub.CustomPanApi> it = all.iterator();
                                    it.hasNext(); ) {
                                PanSearchHub.CustomPanApi item = it.next();
                                if (id.equals(item.id)) {
                                    if ("deleteCustomApi".equals(action)) it.remove();
                                    else item.enabled = en;
                                }
                            }
                            PanSearchHub.saveCustomApis(act, all);
                            synchronized (act) {
                                act.engineEpoch++;
                            }
                            if (act.searchScreen != null) {
                                act.searchScreen.onPanSearchConfigChanged();
                            }
                        });
                publishRemoteUpdate("已更新自定义盘搜接口", false, false);
                return okMsg("deleteCustomApi".equals(action) ? "已删除接口 ✓" : "已更新状态 ✓");
            }
            if ("testCustomApi".equals(action)) {
                String rawUrl = body.optString("url", "").trim();
                if (rawUrl.isEmpty()) throw new Exception("接口地址为空");
                if (!rawUrl.toLowerCase(Locale.ROOT).startsWith("http://")
                        && !rawUrl.toLowerCase(Locale.ROOT).startsWith("https://")) {
                    rawUrl = "https://" + rawUrl;
                }
                PanSearchHub.CustomPanApi probe = new PanSearchHub.CustomPanApi();
                probe.id = "probe";
                probe.url = rawUrl;
                probe.method =
                        "POST".equalsIgnoreCase(body.optString("method", "GET")) ? "POST" : "GET";
                probe.headers = body.optString("headers", "").trim();
                probe.bodyTemplate = body.optString("bodyTemplate", "").trim();
                int hits = PanSearchHub.executeCustomApiSearch(probe, "流浪地球", 1).size();
                return okMsg("自定义接口测试通过，解析出 " + hits + " 条资源");
            }
            if ("addAlist".equals(action)) {
                String rawUrl = body.optString("baseUrl", "").trim();
                if (rawUrl.isEmpty()) throw new Exception("请填写 AList 服务地址");
                if (!rawUrl.toLowerCase(Locale.ROOT).startsWith("http://")
                        && !rawUrl.toLowerCase(Locale.ROOT).startsWith("https://")) {
                    rawUrl = "http://" + rawUrl;
                }
                String normUrl = AlistEngine.normalizeBaseUrl(rawUrl);
                if (!Cms.isHttp(normUrl)) throw new Exception("AList 服务地址格式无效");
                final AlistEngine.MountConfig candidate =
                        new AlistEngine.MountConfig(
                                "",
                                body.optString("name", "").trim(),
                                normUrl,
                                body.optString("rootPath", "/").trim(),
                                body.optString("username", "").trim(),
                                body.optString("password", ""),
                                body.optString("token", "").trim(),
                                body.optString("folderPassword", ""));
                int itemCount = new AlistEngine.Client(candidate).testConnection();
                runOnUiSync(
                        act -> {
                            AlistAccounts.save(act, candidate);
                            try {
                                JSONObject siteJson = AlistAccounts.toSiteJson(candidate);
                                SourceController.mergeOrSaveConfig(
                                        act,
                                        Cms.parseConfig(
                                                new JSONObject()
                                                        .put("sites", new JSONArray().put(siteJson))
                                                        .toString(),
                                                ""),
                                        "",
                                        true);
                            } catch (Exception ignored) {
                            }
                        });
                publishRemoteUpdate("已挂载 AList「" + candidate.name + "」", true, false);
                return okMsg("AList「" + candidate.name + "」挂载成功（读取到 " + itemCount + " 项内容）");
            }
            if ("deleteAlist".equals(action)) {
                String id = body.optString("id", "").trim();
                final AlistEngine.MountConfig found = AlistAccounts.find(a, id);
                runOnUiSync(
                        act -> {
                            AlistAccounts.remove(act, id);
                            if (found != null)
                                AlistAccounts.removeMountFromActiveConfig(act, found);
                        });
                publishRemoteUpdate("已移除 AList 挂载", true, false);
                return okMsg("已移除 AList 挂载 ✓");
            }
            throw new Exception("未知的网盘/盘搜操作：" + action);
        }

        @Override
        public JSONObject handleSubtitleAction(JSONObject body) throws Exception {
            final MainActivity a = requireActivity();
            if (a.privateMode) {
                throw new Exception("隐私空间模式下不可修改或测试在线字幕配置");
            }
            String action = body.optString("action", "save").trim();
            final TvOnlineSubtitleService.Config existing = TvOnlineSubtitleService.loadConfig(a);
            if ("clear".equals(action)) {
                runOnUiSync(TvOnlineSubtitleService::clearConfig);
                publishRemoteUpdate("已清空在线字幕 API 配置", false, false);
                return okMsg("已清空在线字幕 API 配置 ✓");
            }
            String assrtInput =
                    TvOnlineSubtitleService.cleanSecret(body.optString("assrtToken", ""));
            String osInput =
                    TvOnlineSubtitleService.cleanSecret(body.optString("openSubtitlesKey", ""));
            boolean clearAssrt = body.optBoolean("clearAssrt", false);
            boolean clearOs = body.optBoolean("clearOpenSubtitles", false);
            String finalAssrt =
                    clearAssrt ? "" : (!assrtInput.isEmpty() ? assrtInput : existing.assrtToken);
            String finalOs =
                    clearOs ? "" : (!osInput.isEmpty() ? osInput : existing.openSubtitlesKey);
            String rawCustomUrl =
                    body.has("customApiUrl")
                            ? body.optString("customApiUrl", "").trim()
                            : existing.customApiUrl;
            String customKeyInput =
                    TvOnlineSubtitleService.cleanSecret(body.optString("customApiKey", ""));
            String finalCustomKey =
                    rawCustomUrl.isEmpty()
                            ? ""
                            : (!customKeyInput.isEmpty() ? customKeyInput : existing.customApiKey);
            String customName =
                    body.has("customApiName")
                            ? body.optString("customApiName", "").trim()
                            : existing.customApiName;
            final TvOnlineSubtitleService.Config candidate =
                    new TvOnlineSubtitleService.Config(
                            finalAssrt, finalOs, rawCustomUrl, finalCustomKey, customName);
            if ("test".equals(action)) {
                if (!candidate.hasAnyProvider()) {
                    throw new Exception("请先填写至少一个字幕 API Token 或接口地址");
                }
                List<TvOnlineSubtitleService.ProbeResult> probes =
                        TvOnlineSubtitleService.testConnectivitySync(candidate);
                JSONArray arr = new JSONArray();
                int okCnt = 0;
                for (TvOnlineSubtitleService.ProbeResult pr : probes) {
                    if (pr.ok) okCnt++;
                    arr.put(
                            new JSONObject()
                                    .put("provider", pr.provider)
                                    .put("ok", pr.ok)
                                    .put("message", pr.message)
                                    .put("latencyMs", pr.latencyMs));
                }
                return new JSONObject().put("ok", true).put("okCount", okCnt).put("results", arr);
            }
            if (!rawCustomUrl.isEmpty() && candidate.customApiUrl.isEmpty()) {
                throw new Exception("自定义字幕 API 地址格式无效，请以 http:// 或 https:// 开头");
            }
            runOnUiSync(
                    act ->
                            TvOnlineSubtitleService.saveConfig(
                                    act,
                                    candidate.assrtToken,
                                    candidate.openSubtitlesKey,
                                    candidate.customApiUrl,
                                    candidate.customApiKey,
                                    candidate.customApiName));
            publishRemoteUpdate("已更新在线字幕 API 配置", false, false);
            return okMsg("已保存在线字幕 API：" + candidate.summaryLabel());
        }

        @Override
        public JSONObject handleDanmuAction(JSONObject body) throws Exception {
            final MainActivity a = requireActivity();
            String action = body.optString("action", "save").trim();
            if ("test".equals(action)) {
                String rawUrls = body.optString("serverUrls", "").trim();
                List<String> lines = new ArrayList<>();
                for (String ln : rawUrls.split("\\r?\\n")) {
                    String t = ln.trim();
                    if (!t.isEmpty()) lines.add(t);
                }
                if (lines.isEmpty()) throw new Exception("请至少填写 1 个弹幕服务地址");
                DanmuSettingsPanel.DanmuConfig cur = DanmuSettingsPanel.loadConfig(a, true);
                DanmuSettingsPanel.DanmuConfig.Builder b = cur.toBuilder();
                b.serverUrls = rawUrls;
                if (body.has("appId")) b.appId = body.optString("appId", "").trim();
                String newSec = body.optString("appSecret", "").trim();
                if (!newSec.isEmpty()) b.appSecret = newSec;
                DandanplayProvider provider = b.build().createProvider();
                JSONArray results = new JSONArray();
                int okCnt = 0;
                for (int i = 0; i < Math.min(lines.size(), DandanplayProvider.MAX_SERVERS); i++) {
                    String candidate = lines.get(i);
                    if (!candidate.toLowerCase(Locale.ROOT).startsWith("http://")
                            && !candidate.toLowerCase(Locale.ROOT).startsWith("https://")) {
                        candidate = "https://" + candidate;
                    }
                    DandanplayProvider.ProbeResult pr =
                            provider.testOriginConnection(candidate, null);
                    if (pr.ok) okCnt++;
                    results.put(
                            new JSONObject()
                                    .put(
                                            "origin",
                                            pr.normalizedOrigin.isEmpty()
                                                    ? candidate
                                                    : pr.normalizedOrigin)
                                    .put("ok", pr.ok)
                                    .put("httpStatus", pr.httpStatus)
                                    .put("latencyMs", pr.latencyMs)
                                    .put("sampleHits", pr.sampleHits)
                                    .put("detail", pr.detail));
                }
                return new JSONObject()
                        .put("ok", true)
                        .put("okCount", okCnt)
                        .put("results", results);
            }
            if ("addBlocks".equals(action)) {
                String raw = body.optString("rules", "");
                List<String> incoming = new ArrayList<>();
                for (String ln : raw.split("\\r?\\n")) {
                    String t = ln.trim();
                    if (t.isEmpty()) continue;
                    if (t.length() >= 3 && t.startsWith("/") && t.endsWith("/")) {
                        t = "re:" + t.substring(1, t.length() - 1);
                    }
                    DanmuProvider.BlockFilter.ValidationResult vr =
                            DanmuProvider.BlockFilter.validateRule(t);
                    if (!vr.valid) {
                        throw new Exception("规则「" + t + "」无效：" + vr.error);
                    }
                    incoming.add(t);
                }
                if (incoming.isEmpty()) throw new Exception("请输入有效的屏蔽词");
                final int[] addedCount = {0};
                runOnUiSync(
                        act -> {
                            DanmuSettingsPanel.DanmuConfig cur =
                                    DanmuSettingsPanel.loadConfig(act, true);
                            List<String> merged = new ArrayList<>(cur.blockRules);
                            for (String r : incoming) {
                                if (!merged.contains(r)) {
                                    merged.add(r);
                                    addedCount[0]++;
                                }
                            }
                            DanmuSettingsPanel.DanmuConfig.Builder b = cur.toBuilder();
                            b.blockRules = merged;
                            DanmuSettingsPanel.saveConfig(act, b.build());
                        });
                publishRemoteUpdate("已添加 " + addedCount[0] + " 条弹幕屏蔽规则", false, false);
                return okMsg("已添加 " + addedCount[0] + " 条屏蔽规则 ✓");
            }
            if ("removeBlock".equals(action)) {
                int idx = body.optInt("index", -1);
                runOnUiSync(
                        act -> {
                            DanmuSettingsPanel.DanmuConfig cur =
                                    DanmuSettingsPanel.loadConfig(act, true);
                            List<String> next = new ArrayList<>(cur.blockRules);
                            if (idx >= 0 && idx < next.size()) next.remove(idx);
                            DanmuSettingsPanel.DanmuConfig.Builder b = cur.toBuilder();
                            b.blockRules = next;
                            DanmuSettingsPanel.saveConfig(act, b.build());
                        });
                publishRemoteUpdate("已删除弹幕屏蔽规则", false, false);
                return okMsg("已删除屏蔽规则 ✓");
            }
            if ("clearBlocks".equals(action)) {
                runOnUiSync(
                        act -> {
                            DanmuSettingsPanel.DanmuConfig cur =
                                    DanmuSettingsPanel.loadConfig(act, true);
                            DanmuSettingsPanel.DanmuConfig.Builder b = cur.toBuilder();
                            b.blockRules = Collections.emptyList();
                            DanmuSettingsPanel.saveConfig(act, b.build());
                        });
                publishRemoteUpdate("已清空全部弹幕屏蔽规则", false, false);
                return okMsg("已清空屏蔽规则 ✓");
            }
            // Default: save danmu config
            runOnUiSync(
                    act -> {
                        DanmuSettingsPanel.DanmuConfig cur =
                                DanmuSettingsPanel.loadConfig(act, true);
                        DanmuSettingsPanel.DanmuConfig.Builder b = cur.toBuilder();
                        if (body.has("enabled")) b.enabled = body.optBoolean("enabled", b.enabled);
                        if (body.has("serverUrls")) {
                            StringBuilder normLines = new StringBuilder();
                            for (String ln : body.optString("serverUrls", "").split("\\r?\\n")) {
                                String t = ln.trim();
                                if (t.isEmpty()) continue;
                                if (!t.toLowerCase(Locale.ROOT).startsWith("http://")
                                        && !t.toLowerCase(Locale.ROOT).startsWith("https://")) {
                                    t = "https://" + t;
                                }
                                if (normLines.length() > 0) normLines.append('\n');
                                normLines.append(t);
                            }
                            b.serverUrls = normLines.toString();
                        }
                        if (body.has("appId")) b.appId = body.optString("appId", "").trim();
                        if (body.has("appSecret")) {
                            String sec = body.optString("appSecret", "").trim();
                            if (!sec.isEmpty()) b.appSecret = sec;
                        }
                        if (body.has("displayArea"))
                            b.displayArea = (float) body.optDouble("displayArea", b.displayArea);
                        if (body.has("maxRows")) b.maxRows = body.optInt("maxRows", b.maxRows);
                        if (body.has("fontSizeSp"))
                            b.fontSizeSp = (float) body.optDouble("fontSizeSp", b.fontSizeSp);
                        if (body.has("speedMultiplier"))
                            b.speedMultiplier =
                                    (float) body.optDouble("speedMultiplier", b.speedMultiplier);
                        if (body.has("opacity"))
                            b.opacity = (float) body.optDouble("opacity", b.opacity);
                        if (body.has("timeOffsetMs"))
                            b.timeOffsetMs = body.optLong("timeOffsetMs", b.timeOffsetMs);
                        if (body.has("showScroll"))
                            b.showScroll = body.optBoolean("showScroll", b.showScroll);
                        if (body.has("showTop")) b.showTop = body.optBoolean("showTop", b.showTop);
                        if (body.has("showBottom"))
                            b.showBottom = body.optBoolean("showBottom", b.showBottom);
                        DanmuSettingsPanel.saveConfig(act, b.build());
                        if (body.has("defaultOn") && act.prefs != null) {
                            act.prefs
                                    .edit()
                                    .putBoolean(
                                            Prefs.DANMAKU_DEFAULT,
                                            body.optBoolean("defaultOn", true))
                                    .apply();
                        }
                    });
            publishRemoteUpdate("已同步弹幕配置", false, false);
            notifyTopicListeners("danmu");
            return okMsg("弹幕配置已保存到电视 ✓");
        }

        @Override
        public JSONObject handleLiveAction(JSONObject body) throws Exception {
            final MainActivity a = requireActivity();
            String action = body.optString("action", "").trim();
            if ("addSource".equals(action)) {
                String content = body.optString("content", "").trim();
                if (content.isEmpty()) throw new Exception("直播源内容不能为空");
                String name = body.optString("name", "").trim();
                if (name.isEmpty()) name = "手机导入直播源.txt";
                String msg =
                        SourceController.importLiveFileBytesSync(
                                a, name, content.getBytes(StandardCharsets.UTF_8));
                cachedLiveCatalog = null;
                publishRemoteUpdate(msg, true, false);
                notifyTopicListeners("live");
                return okMsg(msg);
            }
            if ("renameSource".equals(action)) {
                int idx = body.optInt("index", -1);
                String name = body.optString("name", "").trim();
                final AtomicBoolean ok = new AtomicBoolean(false);
                runOnUiSync(
                        act -> {
                            List<LiveQualityPolicy.CustomLiveSource> saved =
                                    TvLiveSourceManager.custom(act.prefs);
                            if (idx >= 0 && idx < saved.size()) {
                                ok.set(
                                        TvLiveSourceManager.editIfUnchanged(
                                                act.prefs, saved, idx, name, saved.get(idx).url));
                                if (ok.get()) LiveController.clearCatalogCache();
                            }
                        });
                if (!ok.get()) throw new Exception("重命名失败，请刷新后重试");
                cachedLiveCatalog = null;
                publishRemoteUpdate("已重命名直播源", true, false);
                notifyTopicListeners("live");
                return okMsg("直播源已重命名 ✓");
            }
            if ("removeSource".equals(action)) {
                int idx = body.optInt("index", -1);
                final AtomicBoolean ok = new AtomicBoolean(false);
                runOnUiSync(
                        act -> {
                            List<LiveQualityPolicy.CustomLiveSource> saved =
                                    TvLiveSourceManager.custom(act.prefs);
                            ok.set(TvLiveSourceManager.removeIfUnchanged(act.prefs, saved, idx));
                            if (ok.get()) LiveController.clearCatalogCache();
                        });
                if (!ok.get()) throw new Exception("移除直播源失败");
                cachedLiveCatalog = null;
                publishRemoteUpdate("已移除自定义直播源", true, false);
                notifyTopicListeners("live");
                return okMsg("已移除自定义直播源 ✓");
            }
            if ("toggleSubFeed".equals(action)) {
                String id = body.optString("id", "").trim();
                boolean en = body.optBoolean("enabled", true);
                if (id.isEmpty()) throw new Exception("缺少订阅直播源 ID");
                runOnUiSync(
                        act -> {
                            Set<String> next =
                                    new LinkedHashSet<>(
                                            act.prefs.getStringSet(
                                                    Prefs.TV_DISABLED_LIVE_FEEDS,
                                                    Collections.emptySet()));
                            if (en) next.remove(id);
                            else next.add(id);
                            act.prefs
                                    .edit()
                                    .putStringSet(Prefs.TV_DISABLED_LIVE_FEEDS, next)
                                    .apply();
                            LiveController.invalidateFeedCache();
                        });
                cachedLiveCatalog = null;
                publishRemoteUpdate(en ? "已启用订阅直播源" : "已停用订阅直播源", true, false);
                notifyTopicListeners("live");
                return okMsg(en ? "已启用 ✓" : "已停用 ✓");
            }
            if ("savePrefs".equals(action)) {
                runOnUiSync(
                        act -> {
                            SharedPreferences.Editor ed = act.prefs.edit();
                            if (body.has("epgUrl"))
                                ed.putString(
                                        Prefs.LIVE_EPG_URL, body.optString("epgUrl", "").trim());
                            if (body.has("udpxyUrl"))
                                ed.putString(
                                        Prefs.LIVE_UDPXY_URL,
                                        body.optString("udpxyUrl", "").trim());
                            if (body.has("highQuality"))
                                ed.putBoolean(
                                        Prefs.LIVE_HIGH_QUALITY,
                                        body.optBoolean("highQuality", true));
                            if (body.has("mergeSources"))
                                ed.putBoolean(
                                        Prefs.LIVE_MERGE_SOURCES,
                                        body.optBoolean("mergeSources", true));
                            ed.apply();
                            LiveLineMemory mem = LiveController.lineMemory(act);
                            if (body.has("mergeSameName"))
                                mem.mergeSameName(body.optBoolean("mergeSameName", true));
                            if (body.has("autoPlayLast"))
                                mem.autoPlayLastChannel(body.optBoolean("autoPlayLast", false));
                            LiveController.clearCatalogCache();
                        });
                cachedLiveCatalog = null;
                publishRemoteUpdate("已保存直播参数", true, false);
                notifyTopicListeners("live");
                return okMsg("直播参数已保存 ✓");
            }
            if ("listGroups".equals(action)) {
                LiveCatalog.Catalog cat = loadActiveLiveCatalog(a);
                JSONArray gs = new JSONArray();
                if (cat != null && cat.groups != null) {
                    for (LiveCatalog.Group g : cat.groups) {
                        if (g == null || g.channels == null || g.channels.isEmpty()) continue;
                        gs.put(
                                new JSONObject()
                                        .put("name", g.name)
                                        .put("count", g.channels.size()));
                    }
                }
                return new JSONObject()
                        .put("ok", true)
                        .put("merged", cat != null && cat.mergedSingleSource)
                        .put("groups", gs);
            }
            if ("listChannels".equals(action)) {
                String gName = body.optString("group", "").trim();
                LiveCatalog.Catalog cat = loadActiveLiveCatalog(a);
                if (cat == null) throw new Exception("暂无已加载的直播频道");
                LiveCatalog.Group target = null;
                for (LiveCatalog.Group g : cat.groups) {
                    if (g != null && gName.equals(g.name)) {
                        target = g;
                        break;
                    }
                }
                if (target == null) throw new Exception("未找到分组：" + gName);
                Map<String, List<String>> orders =
                        LivePreferences.loadGroupOrdersForCatalog(a, cat);
                List<LiveCatalog.Channel> ordered =
                        LivePreferences.applyGroupChannelOrder(
                                target.channels, orders.get(target.name));
                List<String> keys = LivePreferences.assignGroupChannelKeys(ordered);
                JSONArray chs = new JSONArray();
                for (int i = 0; i < ordered.size() && i < keys.size(); i++) {
                    chs.put(
                            new JSONObject()
                                    .put("key", keys.get(i))
                                    .put("name", ordered.get(i).name));
                }
                return new JSONObject()
                        .put("ok", true)
                        .put("merged", cat.mergedSingleSource)
                        .put("channels", chs);
            }
            if ("saveOrder".equals(action)) {
                String gName = body.optString("group", "").trim();
                boolean merged = body.optBoolean("merged", cachedLiveMerged);
                JSONArray arr = body.optJSONArray("keys");
                List<String> keys = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        String k = arr.optString(i, "").trim();
                        if (!k.isEmpty()) keys.add(k);
                    }
                }
                if (gName.isEmpty() || keys.isEmpty()) throw new Exception("分组或频道顺序为空");
                runOnUiSync(
                        act -> LivePreferences.setGroupCustomOrderKeys(act, gName, keys, merged));
                publishRemoteUpdate("已同步直播「" + gName + "」频道排序", true, false);
                notifyTopicListeners("live");
                return okMsg("「" + gName + "」排台已同步到电视 ✓");
            }
            if ("resetOrder".equals(action)) {
                String gName = body.optString("group", "").trim();
                boolean merged = body.optBoolean("merged", cachedLiveMerged);
                if (gName.isEmpty()) throw new Exception("缺少分组名称");
                runOnUiSync(
                        act ->
                                LivePreferences.reorderChannel(
                                        act,
                                        gName,
                                        Collections.emptyList(),
                                        0,
                                        LivePreferences.ORDER_RESET,
                                        merged));
                publishRemoteUpdate("已恢复「" + gName + "」默认排台", true, false);
                notifyTopicListeners("live");
                return okMsg("已恢复「" + gName + "」默认排序 ✓");
            }
            throw new Exception("未知的直播操作：" + action);
        }

        private LiveCatalog.Catalog loadActiveLiveCatalog(MainActivity a) throws Exception {
            if (a.liveSession != null && a.liveSession.catalog != null) {
                cachedLiveCatalog = a.liveSession.catalog;
                cachedLiveMerged = a.liveSession.catalog.mergedSingleSource;
                return cachedLiveCatalog;
            }
            if (cachedLiveCatalog != null && cachedLiveCatalog.channelCount() > 0) {
                return cachedLiveCatalog;
            }
            List<LiveCatalog.Source> srcs = LiveController.sourcesFor(a);
            if (srcs == null || srcs.isEmpty()) {
                throw new Exception("当前没有可用的直播源，请先添加直播源");
            }
            String lastUrl =
                    a.prefs != null ? a.prefs.getString(Prefs.LIVE_LAST_SOURCE_URL, "") : "";
            LiveCatalog.Source pick = srcs.get(0);
            if (lastUrl != null && !lastUrl.isEmpty()) {
                for (LiveCatalog.Source s : srcs) {
                    if (lastUrl.equals(s.url)) {
                        pick = s;
                        break;
                    }
                }
            }
            LiveCatalog.Catalog cat = LiveController.loadCatalog(a, pick);
            cachedLiveCatalog = cat;
            cachedLiveMerged = cat != null && cat.mergedSingleSource;
            return cat;
        }

        @Override
        public JSONObject handleWallpaperAction(JSONObject body) throws Exception {
            final MainActivity a = requireActivity();
            String action = body.optString("action", "").trim();
            if ("upload".equals(action)) {
                String dataUrl = body.optString("imageData", "").trim();
                if (dataUrl.isEmpty()) throw new Exception("图片数据为空");
                int comma = dataUrl.indexOf(',');
                String b64 = comma >= 0 ? dataUrl.substring(comma + 1) : dataUrl;
                byte[] imgBytes = Base64.decode(b64, Base64.DEFAULT);
                if (imgBytes == null || imgBytes.length == 0) throw new Exception("图片解码失败");
                SettingsScreen.saveWallpaper(a, new ByteArrayInputStream(imgBytes));
                runOnUiSync(
                        act -> {
                            if (act.root != null) {
                                act.ensureTvWallpaperBackdrop(act.root);
                                ImageLoader.refreshAtmosphere(act.root);
                                com.pilipala.glass.GlassworkSurface.invalidateBackdrop(act.root);
                            }
                        });
                publishRemoteUpdate("已更新电视首页壁纸", true, false);
                return okMsg("壁纸已上传并在电视实时生效 ✓");
            }
            if ("url".equals(action)) {
                String rawUrl = body.optString("url", "").trim();
                if (rawUrl.isEmpty()) throw new Exception("请输入图片地址");
                if (!rawUrl.toLowerCase(Locale.ROOT).startsWith("http://")
                        && !rawUrl.toLowerCase(Locale.ROOT).startsWith("https://")) {
                    rawUrl = "https://" + rawUrl;
                }
                if (!Cms.isHttp(rawUrl)) throw new Exception("仅支持 HTTP / HTTPS 图片地址");
                URL currentUrl = new URL(Cms.normalizeHttp(rawUrl));
                HttpURLConnection conn = null;
                try {
                    for (int hop = 0; hop <= 3; hop++) {
                        if (isBlockedWallpaperHost(currentUrl.toString())) {
                            throw new Exception("不允许从本机回环、本机接口或元数据地址拉取图片");
                        }
                        conn = (HttpURLConnection) currentUrl.openConnection();
                        conn.setConnectTimeout(15_000);
                        conn.setReadTimeout(20_000);
                        conn.setInstanceFollowRedirects(false);
                        int status = conn.getResponseCode();
                        if (status >= 300 && status < 400) {
                            String loc = conn.getHeaderField("Location");
                            conn.disconnect();
                            conn = null;
                            if (loc == null || loc.trim().isEmpty() || hop == 3) {
                                throw new Exception("壁纸重定向次数过多或地址无效");
                            }
                            URL nextUrl = new URL(currentUrl, loc.trim());
                            if (!Cms.isHttp(nextUrl.toString())) {
                                throw new Exception("壁纸重定向协议不受信任");
                            }
                            currentUrl = nextUrl;
                            continue;
                        }
                        if (status < 200 || status >= 300) {
                            throw new Exception("图片地址返回 HTTP " + status);
                        }
                        try (InputStream in = conn.getInputStream()) {
                            SettingsScreen.saveWallpaper(a, in);
                        }
                        break;
                    }
                } finally {
                    if (conn != null) conn.disconnect();
                }
                runOnUiSync(
                        act -> {
                            if (act.root != null) {
                                act.ensureTvWallpaperBackdrop(act.root);
                                ImageLoader.refreshAtmosphere(act.root);
                                com.pilipala.glass.GlassworkSurface.invalidateBackdrop(act.root);
                            }
                        });
                publishRemoteUpdate("已从网络链接导入壁纸", true, false);
                return okMsg("网络壁纸已下载并在电视生效 ✓");
            }
            if ("reset".equals(action)) {
                runOnUiSync(
                        act -> {
                            new File(act.getFilesDir(), "wallpaper.jpg").delete();
                            ImageLoader.clearWallpaperCache();
                            SharedPreferences.Editor ed = act.prefs.edit();
                            HomeAmbient.applyWallpaperModePrefs(ed, Prefs.BG_MODE_ADAPTIVE);
                            ed.apply();
                            if (act.root != null) {
                                act.ensureTvWallpaperBackdrop(act.root);
                                ImageLoader.refreshAtmosphere(act.root);
                                com.pilipala.glass.GlassworkSurface.invalidateBackdrop(act.root);
                            }
                        });
                publishRemoteUpdate("已恢复默认电视背景", true, false);
                return okMsg("已恢复默认背景 ✓");
            }
            if ("prefs".equals(action)) {
                int bgMode = Prefs.clampBgMode(body.optInt("bgMode", 0));
                int amb = Math.max(0, Math.min(100, body.optInt("ambientPercent", 80)));
                runOnUiSync(
                        act -> {
                            android.content.SharedPreferences.Editor ed = act.prefs.edit();
                            HomeAmbient.applyWallpaperModePrefs(ed, bgMode);
                            ed.putInt(Prefs.TV_AMBIENT_PERCENT, amb).apply();
                            if (bgMode == Prefs.BG_MODE_WALLPAPER) {
                                ImageLoader.clearWallpaperCache();
                            }
                            if (act.root != null) {
                                act.ensureTvWallpaperBackdrop(act.root);
                                ImageLoader.refreshAtmosphere(act.root);
                                com.pilipala.glass.GlassworkSurface.invalidateBackdrop(act.root);
                            }
                        });
                publishRemoteUpdate("已更新背景外观", true, false);
                return okMsg("背景外观设置已生效 ✓");
            }
            throw new Exception("未知的壁纸操作：" + action);
        }

        private static boolean isBlockedWallpaperHost(String rawUrl) {
            try {
                URI uri = new URI(Cms.normalizeHttp(rawUrl));
                if (uri.getUserInfo() != null && !uri.getUserInfo().isEmpty()) return true;
                String host = uri.getHost();
                if (host == null || host.trim().isEmpty()) return true;
                String lower = host.trim().toLowerCase(Locale.ROOT);
                if ("localhost".equals(lower)
                        || lower.endsWith(".localhost")
                        || "0.0.0.0".equals(lower)
                        || "::1".equals(lower)
                        || "[::1]".equals(lower)
                        || "169.254.169.254".equals(lower)) {
                    return true;
                }
                Set<String> localAddrs = new LinkedHashSet<>();
                try {
                    Enumeration<NetworkInterface> nics = NetworkInterface.getNetworkInterfaces();
                    while (nics != null && nics.hasMoreElements()) {
                        NetworkInterface nic = nics.nextElement();
                        Enumeration<InetAddress> addrs = nic.getInetAddresses();
                        while (addrs != null && addrs.hasMoreElements()) {
                            String ha = addrs.nextElement().getHostAddress();
                            if (ha != null) {
                                int pct = ha.indexOf('%');
                                localAddrs.add(pct >= 0 ? ha.substring(0, pct) : ha);
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                InetAddress[] resolved = InetAddress.getAllByName(host);
                if (resolved == null || resolved.length == 0) return true;
                for (InetAddress addr : resolved) {
                    if (addr == null) return true;
                    if (addr.isLoopbackAddress()
                            || addr.isAnyLocalAddress()
                            || addr.isLinkLocalAddress()
                            || addr.isMulticastAddress()) {
                        return true;
                    }
                    String ha = addr.getHostAddress();
                    if (ha != null) {
                        int pct = ha.indexOf('%');
                        if (localAddrs.contains(pct >= 0 ? ha.substring(0, pct) : ha)) {
                            return true;
                        }
                    }
                    byte[] raw = addr.getAddress();
                    if (raw != null && raw.length == 4) {
                        int b0 = raw[0] & 0xff;
                        int b1 = raw[1] & 0xff;
                        if (b0 == 0 || b0 == 127 || (b0 == 169 && b1 == 254)) return true;
                    } else if (raw != null && raw.length == 16) {
                        // Reject IPv6 ULA fc00::/7
                        if ((raw[0] & 0xfe) == 0xfc) return true;
                        // Reject IPv4-mapped (::ffff:a.b.c.d) or IPv4-compatible (::a.b.c.d) to
                        // loopback/link-local/unspecified
                        boolean zeroPrefix = true;
                        for (int i = 0; i < 10; i++) {
                            if (raw[i] != 0) {
                                zeroPrefix = false;
                                break;
                            }
                        }
                        if (zeroPrefix) {
                            int v0 = raw[12] & 0xff;
                            int v1 = raw[13] & 0xff;
                            if (v0 == 0 || v0 == 127 || (v0 == 169 && v1 == 254)) return true;
                        }
                    }
                }
                return false;
            } catch (Throwable err) {
                return true;
            }
        }

        @Override
        public TvRemoteConfigServer.BinaryPayload handleWallpaperPreview() throws Exception {
            MainActivity a = requireActivity();
            File f = new File(a.getFilesDir(), "wallpaper.jpg");
            if (!f.isFile() || f.length() <= 0L) return null;
            ByteArrayOutputStream bos =
                    new ByteArrayOutputStream((int) Math.min(f.length(), 4 * 1024 * 1024));
            byte[] buf = new byte[8192];
            try (FileInputStream fis = new FileInputStream(f)) {
                int n;
                while ((n = fis.read(buf)) != -1) bos.write(buf, 0, n);
            }
            return new TvRemoteConfigServer.BinaryPayload(
                    "image/jpeg", "wallpaper.jpg", bos.toByteArray(), null);
        }

        @Override
        public TvRemoteConfigServer.BinaryPayload handleBackupExport() throws Exception {
            MainActivity a = requireActivity();
            File staged = SettingsScreen.exportBackupToTempFile(a, null);
            return new TvRemoteConfigServer.BinaryPayload(
                    "application/json; charset=utf-8",
                    SettingsScreen.defaultBackupFileName(),
                    null,
                    staged);
        }

        @Override
        public JSONObject handleBackupImportFile(File tempFile) throws Exception {
            final MainActivity a = requireActivity();
            if (tempFile == null || !tempFile.isFile() || tempFile.length() <= 0L) {
                throw new Exception("备份内容为空");
            }
            if (SettingsScreen.isBackupRestoreInFlight()) {
                throw new Exception("电视正在执行备份还原，请稍候");
            }
            final long startNs = System.nanoTime();
            final SettingsScreen.BackupRestorePlan plan;
            try (InputStream in = new FileInputStream(tempFile)) {
                plan =
                        SettingsScreen.readAndValidateBackupStream(
                                in,
                                a.isTvDevice()
                                        && a.multiSourceStore != null
                                        && a.configStore != null);
            }
            final long preflightMs = Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
            final AtomicBoolean started = new AtomicBoolean(false);
            runOnUiSync(
                    act ->
                            started.set(
                                    SettingsScreen.startAsyncBackupRestore(
                                            act,
                                            plan,
                                            preflightMs,
                                            "wechat-remote-console",
                                            "备份无法还原，当前数据未改动。",
                                            null)));
            if (!started.get()) throw new Exception("未能启动还原任务，请稍后重试");
            publishRemoteUpdate("正在还原配置备份…", false, false);
            return okMsg("备份校验通过，电视正在后台安全还原（保留网盘账号）✓");
        }

        @Override
        public JSONObject handleBackupImport(String rawJsonBody) throws Exception {
            final MainActivity a = requireActivity();
            if (rawJsonBody == null || rawJsonBody.trim().isEmpty()) {
                throw new Exception("备份内容为空");
            }
            if (SettingsScreen.isBackupRestoreInFlight()) {
                throw new Exception("电视正在执行备份还原，请稍候");
            }
            final long startNs = System.nanoTime();
            final SettingsScreen.BackupRestorePlan plan;
            try (InputStream in =
                    new ByteArrayInputStream(rawJsonBody.getBytes(StandardCharsets.UTF_8))) {
                plan =
                        SettingsScreen.readAndValidateBackupStream(
                                in,
                                a.isTvDevice()
                                        && a.multiSourceStore != null
                                        && a.configStore != null);
            }
            final long preflightMs = Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
            final AtomicBoolean started = new AtomicBoolean(false);
            runOnUiSync(
                    act ->
                            started.set(
                                    SettingsScreen.startAsyncBackupRestore(
                                            act,
                                            plan,
                                            preflightMs,
                                            "wechat-remote-console",
                                            "备份无法还原，当前数据未改动。",
                                            null)));
            if (!started.get()) throw new Exception("未能启动还原任务，请稍后重试");
            publishRemoteUpdate("正在还原配置备份…", false, false);
            return okMsg("备份校验通过，电视正在后台安全还原（保留网盘账号）✓");
        }

        @Override
        public JSONObject handleSyncAction(JSONObject body) throws Exception {
            final MainActivity a = requireActivity();
            String action = body.optString("action", "").trim();
            if ("saveWebdav".equals(action) || "saveAndSyncWebdav".equals(action)) {
                String rawUrl = body.optString("url", "").trim();
                if (!rawUrl.isEmpty()
                        && !rawUrl.toLowerCase(Locale.ROOT).startsWith("http://")
                        && !rawUrl.toLowerCase(Locale.ROOT).startsWith("https://")) {
                    rawUrl = "https://" + rawUrl;
                }
                final String finalUrl = rawUrl;
                final String user = body.optString("user", "").trim();
                final String pass = body.optString("pass", "");
                final boolean auto = body.optBoolean("auto", false);
                final boolean syncSubs = body.optBoolean("syncSubs", true);
                final boolean syncHist = body.optBoolean("syncHistory", true);
                runOnUiSync(
                        act -> {
                            act.prefs
                                    .edit()
                                    .putString(Prefs.WEBDAV_URL, finalUrl)
                                    .putString(Prefs.WEBDAV_USER, user)
                                    .putBoolean(Prefs.WEBDAV_AUTO, auto)
                                    .putBoolean(Prefs.WEBDAV_SYNC_SUBS, syncSubs)
                                    .putBoolean(CloudSyncDialog.PREF_WEBDAV_SYNC_HISTORY, syncHist)
                                    .apply();
                            if (!pass.isEmpty()) {
                                SecureStorage.setWebdavPass(act.getApplicationContext(), pass);
                            }
                            if ("saveAndSyncWebdav".equals(action) && !finalUrl.isEmpty()) {
                                CloudSyncDialog.runWebdavSync(act, false, act::refresh);
                            }
                        });
                publishRemoteUpdate(
                        "saveAndSyncWebdav".equals(action)
                                ? "已保存 WebDAV 并启动双向同步"
                                : "已保存 WebDAV 云同步配置",
                        false,
                        false);
                return okMsg(
                        "saveAndSyncWebdav".equals(action)
                                ? "已保存配置，电视正在执行云同步…"
                                : "WebDAV 配置已安全保存 ✓");
            }
            if ("connectEmby".equals(action)) {
                boolean useHttps = body.optBoolean("useHttps", false);
                String rawHost = body.optString("host", "").trim();
                String port = body.optString("port", "").trim();
                String path = body.optString("path", "").trim();
                String username = body.optString("username", "").trim();
                String password = body.optString("password", "");
                String displayName = body.optString("displayName", "").trim();
                if (rawHost.isEmpty()) throw new Exception("请填写 Emby 服务器地址");
                if (username.isEmpty()) throw new Exception("请填写 Emby 用户名");
                TvEmbyConnectServer.ParsedAddress parsed =
                        TvEmbyConnectServer.parseServerInput(rawHost, useHttps);
                if (parsed != null) {
                    useHttps = parsed.useHttps;
                    rawHost = parsed.host;
                    if (port.isEmpty() && !parsed.port.isEmpty()) port = parsed.port;
                    if (path.isEmpty() && !parsed.path.isEmpty()) path = parsed.path;
                }
                SharedPreferences emSp = a.getSharedPreferences("emby.accounts", 0);
                String device = emSp.getString("device", "");
                if (device == null || device.trim().isEmpty()) {
                    device = UUID.randomUUID().toString();
                    emSp.edit().putString("device", device).apply();
                }
                String accessToken = "";
                try {
                    String address =
                            EmbyLibrary.composeServerAddress(useHttps, rawHost, port, path);
                    JSONObject session = EmbyLibrary.login(address, username, password, device);
                    accessToken = session.optString("token", "");
                    session.put("username", username);
                    final String key = EmbyLibrary.accountKey(session);
                    final String api = EmbyLibrary.PREFIX + key;
                    final String finalName =
                            TvEmbyConnectDialog.resolveDisplayName(displayName, "", username);
                    final JSONObject siteJson =
                            new JSONObject()
                                    .put("key", "emby_" + key)
                                    .put("name", finalName)
                                    .put("type", 1)
                                    .put("api", api);
                    runOnUiSync(
                            act -> {
                                emSp.edit().putString(api, session.toString()).apply();
                                Cms.Config parsedCfg =
                                        Cms.parseConfig(
                                                new JSONObject()
                                                        .put("sites", new JSONArray().put(siteJson))
                                                        .toString(),
                                                "");
                                SourceController.mergeOrSaveConfig(act, parsedCfg, "", true);
                            });
                    publishRemoteUpdate("已连接 Emby「" + finalName + "」", true, false);
                    return okMsg("已成功连接并保存 Emby「" + finalName + "」✓");
                } catch (Throwable err) {
                    String raw = err.getMessage() == null ? "连接 Emby 失败" : err.getMessage();
                    throw new Exception(
                            TvEmbyConnectServer.sanitizeSecret(raw, password, accessToken));
                }
            }
            if ("removeEmby".equals(action)) {
                String api = body.optString("api", "").trim();
                if (api.isEmpty()) throw new Exception("缺少 Emby 标识");
                runOnUiSync(
                        act -> {
                            act.getSharedPreferences("emby.accounts", 0).edit().remove(api).apply();
                            if (act.config != null && act.config.sites != null) {
                                List<String> rm = new ArrayList<>();
                                for (Cms.Site s : act.config.sites) {
                                    if (s != null && api.equals(s.api) && s.key != null) {
                                        rm.add(s.key);
                                    }
                                }
                                if (!rm.isEmpty()) SourcePicker.removeSitesProgrammatic(act, rm);
                            }
                        });
                publishRemoteUpdate("已移除 Emby 媒体库", true, false);
                return okMsg("已移除 Emby 服务器 ✓");
            }
            throw new Exception("未知的同步/Emby 操作：" + action);
        }

        // ==================== Existing Preserved Handlers (Upgraded to Live Activity)
        // ====================

        private static int safeInt(Map<String, ?> all, String key, int def) {
            if (all == null || key == null) return def;
            Object v = all.get(key);
            if (v instanceof Number) return ((Number) v).intValue();
            if (v instanceof String) {
                try {
                    return Integer.parseInt(((String) v).trim());
                } catch (Exception ignored) {
                }
            }
            return def;
        }

        private static boolean safeBool(Map<String, ?> all, String key, boolean def) {
            if (all == null || key == null) return def;
            Object v = all.get(key);
            if (v instanceof Boolean) return ((Boolean) v).booleanValue();
            if (v instanceof String) {
                String s = ((String) v).trim().toLowerCase(Locale.ROOT);
                if ("true".equals(s) || "1".equals(s)) return true;
                if ("false".equals(s) || "0".equals(s)) return false;
            }
            if (v instanceof Number) return ((Number) v).intValue() != 0;
            return def;
        }

        private static String safeStr(Map<String, ?> all, String key, String def) {
            if (all == null || key == null) return def;
            Object v = all.get(key);
            return v == null ? def : String.valueOf(v);
        }

        private JSONObject buildSettingsJson(MainActivity a) throws Exception {
            JSONObject s = new JSONObject();
            Map<String, ?> all = a.prefs != null ? a.prefs.getAll() : Collections.emptyMap();
            s.put("subscription_auto_update", safeBool(all, Prefs.SUBSCRIPTION_AUTO_UPDATE, true));
            s.put("search_threads", safeInt(all, Prefs.SEARCH_THREADS, 6));
            s.put("search_timeout", safeInt(all, Prefs.SEARCH_TIMEOUT, 20));
            s.put(
                    "native_python_enabled",
                    TvHardwareCapability.isEffectiveEnabled(
                            a, a.prefs, Prefs.NATIVE_PYTHON_ENABLED, true));
            s.put("webview_js_fallback", safeBool(all, Prefs.WEBVIEW_JS_FALLBACK, true));
            s.put("experimental_csp", safeBool(all, Prefs.EXPERIMENTAL_CSP, true));
            s.put("only_allow_https_plugins", safeBool(all, Prefs.ONLY_ALLOW_HTTPS_PLUGINS, false));
            s.put("live_epg_url", safeStr(all, Prefs.LIVE_EPG_URL, ""));
            s.put("live_udpxy_url", safeStr(all, Prefs.LIVE_UDPXY_URL, ""));
            s.put("live_high_quality", safeBool(all, Prefs.LIVE_HIGH_QUALITY, true));
            s.put("live_merge_sources", safeBool(all, Prefs.LIVE_MERGE_SOURCES, true));
            s.put("tmdb_api_key", TvTmdbArtworkClient.getApiKey(a));
            s.put("tmdb_api_proxy", TvTmdbArtworkClient.getApiProxy(a));
            s.put("tmdb_image_proxy", TvTmdbArtworkClient.getImageProxy(a));
            s.put("auto_next", safeBool(all, Prefs.AUTO_NEXT, true));
            s.put("aspect", safeInt(all, Prefs.ASPECT, 0));
            s.put("player_skip_countdown", PlayerHudPrefs.isSkipCountdownEnabled(a));
            s.put("repeat_mode", safeInt(all, Prefs.REPEAT_MODE, 0));
            s.put("audio_effect", safeInt(all, Prefs.AUDIO_EFFECT, 0));
            s.put("loudness_boost", safeInt(all, Prefs.LOUDNESS_BOOST, 0));
            s.put("picture_effect", safeInt(all, Prefs.PICTURE_EFFECT, 0));
            s.put("player_engine", safeInt(all, Prefs.PLAYER_ENGINE, 0));
            s.put("decoder_mode", safeInt(all, Prefs.DECODER_MODE, 0));
            s.put("video_output", safeInt(all, Prefs.VIDEO_OUTPUT, 0));
            s.put(
                    "tunneled_playback",
                    TvHardwareCapability.isEffectiveEnabled(
                            a, a.prefs, Prefs.TUNNELED_PLAYBACK, false));
            s.put(
                    "hdr_tone_mapping",
                    TvHardwareCapability.isEffectiveEnabled(
                            a, a.prefs, Prefs.HDR_TONE_MAPPING, true));
            s.put(
                    "anime4k_enabled",
                    TvHardwareCapability.isEffectiveEnabled(
                            a, a.prefs, Prefs.ANIME4K_ENABLED, false));
            s.put("hls_proxy_enabled", safeBool(all, Prefs.HLS_PROXY_ENABLED, true));
            s.put("hls_ad_strip", safeBool(all, Prefs.HLS_AD_STRIP, false));
            s.put("media_cache_mb", safeInt(all, Prefs.MEDIA_CACHE_MB, 256));
            s.put("buffer_seconds", safeInt(all, Prefs.BUFFER_SECONDS, 30));
            s.put("software_audio", safeBool(all, Prefs.SOFTWARE_AUDIO, false));
            s.put("tv_mpv_passthrough", safeBool(all, Prefs.TV_MPV_PASSTHROUGH, false));
            s.put("prefer_aac", safeBool(all, Prefs.PREFER_AAC, false));
            s.put("danmaku_default", safeBool(all, Prefs.DANMAKU_DEFAULT, true));
            DanmuSettingsPanel.DanmuConfig dm = DanmuSettingsPanel.loadConfig(a, true);
            s.put("danmu_enabled", dm.enabled);
            s.put("danmu_server_urls", dm.serverUrls);
            s.put("danmu_display_area", String.valueOf(dm.displayArea));
            s.put("danmu_font_size", Math.round(dm.fontSizeSp));
            s.put("danmu_opacity", String.valueOf(dm.opacity));
            s.put("danmu_max_rows", dm.maxRows);
            s.put("danmu_show_scroll", dm.showScroll);
            s.put("danmu_show_top", dm.showTop);
            s.put("danmu_show_bottom", dm.showBottom);
            s.put("subtitle_size", Prefs.clampSubtitleSize(safeInt(all, Prefs.SUBTITLE_SIZE, 45)));
            s.put(
                    "subtitle_bottom",
                    Prefs.clampSubtitleBottom(safeInt(all, Prefs.SUBTITLE_BOTTOM, 24)));
            s.put(
                    "subtitle_style",
                    Prefs.clampSubtitleStyle(safeInt(all, Prefs.SUBTITLE_STYLE, 0)));
            s.put("audio_track_preference", safeInt(all, Prefs.AUDIO_TRACK_PREFERENCE, 0));
            s.put("tv_home_poster_source", TvHomeSections.posterSource(a));
            s.put("tv_bg_mode", HomeAmbient.effectiveBgMode(a));
            s.put("tv_glow_preset", Prefs.clampGlowPreset(safeInt(all, Prefs.TV_GLOW_PRESET, 0)));
            s.put("tv_ambient_percent", safeInt(all, Prefs.TV_AMBIENT_PERCENT, 80));
            s.put("tv_player_style", safeInt(all, Prefs.TV_PLAYER_STYLE, 0));
            s.put(
                    "ui_scale_percent",
                    TvLayoutPolicy.percent(safeInt(all, Prefs.UI_SCALE_PERCENT, 100)));
            s.put(
                    "nav_scale_percent",
                    Prefs.clampNavScale(safeInt(all, Prefs.NAV_SCALE_PERCENT, 100)));
            s.put("home_columns", safeInt(all, Prefs.HOME_COLUMNS, 5));
            s.put("tv_glass_tier", TvGlassTier.clampPref(safeInt(all, Prefs.TV_GLASS_TIER, 0)));
            s.put("tv_focus_sound", safeBool(all, Prefs.TV_FOCUS_SOUND, true));
            s.put("reduced_transparency", safeBool(all, Prefs.REDUCED_TRANSPARENCY, false));
            s.put("startup_animation", safeBool(all, Prefs.STARTUP_ANIMATION, true));
            s.put("reduced", safeBool(all, Prefs.REDUCED, false));
            s.put("tv_player_top_right_hud", safeBool(all, Prefs.TV_PLAYER_TOP_RIGHT_HUD, true));
            s.put("player_slim_progress", PlayerHudPrefs.isSlimProgressEnabled(a));
            s.put("player_start_spec_hud", PlayerHudPrefs.isStartSpecHudEnabled(a));
            s.put("cache_auto_mode", TvCacheManager.getAutoMode(a));
            s.put("cache_limit_mb", TvCacheManager.getCacheLimitMb(a));
            s.put("webdav_url", safeStr(all, Prefs.WEBDAV_URL, ""));
            s.put("webdav_user", safeStr(all, Prefs.WEBDAV_USER, ""));
            s.put("webdav_auto", safeBool(all, Prefs.WEBDAV_AUTO, false));
            s.put("webdav_sync_subs", safeBool(all, Prefs.WEBDAV_SYNC_SUBS, true));
            s.put("update_mode", UpdateManager.get(a).mode());
            return s;
        }

        @Override
        public JSONObject handleNavAction(JSONObject body) throws Exception {
            final MainActivity a = requireActivity();
            if (body.optBoolean("reset", false)) {
                runOnUiSync(
                        act -> {
                            TvNavConfig.reset(act);
                            act.prefs
                                    .edit()
                                    .putInt(Prefs.TV_NAVIGATION_MODE, 0)
                                    .putInt(Prefs.TV_DOCK_POSITION, 1)
                                    .apply();
                        });
                publishRemoteUpdate("已恢复默认导航栏配置", true, false);
                notifyTopicListeners("nav");
                return okMsg("已恢复默认导航栏 ✓");
            }
            final int mode = body.optInt("mode", a.useLeftDock() ? 1 : 0) == 1 ? 1 : 0;
            final List<TvNavConfig.Module> parsed =
                    body.has("items")
                            ? TvNavConfig.parseJson(body.toString())
                            : TvNavConfig.load(a);
            runOnUiSync(
                    act -> {
                        TvNavConfig.save(act, parsed);
                        SharedPreferences.Editor ed = act.prefs.edit();
                        if (mode == 0) {
                            ed.putInt(Prefs.TV_NAVIGATION_MODE, 0)
                                    .putInt(Prefs.TV_DOCK_POSITION, 1);
                        } else {
                            ed.putInt(Prefs.TV_NAVIGATION_MODE, 1);
                        }
                        ed.apply();
                    });
            int visibleCount = TvNavConfig.visibleModules(parsed).size();
            publishRemoteUpdate("已同步导航栏（显示 " + visibleCount + " 个板块）", true, false);
            notifyTopicListeners("nav");
            return okMsg("导航栏已保存到电视（显示 " + visibleCount + " 个板块）✓");
        }

        @Override
        public JSONObject handleSubsAction(JSONObject body) throws Exception {
            final MainActivity a = requireActivity();
            String action = body.optString("action", "").trim();
            if ("import".equals(action)) {
                String urls = body.optString("urls", "").trim();
                boolean append = body.optBoolean("append", true);
                List<SubscriptionManager.ImportSpec> specs =
                        SubscriptionManager.parseImportSpecsStrict(urls);
                final SubscriptionManager.MergedResult merged =
                        SourceController.fetchAndMergeImportSpecs(a, specs, append);
                runOnUiSync(act -> act.saveConfig(merged.config, merged.origin));
                String msg =
                        "已导入 "
                                + merged.sourceCount
                                + " 个源（共 "
                                + merged.config.sites.size()
                                + " 条线路）";
                publishRemoteUpdate(msg, true, false);
                return okMsg(msg);
            }
            if ("refreshAll".equals(action)) {
                runOnUiSync(act -> SourceController.runDailyAutoUpdateIfNeeded(act, true));
                publishRemoteUpdate("已触发刷新全部在线订阅源", false, false);
                return okMsg("正在后台刷新全部在线订阅源…");
            }
            if ("switchDepot".equals(action)) {
                int idx = body.optInt("index", -1);
                if (a.config == null
                        || a.config.depots == null
                        || idx < 0
                        || idx >= a.config.depots.length()) {
                    throw new Exception("子仓库索引无效");
                }
                JSONObject rowObj = a.config.depots.optJSONObject(idx);
                if (rowObj == null) throw new Exception("子仓库数据无效");
                final String url = rowObj.optString("url", "").trim();
                final String dName = rowObj.optString("name", url);
                final String rowSubId = rowObj.optString("_subId", "");
                final String rowWarehouseRoot =
                        !rowObj.optString("_warehouseRoot", "").isEmpty()
                                ? rowObj.optString("_warehouseRoot", "")
                                : (a.config.warehouse == null ? "" : a.config.warehouse);
                Cms.Config selected =
                        Cms.parseConfig(
                                SourceController.fetchImport(a, url),
                                SourceController.importOrigin(url));
                if (a.multiSourceStore != null
                        && a.configStore != null
                        && !a.privateMode
                        && a.multiSourceStore.readState().initialized) {
                    ConfigLibrary lib = new ConfigLibrary(a.configStore.directory);
                    a.multiSourceStore.switchSubscriptionDepot(
                            lib, rowSubId, rowWarehouseRoot, selected, System.currentTimeMillis());
                    final TvMultiSourceStore.EffectiveBuild built =
                            a.multiSourceStore.buildEffectiveConfig(
                                    lib,
                                    a.prefs.getString(Prefs.PREFERRED_SITE, ""),
                                    (cfg, st) -> SourceController.available(a, cfg, st));
                    runOnUiSync(
                            act ->
                                    act.applyMultiSourceEffectiveBuild(
                                            built, false, 0, 0, "已切换子仓库：" + dName));
                } else {
                    Cms.Config previous = a.config;
                    String combined =
                            com.pilipala.source.Warehouse.retainDirectory(
                                    selected.raw,
                                    selected.origin,
                                    previous != null ? previous.raw : "{}",
                                    raw -> new JSONObject(Cms.withoutComments(raw)));
                    final Cms.Config ready = Cms.parseConfig(combined, selected.origin);
                    runOnUiSync(act -> act.saveConfig(ready, selected.origin));
                }
                publishRemoteUpdate("已切换子仓库：" + dName, true, false);
                return okMsg("已切换子仓库：" + dName);
            }
            if (a.multiSourceStore == null || a.configStore == null || a.privateMode) {
                throw new Exception("当前模式暂不支持多仓管理");
            }
            final TvMultiSourceStore store = a.multiSourceStore;
            final ConfigLibrary lib = new ConfigLibrary(a.configStore.directory);
            if ("reorder".equals(action)) {
                JSONArray idsArr = body.optJSONArray("ids");
                List<String> ids = new ArrayList<>();
                if (idsArr != null) {
                    for (int i = 0; i < idsArr.length(); i++) {
                        String sid = idsArr.optString(i, "").trim();
                        if (!sid.isEmpty()) ids.add(sid);
                    }
                }
                if (ids.isEmpty()) throw new Exception("订阅源排序列表为空");
                store.reorderSubscriptions(ids);
                applyMultiSourceBuild(a, store, lib, "已同步多仓订阅源顺序");
                return okMsg("订阅源顺序已同步到电视 ✓");
            }
            final String subId = body.optString("id", "").trim();
            if (subId.isEmpty()) throw new Exception("缺少订阅 ID");
            if ("move".equals(action)) {
                String dir = body.optString("direction", "up").trim();
                store.moveSubscriptionTo(subId, dir);
                applyMultiSourceBuild(a, store, lib, "已调整订阅源顺序");
                return okMsg("已调整订阅源顺序 ✓");
            }
            if ("edit".equals(action)) {
                String name = body.optString("name", "").trim();
                String origin = body.optString("origin", "").trim();
                if (name.isEmpty() && origin.isEmpty()) {
                    throw new Exception("请填写订阅名称或订阅地址");
                }
                store.editSubscription(
                        lib,
                        subId,
                        name,
                        origin,
                        url -> SourceController.fetchImport(a, url),
                        System.currentTimeMillis());
                applyMultiSourceBuild(a, store, lib, "已保存订阅源修改");
                return okMsg("已保存订阅源修改 ✓");
            }
            if ("listSites".equals(action)) {
                TvMultiSourceStore.SubscriptionRecord rec = store.readState().findById(subId);
                if (rec == null) throw new Exception("未找到该订阅");
                List<Cms.Site> sites = store.listSitesInSubscription(lib, rec);
                JSONArray arr = new JSONArray();
                for (Cms.Site s : sites) {
                    if (s == null) continue;
                    String rawKey = s.key == null ? "" : s.key;
                    arr.put(
                            new JSONObject()
                                    .put("key", rawKey)
                                    .put("name", s.name == null ? rawKey : s.name)
                                    .put("group", SourcePicker.siteGroup(s))
                                    .put("api", s.api == null ? "" : s.api)
                                    .put("enabled", !rec.disabledSiteKeys.contains(rawKey)));
                }
                return new JSONObject()
                        .put("ok", true)
                        .put("subId", rec.id)
                        .put("subName", rec.name)
                        .put("sites", arr);
            }
            if ("toggleSite".equals(action)) {
                String rawSiteKey = body.optString("siteKey", "").trim();
                boolean enabled = body.optBoolean("enabled", true);
                if (rawSiteKey.isEmpty()) throw new Exception("缺少线路标识");
                store.setSiteDisabled(subId, rawSiteKey, !enabled);
                applyMultiSourceBuild(a, store, lib, enabled ? "已启用订阅内线路" : "已停用订阅内线路");
                return okMsg(enabled ? "已启用该线路 ✓" : "已停用该线路 ✓");
            }
            if ("toggle".equals(action)) {
                boolean enabled = body.optBoolean("enabled", true);
                store.setSubscriptionEnabled(subId, enabled);
                applyMultiSourceBuild(a, store, lib, enabled ? "已启用订阅" : "已停用订阅");
                return okMsg(enabled ? "已启用订阅 ✓" : "已停用订阅 ✓");
            }
            if ("setCurrent".equals(action)) {
                TvMultiSourceStore.SubscriptionRecord rec = store.readState().findById(subId);
                if (rec == null) throw new Exception("未找到该订阅");
                List<Cms.Site> sites = store.listSitesInSubscription(lib, rec);
                Cms.Site pick = null;
                for (Cms.Site s : sites) {
                    if (s != null && !rec.disabledSiteKeys.contains(s.key)) {
                        pick = s;
                        break;
                    }
                }
                if (pick == null) throw new Exception("该订阅内暂无可用线路");
                String stableKey = TvMultiSourceStore.stableSiteKey(rec.id, pick.key);
                store.setCurrentSite(stableKey, rec.id, pick.key);
                applyMultiSourceBuild(a, store, lib, "当前浏览已切换为「" + rec.name + "」");
                return okMsg("当前浏览已切换为「" + rec.name + "」");
            }
            if ("rename".equals(action)) {
                String name = body.optString("name", "").trim();
                if (name.isEmpty()) throw new Exception("名称不能为空");
                store.renameSubscription(lib, subId, name);
                applyMultiSourceBuild(a, store, lib, "已重命名订阅为「" + name + "」");
                return okMsg("已重命名为「" + name + "」");
            }
            if ("refresh".equals(action) || "update".equals(action)) {
                boolean updated =
                        store.refreshSingleSubscription(
                                lib,
                                subId,
                                url -> SourceController.fetchImport(a, url),
                                System.currentTimeMillis());
                applyMultiSourceBuild(a, store, lib, updated ? "已刷新订阅" : "订阅已是最新");
                return okMsg(updated ? "已刷新订阅 ✓" : "订阅已是最新 ✓");
            }
            if ("delete".equals(action)) {
                store.deleteSubscription(lib, subId);
                applyMultiSourceBuild(a, store, lib, "已删除订阅");
                return okMsg("已删除订阅 ✓");
            }
            throw new Exception("未知的多仓操作：" + action);
        }

        private void applyMultiSourceBuild(
                MainActivity a, TvMultiSourceStore store, ConfigLibrary lib, String msg)
                throws Exception {
            final TvMultiSourceStore.EffectiveBuild built =
                    store.buildEffectiveConfig(
                            lib,
                            a.prefs.getString(Prefs.PREFERRED_SITE, ""),
                            (cfg, st) -> SourceController.available(a, cfg, st));
            runOnUiSync(
                    act -> {
                        SourcePicker.invalidatePickerCache();
                        act.applyMultiSourceEffectiveBuild(built, false, 0, 0, msg);
                    });
            publishRemoteUpdate(msg, true, false);
        }

        @Override
        public JSONObject handleSitesAction(JSONObject body) throws Exception {
            String action = body.optString("action", "").trim();
            if ("select".equals(action)) {
                final String key = body.optString("key", "").trim();
                final AtomicBoolean ok = new AtomicBoolean(false);
                runOnUiSync(act -> ok.set(SourcePicker.selectSiteProgrammatic(act, key)));
                if (!ok.get()) throw new Exception("该线路暂不可用或不存在");
                publishRemoteUpdate("已切换当前片源", true, false);
                return okMsg("已切换当前片源 ✓");
            }
            if ("prefer".equals(action)) {
                final String key = body.optString("key", "").trim();
                final AtomicBoolean nowPref = new AtomicBoolean(false);
                runOnUiSync(
                        act -> nowPref.set(SourcePicker.togglePreferredSiteProgrammatic(act, key)));
                String msg = nowPref.get() ? "已设为默认偏好源" : "已取消默认偏好源";
                publishRemoteUpdate(msg, false, false);
                return okMsg(msg);
            }
            if ("move".equals(action)) {
                final String key = body.optString("key", "").trim();
                final String dir = body.optString("direction", "top").trim();
                final AtomicBoolean ok = new AtomicBoolean(false);
                runOnUiSync(act -> ok.set(SourcePicker.moveSiteProgrammatic(act, key, dir)));
                if (!ok.get()) throw new Exception("调整顺序失败");
                publishRemoteUpdate("已调整片源顺序", true, false);
                return okMsg("已更新片源顺序 ✓");
            }
            if ("reorder".equals(action)) {
                JSONArray keysArr = body.optJSONArray("keys");
                final List<String> keys = new ArrayList<>();
                if (keysArr != null) {
                    for (int i = 0; i < keysArr.length(); i++) {
                        String k = keysArr.optString(i, "").trim();
                        if (!k.isEmpty()) keys.add(k);
                    }
                }
                if (keys.isEmpty()) throw new Exception("线路排序列表为空");
                final AtomicBoolean ok = new AtomicBoolean(false);
                runOnUiSync(act -> ok.set(SourcePicker.reorderSitesProgrammatic(act, keys)));
                if (!ok.get()) throw new Exception("保存线路排序失败");
                publishRemoteUpdate("已同步片源线路排序", true, false);
                return okMsg("线路排序已同步到电视 ✓");
            }
            if ("resetOrder".equals(action)) {
                final AtomicBoolean ok = new AtomicBoolean(false);
                runOnUiSync(act -> ok.set(SourcePicker.resetSiteOrderProgrammatic(act)));
                if (!ok.get()) throw new Exception("恢复默认排序失败");
                publishRemoteUpdate("已恢复默认线路排序", true, false);
                return okMsg("已恢复默认线路排序 ✓");
            }
            if ("resetOverride".equals(action)) {
                final String key = body.optString("key", "").trim();
                if (key.isEmpty()) throw new Exception("缺少线路标识");
                final AtomicBoolean ok = new AtomicBoolean(false);
                runOnUiSync(act -> ok.set(SourcePicker.resetSiteOverrideProgrammatic(act, key)));
                if (!ok.get()) throw new Exception("未找到该线路或恢复失败");
                publishRemoteUpdate("已恢复线路原始配置", true, false);
                return okMsg("已恢复线路原始配置 ✓");
            }
            if ("setGroup".equals(action)) {
                JSONArray keysArr = body.optJSONArray("keys");
                final List<String> keys = new ArrayList<>();
                if (keysArr != null) {
                    for (int i = 0; i < keysArr.length(); i++) {
                        String k = keysArr.optString(i, "").trim();
                        if (!k.isEmpty()) keys.add(k);
                    }
                }
                String singleKey = body.optString("key", "").trim();
                if (keys.isEmpty() && !singleKey.isEmpty()) keys.add(singleKey);
                final String group = body.optString("group", "").trim();
                if (keys.isEmpty() || group.isEmpty()) throw new Exception("缺少线路或分组名称");
                final int[] updated = {0};
                runOnUiSync(
                        act ->
                                updated[0] =
                                        SourcePicker.setSiteGroupProgrammatic(act, keys, group));
                publishRemoteUpdate("已调整 " + updated[0] + " 条线路分组", true, false);
                return okMsg("已移动到分组「" + group + "」✓");
            }
            if ("edit".equals(action)) {
                final String key = body.optString("key", "").trim();
                final String name = body.optString("name", "").trim();
                final String group = body.optString("group", "").trim();
                final String api = body.optString("api", "").trim();
                final String playUrl = body.optString("playUrl", "").trim();
                final String ext = body.optString("ext", "");
                final boolean searchable = body.optBoolean("searchable", true);
                final AtomicBoolean ok = new AtomicBoolean(false);
                runOnUiSync(
                        act ->
                                ok.set(
                                        SourcePicker.editSiteProgrammatic(
                                                act,
                                                key,
                                                name,
                                                group,
                                                api,
                                                playUrl,
                                                ext,
                                                searchable)));
                if (!ok.get()) throw new Exception("线路名称与接口地址不能为空");
                publishRemoteUpdate("已修改线路「" + name + "」", true, false);
                return okMsg("已保存线路修改 ✓");
            }
            if ("delete".equals(action) || "remove".equals(action)) {
                JSONArray keysArr = body.optJSONArray("keys");
                final List<String> keys = new ArrayList<>();
                if (keysArr != null) {
                    for (int i = 0; i < keysArr.length(); i++) {
                        String k = keysArr.optString(i, "").trim();
                        if (!k.isEmpty()) keys.add(k);
                    }
                }
                String singleKey = body.optString("key", "").trim();
                if (keys.isEmpty() && !singleKey.isEmpty()) keys.add(singleKey);
                final int[] removed = {0};
                runOnUiSync(act -> removed[0] = SourcePicker.removeSitesProgrammatic(act, keys));
                publishRemoteUpdate("已停用 " + removed[0] + " 条线路", true, false);
                return okMsg("已停用 " + removed[0] + " 条线路 ✓");
            }
            if ("restore".equals(action) || "restoreAll".equals(action)) {
                final String id =
                        "restoreAll".equals(action)
                                ? ""
                                : body.optString("id", body.optString("key", "")).trim();
                final int[] restored = {0};
                runOnUiSync(act -> restored[0] = SourcePicker.restoreSitesProgrammatic(act, id));
                publishRemoteUpdate("已恢复 " + restored[0] + " 条线路", true, false);
                return okMsg("已恢复 " + restored[0] + " 条线路 ✓");
            }
            throw new Exception("未知的源管理操作：" + action);
        }

        @Override
        public JSONObject handleGroupsAction(JSONObject body) throws Exception {
            final MainActivity a = requireActivity();
            String action = body.optString("action", "").trim();
            if ("create".equals(action)) {
                String name = TvSearchGroupStore.sanitizeName(body.optString("name", ""));
                if (name.isEmpty()) return failMsg("分组名称不能为空");
                List<String> keys = new ArrayList<>();
                JSONArray arr = body.optJSONArray("siteKeys");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        String k = arr.optString(i, "").trim();
                        if (!k.isEmpty()) keys.add(k);
                    }
                }
                TvSearchGroupStore.SearchGroup created =
                        TvSearchGroupStore.createGroup(a, name, keys);
                if (created == null) return failMsg("分组名称重复或已达上限");
                if (body.optBoolean("setActive", false)) {
                    TvSearchGroupStore.setActiveScope(a, created.scopeToken());
                }
                runOnUiSync(
                        act -> {
                            GlobalSearchScreen.onSearchGroupsChanged(act);
                            SourcePicker.invalidatePickerCache();
                        });
                publishRemoteUpdate("已新建搜索分组「" + created.name + "」", true, false);
                return new JSONObject()
                        .put("ok", true)
                        .put("id", created.id)
                        .put("message", "已新建搜索分组「" + created.name + "」✓");
            }
            if ("rename".equals(action)) {
                String id = body.optString("id", "").trim();
                String name = TvSearchGroupStore.sanitizeName(body.optString("name", ""));
                if (id.isEmpty() || name.isEmpty()) return failMsg("参数不完整");
                if (!TvSearchGroupStore.renameGroup(a, id, name)) {
                    return failMsg("重命名失败（可能存在同名分组）");
                }
                runOnUiSync(GlobalSearchScreen::onSearchGroupsChanged);
                publishRemoteUpdate("已重命名搜索分组为「" + name + "」", true, false);
                return okMsg("已重命名为「" + name + "」✓");
            }
            if ("delete".equals(action)) {
                String id = body.optString("id", "").trim();
                if (id.isEmpty()) return failMsg("缺少分组 ID");
                if (!TvSearchGroupStore.deleteGroup(a, id)) return failMsg("分组不存在");
                runOnUiSync(GlobalSearchScreen::onSearchGroupsChanged);
                publishRemoteUpdate("已删除搜索分组", true, false);
                return okMsg("已删除搜索分组 ✓");
            }
            if ("setMembers".equals(action)) {
                String id = body.optString("id", "").trim();
                if (id.isEmpty()) return failMsg("缺少分组 ID");
                List<String> keys = new ArrayList<>();
                JSONArray arr = body.optJSONArray("siteKeys");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        String k = arr.optString(i, "").trim();
                        if (!k.isEmpty()) keys.add(k);
                    }
                }
                if (!TvSearchGroupStore.setGroupMembers(a, id, keys)) {
                    return failMsg("分组不存在");
                }
                if (body.optBoolean("setActive", false)) {
                    TvSearchGroupStore.setActiveScope(
                            a, TvSearchGroupStore.scopeTokenForGroupId(id));
                }
                runOnUiSync(GlobalSearchScreen::onSearchGroupsChanged);
                publishRemoteUpdate("已更新搜索分组线路（共 " + keys.size() + " 条）", true, false);
                return okMsg("已保存分组成员（" + keys.size() + " 条线路）✓");
            }
            if ("reorder".equals(action)) {
                JSONArray arr = body.optJSONArray("ids");
                if (arr == null || arr.length() == 0) return failMsg("缺少排序列表");
                List<String> ids = new ArrayList<>();
                for (int i = 0; i < arr.length(); i++) {
                    String id = arr.optString(i, "").trim();
                    if (!id.isEmpty()) ids.add(id);
                }
                TvSearchGroupStore.reorderGroups(a, ids);
                runOnUiSync(GlobalSearchScreen::onSearchGroupsChanged);
                publishRemoteUpdate("已更新搜索分组排序", true, false);
                return okMsg("分组排序已同步到电视 ✓");
            }
            if ("setActive".equals(action)) {
                String scope = body.optString("scope", "").trim();
                TvSearchGroupStore.setActiveScope(a, scope);
                runOnUiSync(GlobalSearchScreen::onSearchGroupsChanged);
                String label =
                        TvSearchGroupStore.formatScopeLabel(TvSearchGroupStore.load(a), scope);
                publishRemoteUpdate("电视默认搜索范围已切换为：" + label, true, false);
                return okMsg("电视搜索范围已设为：" + label + " ✓");
            }
            return failMsg("未知分组操作：" + action);
        }

        @Override
        public JSONObject handleVerifyAction(JSONObject body) throws Exception {
            final MainActivity a = requireActivity();
            String action = body.optString("action", "start").trim();
            if ("cancel".equals(action) || "stop".equals(action)) {
                TvSourceHealthTools.cancelVerify();
                publishRemoteUpdate("已停止线路核验", false, false);
                return new JSONObject()
                        .put("ok", true)
                        .put("data", TvSourceHealthTools.snapshot().toJson());
            }
            TvSourceHealthTools.VerifySnapshot snap = TvSourceHealthTools.startVerify(a, null);
            publishRemoteUpdate("手机端已启动一键核验（共 " + snap.total + " 条）", false, false);
            return new JSONObject().put("ok", true).put("data", snap.toJson());
        }

        @Override
        public JSONObject getVerifyStatusJson() throws Exception {
            requireActivity();
            return TvSourceHealthTools.snapshot().toJson();
        }

        @Override
        public JSONObject handleCleanAction(JSONObject body) throws Exception {
            final MainActivity a = requireActivity();
            String action = body.optString("action", "").trim();
            if ("failedSites".equals(action)) {
                final boolean includeEmpty = body.optBoolean("includeEmpty", false);
                final boolean includeUnsupported = body.optBoolean("includeUnsupported", true);
                final AtomicReference<TvSourceHealthTools.CleanResult> res =
                        new AtomicReference<>();
                runOnUiSync(
                        act ->
                                res.set(
                                        TvSourceHealthTools.cleanFailedSites(
                                                act, includeEmpty, includeUnsupported)));
                publishRemoteUpdate(res.get().message, true, false);
                return okMsg(res.get().message);
            }
            if ("caches".equals(action)
                    || "posters".equals(action)
                    || "artwork".equals(action)
                    || "snapshots".equals(action)
                    || "media".equals(action)) {
                String category =
                        "caches".equals(action)
                                ? body.optString("category", TvCacheManager.CATEGORY_ALL)
                                : action;
                TvCacheManager.CleanOutcome res = TvCacheManager.cleanManual(a, category);
                publishRemoteUpdate(res.message, false, false);
                return okMsg(res.message);
            }
            if ("cachePolicy".equals(action) || "policy".equals(action)) {
                if (body.has("autoMode")) {
                    TvCacheManager.setAutoMode(
                            a, body.optInt("autoMode", TvCacheManager.DEFAULT_AUTO_MODE));
                }
                if (body.has("limitMb")) {
                    TvCacheManager.setCacheLimitMb(
                            a, body.optInt("limitMb", TvCacheManager.DEFAULT_LIMIT_MB));
                }
                String msg =
                        "已保存缓存策略："
                                + TvCacheManager.autoModeLabel(TvCacheManager.getAutoMode(a))
                                + " · 上限 "
                                + TvCacheManager.limitLabel(TvCacheManager.getCacheLimitMb(a));
                if (TvCacheManager.getCacheLimitMb(a) > 0) {
                    TvCacheManager.CleanOutcome trim = TvCacheManager.enforceLimitNow(a);
                    if (trim.freedBytes > 0L) {
                        msg = msg + "（" + trim.message + "）";
                    }
                }
                publishRemoteUpdate(msg, false, false);
                return okMsg(msg);
            }
            if ("searchHistory".equals(action)) {
                runOnUiSync(act -> act.prefs.edit().remove(Prefs.GLOBAL_SEARCH_HISTORY).apply());
                publishRemoteUpdate("已清空搜索记录", false, false);
                return okMsg("已清空全站搜索记录 ✓");
            }
            if ("resetSettings".equals(action)) {
                runOnUiSync(
                        act -> {
                            SharedPreferences.Editor ed = act.prefs.edit();
                            for (String key : Prefs.KEYS) ed.remove(key);
                            ed.remove(Prefs.TV_PLAYER_TOOLBAR_ORDER);
                            ed.remove(Prefs.TV_SETTINGS_LAST_CATEGORY);
                            ed.apply();
                            SettingsScreen.resetTvNavigationMemory();
                            TvNavConfig.reset(act);
                            TvHomeSections.reset(act);
                            act.reduced = false;
                        });
                publishRemoteUpdate("已恢复默认设置", true, true);
                return okMsg("已恢复默认播放与外观设置 ✓");
            }
            throw new Exception("未知的清理操作：" + action);
        }

        @Override
        public JSONObject handleSettingsSave(final JSONObject body) throws Exception {
            final MainActivity a = requireActivity();
            final int prevUiScale = a.prefs.getInt(Prefs.UI_SCALE_PERCENT, 100);
            final AtomicBoolean closeEnginesNeeded = new AtomicBoolean(false);
            final AtomicBoolean scaleChanged = new AtomicBoolean(false);
            runOnUiSync(
                    act -> {
                        SharedPreferences.Editor ed = act.prefs.edit();
                        putBoolIfHas(
                                body,
                                ed,
                                "subscription_auto_update",
                                Prefs.SUBSCRIPTION_AUTO_UPDATE);
                        if (body.has("native_python_enabled")) {
                            boolean reqVal = body.optBoolean("native_python_enabled", true);
                            TvHardwareCapability.Gate g =
                                    TvHardwareCapability.gateFor(act, Prefs.NATIVE_PYTHON_ENABLED);
                            boolean eff =
                                    reqVal
                                            && (g == null
                                                    || TvHardwareCapability.isGateUnlocked(
                                                            g, act.prefs));
                            ed.putBoolean(Prefs.NATIVE_PYTHON_ENABLED, eff);
                            closeEnginesNeeded.set(true);
                        }
                        if (body.has("webview_js_fallback")) {
                            ed.putBoolean(
                                    Prefs.WEBVIEW_JS_FALLBACK,
                                    body.optBoolean("webview_js_fallback", true));
                            closeEnginesNeeded.set(true);
                        }
                        if (body.has("experimental_csp")) {
                            ed.putBoolean(
                                    Prefs.EXPERIMENTAL_CSP,
                                    body.optBoolean("experimental_csp", true));
                            closeEnginesNeeded.set(true);
                        }
                        if (body.has("only_allow_https_plugins")) {
                            ed.putBoolean(
                                    Prefs.ONLY_ALLOW_HTTPS_PLUGINS,
                                    body.optBoolean("only_allow_https_plugins", false));
                            closeEnginesNeeded.set(true);
                        }
                        putBoolIfHas(body, ed, "live_high_quality", Prefs.LIVE_HIGH_QUALITY);
                        putBoolIfHas(body, ed, "live_merge_sources", Prefs.LIVE_MERGE_SOURCES);
                        putBoolIfHas(body, ed, "auto_next", Prefs.AUTO_NEXT);
                        if (body.has("tunneled_playback")) {
                            TvHardwareCapability.Gate g =
                                    TvHardwareCapability.gateFor(act, Prefs.TUNNELED_PLAYBACK);
                            ed.putBoolean(
                                    Prefs.TUNNELED_PLAYBACK,
                                    body.optBoolean("tunneled_playback", false)
                                            && (g == null
                                                    || TvHardwareCapability.isGateUnlocked(
                                                            g, act.prefs)));
                        }
                        if (body.has("hdr_tone_mapping")) {
                            TvHardwareCapability.Gate g =
                                    TvHardwareCapability.gateFor(act, Prefs.HDR_TONE_MAPPING);
                            ed.putBoolean(
                                    Prefs.HDR_TONE_MAPPING,
                                    body.optBoolean("hdr_tone_mapping", true)
                                            && (g == null
                                                    || TvHardwareCapability.isGateUnlocked(
                                                            g, act.prefs)));
                        }
                        if (body.has("anime4k_enabled")) {
                            TvHardwareCapability.Gate g =
                                    TvHardwareCapability.gateFor(act, Prefs.ANIME4K_ENABLED);
                            ed.putBoolean(
                                    Prefs.ANIME4K_ENABLED,
                                    body.optBoolean("anime4k_enabled", false)
                                            && (g == null
                                                    || TvHardwareCapability.isGateUnlocked(
                                                            g, act.prefs)));
                        }
                        putBoolIfHas(body, ed, "hls_proxy_enabled", Prefs.HLS_PROXY_ENABLED);
                        putBoolIfHas(body, ed, "hls_ad_strip", Prefs.HLS_AD_STRIP);
                        putBoolIfHas(body, ed, "software_audio", Prefs.SOFTWARE_AUDIO);
                        putBoolIfHas(body, ed, "tv_mpv_passthrough", Prefs.TV_MPV_PASSTHROUGH);
                        putBoolIfHas(body, ed, "prefer_aac", Prefs.PREFER_AAC);
                        putBoolIfHas(body, ed, "danmaku_default", Prefs.DANMAKU_DEFAULT);
                        putBoolIfHas(body, ed, "tv_focus_sound", Prefs.TV_FOCUS_SOUND);
                        putBoolIfHas(body, ed, "reduced_transparency", Prefs.REDUCED_TRANSPARENCY);
                        putBoolIfHas(body, ed, "startup_animation", Prefs.STARTUP_ANIMATION);
                        putBoolIfHas(body, ed, "reduced", Prefs.REDUCED);
                        putBoolIfHas(
                                body, ed, "tv_player_top_right_hud", Prefs.TV_PLAYER_TOP_RIGHT_HUD);
                        putBoolIfHas(body, ed, "webdav_auto", Prefs.WEBDAV_AUTO);
                        putBoolIfHas(body, ed, "webdav_sync_subs", Prefs.WEBDAV_SYNC_SUBS);

                        if (body.has("search_threads")) {
                            int v = Math.max(2, Math.min(6, body.optInt("search_threads", 6)));
                            ed.putInt(Prefs.SEARCH_THREADS, v);
                        }
                        if (body.has("search_timeout")) {
                            ed.putInt(
                                    Prefs.SEARCH_TIMEOUT,
                                    Prefs.clampSearchTimeoutSeconds(
                                            body.optInt("search_timeout", 20)));
                        }
                        putIntRange(body, ed, "aspect", Prefs.ASPECT, 0, 4, 0);
                        putIntRange(body, ed, "repeat_mode", Prefs.REPEAT_MODE, 0, 2, 0);
                        putIntRange(body, ed, "audio_effect", Prefs.AUDIO_EFFECT, 0, 3, 0);
                        putIntRange(body, ed, "loudness_boost", Prefs.LOUDNESS_BOOST, 0, 12, 0);
                        putIntRange(body, ed, "picture_effect", Prefs.PICTURE_EFFECT, 0, 3, 0);
                        putIntRange(body, ed, "player_engine", Prefs.PLAYER_ENGINE, 0, 3, 0);
                        putIntRange(body, ed, "decoder_mode", Prefs.DECODER_MODE, 0, 2, 0);
                        putIntRange(body, ed, "video_output", Prefs.VIDEO_OUTPUT, 0, 1, 0);
                        putIntRange(body, ed, "media_cache_mb", Prefs.MEDIA_CACHE_MB, 0, 1024, 256);
                        putIntRange(body, ed, "buffer_seconds", Prefs.BUFFER_SECONDS, 15, 50, 30);
                        if (body.has("subtitle_size")) {
                            ed.putInt(
                                    Prefs.SUBTITLE_SIZE,
                                    Prefs.clampSubtitleSize(body.optInt("subtitle_size", 45)));
                        }
                        if (body.has("subtitle_bottom")) {
                            ed.putInt(
                                    Prefs.SUBTITLE_BOTTOM,
                                    Prefs.clampSubtitleBottom(body.optInt("subtitle_bottom", 24)));
                        }
                        if (body.has("subtitle_style")) {
                            ed.putInt(
                                    Prefs.SUBTITLE_STYLE,
                                    Prefs.clampSubtitleStyle(body.optInt("subtitle_style", 0)));
                        }
                        putIntRange(
                                body,
                                ed,
                                "audio_track_preference",
                                Prefs.AUDIO_TRACK_PREFERENCE,
                                0,
                                2,
                                0);
                        if (body.has("tv_home_poster_source")) {
                            TvHomeSections.setPosterSource(
                                    act,
                                    body.optInt(
                                            "tv_home_poster_source",
                                            TvHomeSections.POSTER_SOURCE_AUTO));
                        }
                        if (body.has("tv_bg_mode")) {
                            int nextBgMode = Prefs.clampBgMode(body.optInt("tv_bg_mode", 0));
                            HomeAmbient.applyWallpaperModePrefs(ed, nextBgMode);
                            if (nextBgMode == Prefs.BG_MODE_WALLPAPER) {
                                ImageLoader.clearWallpaperCache();
                            }
                        }
                        if (body.has("tv_glow_preset")) {
                            ed.putInt(
                                    Prefs.TV_GLOW_PRESET,
                                    Prefs.clampGlowPreset(body.optInt("tv_glow_preset", 0)));
                        }
                        putIntRange(
                                body,
                                ed,
                                "tv_ambient_percent",
                                Prefs.TV_AMBIENT_PERCENT,
                                0,
                                100,
                                80);
                        putIntRange(body, ed, "tv_player_style", Prefs.TV_PLAYER_STYLE, 0, 1, 0);
                        if (body.has("ui_scale_percent")) {
                            int nextScale =
                                    TvLayoutPolicy.percent(body.optInt("ui_scale_percent", 100));
                            ed.putInt(Prefs.UI_SCALE_PERCENT, nextScale);
                            if (nextScale != prevUiScale) scaleChanged.set(true);
                        }
                        if (body.has("nav_scale_percent")) {
                            ed.putInt(
                                    Prefs.NAV_SCALE_PERCENT,
                                    Prefs.clampNavScale(body.optInt("nav_scale_percent", 100)));
                        }
                        putIntRange(body, ed, "home_columns", Prefs.HOME_COLUMNS, 5, 8, 5);
                        if (body.has("tv_glass_tier")) {
                            ed.putInt(
                                    Prefs.TV_GLASS_TIER,
                                    TvGlassTier.clampPref(body.optInt("tv_glass_tier", 0)));
                        }
                        if (body.has("live_epg_url")) {
                            ed.putString(
                                    Prefs.LIVE_EPG_URL, body.optString("live_epg_url", "").trim());
                        }
                        if (body.has("live_udpxy_url")) {
                            ed.putString(
                                    Prefs.LIVE_UDPXY_URL,
                                    body.optString("live_udpxy_url", "").trim());
                        }
                        if (body.has("webdav_url")) {
                            ed.putString(Prefs.WEBDAV_URL, body.optString("webdav_url", "").trim());
                        }
                        if (body.has("webdav_user")) {
                            ed.putString(
                                    Prefs.WEBDAV_USER, body.optString("webdav_user", "").trim());
                        }
                        ed.apply();

                        if (body.has("webdav_pass")) {
                            String pw = body.optString("webdav_pass", "");
                            if (!pw.isEmpty()) {
                                SecureStorage.setWebdavPass(act.getApplicationContext(), pw);
                            }
                        }

                        if (body.has("player_skip_countdown")) {
                            PlayerHudPrefs.setSkipCountdownEnabled(
                                    act, body.optBoolean("player_skip_countdown", true));
                        }
                        if (body.has("player_slim_progress")) {
                            PlayerHudPrefs.setSlimProgressEnabled(
                                    act, body.optBoolean("player_slim_progress", true));
                        }
                        if (body.has("player_start_spec_hud")) {
                            PlayerHudPrefs.setStartSpecHudEnabled(
                                    act, body.optBoolean("player_start_spec_hud", true));
                        }
                        if (body.has("tmdb_api_key")
                                || body.has("tmdb_api_proxy")
                                || body.has("tmdb_image_proxy")) {
                            TvTmdbArtworkClient.saveConfig(
                                    act,
                                    body.has("tmdb_api_key")
                                            ? body.optString("tmdb_api_key", "")
                                            : TvTmdbArtworkClient.getApiKey(act),
                                    body.has("tmdb_api_proxy")
                                            ? body.optString("tmdb_api_proxy", "")
                                            : TvTmdbArtworkClient.getApiProxy(act),
                                    body.has("tmdb_image_proxy")
                                            ? body.optString("tmdb_image_proxy", "")
                                            : TvTmdbArtworkClient.getImageProxy(act));
                        }
                        if (body.has("danmu_enabled")
                                || body.has("danmu_server_urls")
                                || body.has("danmu_display_area")
                                || body.has("danmu_font_size")
                                || body.has("danmu_opacity")
                                || body.has("danmu_max_rows")
                                || body.has("danmu_show_scroll")
                                || body.has("danmu_show_top")
                                || body.has("danmu_show_bottom")) {
                            DanmuSettingsPanel.DanmuConfig curDm =
                                    DanmuSettingsPanel.loadConfig(act, true);
                            DanmuSettingsPanel.DanmuConfig.Builder b = curDm.toBuilder();
                            if (body.has("danmu_enabled"))
                                b.enabled = body.optBoolean("danmu_enabled", b.enabled);
                            if (body.has("danmu_server_urls"))
                                b.serverUrls = body.optString("danmu_server_urls", "").trim();
                            if (body.has("danmu_display_area")) {
                                try {
                                    b.displayArea =
                                            Float.parseFloat(
                                                    body.optString(
                                                            "danmu_display_area",
                                                            String.valueOf(b.displayArea)));
                                } catch (NumberFormatException ignored) {
                                }
                            }
                            if (body.has("danmu_font_size"))
                                b.fontSizeSp =
                                        (float) body.optDouble("danmu_font_size", b.fontSizeSp);
                            if (body.has("danmu_opacity")) {
                                try {
                                    b.opacity =
                                            Float.parseFloat(
                                                    body.optString(
                                                            "danmu_opacity",
                                                            String.valueOf(b.opacity)));
                                } catch (NumberFormatException ignored) {
                                }
                            }
                            if (body.has("danmu_max_rows"))
                                b.maxRows = body.optInt("danmu_max_rows", b.maxRows);
                            if (body.has("danmu_show_scroll"))
                                b.showScroll = body.optBoolean("danmu_show_scroll", b.showScroll);
                            if (body.has("danmu_show_top"))
                                b.showTop = body.optBoolean("danmu_show_top", b.showTop);
                            if (body.has("danmu_show_bottom"))
                                b.showBottom = body.optBoolean("danmu_show_bottom", b.showBottom);
                            DanmuSettingsPanel.saveConfig(act, b.build());
                        }
                        if (body.has("cache_auto_mode")) {
                            TvCacheManager.setAutoMode(
                                    act,
                                    body.optInt(
                                            "cache_auto_mode", TvCacheManager.DEFAULT_AUTO_MODE));
                        }
                        if (body.has("cache_limit_mb")) {
                            TvCacheManager.setCacheLimitMb(
                                    act,
                                    body.optInt("cache_limit_mb", TvCacheManager.DEFAULT_LIMIT_MB));
                        }
                        if (body.has("update_mode")) {
                            String m = body.optString("update_mode", "notify").trim();
                            if ("notify".equals(m) || "download".equals(m) || "off".equals(m)) {
                                UpdateManager.get(act).setMode(m);
                            }
                        }

                        act.reduced = act.prefs.getBoolean(Prefs.REDUCED, false);
                        if (act.root != null) {
                            if (body.has("tv_bg_mode")) {
                                act.ensureTvWallpaperBackdrop(act.root);
                                ImageLoader.refreshAtmosphere(act.root);
                            }
                            com.pilipala.glass.GlassworkSurface.invalidateBackdrop(act.root);
                        }
                        if (closeEnginesNeeded.get()) {
                            act.closeEngines();
                        }
                    });
            if (body.has("cache_limit_mb") && TvCacheManager.getCacheLimitMb(a) > 0) {
                TvCacheManager.enforceLimitNow(a);
            }
            String msg = scaleChanged.get() ? "全部设置已保存（界面大小正在应用，手机仍保持连接）" : "全部电视设置已实时保存 ✓";
            publishRemoteUpdate("已同步全部电视设置", true, scaleChanged.get());
            return okMsg(msg);
        }

        private static void putBoolIfHas(
                JSONObject body, SharedPreferences.Editor ed, String jsonKey, String prefKey) {
            if (body.has(jsonKey)) {
                ed.putBoolean(prefKey, body.optBoolean(jsonKey, false));
            }
        }

        private static void putIntRange(
                JSONObject body,
                SharedPreferences.Editor ed,
                String jsonKey,
                String prefKey,
                int min,
                int max,
                int def) {
            if (body.has(jsonKey)) {
                int v = Math.max(min, Math.min(max, body.optInt(jsonKey, def)));
                ed.putInt(prefKey, v);
            }
        }

        @Override
        public JSONObject handleTmdbTest(JSONObject body) throws Exception {
            String key = body.optString("apiKey", "").trim();
            String proxy = body.optString("apiProxy", "").trim();
            boolean connected = TvTmdbArtworkClient.testConnectivity(key, proxy);
            return new JSONObject()
                    .put("ok", true)
                    .put("connected", connected)
                    .put("detail", TvTmdbArtworkClient.getLastProbeError());
        }
    }
}
